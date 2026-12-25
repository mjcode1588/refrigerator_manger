//! Phase 243: 서버와 워커가 거울처럼 가진 순수 함수의 입력→기대값 고정.
//! 표는 `tests/fixtures/phase243_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase243_worker.py`)와 같이 읽는다. 한쪽만 고치면 그쪽
//! 테스트가 깨진다 — 표를 바꿀 때는 두 구현을 같이 바꾼다.

use fridge_server::ai::agent::{
    InventoryRow, amount_insufficient, parse_amount, sort_by_urgency, urgency_score,
};
use fridge_server::ai::menu_history::{cook_time_exceeds, normalize_title, titles_overlap};
use serde_json::Value;

fn cases(key: &str, at_least: usize) -> Vec<Value> {
    let all: Value = serde_json::from_str(include_str!("fixtures/phase243_cases.json")).unwrap();
    let rows = all[key].as_array().unwrap().clone();
    assert!(rows.len() >= at_least, "{key}: {}", rows.len());
    rows
}

fn close(a: f64, b: f64) -> bool {
    a == b || (a - b).abs() <= 1e-9 * a.abs().max(b.abs())
}

#[test]
fn parse_amount_matches_the_shared_fixture() {
    for row in cases("parse_amount", 80) {
        let text = row["text"].as_str().unwrap();
        let got = parse_amount(text);
        match &row["expected"] {
            Value::Null => assert_eq!(got, None, "{text:?}"),
            want => {
                let (value, unit) = got.unwrap_or_else(|| panic!("{text:?} → None"));
                assert!(
                    close(value, want["value"].as_f64().unwrap()),
                    "{text:?} → {value}"
                );
                assert_eq!(unit, want["unit"].as_str().unwrap(), "{text:?}");
            }
        }
    }
}

#[test]
fn amount_insufficient_matches_the_shared_fixture() {
    for row in cases("amount_insufficient", 40) {
        let got = amount_insufficient(
            row["required"].as_str().unwrap(),
            row["quantity"].as_f64(),
            row["unit"].as_str().unwrap(),
        );
        assert_eq!(got, row["expected"].as_bool().unwrap(), "{row}");
    }
}

#[test]
fn cook_time_exceeds_matches_the_shared_fixture() {
    for row in cases("cook_time_exceeds", 40) {
        let got = cook_time_exceeds(row["cook"].as_i64(), row["max"].as_i64());
        assert_eq!(got, row["expected"].as_bool().unwrap(), "{row}");
    }
}

#[test]
fn normalize_title_matches_the_shared_fixture() {
    for row in cases("normalize_title", 60) {
        let title = row["title"].as_str().unwrap();
        assert_eq!(
            normalize_title(title),
            row["expected"].as_str().unwrap(),
            "{title:?}"
        );
    }
}

#[test]
fn titles_overlap_matches_the_shared_fixture() {
    for row in cases("titles_overlap", 30) {
        let a = normalize_title(row["a"].as_str().unwrap());
        let b = normalize_title(row["b"].as_str().unwrap());
        let want = row["expected"].as_bool().unwrap();
        assert_eq!(titles_overlap(&a, &b), want, "{row}");
        assert_eq!(titles_overlap(&b, &a), want, "뒤집어도 같아야 한다: {row}");
    }
}

#[test]
fn urgency_score_matches_the_shared_fixture() {
    for row in cases("urgency_score", 70) {
        let got = urgency_score(
            row["days"].as_i64(),
            row["opened"].as_bool().unwrap(),
            row["storage_type"].as_str(),
        );
        assert_eq!(i64::from(got), row["expected"].as_i64().unwrap(), "{row}");
    }
}

#[test]
fn sort_by_urgency_matches_the_shared_fixture() {
    for case in cases("sort_by_urgency", 12) {
        let mut rows: Vec<InventoryRow> = case["rows"]
            .as_array()
            .unwrap()
            .iter()
            .map(|r| InventoryRow {
                id: r["id"].as_i64().unwrap(),
                days_until_expiry: r["days_until_expiry"].as_i64(),
                opened: r["opened"].as_bool().unwrap(),
                storage_type: r["storage_type"].as_str().map(String::from),
                ..InventoryRow::default()
            })
            .collect();
        sort_by_urgency(&mut rows);
        let got: Vec<Value> = rows
            .iter()
            .map(|r| serde_json::json!([r.id, r.days_until_expiry, r.opened, r.storage_type]))
            .collect();
        assert_eq!(
            Value::Array(got),
            case["expected_order"],
            "{}",
            case["rows"]
        );
    }
}
