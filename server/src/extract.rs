//! FastAPI 와 같은 422 응답을 내는 요청 추출기 (`ApiJson`, `ApiQuery`, `ApiPath`) 와 `ClientIp`.

use std::net::{IpAddr, SocketAddr};

use axum::extract::{ConnectInfo, FromRequest, FromRequestParts, Request};
use axum::http::request::Parts;
use serde::de::DeserializeOwned;
use serde_json::json;

use crate::error::AppError;
use crate::state::AppState;

fn serde_loc(prefix: &str, path: &str) -> Vec<serde_json::Value> {
    let mut loc = vec![json!(prefix)];
    if !path.is_empty() && path != "." {
        for seg in path.split('.') {
            let seg = seg.trim_start_matches('[').trim_end_matches(']');
            if seg.is_empty() || seg == "?" {
                continue;
            }
            match seg.parse::<i64>() {
                Ok(n) => loc.push(json!(n)),
                Err(_) => loc.push(json!(seg)),
            }
        }
    }
    loc
}

fn classify(msg: &str) -> &'static str {
    if msg.starts_with("missing field") {
        "missing"
    } else if msg.starts_with("unknown variant") {
        "enum"
    } else {
        "value_error"
    }
}

fn de_error(prefix: &str, path: String, msg: String) -> AppError {
    let mut loc = serde_loc(prefix, &path);
    // "missing field `name`" → loc 에 필드명 추가
    if let Some(rest) = msg.strip_prefix("missing field `")
        && let Some(field) = rest.split('`').next()
    {
        loc.push(json!(field));
    }
    AppError::validation_many(vec![
        json!({"type": classify(&msg), "loc": loc, "msg": msg}),
    ])
}

/// NUL 문자(`\u0000`) 거절 오류의 `type`·`msg` (Phase 91).
///
/// PostgreSQL `text` 는 NUL 을 저장하지 못해 `22021` 로 `500` 이 나고, SQLite 는 그대로 저장해 DB 마다
/// 결과가 달랐다. 문자열 길이 검사 헬퍼(`fields::check_len`·`pyval::check_len`·`items::common::check_len`)와
/// 아래 본문·쿼리 추출기가 같은 형식의 `422` 를 낸다.
pub const NUL_ERROR_TYPE: &str = "string_pattern_mismatch";
pub const NUL_ERROR_MSG: &str = "String should match pattern '^[^\\x00]*$'";

/// NUL 문자 거절 `422` (loc 는 FastAPI 형식 `["body", "name"]` 등).
pub fn nul_error(loc: Vec<serde_json::Value>) -> AppError {
    AppError::validation_many(vec![
        json!({"type": NUL_ERROR_TYPE, "loc": loc, "msg": NUL_ERROR_MSG}),
    ])
}

/// JSON 값 안에서 NUL 문자가 든 첫 문자열(객체 키 포함)의 위치를 찾는다.
fn find_nul(value: &serde_json::Value, loc: &mut Vec<serde_json::Value>) -> bool {
    match value {
        serde_json::Value::String(s) => s.contains('\0'),
        serde_json::Value::Array(items) => {
            for (i, v) in items.iter().enumerate() {
                loc.push(json!(i));
                if find_nul(v, loc) {
                    return true;
                }
                loc.pop();
            }
            false
        }
        serde_json::Value::Object(map) => {
            for (k, v) in map {
                loc.push(json!(k));
                if k.contains('\0') || find_nul(v, loc) {
                    return true;
                }
                loc.pop();
            }
            false
        }
        _ => false,
    }
}

/// 본문 어디에든 NUL 문자가 있으면 `422` (Phase 91). 모든 JSON 본문 핸들러에 한 곳에서 적용한다.
/// JSON 문자열 안의 NUL 은 반드시 `\u0000` 이스케이프로 오므로(날 NUL 바이트는 문법 오류), 그 글자가
/// 있을 때만 다시 파싱해 위치를 찾는다. 파싱 실패는 아래 본 역직렬화가 같은 오류로 처리한다.
fn reject_nul_in_json(bytes: &[u8]) -> Result<(), AppError> {
    if !bytes.windows(5).any(|w| w == b"u0000") {
        return Ok(());
    }
    let Ok(value) = serde_json::from_slice::<serde_json::Value>(bytes) else {
        return Ok(());
    };
    let mut loc = vec![json!("body")];
    if find_nul(&value, &mut loc) {
        return Err(nul_error(loc));
    }
    Ok(())
}

