//! Phase 173: 운영 명령 — `list-users`, `delete-user <아이디> --give-to <아이디> [--yes]`.
//!
//! 계정을 지우려면 그 사람이 만든 품목·기록이 가리키는 곳을 모두 옮겨야 해서, 전에는 긴 SQL 을 손으로 실행했다.
//! 여기서는 한 트랜잭션으로 기록을 넘겨받을 계정으로 옮기고, 방장이 없어지는 가구가 없게 한 뒤 지운다.

use crate::db::{Db, Tx};
use crate::error::AppError;
use crate::params;
use crate::services::household_lock::{
    HouseholdLockScope, lock_household, lock_user_refresh_tokens,
};

/// `users(id)` 를 가리키지만 계정을 지울 때 자동으로 정리되지 않는(`ON DELETE` 없음) 칸.
/// 순서는 `household_lock` 의 행 잠금 순서(장보기 → 품목 → 묶음)와 같다(앱 요청과 교착하지 않게).
/// 빠진 칸이 있으면 삭제가 실패하므로 테스트가 실제 스키마와 비교한다.
pub const USER_REFERENCES: &[(&str, &str)] = &[
    ("households", "created_by"),
    ("invite_codes", "created_by"),
    ("shopping_items", "created_by"),
    ("shopping_items", "updated_by"),
    ("items", "created_by"),
    ("items", "updated_by"),
    ("item_lots", "created_by"),
    ("activity_logs", "actor_user_id"),
    ("menu_recommendations", "requested_by"),
];

#[derive(Debug)]
pub enum DeleteUserError {
    UnknownUser(String),
    SameUser,
    Db(AppError),
}

impl std::fmt::Display for DeleteUserError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            DeleteUserError::UnknownUser(name) => {
                write!(
                    f,
                    "'{name}' 아이디의 계정이 없습니다. list-users 로 확인하세요."
                )
            }
            DeleteUserError::SameUser => {
                write!(f, "지울 계정과 넘겨받을 계정이 같습니다.")
            }
            DeleteUserError::Db(e) => write!(f, "DB 오류: {e:?}"),
        }
    }
}

impl std::error::Error for DeleteUserError {}

