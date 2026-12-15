//! Pydantic v2(lax 모드) 요청 본문 검증을 흉내 내는 작은 헬퍼.
//!
//! 본문을 `serde_json::Value` 로 받은 뒤 필드별로 검사하고, 모든 오류를 모아
//! FastAPI 와 같은 422 `{"detail": [...]}` 응답으로 돌려준다.
//! (shopping_items / diagnostics / feedback 라우터에서 공유)

use std::str::FromStr;

use chrono::NaiveDate;
use rust_decimal::Decimal;
use serde_json::{Map, Value, json};

use crate::error::{AppError, AppResult};

/// 단일 필드 검증 오류 (type, msg)
pub type FieldError = (&'static str, String);

/// 본문 객체 + 누적 오류.
pub struct Body<'a> {
    map: &'a Map<String, Value>,
    prefix: Vec<Value>,
    errors: Vec<Value>,
}

/// 필드 조회 결과
pub enum Field<'a> {
    Missing,
    Null,
    Val(&'a Value),
}

impl<'a> Body<'a> {
    /// `body` 가 JSON 객체가 아니면 즉시 422.
    pub fn new(body: &'a Value) -> AppResult<Body<'a>> {
        Self::nested(body, vec![json!("body")])
    }

    pub fn nested(value: &'a Value, prefix: Vec<Value>) -> AppResult<Body<'a>> {
        match value {
            Value::Object(map) => Ok(Body {
                map,
                prefix,
                errors: Vec::new(),
            }),
            _ => Err(AppError::validation_many(vec![json!({
                "type": "model_attributes_type",
                "loc": prefix,
                "msg": "Input should be a valid dictionary or object to extract fields from",
            })])),
        }
    }

    pub fn field(&self, name: &str) -> Field<'a> {
        match self.map.get(name) {
            None => Field::Missing,
            Some(Value::Null) => Field::Null,
            Some(v) => Field::Val(v),
        }
    }

    pub fn loc(&self, name: &str) -> Vec<Value> {
        let mut loc = self.prefix.clone();
        loc.push(json!(name));
        loc
    }

    pub fn push_error(&mut self, name: &str, err: FieldError) {
        let loc = self.loc(name);
        self.errors
            .push(json!({"type": err.0, "loc": loc, "msg": err.1}));
    }

    pub fn push_raw(&mut self, err: Value) {
        self.errors.push(err);
    }

    pub fn take_errors(&mut self) -> Vec<Value> {
        std::mem::take(&mut self.errors)
    }

    /// 결과를 기록: 오류면 누적하고 None.
    pub fn record<T>(&mut self, name: &str, r: Result<T, FieldError>) -> Option<T> {
        match r {
            Ok(v) => Some(v),
            Err(e) => {
                self.push_error(name, e);
                None
            }
        }
    }

    /// 필수 필드: 없으면 `missing` 오류. null 이면 `null_err` 로 처리 (각 타입의 type 오류).
    pub fn required<T>(
        &mut self,
        name: &str,
        parse: impl FnOnce(&Value) -> Result<T, FieldError>,
    ) -> Option<T> {
        match self.field(name) {
            Field::Missing => {
                self.push_error(name, missing());
                None
            }
            Field::Null => {
                let r = parse(&Value::Null);
                self.record(name, r)
            }
            Field::Val(v) => {
                let r = parse(v);
                self.record(name, r)
            }
        }
    }

    /// 기본값이 있는 필수 타입 필드: 없으면 default, null 이면 타입 오류.
    pub fn with_default<T>(
        &mut self,
        name: &str,
        default: T,
        parse: impl FnOnce(&Value) -> Result<T, FieldError>,
    ) -> Option<T> {
        match self.field(name) {
            Field::Missing => Some(default),
            Field::Null => {
                let r = parse(&Value::Null);
                self.record(name, r)
            }
            Field::Val(v) => {
                let r = parse(v);
                self.record(name, r)
            }
        }
    }

    /// `T | None = None` 필드: 없거나 null 이면 None.
    /// (before-validator 가 null 을 바꾸지 않는 필드용)
    pub fn optional<T>(
        &mut self,
        name: &str,
        parse: impl FnOnce(&Value) -> Result<T, FieldError>,
    ) -> Option<Option<T>> {
        match self.field(name) {
            Field::Missing | Field::Null => Some(None),
            Field::Val(v) => {
                let r = parse(v);
                self.record(name, r).map(Some)
            }
        }
    }

    pub fn finish(self) -> AppResult<()> {
        if self.errors.is_empty() {
            Ok(())
        } else {
            Err(AppError::validation_many(self.errors))
        }
    }
}

pub fn missing() -> FieldError {
    ("missing", "Field required".into())
}

pub fn as_str(v: &Value) -> Result<&str, FieldError> {
    match v {
        Value::String(s) => Ok(s.as_str()),
        _ => Err(("string_type", "Input should be a valid string".into())),
    }
}

/// Pydantic `min_length`/`max_length` (코드포인트 수 기준)
/// Phase 91: NUL 문자(`\0`)가 있으면 `string_pattern_mismatch` (PostgreSQL 저장 오류 `500` 방지).
pub fn check_len(s: &str, min: usize, max: usize) -> Result<(), FieldError> {
    if s.contains('\0') {
        return Err((
            crate::extract::NUL_ERROR_TYPE,
            crate::extract::NUL_ERROR_MSG.to_string(),
        ));
    }
    let n = s.chars().count();
    if n < min {
        let unit = if min == 1 { "character" } else { "characters" };
        return Err((
            "string_too_short",
            format!("String should have at least {min} {unit}"),
        ));
    }
    if n > max {
        let unit = if max == 1 { "character" } else { "characters" };
        return Err((
            "string_too_long",
            format!("String should have at most {max} {unit}"),
        ));
    }
    Ok(())
}

/// str 필드 (before-validator `transform` 적용 후 길이 검사).
/// Phase 109: `transform` 전에 형식 문자(폭 없는 공백·BOM 등)를 지우고 NFC 로 맞춘다
/// (앞뒤 공백 제거는 `transform` 이 정한다).
pub fn string(
    v: &Value,
    transform: impl FnOnce(&str) -> String,
    min: usize,
    max: usize,
) -> Result<String, FieldError> {
    let s = transform(&crate::text::normalize_untrimmed(as_str(v)?));
    check_len(&s, min, max)?;
    Ok(s)
}

/// Phase 109: 한 줄 str 필드 — [`string`] + 제어 문자(줄바꿈 포함) `string_pattern_mismatch`.
pub fn line_string(
    v: &Value,
    transform: impl FnOnce(&str) -> String,
    min: usize,
    max: usize,
) -> Result<String, FieldError> {
    let s = transform(&crate::text::normalize_untrimmed(as_str(v)?));
    crate::text::line_rule(&s)?;
    check_len(&s, min, max)?;
    Ok(s)
}

/// Phase 109: 여러 줄 str 필드 — [`string`] + `\n`·`\t` 외 제어 문자 `string_pattern_mismatch`.
pub fn multiline_string(
    v: &Value,
    transform: impl FnOnce(&str) -> String,
    min: usize,
    max: usize,
) -> Result<String, FieldError> {
    let s = transform(&crate::text::normalize_untrimmed(as_str(v)?));
    crate::text::multiline_rule(&s)?;
    check_len(&s, min, max)?;
    Ok(s)
}

pub fn decimal(v: &Value) -> Result<Decimal, FieldError> {
    let parse_err = || {
        (
            "decimal_parsing",
            "Input should be a valid decimal".to_string(),
        )
    };
    let parse_text = |s: &str| -> Result<Decimal, FieldError> {
        let s = s.trim();
        Decimal::from_str(s)
            .or_else(|_| Decimal::from_scientific(s))
            .map_err(|_| parse_err())
    };
    match v {
        Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(Decimal::from(i))
            } else if let Some(u) = n.as_u64() {
                Ok(Decimal::from(u))
            } else {
                let f = n.as_f64().ok_or_else(parse_err)?;
                if !f.is_finite() {
                    return Err(("finite_number", "Input should be a finite number".into()));
                }
                parse_text(&f.to_string())
            }
        }
        Value::String(s) => parse_text(s),
        _ => Err((
            "decimal_type",
            "Decimal input should be an integer, float, string or Decimal object".into(),
        )),
    }
}

