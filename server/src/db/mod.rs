//! PostgreSQL / SQLite 공용 DB 계층.
//!
//! SQLAlchemy 세션과 비슷하게 **요청마다 트랜잭션(`Tx`)을 열고 명시적으로 commit** 한다.
//! 쿼리는 두 DB 모두에서 동작하는 SQL 을 쓰고, 파라미터는 `$1, $2 ...` 형식을 쓴다
//! (SQLite 도 `$N` 위치 파라미터를 지원한다).
//!
//! ```ignore
//! let mut tx = state.db.begin().await?;
//! let row = tx.fetch_optional("SELECT id, name FROM households WHERE id = $1", params![hh_id]).await?;
//! let name: String = row.unwrap().get("name")?;
//! tx.commit().await?;
//! ```
//!
//! 이식성 규칙:
//! - `now()`/`CURRENT_TIMESTAMP` 대신 Rust 에서 `crate::time::utc_now()` 를 파라미터로 넘긴다.
//! - `ILIKE` 대신 `LOWER(col) LIKE LOWER($1)`.
//! - INSERT 후 PK 는 `... RETURNING id` 로 받는다 (`tx.insert_returning_id`).
//! - NULL 은 반드시 타입이 있는 `Option<T>` 로 바인딩한다 (`Value::from(None::<String>)`).
//!   PostgreSQL 은 TEXT 로 선언된 NULL 을 TIMESTAMPTZ 컬럼에 넣을 수 없다.
//! - 정렬·비교되는 날짜/시각은 항상 `DateTime<Utc>` / `NaiveDate` 로 바인딩한다.

pub mod migrate;

use std::str::FromStr;
use std::time::Duration;

use chrono::{DateTime, NaiveDate, NaiveDateTime, Utc};
use rust_decimal::Decimal;
use rust_decimal::prelude::{FromPrimitive, ToPrimitive};
use sqlx::postgres::{PgConnectOptions, PgPoolOptions, PgRow};
use sqlx::sqlite::{SqliteConnectOptions, SqliteJournalMode, SqlitePoolOptions, SqliteRow};
use sqlx::{AssertSqlSafe, Column, Postgres, Row as _, Sqlite, TypeInfo, ValueRef};

use crate::config::{DbProvider, Settings};
use crate::error::{AppError, AppResult};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DbKind {
    Postgres,
    Sqlite,
}

#[derive(Clone)]
pub enum Db {
    Pg(sqlx::PgPool),
    Sqlite(sqlx::SqlitePool),
}

/// 바인딩/조회용 동적 값. NULL 은 PostgreSQL 타입 추론을 위해 타입별로 구분한다.
#[derive(Debug, Clone, PartialEq)]
pub enum Value {
    Int(i64),
    Float(f64),
    Text(String),
    Bool(bool),
    DateTime(DateTime<Utc>),
    Date(NaiveDate),
    Decimal(Decimal),
    Bytes(Vec<u8>),
    NullInt,
    NullFloat,
    NullText,
    NullBool,
    NullDateTime,
    NullDate,
    NullDecimal,
    NullBytes,
}

impl Value {
    pub fn is_null(&self) -> bool {
        matches!(
            self,
            Value::NullInt
                | Value::NullFloat
                | Value::NullText
                | Value::NullBool
                | Value::NullDateTime
                | Value::NullDate
                | Value::NullDecimal
                | Value::NullBytes
        )
    }
}

macro_rules! value_from {
    ($t:ty, $variant:ident, $null:ident, |$v:ident| $conv:expr) => {
        impl From<$t> for Value {
            fn from($v: $t) -> Self {
                Value::$variant($conv)
            }
        }
        impl From<Option<$t>> for Value {
            fn from(v: Option<$t>) -> Self {
                match v {
                    Some($v) => Value::$variant($conv),
                    None => Value::$null,
                }
            }
        }
    };
}
value_from!(i64, Int, NullInt, |v| v);
value_from!(i32, Int, NullInt, |v| v as i64);
value_from!(u32, Int, NullInt, |v| v as i64);
value_from!(usize, Int, NullInt, |v| v as i64);
value_from!(f64, Float, NullFloat, |v| v);
value_from!(String, Text, NullText, |v| v);
value_from!(&str, Text, NullText, |v| v.to_string());
value_from!(&String, Text, NullText, |v| v.clone());
value_from!(bool, Bool, NullBool, |v| v);
value_from!(DateTime<Utc>, DateTime, NullDateTime, |v| v);
value_from!(NaiveDate, Date, NullDate, |v| v);
value_from!(Decimal, Decimal, NullDecimal, |v| v);
value_from!(Vec<u8>, Bytes, NullBytes, |v| v);

