//! `app/api/routers/media.py` 포팅 — 품목 이미지 업로드(PUT raw body)/인증 다운로드.

use axum::body::Body;
use axum::extract::State;
use axum::http::{HeaderValue, header};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::{Json, Router};
use serde_json::json;

use crate::auth::{CurrentUser, get_household_membership};
use crate::error::{AppError, AppResult};
use crate::extract::{ApiPath, ClientIp};
use crate::rate_limit::Bucket;
use crate::services::media::{
    check_media_upload_allowed, extract_household_id_from_media_key, mark_media_uploaded,
    resolve_media_path, save_media_bytes,
};
use crate::state::AppState;

pub fn router() -> Router<AppState> {
    Router::new()
        .route(
            "/media/upload/{*image_key}",
            // FastAPI 에서는 GET /media/upload/... 도 `/media/{image_key:path}` 로 매칭된다.
            axum::routing::put(upload_media_object).get(get_media_under_upload_prefix),
        )
        .route("/media/{*image_key}", get(get_media_object))
}

async fn check_membership(
    state: &AppState,
    image_key: &str,
    user: &crate::auth::User,
) -> AppResult<()> {
    let household_id = extract_household_id_from_media_key(image_key)?;
    let mut tx = state.db.begin().await?;
    get_household_membership(&mut tx, household_id, user).await?;
    tx.commit().await?;
    Ok(())
}

async fn upload_media_object(
    State(state): State<AppState>,
    ClientIp(ip): ClientIp,
    ApiPath(image_key): ApiPath<String>,
    req: axum::extract::Request,
) -> AppResult<Json<serde_json::Value>> {
    // 라우트 dependencies(limit_media_upload) 가 인증보다 먼저 실행된다.
    state.check_rate_limit(Bucket::MediaUpload, &ip)?;
    let (mut parts, body) = req.into_parts();
    let CurrentUser(user) =
        <CurrentUser as axum::extract::FromRequestParts<AppState>>::from_request_parts(
            &mut parts, &state,
        )
        .await?;
    // Phase 62: 가구 구성원 + 발급된 키·발급자·만료·품목 미연결 확인 (본문을 읽기 전에 먼저 거절).
    let image_key = image_key.trim_start_matches('/').to_string();
    let household_id = extract_household_id_from_media_key(&image_key)?;
    {
        let mut tx = state.db.begin().await?;
        get_household_membership(&mut tx, household_id, &user).await?;
        check_media_upload_allowed(&mut tx, &image_key, household_id, user.id, false).await?;
        tx.commit().await?;
    }

    let max_bytes = if image_key.ends_with("_thumb.webp") {
        state.settings.media_max_thumb_bytes
    } else {
        state.settings.media_max_detail_bytes
    };
    // 상한을 넘는 본문은 끝까지 읽지 않고 413 으로 처리 (Python 은 전체를 읽은 뒤 같은 에러를 낸다).
    let payload = match axum::body::to_bytes(body, max_bytes + 1).await {
        Ok(b) => b,
        Err(err) if is_length_limit_error(&err) => {
            return Err(AppError::new(
                "MEDIA_FILE_TOO_LARGE",
                format!("이미지 크기가 상한({}KB)을 초과했습니다.", max_bytes / 1024),
                413,
            ));
        }
        // Phase 83: 연결 끊김 등 다른 본문 읽기 오류는 크기 초과가 아니다.
        Err(err) => {
            tracing::warn!("media upload body read failed: {err}");
            return Err(AppError::new(
                "MEDIA_UPLOAD_INCOMPLETE",
                "이미지를 끝까지 받지 못했습니다. 다시 시도해 주세요.",
                400,
            ));
        }
    };
    // 본문을 다 받은 뒤 키 행을 잠그고 다시 확인한 다음 저장·업로드 시각을 기록한다. 그사이 품목에
    // 연결되었으면 덮어쓰지 않는다. 품목에 연결되기 전 같은 사용자의 재전송은 덮어쓴다(재시도 허용).
    let mut tx = state.db.begin().await?;
    check_media_upload_allowed(&mut tx, &image_key, household_id, user.id, true).await?;
    save_media_bytes(&state.settings, &image_key, &payload).await?;
    mark_media_uploaded(&mut tx, &image_key).await?;
    tx.commit().await?;
    Ok(Json(json!({"image_key": image_key, "status": "uploaded"})))
}

/// 본문 읽기 오류가 크기 상한 초과인지 (`to_bytes` 의 `LengthLimitError` 를 원인 사슬에서 찾는다).
fn is_length_limit_error(err: &axum::Error) -> bool {
    let mut source: Option<&(dyn std::error::Error + 'static)> = Some(err);
    while let Some(e) = source {
        if e.is::<http_body_util::LengthLimitError>() {
            return true;
        }
        source = e.source();
    }
    false
}

async fn serve(state: &AppState, image_key: &str, user: &crate::auth::User) -> AppResult<Response> {
    check_membership(state, image_key, user).await?;
    let target = resolve_media_path(&state.settings, image_key)?;
    if !target.is_file() {
        return Err(AppError::not_found(
            "MEDIA_NOT_FOUND",
            "이미지 파일을 찾을 수 없습니다.",
        ));
    }
    let bytes = tokio::fs::read(&target).await?;
    let mut resp = Body::from(bytes).into_response();
    let headers = resp.headers_mut();
    headers.insert(header::CONTENT_TYPE, HeaderValue::from_static("image/webp"));
    headers.insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("private, max-age=3600"),
    );
    Ok(resp)
}

async fn get_media_object(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiPath(image_key): ApiPath<String>,
) -> AppResult<Response> {
    serve(&state, &image_key, &user).await
}

async fn get_media_under_upload_prefix(
    State(state): State<AppState>,
    CurrentUser(user): CurrentUser,
    ApiPath(image_key): ApiPath<String>,
) -> AppResult<Response> {
    serve(&state, &format!("upload/{image_key}"), &user).await
}
