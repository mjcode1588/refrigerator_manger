//! 외부 보조 도구: YouTube oEmbed / Data API, daiso-mcp (`daiso_mcp_client.py`).
//! 모두 trait 객체로 주입되어 테스트에서 네트워크 없이 대체할 수 있다.

use std::time::Duration;

use async_trait::async_trait;
use serde_json::{Value, json};

use crate::ai::schema::YOUTUBE_VIDEO_ID_RE;
use crate::config::Settings;

pub const YOUTUBE_OEMBED_ENDPOINT: &str = "https://www.youtube.com/oembed";
pub const YOUTUBE_DATA_API_SEARCH_ENDPOINT: &str = "https://www.googleapis.com/youtube/v3/search";

pub fn canonical_youtube_watch_url(video_id: &str) -> String {
    format!("https://www.youtube.com/watch?v={video_id}")
}

/// (exists, title): (Some(true), title) 존재 / (Some(false), None) 4xx / (None, None) 일시 장애
pub type OembedResult = (Option<bool>, Option<String>);

#[async_trait]
pub trait YoutubeApi: Send + Sync {
    /// `fetch_youtube_oembed`
    async fn oembed(&self, settings: &Settings, video_id: &str) -> OembedResult;
    /// `search_youtube_recipe_video` → (video_id, title)
    async fn search(
        &self,
        settings: &Settings,
        query: &str,
        api_key: &str,
    ) -> Option<(String, Option<String>)>;
}

pub struct HttpYoutube {
    pub http: reqwest::Client,
    pub oembed_endpoint: String,
    pub search_endpoint: String,
}

impl HttpYoutube {
    pub fn new() -> Self {
        Self::with_endpoints(YOUTUBE_OEMBED_ENDPOINT, YOUTUBE_DATA_API_SEARCH_ENDPOINT)
    }

    pub fn with_endpoints(oembed: &str, search: &str) -> Self {
        let http = reqwest::Client::builder()
            .user_agent("refrigerator-manager-server")
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .expect("reqwest client");
        HttpYoutube {
            http,
            oembed_endpoint: oembed.into(),
            search_endpoint: search.into(),
        }
    }
}

impl Default for HttpYoutube {
    fn default() -> Self {
        Self::new()
    }
}

fn timeout_of(secs: f64) -> Duration {
    Duration::from_secs_f64(secs.max(0.001))
}

