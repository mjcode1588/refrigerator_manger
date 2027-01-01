//! IP+버킷 기준 슬라이딩 윈도우(60초) 레이트 리미터 (단일 프로세스 메모리).

use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::error::{AppError, AppResult};

/// Phase 90: 키 상한(`max_keys`)은 버킷(키의 첫 `:` 앞부분)마다 따로 적용한다. 한 버킷에
/// 다른 주소를 많이 보내도 다른 버킷(예: 로그인)의 기록을 밀어내지 못한다.
pub struct RateLimiter {
    window: Duration,
    max_keys: usize,
    hits: Mutex<HashMap<String, HashMap<String, VecDeque<Instant>>>>,
}

impl Default for RateLimiter {
    fn default() -> Self {
        Self::new(Duration::from_secs(60), 1024)
    }
}

impl RateLimiter {
    pub fn new(window: Duration, max_keys: usize) -> Self {
        RateLimiter {
            window,
            max_keys,
            hits: Mutex::new(HashMap::new()),
        }
    }

    /// 허용되면 true (그리고 기록), 한도 초과면 false.
    pub fn hit(&self, key: &str, limit: usize) -> bool {
        let now = Instant::now();
        let mut all = self.hits.lock().unwrap_or_else(|e| e.into_inner());
        let bucket = key.split_once(':').map(|(b, _)| b).unwrap_or("");
        let hits = all.entry(bucket.to_string()).or_default();
        if hits.len() >= self.max_keys && !hits.contains_key(key) {
            let window = self.window;
            hits.retain(|_, q| q.back().is_some_and(|t| now.duration_since(*t) <= window));
            if hits.len() >= self.max_keys {
                // 가장 오래된 키부터 제거해 메모리 상한 보장
                let overflow = hits.len() - self.max_keys + 1;
                let mut keys: Vec<(String, Option<Instant>)> = hits
                    .iter()
                    .map(|(k, q)| (k.clone(), q.back().copied()))
                    .collect();
                keys.sort_by_key(|(_, t)| *t);
                for (k, _) in keys.into_iter().take(overflow) {
                    hits.remove(&k);
                }
            }
        }
        let q = hits.entry(key.to_string()).or_default();
        while q
            .front()
            .is_some_and(|t| now.duration_since(*t) > self.window)
        {
            q.pop_front();
        }
        if q.len() >= limit {
            return false;
        }
        q.push_back(now);
        true
    }

    pub fn len(&self) -> usize {
        self.hits
            .lock()
            .map(|h| h.values().map(HashMap::len).sum())
            .unwrap_or(0)
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    pub fn reset(&self) {
        if let Ok(mut h) = self.hits.lock() {
            h.clear();
        }
    }
}

/// 버킷 이름 (Python `limit_*` 의존성과 동일).
#[derive(Debug, Clone, Copy)]
pub enum Bucket {
    Auth,
    Join,
    AiMenu,
    MediaUpload,
    /// Phase 129: 사진 업로드 주소 발급 (`photo-upload-url`)
    MediaUploadUrl,
    DiagnosticReport,
    Inbox,
    ReleaseDownload,
    /// Phase 270: AI 없이 하는 메뉴 쓰기(메뉴 하나 바꾸기·후보에서 직접 고르기)
    MenuCatalog,
}

impl Bucket {
    pub fn name(&self) -> &'static str {
        match self {
            Bucket::Auth => "auth",
            Bucket::Join => "join",
            Bucket::AiMenu => "ai_menu",
            Bucket::MediaUpload => "media_upload",
            Bucket::MediaUploadUrl => "media_upload_url",
            Bucket::DiagnosticReport => "diagnostic_report",
            Bucket::Inbox => "inbox",
            Bucket::ReleaseDownload => "release_download",
            Bucket::MenuCatalog => "menu_catalog",
        }
    }
}

/// Phase 90: 레이트리밋을 세는 단위. IPv6 는 한 가입자가 보통 /64 대역 전체를 받으므로
/// /64 로 묶어 센다 (IPv4·IPv4 매핑 주소·해석할 수 없는 값은 그대로).
pub fn rate_limit_subject(client_ip: &str) -> String {
    match client_ip.parse::<std::net::IpAddr>() {
        Ok(std::net::IpAddr::V6(v6)) if v6.to_ipv4_mapped().is_none() => {
            let seg = v6.segments();
            format!("{:x}:{:x}:{:x}:{:x}::/64", seg[0], seg[1], seg[2], seg[3])
        }
        Ok(std::net::IpAddr::V6(v6)) => v6
            .to_ipv4_mapped()
            .map(|v4| v4.to_string())
            .unwrap_or_else(|| client_ip.to_string()),
        _ => client_ip.to_string(),
    }
}

/// `state.check_rate_limit(Bucket::Auth, &client_ip)?` 형태로 사용.
pub fn check(
    limiter: &RateLimiter,
    settings: &crate::config::Settings,
    bucket: Bucket,
    client_ip: &str,
) -> AppResult<()> {
    if !settings.rate_limit_enabled {
        return Ok(());
    }
    let limit = match bucket {
        Bucket::Auth => settings.rate_limit_auth_per_minute,
        Bucket::Join => settings.rate_limit_join_per_minute,
        Bucket::AiMenu => settings.rate_limit_ai_menu_per_minute,
        Bucket::MediaUpload => settings.rate_limit_media_upload_per_minute,
        Bucket::MediaUploadUrl => settings.rate_limit_media_upload_url_per_minute,
        Bucket::DiagnosticReport => settings.rate_limit_diagnostic_report_per_minute,
        Bucket::Inbox => settings.rate_limit_inbox_per_minute,
        Bucket::ReleaseDownload => settings.rate_limit_release_download_per_minute,
        Bucket::MenuCatalog => settings.rate_limit_menu_catalog_per_minute,
    };
    if limiter.hit(
        &format!("{}:{}", bucket.name(), rate_limit_subject(client_ip)),
        limit,
    ) {
        Ok(())
    } else {
        Err(AppError::new(
            "RATE_LIMITED",
            "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.",
            429,
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sliding_window_and_key_cap() {
        let rl = RateLimiter::new(Duration::from_secs(60), 3);
        assert!(rl.hit("a", 2));
        assert!(rl.hit("a", 2));
        assert!(!rl.hit("a", 2));
        rl.hit("b", 5);
        rl.hit("c", 5);
        rl.hit("d", 5);
        assert!(rl.len() <= 3);
    }

    #[test]
    fn per_bucket_key_cap_and_ipv6_subject() {
        let rl = RateLimiter::new(Duration::from_secs(60), 2);
        assert!(rl.hit("auth:1.1.1.1", 1));
        for i in 0..10 {
            rl.hit(&format!("media:9.9.9.{i}"), 5);
        }
        // 다른 버킷이 넘쳐도 auth 기록은 남아 있다
        assert!(!rl.hit("auth:1.1.1.1", 1));
        assert_eq!(
            rate_limit_subject("2001:db8:1:2:aaaa::1"),
            rate_limit_subject("2001:db8:1:2:bbbb::9")
        );
        assert_ne!(
            rate_limit_subject("2001:db8:1:2::1"),
            rate_limit_subject("2001:db8:1:3::1")
        );
        assert_eq!(rate_limit_subject("::ffff:1.2.3.4"), "1.2.3.4");
        assert_eq!(rate_limit_subject("1.2.3.4"), "1.2.3.4");
        assert_eq!(rate_limit_subject("testclient"), "testclient");
    }
}
