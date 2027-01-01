//! 품목 이미지 저장소 (`app/services/media.py`).

use std::path::{Component, Path, PathBuf};
use std::sync::LazyLock;

use chrono::Duration;
use regex::Regex;

use crate::config::Settings;
use crate::db::{Db, Tx};
use crate::error::{AppError, AppResult};
use crate::params;
use crate::services::household_lock::for_update_suffix;
use crate::time::utc_now;

/// 업로드 키 유효 시간(초). `photo-upload-url` 응답의 `expires_in_seconds` 와 같다.
pub const MEDIA_UPLOAD_TTL_SECONDS: i64 = 300;
/// 업로드 키가 만료된 뒤 품목에 쓰이지 않은 채 이 시간이 지나면 주기 정리 작업이 키·파일을 지운다 (Phase 62).
pub const MEDIA_UPLOAD_UNCLAIMED_GRACE_HOURS: i64 = 24;

static MEDIA_KEY_PATTERN: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^households/(\d+)/items/\d{8}/[0-9a-f]{32}_(detail|thumb)\.webp$").unwrap()
});

pub fn extract_household_id_from_media_key(image_key: &str) -> AppResult<i64> {
    let clean = image_key.trim_start_matches('/');
    MEDIA_KEY_PATTERN
        .captures(clean)
        .and_then(|c| c.get(1))
        .and_then(|m| m.as_str().parse::<i64>().ok())
        .ok_or_else(|| {
            AppError::new(
                "INVALID_MEDIA_KEY",
                "유효하지 않은 미디어 키 형식입니다.",
                400,
            )
        })
}

pub fn is_valid_webp_bytes(payload: &[u8]) -> bool {
    // Phase 259: 머리말만 보던 검사를 RIFF 조각 목록 검사로 바꿨다
    inspect_webp(payload).is_ok()
}

/// Phase 259: WebP 조각 목록을 훑어본 결과.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WebpInspection {
    /// `EXIF` 또는 `XMP ` 조각이 들어 있는지(촬영 위치 같은 부가 정보가 실릴 수 있다).
    pub has_metadata: bool,
}

/// Phase 259: WebP 파일이 아니거나 조각 크기가 맞지 않는다.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MalformedWebp;

/// Phase 259: 부가 정보(EXIF·XMP)가 든 사진을 거절할 때의 오류 코드 — 잘못된 이미지와 같은 코드(앱이 이미
/// 아는 코드)이고 안내 문구만 다르다.
pub const MEDIA_METADATA_ERROR_CODE: &str = "INVALID_MEDIA_FORMAT";
/// Phase 259: 부가 정보(EXIF·XMP)가 든 사진을 거절할 때의 안내 문구.
pub const MEDIA_METADATA_ERROR_MESSAGE: &str =
    "사진에 들어 있는 부가 정보(촬영 위치 등)를 지운 뒤 다시 올려 주세요.";

/// Phase 259: WebP(RIFF) 조각 목록을 처음부터 끝까지 훑는다. 공식 앱은 사진을 다시 인코딩해 올리므로
/// (`Bitmap.compress` — `VP8 `/`VP8L`, 또는 `VP8X` + `ICCP`·`ALPH`) 부가 정보가 없지만, 다른 클라이언트는
/// 촬영 위치가 든 `EXIF`·`XMP ` 조각을 실어 보낼 수 있다. 파일은 올린 그대로 저장되어 가구 구성원 모두가
/// 받으므로 그런 조각이 있는지 알려 준다.
///
/// 규칙 (받은 버퍼만 읽고 따로 할당하지 않는다. 조각 하나에 한 번씩만 돌므로 버퍼 길이/8 번 이내로 끝난다):
/// - 앞 12바이트는 `RIFF` + 크기(4바이트, 읽지 않음) + `WEBP`
/// - 그 뒤는 조각의 나열: 이름 4바이트 + 크기 4바이트(리틀 엔디언) + 내용. 내용 길이가 홀수면 채움 1바이트
///   (마지막 조각의 채움 바이트는 없어도 된다)
/// - 첫 조각은 `VP8 `·`VP8L`·`VP8X` 중 하나여야 한다
/// - 조각의 내용이 버퍼 끝을 넘으면 깨진 파일
/// - 마지막 조각 뒤에 8바이트 미만이 남으면 거기서 끝낸다(조각 머리말이 들어갈 수 없는 길이)
/// - 조각 이름이 정확히 `EXIF` 또는 `XMP ` 이면 부가 정보가 있는 것으로 본다. 다른 조각(`ICCP`·`ALPH`·
///   `ANIM`·`ANMF`·모르는 이름)은 그대로 둔다
/// - Phase 265: RIFF 머리말의 크기 값(`8 + 크기` = 선언한 끝)이 버퍼보다 짧고 조각의 경계(첫 조각 뒤)에 딱 맞으면
///   거기까지가 파일이다. 그 뒤에 덧붙은 바이트는 깨진 파일로 보지 않는다(전에는 8바이트 이상 덧붙으면 조각으로
///   읽다가 깨진 파일이라고 거절했다). 다만 덧붙은 바이트가 조각으로 읽히는 동안은 `EXIF`·`XMP ` 이름을 계속
///   찾는다 — 선언한 크기 밖에 붙인 부가 정보도 거절한다. 조각으로 읽히지 않는 데서 멈춘다
/// - 선언한 끝이 버퍼 끝이거나 그보다 크거나(잘린 파일·채움 없는 마지막 조각), 조각 경계가 아니면(크기 값이
///   0 인 파일 등) 전과 같이 받은 버퍼 전체를 조각으로 읽는다
pub fn inspect_webp(payload: &[u8]) -> Result<WebpInspection, MalformedWebp> {
    inspect_webp_upload(payload).map(|u| WebpInspection {
        has_metadata: u.has_metadata,
    })
}

