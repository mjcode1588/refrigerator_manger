//! Phase 109 — 텍스트 입력 정규화(NFC·보이지 않는 문자·제어 문자), AI 장보기 수량 규칙, 날짜 범위,
//! 카테고리 이름 대소문자, 공백 제거 순서. Phase 108 — 사진 업로드 주소 발급 한도 설정.

mod common;

use common::{TestApp, TestResponse};
use fridge_server::params;
use serde_json::{Value, json};

/// "우유" (NFD: 초성·중성 낱자).
const MILK_NFD: &str = "\u{110B}\u{116E}\u{110B}\u{1172}";
const MILK_NFC: &str = "우유";

fn app_settings(s: &mut fridge_server::config::Settings) {
    s.rate_limit_enabled = false;
}

fn assert_422(r: &TestResponse, loc: Value, err_type: &str) {
    assert_eq!(r.status, 422, "{}", r.text());
    let body = r.json();
    let d = &body["detail"][0];
    assert_eq!(d["loc"], loc, "{body}");
    assert_eq!(d["type"], err_type, "{body}");
}

async fn first_location(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let id = tx
        .scalar_i64(
            "SELECT id FROM storage_locations WHERE household_id = $1 ORDER BY id LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

async fn exec(app: &TestApp, sql: &str, p: Vec<fridge_server::db::Value>) {
    let mut tx = app.state.db.begin().await.unwrap();
    tx.execute(sql, p).await.unwrap();
    tx.commit().await.unwrap();
}

/// 가장 최근 진단 기록 (app_version, device_model, android_version, summary, payload_text).
async fn latest_diagnostic(app: &TestApp) -> Vec<Option<String>> {
    let mut tx = app.state.db.begin().await.unwrap();
    let row = tx
        .fetch_one(
            "SELECT app_version, device_model, android_version, summary, payload_text              FROM diagnostic_reports ORDER BY id DESC LIMIT 1",
            params![],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    [
        "app_version",
        "device_model",
        "android_version",
        "summary",
        "payload_text",
    ]
    .iter()
    .map(|c| row.get::<Option<String>>(c).unwrap())
    .collect()
}

/// 메뉴 추천 기록 한 건을 직접 만든다 (장보기 추가 대상).
async fn insert_recommendation(app: &TestApp, hh: i64) -> i64 {
    let mut tx = app.state.db.begin().await.unwrap();
    let uid = tx
        .scalar_i64(
            "SELECT user_id FROM household_members WHERE household_id = $1 ORDER BY user_id LIMIT 1",
            params![hh],
        )
        .await
        .unwrap();
    let id = tx
        .insert_returning_id(
            "INSERT INTO menu_recommendations (household_id, requested_by, request_context_json, result_json, model_name) \
             VALUES ($1, $2, '{}', '{}', 'stub') RETURNING id",
            params![hh, uid],
        )
        .await
        .unwrap();
    tx.commit().await.unwrap();
    id
}

fn add_url(hh: i64, rec: i64) -> String {
    format!("/api/v1/households/{hh}/menu-recommendations/{rec}/add-to-shopping")
}

/// 높음: AI 부족 재료 장보기 추가도 `POST /shopping-items` 와 같은 수량 규칙·오류 형식.
#[tokio::test]
async fn ai_add_to_shopping_applies_quantity_rule() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let rec = insert_recommendation(&app, hh).await;
    let url = add_url(hh, rec);

    let too_small = app
        .post(
            &url,
            Some(&t),
            json!({"items": [{"name": "두부", "quantity": 0.001}]}),
        )
        .await;
    assert_422(
        &too_small,
        json!(["body", "items", 0, "quantity"]),
        "greater_than",
    );
    // 같은 값을 장보기 직접 추가로 보내면 같은 type
    let direct = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "두부", "quantity": 0.001}),
        )
        .await;
    assert_422(&direct, json!(["body", "quantity"]), "greater_than");
    assert_eq!(
        direct.json()["detail"][0]["msg"],
        too_small.json()["detail"][0]["msg"]
    );

    let too_big = app
        .post(
            &url,
            Some(&t),
            json!({"items": [{"name": "두부", "quantity": 1e9}]}),
        )
        .await;
    assert_422(
        &too_big,
        json!(["body", "items", 0, "quantity"]),
        "less_than_equal",
    );
    let too_big_str = app
        .post(
            &url,
            Some(&t),
            json!({"items": [{"name": "두부"}, {"name": "대파", "quantity": "100000000"}]}),
        )
        .await;
    assert_422(
        &too_big_str,
        json!(["body", "items", 1, "quantity"]),
        "less_than_equal",
    );

    // 정상 값은 소수 2자리로 반올림(ROUND_HALF_EVEN), 기본값 1.00
    let ok = app
        .post(
            &url,
            Some(&t),
            json!({"items": [
                {"name": "두부", "quantity": 1.005},
                {"name": "대파"},
                {"name": "양파", "quantity": "99999999.99"}
            ]}),
        )
        .await;
    assert_eq!(ok.status, 201, "{}", ok.text());
    let list = app
        .get(&format!("/api/v1/households/{hh}/shopping-items"), Some(&t))
        .await
        .json();
    let qty = |name: &str| -> f64 {
        list.as_array()
            .unwrap()
            .iter()
            .find(|i| i["name"] == name)
            .unwrap_or_else(|| panic!("{name} 없음: {list}"))["quantity"]
            .as_f64()
            .unwrap()
    };
    assert_eq!(qty("두부"), 1.0);
    assert_eq!(qty("대파"), 1.0);
    assert_eq!(qty("양파"), 99_999_999.99);
    // 실패한 요청은 아무것도 넣지 않았다
    assert_eq!(list.as_array().unwrap().len(), 3);
}

