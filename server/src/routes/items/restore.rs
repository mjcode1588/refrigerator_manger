//! Phase 154: `다 먹었어요`·`폐기` 되돌리기 — `POST /households/{id}/items/{item_id}/restore`.
//!
//! 규칙:
//! - 품목이 같은 가구에 있어야 한다(아니면 `404 ITEM_NOT_FOUND`).
//! - 품목 상태가 `CONSUMED`·`DISCARDED` 이고, 그 상태를 만든 마지막 끝냄 활동(`CONSUMED`·`DISCARDED`·
//!   `LOT_DISCARDED` 중 가장 최근)이 지금부터 [`RESTORE_WINDOW_HOURS`] 시간 안이어야 한다.
//! - 그 활동 기록의 묶음 사용량(`lots`)으로 묶음을 되살린다: 소비는 묶음마다 쓴 양을 더하고 `ACTIVE`,
//!   폐기는 그때 버린 묶음을 수량 그대로 `ACTIVE`. 기록에 묶음 사용량이 없거나(옛 기록) 묶음이 사라졌으면 되돌리지 않는다.
//! - 품목은 `ACTIVE`·`finished_at` 비움(`write_item`), 수량·기한 캐시는 되살린 묶음에서 다시 계산, `RESTORED` 활동을 남긴다.
//! - 되돌릴 수 없으면 `409 ITEM_NOT_RESTORABLE`. ACTIVE 품목 수 상한(Phase 128)은 묶음 추가로 되살릴 때와 같이 센다.

use axum::Json;
use axum::extract::State;
use chrono::Duration;
use rust_decimal::Decimal;
use serde_json::{Value, json};

use super::common::{decimal_to_f64, q2};
use super::lots::{
    self, LOT_COLUMNS, LotRow, apply_cache, ensure_item_capacity, lock_item_capacity, save_lot,
};
use super::{ItemResponse, get_item_for_update, reload_response, save_item_touch};
use crate::auth::HouseholdMember;
use crate::db::{DbKind, Tx};
use crate::error::{AppError, AppResult};
use crate::extract::ApiPath;
use crate::params;
use crate::services::activity::record_activity;
use crate::state::AppState;
use crate::time::utc_now;

/// 끝낸 뒤 되돌릴 수 있는 시간(시간).
pub const RESTORE_WINDOW_HOURS: i64 = 24;

fn not_restorable(message: &str) -> AppError {
    AppError::new("ITEM_NOT_RESTORABLE", message, 409)
}

/// 활동 기록에서 읽은 되살릴 묶음 하나 (`add` 는 소비로 줄어든 양, 폐기는 0).
#[derive(Debug, Clone, PartialEq)]
pub struct LotRestore {
    pub lot_id: i64,
    pub add: Decimal,
}

fn json_decimal(v: &Value) -> Option<Decimal> {
    let n = v.as_number()?;
    let s = n.to_string();
    s.parse::<Decimal>()
        .ok()
        .or_else(|| Decimal::from_scientific(&s).ok())
}

/// 마지막 끝냄 활동(`action`, 상세 JSON)에서 되살릴 묶음 목록을 만든다. 품목 상태와 맞지 않거나
/// 묶음 사용량이 없으면 `None`(되돌릴 수 없음).
pub fn plan_restore(item_status: &str, action: &str, detail: &Value) -> Option<Vec<LotRestore>> {
    let lot_list = |key_qty: Option<&str>| -> Option<Vec<LotRestore>> {
        let arr = detail.get("lots")?.as_array()?;
        let mut out = Vec::with_capacity(arr.len());
        for u in arr {
            let lot_id = u.get("lot_id")?.as_i64()?;
            let add = match key_qty {
                Some(k) => q2(json_decimal(u.get(k)?)?),
                None => Decimal::ZERO,
            };
            if add < Decimal::ZERO {
                return None;
            }
            out.push(LotRestore { lot_id, add });
        }
        (!out.is_empty()).then_some(out)
    };
    match (item_status, action) {
        ("CONSUMED", "CONSUMED") => lot_list(Some("consumed")),
        ("DISCARDED", "DISCARDED") => lot_list(None),
        ("DISCARDED", "LOT_DISCARDED") => {
            if detail.get("item_discarded").and_then(Value::as_bool) != Some(true) {
                return None;
            }
            let lot_id = detail.get("lot_id")?.as_i64()?;
            Some(vec![LotRestore {
                lot_id,
                add: Decimal::ZERO,
            }])
        }
        _ => None,
    }
}

