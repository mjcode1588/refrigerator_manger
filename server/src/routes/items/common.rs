//! 재고(카테고리·보관장소·품목) 라우터가 공유하는 Pydantic 호환 검증/파싱 헬퍼.

use std::collections::HashMap;
use std::str::FromStr;

use chrono::NaiveDate;
use rust_decimal::Decimal;
use serde::{Deserialize, Deserializer};

use crate::error::{AppError, AppResult};
use crate::text::{line_rule, multiline_rule, normalize_text};

/// `_blank_to_none`: 정규화(Phase 109: 형식 문자 제거·NFC·앞뒤 공백 제거) 후 빈 문자열이면 None.
pub fn blank_to_none(v: Option<String>) -> Option<String> {
    v.map(|s| normalize_text(&s)).filter(|s| !s.is_empty())
}

/// Phase 109: 한 줄 필드 — 제어 문자(줄바꿈 포함) `422 string_pattern_mismatch` + 길이 검사.
pub fn check_line(loc: &[&str], value: &str, min: usize, max: usize) -> AppResult<()> {
    line_rule(value).map_err(|(t, m)| AppError::validation_typed(loc, t, m))?;
    check_len(loc, value, min, max)
}

/// Phase 109: 여러 줄 필드(메모) — `\n`·`\t` 외 제어 문자 `422` + 길이 검사.
pub fn check_multiline(loc: &[&str], value: &str, min: usize, max: usize) -> AppResult<()> {
    multiline_rule(value).map_err(|(t, m)| AppError::validation_typed(loc, t, m))?;
    check_len(loc, value, min, max)
}

/// Phase 109: 한 줄 텍스트 입력 — 정규화 후 [`check_line`]. 정규화한 값을 돌려준다.
pub fn line_text(loc: &[&str], raw: &str, min: usize, max: usize) -> AppResult<String> {
    let s = normalize_text(raw);
    check_line(loc, &s, min, max)?;
    Ok(s)
}

/// Phase 109: 선택 한 줄 텍스트(아이콘 등) — 정규화·빈 값 None 후 [`check_line`].
pub fn opt_line_text(loc: &[&str], raw: Option<String>, max: usize) -> AppResult<Option<String>> {
    let v = blank_to_none(raw);
    if let Some(s) = &v {
        check_line(loc, s, 0, max)?;
    }
    Ok(v)
}

/// Phase 109: 선택 여러 줄 텍스트(메모) — 정규화·빈 값 None 후 [`check_multiline`] (공백 제거 뒤 길이).
pub fn opt_multiline_text(
    loc: &[&str],
    raw: Option<String>,
    max: usize,
) -> AppResult<Option<String>> {
    let v = blank_to_none(raw);
    if let Some(s) = &v {
        check_multiline(loc, s, 0, max)?;
    }
    Ok(v)
}

/// Phase 109: 입력 날짜 허용 범위 (`DATE` 열·앱 표시 기준).
pub const DATE_MIN: NaiveDate = NaiveDate::from_ymd_opt(1900, 1, 1).unwrap();
pub const DATE_MAX: NaiveDate = NaiveDate::from_ymd_opt(9999, 12, 31).unwrap();

/// Phase 109: 날짜 범위 규칙 — `1900-01-01 <= d <= 9999-12-31` (Pydantic `ge`/`le` 형식 오류).
/// 기원전 날짜는 PostgreSQL 에서 `500`, 0년·먼 미래는 그대로 저장되던 문제를 막는다.
pub fn date_range_rule(d: NaiveDate) -> Result<NaiveDate, (&'static str, String)> {
    if d < DATE_MIN {
        return Err((
            "greater_than_equal",
            format!("Input should be greater than or equal to {DATE_MIN}"),
        ));
    }
    if d > DATE_MAX {
        return Err((
            "less_than_equal",
            format!("Input should be less than or equal to {DATE_MAX}"),
        ));
    }
    Ok(d)
}

/// [`date_range_rule`] 을 `422 VALIDATION_ERROR` 로 반환 (`None` 은 통과).
pub fn check_date_range(loc: &[&str], d: Option<NaiveDate>) -> AppResult<()> {
    match d {
        Some(d) => date_range_rule(d)
            .map(|_| ())
            .map_err(|(t, m)| AppError::validation_typed(loc, t, m)),
        None => Ok(()),
    }
}

