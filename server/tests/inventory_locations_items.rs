//! `tests/test_locations_and_items.py` + 추가 계약 검증.

mod common;

use axum::body::Body;
use axum::http::{Method, Request};
use chrono::Duration;
use common::{TestApp, TestResponse};
use fridge_server::time::today_kst;
use serde_json::{Value, json};

async fn put_bytes(app: &TestApp, url: &str, token: &str, bytes: &[u8]) -> TestResponse {
    let req = Request::builder()
        .method(Method::PUT)
        .uri(url)
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "image/webp")
        .body(Body::from(bytes.to_vec()))
        .unwrap();
    app.request_raw(req).await
}

fn find<'a>(list: &'a Value, name: &str) -> &'a Value {
    list.as_array()
        .unwrap()
        .iter()
        .find(|l| l["name"] == name)
        .unwrap_or_else(|| panic!("{name} not found in {list}"))
}

fn keys(v: &Value) -> Vec<&str> {
    v.as_object().unwrap().keys().map(String::as_str).collect()
}

#[tokio::test]
async fn free_tree_locations_cycle_and_delete_strategies() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}/locations");

    let tree = app
        .get(&format!("{base}?format=tree"), Some(t))
        .await
        .json();
    assert_eq!(tree.as_array().unwrap().len(), 2);
    let fridge = find(&tree, "주방 냉장고").clone();
    let cold = find(&fridge["children"], "냉장실").clone();
    assert_eq!(cold["depth"], 1);
    assert_eq!(cold["full_path"], "주방 냉장고 > 냉장실");

    let door = app
        .post(
            &base,
            Some(t),
            json!({"parent_id": cold["id"], "name": "문쪽 선반", "storage_type": "FRIDGE"}),
        )
        .await;
    assert_eq!(door.status, 201, "{}", door.text());
    let door = door.json();
    assert_eq!(door["depth"], 2);
    assert_eq!(door["full_path"], "주방 냉장고 > 냉장실 > 문쪽 선반");
    assert_eq!(
        keys(&door),
        [
            "id",
            "household_id",
            "parent_id",
            "name",
            "storage_type",
            "icon",
            "sort_order",
            "depth",
            "full_path",
            "children"
        ]
    );
    assert_eq!(door["icon"], Value::Null);
    assert_eq!(door["children"], json!([]));

    let cycle = app
        .patch(
            &format!("{base}/{}", fridge["id"]),
            Some(t),
            json!({"parent_id": door["id"], "change_parent": true}),
        )
        .await;
    assert_eq!(cycle.status, 400);
    assert_eq!(cycle.error_code(), "LOCATION_CYCLE_DETECTED");

    let r = app
        .delete(&format!("{base}/{}?strategy=restrict", cold["id"]), Some(t))
        .await;
    assert_eq!(r.status, 409);
    assert_eq!(r.error_code(), "LOCATION_NOT_EMPTY");

    let pantry = find(&tree, "팬트리").clone();
    let r = app
        .delete(&format!("{base}/{}?strategy=move", cold["id"]), Some(t))
        .await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "MOVE_TARGET_REQUIRED");
    let r = app
        .delete(
            &format!(
                "{base}/{}?strategy=move&move_to_location_id={}",
                cold["id"], pantry["id"]
            ),
            Some(t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json(), json!({"status": "ok"}));

    let flat = app
        .get(&format!("{base}?format=flat"), Some(t))
        .await
        .json();
    let moved = flat
        .as_array()
        .unwrap()
        .iter()
        .find(|l| l["id"] == door["id"])
        .unwrap();
    assert_eq!(moved["full_path"], "팬트리 > 문쪽 선반");

    // 잘못된 format / strategy → 422
    assert_eq!(
        app.get(&format!("{base}?format=xx"), Some(t)).await.status,
        422
    );
    assert_eq!(
        app.delete(&format!("{base}/{}?strategy=nuke", door["id"]), Some(t))
            .await
            .status,
        422
    );

    // 루트로 이동(change_parent + null) + 이름 공백 제거 → MOVED 활동
    let r = app
        .patch(
            &format!("{base}/{}", door["id"]),
            Some(t),
            json!({"parent_id": null, "change_parent": true, "name": "  선반  "}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let body = r.json();
    assert_eq!(body["parent_id"], Value::Null);
    assert_eq!(body["depth"], 0);
    assert_eq!(body["full_path"], "선반");
    let acts = app
        .get(&format!("/api/v1/households/{hh}/activities"), Some(t))
        .await
        .json();
    assert_eq!(acts["items"][0]["action_type"], "MOVED");
    assert_eq!(acts["items"][0]["entity_type"], "LOCATION");

    // 빈 이름 → 422, 없는 부모 → 404
    let r = app.post(&base, Some(t), json!({"name": "   "})).await;
    assert_eq!(r.status, 422);
    let r = app
        .post(&base, Some(t), json!({"name": "x", "parent_id": 999999}))
        .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "PARENT_LOCATION_NOT_FOUND");

    // 다른 가구 사용자 → 403, 비인증 → 401
    let (_, other) = app.seed_user("남", None).await;
    assert_eq!(app.get(&base, Some(&other)).await.status, 403);
    assert_eq!(app.get(&base, None).await.status, 401);
}

#[tokio::test]
async fn items_crud_consume_discard_expiring_and_activity_logs() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let t = t.as_str();
    let flat = app
        .get(
            &format!("/api/v1/households/{hh}/locations?format=flat"),
            Some(t),
        )
        .await
        .json();
    let fridge = find(&flat, "주방 냉장고").clone();
    let cold = find(&flat, "냉장실").clone();
    let items = format!("/api/v1/households/{hh}/items");

    let tomorrow = (today_kst() + Duration::days(1)).to_string();
    let later = (today_kst() + Duration::days(20)).to_string();

    let milk = app
        .post(
            &items,
            Some(t),
            json!({
                "location_id": cold["id"], "name": "서울우유 1L", "category": "DAIRY",
                "quantity": 2, "unit": "팩", "expiry_date": tomorrow, "expiry_type": "USE_BY",
                "memo": "   "
            }),
        )
        .await;
    assert_eq!(milk.status, 201, "{}", milk.text());
    let milk = milk.json();
    assert_eq!(milk["memo"], Value::Null);
    assert_eq!(milk["initial_quantity"], json!(2.0));
    assert_eq!(milk["location_path"], "주방 냉장고 > 냉장실");
    assert_eq!(milk["d_day"], 1);
    assert_eq!(milk["expiry_state"], "EXPIRING_SOON");
    assert_eq!(milk["expiry_date"], tomorrow);
    assert_eq!(
        keys(&milk),
        [
            "id",
            "household_id",
            "location_id",
            "location_path",
            "name",
            "category",
            "quantity",
            "initial_quantity",
            "unit",
            "expiry_date",
            "expiry_type",
            "d_day",
            "expiry_state",
            "status",
            "memo",
            "detail_image_key",
            "thumb_image_key",
            "detail_image_url",
            "thumb_image_url",
            "updated_at",
            "lots",
            "lot_count"
        ]
    );
    // float 직렬화 (Pydantic: 2.0)
    assert!(
        app.get(&format!("{items}/{}", milk["id"]), Some(t))
            .await
            .text()
            .contains("\"quantity\":2.0")
    );

    let pasta = app
        .post(
            &items,
            Some(t),
            json!({
                "location_id": cold["id"], "name": "토마토 파스타 소스", "category": "SAUCE",
                "quantity": 1, "unit": "병", "expiry_date": later, "expiry_type": "BEST_BEFORE"
            }),
        )
        .await;
    assert_eq!(pasta.status, 201);
    let pasta = pasta.json();
    assert_eq!(pasta["expiry_state"], "SAFE");

    let fridge_items = app
        .get(
            &format!(
                "{items}?location_id={}&include_sublocations=true",
                fridge["id"]
            ),
            Some(t),
        )
        .await
        .json();
    assert_eq!(fridge_items.as_array().unwrap().len(), 2);
    let direct = app
        .get(
            &format!(
                "{items}?location_id={}&include_sublocations=false",
                fridge["id"]
            ),
            Some(t),
        )
        .await
        .json();
    assert_eq!(direct.as_array().unwrap().len(), 0);

    // 정렬/검색/필터
    let by_expiry = app.get(&items, Some(t)).await.json();
    assert_eq!(by_expiry[0]["id"], milk["id"]);
    let q = app
        .get(&format!("{items}?q=%ED%86%A0%EB%A7%88%ED%86%A0"), Some(t))
        .await
        .json();
    assert_eq!(q.as_array().unwrap().len(), 1);
    assert_eq!(q[0]["id"], pasta["id"]);
    let cat = app
        .get(&format!("{items}?category=sauce"), Some(t))
        .await
        .json();
    assert_eq!(cat.as_array().unwrap().len(), 1);
    assert_eq!(
        app.get(&format!("{items}?sort=bad"), Some(t)).await.status,
        422
    );
    assert_eq!(
        app.get(&format!("{items}?status=bad"), Some(t))
            .await
            .status,
        422
    );

    let expiring = app
        .get(&format!("{items}/expiring?within_days=3"), Some(t))
        .await
        .json();
    let ids: Vec<&Value> = expiring
        .as_array()
        .unwrap()
        .iter()
        .map(|i| &i["id"])
        .collect();
    assert_eq!(ids, vec![&milk["id"]]);
    assert_eq!(
        app.get(&format!("{items}/expiring?within_days=91"), Some(t))
            .await
            .status,
        422
    );

    let c0 = app
        .post(
            &format!("{items}/{}/consume", milk["id"]),
            Some(t),
            json!({"remaining_quantity": 1.5, "note": "아침 시리얼에 반 팩 사용"}),
        )
        .await
        .json();
    assert_eq!(c0["quantity"], json!(1.5));
    assert_eq!(c0["initial_quantity"], json!(2.0));
    assert_eq!(c0["status"], "ACTIVE");
    assert_eq!(c0["memo"], "아침 시리얼에 반 팩 사용");

    let c1 = app
        .post(
            &format!("{items}/{}/consume", milk["id"]),
            Some(t),
            json!({"amount": 0.5}),
        )
        .await
        .json();
    assert_eq!(c1["quantity"], json!(1.0));
    assert_eq!(c1["initial_quantity"], json!(2.0));
    assert_eq!(c1["status"], "ACTIVE");

    let both = app
        .post(
            &format!("{items}/{}/consume", milk["id"]),
            Some(t),
            json!({"amount": 0.5, "remaining_quantity": 0.2}),
        )
        .await;
    assert_eq!(both.status, 422);

    let u1 = app
        .patch(
            &format!("{items}/{}", milk["id"]),
            Some(t),
            json!({"quantity": 3.0}),
        )
        .await
        .json();
    assert_eq!(u1["quantity"], json!(3.0));
    assert_eq!(u1["initial_quantity"], json!(3.0));

    let c2 = app
        .post_empty(&format!("{items}/{}/consume", milk["id"]), Some(t))
        .await;
    assert_eq!(c2.status, 200, "{}", c2.text());
    let c2 = c2.json();
    assert_eq!(c2["quantity"], json!(0.0));
    assert_eq!(c2["status"], "CONSUMED");

    let d1 = app
        .post_empty(&format!("{items}/{}/discard", pasta["id"]), Some(t))
        .await
        .json();
    assert_eq!(d1["status"], "DISCARDED");

    let acts = app
        .get(&format!("/api/v1/households/{hh}/activities"), Some(t))
        .await
        .json();
    let list = acts["items"].as_array().unwrap();
    let actions: Vec<&str> = list
        .iter()
        .map(|a| a["action_type"].as_str().unwrap())
        .collect();
    assert!(actions.contains(&"DISCARDED"));
    assert!(actions.contains(&"CONSUMED"));
    assert!(actions.contains(&"CREATED"));
    let consumed = list
        .iter()
        .find(|a| a["action_type"] == "CONSUMED")
        .unwrap();
    assert_eq!(consumed["actor_nickname"], "민수");
    // Phase 36: 묶음별 차감 내역(lots) 추가
    let milk_lot = milk["lots"][0]["id"].clone();
    assert_eq!(
        consumed["detail"],
        json!({"name": "서울우유 1L", "consumed": 3.0, "remaining": 0.0, "unit": "팩",
               "lots": [{"lot_id": milk_lot, "consumed": 3.0, "remaining": 0.0}]})
    );
    assert_eq!(
        keys(consumed),
        [
            "id",
            "household_id",
            "actor_user_id",
            "actor_nickname",
            "entity_type",
            "entity_id",
            "action_type",
            "detail",
            "created_at"
        ]
    );

    // 활동 커서 페이지네이션
    let page1 = app
        .get(
            &format!("/api/v1/households/{hh}/activities?limit=2"),
            Some(t),
        )
        .await
        .json();
    assert_eq!(page1["items"].as_array().unwrap().len(), 2);
    let cursor = page1["next_cursor"].as_i64().unwrap();
    assert_eq!(cursor, page1["items"][1]["id"].as_i64().unwrap());
    let page2 = app
        .get(
            &format!("/api/v1/households/{hh}/activities?limit=100&cursor={cursor}"),
            Some(t),
        )
        .await
        .json();
    assert!(page2["items"][0]["id"].as_i64().unwrap() < cursor);
    assert_eq!(page2["next_cursor"], Value::Null);

    // Phase 217: `item_id` 를 주면 그 품목의 기록만(커서와 함께 써도 됨)
    let all = app
        .get(
            &format!("/api/v1/households/{hh}/activities?limit=100"),
            Some(t),
        )
        .await
        .json();
    let all_items = all["items"].as_array().unwrap();
    let one = all_items
        .iter()
        .find(|a| a["entity_type"] == "ITEM")
        .expect("an item activity");
    let item_id = one["entity_id"].as_i64().unwrap();
    let only = app
        .get(
            &format!("/api/v1/households/{hh}/activities?limit=100&item_id={item_id}"),
            Some(t),
        )
        .await
        .json();
    let only_items = only["items"].as_array().unwrap();
    assert!(!only_items.is_empty() && only_items.len() < all_items.len());
    assert!(
        only_items
            .iter()
            .all(|a| a["entity_type"] == "ITEM" && a["entity_id"] == item_id)
    );
    let newest = only_items[0]["id"].as_i64().unwrap();
    let older = app
        .get(
            &format!(
                "/api/v1/households/{hh}/activities?limit=100&item_id={item_id}&cursor={newest}"
            ),
            Some(t),
        )
        .await
        .json();
    assert_eq!(
        older["items"].as_array().unwrap().len(),
        only_items.len() - 1
    );
    assert_eq!(
        app.get(
            &format!("/api/v1/households/{hh}/activities?limit=0"),
            Some(t)
        )
        .await
        .status,
        422
    );

    // 삭제 + 404
    let r = app
        .delete(&format!("{items}/{}", pasta["id"]), Some(t))
        .await;
    assert_eq!(r.json(), json!({"status": "ok"}));
    let r = app.get(&format!("{items}/{}", pasta["id"]), Some(t)).await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "ITEM_NOT_FOUND");
}

