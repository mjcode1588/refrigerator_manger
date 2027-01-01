//! 가구 단위 직렬화 잠금 (Phase 60).
//!
//! 보관 장소 트리(순환 검사·삭제)와 카테고리 이름 중복 검사는 "가구 전체를 읽고 판단한 뒤 쓰기"라
//! PostgreSQL READ COMMITTED 에서는 동시 요청이 서로의 미커밋 변경을 보지 못해 둘 다 통과할 수 있다.
//! 그래서 판단 전에 트랜잭션 범위 advisory lock(`pg_advisory_xact_lock(int4, int4)`)을 잡아 같은
//! 가구·같은 대상 범위의 요청을 직렬화한다. 커밋·롤백 시 자동으로 풀린다.
//!
//! `households` 행 `FOR UPDATE` 대신 advisory lock 을 쓰는 이유: 품목·장보기 등 가구를 참조하는 모든
//! 삽입이 FK 검사로 `households` 행에 `FOR KEY SHARE` 를 잡으므로, 가구 행을 `FOR UPDATE` 로 잠그면
//! 무관한 쓰기까지 막히고 잠금 승격 교착 위험이 생긴다.
//!
//! 두 정수 키 공간은 가입 직렬화(`auth.rs`)가 쓰는 단일 bigint 키 공간과 겹치지 않는다.
//! SQLite 는 `BEGIN IMMEDIATE` 로 쓰기 트랜잭션이 이미 직렬화되므로 아무것도 하지 않는다.
//!
//! ## 전역 잠금 순서 (Phase 63)
//!
//! PostgreSQL 교착(`40P01` → `500`)을 막기 위해 한 트랜잭션이 여러 잠금을 잡을 때는 항상 아래 순서를 따른다.
//! 같은 단계에서 여러 행을 잠글 때는 `ORDER BY id FOR UPDATE`(또는 `FOR KEY SHARE`)로 id 오름차순으로 잠근다.
//!
//! 0. 사용자 단위 가구 소속 잠금 (`lock_user_households`, Phase 91: 가구 생성·초대 참여의 사용자당 가구 수 상한)
//! 1. 가구 단위 advisory lock (`lock_household`, 범위별로 독립. 한 트랜잭션에서 둘을 잡을 때는
//!    `Categories` → `Shopping` 순: 부족 재료 장보기 추가는 기본 카테고리 확인 뒤 `Shopping`을 잡는다).
//!    Phase 83: 카테고리 코드를 확인해 쓰는 품목·장보기 요청은 `Categories` 를 공유 모드
//!    (`lock_categories_shared`)로 잡으므로, 장소·장보기·품목 행보다 먼저 확인한다.
//!    Phase 91: 장보기 수정도 카테고리 공유 잠금 → 장보기 행 `FOR UPDATE` 순, 장보기 추가는 카테고리 공유
//!    잠금 → `Shopping` 배타 잠금 순(가구당 항목 수 상한)으로 잡는다.
//!    Phase 128: 품목 등록·`냉장고에 넣기`·묶음 추가는 카테고리 공유 잠금 다음(묶음 추가는 카테고리를 잡지 않음),
//!    장소·장보기·품목 행보다 먼저 `Items` 배타 잠금을 잡는다(가구당 ACTIVE 품목 수 상한, 다 쓴 품목 되살리기 포함).
//!    Phase 129: 사진 업로드 주소 발급은 `MediaUploads` 하나만 잡고 키 행을 넣는다(가구당 미사용 키 상한).
//!    Phase 145: `요리했어요` 기록은 `MenuCooked` 하나만 잡고 같은 날 같은 메뉴를 확인한 뒤 넣는다.
//!    Phase 270: 메뉴 하나 바꾸기는 `MenuReplace` 하나만 잡고 추천 결과를 읽어 고친다.
//! 2. 보관 장소 행 (`storage_locations`: 삭제는 `FOR UPDATE`, 품목 등록·이동·`냉장고에 넣기`는 `FOR KEY SHARE`)
//! 3. 장보기 행 (`shopping_items`: `냉장고에 넣기`·카테고리 삭제)
//! 4. 품목 행 (`items`: `get_item_for_update`, `냉장고에 넣기` 합치기 대상, 카테고리 삭제, 장소 연쇄 삭제)
//! 5. 묶음 행 (`item_lots`)
//! 6. 사진 키 기록 행 (`media_uploads`, Phase 62: 품목 등록·수정·삭제·장소 연쇄 삭제·사진 정리 모두 품목 행을
//!    잡은 뒤 키 순으로 잠근다. 수정은 묶음 → 키, 삭제는 키 → 연쇄 삭제되는 묶음 순이지만 둘 다 품목 행을
//!    먼저 잡고 있으므로 같은 품목끼리는 겹치지 않는다. 연결 전 키만 다루는 미사용 정리는 품목 행을 잡지 않는다.)
//!
//! 예: 품목 수정(`update_item`)은 이동할 장소를 먼저 확인·잠근 뒤 품목 행을 잠근다. 일괄 `UPDATE`·`DELETE`는
//! 행을 훑는 순서대로 잠그므로, 다른 요청과 겹칠 수 있으면 먼저 id 순으로 잠근 뒤 실행한다.