/// 문자열 길이(문자 수) 검증 — Pydantic `min_length`/`max_length`.
/// Phase 91: NUL 문자(`\0`)가 있으면 `string_pattern_mismatch` `422` (PostgreSQL 저장 오류 `500` 방지).
pub fn check_len(loc: &[&str], value: &str, min: usize, max: usize) -> AppResult<()> {
    if value.contains('\0') {
        return Err(AppError::validation_typed(
            loc,
            crate::extract::NUL_ERROR_TYPE,
            crate::extract::NUL_ERROR_MSG,
        ));
    }
    let n = value.chars().count();
    if n < min {
        let unit = if min == 1 { "character" } else { "characters" };
        return Err(AppError::validation_typed(
            loc,
            "string_too_short",
            format!("String should have at least {min} {unit}"),
        ));
    }
    if n > max {
        let unit = if max == 1 { "character" } else { "characters" };
        return Err(AppError::validation_typed(
            loc,
            "string_too_long",
            format!("String should have at most {max} {unit}"),
        ));
    }
    Ok(())
}

pub fn check_opt_len(loc: &[&str], value: Option<&str>, min: usize, max: usize) -> AppResult<()> {
    match value {
        Some(v) => check_len(loc, v, min, max),
        None => Ok(()),
    }
}

pub fn err_gt(loc: &[&str], bound: &str) -> AppError {
    AppError::validation_typed(
        loc,
        "greater_than",
        format!("Input should be greater than {bound}"),
    )
}

pub fn err_ge(loc: &[&str], bound: &str) -> AppError {
    AppError::validation_typed(
        loc,
        "greater_than_equal",
        format!("Input should be greater than or equal to {bound}"),
    )
}

pub fn err_le(loc: &[&str], bound: &str) -> AppError {
    AppError::validation_typed(
        loc,
        "less_than_equal",
        format!("Input should be less than or equal to {bound}"),
    )
}

/// `NUMERIC(10, 2)` 수량 컬럼의 최댓값 (99,999,999.99).
pub const QUANTITY_MAX: Decimal = Decimal::from_parts(1_410_065_407, 2, 0, false, 2);

/// 수량을 소수 둘째 자리로 반올림 (`Decimal.quantize(Decimal("0.01"))`, ROUND_HALF_EVEN).
pub fn q2(d: Decimal) -> Decimal {
    let mut r = d.round_dp(2);
    r.rescale(2);
    r
}

/// Phase 50: 수량 공통 검증 — 반올림 후 `> 0` 이고 `<= 99,999,999.99`. 성공 시 반올림한 값.
/// 품목·장보기·묶음 입력이 모두 이 기준을 쓴다. 실패 시 `(type, msg)` (Pydantic 형식).
pub fn quantity_rule(q: Decimal) -> Result<Decimal, (&'static str, String)> {
    let r = q2(q);
    if r <= Decimal::ZERO {
        return Err(("greater_than", "Input should be greater than 0".into()));
    }
    if r > QUANTITY_MAX {
        return Err((
            "less_than_equal",
            format!("Input should be less than or equal to {QUANTITY_MAX}"),
        ));
    }
    Ok(r)
}

/// [`quantity_rule`] 을 `422 VALIDATION_ERROR` 로 반환.
pub fn check_quantity(loc: &[&str], q: Decimal) -> AppResult<Decimal> {
    quantity_rule(q).map_err(|(t, msg)| AppError::validation_typed(loc, t, msg))
}

/// 묶음 합계(품목 수량)가 `NUMERIC(10, 2)` 범위를 넘지 않는지 확인.
pub fn check_quantity_total(loc: &[&str], total: Decimal) -> AppResult<()> {
    if total > QUANTITY_MAX {
        return Err(AppError::validation_typed(
            loc,
            "less_than_equal",
            format!("Value error, total quantity should be less than or equal to {QUANTITY_MAX}"),
        ));
    }
    Ok(())
}

/// Phase 50: `sort_order`(`INTEGER` 컬럼) 범위 — `0 <= v <= 2147483647`.
pub fn check_sort_order(loc: &[&str], v: i64) -> AppResult<()> {
    if v < 0 {
        return Err(err_ge(loc, "0"));
    }
    if v > i64::from(i32::MAX) {
        return Err(err_le(loc, &i32::MAX.to_string()));
    }
    Ok(())
}

pub fn check_enum(loc: &[&str], value: &str, allowed: &[&str]) -> AppResult<()> {
    if allowed.contains(&value) {
        return Ok(());
    }
    let expected = allowed
        .iter()
        .map(|a| format!("'{a}'"))
        .collect::<Vec<_>>()
        .join(", ");
    Err(AppError::validation_typed(
        loc,
        "enum",
        format!("Input should be {expected}"),
    ))
}

/// PATCH 본문에서 "필드가 전달되었는지" 구분 (`model_fields_set`).
/// `#[serde(default, deserialize_with = "present")] field: Option<Option<T>>`
pub fn present<'de, D, T>(d: D) -> Result<Option<Option<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(d).map(Some)
}