/// Phase 265: [`inspect_webp`] 의 결과 + 저장할 길이.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WebpUpload {
    pub has_metadata: bool,
    /// 저장할 앞부분의 길이. RIFF 머리말이 선언한 끝 뒤에 덧붙은 바이트가 있으면 선언한 끝, 아니면 버퍼 전체.
    pub keep_len: usize,
}

/// Phase 265: 저장할 바이트 — 선언한 끝 뒤에 덧붙은 바이트(확인하지 않은 내용)는 버린다. 선언한 끝이 홀수
/// 자리면 RIFF 규칙대로 채움 0 하나를 붙인다(올라온 바이트가 아니라 서버가 쓰는 0).
pub fn webp_bytes_to_store(payload: &[u8], keep_len: usize) -> std::borrow::Cow<'_, [u8]> {
    let keep_len = keep_len.min(payload.len());
    if keep_len == payload.len() {
        return std::borrow::Cow::Borrowed(payload);
    }
    if keep_len % 2 == 1 {
        let mut out = payload[..keep_len].to_vec();
        out.push(0);
        return std::borrow::Cow::Owned(out);
    }
    std::borrow::Cow::Borrowed(&payload[..keep_len])
}

/// Phase 265: 덧붙은 바이트를 조각으로 읽히는 동안만 훑어 `EXIF`·`XMP ` 조각이 있는지 본다(깨진 파일로 보지 않음).
fn trailing_has_metadata(mut rest: &[u8]) -> bool {
    const CHUNK_HEADER: usize = 8;
    while rest.len() >= CHUNK_HEADER {
        let size = u32::from_le_bytes([rest[4], rest[5], rest[6], rest[7]]) as u64;
        let body = &rest[CHUNK_HEADER..];
        if size > body.len() as u64 {
            return false;
        }
        if matches!(&rest[..4], b"EXIF" | b"XMP ") {
            return true;
        }
        let advance = (size + (size & 1)).min(body.len() as u64) as usize;
        rest = &body[advance..];
    }
    false
}

/// Phase 265: [`inspect_webp`] 와 같은 검사 + 저장할 길이([`WebpUpload::keep_len`]).
pub fn inspect_webp_upload(payload: &[u8]) -> Result<WebpUpload, MalformedWebp> {
    const HEADER: usize = 12;
    const CHUNK_HEADER: usize = 8;
    if payload.len() < HEADER || &payload[..4] != b"RIFF" || &payload[8..12] != b"WEBP" {
        return Err(MalformedWebp);
    }
    let len = payload.len();
    // Phase 265: RIFF 머리말이 선언한 끝(버퍼보다 짧을 때만 쓴다)
    let declared = 8 + u32::from_le_bytes([payload[4], payload[5], payload[6], payload[7]]) as u64;
    let at_declared_end = |pos: usize| declared < len as u64 && pos as u64 == declared;
    let mut pos = HEADER;
    let mut first = true;
    let mut has_metadata = false;
    let mut keep_len = len;
    loop {
        if !first && at_declared_end(pos) {
            keep_len = pos;
            break;
        }
        if len - pos < CHUNK_HEADER {
            break;
        }
        let rest = &payload[pos..];
        let name = &rest[..4];
        let size = u32::from_le_bytes([rest[4], rest[5], rest[6], rest[7]]) as u64;
        let body_len = (rest.len() - CHUNK_HEADER) as u64;
        if size > body_len {
            return Err(MalformedWebp);
        }
        if first && !matches!(name, b"VP8 " | b"VP8L" | b"VP8X") {
            return Err(MalformedWebp);
        }
        first = false;
        if matches!(name, b"EXIF" | b"XMP ") {
            has_metadata = true;
        }
        let unpadded = pos + CHUNK_HEADER + size as usize;
        // Phase 265: 홀수 길이 마지막 조각에 채움 바이트 없이 선언한 끝이 오는 파일
        if size & 1 == 1 && at_declared_end(unpadded) {
            keep_len = unpadded;
            break;
        }
        // 홀수 길이면 채움 1바이트 (마지막 조각에는 없을 수 있다)
        pos = (unpadded + (size & 1) as usize).min(len);
    }
    if first {
        // 조각이 하나도 없다
        return Err(MalformedWebp);
    }
    if keep_len < len {
        // 선언한 끝 뒤에 덧붙은 바이트: 저장하지는 않지만 부가 정보 조각이면 거절하도록 알린다.
        // 끝이 홀수 자리면 조각은 채움 뒤(짝수 자리)에서 시작하는 것이 규칙이지만 바로 붙인 것도 본다.
        let tail = &payload[keep_len..];
        has_metadata = has_metadata
            || trailing_has_metadata(tail)
            || (keep_len % 2 == 1 && trailing_has_metadata(&tail[1..]));
    }
    Ok(WebpUpload {
        has_metadata,
        keep_len,
    })
}

/// (detail_key, thumb_key)
pub fn generate_item_image_keys(household_id: i64) -> (String, String) {
    let date_part = utc_now().format("%Y%m%d").to_string();
    let uid = uuid::Uuid::new_v4().simple().to_string();
    (
        format!("households/{household_id}/items/{date_part}/{uid}_detail.webp"),
        format!("households/{household_id}/items/{date_part}/{uid}_thumb.webp"),
    )
}

fn normalize(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for c in path.components() {
        match c {
            Component::ParentDir => {
                out.pop();
            }
            Component::CurDir => {}
            other => out.push(other.as_os_str()),
        }
    }
    out
}

fn absolute(path: &Path) -> PathBuf {
    if path.is_absolute() {
        normalize(path)
    } else {
        normalize(&std::env::current_dir().unwrap_or_default().join(path))
    }
}