use crate::db::{DbKind, Tx};
use crate::error::AppResult;
use crate::params;

/// 잠금 대상 범위. 범위마다 첫 번째 키(네임스페이스)가 다르다.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HouseholdLockScope {
    /// 보관 장소 트리 (생성·상위 변경·삭제)
    Locations,
    /// 카테고리 (이름 중복 검사·코드 생성)
    Categories,
    /// 구성원 (탈퇴·참여·소유자 넘기기·초대 코드 생성, Phase 59)
    Members,
    /// 장보기 일괄 추가 (부족 재료 장보기 추가의 이름 중복 검사, Phase 73)
    Shopping,
    /// ACTIVE 품목 수 상한 (품목 등록·`냉장고에 넣기`·묶음 추가로 되살리기, Phase 128)
    Items,
    /// 사진 업로드 주소 발급 (가구당 미사용 키 상한, Phase 129)
    MediaUploads,
    /// `요리했어요` 기록 (같은 메뉴 하루 한 번 확인 후 넣기, Phase 145)
    MenuCooked,
    /// Phase 270: 추천 결과 고치기 (메뉴 하나 바꾸기 — 읽고 판단한 뒤 `result_json` 을 쓴다)
    MenuReplace,
}

impl HouseholdLockScope {
    fn namespace(self) -> i32 {
        match self {
            // 임의의 고정값 ("FL01", "FC01")
            HouseholdLockScope::Locations => 0x464C_3031,
            HouseholdLockScope::Categories => 0x4643_3031,
            HouseholdLockScope::Members => 0x464D_3031,
            HouseholdLockScope::Shopping => 0x4653_3031,
            HouseholdLockScope::Items => 0x4649_3031,
            HouseholdLockScope::MediaUploads => 0x464D_5531,
            HouseholdLockScope::MenuCooked => 0x464D_4331,
            HouseholdLockScope::MenuReplace => 0x464D_5231,
        }
    }
}

/// 트랜잭션이 끝날 때까지 가구 단위 잠금을 잡는다 (PostgreSQL 만).
pub async fn lock_household(
    tx: &mut Tx,
    household_id: i64,
    scope: HouseholdLockScope,
) -> AppResult<()> {
    if tx.kind() != DbKind::Postgres {
        return Ok(());
    }
    // 두 번째 키는 int4 라 범위를 넘는 id 는 접어서 쓴다 (겹치면 직렬화가 조금 넓어질 뿐 안전하다).
    let key = household_id.rem_euclid(i64::from(i32::MAX)) as i32;
    tx.execute(
        "SELECT pg_advisory_xact_lock(CAST($1 AS INTEGER), CAST($2 AS INTEGER))",
        params![scope.namespace(), key],
    )
    .await?;
    Ok(())
}

/// [`lock_household`] 의 공유 모드 (PostgreSQL 만, Phase 83).
///
/// 같은 범위의 공유 잠금끼리는 막지 않고 배타 잠금([`lock_household`])과만 직렬화한다. 카테고리 코드를
/// 확인하고 그 코드로 품목·장보기를 쓰는 요청이 카테고리 생성·수정·삭제(배타)와 겹치지 않게 할 때 쓴다.
/// 같은 트랜잭션에서 공유를 잡은 뒤 배타를 잡지 않는다(두 요청이 서로 기다릴 수 있음).
pub async fn lock_household_shared(
    tx: &mut Tx,
    household_id: i64,
    scope: HouseholdLockScope,
) -> AppResult<()> {
    if tx.kind() != DbKind::Postgres {
        return Ok(());
    }
    let key = household_id.rem_euclid(i64::from(i32::MAX)) as i32;
    tx.execute(
        "SELECT pg_advisory_xact_lock_shared(CAST($1 AS INTEGER), CAST($2 AS INTEGER))",
        params![scope.namespace(), key],
    )
    .await?;
    Ok(())
}