impl From<AppError> for DeleteUserError {
    fn from(e: AppError) -> Self {
        DeleteUserError::Db(e)
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct UserSummary {
    pub id: i64,
    pub username: Option<String>,
    pub nickname: String,
    /// (가구 이름, 역할, 그 가구의 구성원 수)
    pub households: Vec<(String, String, i64)>,
}

impl std::fmt::Display for UserSummary {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let username = self.username.as_deref().unwrap_or("(아이디 없음)");
        write!(f, "{} | {username} | {}", self.id, self.nickname)?;
        if self.households.is_empty() {
            return write!(f, " | 가구 없음");
        }
        for (name, role, members) in &self.households {
            let role = if role == "OWNER" {
                "방장"
            } else {
                "구성원"
            };
            write!(f, " | {name}({role}, {members}명)")?;
        }
        Ok(())
    }
}

/// 가입한 계정과 속한 가구.
pub async fn list_users(db: &Db) -> Result<Vec<UserSummary>, AppError> {
    let mut tx = db.begin().await?;
    let rows = tx
        .fetch_all(
            "SELECT id, username, nickname FROM users ORDER BY id",
            params![],
        )
        .await?;
    let mut users = Vec::with_capacity(rows.len());
    for row in rows {
        let id: i64 = row.get("id")?;
        let households = tx
            .fetch_all(
                "SELECT h.name, m.role, \
                 (SELECT COUNT(*) FROM household_members x WHERE x.household_id = h.id) AS members \
                 FROM household_members m JOIN households h ON h.id = m.household_id \
                 WHERE m.user_id = $1 ORDER BY h.id",
                params![id],
            )
            .await?
            .iter()
            .map(|r| Ok((r.get("name")?, r.get("role")?, r.get("members")?)))
            .collect::<Result<Vec<_>, AppError>>()?;
        users.push(UserSummary {
            id,
            username: row.get("username")?,
            nickname: row.get("nickname")?,
            households,
        });
    }
    tx.commit().await?;
    Ok(users)
}

#[derive(Debug, Clone, PartialEq)]
pub struct DeleteUserPlan {
    pub user_id: i64,
    pub successor_id: i64,
    /// 넘겨받을 계정이 방장이 되는 가구 이름 (지울 계정 혼자 쓰던 가구, 또는 함께 쓰는데 방장이 없어지는 가구)
    pub taken_over: Vec<String>,
    /// 넘겨받을 계정이 속하지 않아 가장 오래된 다른 구성원이 방장이 되는 가구 이름
    pub promoted: Vec<String>,
    /// 만든 사람·고친 사람이 바뀌는 기록 수
    pub moved_records: i64,
    pub executed: bool,
}

async fn find_user(tx: &mut Tx, username: &str) -> Result<i64, DeleteUserError> {
    let key = username.trim().to_lowercase();
    let row = tx
        .fetch_optional("SELECT id FROM users WHERE username = $1", params![&key])
        .await?;
    match row {
        Some(r) => Ok(r.get("id")?),
        None => Err(DeleteUserError::UnknownUser(username.trim().to_string())),
    }
}

/// 계정을 지우고 기록을 `successor` 에게 넘긴다. `execute` 가 `false` 면 같은 일을 해 본 뒤 되돌려
/// 무엇이 바뀌는지만 알려 준다(미리보기에서 성공하면 실제로도 성공한다).
pub async fn delete_user(
    db: &Db,
    username: &str,
    successor: &str,
    execute: bool,
) -> Result<DeleteUserPlan, DeleteUserError> {
    let mut tx = db.begin().await?;
    let user_id = find_user(&mut tx, username).await?;
    let successor_id = find_user(&mut tx, successor).await?;
    if user_id == successor_id {
        return Err(DeleteUserError::SameUser);
    }
    let mut plan = DeleteUserPlan {
        user_id,
        successor_id,
        taken_over: vec![],
        promoted: vec![],
        moved_records: 0,
        executed: execute,
    };

    let households = tx
        .fetch_all(
            "SELECT h.id, h.name FROM household_members m JOIN households h ON h.id = m.household_id \
             WHERE m.user_id = $1 ORDER BY h.id",
            params![user_id],
        )
        .await?;
    for row in households {
        let household_id: i64 = row.get("id")?;
        let name: String = row.get("name")?;
        lock_household(&mut tx, household_id, HouseholdLockScope::Members).await?;
        hand_over_household(&mut tx, household_id, name, &mut plan).await?;
        // 구성원을 내보낼 때(Phase 81)와 같이, 지운 사람이 남은 초대 코드로 다시 들어오지 못하게 한다
        tx.execute(
            "DELETE FROM invite_codes WHERE household_id = $1",
            params![household_id],
        )
        .await?;
    }

    for (table, column) in USER_REFERENCES {
        plan.moved_records += tx
            .execute(
                &format!("UPDATE {table} SET {column} = $1 WHERE {column} = $2"),
                params![successor_id, user_id],
            )
            .await? as i64;
    }
    lock_user_refresh_tokens(&mut tx, user_id).await?;
    tx.execute("DELETE FROM users WHERE id = $1", params![user_id])
        .await?;
    if execute {
        tx.commit().await?;
    } else {
        tx.rollback().await?;
    }
    Ok(plan)
}

/// 지울 계정이 빠져도 가구에 방장이 남게 한다.
async fn hand_over_household(
    tx: &mut Tx,
    household_id: i64,
    name: String,
    plan: &mut DeleteUserPlan,
) -> Result<(), DeleteUserError> {
    let others = tx
        .fetch_all(
            "SELECT user_id, role FROM household_members \
             WHERE household_id = $1 AND user_id != $2 ORDER BY joined_at, id",
            params![household_id, plan.user_id],
        )
        .await?;
    let mut members = Vec::with_capacity(others.len());
    for m in &others {
        members.push((m.get::<i64>("user_id")?, m.get::<String>("role")?));
    }
    if members.is_empty() {
        tx.execute(
            "INSERT INTO household_members (household_id, user_id, role, joined_at) \
             VALUES ($1, $2, 'OWNER', $3)",
            params![household_id, plan.successor_id, crate::time::utc_now()],
        )
        .await?;
        plan.taken_over.push(name);
        return Ok(());
    }
    if members.iter().any(|(_, role)| role == "OWNER") {
        return Ok(());
    }
    let is_member = members.iter().any(|(id, _)| *id == plan.successor_id);
    let new_owner = if is_member {
        plan.taken_over.push(name);
        plan.successor_id
    } else {
        plan.promoted.push(name);
        members[0].0
    };
    tx.execute(
        "UPDATE household_members SET role = 'OWNER' WHERE household_id = $1 AND user_id = $2",
        params![household_id, new_owner],
    )
    .await?;
    Ok(())
}
