//! 로그인 실패를 메모리에서 세는 두 가지.
//!
//! ## Phase 174: 없는 아이디도 있는 아이디처럼 잠근다
//!
//! 있는 아이디만 몇 번 틀리면 `ACCOUNT_LOCKED` 가 나오면, 응답만 보고 어떤 아이디가 있는지 알 수 있다.
//! 실제 계정의 규칙(`count_password_attempt`)과 같게 움직이고 DB 대신 메모리에만 둔다.
//!
//! ## Phase 177: 남이 건 잠금에 막히지 않게 한다
//!
//! 아이디만 알면 누구나 비밀번호를 일부러 틀려 그 계정의 로그인을 계속 잠글 수 있다. 최근 그 계정으로 로그인하거나
//! 토큰을 갱신한 주소(집 와이파이 등, IPv6 는 /64)에서 온 시도는 계정 잠금과 따로, 그 주소만의 횟수로 센다.
//! 모르는 주소의 규칙은 그대로이고, 아는 주소에서도 같은 횟수만 틀릴 수 있다. 서버를 다시 시작하면 잊지만
//! 로그인한 앱이 약 30분마다 토큰을 갱신하면서 다시 채워진다.
//!
//! Phase 181: 기억한 주소와 그 주소의 횟수는 그때의 비밀번호에 묶는다(`credential_tag`). 비밀번호를 바꾸거나
//! 관리자가 재설정하면(다른 프로세스라 이 메모리를 지울 수 없다) 예전 주소·잠금은 저절로 쓰이지 않는다.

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
pub struct LoginAttempts {
    names: Mutex<HashMap<String, Attempts>>,
}

impl LoginAttempts {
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

    /// 로그인에 성공하면 그 이름의 횟수를 지운다.
    pub fn clear(&self, username: &str) {
        self.names
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(username);
    }
}

/// 사용자마다 기억할 주소 수. 넘으면 가장 오래된 것부터 잊는다.
const MAX_ADDRESSES_PER_USER: usize = 8;
/// 마지막으로 쓴 뒤 이 기간이 지난 주소는 모르는 주소로 본다.
const ADDRESS_VALID_DAYS: i64 = 30;

/// 주소, 그때의 비밀번호 표시, 마지막으로 쓴 시각 (오래된 것부터).
type SeenAddresses = Vec<(String, String, DateTime<Utc>)>;

/// Phase 181: 저장된 비밀번호 해시를 가리키는 짧은 표시. 비밀번호가 바뀌면 달라진다.
pub fn credential_tag(password_hash: Option<&str>) -> String {
    use sha2::{Digest, Sha256};
    let digest = Sha256::digest(password_hash.unwrap_or_default().as_bytes());
    digest[..8].iter().map(|b| format!("{b:02x}")).collect()
}

/// Phase 177: 계정별로 최근 로그인·토큰 갱신에 성공한 주소.
#[derive(Default)]
pub struct KnownAddresses {
    users: Mutex<HashMap<i64, SeenAddresses>>,
}

impl KnownAddresses {
    pub fn remember(&self, user_id: i64, address: &str, tag: &str, now: DateTime<Utc>) {
        let mut users = self.users.lock().unwrap_or_else(|e| e.into_inner());
        let list = users.entry(user_id).or_default();
        // 비밀번호가 바뀌기 전에 기억한 주소는 버린다
        list.retain(|(a, t, _)| a != address && t == tag);
        list.push((address.to_string(), tag.to_string(), now));
        if list.len() > MAX_ADDRESSES_PER_USER {
            list.remove(0);
        }
    }

    pub fn contains(&self, user_id: i64, address: &str, tag: &str, now: DateTime<Utc>) -> bool {
        self.users
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&user_id)
            .is_some_and(|list| {
                list.iter().any(|(a, t, at)| {
                    a == address && t == tag && now - *at <= Duration::days(ADDRESS_VALID_DAYS)
                })
            })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn locks_after_max_failures_and_restarts_at_one() {
        let u = LoginAttempts::default();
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
        let u = LoginAttempts::default();
        let t = Utc::now();
        for i in 0..(MAX_NAMES + 50) {
            let now = t + Duration::milliseconds(i as i64);
            let _ = u.count(&format!("name{i}"), 5, Duration::minutes(15), now);
        }
        assert_eq!(u.names.lock().unwrap().len(), MAX_NAMES);
    }

    #[test]
    fn known_addresses_expire_and_are_bounded() {
        let k = KnownAddresses::default();
        let t = Utc::now();
        assert!(!k.contains(1, "a", "p1", t));
        k.remember(1, "a", "p1", t);
        assert!(k.contains(1, "a", "p1", t + Duration::days(30)));
        assert!(!k.contains(1, "a", "p1", t + Duration::days(31)));
        assert!(!k.contains(2, "a", "p1", t));
        // 비밀번호가 바뀌면 예전에 기억한 주소는 모르는 주소다
        assert!(!k.contains(1, "a", "p2", t));
        for i in 0..MAX_ADDRESSES_PER_USER {
            k.remember(1, &format!("b{i}"), "p1", t);
        }
        assert!(!k.contains(1, "a", "p1", t));
        assert!(k.contains(1, "b0", "p1", t));
        k.remember(1, "c", "p2", t);
        assert!(!k.contains(1, "b0", "p1", t));
        assert_ne!(credential_tag(Some("x")), credential_tag(Some("y")));
        assert_eq!(credential_tag(Some("x")).len(), 16);
    }
}
