//! LLM HTTP 클라이언트 테스트: Gemini REST (`tests/ai/test_phase24_gemini_client.py` 포팅) 와
//! OpenAI Chat Completions 구조화 호출. httpx.MockTransport 대신 로컬 mock HTTP 서버를 사용한다.

mod ai_support;
mod common;

use serde_json::{Value, json};

use ai_support::{MockReply, MockServer, Recorded, local_http};
use fridge_server::ai::llm::{GeminiClient, GeminiRequest, MENU_OUTPUT_GEMINI_SCHEMA};
use fridge_server::ai::schema::AgentOutput;

const API_KEY: &str = "gm-secret-key";

fn ok_payload(text: &str, grounded: bool) -> Value {
    let mut candidate = json!({
        "content": {"parts": [{"text": "내부 사고", "thought": true}, {"text": text}]}
    });
    if grounded {
        candidate["groundingMetadata"] = json!({
            "webSearchQueries": ["김치찌개 레시피", "김치찌개 유튜브", "김치찌개 레시피"],
            "groundingChunks": [
                {"web": {"uri": "https://www.10000recipe.com/recipe/1", "title": "만개"}},
                {"web": {"uri": "https://www.youtube.com/watch?v=AbCdEfGhI_-"}}
            ]
        });
    }
    json!({
        "candidates": [candidate],
        "usageMetadata": {
            "promptTokenCount": 1200,
            "candidatesTokenCount": 300,
            "thoughtsTokenCount": 50,
            "totalTokenCount": 1550
        }
    })
}

fn ok(v: Value) -> MockReply {
    Some((200, "application/json", v.to_string()))
}

fn client(server: &MockServer, fallback: &[&str]) -> GeminiClient {
    GeminiClient {
        api_key: API_KEY.into(),
        model: "gemini-3.8-flash".into(),
        fallback_models: fallback.iter().map(|s| s.to_string()).collect(),
        timeout_seconds: 5.0,
        thinking_budget: 0,
        max_output_tokens: 4000,
        base_url: format!("{}/v1beta", server.base),
        http: local_http(),
    }
}

const FALLBACKS: &[&str] = &["gemini-3.5-flash-lite", "gemini-4-hydrogen"];

fn models(reqs: &[Recorded]) -> Vec<String> {
    reqs.iter()
        .map(|r| {
            r.path
                .rsplit('/')
                .next()
                .unwrap()
                .split(':')
                .next()
                .unwrap()
                .to_string()
        })
        .collect()
}

fn req<'a>(prompt: &'a str) -> GeminiRequest<'a> {
    GeminiRequest {
        prompt,
        system_instruction: None,
        use_search: false,
        response_schema: None,
        deadline: None,
    }
}

#[tokio::test]
async fn grounded_search_request_and_usage_mapping() {
    let server = MockServer::start(|_r, _n| ok(ok_payload("검색 요약", true))).await;
    let outcome = client(&server, FALLBACKS)
        .generate(GeminiRequest {
            use_search: true,
            ..req("김치찌개 레시피 찾아줘")
        })
        .await;
    let result = outcome.result.unwrap();
    let r = &server.requests()[0];
    assert_eq!(r.method, "POST");
    assert_eq!(r.path, "/v1beta/models/gemini-3.8-flash:generateContent");
    assert_eq!(r.query, "");
    assert_eq!(r.headers["x-goog-api-key"], API_KEY);
    let body = r.json();
    assert_eq!(body["tools"], json!([{"google_search": {}}]));
    assert!(body["generationConfig"].get("responseSchema").is_none());
    assert!(body["generationConfig"].get("responseMimeType").is_none());
    assert_eq!(
        body["generationConfig"]["thinkingConfig"],
        json!({"thinkingBudget": 0})
    );
    assert_eq!(body["generationConfig"]["maxOutputTokens"], 4000);
    assert_eq!(
        body["contents"],
        json!([{"role": "user", "parts": [{"text": "김치찌개 레시피 찾아줘"}]}])
    );

    assert_eq!(result.text, "검색 요약");
    assert_eq!(result.model_name, "gemini-3.8-flash");
    assert_eq!(
        (
            result.input_tokens,
            result.output_tokens,
            result.total_tokens
        ),
        (1200, 350, 1550)
    );
    assert_eq!(result.search_calls, 1);
    assert_eq!(
        result.web_search_queries,
        vec!["김치찌개 레시피", "김치찌개 유튜브"]
    );
    assert_eq!(
        result.grounding_urls,
        vec![
            "https://www.10000recipe.com/recipe/1",
            "https://www.youtube.com/watch?v=AbCdEfGhI_-"
        ]
    );
    assert_eq!(outcome.usage, Some(result));
}