/// 미디어 키 → 저장 경로 (경로 탈출 방지).
pub fn resolve_media_path(settings: &Settings, image_key: &str) -> AppResult<PathBuf> {
    let clean = image_key.trim_start_matches('/');
    if clean.is_empty() || clean.split('/').any(|s| s == "..") {
        return Err(AppError::new(
            "INVALID_MEDIA_KEY",
            "유효하지 않은 미디어 키입니다.",
            400,
        ));
    }
    let base = absolute(Path::new(&settings.media_storage_dir));
    let target = normalize(&base.join(clean));
    if !target.starts_with(&base) {
        return Err(AppError::new(
            "INVALID_MEDIA_KEY",
            "허용되지 않은 미디어 경로입니다.",
            400,
        ));
    }
    Ok(target)
}

pub fn build_media_url(settings: &Settings, image_key: Option<&str>) -> Option<String> {
    let key = image_key.filter(|k| !k.is_empty())?;
    let base = settings.media_public_base_url.trim_end_matches('/');
    let key = key.trim_start_matches('/');
    Some(if base.is_empty() {
        format!("{}/media/{key}", settings.api_v1_prefix)
    } else {
        format!("{base}/{key}")
    })
}

pub fn build_upload_url(settings: &Settings, image_key: &str) -> String {
    format!(
        "{}/media/upload/{}",
        settings.api_v1_prefix,
        image_key.trim_start_matches('/')
    )
}

pub async fn save_media_bytes(
    settings: &Settings,
    image_key: &str,
    payload: &[u8],
) -> AppResult<PathBuf> {
    extract_household_id_from_media_key(image_key)?;
    let is_thumb = image_key.ends_with("_thumb.webp");
    let max_bytes = if is_thumb {
        settings.media_max_thumb_bytes
    } else {
        settings.media_max_detail_bytes
    };
    if payload.is_empty() {
        return Err(AppError::new(
            "EMPTY_MEDIA_FILE",
            "빈 이미지 파일은 업로드할 수 없습니다.",
            400,
        ));
    }
    if payload.len() > max_bytes {
        return Err(AppError::new(
            "MEDIA_FILE_TOO_LARGE",
            format!("이미지 크기가 상한({}KB)을 초과했습니다.", max_bytes / 1024),
            413,
        ));
    }
    // Phase 259: 조각 목록까지 확인하고, 부가 정보(EXIF·XMP — 촬영 위치 등)가 든 사진은 저장하지 않는다
    // Phase 265: RIFF 머리말이 선언한 끝 뒤에 덧붙은 바이트는 깨진 파일로 보지 않고, 저장하지도 않는다
    let stored = match inspect_webp_upload(payload) {
        Err(MalformedWebp) => {
            return Err(AppError::new(
                "INVALID_MEDIA_FORMAT",
                "유효한 WebP 이미지 파일이 아닙니다.",
                400,
            ));
        }
        Ok(WebpUpload {
            has_metadata: true, ..
        }) => {
            return Err(AppError::new(
                MEDIA_METADATA_ERROR_CODE,
                MEDIA_METADATA_ERROR_MESSAGE,
                400,
            ));
        }
        Ok(WebpUpload {
            has_metadata: false,
            keep_len,
        }) => webp_bytes_to_store(payload, keep_len),
    };
    let target = resolve_media_path(settings, image_key)?;
    if let Some(parent) = target.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }
    // Phase 83: 같은 키 재업로드가 최종 경로에 바로 쓰면 동시에 읽는 요청이 잘린 파일을 받고, 쓰다 실패하면
    // 깨진 파일이 남는다. 같은 디렉터리의 임시 파일에 다 쓴 뒤 이름을 바꿔 한 번에 교체한다.
    let file_name = target
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    let tmp = target.with_file_name(format!(
        ".{file_name}.tmp-{}",
        uuid::Uuid::new_v4().simple()
    ));
    if let Err(err) = tokio::fs::write(&tmp, &stored).await {
        let _ = tokio::fs::remove_file(&tmp).await;
        return Err(err.into());
    }
    if let Err(err) = tokio::fs::rename(&tmp, &target).await {
        let _ = tokio::fs::remove_file(&tmp).await;
        return Err(err.into());
    }
    Ok(target)
}

/// 파일 삭제 (키가 없거나 잘못되었거나 파일이 없으면 조용히 무시).
pub async fn delete_media_file(settings: &Settings, image_key: Option<&str>) {
    let Some(key) = image_key.filter(|k| !k.is_empty()) else {
        return;
    };
    if let Ok(target) = resolve_media_path(settings, key)
        && target.is_file()
    {
        let _ = tokio::fs::remove_file(target).await;
    }
}

/// 소비·폐기 후 retention_days 가 지난 품목의 detail 이미지를 정리한다.
///
/// Phase 56: DB 를 먼저 갱신·커밋한 뒤 파일을 지운다. 커밋 전에 지우면 커밋 실패 시 품목이
/// 없는 파일을 가리키게 된다. 반대로 커밋 후 삭제가 실패하면 고아 파일만 남는다(경고 로그).
pub async fn cleanup_expired_detail_images(
    db: &Db,
    settings: &Settings,
    retention_days: i64,
) -> AppResult<u64> {
    let cutoff = utc_now() - Duration::days(retention_days);
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT id, detail_image_key FROM items WHERE status IN ('CONSUMED', 'DISCARDED') \
             AND detail_image_key IS NOT NULL AND COALESCE(finished_at, updated_at) <= $1 \
             ORDER BY id",
            params![cutoff],
        )
        .await?;
    let mut keys: Vec<String> = Vec::with_capacity(rows.len());
    let mut cleaned: u64 = 0;
    for r in &rows {
        let id: i64 = r.get("id")?;
        let Some(key) = r.get::<Option<String>>("detail_image_key")? else {
            continue;
        };
        // SELECT 뒤 같은 품목이 다시 ACTIVE 가 되거나(묶음 추가) 새 사진으로 바뀌었으면 건드리지 않는다.
        // 품목 id 만으로 비우면 새 키를 지우고 옛 파일을 지워, 새 사진을 잃고 새 파일이 고아가 된다.
        let updated = tx
            .execute(
                "UPDATE items SET detail_image_key = NULL, updated_at = $1 WHERE id = $2 \
                 AND detail_image_key = $3 AND status IN ('CONSUMED', 'DISCARDED') \
                 AND COALESCE(finished_at, updated_at) <= $4",
                params![utc_now(), id, &key, cutoff],
            )
            .await?;
        if updated != 1 {
            continue;
        }
        cleaned += 1;
        // Phase 62: 업로드 키 기록도 함께 정리 (다른 품목이 쓰는 키면 파일을 남김)
        keys.extend(release_media_keys(&mut tx, id, &[key]).await?);
    }
    tx.commit().await?;
    for key in &keys {
        remove_media_file_logged(settings, key).await;
    }
    Ok(cleaned)
}