/// 중간: NFD 로 붙여 넣은 한글도 NFC 로 저장·비교된다 (장보기 중복, 카테고리 중복, 검색, 길이).
#[tokio::test]
async fn nfd_hangul_is_normalized_to_nfc() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;

    // 장보기: NFD 로 보내면 NFC 로 저장
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": MILK_NFD, "unit": format!("{MILK_NFD}팩")}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["name"], MILK_NFC);
    assert_eq!(r.json()["unit"], "우유팩");

    // AI 장보기 추가: NFC "우유" 는 이미 있는 것으로 건너뜀
    let rec = insert_recommendation(&app, hh).await;
    let add = app
        .post(
            &add_url(hh, rec),
            Some(&t),
            json!({"items": [{"name": MILK_NFC}, {"name": format!(" {MILK_NFD} ")}]}),
        )
        .await;
    assert_eq!(add.status, 201, "{}", add.text());
    assert_eq!(add.json()["added_count"], 0);

    // 정규화 전에 저장된 NFD 행(마이그레이션 없음)도 비교 키는 같다
    exec(
        &app,
        "UPDATE shopping_items SET name = $1 WHERE household_id = $2",
        params![MILK_NFD, hh],
    )
    .await;
    let add = app
        .post(
            &add_url(hh, rec),
            Some(&t),
            json!({"items": [{"name": MILK_NFC}, {"name": "두유"}]}),
        )
        .await;
    assert_eq!(add.status, 201, "{}", add.text());
    assert_eq!(add.json()["added_count"], 1);
    assert_eq!(add.json()["skipped_names"], json!([MILK_NFC]));

    // 카테고리: NFC 로 만든 뒤 NFD 같은 이름은 409
    let cats = format!("/api/v1/households/{hh}/categories");
    let r = app.post(&cats, Some(&t), json!({"name": MILK_NFC})).await;
    assert_eq!(r.status, 201, "{}", r.text());
    let r = app.post(&cats, Some(&t), json!({"name": MILK_NFD})).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "CATEGORY_NAME_DUPLICATE");

    // 품목: NFD 로 저장해도 NFC, 검색어도 정규화
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": format!("서울{MILK_NFD}"), "location_id": loc}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["name"], "서울우유");
    let q = urlencoding::encode(MILK_NFD).into_owned();
    let found = app.get(&format!("{items}?q={q}"), Some(&t)).await;
    assert_eq!(found.status, 200, "{}", found.text());
    assert_eq!(found.json().as_array().unwrap().len(), 1);

    // 길이는 정규화한 값(코드 포인트)으로: NFD 75자(낱자 150개)도 150자 제한 안
    let long_nfd = "\u{1100}\u{1161}".repeat(75);
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": long_nfd, "location_id": loc}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["name"].as_str().unwrap().chars().count(), 75);
}

