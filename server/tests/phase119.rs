//! Phase 119: 로그·개인정보 — 오류 원문 가림 규칙, OpenAI 오류 본문 길이 제한, 패닉 내용.

use fridge_server::ai::agent::scrub_error_hint;
use fridge_server::ai::llm::{OPENAI_ERROR_MESSAGE_MAX_CHARS, openai_status_error};

#[test]
fn scrub_masks_gemini_and_masked_openai_keys() {
    let gemini = "API key not valid: AIzaSyA1234567890abcdefghijklmn. Please pass a valid API key.";
    let out = scrub_error_hint(gemini, 200);
    assert!(!out.contains("AIza"), "{out}");
    assert!(out.contains("[REDACTED]"), "{out}");

    let openai = "Incorrect API key provided: sk-proj-****abcd. You can find your API key at ...";
    let out = scrub_error_hint(openai, 200);
    assert!(!out.contains("sk-proj"), "{out}");
    assert!(!out.contains("abcd"), "{out}");
    assert!(out.contains("[REDACTED]"), "{out}");

    // 예전 형식(가리지 않은 키·Bearer)도 그대로 가린다.
    let out = scrub_error_hint("Bearer abc.def sk-abcdefghijkl", 200);
    assert!(
        !out.contains("abc.def") && !out.contains("sk-abcdefghijkl"),
        "{out}"
    );
    // 일반 문장은 바꾸지 않는다.
    assert_eq!(
        scrub_error_hint("Request timed out.", 200),
        "Request timed out."
    );
}

#[test]
fn scrub_truncates_to_max_len() {
    let long = "x".repeat(2000);
    let out = scrub_error_hint(&long, 500);
    assert_eq!(out.chars().count(), 500);
    assert!(out.ends_with("..."));
}

#[test]
fn openai_status_error_truncates_non_json_body() {
    let html = format!("<html><body>{}</body></html>", "프록시 오류 ".repeat(500));
    let e = openai_status_error(502, &html);
    let prefix = "Error code: 502 - ";
    assert!(e.message.starts_with(prefix), "{}", e.message);
    let msg = &e.message[prefix.len()..];
    assert_eq!(msg.chars().count(), OPENAI_ERROR_MESSAGE_MAX_CHARS);
    assert!(msg.ends_with("..."));
    assert_eq!(e.type_name, "OpenAIAPIError");

    // 짧은 JSON 오류 메시지는 그대로.
    let e = openai_status_error(401, r#"{"error":{"message":"bad key"}}"#);
    assert_eq!(e.message, "Error code: 401 - bad key");
}

#[test]
fn panic_message_extracts_str_and_string_payloads() {
    let p: Box<dyn std::any::Any + Send> = Box::new("boom");
    assert_eq!(fridge_server::panic_message(p.as_ref()), "boom");
    let p: Box<dyn std::any::Any + Send> = Box::new(String::from("owned boom"));
    assert_eq!(fridge_server::panic_message(p.as_ref()), "owned boom");
    let p: Box<dyn std::any::Any + Send> = Box::new(42_u8);
    assert_eq!(fridge_server::panic_message(p.as_ref()), "unknown panic");
}
