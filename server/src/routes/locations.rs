//! `app/api/routers/locations.py` 포팅 — 자유 트리형 보관 장소.

use std::collections::{HashMap, HashSet};

use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{get, patch};
use axum::{Json, Router};
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::auth::HouseholdMember;
use crate::db::{DbKind, Tx, Value};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiJson, ApiPath, ApiQuery};
use crate::params;
use crate::routes::items::common::{
    QueryMap, check_enum, check_sort_order, line_text, opt_line_text, placeholders, present,
};
use crate::services::activity::record_activity;
use crate::services::household_lock::{
    HouseholdLockScope, for_update_suffix, key_share_suffix, lock_household,
};
use crate::services::locations::{
    LOCATION_COLUMNS, LocationNodeInfo, MAX_LOCATION_DEPTH, MAX_LOCATIONS_PER_HOUSEHOLD,
    StorageLocation, build_location_paths, build_location_tree, collect_descendant_ids,
    move_exceeds_depth, would_create_cycle,
};
use crate::services::media::{delete_media_file, release_media_keys};
use crate::state::AppState;
use crate::time::utc_now;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/households/{household_id}/locations",
            get(list_locations).post(create_location),
        )
        .route(
            "/households/{household_id}/locations/{location_id}",
            patch(update_location).delete(delete_location),
        )
}

const STORAGE_TYPES: &[&str] = &["FRIDGE", "FREEZER", "PANTRY", "ROOM_TEMP", "CUSTOM"];

#[derive(Debug, Serialize)]
pub struct LocationNodeResponse {
    pub id: i64,
    pub household_id: i64,
    pub parent_id: Option<i64>,
    pub name: String,
    pub storage_type: String,
    pub icon: Option<String>,
    pub sort_order: i64,
    pub depth: i64,
    pub full_path: String,
    pub children: Vec<LocationNodeResponse>,
}

impl LocationNodeResponse {
    fn flat(loc: &StorageLocation, depth: i64, full_path: String) -> Self {
        LocationNodeResponse {
            id: loc.id,
            household_id: loc.household_id,
            parent_id: loc.parent_id,
            name: loc.name.clone(),
            storage_type: loc.storage_type.clone(),
            icon: loc.icon.clone(),
            sort_order: loc.sort_order,
            depth,
            full_path,
            children: Vec::new(),
        }
    }

    fn from_node(node: &LocationNodeInfo) -> Self {
        let mut r = Self::flat(&node.location, node.depth, node.full_path.clone());
        r.children = node.children.iter().map(Self::from_node).collect();
        r
    }
}

/// `_get_household_locations`: (sort_order, id) 순.
async fn household_locations(tx: &mut Tx, household_id: i64) -> AppResult<Vec<StorageLocation>> {
    let sql = format!(
        "SELECT {LOCATION_COLUMNS} FROM storage_locations WHERE household_id = $1 ORDER BY sort_order, id"
    );
    tx.fetch_all(&sql, params![household_id])
        .await?
        .iter()
        .map(StorageLocation::from_row)
        .collect()
}

async fn node_response(
    tx: &mut Tx,
    household_id: i64,
    location_id: i64,
) -> AppResult<LocationNodeResponse> {
    let locations = household_locations(tx, household_id).await?;
    let paths = build_location_paths(&locations);
    let loc = locations
        .iter()
        .find(|l| l.id == location_id)
        .ok_or_else(|| AppError::internal("location vanished", "KeyError"))?;
    let (depth, full_path) = paths[&location_id].clone();
    Ok(LocationNodeResponse::flat(loc, depth, full_path))
}

/// 깊이 상한을 넘는 생성·이동 (Phase 128, `409 LOCATION_DEPTH_LIMIT`).
fn depth_limit_error() -> AppError {
    AppError::new(
        "LOCATION_DEPTH_LIMIT",
        format!(
            "보관 장소는 최대 {MAX_LOCATION_DEPTH}단계까지 만들 수 있습니다. 더 위쪽 장소 아래에 만들거나 옮겨 주세요."
        ),
        409,
    )
}

#[derive(Debug, Deserialize)]
pub struct CreateLocationRequest {
    #[serde(default)]
    parent_id: Option<i64>,
    name: String,
    #[serde(default)]
    storage_type: Option<String>,
    #[serde(default)]
    icon: Option<String>,
    #[serde(default)]
    sort_order: Option<i64>,
}