/// 쿼리 문자열(퍼센트 디코딩 뒤)의 키·값에 NUL 문자가 있으면 `422` (Phase 91, `%00`).
fn reject_nul_in_query(query: &str) -> Result<(), AppError> {
    if !query.contains("%00") {
        return Ok(());
    }
    let Ok(pairs) = serde_urlencoded_deserializer::<Vec<(String, String)>>(query) else {
        return Ok(());
    };
    for (k, v) in pairs {
        if k.contains('\0') || v.contains('\0') {
            return Err(nul_error(vec![json!("query"), json!(k)]));
        }
    }
    Ok(())
}

/// Phase 168: JSON 본문 전체를 받는 제한 시간 (Caddy `read_body` 30초보다 짧게).
pub const JSON_BODY_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);

/// JSON 본문 추출기. 파싱/역직렬화 실패 시 422 `{"detail": [...]}`.
pub struct ApiJson<T>(pub T);

impl<T, S> FromRequest<S> for ApiJson<T>
where
    T: DeserializeOwned,
    S: Send + Sync,
{
    type Rejection = AppError;

    async fn from_request(req: Request, state: &S) -> Result<Self, Self::Rejection> {
        // Phase 168: 본문을 아주 천천히 보내 동시 처리 자리를 오래 잡지 못하게 전체 시간을 제한한다
        let bytes = tokio::time::timeout(
            JSON_BODY_TIMEOUT,
            axum::body::Bytes::from_request(req, state),
        )
        .await
        .map_err(|_| {
            AppError::new(
                "REQUEST_TIMEOUT",
                "요청을 받는 데 너무 오래 걸렸습니다. 연결을 확인하고 다시 시도해 주세요.",
                408,
            )
        })?
        .map_err(|e| AppError::validation_typed(&["body"], "json_invalid", e.body_text()))?;
        if bytes.is_empty() {
            return Err(AppError::validation_typed(
                &["body"],
                "missing",
                "Field required",
            ));
        }
        // Pydantic 요청 모델은 JSON 객체만 받는다 (serde 는 구조체에 배열도 허용하므로 선차단).
        // `ApiJson<serde_json::Value>` 로 받는 핸들러는 자체적으로 타입을 검사한다.
        let first = bytes.iter().find(|b| !b.is_ascii_whitespace()).copied();
        if first == Some(b'[')
            && std::any::type_name::<T>() != std::any::type_name::<serde_json::Value>()
        {
            return Err(AppError::validation_typed(
                &["body"],
                "model_attributes_type",
                "Input should be a valid dictionary or object to extract fields from",
            ));
        }
        reject_nul_in_json(&bytes)?;
        let de = &mut serde_json::Deserializer::from_slice(&bytes);
        match serde_path_to_error::deserialize::<_, T>(de) {
            Ok(v) => Ok(ApiJson(v)),
            Err(e) => {
                let path = e.path().to_string();
                let inner = e.into_inner();
                if inner.is_syntax() || inner.is_eof() {
                    Err(AppError::validation_typed(
                        &["body"],
                        "json_invalid",
                        "JSON decode error",
                    ))
                } else {
                    Err(de_error("body", path, inner.to_string()))
                }
            }
        }
    }
}

/// 쿼리 문자열 추출기. 실패 시 422.
pub struct ApiQuery<T>(pub T);

impl<T, S> FromRequestParts<S> for ApiQuery<T>
where
    T: DeserializeOwned,
    S: Send + Sync,
{
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, _state: &S) -> Result<Self, Self::Rejection> {
        let query = parts.uri.query().unwrap_or("");
        reject_nul_in_query(query)?;
        let de = serde_urlencoded_deserializer(query);
        match de {
            Ok(v) => Ok(ApiQuery(v)),
            Err((path, msg)) => Err(de_error("query", path, msg)),
        }
    }
}