/// 커밋 뒤 파일 삭제. 실패해도 DB 는 이미 정리되었으므로 경고만 남긴다.
async fn remove_media_file_logged(settings: &Settings, key: &str) {
    let Ok(target) = resolve_media_path(settings, key) else {
        tracing::warn!("Skipping media cleanup for invalid key {key:?}");
        return;
    };
    match tokio::fs::remove_file(&target).await {
        Ok(()) => {}
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
        Err(e) => tracing::warn!("Failed to delete media file {key:?} after cleanup commit: {e}"),
    }
}

// ---------------------------------------------------------------------------
// Phase 62: 업로드 키 발급 기록 (`media_uploads`)
//
// - 키 발급 시 detail·thumb 두 키를 가구·발급자·만료 시각과 함께 기록한다.
// - PUT 은 발급된 키만, 발급받은 사용자만, 만료 전에만 받는다. 품목에 연결되기 전에는 같은 사용자가
//   다시 올릴 수 있다(응답을 못 받은 네트워크 재시도·토큰 갱신 후 재전송 대비, 덮어쓰기). 품목에 연결된
//   뒤에는 `409 MEDIA_ALREADY_UPLOADED`.
// - 품목 생성·수정은 같은 가구에 발급되어 업로드까지 끝났고 다른 품목이 쓰지 않는 키만 받고, 같은
//   트랜잭션에서 `claimed_item_id` 를 기록한다.
// - 품목 사진 교체·삭제, 품목 삭제, 보관 장소 일괄 삭제, 소비·폐기 후 사진 정리 때 키 행도 지운다.

struct MediaUploadRow {
    household_id: i64,
    issued_by: Option<i64>,
    expires_at: chrono::DateTime<chrono::Utc>,
    uploaded_at: Option<chrono::DateTime<chrono::Utc>>,
    claimed_item_id: Option<i64>,
}

async fn fetch_media_upload(
    tx: &mut Tx,
    key: &str,
    lock: bool,
) -> AppResult<Option<MediaUploadRow>> {
    let sql = format!(
        "SELECT household_id, issued_by, expires_at, uploaded_at, claimed_item_id \
         FROM media_uploads WHERE key = $1{}",
        if lock { for_update_suffix(tx) } else { "" }
    );
    let Some(r) = tx.fetch_optional(&sql, params![key]).await? else {
        return Ok(None);
    };
    Ok(Some(MediaUploadRow {
        household_id: r.get("household_id")?,
        issued_by: r.get("issued_by")?,
        expires_at: r.get("expires_at")?,
        uploaded_at: r.get("uploaded_at")?,
        claimed_item_id: r.get("claimed_item_id")?,
    }))
}

/// 발급한 업로드 키를 기록한다.
pub async fn record_issued_media_keys(
    tx: &mut Tx,
    household_id: i64,
    user_id: i64,
    keys: &[&str],
) -> AppResult<()> {
    let now = utc_now();
    let expires_at = now + Duration::seconds(MEDIA_UPLOAD_TTL_SECONDS);
    for key in keys {
        tx.execute(
            "INSERT INTO media_uploads (key, household_id, issued_by, issued_at, expires_at) \
             VALUES ($1, $2, $3, $4, $5)",
            params![*key, household_id, user_id, now, expires_at],
        )
        .await?;
    }
    Ok(())
}

/// PUT 업로드 허용 여부. `lock` 이면 PostgreSQL 에서 키 행을 잠근다(같은 트랜잭션에서 업로드 기록).
pub async fn check_media_upload_allowed(
    tx: &mut Tx,
    key: &str,
    household_id: i64,
    user_id: i64,
    lock: bool,
) -> AppResult<()> {
    let row = fetch_media_upload(tx, key, lock)
        .await?
        .filter(|r| r.household_id == household_id)
        .ok_or_else(|| {
            AppError::not_found("MEDIA_KEY_NOT_ISSUED", "발급되지 않은 업로드 키입니다.")
        })?;
    if row.claimed_item_id.is_some() {
        return Err(AppError::new(
            "MEDIA_ALREADY_UPLOADED",
            "이미 품목에 쓰인 사진은 다시 올릴 수 없습니다.",
            409,
        ));
    }
    if row.issued_by != Some(user_id) {
        return Err(AppError::forbidden(
            "업로드 키를 발급받은 사용자만 사진을 올릴 수 있습니다.",
        ));
    }
    if utc_now() > row.expires_at {
        return Err(AppError::new(
            "MEDIA_UPLOAD_EXPIRED",
            "업로드 키가 만료되었습니다. 다시 시도해 주세요.",
            410,
        ));
    }
    Ok(())
}

pub async fn mark_media_uploaded(tx: &mut Tx, key: &str) -> AppResult<()> {
    tx.execute(
        "UPDATE media_uploads SET uploaded_at = $1 WHERE key = $2",
        params![utc_now(), key],
    )
    .await?;
    Ok(())
}

