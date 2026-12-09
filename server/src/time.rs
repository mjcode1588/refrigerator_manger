//! 시각/날짜 헬퍼 및 Python(Pydantic v2) 호환 직렬화.

use chrono::{DateTime, NaiveDate, SubsecRound, Utc};
use chrono_tz::Tz;

/// 한국 표준시 (유통기한 D-day, 일일 한도 초기화 기준).
pub const KST: Tz = chrono_tz::Asia::Seoul;

/// 현재 UTC 시각 (DB 저장 정밀도에 맞춰 마이크로초 단위로 절삭).
pub fn utc_now() -> DateTime<Utc> {
    Utc::now().trunc_subsecs(6)
}

/// KST 기준 오늘 날짜.
pub fn today_kst() -> NaiveDate {
    Utc::now().with_timezone(&KST).date_naive()
}

/// Pydantic v2 와 같은 ISO-8601 형식: `2026-12-09T02:44:00.123456Z` (마이크로초가 0이면 생략).
pub fn format_datetime(dt: &DateTime<Utc>) -> String {
    let dt = dt.trunc_subsecs(6);
    if dt.timestamp_subsec_micros() == 0 {
        dt.format("%Y-%m-%dT%H:%M:%SZ").to_string()
    } else {
        dt.format("%Y-%m-%dT%H:%M:%S%.6fZ").to_string()
    }
}

/// `#[serde(with = "crate::time::serde_dt")]`
pub mod serde_dt {
    use chrono::{DateTime, Utc};
    use serde::{Deserialize, Deserializer, Serializer};

    pub fn serialize<S: Serializer>(dt: &DateTime<Utc>, s: S) -> Result<S::Ok, S::Error> {
        s.serialize_str(&super::format_datetime(dt))
    }

    pub fn deserialize<'de, D: Deserializer<'de>>(d: D) -> Result<DateTime<Utc>, D::Error> {
        let raw = String::deserialize(d)?;
        super::parse_api_datetime(&raw).ok_or_else(|| serde::de::Error::custom("invalid datetime"))
    }
}

/// `#[serde(with = "crate::time::serde_dt_opt", default)]`
pub mod serde_dt_opt {
    use chrono::{DateTime, Utc};
    use serde::{Deserialize, Deserializer, Serializer};

    pub fn serialize<S: Serializer>(dt: &Option<DateTime<Utc>>, s: S) -> Result<S::Ok, S::Error> {
        match dt {
            Some(dt) => s.serialize_str(&super::format_datetime(dt)),
            None => s.serialize_none(),
        }
    }

    pub fn deserialize<'de, D: Deserializer<'de>>(d: D) -> Result<Option<DateTime<Utc>>, D::Error> {
        let raw: Option<String> = Option::deserialize(d)?;
        match raw {
            None => Ok(None),
            Some(r) => super::parse_api_datetime(&r)
                .map(Some)
                .ok_or_else(|| serde::de::Error::custom("invalid datetime")),
        }
    }
}

/// 요청 본문의 datetime 파싱 (타임존 없으면 UTC 로 간주).
pub fn parse_api_datetime(raw: &str) -> Option<DateTime<Utc>> {
    crate::db::parse_db_datetime(raw)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;

    #[test]
    fn formats_like_pydantic() {
        let a = Utc.with_ymd_and_hms(2026, 12, 9, 2, 44, 0).unwrap();
        assert_eq!(format_datetime(&a), "2026-12-09T02:44:00Z");
        let b = a + chrono::Duration::microseconds(123456);
        assert_eq!(format_datetime(&b), "2026-12-09T02:44:00.123456Z");
    }
}
