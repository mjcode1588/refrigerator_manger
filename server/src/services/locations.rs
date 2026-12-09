//! 보관 장소 트리 유틸 (`app/services/locations.py`).

use std::collections::{HashMap, HashSet};

use chrono::{DateTime, Utc};

use crate::db::{Row, Tx};
use crate::error::AppResult;
use crate::params;

pub const LOCATION_COLUMNS: &str =
    "id, household_id, parent_id, name, storage_type, icon, sort_order, created_at, updated_at";

#[derive(Debug, Clone)]
pub struct StorageLocation {
    pub id: i64,
    pub household_id: i64,
    pub parent_id: Option<i64>,
    pub name: String,
    pub storage_type: String,
    pub icon: Option<String>,
    pub sort_order: i64,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl StorageLocation {
    pub fn from_row(r: &Row) -> AppResult<Self> {
        Ok(StorageLocation {
            id: r.get("id")?,
            household_id: r.get("household_id")?,
            parent_id: r.get("parent_id")?,
            name: r.get("name")?,
            storage_type: r.get("storage_type")?,
            icon: r.get("icon")?,
            sort_order: r.get("sort_order")?,
            created_at: r.get("created_at")?,
            updated_at: r.get("updated_at")?,
        })
    }
}

/// 가구의 모든 보관 장소 (id 순).
pub async fn list_household_locations(
    tx: &mut Tx,
    household_id: i64,
) -> AppResult<Vec<StorageLocation>> {
    let sql = format!(
        "SELECT {LOCATION_COLUMNS} FROM storage_locations WHERE household_id = $1 ORDER BY id"
    );
    tx.fetch_all(&sql, params![household_id])
        .await?
        .iter()
        .map(StorageLocation::from_row)
        .collect()
}

#[derive(Debug, Clone)]
pub struct LocationNodeInfo {
    pub location: StorageLocation,
    pub depth: i64,
    pub full_path: String,
    pub children: Vec<LocationNodeInfo>,
}

/// location_id → (depth, "부모 > 자식" 전체 경로)
pub fn build_location_paths(locations: &[StorageLocation]) -> HashMap<i64, (i64, String)> {
    let by_id: HashMap<i64, &StorageLocation> = locations.iter().map(|l| (l.id, l)).collect();
    let mut memo: HashMap<i64, (i64, String)> = HashMap::new();

    fn resolve(
        id: i64,
        visiting: &mut HashSet<i64>,
        by_id: &HashMap<i64, &StorageLocation>,
        memo: &mut HashMap<i64, (i64, String)>,
    ) -> (i64, String) {
        if let Some(v) = memo.get(&id) {
            return v.clone();
        }
        let loc = by_id[&id];
        let res = match loc.parent_id {
            Some(pid) if by_id.contains_key(&pid) && !visiting.contains(&pid) => {
                visiting.insert(id);
                let (d, p) = resolve(pid, visiting, by_id, memo);
                visiting.remove(&id);
                (d + 1, format!("{p} > {}", loc.name))
            }
            _ => (0, loc.name.clone()),
        };
        memo.insert(id, res.clone());
        res
    }

    for loc in locations {
        resolve(loc.id, &mut HashSet::new(), &by_id, &mut memo);
    }
    memo
}

pub fn build_location_tree(locations: &[StorageLocation]) -> Vec<LocationNodeInfo> {
    let paths = build_location_paths(locations);
    let mut sorted: Vec<&StorageLocation> = locations.iter().collect();
    sorted.sort_by_key(|l| (l.sort_order, l.id));
    let mut children_map: HashMap<Option<i64>, Vec<&StorageLocation>> = HashMap::new();
    for loc in sorted {
        children_map.entry(loc.parent_id).or_default().push(loc);
    }

    fn make_node(
        loc: &StorageLocation,
        paths: &HashMap<i64, (i64, String)>,
        children_map: &HashMap<Option<i64>, Vec<&StorageLocation>>,
        guard: &mut HashSet<i64>,
    ) -> LocationNodeInfo {
        let (depth, full_path) = paths[&loc.id].clone();
        guard.insert(loc.id);
        let mut children = Vec::new();
        if let Some(cs) = children_map.get(&Some(loc.id)) {
            for c in cs {
                if !guard.contains(&c.id) {
                    children.push(make_node(c, paths, children_map, guard));
                }
            }
        }
        LocationNodeInfo {
            location: loc.clone(),
            depth,
            full_path,
            children,
        }
    }

    let mut guard = HashSet::new();
    children_map
        .get(&None)
        .map(|roots| {
            roots
                .iter()
                .map(|r| make_node(r, &paths, &children_map, &mut guard))
                .collect()
        })
        .unwrap_or_default()
}

/// root_id 자신을 포함한 모든 하위 보관 장소 ID.
pub fn collect_descendant_ids(locations: &[StorageLocation], root_id: i64) -> HashSet<i64> {
    let mut children_map: HashMap<Option<i64>, Vec<i64>> = HashMap::new();
    for loc in locations {
        children_map.entry(loc.parent_id).or_default().push(loc.id);
    }
    let mut result = HashSet::new();
    let mut stack = vec![root_id];
    while let Some(cur) = stack.pop() {
        if !result.insert(cur) {
            continue;
        }
        if let Some(cs) = children_map.get(&Some(cur)) {
            stack.extend(cs.iter().copied());
        }
    }
    result
}

pub fn would_create_cycle(
    locations: &[StorageLocation],
    target_id: i64,
    new_parent_id: Option<i64>,
) -> bool {
    match new_parent_id {
        None => false,
        Some(p) if p == target_id => true,
        Some(p) => collect_descendant_ids(locations, target_id).contains(&p),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn loc(id: i64, parent: Option<i64>, name: &str) -> StorageLocation {
        StorageLocation {
            id,
            household_id: 1,
            parent_id: parent,
            name: name.into(),
            storage_type: "CUSTOM".into(),
            icon: None,
            sort_order: 0,
            created_at: Utc::now(),
            updated_at: Utc::now(),
        }
    }

    #[test]
    fn paths_tree_cycle() {
        let ls = vec![
            loc(1, None, "냉장고"),
            loc(2, Some(1), "냉장실"),
            loc(3, Some(2), "문쪽"),
        ];
        let p = build_location_paths(&ls);
        assert_eq!(p[&3], (2, "냉장고 > 냉장실 > 문쪽".to_string()));
        let tree = build_location_tree(&ls);
        assert_eq!(tree.len(), 1);
        assert_eq!(tree[0].children[0].children[0].location.id, 3);
        assert!(would_create_cycle(&ls, 1, Some(3)));
        assert!(!would_create_cycle(&ls, 3, Some(1)));
        assert_eq!(collect_descendant_ids(&ls, 2).len(), 2);
    }
}