#[tokio::test]
async fn json_mode_uses_response_schema_without_search_tool() {
    let sample = AgentOutput::with_menus("서울", vec![]).to_json_string();
    let server = MockServer::start(move |_r, _n| ok(ok_payload(&sample, false))).await;
    let schema = &*MENU_OUTPUT_GEMINI_SCHEMA;
    let outcome = client(&server, FALLBACKS)
        .generate(GeminiRequest {
            system_instruction: Some("규칙"),
            response_schema: Some(schema),
            ..req("합성")
        })
        .await;
    let body = server.requests()[0].json();
    assert!(body.get("tools").is_none());
    assert_eq!(
        body["generationConfig"]["responseMimeType"],
        "application/json"
    );
    assert_eq!(&body["generationConfig"]["responseSchema"], schema);
    assert_eq!(
        body["systemInstruction"],
        json!({"parts": [{"text": "규칙"}]})
    );
    let result = outcome.result.unwrap();
    assert_eq!(result.search_calls, 0);
    let parsed = AgentOutput::from_value(&result.parse_json().unwrap()).unwrap();
    assert_eq!(parsed.resolved_region, "서울");
}

#[tokio::test]
async fn search_and_schema_cannot_be_combined() {
    let server = MockServer::start(|_r, _n| ok(ok_payload("결과", false))).await;
    let schema = json!({"type": "OBJECT"});
    let outcome = client(&server, FALLBACKS)
        .generate(GeminiRequest {
            use_search: true,
            response_schema: Some(&schema),
            ..req("x")
        })
        .await;
    assert_eq!(outcome.result.unwrap_err().type_name, "ValueError");
    assert!(server.requests().is_empty());
}

#[tokio::test]
async fn fallback_models_tried_in_order() {
    for failing in [429u16, 503, 404] {
        let server = MockServer::start(move |_r, n| {
            if n == 1 {
                Some((
                    failing,
                    "application/json",
                    json!({"error": {"message": "quota"}}).to_string(),
                ))
            } else {
                ok(ok_payload("폴백 결과", false))
            }
        })
        .await;
        let outcome = client(&server, FALLBACKS).generate(req("x")).await;
        assert_eq!(
            models(&server.requests()),
            vec!["gemini-3.8-flash", "gemini-3.5-flash-lite"]
        );
        assert_eq!(outcome.result.unwrap().model_name, "gemini-3.5-flash-lite");
        assert_eq!(outcome.usage.unwrap().model_name, "gemini-3.5-flash-lite");
    }
}

#[tokio::test]
async fn all_models_rate_limited_raises_quota_error() {
    let server = MockServer::start(|_r, _n| Some((429, "application/json", "{}".into()))).await;
    let err = client(&server, FALLBACKS)
        .generate(req("x"))
        .await
        .result
        .unwrap_err();
    assert!(err.quota_exhausted);
    assert_eq!(err.status_code, Some(429));
    assert_eq!(
        models(&server.requests()),
        vec![
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
            "gemini-4-hydrogen"
        ]
    );
    assert!(!err.to_string().contains(API_KEY));
}

#[tokio::test]
async fn empty_fallback_list_does_not_retry_other_models() {
    let server = MockServer::start(|_r, _n| Some((429, "application/json", "{}".into()))).await;
    assert!(
        client(&server, &[])
            .generate(req("x"))
            .await
            .result
            .is_err()
    );
    assert_eq!(models(&server.requests()), vec!["gemini-3.8-flash"]);
}

