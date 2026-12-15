//! `app/api/routers/releases.py` 포팅 (인증된 사용자 전용 Android APK 배포).
//!
//! - `GET /releases/android/latest`     : 최신 APK 메타데이터
//! - `GET /releases/android/latest.apk` : APK 다운로드 (Starlette `FileResponse` 와 같은 헤더 + Range 지원)
//!
//! 두 엔드포인트 모두 `release_download` 레이트리밋이 인증보다 먼저 적용된다.

use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::UNIX_EPOCH;

use axum::body::Body;
use axum::extract::State;
use axum::http::{HeaderMap, HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::{Json, Router};
use chrono::{DateTime, Utc};
use regex::Regex;
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncSeekExt};

use crate::auth::CurrentUser;
use crate::error::{AppError, AppResult};
use crate::routes::diagnostics::limits::LimitReleaseDownload;
use crate::state::AppState;

const APK_MEDIA_TYPE: &str = "application/vnd.android.package-archive";
const CHUNK_SIZE: usize = 64 * 1024;
const MAX_RANGES: usize = 100;

static SAFE_APK_FILENAME_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$").unwrap());
static SHA256_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9a-fA-F]{64}$").unwrap());

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/releases/android/latest", get(get_latest_android_release))
        .route(
            "/releases/android/latest.apk",
            get(download_latest_android_apk),
        )
}

// ---------------------------------------------------------------------------
// latest.json 로딩 (Python 의 관대한 int()/str() 변환 규칙 재현)
// ---------------------------------------------------------------------------

pub(crate) struct ReleaseMeta {
    pub(crate) version_code: i64,
    pub(crate) version_name: Option<String>,
    sha256: Option<String>,
    size_bytes: Option<i64>,
}

/// Python truthiness
fn truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().is_some_and(|f| f != 0.0),
        Value::String(s) => !s.is_empty(),
        Value::Array(a) => !a.is_empty(),
        Value::Object(o) => !o.is_empty(),
    }
}

/// Python `str(x)` (일반적인 JSON 스칼라)
fn py_str(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Bool(true) => "True".into(),
        Value::Bool(false) => "False".into(),
        Value::Null => "None".into(),
        Value::Number(n) => {
            if n.is_f64() {
                py_float_repr(n.as_f64().unwrap_or(0.0))
            } else {
                n.to_string()
            }
        }
        other => other.to_string(),
    }
}

/// `str(data.get(key) or "")`
pub(crate) fn py_str_or_empty(v: Option<&Value>) -> String {
    match v {
        Some(v) if truthy(v) => py_str(v),
        _ => String::new(),
    }
}

/// Phase 95: Android versionCode 상한 (Google Play 허용 최대값).
const MAX_ANDROID_VERSION_CODE: i64 = 2_100_000_000;

/// Python `int(x)` — 실패 시 None
pub(crate) fn py_int(v: &Value) -> Option<i64> {
    match v {
        Value::Bool(b) => Some(*b as i64),
        Value::Number(n) => n.as_i64().or_else(|| {
            n.as_f64()
                .filter(|f| f.is_finite() && f.abs() < 9.2e18)
                .map(|f| f.trunc() as i64)
        }),
        Value::String(s) => {
            let t = s.trim();
            let cleaned: String = if t.contains('_') {
                // Python 은 숫자 사이의 밑줄을 허용한다
                if t.starts_with('_') || t.ends_with('_') || t.contains("__") {
                    return None;
                }
                t.replace('_', "")
            } else {
                t.to_string()
            };
            cleaned.parse::<i64>().ok()
        }
        _ => None,
    }
}

/// Python `repr(float)`
fn py_float_repr(f: f64) -> String {
    let s = format!("{f}");
    if s.contains('.') || s.contains('e') || s.contains("inf") || s.contains("NaN") {
        s
    } else {
        format!("{s}.0")
    }
}

