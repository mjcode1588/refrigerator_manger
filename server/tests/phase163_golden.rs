//! Phase 163: 재료 매칭·메뉴 종류·기본 양념 정답 세트(`tests/data/*.json`).
//! Python 워커(`legacy/fastapi-server/tests/test_phase163_worker_golden.py`)도 바이트까지 같은 파일로
//! 같은 판정을 확인하므로, 두 쪽이 모두 통과하면 Rust·Python 결과가 모든 쌍에서 같다
//! (판정 보류 `skip` 쌍은 `current` 값으로 비교).

use std::path::Path;

use fridge_server::ai::agent::match_pantry_staple;
use fridge_server::ai::ingredient_match::{classify_dish_type, match_score};
use serde_json::Value;

fn load(name: &str) -> (String, Value) {
    let root = Path::new(env!("CARGO_MANIFEST_DIR"));
    let text = std::fs::read_to_string(root.join("tests/data").join(name)).unwrap();
    let python =
        std::fs::read_to_string(root.join("../legacy/fastapi-server/tests/data").join(name))
            .unwrap();
    assert_eq!(text, python, "{name}: 서버·워커 정답 세트가 달라요");
    let value = serde_json::from_str(&text).unwrap();
    (text, value)
}

fn s<'a>(v: &'a Value, key: &str) -> &'a str {
    v[key].as_str().unwrap_or_else(|| panic!("{key}: {v}"))
}

#[test]
fn ingredient_match_golden_set() {
    let (_, golden) = load("ingredient_match_golden.json");
    let pairs = golden["pairs"].as_array().unwrap();
    assert!(pairs.len() >= 200, "{}", pairs.len());
    let (mut total, mut correct, mut skipped) = (0, 0, 0);
    let mut false_pos = Vec::new();
    let mut false_neg = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for p in pairs {
        let (req, inv) = (s(p, "required"), s(p, "inventory"));
        assert!(seen.insert((req, inv)), "중복 쌍 {req} ↔ {inv}");
        let got = match_score(req, inv).is_some();
        if p["skip"].as_bool() == Some(true) {
            skipped += 1;
            assert!(p["skip_reason"].is_string(), "{p}");
            assert_eq!(Some(got), p["current"].as_bool(), "보류 쌍 {req} ↔ {inv}");
            continue;
        }
        total += 1;
        let expect = p["expect"].as_bool().unwrap();
        if got == expect {
            correct += 1;
        } else if got {
            false_pos.push(format!("{req} ↔ {inv}"));
        } else {
            false_neg.push(format!("{req} ↔ {inv}"));
        }
    }
    println!(
        "재료 매칭 정답 세트: {correct}/{total} (보류 {skipped}), 잘못 맞춤 {false_pos:?}, 놓침 {false_neg:?}"
    );
    assert!(skipped * 20 <= pairs.len(), "보류가 5%를 넘어요: {skipped}");
    assert!(
        false_pos.is_empty() && false_neg.is_empty(),
        "{false_pos:?} {false_neg:?}"
    );
    assert_eq!(correct, total);
}

#[test]
fn pantry_staple_golden_set() {
    let (_, golden) = load("ingredient_match_golden.json");
    let rows = golden["pantry_staples"].as_array().unwrap();
    assert!(rows.len() >= 30);
    let wrong: Vec<String> = rows
        .iter()
        .filter_map(|r| {
            let name = s(r, "name");
            let got = match_pantry_staple(Some(name));
            (got != r["expect"].as_str()).then(|| format!("{name}: {got:?}"))
        })
        .collect();
    assert!(wrong.is_empty(), "{wrong:?}");
}

#[test]
fn dish_type_golden_set() {
    let (_, golden) = load("dish_type_golden.json");
    let rows = golden["titles"].as_array().unwrap();
    assert!(rows.len() >= 120);
    let wrong: Vec<String> = rows
        .iter()
        .filter_map(|r| {
            let title = s(r, "title");
            let got = classify_dish_type(title);
            (got != s(r, "expect")).then(|| format!("{title}: {got} (정답 {})", s(r, "expect")))
        })
        .collect();
    assert!(wrong.is_empty(), "{wrong:?}");
}