impl From<&Option<String>> for Value {
    fn from(v: &Option<String>) -> Self {
        v.as_deref().into()
    }
}

/// `params![a, b, c]` → `Vec<Value>`
#[macro_export]
macro_rules! params {
    () => { Vec::<$crate::db::Value>::new() };
    ($($v:expr),+ $(,)?) => { vec![$($crate::db::Value::from($v)),+] };
}

/// 조회 결과 한 행 (컬럼명 → 값).
#[derive(Debug, Clone, Default)]
pub struct Row {
    cols: Vec<(String, Value)>,
}

impl Row {
    pub fn raw(&self, name: &str) -> AppResult<&Value> {
        self.cols
            .iter()
            .find(|(c, _)| c.eq_ignore_ascii_case(name))
            .map(|(_, v)| v)
            .ok_or_else(|| AppError::internal(format!("column not found: {name}"), "KeyError"))
    }

    pub fn get<T: FromValue>(&self, name: &str) -> AppResult<T> {
        let v = self.raw(name)?;
        T::from_value(v).map_err(|e| AppError::internal(format!("column {name}: {e}"), "TypeError"))
    }

    pub fn columns(&self) -> impl Iterator<Item = &str> {
        self.cols.iter().map(|(c, _)| c.as_str())
    }
}

pub trait FromValue: Sized {
    fn from_value(v: &Value) -> Result<Self, String>;
}

impl<T: FromValue> FromValue for Option<T> {
    fn from_value(v: &Value) -> Result<Self, String> {
        if v.is_null() {
            Ok(None)
        } else {
            T::from_value(v).map(Some)
        }
    }
}

impl FromValue for i64 {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Int(i) => Ok(*i),
            Value::Bool(b) => Ok(*b as i64),
            Value::Float(f) => Ok(*f as i64),
            Value::Decimal(d) => d.to_i64().ok_or_else(|| "decimal overflow".into()),
            Value::Text(s) => s
                .trim()
                .parse()
                .map_err(|e: std::num::ParseIntError| e.to_string()),
            other => Err(format!("expected int, got {other:?}")),
        }
    }
}
impl FromValue for i32 {
    fn from_value(v: &Value) -> Result<Self, String> {
        i64::from_value(v).map(|x| x as i32)
    }
}
impl FromValue for f64 {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Float(f) => Ok(*f),
            Value::Int(i) => Ok(*i as f64),
            Value::Decimal(d) => d.to_f64().ok_or_else(|| "decimal overflow".into()),
            Value::Text(s) => s
                .trim()
                .parse()
                .map_err(|e: std::num::ParseFloatError| e.to_string()),
            other => Err(format!("expected float, got {other:?}")),
        }
    }
}
impl FromValue for bool {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Bool(b) => Ok(*b),
            Value::Int(i) => Ok(*i != 0),
            Value::Text(s) => Ok(matches!(s.as_str(), "1" | "t" | "true" | "TRUE")),
            other => Err(format!("expected bool, got {other:?}")),
        }
    }
}
impl FromValue for String {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Text(s) => Ok(s.clone()),
            Value::Int(i) => Ok(i.to_string()),
            Value::Float(f) => Ok(f.to_string()),
            Value::Decimal(d) => Ok(d.to_string()),
            Value::Bool(b) => Ok(b.to_string()),
            Value::Bytes(b) => String::from_utf8(b.clone()).map_err(|e| e.to_string()),
            other => Err(format!("expected text, got {other:?}")),
        }
    }
}
impl FromValue for Vec<u8> {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Bytes(b) => Ok(b.clone()),
            Value::Text(s) => Ok(s.as_bytes().to_vec()),
            other => Err(format!("expected bytes, got {other:?}")),
        }
    }
}
impl FromValue for Decimal {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Decimal(d) => Ok(*d),
            Value::Int(i) => Ok(Decimal::from(*i)),
            // SQLite 는 NUMERIC(10,2) 를 REAL 로 저장한다 → 소수 2자리로 정규화
            Value::Float(f) => {
                let mut d = Decimal::from_f64(*f).ok_or("invalid float")?.round_dp(2);
                d.rescale(2);
                Ok(d)
            }
            Value::Text(s) => Decimal::from_str(s.trim()).map_err(|e| e.to_string()),
            other => Err(format!("expected decimal, got {other:?}")),
        }
    }
}
impl FromValue for DateTime<Utc> {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::DateTime(d) => Ok(*d),
            Value::Text(s) => parse_db_datetime(s).ok_or_else(|| format!("invalid datetime: {s}")),
            Value::Date(d) => Ok(d.and_hms_opt(0, 0, 0).unwrap().and_utc()),
            other => Err(format!("expected datetime, got {other:?}")),
        }
    }
}
impl FromValue for NaiveDate {
    fn from_value(v: &Value) -> Result<Self, String> {
        match v {
            Value::Date(d) => Ok(*d),
            Value::DateTime(d) => Ok(d.date_naive()),
            Value::Text(s) => {
                let s = s.trim();
                NaiveDate::parse_from_str(&s[..s.len().min(10)], "%Y-%m-%d")
                    .map_err(|e| format!("invalid date {s}: {e}"))
            }
            other => Err(format!("expected date, got {other:?}")),
        }
    }
}
impl FromValue for Value {
    fn from_value(v: &Value) -> Result<Self, String> {
        Ok(v.clone())
    }
}