/// `Path.resolve()` (strict=False 와 비슷하게: 존재하면 canonicalize, 아니면 절대 경로)
fn resolve_path(p: &Path) -> PathBuf {
    std::fs::canonicalize(p)
        .or_else(|_| std::path::absolute(p))
        .unwrap_or_else(|_| p.to_path_buf())
}

pub(crate) fn load_latest_android_release_meta(
    releases_dir: &str,
) -> Option<(ReleaseMeta, PathBuf)> {
    let base_dir = resolve_path(Path::new(releases_dir));
    let latest_file = base_dir.join("latest.json");
    if !latest_file.is_file() {
        return None;
    }
    let parsed = (|| -> Result<(ReleaseMeta, PathBuf), String> {
        let text = std::fs::read_to_string(&latest_file).map_err(|e| e.to_string())?;
        let data: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
        let obj = data.as_object().ok_or("latest.json is not an object")?;
        let version_code = obj
            .get("versionCode")
            .filter(|v| !v.is_boolean())
            .and_then(py_int)
            // Phase 95: 앱은 versionCode 를 32비트 정수로 받으므로 Android 허용 범위(1~2,100,000,000)
            // 밖의 값은 최신 버전 정보가 없는 것으로 본다 (`/health` 해석 실패 방지).
            .filter(|c| (1..=MAX_ANDROID_VERSION_CODE).contains(c))
            .ok_or("invalid versionCode")?;
        let version_name = {
            let s = py_str_or_empty(obj.get("versionName"));
            let s = s.trim();
            if s.is_empty() {
                None
            } else {
                Some(s.to_string())
            }
        };
        let file_name = match obj.get("latestFileName") {
            Some(v) if truthy(v) => py_str(v),
            _ => py_str_or_empty(obj.get("fileName")),
        };
        let file_name = file_name.trim().to_string();
        if !SAFE_APK_FILENAME_RE.is_match(&file_name) {
            tracing::warn!(
                "Unsafe APK filename rejected in {}: {:?}",
                latest_file.display(),
                file_name
            );
            return Err(String::new());
        }
        let apk_path = resolve_path(&base_dir.join(&file_name));
        if !apk_path.starts_with(&base_dir) {
            tracing::warn!(
                "Path traversal rejected for APK path: {}",
                apk_path.display()
            );
            return Err(String::new());
        }

        let raw_sha = py_str_or_empty(obj.get("sha256"));
        let raw_sha = raw_sha.trim();
        let sha256 = SHA256_RE.is_match(raw_sha).then(|| raw_sha.to_lowercase());

        let mut size_bytes = None;
        if let Some(raw) = obj.get("sizeBytes").filter(|v| !v.is_null()) {
            let parsed = py_int(raw).ok_or("invalid sizeBytes")?;
            if parsed > 0 {
                size_bytes = Some(parsed);
            }
        }
        if size_bytes.is_none()
            && let Ok(m) = std::fs::metadata(&apk_path)
            && m.is_file()
        {
            size_bytes = Some(m.len() as i64);
        }
        Ok((
            ReleaseMeta {
                version_code,
                version_name,
                sha256,
                size_bytes,
            },
            apk_path,
        ))
    })();
    match parsed {
        Ok(v) => Some(v),
        Err(e) => {
            if !e.is_empty() {
                tracing::warn!("Failed to parse {}: {e}", latest_file.display());
            }
            None
        }
    }
}

// ---------------------------------------------------------------------------
// 핸들러
// ---------------------------------------------------------------------------

async fn get_latest_android_release(
    _limit: LimitReleaseDownload,
    State(state): State<AppState>,
    _user: CurrentUser,
) -> Json<Value> {
    let settings = &state.settings;
    let empty = json!({
        "min_android_version_code": settings.min_android_version_code,
        "latest_android_version_code": null,
        "latest_android_version_name": null,
        "sha256": null,
        "size_bytes": null,
        "download_url": null,
    });
    let Some((meta, apk_path)) = load_latest_android_release_meta(&settings.releases_dir) else {
        return Json(empty);
    };
    if !apk_path.is_file() {
        return Json(empty);
    }
    Json(json!({
        "min_android_version_code": settings.min_android_version_code,
        "latest_android_version_code": meta.version_code,
        "latest_android_version_name": meta.version_name,
        "sha256": meta.sha256,
        "size_bytes": meta.size_bytes,
        "download_url": format!("{}/releases/android/latest.apk", settings.api_v1_prefix),
    }))
}