/// 중간: 폭 없는 공백·BOM·방향 제어만 있는 이름은 빈 값(`string_too_short`), 사이에 낀 것은 지운다.
#[tokio::test]
async fn invisible_characters_are_stripped() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let invisible = "\u{200B}\u{200C}\u{200D}\u{2060}\u{FEFF}\u{202E}\u{2066}";

    let cases: Vec<(String, Value, Value)> = vec![
        (
            format!("/api/v1/households/{hh}/items"),
            json!({"name": invisible, "location_id": loc}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/shopping-items"),
            json!({"name": format!(" {invisible} ")}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/categories"),
            json!({"name": invisible}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/locations"),
            json!({"name": invisible}),
            json!(["body", "name"]),
        ),
        (
            "/api/v1/households".to_string(),
            json!({"name": invisible}),
            json!(["body", "name"]),
        ),
    ];
    for (url, body, loc) in cases {
        let r = app.post(&url, Some(&t), body).await;
        assert_422(&r, loc, "string_too_short");
    }
    let r = app
        .patch(
            "/api/v1/users/me",
            Some(&t),
            json!({"nickname": "\u{FEFF}"}),
        )
        .await;
    assert_422(&r, json!(["body", "nickname"]), "string_too_short");
    let rec = insert_recommendation(&app, hh).await;
    let r = app
        .post(
            &add_url(hh, rec),
            Some(&t),
            json!({"items": [{"name": "\u{200B}"}]}),
        )
        .await;
    assert_422(&r, json!(["body", "items", 0, "name"]), "string_too_short");

    // 사이에 낀 형식 문자는 지우고 저장 → 같은 이름 중복으로 판정
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/items"),
            Some(&t),
            json!({"name": "\u{FEFF}우\u{200B}유 ", "location_id": loc, "memo": "\u{200B}"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["name"], "우유");
    assert_eq!(r.json()["memo"], json!(null));
    let cats = format!("/api/v1/households/{hh}/categories");
    assert_eq!(
        app.post(&cats, Some(&t), json!({"name": "간식류"}))
            .await
            .status,
        201
    );
    let r = app
        .post(&cats, Some(&t), json!({"name": "간\u{200B}식류"}))
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
}

/// 중간: 한 줄 필드의 줄바꿈·제어 문자는 422, 메모·의견 본문은 줄바꿈·탭 허용, 진단은 지우고 저장.
#[tokio::test]
async fn control_characters_in_single_line_fields_are_rejected() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let shopping = format!("/api/v1/households/{hh}/shopping-items");

    let cases: Vec<(String, Value, Value)> = vec![
        (
            items.clone(),
            json!({"name": "우\n유", "location_id": loc}),
            json!(["body", "name"]),
        ),
        (
            items.clone(),
            json!({"name": "우유", "unit": "개\t", "category": "E\u{7}TC", "location_id": loc}),
            json!(["body", "category"]),
        ),
        (
            items.clone(),
            json!({"name": "우유", "location_id": loc, "memo": "벨\u{7}소리"}),
            json!(["body", "memo"]),
        ),
        (
            shopping.clone(),
            json!({"name": "두\t부"}),
            json!(["body", "name"]),
        ),
        (
            shopping.clone(),
            json!({"name": "두부", "unit": "모\u{1B}"}),
            json!(["body", "unit"]),
        ),
        (
            format!("/api/v1/households/{hh}/categories"),
            json!({"name": "간\n식"}),
            json!(["body", "name"]),
        ),
        (
            format!("/api/v1/households/{hh}/locations"),
            json!({"name": "선반\r1"}),
            json!(["body", "name"]),
        ),
        (
            "/api/v1/households".to_string(),
            json!({"name": "우리\n집"}),
            json!(["body", "name"]),
        ),
        (
            "/api/v1/feedback".to_string(),
            json!({"title": "제\n목", "content": "내용"}),
            json!(["body", "title"]),
        ),
        (
            "/api/v1/feedback".to_string(),
            json!({"title": "제목", "content": "내\u{8}용"}),
            json!(["body", "content"]),
        ),
    ];
    for (url, body, loc) in cases {
        let r = app.post(&url, Some(&t), body.clone()).await;
        assert_eq!(r.status, 422, "{url} {body}: {}", r.text());
        let d = &r.json()["detail"][0];
        assert_eq!(d["loc"], loc, "{body}");
        assert_eq!(d["type"], "string_pattern_mismatch", "{body}");
    }
    let r = app
        .patch("/api/v1/users/me", Some(&t), json!({"nickname": "민\n수"}))
        .await;
    assert_422(&r, json!(["body", "nickname"]), "string_pattern_mismatch");
    let r = app
        .patch(
            &format!("/api/v1/households/{hh}/location-settings"),
            Some(&t),
            json!({"region_name": "서울\n강남구"}),
        )
        .await;
    assert_422(
        &r,
        json!(["body", "region_name"]),
        "string_pattern_mismatch",
    );

    // 여러 줄 필드는 줄바꿈·탭 허용, 앞뒤 줄바꿈은 공백 제거로 사라짐
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유\n", "location_id": loc, "memo": "첫째 줄\n둘째\t줄\n"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["name"], "우유");
    assert_eq!(r.json()["memo"], "첫째 줄\n둘째\t줄");
    let r = app
        .post(&shopping, Some(&t), json!({"name": "두부", "memo": "a\nb"}))
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["memo"], "a\nb");
    let r = app
        .post(
            "/api/v1/feedback",
            Some(&t),
            json!({"title": "제목", "content": "첫 줄\n\t둘째 줄"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["content"], "첫 줄\n\t둘째 줄");

    // 진단은 거절하지 않고 제어 문자를 지운다
    let r = app
        .post(
            "/api/v1/diagnostics/reports",
            Some(&t),
            json!({
                "app_version": "0.1.109\u{7}",
                "device_model": "Pixel\u{1B}[0m 9",
                "summary": "요약\r\n둘째",
                "payload_text": "줄1\n\u{1B}[31m줄2\t끝"
            }),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let it = latest_diagnostic(&app).await;
    assert_eq!(it[0].as_deref(), Some("0.1.109"));
    assert_eq!(it[1].as_deref(), Some("Pixel[0m 9"));
    assert_eq!(it[3].as_deref(), Some("요약\n둘째"));
    assert_eq!(it[4].as_deref(), Some("줄1\n[31m줄2\t끝"));
}

/// 중간: 날짜는 1900-01-01~9999-12-31 밖이면 422 (기원전 날짜 PG 500, 0년 저장 방지).
#[tokio::test]
async fn dates_outside_range_are_rejected() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");

    for bad in ["-5000-01-01", "0000-01-01", "1899-12-31"] {
        let r = app
            .post(
                &items,
                Some(&t),
                json!({"name": "우유", "location_id": loc, "expiry_date": bad}),
            )
            .await;
        assert_eq!(r.status, 422, "{bad}: {}", r.text());
        assert_eq!(
            r.json()["detail"][0]["loc"],
            json!(["body", "expiry_date"]),
            "{bad}"
        );
        assert_eq!(r.json()["detail"][0]["type"], "greater_than_equal", "{bad}");
    }
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유", "location_id": loc, "expiry_date": "0000-01-01"}),
        )
        .await;
    assert_422(&r, json!(["body", "expiry_date"]), "greater_than_equal");
    assert_eq!(
        r.json()["detail"][0]["msg"],
        "Input should be greater than or equal to 1900-01-01"
    );
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유", "location_id": loc, "lots": [
                {"quantity": 1, "expiry_date": "2027-01-01"},
                {"quantity": 1, "opened_at": "0001-01-01"}
            ]}),
        )
        .await;
    assert_422(
        &r,
        json!(["body", "lots", 1, "opened_at"]),
        "greater_than_equal",
    );

    // 범위 끝값은 허용
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유", "location_id": loc, "expiry_date": "1900-01-01"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let item = r.json();
    let item_id = item["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{items}/{item_id}"),
            Some(&t),
            json!({"expiry_date": "9999-12-31"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .patch(
            &format!("{items}/{item_id}"),
            Some(&t),
            json!({"expiry_date": "-0001-12-31"}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let r = app
        .patch(
            &format!("{items}/{item_id}"),
            Some(&t),
            json!({"expiry_date": "+10000-01-01"}),
        )
        .await;
    assert_422(&r, json!(["body", "expiry_date"]), "less_than_equal");

    // 묶음 추가·수정·개봉
    let lots = format!("{items}/{item_id}/lots");
    let r = app
        .post(
            &lots,
            Some(&t),
            json!({"quantity": 1, "expiry_date": "-5000-01-01"}),
        )
        .await;
    assert_eq!(r.status, 422, "{}", r.text());
    let lot_id = item["lots"][0]["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{lots}/{lot_id}"),
            Some(&t),
            json!({"expiry_date": "1000-06-01"}),
        )
        .await;
    assert_422(&r, json!(["body", "expiry_date"]), "greater_than_equal");
    let r = app
        .post(
            &format!("{lots}/{lot_id}/open"),
            Some(&t),
            json!({"expiry_date": "0000-01-01"}),
        )
        .await;
    assert_422(&r, json!(["body", "expiry_date"]), "greater_than_equal");

    // 장보기 → 재고 이동 날짜
    let s = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items"),
            Some(&t),
            json!({"name": "두부"}),
        )
        .await
        .json();
    let r = app
        .post(
            &format!("/api/v1/households/{hh}/shopping-items/move-to-inventory"),
            Some(&t),
            json!({"items": [{"shopping_item_id": s["id"], "location_id": loc, "expiry_date": "0000-01-01"}]}),
        )
        .await;
    assert_422(
        &r,
        json!(["body", "items", 0, "expiry_date"]),
        "greater_than_equal",
    );
}

/// 낮음: 카테고리 이름은 대소문자를 무시해 비교한다.
#[tokio::test]
async fn category_names_compare_case_insensitively() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let cats = format!("/api/v1/households/{hh}/categories");

    let snack = app.post(&cats, Some(&t), json!({"name": "Snack"})).await;
    assert_eq!(snack.status, 201, "{}", snack.text());
    let snack_id = snack.json()["id"].as_i64().unwrap();
    let r = app.post(&cats, Some(&t), json!({"name": "snack"})).await;
    assert_eq!(r.status, 409, "{}", r.text());
    assert_eq!(r.error_code(), "CATEGORY_NAME_DUPLICATE");

    let chips = app.post(&cats, Some(&t), json!({"name": "Chips"})).await;
    assert_eq!(chips.status, 201, "{}", chips.text());
    let chips_id = chips.json()["id"].as_i64().unwrap();
    let r = app
        .patch(
            &format!("{cats}/{chips_id}"),
            Some(&t),
            json!({"name": " SNACK "}),
        )
        .await;
    assert_eq!(r.status, 409, "{}", r.text());
    // 자기 자신의 대소문자만 바꾸는 것은 허용
    let r = app
        .patch(
            &format!("{cats}/{snack_id}"),
            Some(&t),
            json!({"name": "snack"}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    assert_eq!(r.json()["name"], "snack");
}

/// 낮음: 공백뿐인 앱 버전·진단 선택 필드는 NULL, 묶음 메모는 공백 제거 후 길이 검사.
#[tokio::test]
async fn trim_before_empty_and_length_checks() {
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;

    let r = app
        .post(
            "/api/v1/feedback",
            Some(&t),
            json!({"title": "제목", "content": "내용", "app_version": "   "}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    assert_eq!(r.json()["app_version"], json!(null));

    let r = app
        .post(
            "/api/v1/diagnostics/reports",
            Some(&t),
            json!({"app_version": "0.1.0", "device_model": "  ", "android_version": " ", "summary": "   ", "payload_text": "ok"}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let it = latest_diagnostic(&app).await;
    assert_eq!(it[1], None);
    assert_eq!(it[2], None);
    assert_eq!(it[3], None);

    // 묶음 메모 200자 + 앞뒤 공백은 허용(공백 제거 뒤 길이), 201자는 422
    let loc = first_location(&app, hh).await;
    let items = format!("/api/v1/households/{hh}/items");
    let memo = format!("  {}  ", "가".repeat(200));
    let r = app
        .post(
            &items,
            Some(&t),
            json!({"name": "우유", "location_id": loc, "lots": [{"quantity": 1, "memo": memo}]}),
        )
        .await;
    assert_eq!(r.status, 201, "{}", r.text());
    let item = r.json();
    assert_eq!(
        item["lots"][0]["memo"].as_str().unwrap().chars().count(),
        200
    );
    let lot_url = format!(
        "{items}/{}/lots/{}",
        item["id"].as_i64().unwrap(),
        item["lots"][0]["id"].as_i64().unwrap()
    );
    let r = app
        .patch(
            &lot_url,
            Some(&t),
            json!({"memo": format!(" {} ", "나".repeat(200))}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .patch(&lot_url, Some(&t), json!({"memo": "다".repeat(201)}))
        .await;
    assert_422(&r, json!(["body", "memo"]), "string_too_long");
    let r = app
        .patch(&lot_url, Some(&t), json!({"memo": "줄\n바꿈"}))
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
}

/// Phase 108: 사진 업로드 주소 발급도 업로드와 같은 설정 한도로 검사한다.
#[tokio::test]
async fn photo_upload_url_respects_media_size_settings() {
    let app = TestApp::with_settings(|s| {
        s.rate_limit_enabled = false;
        s.media_max_detail_bytes = 200 * 1024;
        s.media_max_thumb_bytes = 50 * 1024;
    })
    .await;
    let (t, hh) = app.setup_household().await;
    let url = format!("/api/v1/households/{hh}/items/photo-upload-url");

    let r = app
        .post(
            &url,
            Some(&t),
            json!({"detail_size_bytes": 200 * 1024 + 1, "thumb_size_bytes": 1000}),
        )
        .await;
    assert_422(&r, json!(["body", "detail_size_bytes"]), "less_than_equal");
    assert_eq!(
        r.json()["detail"][0]["msg"],
        "Input should be less than or equal to 204800"
    );
    let r = app
        .post(
            &url,
            Some(&t),
            json!({"detail_size_bytes": 1000, "thumb_size_bytes": 50 * 1024 + 1}),
        )
        .await;
    assert_422(&r, json!(["body", "thumb_size_bytes"]), "less_than_equal");
    let r = app
        .post(
            &url,
            Some(&t),
            json!({"detail_size_bytes": 200 * 1024, "thumb_size_bytes": 50 * 1024}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());

    // 기본 설정(500KB·100KB)은 예전 고정 값과 같다
    let app = TestApp::with_settings(app_settings).await;
    let (t, hh) = app.setup_household().await;
    let url = format!("/api/v1/households/{hh}/items/photo-upload-url");
    let r = app
        .post(
            &url,
            Some(&t),
            json!({"detail_size_bytes": 512_000, "thumb_size_bytes": 102_400}),
        )
        .await;
    assert_eq!(r.status, 200, "{}", r.text());
    let r = app
        .post(
            &url,
            Some(&t),
            json!({"detail_size_bytes": 512_001, "thumb_size_bytes": 102_400}),
        )
        .await;
    assert_422(&r, json!(["body", "detail_size_bytes"]), "less_than_equal");
}
