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
}

impl HouseholdLockScope {
    fn namespace(self) -> i32 {
        match self {
            // 임의의 고정값 ("FL01", "FC01")
            HouseholdLockScope::Locations => 0x464C_3031,
            HouseholdLockScope::Categories => 0x4643_3031,
            HouseholdLockScope::Members => 0x464D_3031,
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