fn release_not_found() -> AppError {
    AppError::new(
        "RELEASE_NOT_FOUND",
        "최신 APK 파일을 찾을 수 없습니다.",
        404,
    )
}

async fn download_latest_android_apk(
    _limit: LimitReleaseDownload,
    State(state): State<AppState>,
    _user: CurrentUser,
    req_headers: HeaderMap,
) -> AppResult<Response> {
    let Some((_meta, apk_path)) = load_latest_android_release_meta(&state.settings.releases_dir)
    else {
        return Err(release_not_found());
    };
    if !apk_path.is_file() {
        return Err(release_not_found());
    }
    let filename = apk_path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    file_response(&apk_path, &filename, &req_headers).await
}

// ---------------------------------------------------------------------------
// Starlette FileResponse 재현
// ---------------------------------------------------------------------------

/// Starlette `FileResponse(path, media_type=APK, filename=..., headers={Cache-Control, X-Content-Type-Options})`
async fn file_response(
    path: &Path,
    filename: &str,
    req_headers: &HeaderMap,
) -> AppResult<Response> {
    let meta = tokio::fs::metadata(path).await?;
    let size = meta.len();
    let mtime = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .unwrap_or_default();
    let mtime_float = mtime.as_secs() as f64 + mtime.subsec_nanos() as f64 * 1e-9;
    let last_modified = DateTime::<Utc>::from_timestamp(mtime.as_secs() as i64, 0)
        .unwrap_or_default()
        .format("%a, %d %b %Y %H:%M:%S GMT")
        .to_string();
    let etag = format!(
        "\"{}\"",
        md5_hex(format!("{}-{}", py_float_repr(mtime_float), size).as_bytes())
    );

    let mut headers = HeaderMap::new();
    let set = |h: &mut HeaderMap, k: &'static str, v: &str| {
        if let Ok(v) = HeaderValue::from_str(v) {
            h.insert(k, v);
        }
    };
    set(&mut headers, "cache-control", "private, no-store");
    set(&mut headers, "x-content-type-options", "nosniff");
    set(&mut headers, "content-type", APK_MEDIA_TYPE);
    set(&mut headers, "accept-ranges", "bytes");
    // 파일명은 안전 문자([A-Za-z0-9._-])만 허용되므로 quote() 결과가 원본과 같다
    set(
        &mut headers,
        "content-disposition",
        &format!("attachment; filename=\"{filename}\""),
    );
    set(&mut headers, "content-length", &size.to_string());
    set(&mut headers, "last-modified", &last_modified);
    set(&mut headers, "etag", &etag);

    let http_range = req_headers.get(header::RANGE).and_then(|v| v.to_str().ok());
    let if_range = req_headers
        .get(header::IF_RANGE)
        .and_then(|v| v.to_str().ok());
    let use_range = match (http_range, if_range) {
        (None, _) => false,
        (Some(_), Some(ir)) => !ir.starts_with("W/") && (ir == last_modified || ir == etag),
        (Some(_), None) => true,
    };

    if use_range {
        match parse_range_header(http_range.unwrap_or_default(), size) {
            Err(RangeError::Malformed(msg)) => {
                return Ok(plain_text(StatusCode::BAD_REQUEST, msg, HeaderMap::new()));
            }
            Err(RangeError::NotSatisfiable) => {
                let mut h = HeaderMap::new();
                set(&mut h, "content-range", &format!("bytes */{size}"));
                return Ok(plain_text(
                    StatusCode::RANGE_NOT_SATISFIABLE,
                    String::new(),
                    h,
                ));
            }
            Ok(ranges) if ranges.len() == 1 => {
                let (start, end) = ranges[0];
                set(
                    &mut headers,
                    "content-range",
                    &format!("bytes {start}-{}/{size}", end - 1),
                );
                set(&mut headers, "content-length", &(end - start).to_string());
                let body = stream_file(path.to_path_buf(), vec![(start, end)], None);
                return Ok(build(StatusCode::PARTIAL_CONTENT, headers, body));
            }
            Ok(ranges) if ranges.len() > 1 => {
                let boundary = hex::encode(rand_bytes::<13>());
                let part_header = |start: u64, end: u64| {
                    format!(
                        "--{boundary}\r\nContent-Type: {APK_MEDIA_TYPE}\r\nContent-Range: bytes {start}-{}/{size}\r\n\r\n",
                        end - 1
                    )
                };
                let content_length: u64 = ranges
                    .iter()
                    .map(|(s, e)| part_header(*s, *e).len() as u64 + (e - s) + 2)
                    .sum::<u64>()
                    + 4
                    + boundary.len() as u64;
                set(
                    &mut headers,
                    "content-type",
                    &format!("multipart/byteranges; boundary={boundary}"),
                );
                set(&mut headers, "content-length", &content_length.to_string());
                let parts: Vec<String> = ranges.iter().map(|(s, e)| part_header(*s, *e)).collect();
                let body = stream_file(
                    path.to_path_buf(),
                    ranges,
                    Some((parts, format!("--{boundary}--"))),
                );
                return Ok(build(StatusCode::PARTIAL_CONTENT, headers, body));
            }
            Ok(_) => {}
        }
    }
    let body = stream_file(path.to_path_buf(), vec![(0, size)], None);
    Ok(build(StatusCode::OK, headers, body))
}