#[tokio::test]
async fn item_photo_upload_and_registration() {
    let app = TestApp::new().await;
    let (uid, t) = app.seed_user("사진테스터", None).await;
    let hh = app.seed_household(uid, "사진 테스트집").await;
    let t = t.as_str();
    let loc = app
        .post(
            &format!("/api/v1/households/{hh}/locations"),
            Some(t),
            json!({"name": "냉장실", "storage_type": "FRIDGE"}),
        )
        .await
        .json();
    let url = format!("/api/v1/households/{hh}/items/photo-upload-url");

    let bad = app
        .post(
            &url,
            Some(t),
            json!({"detail_size_bytes": 100000, "thumb_size_bytes": 150000, "content_type": "image/webp"}),
        )
        .await;
    assert_eq!(bad.status, 422);
    let bad = app
        .post(
            &url,
            Some(t),
            json!({"detail_size_bytes": 1, "thumb_size_bytes": 1, "content_type": "image/png"}),
        )
        .await;
    assert_eq!(bad.status, 422);

    let urls = app
        .post(
            &url,
            Some(t),
            json!({"detail_size_bytes": 2048, "thumb_size_bytes": 512, "content_type": "image/webp"}),
        )
        .await;
    assert_eq!(urls.status, 200);
    let urls = urls.json();
    let dkey = urls["detail_image_key"].as_str().unwrap();
    let tkey = urls["thumb_image_key"].as_str().unwrap();
    assert!(dkey.ends_with("_detail.webp"));
    assert!(tkey.ends_with("_thumb.webp"));
    assert_eq!(urls["expires_in_seconds"], 300);
    assert_eq!(
        urls["detail_upload_url"],
        format!("/api/v1/media/upload/{dkey}")
    );

    // Phase 259: 조각 목록까지 검사하므로 조각 하나(이름 + 크기 + 내용)를 갖춘 바이트를 쓴다
    let detail_bytes = b"RIFF\x12\x00\x00\x00WEBPVP8 \x06\x00\x00\x00detail";
    let thumb_bytes = b"RIFF\x12\x00\x00\x00WEBPVP8 \x06\x00\x00\x00thumb\x00";
    let up = put_bytes(
        &app,
        urls["detail_upload_url"].as_str().unwrap(),
        t,
        detail_bytes,
    )
    .await;
    assert_eq!(up.status, 200, "{}", up.text());
    assert_eq!(up.json(), json!({"image_key": dkey, "status": "uploaded"}));
    let up = put_bytes(
        &app,
        urls["thumb_upload_url"].as_str().unwrap(),
        t,
        thumb_bytes,
    )
    .await;
    assert_eq!(up.status, 200);

    let item = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(t),
            json!({
                "location_id": loc["id"], "name": "방울토마토", "category": "FRESH",
                "quantity": 1, "unit": "팩", "detail_image_key": dkey, "thumb_image_key": tkey
            }),
        )
        .await;
    assert_eq!(item.status, 201, "{}", item.text());
    let item = item.json();
    assert_eq!(item["detail_image_key"], dkey);
    assert_eq!(item["thumb_image_key"], tkey);
    assert!(item["detail_image_url"].as_str().unwrap().ends_with(dkey));
    assert!(item["thumb_image_url"].as_str().unwrap().ends_with(tkey));

    let fetched = app
        .get(item["thumb_image_url"].as_str().unwrap(), Some(t))
        .await;
    assert_eq!(fetched.status, 200);
    assert_eq!(fetched.bytes, thumb_bytes);
    assert_eq!(fetched.headers["content-type"], "image/webp");

    // clear_images → 파일 삭제
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/items/{}", item["id"]),
            Some(t),
            json!({"clear_images": true}),
        )
        .await
        .json();
    assert_eq!(r["detail_image_url"], Value::Null);
    let fetched = app
        .get(item["thumb_image_url"].as_str().unwrap(), Some(t))
        .await;
    assert_eq!(fetched.status, 404);
    assert_eq!(fetched.error_code(), "MEDIA_NOT_FOUND");

    // Phase 62: 사진을 지우면 그 키의 발급 기록도 지워져 다시 올릴 수 없다
    let r = put_bytes(
        &app,
        urls["thumb_upload_url"].as_str().unwrap(),
        t,
        thumb_bytes,
    )
    .await;
    assert_eq!(r.status, 404);
    assert_eq!(r.error_code(), "MEDIA_KEY_NOT_ISSUED");

    // 상한 초과 → 413, 빈 파일 → 400 (새로 발급받은 키)
    let urls = app
        .post(
            &url,
            Some(t),
            json!({"detail_size_bytes": 1, "thumb_size_bytes": 1}),
        )
        .await
        .json();
    let big = vec![0u8; 100 * 1024 + 1];
    let r = put_bytes(&app, urls["thumb_upload_url"].as_str().unwrap(), t, &big).await;
    assert_eq!(r.status, 413);
    assert_eq!(r.error_code(), "MEDIA_FILE_TOO_LARGE");
    let r = put_bytes(&app, urls["thumb_upload_url"].as_str().unwrap(), t, b"").await;
    assert_eq!(r.status, 400);
    assert_eq!(r.error_code(), "EMPTY_MEDIA_FILE");
}

