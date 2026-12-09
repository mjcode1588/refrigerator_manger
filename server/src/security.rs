//! JWT / 비밀번호(scrypt) / 토큰 해시 (FastAPI `app/core/security.py` 대응, 해시 형식 호환).

use std::sync::LazyLock;

use chrono::{Duration, Utc};
use jsonwebtoken::{Algorithm, DecodingKey, EncodingKey, Header, Validation};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

use crate::config::Settings;

pub const INVITE_ALPHABET: &[u8] = b"23456789ABCDEFGHJKMNPQRSTUVWXYZ";
const SCRYPT_LOG_N: u8 = 14; // N = 16384
const SCRYPT_R: u32 = 8;
const SCRYPT_P: u32 = 1;
const SCRYPT_DKLEN: usize = 32;

#[derive(Debug, Serialize, Deserialize)]
struct AccessClaims {
    sub: String,
    iat: i64,
    exp: i64,
    #[serde(rename = "type")]
    token_type: String,
}

#[derive(Debug, PartialEq, Eq)]
pub enum TokenError {
    Expired,
    Invalid,
}

fn algorithm(settings: &Settings) -> Algorithm {
    match settings.jwt_algorithm.to_ascii_uppercase().as_str() {
        "HS384" => Algorithm::HS384,
        "HS512" => Algorithm::HS512,
        _ => Algorithm::HS256,
    }
}

pub fn create_access_token(settings: &Settings, user_id: i64) -> String {
    let now = Utc::now();
    let exp = now + Duration::minutes(settings.jwt_access_expire_minutes);
    let claims = AccessClaims {
        sub: user_id.to_string(),
        iat: now.timestamp(),
        exp: exp.timestamp(),
        token_type: "access".into(),
    };
    jsonwebtoken::encode(
        &Header::new(algorithm(settings)),
        &claims,
        &EncodingKey::from_secret(settings.jwt_secret_key.as_bytes()).expect("HMAC key"),
    )
    .expect("JWT encoding must not fail")
}

pub fn decode_access_token(settings: &Settings, token: &str) -> Result<i64, TokenError> {
    let mut validation = Validation::new(algorithm(settings));
    validation.leeway = 0;
    validation.required_spec_claims = ["exp".to_string()].into_iter().collect();
    let key = DecodingKey::from_secret(settings.jwt_secret_key.as_bytes())
        .map_err(|_| TokenError::Invalid)?;
    let data =
        jsonwebtoken::decode::<serde_json::Value>(token, &key, &validation).map_err(|e| match e
            .kind()
        {
            jsonwebtoken::errors::ErrorKind::ExpiredSignature => TokenError::Expired,
            _ => TokenError::Invalid,
        })?;
    let claims = data.claims;
    if claims.get("type").and_then(|v| v.as_str()) != Some("access") {
        return Err(TokenError::Invalid);
    }
    match claims.get("sub") {
        Some(serde_json::Value::String(s)) => s.parse().map_err(|_| TokenError::Invalid),
        Some(serde_json::Value::Number(n)) => n.as_i64().ok_or(TokenError::Invalid),
        _ => Err(TokenError::Invalid),
    }
}

/// `secrets.token_urlsafe(48)` 대응 (48바이트 → base64url 64자).
pub fn generate_refresh_token() -> String {
    use base64::Engine;
    let mut buf = [0u8; 48];
    rand::fill(&mut buf);
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(buf)
}

/// SHA-256 hex.
pub fn hash_token(raw: &str) -> String {
    hex::encode(Sha256::digest(raw.as_bytes()))
}

fn scrypt_derive(
    password: &str,
    salt: &[u8],
    log_n: u8,
    r: u32,
    p: u32,
    len: usize,
) -> Option<Vec<u8>> {
    let params = scrypt::Params::new(log_n, r, p).ok()?;
    let mut out = vec![0u8; len];
    scrypt::scrypt(password.as_bytes(), salt, &params, &mut out).ok()?;
    Some(out)
}