fn build(status: StatusCode, headers: HeaderMap, body: Body) -> Response {
    let mut resp = Response::new(body);
    *resp.status_mut() = status;
    *resp.headers_mut() = headers;
    resp
}

fn plain_text(status: StatusCode, body: String, extra: HeaderMap) -> Response {
    let mut resp = (
        status,
        [(header::CONTENT_TYPE, "text/plain; charset=utf-8")],
        body,
    )
        .into_response();
    resp.headers_mut().extend(extra);
    resp
}

fn rand_bytes<const N: usize>() -> [u8; N] {
    let mut out = [0u8; N];
    let u = uuid::Uuid::new_v4();
    let u2 = uuid::Uuid::new_v4();
    let src: Vec<u8> = u.as_bytes().iter().chain(u2.as_bytes()).copied().collect();
    out.copy_from_slice(&src[..N]);
    out
}

/// 파일의 (start, end) 구간들을 64KiB 청크로 스트리밍. multipart 이면 각 구간 앞에 헤더, 뒤에 CRLF.
fn stream_file(
    path: PathBuf,
    ranges: Vec<(u64, u64)>,
    multipart: Option<(Vec<String>, String)>,
) -> Body {
    // fuse(): 압축 레이어가 종료 후 다시 poll 해도 panic 하지 않도록
    let stream = futures::StreamExt::fuse(async_stream(path, ranges, multipart));
    Body::from_stream(stream)
}