/// Python `html.unescape` (자주 쓰이는 엔티티 + 숫자 참조).
pub fn html_unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(pos) = rest.find('&') {
        out.push_str(&rest[..pos]);
        let tail = &rest[pos..];
        // Phase 68: 엔티티 끝(`;`)은 글자 12개 안에서 찾는다. 바이트로 자르면 한글 제목에서 글자 중간을 잘라 패닉.
        let limit = tail.char_indices().nth(12).map_or(tail.len(), |(i, _)| i);
        let Some(end) = tail[..limit].find(';') else {
            out.push('&');
            rest = &tail[1..];
            continue;
        };
        let ent = &tail[1..end];
        let decoded = match ent {
            "amp" => Some('&'),
            "lt" => Some('<'),
            "gt" => Some('>'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            "nbsp" => Some('\u{a0}'),
            _ if ent.starts_with("#x") || ent.starts_with("#X") => {
                u32::from_str_radix(&ent[2..], 16)
                    .ok()
                    .and_then(char::from_u32)
            }
            _ if ent.starts_with('#') => ent[1..].parse::<u32>().ok().and_then(char::from_u32),
            _ => None,
        };
        match decoded {
            Some(c) => {
                out.push(c);
                rest = &tail[end + 1..];
            }
            None => {
                out.push('&');
                rest = &tail[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

#[async_trait]
impl YoutubeApi for HttpYoutube {
    async fn oembed(&self, settings: &Settings, video_id: &str) -> OembedResult {
        if !YOUTUBE_VIDEO_ID_RE.is_match(video_id) {
            return (Some(false), None);
        }
        let resp = self
            .http
            .get(&self.oembed_endpoint)
            .query(&[
                ("url", canonical_youtube_watch_url(video_id).as_str()),
                ("format", "json"),
            ])
            .timeout(timeout_of(settings.youtube_timeout_seconds))
            .send()
            .await;
        let Ok(resp) = resp else {
            tracing::debug!("YouTube oEmbed check skipped (network error)");
            return (None, None);
        };
        match resp.status().as_u16() {
            200 => {
                let title = read_json_limited(resp)
                    .await
                    .and_then(|v| v.get("title").and_then(|t| t.as_str()).map(String::from));
                (Some(true), title)
            }
            400 | 401 | 403 | 404 => (Some(false), None),
            _ => (None, None),
        }
    }

    async fn search(
        &self,
        settings: &Settings,
        query: &str,
        api_key: &str,
    ) -> Option<(String, Option<String>)> {
        let resp = self
            .http
            .get(&self.search_endpoint)
            .query(&[
                ("part", "snippet"),
                ("type", "video"),
                ("maxResults", "1"),
                ("q", query),
                ("relevanceLanguage", "ko"),
                ("regionCode", "KR"),
                ("safeSearch", "strict"),
                ("videoEmbeddable", "true"),
                ("key", api_key),
            ])
            .timeout(timeout_of(settings.youtube_timeout_seconds))
            .send()
            .await
            .ok()?;
        if resp.status().as_u16() != 200 {
            tracing::info!(
                "YouTube Data API search skipped (HTTP {})",
                resp.status().as_u16()
            );
            return None;
        }
        let body = read_json_limited(resp).await?;
        for item in body
            .get("items")
            .and_then(|i| i.as_array())
            .into_iter()
            .flatten()
        {
            let Some(vid) = item.pointer("/id/videoId").and_then(|v| v.as_str()) else {
                continue;
            };
            if YOUTUBE_VIDEO_ID_RE.is_match(vid) {
                let title = item
                    .pointer("/snippet/title")
                    .and_then(|t| t.as_str())
                    .map(html_unescape);
                return Some((vid.to_string(), title));
            }
        }
        None
    }
}

// ---------------------------------------------------------------------------
// daiso-mcp
// ---------------------------------------------------------------------------

#[async_trait]
pub trait DaisoApi: Send + Sync {
    async fn search_nearby_marts(&self, settings: &Settings, region: &str) -> Value;
    async fn search_convenience_store_products(
        &self,
        settings: &Settings,
        ingredient: &str,
        service: &str,
    ) -> Value;
}

/// Stateless Streamable HTTP JSON-RPC client for daiso-mcp. 실패 시 항상 fallback 응답.
pub struct DaisoMcpClient {
    pub base_url: String,
    pub timeout_seconds: f64,
    pub enabled: bool,
    pub http: reqwest::Client,
}

pub fn parse_mcp_response(content_type: &str, text: &str) -> Result<Value, String> {
    let text = text.trim();
    let is_sse = content_type.contains("text/event-stream")
        || text.starts_with("event:")
        || text.starts_with("data:");
    let pick = |body: Value| -> Result<Value, String> {
        match body {
            Value::Object(mut m) => Ok(m.remove("result").unwrap_or(Value::Object(m))),
            other => Err(format!(
                "'{}' object has no attribute 'get'",
                type_of(&other)
            )),
        }
    };
    if is_sse {
        for line in text.lines().rev() {
            if let Some(raw) = line.strip_prefix("data:") {
                let raw = raw.trim();
                if !raw.is_empty() {
                    let body: Value = serde_json::from_str(raw).map_err(|e| e.to_string())?;
                    return pick(body);
                }
            }
        }
        let raw: String = text.chars().take(1500).collect();
        return Ok(json!({"raw": raw}));
    }
    let body: Value = serde_json::from_str(text).map_err(|e| e.to_string())?;
    pick(body)
}

fn type_of(v: &Value) -> &'static str {
    match v {
        Value::Array(_) => "list",
        Value::String(_) => "str",
        Value::Number(_) => "int",
        Value::Bool(_) => "bool",
        _ => "NoneType",
    }
}

impl DaisoMcpClient {
    pub fn from_settings(settings: &Settings, http: reqwest::Client) -> Self {
        DaisoMcpClient {
            base_url: settings
                .daiso_mcp_base_url
                .trim_end_matches('/')
                .to_string(),
            timeout_seconds: settings.daiso_mcp_timeout_seconds,
            enabled: settings.daiso_mcp_enabled,
            http,
        }
    }

    pub async fn call_mcp_tool(&self, tool_name: &str, arguments: Value) -> Value {
        if !self.enabled {
            return json!({"ok": false, "fallback": true, "reason": "daiso_mcp_disabled", "data": []});
        }
        let payload = json!({
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {"name": tool_name, "arguments": arguments},
        });
        let res: Result<Value, String> = async {
            let resp = self
                .http
                .post(&self.base_url)
                .header("Accept", "application/json, text/event-stream")
                .json(&payload)
                .timeout(timeout_of(self.timeout_seconds))
                .send()
                .await
                .map_err(|e| e.to_string())?;
            let status = resp.status();
            if !status.is_success() {
                return Err(format!("HTTP status {}", status.as_u16()));
            }
            let ct = resp
                .headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_string();
            // Phase 168: 외부 서버가 끝없이 보내도 메모리를 다 쓰지 않게 상한까지만 읽는다
            let text = super::worker::read_body_limited(resp, DAISO_MAX_BODY_BYTES)
                .await
                .map_err(|e| e.to_string())?
                .ok_or_else(|| format!("response body exceeds {DAISO_MAX_BODY_BYTES} bytes"))?;
            parse_mcp_response(&ct, &text)
        }
        .await;
        match res {
            Ok(data) => json!({"ok": true, "fallback": false, "data": data}),
            Err(reason) => {
                tracing::warn!(
                    "daiso-mcp call '{tool_name}' failed (falling back to web_search): {reason}"
                );
                json!({"ok": false, "fallback": true, "reason": reason, "data": []})
            }
        }
    }

    pub async fn search_nearby_marts(&self, region: &str) -> Value {
        let r = region.trim();
        let query = if r.is_empty() {
            "마트".to_string()
        } else {
            format!("{r} 마트")
        };
        self.call_mcp_tool(
            "search_places",
            json!({"service": "naver", "query": query, "pageSize": 5}),
        )
        .await
    }

    pub async fn search_convenience_store_products(
        &self,
        ingredient: &str,
        service: &str,
    ) -> Value {
        self.call_mcp_tool(
            "search_products",
            json!({"service": service, "query": ingredient.trim(), "pageSize": 3}),
        )
        .await
    }
}

/// `lookup_convenience_store_prices` 도구의 브랜드 화이트리스트.
pub fn normalize_store_brand(brand: &str) -> String {
    let b = brand.trim().to_lowercase();
    if ["gs25", "cu", "seveneleven", "emart24"].contains(&b.as_str()) {
        b
    } else {
        "gs25".into()
    }
}

/// Phase 168: 다이소 응답 상한 (Python 워커 Phase 124 와 같은 256KB).
pub const DAISO_MAX_BODY_BYTES: usize = 256 * 1024;

/// Phase 183: YouTube 응답(oEmbed·검색) 본문 상한.
pub const YOUTUBE_MAX_BODY_BYTES: usize = 512 * 1024;

/// 본문을 상한까지만 읽어 JSON 으로 해석한다. 읽기 실패·상한 초과·JSON 아님은 `None`.
async fn read_json_limited(resp: reqwest::Response) -> Option<Value> {
    let text = super::worker::read_body_limited(resp, YOUTUBE_MAX_BODY_BYTES)
        .await
        .ok()??;
    serde_json::from_str(&text).ok()
}

pub struct HttpDaiso {
    pub http: reqwest::Client,
}

impl HttpDaiso {
    /// Phase 168: 리다이렉트를 따라가지 않는 전용 클라이언트 (외부 서버가 내부 주소로 돌리지 못하게).
    pub fn new() -> Self {
        HttpDaiso {
            http: reqwest::Client::builder()
                .user_agent("refrigerator-manager-server")
                .redirect(reqwest::redirect::Policy::none())
                .build()
                .expect("daiso http client"),
        }
    }
}

impl Default for HttpDaiso {
    fn default() -> Self {
        Self::new()
    }
}

#[async_trait]
impl DaisoApi for HttpDaiso {
    async fn search_nearby_marts(&self, settings: &Settings, region: &str) -> Value {
        DaisoMcpClient::from_settings(settings, self.http.clone())
            .search_nearby_marts(region)
            .await
    }

    async fn search_convenience_store_products(
        &self,
        settings: &Settings,
        ingredient: &str,
        service: &str,
    ) -> Value {
        DaisoMcpClient::from_settings(settings, self.http.clone())
            .search_convenience_store_products(ingredient, &normalize_store_brand(service))
            .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unescape() {
        assert_eq!(html_unescape("김치찌개 &amp; 꿀팁"), "김치찌개 & 꿀팁");
        assert_eq!(html_unescape("a &#39;b&#x27; &bogus; &"), "a 'b' &bogus; &");
        // Phase 68: 엔티티 뒤 12바이트 안에 한글이 걸려도 패닉하지 않는다
        assert_eq!(html_unescape("엄마&#39;s 김치찌개"), "엄마's 김치찌개");
        assert_eq!(html_unescape("&가나다라마바"), "&가나다라마바");
        assert_eq!(html_unescape("&amp김치찌개;"), "&amp김치찌개;");
        assert_eq!(
            html_unescape("백종원 &quot;김치찌개&quot;"),
            "백종원 \"김치찌개\""
        );
    }

    #[test]
    fn mcp_parsing_json_and_sse() {
        let v = parse_mcp_response(
            "application/json",
            r#"{"jsonrpc":"2.0","id":1,"result":{"places":["이마트 역삼점"]}}"#,
        )
        .unwrap();
        assert_eq!(v, json!({"places": ["이마트 역삼점"]}));
        let sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"products\":[{\"name\":\"두부\",\"price\":2200}]}}\n\n";
        let v = parse_mcp_response("text/event-stream", sse).unwrap();
        assert_eq!(v["products"][0]["price"], 2200);
        assert!(parse_mcp_response("application/json", "[1]").is_err());
    }

    #[test]
    fn brand_whitelist() {
        assert_eq!(normalize_store_brand("unknown_brand"), "gs25");
        assert_eq!(normalize_store_brand(" CU "), "cu");
    }
}