/// SQLite 에 저장된 시각 문자열 파싱 (SQLAlchemy 형식 `YYYY-MM-DD HH:MM:SS[.ffffff]` 포함).
pub fn parse_db_datetime(s: &str) -> Option<DateTime<Utc>> {
    let s = s.trim();
    if let Ok(dt) = DateTime::parse_from_rfc3339(s) {
        return Some(dt.with_timezone(&Utc));
    }
    for fmt in ["%Y-%m-%d %H:%M:%S%.f%:z", "%Y-%m-%d %H:%M:%S%.f%#z"] {
        if let Ok(dt) = DateTime::parse_from_str(s, fmt) {
            return Some(dt.with_timezone(&Utc));
        }
    }
    for fmt in [
        "%Y-%m-%d %H:%M:%S%.f",
        "%Y-%m-%dT%H:%M:%S%.f",
        "%Y-%m-%d %H:%M",
    ] {
        if let Ok(dt) = NaiveDateTime::parse_from_str(s, fmt) {
            return Some(dt.and_utc());
        }
    }
    None
}

/// SQLite 저장 형식 (SQLAlchemy 와 동일, 사전식 정렬 = 시간순 정렬).
pub fn sqlite_datetime_string(dt: &DateTime<Utc>) -> String {
    dt.format("%Y-%m-%d %H:%M:%S%.6f").to_string()
}

