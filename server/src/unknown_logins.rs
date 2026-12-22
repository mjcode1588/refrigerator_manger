//! Phase 174: 없는 아이디의 로그인 실패도 있는 아이디처럼 세고 잠근다.
//!
//! 있는 아이디만 몇 번 틀리면 `ACCOUNT_LOCKED` 가 나오면, 응답만 보고 어떤 아이디가 있는지 알 수 있다.
//! 실제 계정의 규칙(`count_password_attempt`)과 같게 움직이고 DB 대신 메모리에만 둔다.

use std::collections::HashMap;
use std::sync::Mutex;

use chrono::{DateTime, Duration, Utc};

/// 기억할 아이디 수. 넘으면 가장 오래 쓰지 않은 것부터 잊는다(메모리 상한).
const MAX_NAMES: usize = 2048;

struct Attempts {
    failed: i64,
    locked_until: Option<DateTime<Utc>>,
    last: DateTime<Utc>,
}

#[derive(Default)]
pub struct UnknownLogins {
    names: Mutex<HashMap<String, Attempts>>,
}

impl UnknownLogins {
    /// 시도 하나를 센다. 잠겨 있으면 세지 않고 잠금이 풀리는 시각을 돌려준다.
    pub fn count(
        &self,
        username: &str,
        max_failed: i64,
        lockout: Duration,
        now: DateTime<Utc>,
    ) -> Result<(), DateTime<Utc>> {
        let mut names = self.names.lock().unwrap_or_else(|e| e.into_inner());
        if names.len() >= MAX_NAMES && !names.contains_key(username) {
            let oldest = names
                .iter()
                .min_by_key(|(_, a)| a.last)
                .map(|(name, _)| name.clone());
            if let Some(name) = oldest {
                names.remove(&name);
            }
        }
        let a = names.entry(username.to_string()).or_insert(Attempts {
            failed: 0,
            locked_until: None,
            last: now,
        });
        a.last = now;
        match a.locked_until {
            Some(until) if until > now => return Err(until),
            Some(_) => {
                a.failed = 1;
                a.locked_until = None;
            }
            None => a.failed += 1,
        }
        if a.failed >= max_failed {
            a.locked_until = Some(now + lockout);
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn locks_after_max_failures_and_restarts_at_one() {
        let u = UnknownLogins::default();
        let t = Utc::now();
        let lock = Duration::minutes(15);
        for _ in 0..3 {
            assert!(u.count("ghost", 3, lock, t).is_ok());
        }
        assert_eq!(u.count("ghost", 3, lock, t), Err(t + lock));
        // 다른 아이디는 따로 센다
        assert!(u.count("other", 3, lock, t).is_ok());
        // 잠금이 끝나면 다시 처음부터
        let later = t + lock;
        for _ in 0..3 {
            assert!(u.count("ghost", 3, lock, later).is_ok());
        }
        assert!(u.count("ghost", 3, lock, later).is_err());
    }

    #[test]
    fn memory_is_bounded() {
        let u = UnknownLogins::default();
        let t = Utc::now();
        for i in 0..(MAX_NAMES + 50) {
            let now = t + Duration::milliseconds(i as i64);
            let _ = u.count(&format!("name{i}"), 5, Duration::minutes(15), now);
        }
        assert_eq!(u.names.lock().unwrap().len(), MAX_NAMES);
    }
}