pub async fn restore_item(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, item_id)): ApiPath<(i64, i64)>,
) -> AppResult<Json<ItemResponse>> {
    let household_id = member.household_id;
    let user_id = member.user.id;
    let mut tx = state.db.begin().await?;
    // 되살린 품목도 ACTIVE 품목 수 상한에 센다 — 묶음 추가·품목 등록과 같이 품목 행보다 먼저 잡는다.
    lock_item_capacity(&mut tx, household_id).await?;
    let original = get_item_for_update(&mut tx, household_id, item_id).await?;
    if original.status == "ACTIVE" {
        return Err(not_restorable(
            "이미 보관 중인 품목이라 되돌릴 것이 없습니다.",
        ));
    }
    let row = tx
        .fetch_optional(
            "SELECT id, action_type, detail_json, created_at FROM activity_logs \
             WHERE household_id = $1 AND entity_type = 'ITEM' AND entity_id = $2 \
             AND action_type IN ('CONSUMED', 'DISCARDED', 'LOT_DISCARDED') \
             ORDER BY id DESC LIMIT 1",
            params![household_id, item_id],
        )
        .await?
        .ok_or_else(|| not_restorable("되돌릴 기록이 없는 품목입니다."))?;
    let activity_id: i64 = row.get("id")?;
    let action: String = row.get("action_type")?;
    let detail_json: Option<String> = row.get("detail_json")?;
    let finished_at: chrono::DateTime<chrono::Utc> = row.get("created_at")?;
    if utc_now() - finished_at > Duration::hours(RESTORE_WINDOW_HOURS) {
        return Err(not_restorable(
            "끝낸 지 24시간이 지나 되돌릴 수 없습니다. 다시 등록해 주세요.",
        ));
    }
    let detail: Value = detail_json
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or(Value::Null);
    let plan = plan_restore(&original.status, &action, &detail).ok_or_else(|| {
        not_restorable("묶음 기록이 없어 되돌릴 수 없습니다. 다시 등록해 주세요.")
    })?;

    // 끝난 품목에 남아 있을 수 있는 ACTIVE 묶음(구버전 서버가 처리한 경우)은 품목 상태로 정리 (묶음 추가와 같음)
    tx.execute(
        "UPDATE item_lots SET status = $1, updated_at = $2 WHERE item_id = $3 AND status = 'ACTIVE'",
        params![&original.status, utc_now(), item_id],
    )
    .await?;
    ensure_item_capacity(&mut tx, household_id, 1).await?;

    let lock = if tx.kind() == DbKind::Postgres {
        " FOR UPDATE"
    } else {
        ""
    };
    let mut restored: Vec<LotRow> = Vec::with_capacity(plan.len());
    let mut lots_detail = Vec::with_capacity(plan.len());
    for p in &plan {
        if restored.iter().any(|l| l.id == p.lot_id) {
            continue;
        }
        let lot = fetch_lot(&mut tx, p.lot_id, lock)
            .await?
            .filter(|l| l.item_id == item_id && l.status != "ACTIVE")
            .ok_or_else(|| {
                not_restorable("묶음 기록이 바뀌어 되돌릴 수 없습니다. 다시 등록해 주세요.")
            })?;
        let mut new = lot.clone();
        new.quantity = q2(lot.quantity + p.add);
        if new.quantity <= Decimal::ZERO {
            return Err(not_restorable(
                "되살릴 수량이 없어 되돌릴 수 없습니다. 다시 등록해 주세요.",
            ));
        }
        new.initial_quantity = new.initial_quantity.max(new.quantity);
        new.status = "ACTIVE".into();
        save_lot(&mut tx, &lot, &new).await?;
        lots_detail.push(json!({
            "lot_id": new.id,
            "restored": decimal_to_f64(&p.add),
            "quantity": decimal_to_f64(&new.quantity),
        }));
        restored.push(new);
    }

    let mut item = original.clone();
    item.status = "ACTIVE".into();
    let active = lots::fetch_active_lots(&mut tx, item_id).await?;
    if !apply_cache(&mut item, &active) {
        return Err(not_restorable("되살릴 묶음이 없습니다."));
    }
    item.updated_by = user_id;
    // `write_item`: ACTIVE 로 돌아가면 `finished_at` 을 비운다 → 월간 통계에서도 빠진다.
    save_item_touch(&mut tx, &item).await?;
    record_activity(
        &mut tx,
        household_id,
        user_id,
        "ITEM",
        item_id,
        "RESTORED",
        Some(json!({
            "name": item.name,
            "restored_from": action,
            "activity_id": activity_id,
            "quantity": decimal_to_f64(&item.quantity),
            "unit": item.unit,
            "lots": lots_detail,
        })),
    )
    .await?;
    let resp = reload_response(&state, &mut tx, household_id, item_id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

async fn fetch_lot(tx: &mut Tx, lot_id: i64, lock: &str) -> AppResult<Option<LotRow>> {
    let sql = format!("SELECT {LOT_COLUMNS} FROM item_lots WHERE id = $1{lock}");
    tx.fetch_optional(&sql, params![lot_id])
        .await?
        .as_ref()
        .map(LotRow::from_row)
        .transpose()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plan_restore_rules() {
        let consumed = json!({"lots": [{"lot_id": 3, "consumed": 1.5, "remaining": 0.0}, {"lot_id": 4, "consumed": 2, "remaining": 0}]});
        assert_eq!(
            plan_restore("CONSUMED", "CONSUMED", &consumed),
            Some(vec![
                LotRestore {
                    lot_id: 3,
                    add: Decimal::new(150, 2)
                },
                LotRestore {
                    lot_id: 4,
                    add: Decimal::new(200, 2)
                },
            ])
        );
        // 상태와 활동이 맞지 않으면 되돌리지 않음
        assert_eq!(plan_restore("DISCARDED", "CONSUMED", &consumed), None);
        // 묶음 사용량이 없는 옛 기록
        assert_eq!(
            plan_restore("DISCARDED", "DISCARDED", &json!({"name": "우유"})),
            None
        );
        assert_eq!(
            plan_restore("DISCARDED", "DISCARDED", &json!({"lots": [{"lot_id": 9}]})),
            Some(vec![LotRestore {
                lot_id: 9,
                add: Decimal::ZERO
            }])
        );
        assert_eq!(
            plan_restore(
                "DISCARDED",
                "LOT_DISCARDED",
                &json!({"lot_id": 5, "item_discarded": false})
            ),
            None
        );
        assert_eq!(
            plan_restore(
                "DISCARDED",
                "LOT_DISCARDED",
                &json!({"lot_id": 5, "item_discarded": true})
            ),
            Some(vec![LotRestore {
                lot_id: 5,
                add: Decimal::ZERO
            }])
        );
        assert_eq!(
            plan_restore("CONSUMED", "CONSUMED", &json!({"lots": []})),
            None
        );
    }
}