#[tokio::test]
async fn non_fallback_server_error_stops_immediately() {
    let server = MockServer::start(|_r, _n| Some((500, "application/json", "{}".into()))).await;
    let err = client(&server, FALLBACKS)
        .generate(req("x"))
        .await
        .result
        .unwrap_err();
    assert!(!err.quota_exhausted);
    assert_eq!(server.requests().len(), 1);
}

#[tokio::test]
async fn thinking_config_rejected_retries_once_without_it() {
    let server = MockServer::start(|r, _n| {
        if r.json()["generationConfig"].get("thinkingConfig").is_some() {
            Some((
                400,
                "application/json",
                json!({"error": {"message": "thinking not supported"}}).to_string(),
            ))
        } else {
            ok(ok_payload("ok", false))
        }
    })
    .await;
    let outcome = client(&server, FALLBACKS).generate(req("x")).await;
    assert_eq!(outcome.result.unwrap().text, "ok");
    let reqs = server.requests();
    assert_eq!(reqs.len(), 2);
    assert!(
        reqs[0].json()["generationConfig"]
            .get("thinkingConfig")
            .is_some()
    );
    assert!(
        reqs[1].json()["generationConfig"]
            .get("thinkingConfig")
            .is_none()
    );
    assert_eq!(models(&reqs), vec!["gemini-3.8-flash", "gemini-3.8-flash"]);
}

#[tokio::test]
async fn empty_candidate_still_reports_usage_then_errors() {
    let mut payload = ok_payload("", false);
    payload["candidates"][0]["content"]["parts"] = json!([]);
    let server = MockServer::start(move |_r, _n| ok(payload.clone())).await;
    let outcome = client(&server, FALLBACKS).generate(req("x")).await;
    assert!(outcome.result.is_err());
    assert_eq!(outcome.usage.unwrap().total_tokens, 1550);
}

#[tokio::test]
async fn network_error_and_unconfigured_key() {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    drop(listener);
    let c = GeminiClient {
        base_url: format!("http://{addr}/v1beta"),
        fallback_models: FALLBACKS.iter().map(|s| s.to_string()).collect(),
        ..GeminiClient::from_settings(&fridge_server::config::Settings::for_tests(), local_http())
    };
    let c = GeminiClient {
        api_key: API_KEY.into(),
        ..c
    };
    let err = c.generate(req("x")).await.result.unwrap_err();
    assert_eq!(err.status_code, None);
    assert_eq!(err.type_name, "GeminiError");

    let unconfigured = GeminiClient {
        api_key: String::new(),
        ..c
    };
    assert!(unconfigured.generate(req("x")).await.result.is_err());
}

// ---------------------------------------------------------------------------
// OpenAI Chat Completions (structured output) — langchain-openai 동작 재현
// ---------------------------------------------------------------------------

fn openai_settings(server: &MockServer) -> fridge_server::config::Settings {
    fridge_server::config::Settings {
        openai_api_key: "sk-test".into(),
        openai_base_url: format!("{}/v1", server.base),
        ..fridge_server::config::Settings::for_tests()
    }
}

fn completion(content: &str) -> Value {
    json!({
        "id": "chatcmpl-1",
        "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}],
        "usage": {"prompt_tokens": 1000, "completion_tokens": 200, "total_tokens": 1200}
    })
}