fn async_stream(
    path: PathBuf,
    ranges: Vec<(u64, u64)>,
    multipart: Option<(Vec<String>, String)>,
) -> impl futures::Stream<Item = std::io::Result<Vec<u8>>> + Send {
    enum Step {
        Header(usize),
        Data(usize, u64),
        Crlf(usize),
        Trailer,
        Done,
    }
    struct St {
        path: PathBuf,
        file: Option<tokio::fs::File>,
        ranges: Vec<(u64, u64)>,
        multipart: Option<(Vec<String>, String)>,
        step: Step,
    }
    let first = if multipart.is_some() {
        Step::Header(0)
    } else if ranges.is_empty() {
        Step::Done
    } else {
        Step::Data(0, ranges[0].0)
    };
    let st = St {
        path,
        file: None,
        ranges,
        multipart,
        step: first,
    };
    futures::stream::unfold(st, |mut st| async move {
        loop {
            match st.step {
                Step::Done => return None,
                Step::Header(i) => {
                    let h = st
                        .multipart
                        .as_ref()
                        .map(|m| m.0[i].clone())
                        .unwrap_or_default();
                    st.step = Step::Data(i, st.ranges[i].0);
                    return Some((Ok(h.into_bytes()), st));
                }
                Step::Crlf(i) => {
                    st.step = if i + 1 < st.ranges.len() {
                        Step::Header(i + 1)
                    } else {
                        Step::Trailer
                    };
                    return Some((Ok(b"\r\n".to_vec()), st));
                }
                Step::Trailer => {
                    let t = st
                        .multipart
                        .as_ref()
                        .map(|m| m.1.clone())
                        .unwrap_or_default();
                    st.step = Step::Done;
                    return Some((Ok(t.into_bytes()), st));
                }
                Step::Data(i, pos) => {
                    let end = st.ranges[i].1;
                    if pos >= end {
                        st.step = if st.multipart.is_some() {
                            Step::Crlf(i)
                        } else if i + 1 < st.ranges.len() {
                            Step::Data(i + 1, st.ranges[i + 1].0)
                        } else {
                            Step::Done
                        };
                        continue;
                    }
                    if st.file.is_none() {
                        match tokio::fs::File::open(&st.path).await {
                            Ok(f) => st.file = Some(f),
                            Err(e) => {
                                st.step = Step::Done;
                                return Some((Err(e), st));
                            }
                        }
                    }
                    let file = st.file.as_mut().expect("file opened");
                    if let Err(e) = file.seek(std::io::SeekFrom::Start(pos)).await {
                        st.step = Step::Done;
                        return Some((Err(e), st));
                    }
                    let want = ((end - pos) as usize).min(CHUNK_SIZE);
                    let mut buf = vec![0u8; want];
                    match file.read(&mut buf).await {
                        Ok(0) => {
                            st.step = Step::Done;
                            return Some((
                                Err(std::io::Error::new(
                                    std::io::ErrorKind::UnexpectedEof,
                                    "file is shorter than expected",
                                )),
                                st,
                            ));
                        }
                        Ok(n) => {
                            buf.truncate(n);
                            st.step = Step::Data(i, pos + n as u64);
                            return Some((Ok(buf), st));
                        }
                        Err(e) => {
                            st.step = Step::Done;
                            return Some((Err(e), st));
                        }
                    }
                }
            }
        }
    })
}

enum RangeError {
    Malformed(String),
    NotSatisfiable,
}

/// Starlette `FileResponse._parse_range_header` 와 동일한 규칙. 반환 구간은 [start, end).
fn parse_range_header(http_range: &str, file_size: u64) -> Result<Vec<(u64, u64)>, RangeError> {
    let Some((units, range_)) = http_range.split_once('=') else {
        return Err(RangeError::Malformed("Malformed range header.".into()));
    };
    if units.trim().to_lowercase() != "bytes" {
        return Err(RangeError::Malformed("Only support bytes range".into()));
    }
    if range_.matches(',').count() + 1 > MAX_RANGES {
        return Ok(Vec::new());
    }
    let py_int = |s: &str| -> Option<i128> { s.parse::<i128>().ok() };
    let size = file_size as i128;
    let mut ranges: Vec<(i128, i128)> = Vec::new();
    for part in range_.split(',') {
        let part = part.trim();
        if part.is_empty() || part == "-" || !part.contains('-') {
            continue;
        }
        let (start_str, end_str) = part.split_once('-').unwrap_or_default();
        let (start_str, end_str) = (start_str.trim(), end_str.trim());
        let start = if !start_str.is_empty() {
            py_int(start_str)
        } else {
            py_int(end_str).map(|e| (size - e).max(0))
        };
        let Some(start) = start else { continue };
        let end = if !start_str.is_empty() && !end_str.is_empty() {
            match py_int(end_str) {
                Some(e) if e < size => e + 1,
                Some(_) => size,
                None => continue,
            }
        } else {
            size
        };
        ranges.push((start, end));
    }
    if ranges.is_empty() {
        return Err(RangeError::Malformed(
            "Range header: range must be requested".into(),
        ));
    }
    if ranges.iter().any(|(s, _)| !(0 <= *s && *s < size)) {
        return Err(RangeError::NotSatisfiable);
    }
    if ranges.iter().any(|(s, e)| s >= e) {
        return Err(RangeError::Malformed(
            "Range header: start must be less than end".into(),
        ));
    }
    let to_u = |v: Vec<(i128, i128)>| v.into_iter().map(|(s, e)| (s as u64, e as u64)).collect();
    if ranges.len() == 1 {
        return Ok(to_u(ranges));
    }
    ranges.sort();
    let mut result = vec![ranges[0]];
    for (start, end) in ranges.into_iter().skip(1) {
        let last = result.last_mut().expect("non-empty");
        if start <= last.1 {
            last.1 = last.1.max(end);
        } else {
            result.push((start, end));
        }
    }
    Ok(to_u(result))
}