#[derive(Debug, Deserialize)]
pub struct UpdateLocationRequest {
    #[serde(default)]
    parent_id: Option<i64>,
    #[serde(default)]
    change_parent: bool,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    storage_type: Option<String>,
    /// Phase 80: 보내지 않음 = 그대로, `null`·`""` = 지움 (카테고리와 같은 규칙)
    #[serde(default, deserialize_with = "present")]
    icon: Option<Option<String>>,
    #[serde(default)]
    sort_order: Option<i64>,
}

async fn list_locations(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<Vec<LocationNodeResponse>>> {
    let query = QueryMap(query);
    let format = query.literal("format", "tree", &["tree", "flat"])?;
    let mut tx = state.db.begin().await?;
    let locations = household_locations(&mut tx, member.household_id).await?;
    tx.commit().await?;
    if format == "tree" {
        return Ok(Json(
            build_location_tree(&locations)
                .iter()
                .map(LocationNodeResponse::from_node)
                .collect(),
        ));
    }
    let paths = build_location_paths(&locations);
    Ok(Json(
        locations
            .iter()
            .map(|l| {
                let (d, p) = paths[&l.id].clone();
                LocationNodeResponse::flat(l, d, p)
            })
            .collect(),
    ))
}

async fn create_location(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiJson(body): ApiJson<CreateLocationRequest>,
) -> AppResult<(StatusCode, Json<LocationNodeResponse>)> {
    let name = line_text(&["body", "name"], &body.name, 1, 100)?;
    let storage_type = body.storage_type.unwrap_or_else(|| "CUSTOM".to_string());
    check_enum(&["body", "storage_type"], &storage_type, STORAGE_TYPES)?;
    let icon = opt_line_text(&["body", "icon"], body.icon, 50)?;
    if let Some(v) = body.sort_order {
        check_sort_order(&["body", "sort_order"], v)?;
    }
    let household_id = member.household_id;

    let mut tx = state.db.begin().await?;
    // Phase 128: 개수·깊이 상한은 가구의 장소를 읽고 판단하므로 트리 변경(이동·삭제)과 같은 잠금으로 직렬화한다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Locations).await?;
    let count = tx
        .scalar_i64(
            "SELECT COUNT(*) FROM storage_locations WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    if count >= MAX_LOCATIONS_PER_HOUSEHOLD {
        return Err(AppError::new(
            "LOCATION_LIMIT_REACHED",
            format!(
                "보관 장소는 가구당 최대 {MAX_LOCATIONS_PER_HOUSEHOLD}개까지 만들 수 있습니다. 쓰지 않는 장소를 정리한 뒤 다시 시도해 주세요."
            ),
            409,
        ));
    }
    if let Some(pid) = body.parent_id {
        // Phase 60: 상위 장소가 동시에 삭제되면 FK 위반(500) 대신 404 가 되도록 참조 잠금을 잡는다.
        let sql = format!(
            "SELECT household_id FROM storage_locations WHERE id = $1{}",
            key_share_suffix(&tx)
        );
        let parent_hh = tx.fetch_optional(&sql, params![pid]).await?;
        let ok = match parent_hh {
            Some(r) => r.get::<i64>("household_id")? == household_id,
            None => false,
        };
        if !ok {
            return Err(AppError::not_found(
                "PARENT_LOCATION_NOT_FOUND",
                "상위 보관 장소를 찾을 수 없습니다.",
            ));
        }
        // Phase 128: 새 장소의 단계(상위 단계 + 1)가 상한을 넘으면 거절 (최상위가 1단계)
        let locations = household_locations(&mut tx, household_id).await?;
        let paths = build_location_paths(&locations);
        let parent_level = paths.get(&pid).map_or(1, |(d, _)| d + 1);
        if parent_level + 1 > MAX_LOCATION_DEPTH {
            return Err(depth_limit_error());
        }
    }
    // Phase 86: 정렬 순서를 보내지 않으면 같은 상위의 마지막 순서 + 1 (카테고리와 같은 규칙). 전에는 모두 0 이라
    // 같은 순서끼리 겹쳐 앱의 위·아래 이동이 반대로 움직였다.
    let sort_order = match body.sort_order {
        Some(v) => v,
        None => {
            let max = match body.parent_id {
                Some(pid) => {
                    tx.scalar_i64(
                        "SELECT COALESCE(MAX(sort_order), -1) FROM storage_locations WHERE household_id = $1 AND parent_id = $2",
                        params![household_id, pid],
                    )
                    .await?
                }
                None => {
                    tx.scalar_i64(
                        "SELECT COALESCE(MAX(sort_order), -1) FROM storage_locations WHERE household_id = $1 AND parent_id IS NULL",
                        params![household_id],
                    )
                    .await?
                }
            };
            (max + 1).min(i64::from(i32::MAX))
        }
    };
    let now = utc_now();
    let id = tx
        .insert_returning_id(
            "INSERT INTO storage_locations (household_id, parent_id, name, storage_type, icon, sort_order, created_at, updated_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id",
            params![household_id, body.parent_id, &name, &storage_type, &icon, sort_order, now, now],
        )
        .await?;
    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "LOCATION",
        id,
        "CREATED",
        Some(json!({"name": name})),
    )
    .await?;
    let resp = node_response(&mut tx, household_id, id).await?;
    tx.commit().await?;
    Ok((StatusCode::CREATED, Json(resp)))
}

