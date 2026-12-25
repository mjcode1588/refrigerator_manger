//! Phase 238: 웹검색 참고 표시 겹쳐 쓰기 막기, 주소 권한부(호스트) 검사.
//! 표는 `tests/fixtures/phase238_cases.json` 하나를 워커 테스트
//! (`legacy/fastapi-server/tests/test_phase238_worker.py`)와 같이 읽는다.

use fridge_server::ai::agent::*;
use serde_json::Value;

fn cases() -> Value {
    serde_json::from_str(include_str!("fixtures/phase238_cases.json")).unwrap()
}

fn text(v: &Value) -> Option<String> {
    v.as_str().map(String::from)
}

#[test]
fn url_table_matches_the_shared_fixture() {
    let cases = cases();
    let rows = cases["url_cases"].as_array().unwrap();
    assert!(rows.len() >= 70);
    for row in rows {
        let url = row["url"].as_str().unwrap();
        assert_eq!(
            sanitize_url(Some(url)),
            text(&row["strict"]),
            "strict {url:?}"
        );
        assert_eq!(
            sanitize_recipe_url(Some(url)),
            text(&row["recipe"]),
            "recipe {url:?}"
        );
    }
    assert_eq!(sanitize_url(None), None);
    assert_eq!(sanitize_recipe_url(None), None);
}

#[test]
fn userinfo_and_backslash_tricks_are_rejected() {
    for bad in [
        "https://www.10000recipe.com@evil.example/x",
        "https://evil.example\\@www.youtube.com/",
        "https://www.youtube.com\\.evil.example/",
        "http://www.10000recipe.com@evil.example/x",
    ] {
        assert_eq!(sanitize_url(Some(bad)), None, "{bad}");
        assert_eq!(sanitize_recipe_url(Some(bad)), None, "{bad}");
    }
}

#[test]
fn hosts_the_app_itself_links_to_still_pass() {
    for ok in [
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        "https://www.youtube.com/results?search_query=%EA%B9%80%EC%B9%98%EC%B0%8C%EA%B0%9C",
        "https://youtu.be/dQw4w9WgXcQ",
        "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
        "https://www.10000recipe.com/recipe/list.html?q=%EB%91%90%EB%B6%80",
        "https://search.shopping.naver.com/search/all?query=%EB%8C%80%ED%8C%8C",
        "https://www.coupang.com/np/search?q=%EB%8C%80%ED%8C%8C",
        "https://emart.ssg.com/search.ssg?query=%EC%96%91%ED%8C%8C",
        "https://www.kurly.com/search?sword=%EB%91%90%EB%B6%80",
        "https://vertexaisearch.cloud.google.com/grounding-api-redirect/AbC_dEf-123",
    ] {
        assert_eq!(sanitize_url(Some(ok)).as_deref(), Some(ok));
        assert_eq!(sanitize_recipe_url(Some(ok)).as_deref(), Some(ok));
    }
}

#[test]
fn bracket_table_matches_the_shared_fixture() {
    let cases = cases();
    let rows = cases["bracket_cases"].as_array().unwrap();
    assert!(rows.len() >= 10);
    for row in rows {
        let input = row["input"].as_str().unwrap();
        let expected = row["output"].as_str().unwrap();
        assert_eq!(strip_marker_brackets(input), expected, "{input:?}");
        let wrapped = wrap_research(input);
        assert_eq!(
            wrapped,
            format!("{RESEARCH_BLOCK_START}\n{expected}\n{RESEARCH_BLOCK_END}")
        );
        assert_eq!(
            wrapped.matches(RESEARCH_BLOCK_START).count(),
            1,
            "{input:?}"
        );
        assert_eq!(wrapped.matches(RESEARCH_BLOCK_END).count(), 1, "{input:?}");
        assert_eq!(wrapped.matches("<<<").count(), 2, "{input:?}");
        assert_eq!(wrapped.matches(">>>").count(), 2, "{input:?}");
    }
}

#[test]
fn nested_markers_never_survive() {
    // 겹친 시작, 겹친 끝, 세 겹, 지워지는 글로 갈라 쓴 표시
    let start = RESEARCH_BLOCK_START;
    let end = RESEARCH_BLOCK_END;
    let split_at = |marker: &str, at: usize, inner: &str| {
        let chars: Vec<char> = marker.chars().collect();
        let head: String = chars[..at].iter().collect();
        let tail: String = chars[at..].iter().collect();
        format!("{head}{inner}{tail}")
    };
    let mut inputs = vec![];
    for marker in [start, end] {
        for inner in [start, end] {
            for at in 0..=marker.chars().count() {
                let once = split_at(marker, at, inner);
                inputs.push(split_at(marker, at, &once));
                inputs.push(once);
            }
        }
    }
    inputs.push(format!("a{end}{end}b{start}{start}c"));
    assert!(inputs.len() > 100);
    for input in inputs {
        let body = strip_marker_brackets(&input);
        assert!(!body.contains("<<<") && !body.contains(">>>"), "{input:?}");
        assert!(!body.contains(start) && !body.contains(end), "{input:?}");
        let wrapped = wrap_research(&input);
        assert_eq!(wrapped.matches(start).count(), 1, "{input:?}");
        assert_eq!(wrapped.matches(end).count(), 1, "{input:?}");
        assert!(
            wrapped.starts_with(&format!("{start}\n")) && wrapped.ends_with(&format!("\n{end}"))
        );
    }
    // 평범한 글은 그대로
    let plain = "두부 1모 < 2,000원, 평점 4.5 >> 좋아요 <b>굵게</b>";
    assert_eq!(strip_marker_brackets(plain), plain);
}
