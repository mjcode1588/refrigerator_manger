//! Pydantic `Field(...)` 제약 재현용 헬퍼 (auth / households 요청 스키마 공용).
//!
//! - 문자열 길이는 Pydantic 과 같이 유니코드 문자(code point) 수로 센다.
//! - 정수/불리언은 Pydantic v2 lax 모드처럼 `"24"`, `24.0`, `"true"`, `1` 등도 허용한다.

use serde::{Deserialize, Deserializer};
use serde_json::Value;

use crate::error::{AppError, AppResult};

/// `min_length` / `max_length` 검사 (위반 시 422).
/// Phase 91: NUL 문자(`\0`)가 있으면 `string_pattern_mismatch` `422` (PostgreSQL 저장 오류 `500` 방지).
pub fn check_len(field: &str, value: &str, min: usize, max: usize) -> AppResult<()> {
    if value.contains('\0') {
        return Err(AppError::validation_typed(
            &["body", field],
            crate::extract::NUL_ERROR_TYPE,
            crate::extract::NUL_ERROR_MSG,
        ));
    }
    let n = value.chars().count();
    if n < min {
        let unit = if min == 1 { "character" } else { "characters" };
        return Err(AppError::validation_typed(
            &["body", field],
            "string_too_short",
            format!("String should have at least {min} {unit}"),
        ));
    }
    if n > max {
        let unit = if max == 1 { "character" } else { "characters" };
        return Err(AppError::validation_typed(
            &["body", field],
            "string_too_long",
            format!("String should have at most {max} {unit}"),
        ));
    }
    Ok(())
}

/// Phase 109: 한 줄 텍스트(별명·가구 이름·지역 등) — 정규화(형식 문자 제거·NFC·앞뒤 공백 제거) 후
/// 제어 문자(줄바꿈 포함) `422 string_pattern_mismatch` + 길이 검사. 정규화한 값을 돌려준다.
pub fn line_text(field: &str, raw: &str, min: usize, max: usize) -> AppResult<String> {
    let s = crate::text::normalize_text(raw);
    crate::text::line_rule(&s)
        .map_err(|(t, m)| AppError::validation_typed(&["body", field], t, m))?;
    check_len(field, &s, min, max)?;
    Ok(s)
}

/// `ge` / `le` 검사 (위반 시 422).
pub fn check_range(field: &str, value: i64, ge: i64, le: i64) -> AppResult<()> {
    if value < ge {
        return Err(AppError::validation_typed(
            &["body", field],
            "greater_than_equal",
            format!("Input should be greater than or equal to {ge}"),
        ));
    }
    if value > le {
        return Err(AppError::validation_typed(
            &["body", field],
            "less_than_equal",
            format!("Input should be less than or equal to {le}"),
        ));
    }
    Ok(())
}

/// `pattern=r"^[a-zA-Z0-9_-]+$"` 검사.
pub fn check_username_pattern(field: &str, value: &str) -> AppResult<()> {
    let ok = !value.is_empty()
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-');
    if ok {
        Ok(())
    } else {
        Err(AppError::validation_typed(
            &["body", field],
            "string_pattern_mismatch",
            "String should match pattern '^[a-zA-Z0-9_-]+$'",
        ))
    }
}

/// Pydantic lax 모드 정수 (`int`): 정수, 소수부 0 인 실수, 정수 문자열, bool.
pub fn lax_i64<'de, D: Deserializer<'de>>(d: D) -> Result<i64, D::Error> {
    let v = Value::deserialize(d)?;
    let err = || serde::de::Error::custom("Input should be a valid integer");
    match &v {
        Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(i)
            } else if let Some(f) = n.as_f64() {
                if f.fract() == 0.0 && f.is_finite() && f.abs() < 9.0e18 {
                    Ok(f as i64)
                } else {
                    Err(serde::de::Error::custom(
                        "Input should be a valid integer, got a number with a fractional part",
                    ))
                }
            } else {
                Err(err())
            }
        }
        Value::String(s) => s.trim().parse::<i64>().map_err(|_| {
            serde::de::Error::custom(
                "Input should be a valid integer, unable to parse string as an integer",
            )
        }),
        Value::Bool(b) => Ok(*b as i64),
        _ => Err(err()),
    }
}

/// Pydantic lax 모드 불리언 (`bool`).
pub fn lax_bool<'de, D: Deserializer<'de>>(d: D) -> Result<bool, D::Error> {
    let v = Value::deserialize(d)?;
    let err = || serde::de::Error::custom("Input should be a valid boolean");
    match &v {
        Value::Bool(b) => Ok(*b),
        Value::Number(n) => match n.as_f64() {
            Some(0.0) => Ok(false),
            Some(1.0) => Ok(true),
            _ => Err(err()),
        },
        Value::String(s) => match s.trim().to_ascii_lowercase().as_str() {
            "1" | "true" | "t" | "yes" | "y" | "on" => Ok(true),
            "0" | "false" | "f" | "no" | "n" | "off" => Ok(false),
            _ => Err(serde::de::Error::custom(
                "Input should be a valid boolean, unable to interpret input",
            )),
        },
        _ => Err(err()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Deserialize)]
    struct T {
        #[serde(deserialize_with = "lax_i64")]
        n: i64,
        #[serde(deserialize_with = "lax_bool")]
        b: bool,
    }

    #[test]
    fn lax_parsing() {
        let t: T = serde_json::from_str(r#"{"n": "24", "b": "yes"}"#).unwrap();
        assert_eq!((t.n, t.b), (24, true));
        let t: T = serde_json::from_str(r#"{"n": 5.0, "b": 0}"#).unwrap();
        assert_eq!((t.n, t.b), (5, false));
        assert!(serde_json::from_str::<T>(r#"{"n": 5.5, "b": true}"#).is_err());
        assert!(serde_json::from_str::<T>(r#"{"n": null, "b": true}"#).is_err());
        assert!(serde_json::from_str::<T>(r#"{"n": 1, "b": "maybe"}"#).is_err());
    }

    #[test]
    fn length_counts_chars() {
        assert!(check_len("x", "가나다", 1, 3).is_ok());
        assert!(check_len("x", "가나다라", 1, 3).is_err());
        assert!(check_len("x", "", 1, 3).is_err());
        assert!(check_username_pattern("u", "Husband_01-x").is_ok());
        assert!(check_username_pattern("u", "bad name").is_err());
        assert!(check_len("x", "가\0나", 1, 3).is_err());
        assert_eq!(line_text("x", " \u{200B}가나 ", 1, 3).unwrap(), "가나");
        assert!(line_text("x", "\u{200B}", 1, 3).is_err());
        assert!(line_text("x", "가\n나", 1, 3).is_err());
    }
}