fn decimal_from_json(v: serde_json::Value) -> Result<Option<Decimal>, String> {
    match v {
        serde_json::Value::Null => Ok(None),
        serde_json::Value::Number(n) => {
            let s = n.to_string();
            Decimal::from_str(&s)
                .or_else(|_| Decimal::from_scientific(&s))
                .map(Some)
                .map_err(|_| "Input should be a valid decimal".to_string())
        }
        serde_json::Value::String(s) => {
            let t = s.trim();
            Decimal::from_str(t)
                .or_else(|_| Decimal::from_scientific(t))
                .map(Some)
                .map_err(|_| "Input should be a valid decimal".to_string())
        }
        _ => Err("Decimal input should be an integer, float, string or Decimal object".into()),
    }
}

/// JSON 숫자 또는 문자열 → Decimal (Pydantic `Decimal` 필드와 동일하게 둘 다 허용).
pub fn de_decimal_opt<'de, D: Deserializer<'de>>(d: D) -> Result<Option<Decimal>, D::Error> {
    let v = serde_json::Value::deserialize(d)?;
    decimal_from_json(v).map_err(serde::de::Error::custom)
}

/// Decimal → float (Python `float(Decimal)` 과 같은 최근접 값).
pub fn decimal_to_f64(d: &Decimal) -> f64 {
    d.normalize().to_string().parse::<f64>().unwrap_or(0.0)
}

/// 쿼리 파라미터 (마지막 값 우선, Starlette 와 동일).
pub struct QueryMap(pub HashMap<String, String>);

impl QueryMap {
    pub fn get(&self, key: &str) -> Option<&str> {
        self.0.get(key).map(String::as_str)
    }

    pub fn int(&self, key: &str) -> AppResult<Option<i64>> {
        match self.get(key) {
            None => Ok(None),
            Some(raw) => raw.trim().parse::<i64>().map(Some).map_err(|_| {
                AppError::validation_typed(
                    &["query", key],
                    "int_parsing",
                    "Input should be a valid integer, unable to parse string as an integer",
                )
            }),
        }
    }

    pub fn boolean(&self, key: &str, default: bool) -> AppResult<bool> {
        match self.get(key) {
            None => Ok(default),
            Some(raw) => match raw.trim().to_lowercase().as_str() {
                "1" | "on" | "t" | "true" | "y" | "yes" => Ok(true),
                "0" | "off" | "f" | "false" | "n" | "no" => Ok(false),
                _ => Err(AppError::validation_typed(
                    &["query", key],
                    "bool_parsing",
                    "Input should be a valid boolean, unable to interpret input",
                )),
            },
        }
    }

    /// 문자열 파라미터 + max_length 검증.
    pub fn string(&self, key: &str, max_len: Option<usize>) -> AppResult<Option<String>> {
        match self.get(key) {
            None => Ok(None),
            Some(raw) => {
                check_len(&["query", key], raw, 0, max_len.unwrap_or(usize::MAX))?;
                Ok(Some(raw.to_string()))
            }
        }
    }

    /// Phase 109: 텍스트 검색어 — 정규화(형식 문자 제거·NFC·앞뒤 공백 제거)한 값으로 길이 검사.
    pub fn text(&self, key: &str, max_len: usize) -> AppResult<Option<String>> {
        match self.get(key) {
            None => Ok(None),
            Some(raw) => {
                let s = normalize_text(raw);
                check_len(&["query", key], &s, 0, max_len)?;
                Ok(Some(s))
            }
        }
    }

    pub fn literal(&self, key: &str, default: &str, allowed: &[&str]) -> AppResult<String> {
        match self.get(key) {
            None => Ok(default.to_string()),
            Some(raw) => {
                check_enum(&["query", key], raw, allowed)?;
                Ok(raw.to_string())
            }
        }
    }
}

/// 여러 개의 `$n` 자리표시자 생성 (`IN (...)` 용). `start` 는 첫 번호.
pub fn placeholders(start: usize, count: usize) -> String {
    (start..start + count)
        .map(|i| format!("${i}"))
        .collect::<Vec<_>>()
        .join(", ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decimal_parsing_and_float() {
        let d = decimal_from_json(serde_json::json!(1.5)).unwrap().unwrap();
        assert_eq!(d.to_string(), "1.5");
        let d = decimal_from_json(serde_json::json!("2.00"))
            .unwrap()
            .unwrap();
        assert_eq!(decimal_to_f64(&d), 2.0);
        assert!(decimal_from_json(serde_json::json!(true)).is_err());
        assert_eq!(placeholders(3, 2), "$3, $4");
    }
}