/// `scrypt$N$r$p$salt_hex$dk_hex` (Python `hashlib.scrypt` 와 동일 형식).
pub fn hash_password(password: &str) -> String {
    let mut salt = [0u8; 16];
    rand::fill(&mut salt);
    let dk = scrypt_derive(
        password,
        &salt,
        SCRYPT_LOG_N,
        SCRYPT_R,
        SCRYPT_P,
        SCRYPT_DKLEN,
    )
    .expect("valid scrypt params");
    format!(
        "scrypt${}${}${}${}${}",
        1u64 << SCRYPT_LOG_N,
        SCRYPT_R,
        SCRYPT_P,
        hex::encode(salt),
        hex::encode(dk)
    )
}

pub fn verify_password(password: &str, stored_hash: &str) -> bool {
    let parts: Vec<&str> = stored_hash.split('$').collect();
    if parts.len() != 6 || parts[0] != "scrypt" {
        return false;
    }
    let (Ok(n), Ok(r), Ok(p)) = (
        parts[1].parse::<u64>(),
        parts[2].parse::<u32>(),
        parts[3].parse::<u32>(),
    ) else {
        return false;
    };
    if n < 2 || !n.is_power_of_two() {
        return false;
    }
    let log_n = n.trailing_zeros() as u8;
    let (Ok(salt), Ok(expected)) = (hex::decode(parts[4]), hex::decode(parts[5])) else {
        return false;
    };
    if expected.is_empty() {
        return false;
    }
    match scrypt_derive(password, &salt, log_n, r, p, expected.len()) {
        Some(actual) => actual.ct_eq(&expected).into(),
        None => false,
    }
}

/// 존재하지 않는 계정 로그인 시 타이밍 균등화를 위한 더미 해시.
pub static DUMMY_PASSWORD_HASH: LazyLock<String> =
    LazyLock::new(|| hash_password("dummy-timing-protection-password"));

pub fn constant_time_equals(a: &str, b: &str) -> bool {
    a.as_bytes().ct_eq(b.as_bytes()).into()
}

pub fn generate_invite_code(length: usize) -> String {
    (0..length)
        .map(|_| INVITE_ALPHABET[rand::random_range(0..INVITE_ALPHABET.len())] as char)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn password_roundtrip_and_python_compat() {
        let h = hash_password("pw1234!!");
        assert!(h.starts_with("scrypt$16384$8$1$"));
        assert!(verify_password("pw1234!!", &h));
        assert!(!verify_password("nope", &h));
        assert!(!verify_password("x", "bcrypt$abc"));
        // FastAPI(hashlib.scrypt)가 생성한 해시 검증 (기존 운영 계정 호환)
        let py = "scrypt$16384$8$1$00112233445566778899aabbccddeeff$b51d80a80dfa702a6be3c628b5b91011c90b4a8393564070e24f22d4a414b690";
        assert!(verify_password("pw1234!!", py));
        assert!(!verify_password("pw1234!?", py));
    }

    #[test]
    fn jwt_roundtrip() {
        let s = Settings::default();
        let t = create_access_token(&s, 42);
        assert_eq!(decode_access_token(&s, &t), Ok(42));
        assert_eq!(decode_access_token(&s, "garbage"), Err(TokenError::Invalid));
        let expired = Settings {
            jwt_access_expire_minutes: -5,
            ..Settings::default()
        };
        let t2 = create_access_token(&expired, 1);
        assert_eq!(decode_access_token(&s, &t2), Err(TokenError::Expired));
    }

    #[test]
    fn refresh_token_shape() {
        assert_eq!(generate_refresh_token().len(), 64);
        assert_eq!(hash_token("abc").len(), 64);
        let code = generate_invite_code(8);
        assert_eq!(code.len(), 8);
        assert!(code.bytes().all(|b| INVITE_ALPHABET.contains(&b)));
    }
}