/// 품목에 연결할 수 있는 키인지 확인하고 행을 잠근다. `item_id` 는 수정 중인 품목(생성이면 `None`).
pub async fn check_media_key_claimable(
    tx: &mut Tx,
    household_id: i64,
    key: &str,
    item_id: Option<i64>,
) -> AppResult<()> {
    let row = fetch_media_upload(tx, key, true)
        .await?
        .filter(|r| r.household_id == household_id)
        .ok_or_else(|| {
            AppError::new(
                "MEDIA_KEY_NOT_ISSUED",
                "발급되지 않은 사진 키입니다. 사진을 다시 올려 주세요.",
                400,
            )
        })?;
    if let Some(owner) = row.claimed_item_id
        && Some(owner) != item_id
    {
        return Err(AppError::new(
            "MEDIA_KEY_ALREADY_USED",
            "다른 품목에 이미 쓰인 사진 키입니다.",
            409,
        ));
    }
    if row.uploaded_at.is_none() {
        return Err(AppError::new(
            "MEDIA_NOT_UPLOADED",
            "사진 업로드가 끝나지 않았습니다. 사진을 다시 올려 주세요.",
            400,
        ));
    }
    Ok(())
}

pub async fn claim_media_key(tx: &mut Tx, key: &str, item_id: i64) -> AppResult<()> {
    tx.execute(
        "UPDATE media_uploads SET claimed_item_id = $1 WHERE key = $2",
        params![item_id, key],
    )
    .await?;
    Ok(())
}

/// 품목이 더 이상 쓰지 않는 키의 기록을 지우고, 커밋 뒤 지워도 되는 파일 키를 돌려준다.
///
/// 다른 품목에 연결된 키(이전 버전에서 두 품목이 같은 키를 쓰게 된 경우)는 기록·파일을 남긴다.
/// 기록이 없는 키(마이그레이션 전 데이터를 직접 넣은 경우 등)는 이전처럼 파일만 지운다.
pub async fn release_media_keys(
    tx: &mut Tx,
    item_id: i64,
    keys: &[String],
) -> AppResult<Vec<String>> {
    let mut deletable = Vec::with_capacity(keys.len());
    for key in keys.iter().filter(|k| !k.is_empty()) {
        match fetch_media_upload(tx, key, true).await? {
            Some(row) if row.claimed_item_id.is_some_and(|owner| owner != item_id) => {}
            Some(_) => {
                tx.execute("DELETE FROM media_uploads WHERE key = $1", params![key])
                    .await?;
                deletable.push(key.clone());
            }
            None => deletable.push(key.clone()),
        }
    }
    Ok(deletable)
}

/// Phase 129: 미사용 업로드 키 정리 한 번에 다루는 행 수 (행이 많아도 메모리·트랜잭션 크기 고정).
pub const MEDIA_UPLOAD_CLEANUP_BATCH: i64 = 500;

/// 만료 후 `MEDIA_UPLOAD_UNCLAIMED_GRACE_HOURS` 가 지나도록 품목에 쓰이지 않은 업로드 키와 파일을 지운다.
/// Phase 56 과 같이 DB 커밋 뒤 파일을 지운다. 품목이 키를 가리키고 있으면(기록 불일치) 지우지 않는다.
/// Phase 129: 키 순으로 `MEDIA_UPLOAD_CLEANUP_BATCH` 개씩 나눠 묶음마다 따로 커밋한다.
pub async fn cleanup_unclaimed_media_uploads(db: &Db, settings: &Settings) -> AppResult<u64> {
    let cutoff = utc_now() - Duration::hours(MEDIA_UPLOAD_UNCLAIMED_GRACE_HOURS);
    let mut after = String::new();
    let mut total: u64 = 0;
    loop {
        let mut tx = db.begin().await?;
        let rows = tx
            .fetch_all(
                // Phase 141: `NOT IN (UNION ...)` 은 반 조인으로 바뀌지 않아 사진 키 전체를 모았다 → `NOT EXISTS` 두 개
                "SELECT m.key FROM media_uploads m \
                 WHERE m.claimed_item_id IS NULL AND m.expires_at < $1 AND m.key > $2 \
                 AND NOT EXISTS (SELECT 1 FROM items i WHERE i.detail_image_key = m.key) \
                 AND NOT EXISTS (SELECT 1 FROM items i WHERE i.thumb_image_key = m.key) \
                 ORDER BY m.key LIMIT $3",
                params![cutoff, &after, MEDIA_UPLOAD_CLEANUP_BATCH],
            )
            .await?;
        let fetched = rows.len();
        let mut keys = Vec::with_capacity(fetched);
        for r in &rows {
            let key: String = r.get("key")?;
            after.clone_from(&key);
            // 그사이 품목에 연결된 키는 지우지 않는다 (PostgreSQL 은 연결 중인 행 잠금이 풀릴 때까지 기다림).
            let deleted = tx
                .execute(
                    "DELETE FROM media_uploads WHERE key = $1 AND claimed_item_id IS NULL",
                    params![&key],
                )
                .await?;
            if deleted > 0 {
                keys.push(key);
            }
        }
        tx.commit().await?;
        for key in &keys {
            remove_media_file_logged(settings, key).await;
        }
        total += keys.len() as u64;
        if (fetched as i64) < MEDIA_UPLOAD_CLEANUP_BATCH {
            break;
        }
        tokio::task::yield_now().await;
    }
    Ok(total)
}

