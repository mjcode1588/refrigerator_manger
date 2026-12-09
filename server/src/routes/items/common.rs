//! 재고(카테고리·보관장소·품목) 라우터가 공유하는 Pydantic 호환 검증/파싱 헬퍼.

use std::collections::HashMap;
use std::str::FromStr;

use rust_decimal::Decimal;
use serde::{Deserialize, Deserializer};

use crate::error::{AppError, AppResult};

/// `_blank_to_none`: 앞뒤 공백 제거 후 빈 문자열이면 None.
pub fn blank_to_none(v: Option<String>) -> Option<String> {
    v.map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

/// 문자열 길이(문자 수) 검증 — Pydantic `min_length`/`max_length`.
pub fn check_len(loc: &[&str], value: &str, min: usize, max: usize) -> AppResult<()> {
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
                if let Some(max) = max_len {
                    check_len(&["query", key], raw, 0, max)?;
                }
                Ok(Some(raw.to_string()))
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