/// 사용자 단위 리프레시 토큰 잠금 네임스페이스 ("FR01", 가구 잠금 범위와 겹치지 않음).
const USER_REFRESH_TOKENS_NAMESPACE: i32 = 0x4652_3031;

/// 트랜잭션이 끝날 때까지 한 사용자의 리프레시 토큰 회전·재사용 처리를 직렬화한다 (PostgreSQL 만, Phase 65).
///
/// 폐기된 토큰 재사용 시 "모두 폐기" `UPDATE`는 다른 트랜잭션이 아직 커밋하지 않은 새 토큰을 보지 못한다.
/// 회전과 재사용 처리가 모두 이 잠금을 먼저 잡으면, 재사용 처리는 진행 중인 회전이 커밋된 뒤 새 토큰까지
/// 폐기하고, 뒤늦은 회전은 이미 폐기된 토큰을 보고 재사용으로 처리한다. 다른 잠금보다 먼저 잡는다.
pub async fn lock_user_refresh_tokens(tx: &mut Tx, user_id: i64) -> AppResult<()> {
    if tx.kind() != DbKind::Postgres {
        return Ok(());
    }
    let key = user_id.rem_euclid(i64::from(i32::MAX)) as i32;
    tx.execute(
        "SELECT pg_advisory_xact_lock(CAST($1 AS INTEGER), CAST($2 AS INTEGER))",
        params![USER_REFRESH_TOKENS_NAMESPACE, key],
    )
    .await?;
    Ok(())
}

/// 사용자 단위 가구 소속 잠금 네임스페이스 ("FH01", 가구 잠금 범위·리프레시 토큰 잠금과 겹치지 않음).
const USER_HOUSEHOLDS_NAMESPACE: i32 = 0x4648_3031;

/// 트랜잭션이 끝날 때까지 한 사용자의 가구 생성·참여를 직렬화한다 (PostgreSQL 만, Phase 91).
///
/// 사용자당 가구 수 상한을 "소속 수를 센 뒤 추가"로 확인하므로, 같은 사용자의 동시 생성·참여가 서로의
/// 미커밋 소속을 못 보고 상한을 넘기지 않도록 세기 전에 잡는다. 가구 단위 잠금(`lock_household`)보다 먼저 잡는다.
pub async fn lock_user_households(tx: &mut Tx, user_id: i64) -> AppResult<()> {
    if tx.kind() != DbKind::Postgres {
        return Ok(());
    }
    let key = user_id.rem_euclid(i64::from(i32::MAX)) as i32;
    tx.execute(
        "SELECT pg_advisory_xact_lock(CAST($1 AS INTEGER), CAST($2 AS INTEGER))",
        params![USER_HOUSEHOLDS_NAMESPACE, key],
    )
    .await?;
    Ok(())
}

/// 다른 트랜잭션이 삭제하지 못하도록 행을 참조용으로 잠그는 접미사 (PostgreSQL `FOR KEY SHARE`).
///
/// 품목이 보관 장소를 참조할 때 쓰면, 그 장소를 `FOR UPDATE` 로 잠그고 삭제 중인 트랜잭션이 끝날 때까지
/// 기다린 뒤 삭제됐으면 행이 없는 것으로 보인다(FK 위반 `500` 대신 `404`).
pub fn key_share_suffix(tx: &Tx) -> &'static str {
    if tx.kind() == DbKind::Postgres {
        " FOR KEY SHARE"
    } else {
        ""
    }
}

/// 행을 수정·삭제용으로 잠그는 접미사 (PostgreSQL `FOR UPDATE`).
pub fn for_update_suffix(tx: &Tx) -> &'static str {
    if tx.kind() == DbKind::Postgres {
        " FOR UPDATE"
    } else {
        ""
    }
}