pub fn gt_zero(d: Decimal) -> Result<Decimal, FieldError> {
    if d > Decimal::ZERO {
        Ok(d)
    } else {
        Err(("greater_than", "Input should be greater than 0".into()))
    }
}

pub fn boolean(v: &Value) -> Result<bool, FieldError> {
    let err = || ("bool_type", "Input should be a valid boolean".to_string());
    match v {
        Value::Bool(b) => Ok(*b),
        Value::Number(n) => match n.as_f64() {
            Some(0.0) => Ok(false),
            Some(1.0) => Ok(true),
            _ => Err((
                "bool_parsing",
                "Input should be a valid boolean, unable to interpret input".into(),
            )),
        },
        Value::String(s) => match s.trim().to_lowercase().as_str() {
            "0" | "off" | "f" | "false" | "n" | "no" => Ok(false),
            "1" | "on" | "t" | "true" | "y" | "yes" => Ok(true),
            _ => Err((
                "bool_parsing",
                "Input should be a valid boolean, unable to interpret input".into(),
            )),
        },
        _ => Err(err()),
    }
}

pub fn integer(v: &Value) -> Result<i64, FieldError> {
    match v {
        Value::Bool(b) => Ok(*b as i64),
        Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(i)
            } else {
                match n.as_f64() {
                    Some(f) if f.is_finite() && f.fract() == 0.0 && f.abs() < 9.2e18 => {
                        Ok(f as i64)
                    }
                    Some(f) if f.is_finite() && f.fract() != 0.0 => Err((
                        "int_from_float",
                        "Input should be a valid integer, got a number with a fractional part"
                            .into(),
                    )),
                    _ => Err(("int_parsing", "Input should be a valid integer".into())),
                }
            }
        }
        Value::String(s) => parse_int_str(s),
        _ => Err(("int_type", "Input should be a valid integer".into())),
    }
}