async fn update_location(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, location_id)): ApiPath<(i64, i64)>,
    ApiJson(body): ApiJson<UpdateLocationRequest>,
) -> AppResult<Json<LocationNodeResponse>> {
    let name = match &body.name {
        Some(n) => Some(line_text(&["body", "name"], n, 1, 100)?),
        None => None,
    };
    if let Some(st) = &body.storage_type {
        check_enum(&["body", "storage_type"], st, STORAGE_TYPES)?;
    }
    let icon: Option<Option<String>> = body
        .icon
        .clone()
        .map(|i| opt_line_text(&["body", "icon"], i, 50))
        .transpose()?;
    if let Some(s) = body.sort_order {
        check_sort_order(&["body", "sort_order"], s)?;
    }
    let household_id = member.household_id;

    let mut tx = state.db.begin().await?;
    // Phase 60: 순환 검사는 트리 전체를 읽고 판단하므로, 두 장소를 동시에 서로의 하위로 옮기면
    // 둘 다 통과할 수 있다. 트리를 읽기 전에 가구 단위 잠금으로 트리 변경을 직렬화한다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Locations).await?;
    let locations = household_locations(&mut tx, household_id).await?;
    let by_id: HashMap<i64, &StorageLocation> = locations.iter().map(|l| (l.id, l)).collect();
    let Some(original) = by_id.get(&location_id).map(|l| (*l).clone()) else {
        return Err(AppError::not_found(
            "LOCATION_NOT_FOUND",
            "보관 장소를 찾을 수 없습니다.",
        ));
    };
    let mut loc = original.clone();

    let mut moved = false;
    if body.change_parent || body.parent_id.is_some() {
        let new_parent = body.parent_id;
        if let Some(p) = new_parent
            && !by_id.contains_key(&p)
        {
            return Err(AppError::not_found(
                "PARENT_LOCATION_NOT_FOUND",
                "상위 보관 장소를 찾을 수 없습니다.",
            ));
        }
        if would_create_cycle(&locations, location_id, new_parent) {
            return Err(AppError::new(
                "LOCATION_CYCLE_DETECTED",
                "자기 자신이나 하위 보관 장소를 상위 장소로 이동할 수 없습니다.",
                400,
            ));
        }
        if loc.parent_id != new_parent {
            // Phase 128: 옮기는 하위 트리의 가장 깊은 장소가 상한을 넘으면 거절(상한 전 데이터는 더 깊어질 때만)
            let paths = build_location_paths(&locations);
            if move_exceeds_depth(&locations, &paths, &[location_id], new_parent) {
                return Err(depth_limit_error());
            }
            loc.parent_id = new_parent;
            moved = true;
        }
    }
    if let Some(n) = name {
        loc.name = n;
    }
    if let Some(st) = &body.storage_type {
        loc.storage_type = st.clone();
    }
    if let Some(icon) = icon {
        loc.icon = icon;
    }
    if let Some(o) = body.sort_order {
        loc.sort_order = o;
    }

    let changed = loc.parent_id != original.parent_id
        || loc.name != original.name
        || loc.storage_type != original.storage_type
        || loc.icon != original.icon
        || loc.sort_order != original.sort_order;
    if changed {
        tx.execute(
            "UPDATE storage_locations SET parent_id = $1, name = $2, storage_type = $3, icon = $4, sort_order = $5, \
             updated_at = $6 WHERE id = $7",
            params![
                loc.parent_id,
                &loc.name,
                &loc.storage_type,
                &loc.icon,
                loc.sort_order,
                utc_now(),
                loc.id
            ],
        )
        .await?;
        // Phase 60: 바뀐 것이 없는 수정은 활동 기록을 남기지 않는다.
        record_activity(
            &mut tx,
            household_id,
            member.user.id,
            "LOCATION",
            loc.id,
            if moved { "MOVED" } else { "UPDATED" },
            Some(json!({"name": loc.name})),
        )
        .await?;
    }
    let resp = node_response(&mut tx, household_id, loc.id).await?;
    tx.commit().await?;
    Ok(Json(resp))
}