fn pg_row_to_row(r: &PgRow) -> AppResult<Row> {
    let mut cols = Vec::with_capacity(r.columns().len());
    for (i, c) in r.columns().iter().enumerate() {
        let raw = r.try_get_raw(i)?;
        let ty = c.type_info().name().to_ascii_uppercase();
        let value = if raw.is_null() {
            match ty.as_str() {
                "INT2" | "INT4" | "INT8" | "OID" => Value::NullInt,
                "FLOAT4" | "FLOAT8" => Value::NullFloat,
                "NUMERIC" => Value::NullDecimal,
                "BOOL" => Value::NullBool,
                "TIMESTAMPTZ" | "TIMESTAMP" => Value::NullDateTime,
                "DATE" => Value::NullDate,
                "BYTEA" => Value::NullBytes,
                _ => Value::NullText,
            }
        } else {
            match ty.as_str() {
                "INT2" => Value::Int(r.try_get::<i16, _>(i)? as i64),
                "INT4" => Value::Int(r.try_get::<i32, _>(i)? as i64),
                "INT8" => Value::Int(r.try_get::<i64, _>(i)?),
                "FLOAT4" => Value::Float(r.try_get::<f32, _>(i)? as f64),
                "FLOAT8" => Value::Float(r.try_get::<f64, _>(i)?),
                "NUMERIC" => Value::Decimal(r.try_get::<Decimal, _>(i)?),
                "BOOL" => Value::Bool(r.try_get::<bool, _>(i)?),
                "TIMESTAMPTZ" => Value::DateTime(r.try_get::<DateTime<Utc>, _>(i)?),
                "TIMESTAMP" => Value::DateTime(r.try_get::<NaiveDateTime, _>(i)?.and_utc()),
                "DATE" => Value::Date(r.try_get::<NaiveDate, _>(i)?),
                "BYTEA" => Value::Bytes(r.try_get::<Vec<u8>, _>(i)?),
                _ => Value::Text(r.try_get_unchecked::<String, _>(i)?),
            }
        };
        cols.push((c.name().to_string(), value));
    }
    Ok(Row { cols })
}

fn sqlite_row_to_row(r: &SqliteRow) -> AppResult<Row> {
    let mut cols = Vec::with_capacity(r.columns().len());
    for (i, c) in r.columns().iter().enumerate() {
        let raw = r.try_get_raw(i)?;
        let value = if raw.is_null() {
            let declared = c.type_info().name().to_ascii_uppercase();
            match declared.as_str() {
                "INTEGER" | "BIGINT" | "INT" => Value::NullInt,
                "REAL" | "FLOAT" => Value::NullFloat,
                "NUMERIC" => Value::NullDecimal,
                "BOOLEAN" => Value::NullBool,
                "DATETIME" | "TIMESTAMP" => Value::NullDateTime,
                "DATE" => Value::NullDate,
                "BLOB" => Value::NullBytes,
                _ => Value::NullText,
            }
        } else {
            let storage = raw.type_info().name().to_ascii_uppercase();
            match storage.as_str() {
                "INTEGER" | "BOOLEAN" | "INT8" | "BIGINT" => {
                    Value::Int(r.try_get_unchecked::<i64, _>(i)?)
                }
                "REAL" | "FLOAT" | "NUMERIC" => Value::Float(r.try_get_unchecked::<f64, _>(i)?),
                "BLOB" => Value::Bytes(r.try_get_unchecked::<Vec<u8>, _>(i)?),
                _ => Value::Text(r.try_get_unchecked::<String, _>(i)?),
            }
        };
        cols.push((c.name().to_string(), value));
    }
    Ok(Row { cols })
}

macro_rules! bind_pg {
    ($q:expr, $params:expr) => {{
        let mut q = $q;
        for p in $params {
            q = match p {
                Value::Int(v) => q.bind(v),
                Value::Float(v) => q.bind(v),
                Value::Text(v) => q.bind(v),
                Value::Bool(v) => q.bind(v),
                Value::DateTime(v) => q.bind(v),
                Value::Date(v) => q.bind(v),
                Value::Decimal(v) => q.bind(v),
                Value::Bytes(v) => q.bind(v),
                Value::NullInt => q.bind(None::<i64>),
                Value::NullFloat => q.bind(None::<f64>),
                Value::NullText => q.bind(None::<String>),
                Value::NullBool => q.bind(None::<bool>),
                Value::NullDateTime => q.bind(None::<DateTime<Utc>>),
                Value::NullDate => q.bind(None::<NaiveDate>),
                Value::NullDecimal => q.bind(None::<Decimal>),
                Value::NullBytes => q.bind(None::<Vec<u8>>),
            };
        }
        q
    }};
}

