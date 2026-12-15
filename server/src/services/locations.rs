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

/// 가구당 보관 장소 수 상한 (Phase 128).
pub const MAX_LOCATIONS_PER_HOUSEHOLD: i64 = 200;
/// 보관 장소 트리 최대 깊이 (Phase 128, 최상위 장소가 1단계). 응답의 `depth` 는 0부터라 `depth + 1` 이 단계다.
pub const MAX_LOCATION_DEPTH: i64 = 5;

/// location_id → (depth, "부모 > 자식" 전체 경로)
///
/// Phase 128: 재귀 대신 반복문으로 상위 사슬을 따라 올라간다(깊은 사슬에서도 스택이 넘치지 않음).
/// 결과는 이전 재귀 구현과 같다 — 순환이 있는 비정상 데이터에서도 같은 순서로 같은 값을 기록한다.
pub fn build_location_paths(locations: &[StorageLocation]) -> HashMap<i64, (i64, String)> {
    let by_id: HashMap<i64, &StorageLocation> = locations.iter().map(|l| (l.id, l)).collect();
    let mut memo: HashMap<i64, (i64, String)> = HashMap::new();

    for loc in locations {
        // 지금 경로를 계산 중인 하위 사슬(재귀 구현의 `visiting`, 현재 노드는 제외).
        let mut chain: Vec<&StorageLocation> = Vec::new();
        let mut visiting: HashSet<i64> = HashSet::new();
        let mut cur: &StorageLocation = loc;
        let mut base = loop {
            if let Some(v) = memo.get(&cur.id) {
                break v.clone();
            }
            match cur.parent_id {
                Some(pid) if by_id.contains_key(&pid) && !visiting.contains(&pid) => {
                    visiting.insert(cur.id);
                    chain.push(cur);
                    cur = by_id[&pid];
                }
                _ => {
                    let v = (0, cur.name.clone());
                    memo.insert(cur.id, v.clone());
                    break v;
                }
            }
        };
        while let Some(node) = chain.pop() {
            let v = (base.0 + 1, format!("{} > {}", base.1, node.name));
            memo.insert(node.id, v.clone());
            base = v;
        }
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

    // Phase 128: 재귀 대신 명시적 스택으로 깊이 우선(전위 방문·후위 조립). 이전 구현과 같은 순서·결과.
    struct Frame<'a> {
        loc: &'a StorageLocation,
        children: Vec<LocationNodeInfo>,
        next: usize,
    }
    let make_info = |frame: Frame<'_>| {
        let (depth, full_path) = paths[&frame.loc.id].clone();
        LocationNodeInfo {
            location: frame.loc.clone(),
            depth,
            full_path,
            children: frame.children,
        }
    };

    let mut guard: HashSet<i64> = HashSet::new();
    let mut result = Vec::new();
    let Some(roots) = children_map.get(&None) else {
        return result;
    };
    for root in roots {
        guard.insert(root.id);
        let mut stack = vec![Frame {
            loc: root,
            children: Vec::new(),
            next: 0,
        }];
        while let Some(top) = stack.last_mut() {
            let cs: &[&StorageLocation] = children_map
                .get(&Some(top.loc.id))
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            let mut child = None;
            while top.next < cs.len() {
                let c = cs[top.next];
                top.next += 1;
                if !guard.contains(&c.id) {
                    child = Some(c);
                    break;
                }
            }
            if let Some(c) = child {
                guard.insert(c.id);
                stack.push(Frame {
                    loc: c,
                    children: Vec::new(),
                    next: 0,
                });
                continue;
            }
            let Some(done) = stack.pop() else { break };
            let info = make_info(done);
            match stack.last_mut() {
                Some(parent) => parent.children.push(info),
                None => result.push(info),
            }
        }
    }
    result
}