/// Phase 80: 끝난 품목만 남은 장소의 기본 삭제, 장소 아이콘 지우기, `ETC` 삭제 뒤 기본 카테고리,
/// `냉장고에 넣기` 기한 규칙과 합치기 항목의 장소 검사.
#[tokio::test]
async fn phase80_location_delete_icon_default_category_and_move_rules() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}/locations");
    let items = format!("/api/v1/households/{hh}/items");
    let tree = app
        .get(&format!("{base}?format=tree"), Some(t))
        .await
        .json();
    let fridge = find(&tree, "주방 냉장고").clone();
    let cold = find(&fridge["children"], "냉장실").clone();

    // 아이콘: 설정 → 보내지 않으면 유지 → null 로 지움
    let shelf = app
        .post(
            &base,
            Some(t),
            json!({"parent_id": cold["id"], "name": "야채칸", "storage_type": "FRIDGE", "icon": "eco"}),
        )
        .await
        .json();
    let shelf_id = shelf["id"].as_i64().unwrap();
    assert_eq!(shelf["icon"], "eco");
    let r = app
        .patch(
            &format!("{base}/{shelf_id}"),
            Some(t),
            json!({"name": "채소칸"}),
        )
        .await;
    assert_eq!(r.json()["icon"], "eco", "{}", r.text());
    let r = app
        .patch(
            &format!("{base}/{shelf_id}"),
            Some(t),
            json!({"icon": null}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["icon"], Value::Null);

    // 끝난 품목만 있는 장소는 기본 삭제 가능, 기록은 상위 장소로 옮겨져 남음
    let item = app
        .post(
            &items,
            Some(t),
            json!({"location_id": shelf_id, "name": "시금치", "quantity": 1, "unit": "단"}),
        )
        .await
        .json();
    let item_id = item["id"].as_i64().unwrap();
    let r = app
        .delete(&format!("{base}/{shelf_id}?strategy=restrict"), Some(t))
        .await;
    assert_eq!(
        r.error_code(),
        "LOCATION_NOT_EMPTY",
        "active items still block"
    );
    app.post_empty(&format!("{items}/{item_id}/discard"), Some(t))
        .await;
    let r = app
        .delete(&format!("{base}/{shelf_id}?strategy=restrict"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let kept = app.get(&format!("{items}/{item_id}"), Some(t)).await;
    assert_eq!(kept.status, 200, "{}", kept.text());
    assert_eq!(kept.json()["status"], "DISCARDED");
    assert_eq!(kept.json()["location_id"], cold["id"]);

    // ETC 를 지운 뒤 카테고리 없이 등록 → 첫 카테고리로 대체
    let cats = app
        .get(&format!("/api/v1/households/{hh}/categories"), Some(t))
        .await
        .json();
    let etc = cats
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["code"] == "ETC")
        .unwrap()["id"]
        .as_i64()
        .unwrap();
    let r = app
        .delete(
            &format!("/api/v1/households/{hh}/categories/{etc}"),
            Some(t),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .post(
            &items,
            Some(t),
            json!({"location_id": cold["id"], "name": "두부", "quantity": 1, "unit": "모"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_ne!(r.json()["category"], "ETC");
    let shop = format!("/api/v1/households/{hh}/shopping-items");
    let r = app.post(&shop, Some(t), json!({"name": "계란"})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let egg = r.json()["id"].as_i64().unwrap();
    // 없는 다른 코드는 여전히 400
    let r = app
        .post(&shop, Some(t), json!({"name": "콩", "category": "NOPE"}))
        .await;
    assert_eq!(r.status, 400);

    // 냉장고에 넣기: 새 품목 항목의 NONE + 기한은 422, 합치기 항목은 장소 id 를 검사하지 않음
    let mv = format!("{shop}/move-to-inventory");
    let r = app
        .post(
            &mv,
            Some(t),
            json!({"items": [{"shopping_item_id": egg, "location_id": cold["id"],
                              "expiry_type": "NONE", "expiry_date": "2030-01-01"}]}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let tofu = app.get(&format!("{items}?q=두부"), Some(t)).await.json()[0]["id"]
        .as_i64()
        .unwrap();
    let r = app
        .post(&shop, Some(t), json!({"name": "두부", "unit": "모"}))
        .await;
    let tofu_shop = r.json()["id"].as_i64().unwrap();
    let r = app
        .post(
            &mv,
            Some(t),
            json!({"items": [{"shopping_item_id": tofu_shop, "location_id": 999_999,
                              "merge_into_item_id": tofu}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
}

/// Phase 86: 정렬 순서를 보내지 않은 새 장소는 같은 상위의 마지막 + 1, `cascade` 삭제는 끝난 품목(통계 기록)을
/// 트리 밖으로 옮겨 남기고, 마지막 보관 장소는 `409 LAST_LOCATION`.
#[tokio::test]
async fn phase86_location_sort_order_cascade_keeps_history_last_location() {
    let app = TestApp::new().await;
    let (t, hh) = app.seed_owner_household().await;
    let t = t.as_str();
    let base = format!("/api/v1/households/{hh}/locations");
    let items = format!("/api/v1/households/{hh}/items");
    let flat = app
        .get(&format!("{base}?format=flat"), Some(t))
        .await
        .json();
    let root_max = flat
        .as_array()
        .unwrap()
        .iter()
        .filter(|l| l["parent_id"].is_null())
        .map(|l| l["sort_order"].as_i64().unwrap())
        .max()
        .unwrap();
    let veranda = app
        .post(
            &base,
            Some(t),
            json!({"name": "베란다", "storage_type": "CUSTOM"}),
        )
        .await
        .json();
    assert_eq!(veranda["sort_order"], root_max + 1);
    let veranda_id = veranda["id"].as_i64().unwrap();
    let shelf = app
        .post(
            &base,
            Some(t),
            json!({"name": "선반", "parent_id": veranda_id}),
        )
        .await
        .json();
    assert_eq!(shelf["sort_order"], 0);
    let shelf2 = app
        .post(
            &base,
            Some(t),
            json!({"name": "선반2", "parent_id": veranda_id}),
        )
        .await
        .json();
    assert_eq!(shelf2["sort_order"], 1);
    let explicit = app
        .post(&base, Some(t), json!({"name": "명시", "sort_order": 7}))
        .await
        .json();
    assert_eq!(explicit["sort_order"], 7);

    // 선반에 진행 중 1개 + 소비 1개
    let shelf_id = shelf["id"].as_i64().unwrap();
    let mk = |name: &str| json!({"location_id": shelf_id, "name": name, "quantity": 1});
    let active = app.post(&items, Some(t), mk("진행중")).await.json()["id"]
        .as_i64()
        .unwrap();
    let done = app.post(&items, Some(t), mk("다씀")).await.json()["id"]
        .as_i64()
        .unwrap();
    let r = app
        .post(&format!("{items}/{done}/consume"), Some(t), json!({}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    let r = app
        .delete(&format!("{base}/{veranda_id}?strategy=cascade"), Some(t))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(
        app.get(&format!("{items}/{active}"), Some(t)).await.status,
        404
    );
    let kept = app.get(&format!("{items}/{done}"), Some(t)).await;
    assert_eq!(kept.status, 200, "{}", kept.text());
    assert_eq!(kept.json()["status"], "CONSUMED");
    let flat = app
        .get(&format!("{base}?format=flat"), Some(t))
        .await
        .json();
    let kept_loc = kept.json()["location_id"].as_i64().unwrap();
    assert!(flat.as_array().unwrap().iter().any(|l| l["id"] == kept_loc));

    // 마지막 보관 장소: 다른 장소를 모두 지운 뒤
    let mut ids: Vec<(i64, bool)> = flat
        .as_array()
        .unwrap()
        .iter()
        .map(|l| (l["id"].as_i64().unwrap(), l["parent_id"].is_null()))
        .collect();
    ids.sort();
    let roots: Vec<i64> = ids.iter().filter(|(_, r)| *r).map(|(i, _)| *i).collect();
    for id in &roots[1..] {
        let r = app
            .delete(&format!("{base}/{id}?strategy=cascade"), Some(t))
            .await;
        assert_eq!(r.status, 200, "{}", r.text());
    }
    let r = app
        .delete(&format!("{base}/{}?strategy=cascade", roots[0]), Some(t))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "LAST_LOCATION");
}