macro_rules! bind_sqlite {
    ($q:expr, $params:expr) => {{
        let mut q = $q;
        for p in $params {
            q = match p {
                Value::Int(v) => q.bind(v),
                Value::Float(v) => q.bind(v),
                Value::Text(v) => q.bind(v),
                Value::Bool(v) => q.bind(v as i64),
                Value::DateTime(v) => q.bind(sqlite_datetime_string(&v)),
                Value::Date(v) => q.bind(v.format("%Y-%m-%d").to_string()),
                Value::Decimal(v) => q.bind(v.to_f64().unwrap_or(0.0)),
                Value::Bytes(v) => q.bind(v),
                Value::NullInt | Value::NullBool => q.bind(None::<i64>),
                Value::NullFloat | Value::NullDecimal => q.bind(None::<f64>),
                Value::NullBytes => q.bind(None::<Vec<u8>>),
                Value::NullText | Value::NullDateTime | Value::NullDate => q.bind(None::<String>),
            };
        }
        q
    }};
}

/// Phase 241: PostgreSQL 연결마다 실행할 대기 상한 `SET` 문 (걸 것이 없으면 `None`).
///
/// - `statement_timeout`: 문장 하나의 실행 시간, `lock_timeout`: 잠금(행·표·advisory) 대기 시간,
///   `idle_in_transaction_session_timeout`: 트랜잭션을 연 채 아무것도 하지 않는 시간.
/// - 값이 0 이하인 항목은 `SET` 하지 않는다(서버 기본값 그대로).
/// - Supabase Transaction Pooler 는 세션 설정이 다른 클라이언트의 연결로 새므로 아무것도 걸지 않는다.
pub fn pg_session_timeout_sql(settings: &Settings) -> Option<String> {
    if settings.db_provider == DbProvider::Supabase && settings.supabase_use_transaction_pooler {
        return None;
    }
    let parts: Vec<String> = [
        ("statement_timeout", settings.db_statement_timeout_ms),
        ("lock_timeout", settings.db_lock_timeout_ms),
        (
            "idle_in_transaction_session_timeout",
            settings.db_idle_in_tx_timeout_ms,
        ),
    ]
    .into_iter()
    .filter(|(_, ms)| *ms > 0)
    .map(|(name, ms)| format!("SET {name} = {ms}"))
    .collect();
    (!parts.is_empty()).then(|| parts.join("; "))
}

impl Db {
    /// 설정으로부터 커넥션 풀 생성. Python 형식 URL(`postgresql+psycopg://`, `sqlite:///./x.db`)도 허용.
    pub async fn connect(settings: &Settings) -> anyhow::Result<Db> {
        match settings.db_provider {
            DbProvider::Oracle => anyhow::bail!(
                "DB_PROVIDER=oracle 은 Rust 서버에서 지원하지 않습니다. postgres/supabase/sqlite 중 하나를 사용하세요."
            ),
            DbProvider::Sqlite => {
                let opts = sqlite_options(&settings.database_url)?;
                let in_memory = is_sqlite_memory(&settings.database_url);
                let pool = SqlitePoolOptions::new()
                    // 인메모리 DB 는 연결마다 별개 DB 이므로 단일 연결로 공유
                    .max_connections(if in_memory { 1 } else { 5 })
                    .acquire_timeout(Duration::from_secs(30))
                    .connect_with(opts)
                    .await?;
                Ok(Db::Sqlite(pool))
            }
            DbProvider::Postgres | DbProvider::Supabase => {
                let url = normalize_pg_url(&settings.database_url);
                let mut opts = PgConnectOptions::from_str(&url)?;
                if settings.db_provider == DbProvider::Supabase
                    && settings.supabase_use_transaction_pooler
                {
                    // Supavisor Transaction Pooler(6543): prepared statement 캐시 비활성화
                    opts = opts.statement_cache_capacity(0);
                }
                let mut pool_opts = PgPoolOptions::new()
                    .max_connections((settings.db_pool_size + settings.db_max_overflow).max(1))
                    // Phase 129: 연결을 30초씩 기다리며 요청이 쌓이지 않게 10초로 줄인다.
                    .acquire_timeout(Duration::from_secs(10))
                    .test_before_acquire(true);
                // Phase 241: 풀의 연결마다 대기 상한을 건다 (접속 옵션이 아니라 접속 뒤 `SET` — 연결 풀러와 호환).
                if let Some(sql) = pg_session_timeout_sql(settings) {
                    pool_opts = pool_opts.after_connect(move |conn, _meta| {
                        let sql = sql.clone();
                        Box::pin(async move {
                            sqlx::raw_sql(AssertSqlSafe(sql)).execute(conn).await?;
                            Ok(())
                        })
                    });
                }
                let pool = pool_opts.connect_with(opts).await?;
                Ok(Db::Pg(pool))
            }
        }
    }