fn serde_urlencoded_deserializer<T: DeserializeOwned>(query: &str) -> Result<T, (String, String)> {
    // axum 의 Query 와 동일하게 serde_urlencoded 사용 (path 정보는 제공되지 않음)
    axum::extract::Query::<T>::try_from_uri(
        &format!("/?{query}")
            .parse()
            .map_err(|_| (String::new(), "invalid query".to_string()))?,
    )
    .map(|q| q.0)
    .map_err(|e| {
        let msg = e.body_text();
        let msg = msg
            .strip_prefix("Failed to deserialize query string: ")
            .unwrap_or(&msg)
            .to_string();
        (String::new(), msg)
    })
}

/// 경로 파라미터 추출기. 실패 시 422.
pub struct ApiPath<T>(pub T);

impl<T, S> FromRequestParts<S> for ApiPath<T>
where
    T: DeserializeOwned + Send,
    S: Send + Sync,
{
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &S) -> Result<Self, Self::Rejection> {
        match axum::extract::Path::<T>::from_request_parts(parts, state).await {
            Ok(p) => Ok(ApiPath(p.0)),
            Err(e) => Err(AppError::validation_typed(
                &["path"],
                "int_parsing",
                e.body_text(),
            )),
        }
    }
}

/// 클라이언트 IP. 신뢰 프록시(FORWARDED_ALLOW_IPS) 에서 온 요청이면 `X-Forwarded-For` 를 사용한다
/// (uvicorn `--proxy-headers --forwarded-allow-ips` 와 동일한 규칙).
#[derive(Debug, Clone)]
pub struct ClientIp(pub String);

fn is_trusted(ip: &IpAddr, trusted: &str) -> bool {
    trusted
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .any(|entry| {
            if entry == "*" {
                return true;
            }
            if let Ok(net) = entry.parse::<ipnet::IpNet>() {
                return net.contains(ip);
            }
            entry.parse::<IpAddr>().is_ok_and(|e| &e == ip)
        })
}

pub fn resolve_client_ip(peer: Option<IpAddr>, xff: Option<&str>, trusted: &str) -> String {
    let Some(peer) = peer else {
        return "testclient".to_string();
    };
    if is_trusted(&peer, trusted)
        && let Some(xff) = xff
    {
        let hosts: Vec<&str> = xff
            .split(',')
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect();
        for host in hosts.iter().rev() {
            match host.parse::<IpAddr>() {
                Ok(ip) if is_trusted(&ip, trusted) => continue,
                _ => return host.to_string(),
            }
        }
        if let Some(first) = hosts.first() {
            return first.to_string();
        }
    }
    peer.to_string()
}

impl FromRequestParts<AppState> for ClientIp {
    type Rejection = std::convert::Infallible;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let peer = parts
            .extensions
            .get::<ConnectInfo<SocketAddr>>()
            .map(|c| c.0.ip());
        let xff = parts
            .headers
            .get("x-forwarded-for")
            .and_then(|v| v.to_str().ok());
        Ok(ClientIp(resolve_client_ip(
            peer,
            xff,
            &state.settings.forwarded_allow_ips,
        )))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trusted_proxy_resolution() {
        let caddy: IpAddr = "172.18.0.5".parse().unwrap();
        let trusted = "172.16.0.0/12";
        assert_eq!(
            resolve_client_ip(Some(caddy), Some("1.2.3.4"), trusted),
            "1.2.3.4"
        );
        assert_eq!(
            resolve_client_ip(Some(caddy), Some("9.9.9.9, 1.2.3.4"), trusted),
            "1.2.3.4"
        );
        let outsider: IpAddr = "8.8.8.8".parse().unwrap();
        assert_eq!(
            resolve_client_ip(Some(outsider), Some("1.2.3.4"), trusted),
            "8.8.8.8"
        );
        assert_eq!(resolve_client_ip(None, None, trusted), "testclient");
    }
}