/// Phase 129: 사진 업로드 주소 발급 전 가구 할당량 확인 (같은 트랜잭션에서 키를 기록한다).
///
/// - 아직 품목에 쓰이지 않은 유효한(만료 전) 키가 이번 발급분(2개)을 더해 상한을 넘으면
///   `409 MEDIA_UPLOAD_LIMIT_REACHED`.
/// - 사진(상세·미리보기 중 하나라도)이 있는 품목 수가 상한 이상이면 `409 MEDIA_QUOTA_EXCEEDED`.
///
/// 상한이 0 이하이면 그 검사를 하지 않는다.
pub async fn check_media_issue_quota(
    tx: &mut Tx,
    settings: &Settings,
    household_id: i64,
    new_keys: i64,
) -> AppResult<()> {
    let pending_cap = settings.media_max_pending_keys_per_household;
    if pending_cap > 0 {
        let pending: i64 = tx
            .fetch_one(
                "SELECT COUNT(*) AS n FROM media_uploads WHERE household_id = $1 \
                 AND claimed_item_id IS NULL AND expires_at > $2",
                params![household_id, utc_now()],
            )
            .await?
            .get("n")?;
        if pending + new_keys > pending_cap {
            return Err(AppError::new(
                "MEDIA_UPLOAD_LIMIT_REACHED",
                "아직 끝나지 않은 사진 올리기가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
                409,
            ));
        }
    }
    let photo_cap = settings.media_max_photos_per_household;
    if photo_cap > 0 {
        let photos: i64 = tx
            .fetch_one(
                // Phase 135: 끝난 품목(소비·폐기)의 썸네일은 지워지지 않으므로 ACTIVE 품목만 센다
                "SELECT COUNT(*) AS n FROM items WHERE household_id = $1 AND status = 'ACTIVE' \
                 AND (detail_image_key IS NOT NULL OR thumb_image_key IS NOT NULL)",
                params![household_id],
            )
            .await?
            .get("n")?;
        if photos >= photo_cap {
            return Err(AppError::new(
                "MEDIA_QUOTA_EXCEEDED",
                format!(
                    "냉장고에 저장할 수 있는 사진 수({photo_cap}장)를 넘었습니다. 사용 중인 품목의 사진을 지우거나 다 쓴 품목을 소비·폐기 처리한 뒤 다시 시도해 주세요."
                ),
                409,
            ));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_paths() {
        let (d, t) = generate_item_image_keys(7);
        assert_eq!(extract_household_id_from_media_key(&d).unwrap(), 7);
        assert!(t.ends_with("_thumb.webp"));
        assert!(extract_household_id_from_media_key("households/1/x.webp").is_err());
        let s = Settings::default();
        assert!(resolve_media_path(&s, "../etc/passwd").is_err());
        assert!(resolve_media_path(&s, &d).is_ok());
        assert_eq!(
            build_media_url(&s, Some("/a/b.webp")).unwrap(),
            "/api/v1/media/a/b.webp"
        );
        // Phase 259: 조각 머리말(이름 + 크기)까지 있어야 한다
        assert!(!is_valid_webp_bytes(b"RIFF\0\0\0\0WEBPVP8 "));
        assert!(is_valid_webp_bytes(b"RIFF\0\0\0\0WEBPVP8 \0\0\0\0"));
    }

    // Phase 259: WebP 조각 목록 검사

    fn chunk(name: &[u8; 4], body: &[u8]) -> Vec<u8> {
        let mut out = name.to_vec();
        out.extend_from_slice(&(body.len() as u32).to_le_bytes());
        out.extend_from_slice(body);
        if body.len() % 2 == 1 {
            out.push(0);
        }
        out
    }

    fn webp(chunks: &[Vec<u8>]) -> Vec<u8> {
        let body: Vec<u8> = chunks.concat();
        let mut out = b"RIFF".to_vec();
        out.extend_from_slice(&(body.len() as u32 + 4).to_le_bytes());
        out.extend_from_slice(b"WEBP");
        out.extend_from_slice(&body);
        out
    }

    const CLEAN: Result<WebpInspection, MalformedWebp> = Ok(WebpInspection {
        has_metadata: false,
    });
    const TAGGED: Result<WebpInspection, MalformedWebp> = Ok(WebpInspection { has_metadata: true });

    #[test]
    fn webp_without_metadata_is_accepted() {
        // 단순 형식: 손실(VP8)·무손실(VP8L) — 내용 길이 짝수·홀수
        assert_eq!(inspect_webp(&webp(&[chunk(b"VP8 ", &[1; 10])])), CLEAN);
        assert_eq!(inspect_webp(&webp(&[chunk(b"VP8 ", &[1; 11])])), CLEAN);
        assert_eq!(inspect_webp(&webp(&[chunk(b"VP8L", &[0x2f; 7])])), CLEAN);
        // 확장 형식(VP8X): 색 프로필·투명도 — 안드로이드 인코더가 만들 수 있는 모양
        let extended = webp(&[
            chunk(b"VP8X", &[0x30, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"ICCP", &[7; 33]),
            chunk(b"ALPH", &[3; 5]),
            chunk(b"VP8 ", &[1; 20]),
        ]);
        assert_eq!(inspect_webp(&extended), CLEAN);
        // 확장 형식 머리말의 부가 정보 표시(EXIF 0x08·XMP 0x04)만 켜져 있고 조각이 없으면 통과
        let flags_only = webp(&[
            chunk(b"VP8X", &[0x0c, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"VP8 ", &[1; 20]),
        ]);
        assert_eq!(inspect_webp(&flags_only), CLEAN);
        // 움직이는 그림·모르는 조각도 통과
        let animated = webp(&[
            chunk(b"VP8X", &[0x02, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"ANIM", &[0; 6]),
            chunk(b"ANMF", &[0; 40]),
            chunk(b"ZZZZ", b"EXIF\x04\0\0\0abcd"),
        ]);
        assert_eq!(inspect_webp(&animated), CLEAN);
        // 마지막 조각의 채움 바이트가 없어도, 뒤에 8바이트 미만이 남아도 통과
        let mut no_pad = webp(&[chunk(b"VP8 ", &[1; 11])]);
        no_pad.pop();
        assert_eq!(inspect_webp(&no_pad), CLEAN);
        let mut tail = webp(&[chunk(b"VP8 ", &[1; 10])]);
        tail.extend_from_slice(b"EXIF\0\0\0");
        assert_eq!(inspect_webp(&tail), CLEAN);
    }

    #[test]
    fn webp_with_exif_or_xmp_chunk_is_flagged() {
        let header = chunk(b"VP8X", &[0x08, 0, 0, 0, 9, 0, 0, 9, 0, 0]);
        let image = chunk(b"VP8 ", &[1; 20]);
        let exif = chunk(b"EXIF", b"Exif\0\0MM\0*GPS");
        let xmp = chunk(b"XMP ", b"<x:xmpmeta exif:GPSLatitude='37,41.47N'/>");
        assert_eq!(
            inspect_webp(&webp(&[header.clone(), image.clone(), exif.clone()])),
            TAGGED
        );
        assert_eq!(
            inspect_webp(&webp(&[header.clone(), image.clone(), xmp.clone()])),
            TAGGED
        );
        // 그림보다 앞에 있어도, 둘 다 있어도, 빈 조각이어도, 단순 형식 뒤에 덧붙여도
        assert_eq!(
            inspect_webp(&webp(&[header.clone(), exif.clone(), xmp, image.clone()])),
            TAGGED
        );
        assert_eq!(
            inspect_webp(&webp(&[header, image.clone(), chunk(b"EXIF", b"")])),
            TAGGED
        );
        assert_eq!(inspect_webp(&webp(&[image.clone(), exif.clone()])), TAGGED);
        // RIFF 머리말의 크기 밖에 붙인 조각도 찾는다
        let mut outside = webp(std::slice::from_ref(&image));
        outside.extend_from_slice(&exif);
        assert_eq!(inspect_webp(&outside), TAGGED);
    }

    #[test]
    fn malformed_webp_is_rejected_without_panicking() {
        let bad = Err(MalformedWebp);
        assert_eq!(inspect_webp(b""), bad);
        assert_eq!(inspect_webp(b"RIFF"), bad);
        assert_eq!(inspect_webp(b"RIFF\0\0\0\0WEBP"), bad);
        assert_eq!(inspect_webp(b"RIFF\0\0\0\0WEBPVP8 \0\0"), bad);
        assert_eq!(inspect_webp(b"RIFF....WEBPdetail"), bad);
        assert_eq!(inspect_webp(b"RIFF\0\0\0\0WAVEfmt \0\0\0\0"), bad);
        // 첫 조각이 그림·확장 머리말이 아니다
        assert_eq!(inspect_webp(&webp(&[chunk(b"ICCP", &[1; 4])])), bad);
        // 조각 크기가 버퍼를 넘는다(최댓값 포함) — 첫 조각·뒤 조각 모두
        let mut overrun = webp(&[chunk(b"VP8 ", &[1; 10])]);
        overrun[16..20].copy_from_slice(&11u32.to_le_bytes());
        assert_eq!(inspect_webp(&overrun), bad);
        overrun[16..20].copy_from_slice(&u32::MAX.to_le_bytes());
        assert_eq!(inspect_webp(&overrun), bad);
        let mut second = webp(&[chunk(b"VP8 ", &[1; 10]), chunk(b"ICCP", &[1; 4])]);
        let at = second.len() - 8;
        second[at..at + 4].copy_from_slice(&u32::MAX.to_le_bytes());
        assert_eq!(inspect_webp(&second), bad);
        // 어디서 잘라도 멈추지 않고 끝난다(잘린 파일은 통과하거나 깨진 파일로 본다)
        let full = webp(&[
            chunk(b"VP8X", &[0x08, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"VP8 ", &[1; 21]),
            chunk(b"EXIF", &[2; 9]),
        ]);
        for cut in 0..full.len() {
            let _ = inspect_webp(&full[..cut]);
        }
        assert_eq!(inspect_webp(&full), TAGGED);
    }

    // Phase 265: RIFF 머리말이 선언한 끝 뒤에 덧붙은 바이트

    fn upload(payload: &[u8]) -> Result<(bool, Vec<u8>), MalformedWebp> {
        let u = inspect_webp_upload(payload)?;
        // `inspect_webp` 는 같은 판정을 낸다
        assert_eq!(
            inspect_webp(payload).map(|i| i.has_metadata),
            Ok(u.has_metadata)
        );
        Ok((
            u.has_metadata,
            webp_bytes_to_store(payload, u.keep_len).into_owned(),
        ))
    }

    #[test]
    fn trailing_bytes_after_the_declared_size_are_accepted_and_dropped() {
        let file = webp(&[chunk(b"VP8 ", &[1; 10])]);
        // 덧붙은 것이 없으면 그대로
        assert_eq!(upload(&file), Ok((false, file.clone())));
        // 조각으로 읽히지 않는 덧붙은 바이트(8바이트 이상 — 전에는 깨진 파일이라고 거절했다): 받고, 저장하지 않는다
        for garbage in [
            &[0xffu8; 8][..],
            &[0xff; 9],
            &[0xff; 64],
            b"junkjunkjunkjunkjunk",
            // 조각 이름은 맞지만 크기가 버퍼를 넘어 조각으로 읽히지 않는다
            b"EXIF\xff\xff\xff\x7fabcd",
            // 8바이트 미만
            b"EXIF\0\0\0",
            &[7; 1],
        ] {
            let mut with_tail = file.clone();
            with_tail.extend_from_slice(garbage);
            assert_eq!(upload(&with_tail), Ok((false, file.clone())), "{garbage:?}");
        }
        // 확장 형식 + 모르는 조각 뒤에 덧붙어도
        let extended = webp(&[
            chunk(b"VP8X", &[0x10, 0, 0, 0, 9, 0, 0, 9, 0, 0]),
            chunk(b"ALPH", &[3; 5]),
            chunk(b"VP8 ", &[1; 20]),
        ]);
        let mut with_tail = extended.clone();
        with_tail.extend_from_slice(&[0xee; 33]);
        assert_eq!(upload(&with_tail), Ok((false, extended)));
        // 홀수 길이 마지막 조각에 채움 없이 끝나는 파일 + 덧붙은 바이트: 선언한 끝까지 + 서버가 쓰는 채움 0
        let mut odd = webp(&[chunk(b"VP8 ", &[1; 11])]);
        let padded = {
            let mut p = odd.clone();
            p[4..8].copy_from_slice(&(odd.len() as u32 - 9).to_le_bytes());
            p
        };
        odd.pop();
        let riff_size = odd.len() as u32 - 8;
        odd[4..8].copy_from_slice(&riff_size.to_le_bytes());
        let mut with_tail = odd.clone();
        with_tail.extend_from_slice(&[0xff; 20]);
        let (tagged, stored) = upload(&with_tail).unwrap();
        assert!(!tagged);
        assert_eq!(stored, padded);
        assert_eq!(stored.len() % 2, 0);
        // 저장한 것을 다시 검사해도 통과하고 길이가 같다
        assert_eq!(upload(&stored), Ok((false, stored.clone())));
    }

    #[test]
    fn metadata_chunk_appended_after_the_declared_size_is_rejected() {
        let file = webp(&[chunk(b"VP8 ", &[1; 10])]);
        let exif = chunk(b"EXIF", b"Exif\0\0MM\0*GPS");
        let xmp = chunk(b"XMP ", b"<x:xmpmeta exif:GPSLatitude='37,41.47N'/>");
        for tail in [
            exif.clone(),
            xmp.clone(),
            // 다른 조각 뒤에 있어도
            [chunk(b"ZZZZ", &[0; 6]), exif.clone()].concat(),
            // 그 뒤에 조각으로 읽히지 않는 바이트가 더 있어도
            [exif.clone(), vec![0xff; 30]].concat(),
            // 내용이 없는 조각이어도
            chunk(b"EXIF", b""),
        ] {
            let mut with_tail = file.clone();
            with_tail.extend_from_slice(&tail);
            assert_eq!(inspect_webp(&with_tail), TAGGED, "{tail:?}");
        }
        // 홀수 자리에서 끝나는 파일: 채움 뒤에 붙여도, 바로 붙여도 찾는다
        let mut odd = webp(&[chunk(b"VP8 ", &[1; 11])]);
        odd.pop();
        let riff_size = odd.len() as u32 - 8;
        odd[4..8].copy_from_slice(&riff_size.to_le_bytes());
        for pad in [&[0u8][..], &[]] {
            let with_tail = [&odd[..], pad, &exif[..]].concat();
            assert_eq!(inspect_webp(&with_tail), TAGGED, "pad {}", pad.len());
        }
        // 조각으로 읽히지 않는 글 속의 이름은 부가 정보가 아니다
        let mut text = file.clone();
        text.extend_from_slice(b"\xff\xff\xff\xff\xff\xff\xff\xffEXIF\x04\0\0\0abcd");
        assert_eq!(upload(&text), Ok((false, file)));
    }

    #[test]
    fn declared_size_beyond_or_off_the_chunk_list_behaves_as_before() {
        let bad = Err(MalformedWebp);
        let file = webp(&[chunk(b"VP8 ", &[1; 10]), chunk(b"ICCP", &[1; 4])]);
        // 선언한 크기가 버퍼보다 크다: 버퍼 전체를 조각으로 읽는다(저장도 전체) — 조각이 버퍼를 넘으면 깨진 파일
        for declared in [file.len() as u32, file.len() as u32 + 100, u32::MAX] {
            let mut big = file.clone();
            big[4..8].copy_from_slice(&declared.to_le_bytes());
            assert_eq!(upload(&big), Ok((false, big.clone())), "{declared}");
            let mut cut = big.clone();
            cut.truncate(big.len() - 2);
            assert_eq!(inspect_webp(&cut), bad, "{declared}");
            let mut junk = big.clone();
            junk.extend_from_slice(&[0xff; 12]);
            assert_eq!(inspect_webp(&junk), bad, "{declared}");
        }
        // 선언한 끝이 조각 경계가 아니다(0, 머리말 안, 조각 한가운데): 버퍼 전체를 조각으로 읽는다
        for declared in [0u32, 4, 9, 20] {
            let mut off = file.clone();
            off[4..8].copy_from_slice(&declared.to_le_bytes());
            assert_eq!(upload(&off), Ok((false, off.clone())), "{declared}");
            let mut junk = off.clone();
            junk.extend_from_slice(&[0xff; 12]);
            assert_eq!(inspect_webp(&junk), bad, "{declared}");
            let mut tagged = off.clone();
            tagged.extend_from_slice(&chunk(b"EXIF", &[2; 4]));
            assert_eq!(inspect_webp(&tagged), TAGGED, "{declared}");
        }
        // 선언한 끝이 첫 조각 뒤의 경계(뒤 조각은 덧붙은 것): 첫 조각까지만 저장
        let mut first_only = file.clone();
        first_only[4..8].copy_from_slice(&(4 + 8 + 10u32).to_le_bytes());
        assert_eq!(upload(&first_only), Ok((false, first_only[..30].to_vec())));
        // 어디서 잘라도, 선언한 크기가 무엇이어도 멈추지 않고 끝난다
        let mut tail = file.clone();
        tail.extend_from_slice(&chunk(b"XMP ", &[2; 9]));
        for declared in 0..tail.len() as u32 + 3 {
            let mut t = tail.clone();
            t[4..8].copy_from_slice(&declared.to_le_bytes());
            for cut in 0..=t.len() {
                if let Ok(u) = inspect_webp_upload(&t[..cut]) {
                    assert!(u.keep_len <= cut);
                    let _ = webp_bytes_to_store(&t[..cut], u.keep_len);
                }
            }
        }
    }
}
