//! 품목 이미지 저장소 (`app/services/media.py`).

use std::path::{Component, Path, PathBuf};
use std::sync::LazyLock;

use chrono::Duration;
use regex::Regex;

use crate::config::Settings;
use crate::db::Db;
use crate::error::{AppError, AppResult};
use crate::params;
use crate::time::utc_now;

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
    payload.len() >= 12 && &payload[..4] == b"RIFF" && &payload[8..12] == b"WEBP"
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
    if !is_valid_webp_bytes(payload) {
        return Err(AppError::new(
            "INVALID_MEDIA_FORMAT",
            "유효한 WebP 이미지 파일이 아닙니다.",
            400,
        ));
    }
    let target = resolve_media_path(settings, image_key)?;
    if let Some(parent) = target.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }
    tokio::fs::write(&target, payload).await?;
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
             AND detail_image_key IS NOT NULL AND COALESCE(finished_at, updated_at) <= $1",
            params![cutoff],
        )
        .await?;
    let mut cleaned = 0u64;
    for r in &rows {
        let id: i64 = r.get("id")?;
        let key: Option<String> = r.get("detail_image_key")?;
        delete_media_file(settings, key.as_deref()).await;
        tx.execute(
            "UPDATE items SET detail_image_key = NULL, updated_at = $1 WHERE id = $2",
            params![utc_now(), id],
        )
        .await?;
        cleaned += 1;
    }
    tx.commit().await?;
    Ok(cleaned)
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
        assert!(is_valid_webp_bytes(b"RIFF\0\0\0\0WEBPVP8 "));
    }
}