// ---------------------------------------------------------------------------
// MD5 (ETag 계산 전용, Starlette 와 같은 값)
// ---------------------------------------------------------------------------

fn md5_hex(input: &[u8]) -> String {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5,
        9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10,
        15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    let k: Vec<u32> = (0..64)
        .map(|i| ((i as f64 + 1.0).sin().abs() * 4294967296.0) as u32)
        .collect();
    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;
    let mut msg = input.to_vec();
    let bit_len = (input.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_le_bytes());
    for chunk in msg.chunks(64) {
        let m: Vec<u32> = chunk
            .chunks(4)
            .map(|w| u32::from_le_bytes([w[0], w[1], w[2], w[3]]))
            .collect();
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i / 16 {
                0 => ((b & c) | (!b & d), i),
                1 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                2 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let f = f.wrapping_add(a).wrapping_add(k[i]).wrapping_add(m[g]);
            a = d;
            d = c;
            c = b;
            b = b.wrapping_add(f.rotate_left(S[i]));
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    let mut out = Vec::with_capacity(16);
    for v in [a0, b0, c0, d0] {
        out.extend_from_slice(&v.to_le_bytes());
    }
    hex::encode(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn md5_matches_known_vectors() {
        assert_eq!(md5_hex(b""), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(
            md5_hex(b"The quick brown fox jumps over the lazy dog"),
            "9e107d9d372bb6826bd81d3542a419d6"
        );
    }

    #[test]
    fn python_like_conversions() {
        assert_eq!(py_float_repr(1765251234.0), "1765251234.0");
        assert_eq!(py_float_repr(1765251234.25), "1765251234.25");
        assert_eq!(py_int(&json!("25")), Some(25));
        assert_eq!(py_int(&json!(25.9)), Some(25));
        assert_eq!(py_int(&json!("25.0")), None);
        assert_eq!(py_str(&json!(1.0)), "1.0");
    }

    #[test]
    fn range_parsing_like_starlette() {
        assert!(matches!(parse_range_header("bytes=0-9", 100), Ok(r) if r == vec![(0, 10)]));
        assert!(matches!(parse_range_header("bytes=-10", 100), Ok(r) if r == vec![(90, 100)]));
        assert!(matches!(parse_range_header("bytes=50-", 100), Ok(r) if r == vec![(50, 100)]));
        assert!(matches!(
            parse_range_header("bytes=0-9,5-20,50-60", 100),
            Ok(r) if r == vec![(0, 21), (50, 61)]
        ));
        assert!(matches!(
            parse_range_header("bytes=200-300", 100),
            Err(RangeError::NotSatisfiable)
        ));
        assert!(matches!(
            parse_range_header("items=0-1", 100),
            Err(RangeError::Malformed(_))
        ));
    }
}