#[tokio::test]
async fn openai_structured_call_retries_once_and_reports_usage() {
    use fridge_server::ai::llm::{HttpOpenAi, OpenAiChat};
    let content = AgentOutput::with_menus("서울", vec![]).to_json_string();
    let server = MockServer::start(move |_r, n| {
        if n == 1 {
            Some((
                429,
                "application/json",
                json!({"error": {"message": "slow down"}}).to_string(),
            ))
        } else {
            ok(completion(&content))
        }
    })
    .await;
    let s = openai_settings(&server);
    let client = HttpOpenAi { http: local_http() };
    let outcome = client
        .invoke_structured(&s, "gpt-5.6-luna", "시스템", "사용자")
        .await;
    let out = outcome.result.unwrap();
    assert_eq!(out.resolved_region, "서울");
    let usage = outcome.usage.unwrap();
    assert_eq!(
        (usage.input_tokens, usage.output_tokens, usage.total_tokens),
        (1000, 200, 1200)
    );
    let reqs = server.requests();
    assert_eq!(reqs.len(), 2);
    assert_eq!(reqs[1].path, "/v1/chat/completions");
    assert_eq!(reqs[1].headers["authorization"], "Bearer sk-test");
    let body = reqs[1].json();
    assert_eq!(body["model"], "gpt-5.6-luna");
    assert_eq!(
        body["messages"][0],
        json!({"content": "시스템", "role": "system"})
    );
    assert_eq!(body["response_format"]["type"], "json_schema");
    assert_eq!(
        body["max_completion_tokens"],
        s.ai_max_output_tokens_per_call
    );

    // 스키마 불일치 응답: 사용량은 보고되고, Phase 112부터 원문을 담은 수리 대상 오류
    // (Python `StructuredOutputError(raw_text[:8000])`)
    let server = MockServer::start(|_r, _n| ok(completion("{\"menus\": \"oops\"}"))).await;
    let s = openai_settings(&server);
    let outcome = client.invoke_structured(&s, "gpt-5.6-luna", "s", "u").await;
    assert!(outcome.usage.is_some());
    let err = outcome.result.unwrap_err();
    assert_eq!(err.type_name, "StructuredOutputError");
    assert_eq!(err.structured_raw.as_deref(), Some("{\"menus\": \"oops\"}"));
    assert_eq!(err.status_code, Some(200));
    assert_eq!(server.requests().len(), 1, "형식 오류는 재시도하지 않음");
}

#[tokio::test]
async fn openai_auth_error_is_not_retried() {
    use fridge_server::ai::llm::{HttpOpenAi, OpenAiChat};
    let server = MockServer::start(|_r, _n| {
        Some((
            401,
            "application/json",
            json!({"error": {"message": "Incorrect API key provided"}}).to_string(),
        ))
    })
    .await;
    let s = openai_settings(&server);
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured(&s, "gpt-5.6-luna", "s", "u")
        .await;
    let err = outcome.result.unwrap_err();
    assert_eq!(err.type_name, "OpenAIAuthenticationError");
    assert!(err.is_auth_error());
    assert_eq!(err.message, "Error code: 401 - Incorrect API key provided");
    assert_eq!(server.requests().len(), 1);
}

#[tokio::test]
async fn missing_total_token_count_falls_back_to_sum() {
    let mut payload = ok_payload("ok", false);
    payload["usageMetadata"] = json!({"promptTokenCount": 10, "candidatesTokenCount": 5});
    let server = MockServer::start(move |_r, _n| ok(payload.clone())).await;
    let result = client(&server, FALLBACKS)
        .generate(req("x"))
        .await
        .result
        .unwrap();
    assert_eq!(result.total_tokens, 15);
}

/// Phase 183: 상한을 넘는 응답 본문은 끝까지 읽지 않고 실패로 처리하되, 토큰은 쓰였을 수 있다고 본다.
#[tokio::test]
async fn oversized_llm_responses_are_rejected() {
    use fridge_server::ai::llm::{HttpOpenAi, LLM_MAX_BODY_BYTES, OpenAiChat};
    let huge = "x".repeat(LLM_MAX_BODY_BYTES + 1);

    let body = huge.clone();
    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", body.clone()))).await;
    let s = openai_settings(&server);
    let outcome = HttpOpenAi { http: local_http() }
        .invoke_structured(&s, "gpt-5.6-luna", "s", "u")
        .await;
    let err = outcome.result.unwrap_err();
    assert_eq!(err.message, "Response body too large.");
    assert!(err.may_have_consumed());

    let server =
        MockServer::start(move |_r, _n| Some((200, "application/json", huge.clone()))).await;
    let outcome = client(&server, &[]).generate(req("x")).await;
    let err = outcome.result.unwrap_err();
    assert!(err.message.contains("(BodyReadError)"), "{}", err.message);
    assert!(err.may_have_consumed());
}