    pub fn kind(&self) -> DbKind {
        match self {
            Db::Pg(_) => DbKind::Postgres,
            Db::Sqlite(_) => DbKind::Sqlite,
        }
    }

    /// 트랜잭션 시작. SQLite 는 쓰기 잠금 경합을 피하기 위해 `BEGIN IMMEDIATE`.
    pub async fn begin(&self) -> AppResult<Tx> {
        Ok(match self {
            Db::Pg(p) => Tx::Pg(p.begin().await?),
            Db::Sqlite(p) => Tx::Sqlite(p.begin_with("BEGIN IMMEDIATE").await?),
        })
    }

    pub async fn health_check(&self) -> AppResult<()> {
        match self {
            Db::Pg(p) => {
                sqlx::query("SELECT 1").execute(p).await?;
            }
            Db::Sqlite(p) => {
                sqlx::query("SELECT 1").execute(p).await?;
            }
        }
        Ok(())
    }

    pub async fn close(&self) {
        match self {
            Db::Pg(p) => p.close().await,
            Db::Sqlite(p) => p.close().await,
        }
    }
}

pub enum Tx {
    Pg(sqlx::Transaction<'static, Postgres>),
    Sqlite(sqlx::Transaction<'static, Sqlite>),
}

impl Tx {
    pub fn kind(&self) -> DbKind {
        match self {
            Tx::Pg(_) => DbKind::Postgres,
            Tx::Sqlite(_) => DbKind::Sqlite,
        }
    }

    pub async fn commit(self) -> AppResult<()> {
        match self {
            Tx::Pg(t) => t.commit().await?,
            Tx::Sqlite(t) => t.commit().await?,
        }
        Ok(())
    }

    /// Phase 241: 이 트랜잭션에서만 문장 실행 상한을 끈다 (PostgreSQL 만, 정리 작업의 묶음 삭제용).
    pub async fn disable_statement_timeout(&mut self) -> AppResult<()> {
        if let Tx::Pg(t) = self {
            sqlx::query("SET LOCAL statement_timeout = 0")
                .execute(&mut **t)
                .await?;
        }
        Ok(())
    }

    pub async fn rollback(self) -> AppResult<()> {
        match self {
            Tx::Pg(t) => t.rollback().await?,
            Tx::Sqlite(t) => t.rollback().await?,
        }
        Ok(())
    }

    /// INSERT/UPDATE/DELETE 실행 → 영향받은 행 수.
    pub async fn execute(&mut self, sql: &str, params: Vec<Value>) -> AppResult<u64> {
        let sql = AssertSqlSafe(sql.to_string());
        Ok(match self {
            Tx::Pg(t) => bind_pg!(sqlx::query(sql), params)
                .execute(&mut **t)
                .await?
                .rows_affected(),
            Tx::Sqlite(t) => bind_sqlite!(sqlx::query(sql), params)
                .execute(&mut **t)
                .await?
                .rows_affected(),
        })
    }

    pub async fn fetch_all(&mut self, sql: &str, params: Vec<Value>) -> AppResult<Vec<Row>> {
        let sql = AssertSqlSafe(sql.to_string());
        match self {
            Tx::Pg(t) => {
                let rows = bind_pg!(sqlx::query(sql), params)
                    .fetch_all(&mut **t)
                    .await?;
                rows.iter().map(pg_row_to_row).collect()
            }
            Tx::Sqlite(t) => {
                let rows = bind_sqlite!(sqlx::query(sql), params)
                    .fetch_all(&mut **t)
                    .await?;
                rows.iter().map(sqlite_row_to_row).collect()
            }
        }
    }

    pub async fn fetch_optional(
        &mut self,
        sql: &str,
        params: Vec<Value>,
    ) -> AppResult<Option<Row>> {
        let sql = AssertSqlSafe(sql.to_string());
        match self {
            Tx::Pg(t) => {
                let row = bind_pg!(sqlx::query(sql), params)
                    .fetch_optional(&mut **t)
                    .await?;
                row.as_ref().map(pg_row_to_row).transpose()
            }
            Tx::Sqlite(t) => {
                let row = bind_sqlite!(sqlx::query(sql), params)
                    .fetch_optional(&mut **t)
                    .await?;
                row.as_ref().map(sqlite_row_to_row).transpose()
            }
        }
    }

    pub async fn fetch_one(&mut self, sql: &str, params: Vec<Value>) -> AppResult<Row> {
        self.fetch_optional(sql, params)
            .await?
            .ok_or_else(|| AppError::internal("expected one row, got none", "NoResultFound"))
    }

    /// 첫 행 첫 컬럼을 i64 로 (COUNT/SUM 등). 행이 없거나 NULL 이면 0.
    pub async fn scalar_i64(&mut self, sql: &str, params: Vec<Value>) -> AppResult<i64> {
        let row = self.fetch_optional(sql, params).await?;
        match row {
            Some(r) => match r.cols.first() {
                Some((_, v)) if !v.is_null() => {
                    i64::from_value(v).map_err(|e| AppError::internal(e, "TypeError"))
                }
                _ => Ok(0),
            },
            None => Ok(0),
        }
    }

    /// `INSERT ... RETURNING id` 실행 후 id 반환.
    pub async fn insert_returning_id(&mut self, sql: &str, params: Vec<Value>) -> AppResult<i64> {
        self.fetch_one(sql, params).await?.get::<i64>("id")
    }
}

fn is_sqlite_memory(url: &str) -> bool {
    let u = url.trim();
    u == "sqlite://" || u.contains(":memory:") || u.contains("mode=memory")
}

/// `sqlite:///./local_dev.db` (SQLAlchemy) / `sqlite://./x.db` / `sqlite::memory:` 지원.
fn sqlite_options(url: &str) -> anyhow::Result<SqliteConnectOptions> {
    let base = if is_sqlite_memory(url) {
        SqliteConnectOptions::from_str("sqlite::memory:")?
    } else {
        let path = url
            .trim()
            .strip_prefix("sqlite:///")
            .or_else(|| url.trim().strip_prefix("sqlite://"))
            .or_else(|| url.trim().strip_prefix("sqlite:"))
            .unwrap_or(url.trim());
        let path = path.split('?').next().unwrap_or(path);
        SqliteConnectOptions::new()
            .filename(path)
            .create_if_missing(true)
            .journal_mode(SqliteJournalMode::Wal)
    };
    Ok(base
        .foreign_keys(true)
        .busy_timeout(Duration::from_secs(10)))
}

/// `postgresql+psycopg://` 등 SQLAlchemy 드라이버 접미사 제거.
pub fn normalize_pg_url(url: &str) -> String {
    let url = url.trim();
    if let Some(idx) = url.find("://") {
        let scheme = &url[..idx];
        let scheme = scheme.split('+').next().unwrap_or(scheme);
        let scheme = if scheme == "postgresql" || scheme == "postgres" {
            "postgres"
        } else {
            scheme
        };
        format!("{scheme}{}", &url[idx..])
    } else {
        url.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_normalization() {
        assert_eq!(
            normalize_pg_url("postgresql+psycopg://u:p@h:5432/db?sslmode=require"),
            "postgres://u:p@h:5432/db?sslmode=require"
        );
        assert!(is_sqlite_memory("sqlite:///:memory:"));
        assert!(is_sqlite_memory("sqlite::memory:"));
        assert!(!is_sqlite_memory("sqlite:///./local_dev.db"));
    }

    #[test]
    fn datetime_parsing() {
        let a = parse_db_datetime("2026-12-09 02:44:00.123456").unwrap();
        let b = parse_db_datetime("2026-12-09T02:44:00.123456+00:00").unwrap();
        let c = parse_db_datetime("2026-12-09 02:44:00").unwrap();
        assert_eq!(a, b);
        assert_eq!(sqlite_datetime_string(&c), "2026-12-09 02:44:00.000000");
    }

    #[tokio::test]
    async fn sqlite_roundtrip_with_dollar_params() {
        let s = Settings {
            database_url: "sqlite::memory:".into(),
            ..Settings::default()
        };
        let db = Db::connect(&s).await.unwrap();
        let mut tx = db.begin().await.unwrap();
        tx.execute(
            "CREATE TABLE t (id INTEGER NOT NULL, n VARCHAR(10), q NUMERIC(10,2), d DATE, at DATETIME, b BOOLEAN, PRIMARY KEY (id))",
            params![],
        )
        .await
        .unwrap();
        let now = Utc::now();
        let id = tx
            .insert_returning_id(
                "INSERT INTO t (n, q, d, at, b) VALUES ($1, $2, $3, $4, $5) RETURNING id",
                params![
                    "a",
                    Decimal::new(150, 2),
                    NaiveDate::from_ymd_opt(2026, 1, 2).unwrap(),
                    now,
                    true
                ],
            )
            .await
            .unwrap();
        let r = tx
            .fetch_one("SELECT * FROM t WHERE id = $1", params![id])
            .await
            .unwrap();
        assert_eq!(r.get::<String>("n").unwrap(), "a");
        assert_eq!(r.get::<Decimal>("q").unwrap().to_string(), "1.50");
        assert_eq!(r.get::<NaiveDate>("d").unwrap().to_string(), "2026-01-02");
        assert!(r.get::<bool>("b").unwrap());
        let at: DateTime<Utc> = r.get("at").unwrap();
        assert_eq!(at.timestamp_micros(), now.timestamp_micros());
        tx.commit().await.unwrap();
    }
}

/// `TEST_DATABASE_URL=postgres://...` 가 설정된 경우에만 PostgreSQL 왕복 검증.
#[cfg(test)]
mod pg_tests {
    use super::*;

    #[tokio::test]
    async fn postgres_roundtrip_typed_nulls() {
        let Ok(url) = std::env::var("TEST_DATABASE_URL") else {
            return;
        };
        let s = Settings {
            db_provider: DbProvider::Postgres,
            database_url: url,
            ..Settings::default()
        };
        let db = Db::connect(&s).await.unwrap();
        let mut tx = db.begin().await.unwrap();
        tx.execute(
            "CREATE TEMP TABLE t (id BIGINT GENERATED BY DEFAULT AS IDENTITY, n VARCHAR(10), q NUMERIC(10,2), \
             d DATE, at TIMESTAMP WITH TIME ZONE, b BOOLEAN, i INTEGER, PRIMARY KEY (id))",
            params![],
        )
        .await
        .unwrap();
        let now = crate::time::utc_now();
        let id = tx
            .insert_returning_id(
                "INSERT INTO t (n, q, d, at, b, i) VALUES ($1, $2, $3, $4, $5, $6) RETURNING id",
                params![
                    None::<String>,
                    Decimal::new(150, 2),
                    None::<NaiveDate>,
                    None::<DateTime<Utc>>,
                    true,
                    3i64
                ],
            )
            .await
            .unwrap();
        tx.execute(
            "UPDATE t SET at = $1, q = $2 WHERE id = $3 AND at IS NULL",
            params![now, 2.5f64, id],
        )
        .await
        .unwrap();
        let r = tx
            .fetch_one(
                "SELECT *, COUNT(*) OVER () AS c, SUM(i) OVER () AS s FROM t",
                params![],
            )
            .await
            .unwrap();
        assert_eq!(r.get::<Option<String>>("n").unwrap(), None);
        assert_eq!(r.get::<Decimal>("q").unwrap().to_string(), "2.50");
        assert_eq!(r.get::<DateTime<Utc>>("at").unwrap(), now);
        assert_eq!(r.get::<i64>("c").unwrap(), 1);
        assert_eq!(r.get::<i64>("s").unwrap(), 3);
        assert_eq!(r.get::<i64>("i").unwrap(), 3);
        tx.rollback().await.unwrap();
    }
}