/// Phase 128: `moved_roots` 를 `new_parent` 아래로 옮기면(없으면 최상위) 가장 깊은 하위 장소가 몇 단계가 되는지
/// 계산해, 상한([`MAX_LOCATION_DEPTH`])을 넘고 지금보다 깊어지면 `true`.
///
/// 상한 전에 만든 더 깊은 장소는 그대로 두고(목록·수정 가능), 더 깊게 만드는 이동만 막는다.
/// `paths` 는 옮기기 전 [`build_location_paths`] 결과, `new_parent` 는 옮기는 하위 트리 밖의 장소여야 한다.
pub fn move_exceeds_depth(
    locations: &[StorageLocation],
    paths: &HashMap<i64, (i64, String)>,
    moved_roots: &[i64],
    new_parent: Option<i64>,
) -> bool {
    let parent_level = match new_parent {
        Some(p) => paths.get(&p).map_or(0, |(d, _)| d + 1),
        None => 0,
    };
    let mut new_deepest = 0;
    let mut old_deepest = 0;
    for &root in moved_roots {
        let root_depth = paths.get(&root).map_or(0, |(d, _)| *d);
        for id in collect_descendant_ids(locations, root) {
            let d = paths.get(&id).map_or(root_depth, |(d, _)| *d);
            old_deepest = old_deepest.max(d + 1);
            new_deepest = new_deepest.max(parent_level + (d - root_depth) + 1);
        }
    }
    new_deepest > MAX_LOCATION_DEPTH && new_deepest > old_deepest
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

    /// Phase 128 이전의 재귀 구현 (반복문 구현이 같은 결과를 내는지 비교용).
    fn old_paths(locations: &[StorageLocation]) -> HashMap<i64, (i64, String)> {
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

    fn old_tree(locations: &[StorageLocation]) -> Vec<LocationNodeInfo> {
        let paths = old_paths(locations);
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

    fn flatten(nodes: &[LocationNodeInfo], out: &mut Vec<(i64, i64, String, usize)>) {
        for n in nodes {
            out.push((
                n.location.id,
                n.depth,
                n.full_path.clone(),
                n.children.len(),
            ));
            flatten(&n.children, out);
        }
    }

    /// 간단한 결정적 의사 난수 (외부 크레이트 없이).
    fn lcg(state: &mut u64) -> u64 {
        *state = state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        *state >> 33
    }

    /// Phase 128: 반복문 구현이 재귀 구현과 같은 경로·트리를 낸다 (순환·자기 참조·없는 상위 포함).
    #[test]
    fn iterative_matches_recursive() {
        let mut seed = 42u64;
        for round in 0..300 {
            let n = (lcg(&mut seed) % 30 + 1) as i64;
            let mut ls = Vec::new();
            for id in 1..=n {
                let r = lcg(&mut seed) % 10;
                let parent = match r {
                    0..=2 => None,
                    3 => Some(id),                                     // 자기 참조
                    4 => Some(n + 1 + (lcg(&mut seed) % 3) as i64),    // 없는 상위
                    _ => Some((lcg(&mut seed) % n as u64) as i64 + 1), // 순환 가능
                };
                let mut l = loc(id, parent, &format!("L{id}"));
                l.sort_order = (lcg(&mut seed) % 4) as i64;
                ls.push(l);
            }
            // 처리 순서도 섞는다
            if round % 2 == 1 {
                ls.reverse();
            }
            assert_eq!(build_location_paths(&ls), old_paths(&ls), "round {round}");
            let (mut a, mut b) = (Vec::new(), Vec::new());
            flatten(&build_location_tree(&ls), &mut a);
            flatten(&old_tree(&ls), &mut b);
            assert_eq!(a, b, "round {round}");
        }
    }

    /// Phase 128: 아주 깊은 사슬(상한 전 데이터·비정상 데이터)도 스택 넘침 없이 계산한다.
    #[test]
    fn deep_chain_does_not_overflow() {
        let n = 3_000i64;
        let ls: Vec<StorageLocation> = (1..=n)
            .map(|id| loc(id, if id == 1 { None } else { Some(id - 1) }, "x"))
            .collect();
        let paths = build_location_paths(&ls);
        assert_eq!(paths[&n].0, n - 1);
        let tree = build_location_tree(&ls);
        assert_eq!(tree.len(), 1);
        let mut depth = 0;
        let mut cur = &tree[0];
        while let Some(c) = cur.children.first() {
            cur = c;
            depth += 1;
        }
        assert_eq!(depth, n - 1);
    }

    #[test]
    fn move_depth_rule() {
        // 1 > 2 > 3 > 4 > 5 (5단계), 6 > 7 (2단계)
        let ls = vec![
            loc(1, None, "a"),
            loc(2, Some(1), "b"),
            loc(3, Some(2), "c"),
            loc(4, Some(3), "d"),
            loc(5, Some(4), "e"),
            loc(6, None, "f"),
            loc(7, Some(6), "g"),
        ];
        let p = build_location_paths(&ls);
        // 6(2단계 트리)을 4 아래로: 4단계 + 2 = 6 > 5
        assert!(move_exceeds_depth(&ls, &p, &[6], Some(4)));
        // 6을 3 아래로: 3 + 2 = 5
        assert!(!move_exceeds_depth(&ls, &p, &[6], Some(3)));
        // 7을 4 아래로: 5
        assert!(!move_exceeds_depth(&ls, &p, &[7], Some(4)));
        // 7을 5 아래로: 6
        assert!(move_exceeds_depth(&ls, &p, &[7], Some(5)));
        // 최상위로 옮기기는 항상 허용
        assert!(!move_exceeds_depth(&ls, &p, &[2], None));
    }

    /// 상한 전에 만든 깊은 트리: 더 깊어지지 않는 이동은 허용한다.
    #[test]
    fn move_depth_legacy_not_deeper() {
        let ls: Vec<StorageLocation> = (1..=8)
            .map(|id| loc(id, if id == 1 { None } else { Some(id - 1) }, "x"))
            .collect();
        let p = build_location_paths(&ls);
        // 8단계 사슬의 4를 최상위로: 5단계(줄어듦)
        assert!(!move_exceeds_depth(&ls, &p, &[4], None));
        // 3을 1 아래로(같은 깊이 이하): 7단계, 지금 8단계보다 얕음 → 허용
        assert!(!move_exceeds_depth(&ls, &p, &[3], Some(1)));
    }
}
