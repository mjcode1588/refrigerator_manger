//! 라우트 단위 레이트 리밋 추출기 (FastAPI `dependencies=[Depends(limit_*)]` 대응).
//!
//! FastAPI 는 라우트 데코레이터의 `dependencies` 를 엔드포인트 파라미터 의존성보다 먼저
//! 실행하므로(인증 실패 요청도 횟수에 포함), 핸들러 인자 목록의 **맨 앞**에 둔다.

use axum::extract::FromRequestParts;
use axum::http::request::Parts;

use crate::error::AppError;
use crate::extract::ClientIp;
use crate::rate_limit::Bucket;
use crate::state::AppState;

macro_rules! limit_extractor {
    ($(#[$m:meta])* $name:ident, $bucket:expr) => {
        $(#[$m])*
        pub struct $name;

        impl FromRequestParts<AppState> for $name {
            type Rejection = AppError;

            async fn from_request_parts(
                parts: &mut Parts,
                state: &AppState,
            ) -> Result<Self, Self::Rejection> {
                let ClientIp(ip) = match ClientIp::from_request_parts(parts, state).await {
                    Ok(ip) => ip,
                    Err(never) => match never {},
                };
                state.check_rate_limit($bucket, &ip)?;
                Ok($name)
            }
        }
    };
}

limit_extractor!(
    /// `limit_diagnostic_report` (진단 리포트·기능 제안 작성)
    LimitDiagnosticReport,
    Bucket::DiagnosticReport
);
limit_extractor!(
    /// `limit_inbox` (인박스 조회·상태 변경)
    LimitInbox,
    Bucket::Inbox
);
limit_extractor!(
    /// `limit_release_download` (APK 메타데이터·다운로드)
    LimitReleaseDownload,
    Bucket::ReleaseDownload
);