pub fn parse_int_str(s: &str) -> Result<i64, FieldError> {
    s.trim().parse::<i64>().map_err(|_| {
        (
            "int_parsing",
            "Input should be a valid integer, unable to parse string as an integer".into(),
        )
    })
}

pub fn int_range(i: i64, ge: i64, le: i64) -> Result<i64, FieldError> {
    if i < ge {
        return Err((
            "greater_than_equal",
            format!("Input should be greater than or equal to {ge}"),
        ));
    }
    if i > le {
        return Err((
            "less_than_equal",
            format!("Input should be less than or equal to {le}"),
        ));
    }
    Ok(i)
}

/// `Literal[...]` / str Enum (JSON 모드: 정확히 일치하는 문자열만)
pub fn literal(v: &Value, allowed: &[&str]) -> Result<String, FieldError> {
    let expected = expected_list(allowed);
    match v {
        Value::String(s) if allowed.contains(&s.as_str()) => Ok(s.clone()),
        _ => Err(("literal_error", format!("Input should be {expected}"))),
    }
}

pub fn expected_list(allowed: &[&str]) -> String {
    let quoted: Vec<String> = allowed.iter().map(|a| format!("'{a}'")).collect();
    match quoted.len() {
        0 => String::new(),
        1 => quoted[0].clone(),
        n => format!("{} or {}", quoted[..n - 1].join(", "), quoted[n - 1]),
    }
}

/// 날짜 필드. Phase 109: `1900-01-01..=9999-12-31` 밖이면 `greater_than_equal`/`less_than_equal`.
pub fn date(v: &Value) -> Result<NaiveDate, FieldError> {
    let s = match v {
        Value::String(s) => s.trim(),
        _ => return Err(("date_type", "Input should be a valid date".into())),
    };
    let d = NaiveDate::parse_from_str(s, "%Y-%m-%d").map_err(|_| {
        (
            "date_from_datetime_parsing",
            "Input should be a valid date or datetime, invalid character in year".into(),
        )
    })?;
    crate::routes::items::common::date_range_rule(d)
}

/// 쿼리 문자열 → (key, value) 목록 (같은 키가 여러 번이면 마지막 값을 사용: Starlette 와 동일).
pub fn query_value<'a>(pairs: &'a [(String, String)], key: &str) -> Option<&'a str> {
    pairs
        .iter()
        .rev()
        .find(|(k, _)| k == key)
        .map(|(_, v)| v.as_str())
}

/// 정수 쿼리 파라미터 (`Query(default, ge, le)`)
pub fn query_int(
    pairs: &[(String, String)],
    key: &str,
    default: i64,
    ge: i64,
    le: i64,
) -> AppResult<i64> {
    match query_value(pairs, key) {
        None => Ok(default),
        Some(raw) => parse_int_str(raw)
            .and_then(|i| int_range(i, ge, le))
            .map_err(|(t, m)| AppError::validation_typed(&["query", key], t, m)),
    }
}

/// Python `_blank_to_none`: 정규화(Phase 109: 형식 문자 제거·NFC·앞뒤 공백 제거) 후 빈 문자열이면 None.
pub fn blank_to_none(s: &str) -> Option<String> {
    let t = crate::text::normalize_text(s);
    if t.is_empty() { None } else { Some(t) }
}

/// Python `s[:n]` (코드포인트 기준 자르기)
pub fn truncate_chars(s: &str, n: usize) -> String {
    s.chars().take(n).collect()
}
