//! IP+버킷 기준 슬라이딩 윈도우(60초) 레이트 리미터 (단일 프로세스 메모리).

use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::error::{AppError, AppResult};

pub struct RateLimiter {
    window: Duration,
    max_keys: usize,
    hits: Mutex<HashMap<String, VecDeque<Instant>>>,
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
        let mut hits = self.hits.lock().unwrap_or_else(|e| e.into_inner());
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
        self.hits.lock().map(|h| h.len()).unwrap_or(0)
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
    DiagnosticReport,
    Inbox,
    ReleaseDownload,
}

impl Bucket {
    pub fn name(&self) -> &'static str {
        match self {
            Bucket::Auth => "auth",
            Bucket::Join => "join",
            Bucket::AiMenu => "ai_menu",
            Bucket::MediaUpload => "media_upload",
            Bucket::DiagnosticReport => "diagnostic_report",
            Bucket::Inbox => "inbox",
            Bucket::ReleaseDownload => "release_download",
        }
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
        Bucket::DiagnosticReport => settings.rate_limit_diagnostic_report_per_minute,
        Bucket::Inbox => settings.rate_limit_inbox_per_minute,
        Bucket::ReleaseDownload => settings.rate_limit_release_download_per_minute,
    };
    if limiter.hit(&format!("{}:{}", bucket.name(), client_ip), limit) {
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
}