async fn delete_location(
    State(state): State<AppState>,
    member: HouseholdMember,
    ApiPath((_, location_id)): ApiPath<(i64, i64)>,
    ApiQuery(query): ApiQuery<HashMap<String, String>>,
) -> AppResult<Json<serde_json::Value>> {
    let query = QueryMap(query);
    let strategy = query.literal("strategy", "restrict", &["restrict", "move", "cascade"])?;
    let move_to = query.int("move_to_location_id")?;
    let household_id = member.household_id;

    let mut tx = state.db.begin().await?;
    // Phase 60: 비어 있는지 확인한 뒤 삭제하는 사이에 다른 요청이 품목·하위 장소를 넣으면 FK
    // `ON DELETE CASCADE` 로 그 행이 조용히 함께 삭제된다. 그래서 확인 전에
    // 1) 가구 단위 잠금으로 트리 변경(장소 생성·이동·삭제)을 직렬화하고,
    // 2) 삭제할 장소 행을 `FOR UPDATE` 로 잠근다. 이 장소를 참조하는 품목 삽입·이동은 FK 검사(및
    //    품목 API 의 `FOR KEY SHARE` 조회)에서 이 잠금을 기다리므로, 먼저 커밋된 품목은 아래 확인에서
    //    보이고(`409 LOCATION_NOT_EMPTY`), 나중 요청은 장소가 사라진 것을 보고 `404` 가 된다.
    lock_household(&mut tx, household_id, HouseholdLockScope::Locations).await?;
    let lock_sql = format!(
        "SELECT id FROM storage_locations WHERE id = $1 AND household_id = $2{}",
        for_update_suffix(&tx)
    );
    if tx
        .fetch_optional(&lock_sql, params![location_id, household_id])
        .await?
        .is_none()
    {
        return Err(AppError::not_found(
            "LOCATION_NOT_FOUND",
            "보관 장소를 찾을 수 없습니다.",
        ));
    }
    let locations = household_locations(&mut tx, household_id).await?;
    let by_id: HashMap<i64, &StorageLocation> = locations.iter().map(|l| (l.id, l)).collect();
    let Some(target) = by_id.get(&location_id).map(|l| (*l).clone()) else {
        return Err(AppError::not_found(
            "LOCATION_NOT_FOUND",
            "보관 장소를 찾을 수 없습니다.",
        ));
    };
    let has_children = locations.iter().any(|l| l.parent_id == Some(location_id));
    let has_items = tx
        .fetch_optional(
            "SELECT id FROM items WHERE household_id = $1 AND location_id = $2 LIMIT 1",
            params![household_id, location_id],
        )
        .await?
        .is_some();
    // Phase 80: 기본 삭제는 화면에 보이는 진행 중 품목만 센다(소비·폐기 기록은 목록에 없음)
    let has_active_items = has_items
        && tx
            .fetch_optional(
                "SELECT id FROM items WHERE household_id = $1 AND location_id = $2 AND status = 'ACTIVE' LIMIT 1",
                params![household_id, location_id],
            )
            .await?
            .is_some();

    // Phase 86: 마지막 보관 장소(지우면 가구에 장소가 하나도 남지 않음)는 지울 수 없다. 앱이 "비어 있음"으로
    // 안내한 뒤 서버가 "하위 장소나 품목이 있어"로 거절하던 모순을 코드로 구분한다.
    let remaining_after = match strategy.as_str() {
        "cascade" => {
            let doomed = collect_descendant_ids(&locations, location_id);
            locations.iter().filter(|l| !doomed.contains(&l.id)).count()
        }
        "move" => usize::MAX,
        _ => locations.len().saturating_sub(1),
    };
    if remaining_after == 0 {
        return Err(AppError::new(
            "LAST_LOCATION",
            "마지막 보관 장소는 삭제할 수 없습니다. 다른 보관 장소를 먼저 만들어 주세요.",
            409,
        ));
    }

    let mut cascade_media_keys: Vec<String> = Vec::new();
    match strategy.as_str() {
        "restrict" => {
            if has_children || has_active_items {
                return Err(AppError::new(
                    "LOCATION_NOT_EMPTY",
                    "하위 보관 장소나 품목이 있어 삭제할 수 없습니다.",
                    409,
                ));
            }
            if has_items {
                // Phase 80: 남은 것은 소비·폐기 기록뿐 — 함께 지우면 월별 소비·폐기 통계가 바뀌므로
                // 상위 장소(없으면 가장 먼저 만든 다른 장소)로 옮긴 뒤 지운다. 옮길 곳이 없으면 그대로 거절.
                let keep_at = target.parent_id.or_else(|| {
                    locations
                        .iter()
                        .filter(|l| l.id != location_id)
                        .map(|l| l.id)
                        .min()
                });
                let Some(dest) = keep_at else {
                    return Err(AppError::new(
                        "LOCATION_NOT_EMPTY",
                        "하위 보관 장소나 품목이 있어 삭제할 수 없습니다.",
                        409,
                    ));
                };
                lock_items_in_location(&mut tx, location_id).await?;
                tx.execute(
                    "UPDATE items SET location_id = $1 WHERE household_id = $2 AND location_id = $3",
                    params![dest, household_id, location_id],
                )
                .await?;
            }
            tx.execute(
                "DELETE FROM storage_locations WHERE id = $1",
                params![location_id],
            )
            .await?;
        }
        "move" => {
            let Some(dest) = move_to.filter(|id| by_id.contains_key(id)) else {
                return Err(AppError::new(
                    "MOVE_TARGET_REQUIRED",
                    "이동 대상 보관 장소(move_to_location_id)를 지정해야 합니다.",
                    400,
                ));
            };
            let descendants = collect_descendant_ids(&locations, location_id);
            if descendants.contains(&dest) {
                return Err(AppError::new(
                    "INVALID_MOVE_TARGET",
                    "삭제할 장소 또는 하위 장소로 이동할 수 없습니다.",
                    400,
                ));
            }
            // Phase 128: 하위 장소를 옮겨 받을 장소 아래로 붙일 때도 깊이 상한을 지킨다
            let children: Vec<i64> = locations
                .iter()
                .filter(|l| l.parent_id == Some(location_id))
                .map(|l| l.id)
                .collect();
            let paths = build_location_paths(&locations);
            if move_exceeds_depth(&locations, &paths, &children, Some(dest)) {
                return Err(depth_limit_error());
            }
            let now = utc_now();
            tx.execute(
                "UPDATE storage_locations SET parent_id = $1, updated_at = $2 WHERE parent_id = $3",
                params![dest, now, location_id],
            )
            .await?;
            lock_items_in_location(&mut tx, location_id).await?;
            tx.execute(
                "UPDATE items SET location_id = $1, updated_at = $2 WHERE location_id = $3",
                params![dest, now, location_id],
            )
            .await?;
            tx.execute(
                "DELETE FROM storage_locations WHERE id = $1",
                params![location_id],
            )
            .await?;
        }
        _ => {
            let descendants: HashSet<i64> = collect_descendant_ids(&locations, location_id);
            let ids: Vec<i64> = descendants.iter().copied().collect();
            let in_list = placeholders(1, ids.len());
            let id_params: Vec<Value> = ids.iter().map(|i| Value::from(*i)).collect();
            // Phase 60: 하위 장소도 잠가, 사진 키를 모은 뒤 들어온 품목이 사진 정리 없이 지워지지 않게 한다.
            if tx.kind() == DbKind::Postgres {
                tx.execute(
                    &format!(
                        "SELECT id FROM storage_locations WHERE id IN ({in_list}) ORDER BY id FOR UPDATE"
                    ),
                    id_params.clone(),
                )
                .await?;
            }
            // Phase 62 보완: PostgreSQL 에서는 품목 행을 먼저 id 순으로 잠근 뒤 사진 키 기록을 잠근다.
            // 품목 수정·삭제·사진 정리는 품목 → `media_uploads` 순이라, 잠금 없이 읽고 키를 먼저 잠그면 교착한다.
            let lock_items = if tx.kind() == DbKind::Postgres {
                " FOR UPDATE"
            } else {
                ""
            };
            // Phase 141: 가구 조건을 함께 걸어 가구 인덱스로 좁힌다 (장소 id 는 이미 이 가구 것).
            let hh_n = ids.len() + 1;
            let mut hh_id_params = id_params.clone();
            hh_id_params.push(Value::from(household_id));
            let rows = tx
                .fetch_all(
                    &format!(
                        "SELECT id, status, detail_image_key, thumb_image_key FROM items WHERE household_id = ${hh_n} AND location_id IN ({in_list}) ORDER BY id{lock_items}"
                    ),
                    hh_id_params.clone(),
                )
                .await?;
            // Phase 86: 소비·폐기로 끝난 품목(통계 기록)은 지우지 않고 지우는 트리 밖의 상위 장소(없으면 트리 밖
            // 가장 먼저 만든 장소)로 옮긴다. 마지막 장소 검사로 트리 밖 장소는 항상 있다.
            let keep_at = target.parent_id.or_else(|| {
                locations
                    .iter()
                    .filter(|l| !descendants.contains(&l.id))
                    .map(|l| l.id)
                    .min()
            });
            if let Some(dest) = keep_at {
                let mut move_params = vec![Value::from(dest)];
                move_params.extend(id_params.iter().cloned());
                tx.execute(
                    &format!(
                        "UPDATE items SET location_id = $1 WHERE location_id IN ({}) AND status <> 'ACTIVE'",
                        placeholders(2, ids.len())
                    ),
                    move_params,
                )
                .await?;
            }
            for r in rows.iter().filter(|r| {
                keep_at.is_none() || r.get::<String>("status").is_ok_and(|s| s == "ACTIVE")
            }) {
                let keys: Vec<String> = [
                    r.get::<Option<String>>("detail_image_key")?,
                    r.get::<Option<String>>("thumb_image_key")?,
                ]
                .into_iter()
                .flatten()
                .filter(|k| !k.is_empty())
                .collect();
                // Phase 62: 업로드 키 기록도 지우고, 다른 품목이 쓰는 파일은 남긴다.
                cascade_media_keys
                    .extend(release_media_keys(&mut tx, r.get::<i64>("id")?, &keys).await?);
            }
            tx.execute(
                &format!(
                    "DELETE FROM items WHERE household_id = ${hh_n} AND location_id IN ({in_list})"
                ),
                hh_id_params,
            )
            .await?;
            // 자식부터 순차 삭제 (FK 호환성)
            let paths = build_location_paths(&locations);
            let mut ordered = ids;
            ordered.sort_by_key(|id| std::cmp::Reverse(paths[id].0));
            for id in ordered {
                tx.execute("DELETE FROM storage_locations WHERE id = $1", params![id])
                    .await?;
            }
        }
    }

    record_activity(
        &mut tx,
        household_id,
        member.user.id,
        "LOCATION",
        location_id,
        "DELETED",
        Some(json!({"name": target.name, "strategy": strategy})),
    )
    .await?;
    tx.commit().await?;
    for key in &cascade_media_keys {
        delete_media_file(&state.settings, Some(key)).await;
    }
    Ok(Json(json!({"status": "ok"})))
}

/// Phase 191: 일괄 `UPDATE` 는 행을 훑는 순서대로 잠가 다른 요청(카테고리 삭제·냉장고에 넣기)과 순서가 어긋나면
/// PostgreSQL 이 교착으로 한쪽을 실패시킨다. 전역 순서(품목 id 오름차순, `services::household_lock`)로 먼저 잠근다.
async fn lock_items_in_location(tx: &mut Tx, location_id: i64) -> AppResult<()> {
    if tx.kind() == DbKind::Postgres {
        tx.execute(
            "SELECT id FROM items WHERE location_id = $1 ORDER BY id FOR UPDATE",
            params![location_id],
        )
        .await?;
    }
    Ok(())
}
