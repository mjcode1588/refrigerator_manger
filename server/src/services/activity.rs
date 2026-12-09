//! 활동 로그 기록 (`app/services/activity.py`).

use serde_json::Value as Json;

use crate::db::Tx;
use crate::error::AppResult;
use crate::params;
use crate::time::utc_now;

/// `record_activity(db, household_id=..., ...)` — 호출자의 트랜잭션 안에서 INSERT.
/// `detail` 은 `ensure_ascii=False` JSON 문자열로 저장된다.
pub async fn record_activity(
    tx: &mut Tx,
    household_id: i64,
    actor_user_id: i64,
    entity_type: &str,
    entity_id: i64,
    action_type: &str,
    detail: Option<Json>,
) -> AppResult<i64> {
    let detail_json = detail.map(|d| python_json_dumps(&d));
    tx.insert_returning_id(
        "INSERT INTO activity_logs (household_id, actor_user_id, entity_type, entity_id, action_type, detail_json, created_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id",
        params![household_id, actor_user_id, entity_type, entity_id, action_type, detail_json, utc_now()],
    )
    .await
}

/// Python `json.dumps(obj, ensure_ascii=False)` 와 같은 구분자(`, ` / `: `)로 직렬화.
pub fn python_json_dumps(v: &Json) -> String {
    fn write(v: &Json, out: &mut String) {
        match v {
            Json::Object(map) => {
                out.push('{');
                for (i, (k, val)) in map.iter().enumerate() {
                    if i > 0 {
                        out.push_str(", ");
                    }
                    out.push_str(&serde_json::to_string(k).unwrap());
                    out.push_str(": ");
                    write(val, out);
                }
                out.push('}');
            }
            Json::Array(arr) => {
                out.push('[');
                for (i, val) in arr.iter().enumerate() {
                    if i > 0 {
                        out.push_str(", ");
                    }
                    write(val, out);
                }
                out.push(']');
            }
            other => out.push_str(&serde_json::to_string(other).unwrap()),
        }
    }
    let mut s = String::new();
    write(v, &mut s);
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dumps_like_python() {
        let v = serde_json::json!({"name": "우유", "qty": [1, 2]});
        assert_eq!(python_json_dumps(&v), r#"{"name": "우유", "qty": [1, 2]}"#);
    }
}
