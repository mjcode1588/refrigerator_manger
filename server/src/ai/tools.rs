//! 외부 보조 도구: YouTube oEmbed / Data API.
//! 모두 trait 객체로 주입되어 테스트에서 네트워크 없이 대체할 수 있다.

use std::time::Duration;

use async_trait::async_trait;
use serde_json::Value;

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

// Phase 261: 동네 기능을 없앴다. 이 서버의 daiso-mcp 클라이언트(`DaisoApi`·`DaisoMcpClient`·`HttpDaiso`)를
// 지웠다 — 쓰던 곳은 지역 이름으로 주변 마트를 찾는 조회(`search_places`) 하나뿐이었다.
// Phase 263: 가격 정보를 없앴다 — Python 워커의 편의점 상품 가격 조회(`search_products`,
// `daiso_mcp_client.py`)도 지웠다. daiso-mcp 를 부르는 곳이 없다.

/// Phase 183: YouTube 응답(oEmbed·검색) 본문 상한.
pub const YOUTUBE_MAX_BODY_BYTES: usize = 512 * 1024;

/// 본문을 상한까지만 읽어 JSON 으로 해석한다. 읽기 실패·상한 초과·JSON 아님은 `None`.
async fn read_json_limited(resp: reqwest::Response) -> Option<Value> {
    let text = super::worker::read_body_limited(resp, YOUTUBE_MAX_BODY_BYTES)
        .await
        .ok()??;
    serde_json::from_str(&text).ok()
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
}
