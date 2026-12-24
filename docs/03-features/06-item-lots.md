# 06. 품목 묶음(로트) — 유통기한·개봉 상태별 수량 관리 명세

> **상태**: 검토 중 (Review)  
> **최종 수정일**: 2026-12-18  
> **관련 문서**: [재고 관리 명세](./02-storage-and-inventory.md), [유통기한 알림](./03-expiry-notification.md), [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md), [개발 로드맵 Phase 36](../01-planning/02-roadmap.md)

---

## 1. 배경과 목표

지금까지 품목(`items`) 1개에는 수량 1개와 유통기한 1개만 있었습니다. 그래서 아래 상황을 한 품목으로 표현할 수 없었습니다.

- 김 3개를 샀는데 **유통기한이 서로 다름** (2개는 12/20, 1개는 12/31)
- 김 3개 중 **1개를 뜯어서 반만 먹음** → 미개봉 2개와 개봉한 0.5개는 상하는 속도가 다름

**묶음(로트, lot)** 은 한 품목 안에서 `수량 · 유통기한 · 개봉일`이 같은 단위입니다. 품목은 이름·카테고리·보관 장소·사진을 갖고, 묶음은 실제 수량과 기한을 갖습니다.

```
김 (품목, 냉장고 > 위칸)           합계 2.5개 · 가장 빠른 기한 12/13
 ├─ 0.5개 · 개봉 12/10 · ~12/13   ← 개봉분 (먼저 먹음)
 ├─ 1개   · ~12/20
 └─ 1개   · ~12/31
```

## 2. 핵심 규칙

1. **모든 품목은 ACTIVE 묶음을 1개 이상 가진다** (품목이 `ACTIVE`인 동안). 묶음을 따로 만들지 않은 품목은 묶음 1개짜리입니다.
2. **품목의 `quantity`·`expiry_date`는 묶음에서 계산한 캐시**입니다. 서버가 묶음을 바꿀 때마다 같은 트랜잭션에서 갱신합니다.
   - `items.quantity` = ACTIVE 묶음 수량 합계
   - `items.expiry_date` = ACTIVE 묶음 중 가장 빠른 `expiry_date` (모두 NULL이면 NULL)
   - 그래서 기존 목록 조회·임박 조회(`/items/expiring`)·AI 메뉴 추천·월간 통계·**구버전 앱**은 바뀌지 않고 그대로 동작합니다.
3. **소비 순서(FIFO)**: 묶음을 지정하지 않고 품목 단위로 소비하면 아래 순서로 차감합니다.
   1. 개봉한 묶음(`opened_at` 있음) 먼저
   2. `expiry_date` 빠른 순 (NULL은 맨 뒤)
   3. `id` 오름차순 (먼저 등록한 것)
   - 앱의 묶음 목록 표시 순서도 같은 정렬을 씁니다.
4. 묶음 수량이 0이 되면 그 묶음은 `CONSUMED`. ACTIVE 묶음이 하나도 남지 않으면 품목도 `CONSUMED`. 묶음 폐기로 ACTIVE 묶음이 하나도 남지 않으면 품목은 `DISCARDED`. (일부 소비·일부 폐기가 섞여도 마지막 묶음을 처리한 동작을 따릅니다.)
   - **월별 통계(`GET /items/stats`) 기준(Phase 118 명시)**: 통계는 품목의 **마지막 처리** 기준입니다. 품목 `items.status`가 `CONSUMED`면 소비, `DISCARDED`면 폐기로 1건 세고, 월은 `COALESCE(finished_at, updated_at)`(KST)으로 정합니다. 그래서 묶음 일부 폐기·일부 소비(예: 묶음 하나를 버리고 나머지를 먹음)는 통계에 따로 반영되지 않고 마지막 묶음을 처리한 동작 1건으로만 셉니다. 묶음 단위 통계는 정의가 바뀌는 일이라 사용자 결정으로 보류했습니다.
5. `expiry_type`(`USE_BY`/`BEST_BEFORE`/`NONE`)은 품목 단위로 유지합니다. `NONE`이면 묶음의 `expiry_date`는 NULL이어야 합니다.
6. 수량은 소수 둘째 자리까지(기존 `quantity` 규칙과 같음), 묶음 수량은 0보다 커야 합니다(생성·수정 시).
7. **개수 상한 (Phase 128)**: 품목당 `ACTIVE` 묶음은 50개까지입니다. 묶음 추가(4.7), 일부 개봉으로 묶음 나누기(4.9), 장보기 합치기(4.12)가 넘기면 `409 LOT_LIMIT_REACHED`. 품목 생성의 `lots`(4.3)는 최대 20개라 항상 이 안입니다. 다 먹은 품목을 묶음 추가·합치기로 되살리면 가구당 `ACTIVE` 품목 2000개 상한에 세고, 넘으면 `409 ITEM_LIMIT_REACHED`(묶음 추가는 품목 행보다 먼저 `Items` 가구 잠금을 잡음).

## 3. 사용자 시나리오

| 상황 | 앱에서 하는 일 | 서버 동작 |
|---|---|---|
| 기한이 다른 김 3개 등록 | `등록` 탭에서 `유통기한이 다른 묶음 추가`로 `2개 12/20`, `1개 12/31` 입력 | `POST /items`에 `lots` 2개 |
| 같은 김을 더 사 옴 | 품목 상세 → `묶음 추가` | `POST /items/{id}/lots` |
| 1개를 뜯어서 반 먹음 | 묶음 `1개 12/20` → `개봉` (개봉 후 기한 입력 선택) → 개봉 묶음에서 `1개 중 반`(Phase 35 프리셋) | `POST .../lots/{lot_id}/open` → `POST .../lots/{new_lot_id}/consume` |
| 그냥 "하나 먹었어" | 품목 카드 `소비` (묶음 미지정) | `POST /items/{id}/consume` → FIFO 차감 |
| 개봉분이 상해서 버림 | 개봉 묶음 → `폐기` | `POST .../lots/{lot_id}/discard` |
| 기한 잘못 입력 | 묶음 → `수정` | `PATCH .../lots/{lot_id}` |

## 4. API 계약

모든 경로 앞에 `/api/v1/households/{household_id}/items/{item_id}`가 붙습니다(품목 생성만 예외). 권한은 기존 품목 API와 같이 `MEMBER`+이고, 다른 가구 품목·묶음은 `404 ITEM_NOT_FOUND` / `404 LOT_NOT_FOUND`입니다. 오류 형식은 공통 `{"error": {"code", "message", ...}}`입니다.

### 4.1 응답: `ItemLotResponse`

```json
{
  "id": 41,
  "item_id": 17,
  "quantity": 0.5,
  "initial_quantity": 1.0,
  "expiry_date": "2026-12-13",
  "d_day": 3,
  "expiry_state": "EXPIRING_SOON",
  "opened_at": "2026-12-10",
  "memo": null,
  "status": "ACTIVE",
  "created_at": "2026-12-10T11:00:00Z",
  "updated_at": "2026-12-10T11:05:00Z"
}
```

- `d_day`·`expiry_state`는 품목과 같은 계산(`compute_expiry_meta`)을 묶음의 `expiry_date`와 품목의 `expiry_type`으로 수행합니다.
- `initial_quantity`: 묶음을 만들 때의 수량(진행 바 기준).
- 품목 `initial_quantity`: 묶음을 추가하면 그만큼 늘고, 다 먹은 품목을 묶음 추가로 되살리면 새 묶음 수량으로 바뀝니다. 그 밖에는 ACTIVE 합계보다 작으면 합계로 올립니다.

### 4.2 기존 `ItemResponse`에 추가되는 필드

| 필드 | 타입 | 설명 |
|---|---|---|
| `lots` | `ItemLotResponse[]` | **ACTIVE 묶음만**, FIFO 순서. 품목이 `CONSUMED`/`DISCARDED`면 빈 배열 |
| `lot_count` | `int` | `lots` 길이 |

목록(`GET /items`), 임박(`GET /items/expiring`), 상세, 생성·수정·소비·폐기 응답 등 `ItemResponse`를 돌려주는 모든 곳에 포함합니다(N+1 없이 한 번에 조회). 기존 필드는 의미가 그대로입니다.

### 4.3 품목 생성 `POST /households/{household_id}/items` (확장)

기존 본문에 선택 필드 `lots`를 추가합니다.

```json
{
  "location_id": 3, "name": "김", "category": "ETC", "unit": "봉", "expiry_type": "BEST_BEFORE",
  "lots": [
    {"quantity": 2, "expiry_date": "2026-12-20"},
    {"quantity": 1, "expiry_date": "2026-12-31", "memo": "마트 행사분"}
  ]
}
```

- `lots`가 없으면 기존처럼 `quantity`(기본 1)·`expiry_date`로 묶음 1개를 만듭니다.
- `lots`가 있으면 최상위 `quantity`·`expiry_date`는 무시하고, 품목 캐시는 2절 규칙으로 계산합니다.
- 묶음 원소: `quantity`(필수, 소수 둘째 자리 반올림 후 > 0, ≤ 99,999,999.99 — 묶음 합계도 같은 상한, Phase 50), `expiry_date`(선택), `opened_at`(선택, 오늘 포함 과거 날짜 — 미래 불가), `memo`(선택, ≤ 200자). 1~20개. 위반 시 `422`(기존 검증 오류 형식, `detail`).
- `expiry_type = NONE`인데 `expiry_date`가 있는 묶음이 있으면 `422`.

### 4.4 품목 수정 `PATCH .../items/{item_id}` (기존 동작 호환)

구버전 앱이 계속 보내는 `quantity`·`expiry_date`를 묶음에 반영합니다.

- **ACTIVE 묶음 1개**: 그 묶음의 `quantity`·`expiry_date`를 바꿉니다(기존과 같은 결과).
- **ACTIVE 묶음 2개 이상**:
  - `quantity` 감소 → 차이만큼 FIFO 순서로 묶음에서 차감(0이 된 묶음은 `CONSUMED`). 이력(`UPDATED`, 장소도 바꾸면 `MOVED`) 상세에 차감한 묶음 `lots: [{"lot_id", "consumed", "remaining"}]`(4.5 `CONSUMED`와 같은 형식)를 넣습니다(Phase 118). 묶음 1개 품목·수량 증가에는 넣지 않습니다.
  - `quantity` 증가 → 차이만큼 가장 최근에 만든 ACTIVE 묶음에 더함.
  - `expiry_date` 변경 → `409 ITEM_HAS_MULTIPLE_LOTS` ("묶음이 여러 개인 품목은 묶음별로 기한을 수정하세요."). 다른 필드도 함께 왔다면 아무것도 바꾸지 않습니다. **현재 캐시와 같은 값**이 오면 변경으로 보지 않습니다(구버전 앱이 모든 필드를 보내는 경우).
- `expiry_type`을 `NONE`으로 바꾸면 ACTIVE 묶음의 `expiry_date`를 모두 비웁니다(묶음 개수와 무관, 규칙 5 유지).
- 이름·카테고리·장소·메모·사진 등 품목 필드는 기존과 같습니다.
- **수량 차이 `quantity_delta`(Phase 136)**: 소수 둘째 자리 반올림 후 0이 아닌 수(0이면 `422`, 크기는 수량 상한 이내). 잠근 지금 묶음 합계에 더한 값을 새 수량으로 보고 위 규칙을 그대로 적용합니다 — 음수는 `quantity` 감소와 같이 FIFO 차감(묶음 여러 개면 `UPDATED` 상세에 `lots`), 양수는 가장 최근 ACTIVE 묶음에 더함. 결과가 0 이하면 `422 INVALID_QUANTITY_DELTA`("남은 수량보다 많이 뺄 수 없어요. …", 다 먹음은 4.5 소비로). `quantity`와 함께 보내면 `422`(`loc: ["body"]`). 앱의 수량 `−`/`+`는 기기의 오래된 수량으로 계산한 절대값 대신 이 차이(`±1`)를 보내 다른 가족의 소비·묶음 추가와 겹쳐도 그 변경이 사라지지 않습니다.
- **끝난 품목(Phase 136)**: 품목이 `ACTIVE`가 아니면 `quantity`·`quantity_delta`·`expiry_date`·`clear_expiry_date`로 수량·기한을 바꾸려는 요청은 `409 ITEM_NOT_ACTIVE`("이미 다 쓰거나 버린 품목이라 수량·기한을 바꿀 수 없어요.")이고 아무것도 바꾸지 않습니다. 지금 값과 같은 `quantity`·`expiry_date`(구버전 앱이 모든 칸을 보내는 경우)와 이미 비어 있는 기한의 `clear_expiry_date`는 변경으로 보지 않습니다. 이름·메모·카테고리·장소·사진은 그대로 고칠 수 있습니다(Phase 118). 앱은 수정·수량·이동 요청이 `409`·`404`(또는 `422 INVALID_QUANTITY_DELTA`)로 거절되면 품목 목록을 다시 받습니다.
- **`−`로 마지막 하나(Phase 136)**: 앱이 `−`로 0이 될 때 확인 뒤 소비하면 화면에 보이던 수량을 `amount`로 보냅니다(4.5: `amount ≥ 지금 수량`이면 전부, 아니면 FIFO 일부 — 그사이 다른 가족이 더한 묶음은 남음). 명시적인 `다 먹음` 버튼은 지금처럼 양 없이 보냅니다.

### 4.5 품목 소비 `POST .../items/{item_id}/consume` (확장)

- 본문에 선택 필드 `lot_id`를 추가합니다. 있으면 4.8 묶음 소비와 같습니다.
- `lot_id`가 없으면 `amount` / `remaining_quantity`(품목 합계 기준)를 FIFO로 분배해 차감합니다. 기존 규칙(미지정·전량 이상이면 전부 소비, `remaining_quantity > 합계`면 `422 INVALID_REMAINING_QUANTITY`)은 그대로입니다.
- `note`는 기존처럼 품목 `memo`에 기록합니다.
- 이력 `CONSUMED` 상세에 `lots: [{"lot_id", "consumed", "remaining"}]`를 추가합니다.
- 반올림한 소비량이 0이면(`remaining_quantity`가 지금 수량과 같음, 예: 1.00에 `"1.004"`) 아무것도 바꾸지 않고(이력·메모·`updated_at` 그대로) 현재 상태를 `200`으로 돌려줍니다(Phase 118, 4.8 묶음 소비도 같음).

### 4.6 품목 폐기·삭제

- `POST .../discard`: ACTIVE 묶음 전부 `DISCARDED`, 품목 `DISCARDED`(기존과 같음).
- `DELETE .../items/{item_id}`: 묶음도 함께 삭제(`ON DELETE CASCADE`).

### 4.7 묶음 추가 `POST .../items/{item_id}/lots` → `201 ItemResponse`

본문: 4.3의 묶음 원소 1개. 품목이 `ACTIVE`가 아니면 다시 `ACTIVE`로 되돌리고(다 먹은 품목을 다시 사 온 경우) 묶음을 추가합니다. 이력 `LOT_ADDED`. 추가 후 묶음 합계가 상한을 넘으면 `422`(loc `["body","quantity"]`). **Phase 128**: ACTIVE 묶음이 이미 50개면 `409 LOT_LIMIT_REACHED`, 되살리는 품목이 가구 `ACTIVE` 품목 2000개를 넘기면 `409 ITEM_LIMIT_REACHED`(2절 규칙 7).

### 4.8 묶음 소비 `POST .../items/{item_id}/lots/{lot_id}/consume` → `200 ItemResponse`

본문(선택): `amount` 또는 `remaining_quantity`(**이 묶음 기준**), `note`. 의미는 품목 소비와 같습니다. 묶음이 `ACTIVE`가 아니면 `409 LOT_NOT_ACTIVE`. 이력 `CONSUMED`(상세에 `lot_id`).

### 4.9 묶음 개봉 `POST .../items/{item_id}/lots/{lot_id}/open` → `200 ItemResponse`

본문(모두 선택):

| 필드 | 기본값 | 설명 |
|---|---|---|
| `quantity` | `min(1, 묶음 수량)` | 개봉할 수량. 묶음 수량 이하, > 0 |
| `expiry_date` | 원래 묶음 기한 | 개봉 후 기한(예: 개봉 후 3일). `expiry_type = NONE`이면 무시 |
| `opened_at` | 오늘(서버 KST 날짜) | |

- `quantity`가 묶음 수량보다 크면 `422 INVALID_OPEN_QUANTITY`.
- `quantity`가 묶음 수량과 같으면 **그 묶음을 그대로** 개봉 상태로 바꿉니다(이력 `new_lot_id`는 `null`).
- 작으면 **묶음을 나눕니다**: 원래 묶음에서 `quantity`를 빼고, 새 묶음(`opened_at`, 개봉 후 기한, `initial_quantity = quantity`, 원래 묶음 메모 승계)을 만듭니다. 원래 묶음의 `initial_quantity`도 `max(initial_quantity - quantity, 남은 수량)`(소수 둘째 자리)으로 줄여, 먹지 않았는데 줄어든 것처럼 보이지 않게 합니다(Phase 118).
- 이미 개봉한 묶음이면 `409 LOT_ALREADY_OPENED`. 이력 `LOT_OPENED`(상세: `lot_id`, `new_lot_id`, `quantity`).

### 4.10 묶음 수정 `PATCH .../items/{item_id}/lots/{lot_id}` → `200 ItemResponse`

본문(모두 선택): `quantity`(반올림 후 > 0, ≤ 99,999,999.99, 수정 후 묶음 합계도 상한 이하), `expiry_date`, `clear_expiry_date: true`, `opened_at`, `clear_opened_at: true`, `memo`, `clear_memo: true`. ACTIVE 묶음만 수정 가능(`409 LOT_NOT_ACTIVE`). 이력 `LOT_UPDATED`(변경 전후 값).

### 4.11 묶음 폐기 `POST .../items/{item_id}/lots/{lot_id}/discard` → `200 ItemResponse`

묶음 `DISCARDED`. 마지막 ACTIVE 묶음이었으면 품목도 `DISCARDED`. 이력 `LOT_DISCARDED`.

### 4.12 장보기 → 재고 이동 `POST .../shopping-items/move-to-inventory` (Phase 38 확장)

`items[]` 원소: `shopping_item_id`, `location_id`, `expiry_date`(선택), `expiry_type`(기존과 같음) + **`merge_into_item_id`(선택, Phase 38)**.

- `merge_into_item_id`가 없거나 `null`이면 기존처럼 **새 품목**을 만듭니다(묶음 1개).
- 지정하면 새 품목 대신 **그 품목에 묶음을 추가**합니다(4.7과 같은 규칙).
  - 같은 가구의 품목이어야 합니다. 아니면 `404 ITEM_NOT_FOUND`.
  - 품목이 `ACTIVE`가 아니면(다 먹었거나 버린 품목) 다시 `ACTIVE`로 되돌립니다(4.7과 같음).
  - 단위: 장보기 `unit`이 비어 있지 않고 품목 `unit`과 다르면(앞뒤 공백 제거 후 비교) `409 MERGE_UNIT_MISMATCH`.
  - 묶음 수량 = 장보기 수량, 묶음 기한 = `expiry_date`, 묶음 메모 = 장보기 메모.
  - 품목 `expiry_type`이 `NONE`인데 `expiry_date`를 보내면 `422`(loc `["body","items",i,"expiry_date"]`). 합친 뒤 묶음 합계가 상한을 넘으면 `422`(loc `["body","items",i,"quantity"]`, Phase 118). `expiry_type` 필드는 합칠 때 무시합니다(품목 값 유지).
  - `location_id`는 하위 호환을 위해 계속 필수이고 소속 검증도 그대로 하지만, 합칠 때는 **무시**합니다(품목은 원래 장소에 그대로).
  - 한 요청에서 같은 품목에 여러 번 합쳐도 됩니다(묶음이 그만큼 생김).
  - 이력: 합친 품목마다 `LOT_ADDED`(details에 `"source": "SHOPPING"`, `shopping_item_id` 추가). 기존 일괄 입고 요약 이력은 **새로 만든 품목이 있을 때만** 남깁니다.
- 응답: `moved_count`(새로 만든 것 + 합친 것), `created_item_ids`(새 품목), **`merged_item_ids`(합친 품목, 요청 순서, 중복 제거)**.
- 하나라도 실패하면 전체 롤백합니다(기존 트랜잭션 그대로).
- 구현 확정 세부(2026-12-10):
  - 묶음 메모는 장보기 메모의 앞뒤 공백을 지우고 200자(묶음 메모 한도)에서 자릅니다. 새 품목으로 넣을 때는 기존처럼 품목 `memo`에만 넣습니다.
  - 오류 판정은 원소별로 장보기 항목 `404` → 대상 품목 `404` → 단위 `409` → 기한 `422` 순입니다. 보관 장소 `404 LOCATION_NOT_FOUND`는 기존처럼 전체를 처리하기 전에 검사합니다.
  - `409 MERGE_UNIT_MISMATCH`의 `details`: `item_id`, `shopping_item_id`, `item_unit`, `shopping_unit`.
  - `moved_count`는 처리한 장보기 항목 수입니다(같은 품목에 두 번 합치면 2). 같은 `shopping_item_id`가 두 번 오면 두 번째는 건너뜁니다(기존 동작).
  - 구매 완료 여부(`is_purchased`)는 검사하지 않습니다(기존 동작).

## 5. Android 화면

- **품목 카드**: 합계 수량, 가장 빠른 기한(D-day). 묶음이 2개 이상이면 `묶음 2` 배지, 개봉 묶음이 있으면 `개봉` 배지.
- **품목 상세 시트**: `묶음` 섹션에 ACTIVE 묶음을 FIFO 순서로 나열(수량, 기한·D-day, 개봉일, 메모). 묶음을 누르면 그 묶음 기준 소비 카드(Phase 35 1개 단위 프리셋 포함)와 `개봉`·`수정`·`폐기` 버튼. 섹션 아래 `유통기한 다른 병 추가`(Phase 132 전 이름 `묶음 추가`).
  - 묶음이 1개뿐이면 섹션을 접어 기존 화면과 거의 같게 보입니다(기존 소비 카드가 그 묶음을 대상으로 동작). Phase 132: 접혀 있어도 그 줄 아래에 작은 `+ 유통기한 다른 병 추가` 글자 버튼을 보여 펼치지 않고 바로 추가합니다.
- **묶음 추가 창 들어가는 곳 (Phase 132)**: ① 품목 상세 시트 묶음 영역(접힌 1개 줄 아래·펼친 목록 아래), ② 품목 `수정` 시트의 기한 입력(또는 묶음 잠금 안내) 아래 `유통기한 다른 병 추가`. 두 곳 모두 같은 창(`AddLotDialog`, 제목 `유통기한 다른 병 추가`, 수량·기한·메모)과 `POST .../lots`, Phase 117 저장 이름 `lot-add:<itemId>`(성공 때만 닫힘·실패 문구는 창 안·진행 중 막기)를 씁니다. 보관 중(`ACTIVE`) 품목에만 보이고, 묶음이 50개(2절 규칙 7)면 버튼을 끄고 `묶음은 최대 50개까지예요`를 보여 줍니다(`AddLotEntryPolicy`). 수정 시트에서 추가하면 시트는 열린 채 새 품목 값으로 합계·대표 기한이 바뀌고, 수정 시트는 그 뒤 수량·기한을 옛 입력값으로 덮어쓰지 않습니다(재고 명세 2.2절).
- **지난 날짜 확인 (Phase 134)**: `유통기한 다른 병 추가` 창과 묶음 `수정` 창에서 기한 유형이 `기한 없음`이 아니고 기한이 오늘(KST)보다 이전이면, 보내기 전에 확인 창 `이미 지난 날짜예요` / `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 저장할까요?` / `날짜 고치기`·`그대로 저장`을 띄웁니다(Phase 133 등록 확인과 같은 판정 `PastExpiryDates`, `PastDateChange.needsConfirm`). 묶음 수정 창은 기한을 지난 날짜로 **바꿨을 때만** 묻고, 원래부터 지난 날짜였던 묶음을 그대로 두고 수량·메모만 고치면 묻지 않습니다. 오늘 날짜는 지난 날짜가 아닙니다. `날짜 고치기`는 확인 창만 닫고 입력으로 돌아가며, `그대로 저장`은 원래 저장 경로(Phase 116/117 저장 이름·성공 때만 닫힘·실패 문구는 창 안·진행 중 막기)를 그대로 부릅니다(저장 중이면 `그대로 저장`도 꺼짐). 확인 창 상태는 회전해도 유지됩니다.
- **날짜 칸 달력·포장지 표기 (Phase 155)**: `유통기한 다른 병 추가`·묶음 `수정`·`개봉` 창의 날짜 칸에 달력 버튼(`달력에서 날짜 고르기`, `확인`·`취소`)이 붙고, `2027.1.15`·`27.1.15`·`20270115`·`2027/1/15`·`2027. 1. 15.` 표기도 받아 `YYYY-MM-DD`로 저장합니다(칸을 벗어나면 표시도 바뀜, 달력에 없는 날짜는 형식 오류, 1900~9999 범위 안내는 Phase 117 그대로). 등록 탭 묶음 줄 수량 숫자를 누르면 소수 직접 입력·단위별 빠른 칩(재고 관리 명세 2.2.3절).
- **개봉 다이얼로그**: 개봉 수량(기본 1), 개봉 후 기한(`원래 기한 유지`(기본, 서버 기본값과 같음) / `오늘부터 N일`(기본 3일) / 날짜 선택). 기한 없는 품목이면 기한 선택을 숨깁니다.
- **`개봉` 칩 색**: D-day 상태 색(주황·빨강 등)과 헷갈리지 않도록 기한 상태 토큰이 아닌 중립·강조 토큰을 씁니다.
- **등록 탭**: 수량·유통기한 입력 아래 `유통기한이 다른 묶음 추가`. 누르면 수량+기한 행이 추가되고, 행이 2개 이상이면 `lots`로 전송.
- **알림(WorkManager)**: 기존처럼 품목 `expiry_date`(= 가장 빠른 묶음 기한) 기준. 알림 문구에 묶음이 2개 이상이면 해당 묶음 수량을 덧붙입니다(예: `김 1봉이 내일까지예요`).
- **로컬 캐시(Room)**: 품목 행에 묶음 목록을 JSON으로 보관(TypeConverter). DB 버전 증가, 캐시이므로 파괴적 마이그레이션 허용.

### 5.2 공통 구현 규칙
- 활동 이력은 `entity_type = ITEM`, `entity_id = 품목 id`로 기록하고 묶음 id는 상세(`lot_id`, `new_lot_id`)에 넣습니다.
- 묶음을 바꾸는 요청은 품목 `updated_at`도 갱신합니다(앱 동기화·최근순 정렬).
- 품목·마지막 묶음 폐기 시 품목 `quantity`·`expiry_date` 캐시는 폐기 시점 값을 유지합니다(기존 폐기 동작). 소비로 0이 되면 수량 0.
- 묶음이 하나도 없는 ACTIVE 품목(롤백 후 FastAPI가 만든 품목 등)은 첫 변경 요청 때 품목 캐시 값으로 묶음 1개를 만듭니다.

### 5.3 다시 산 품목 합치기 (Phase 38)

- **같은 품목 찾기 규칙**(순수 함수, 두 화면 공통):
  - 대상: 로컬 캐시의 `ACTIVE` 품목.
  - 이름 정규화 후 일치: 앞뒤 공백 제거, 연속 공백은 1칸, 영문 대소문자 무시.
  - 단위 일치: 앞뒤 공백 제거 후 같아야 합니다. 새로 넣는 쪽 단위가 비어 있으면 통과. 등록 탭에서 단위 칸을 한 번도 바꾸지 않았으면(기본값 `개` 그대로) 비어 있는 것으로 봅니다(묶음은 기존 품목 단위를 따름).
  - 후보가 여러 개면 가장 최근에 수정된 품목(`updated_at` 내림차순, 같으면 `id` 내림차순)이 기본입니다.
- **보조 문구의 장소**는 품목의 장소 경로 전체(`location_path`, 예: `냉장고 > 위칸`)입니다.
- **`냉장고에 넣기` 시트**: 구매 완료 항목에 후보가 있으면 행에 스위치 `기존 품목에 묶음으로 추가`(기본 켬)와 보조 문구 `{장소 경로} · {합계 수량}{단위}`.
  - 켜면 장소 선택을 숨기고 `merge_into_item_id`를 보냅니다. 후보가 2개 이상이면 보조 문구를 눌러 다른 후보를 고릅니다.
  - 시트의 장소 선택과 `기본 유통기한` 칩은 시트 전체에 하나씩입니다. 장소 선택은 모든 항목이 합치기일 때만 숨깁니다. 기한 없는 품목(`expiry_type=NONE`)에 합치는 행은 기한을 보내지 않고 행에 `기한 없는 품목이라 기한은 저장되지 않아요`를 보여 줍니다. 모든 행이 그런 품목에 합쳐질 때만 기한 칩을 숨깁니다.
  - 완료 스낵바의 합친 개수는 요청에서 합치기로 보낸 항목 수입니다.
  - 끄면 기존처럼 새 품목으로 입고합니다.
- **등록 탭**: 이름 입력이 후보와 일치하면 이름 칸 아래에 안내 카드 `이미 '{이름}'이 있어요` + 보조 문구 `{장소 이름} · {합계 수량}{단위}` + 버튼 `기존 품목에 묶음 추가`.
  - 버튼을 누르면 입력한 수량·기한(묶음 행이 여러 개면 행마다)으로 `POST .../items/{id}/lots`를 차례로 호출합니다. 성공하면 기존 등록 성공과 같게 입력을 초기화하고 스낵바 `'{이름}'에 묶음 {N}개를 추가했어요`.
  - 사진·카테고리·장소·메모는 기존 품목 값을 그대로 둡니다. 카드에 `사진·카테고리·장소는 기존 품목 그대로예요`라고 안내합니다. 기한 없는 품목이면 기한은 보내지 않고 `기한 없는 품목이라 기한은 저장되지 않아요`를 덧붙입니다.
  - 중간에 실패하면 거기서 멈추고 오류를 보여 줍니다(이미 추가된 묶음은 유지, 입력은 초기화하지 않음).
  - 후보가 여러 개면 기본 후보(가장 최근에 수정된 품목) 하나만 안내합니다.
  - 안내를 무시하고 `등록하기`를 누르면 기존처럼 새 품목을 만듭니다.

## 6. 하위 호환

- 구버전 앱: 새 필드는 무시(`ignoreUnknownKeys`), 품목 `quantity`·`expiry_date`는 캐시로 계속 정확, 수정은 4.4 규칙으로 처리. 묶음이 여러 개인 품목의 기한 수정만 `409`가 납니다.
- 기존 데이터: 마이그레이션 `0012`가 모든 품목에 묶음 1개를 만듭니다(품목 수량·기한·상태 복사, `opened_at` NULL).
- FastAPI(롤백용 `legacy/`)는 묶음을 모릅니다. 롤백하면 `item_lots` 테이블은 무시되고 품목 캐시 값으로 동작합니다(묶음 정보만 잃음).

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-24 | Phase 185: 병 수정은 창을 열 때 값과 다른 필드만 전송, 병이 하나면 `남은 양 기록`을 그 병에 적용 | `ItemLotSection.kt`, `InventoryScreen.kt` |
| 2026-12-18 | Phase 155 — 묶음 추가·수정·개봉 창 날짜 칸 달력 버튼·포장지 표기 날짜 입력(`YYYY-MM-DD`로 저장), 등록 묶음 줄 수량 직접 입력·빠른 칩 | `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ExpiryDateText.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase155Policies.kt` |
| 2026-12-15 | Phase 134 — `유통기한 다른 병 추가`·묶음 `수정` 창 저장 전 지난 날짜 확인(`이미 지난 날짜예요`·`날짜 고치기`·`그대로 저장`, 묶음 수정은 바꾼 날짜만, 저장 추적·진행 중 막기 유지)(5절) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase134Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt` |
| 2026-12-15 | Phase 132 — 묶음 추가 창 들어가는 곳: 품목 `수정` 시트에 `유통기한 다른 병 추가` 추가(같은 창·콜백·저장 추적), 상세 시트는 묶음 1개로 접혀 있어도 바로 보임, 버튼·창 제목 이름 `유통기한 다른 병 추가`, 버튼은 `ACTIVE` 품목만·서버 상한 50개면 끄고 안내(5절) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase132Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 128 — 품목당 `ACTIVE` 묶음 50개(`409 LOT_LIMIT_REACHED`: 묶음 추가·일부 개봉·장보기 합치기), 되살리는 묶음 추가·합치기도 가구 `ACTIVE` 품목 2000개 상한(`409 ITEM_LIMIT_REACHED`)(2절 규칙 7, 4.7) | `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/tests/phase128_limits.rs` |
| 2026-12-15 | Phase 136 — 품목 `PATCH` `quantity_delta`(지금 수량에 차이 적용, 결과 0 이하 `422 INVALID_QUANTITY_DELTA`, `quantity`와 함께면 `422`), 끝난 품목의 수량·기한 변경 `409 ITEM_NOT_ACTIVE`(이름·메모·카테고리·장소·사진은 허용), `−`로 마지막 하나 소비 시 보이던 수량만 `amount`로(4.4) | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/tests/phase136_concurrency.rs`, `server/tests/item_lots.rs` |
| 2026-12-15 | Phase 118 — 반올림한 소비량 0인 소비(품목·묶음)는 아무것도 바꾸지 않고 현재 상태 반환(4.5), 묶음 여러 개 품목의 PATCH 수량 감소 이력에 차감한 묶음 `lots`(4.4), 일부 개봉 시 원래 묶음 `initial_quantity`도 줄임(4.9), 장보기 합치기 합계 상한 오류 위치 `["body","items",i,"quantity"]`(4.12), 월별 통계가 품목의 마지막 처리 기준임을 명시(2절 규칙 4) | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/tests/item_lots.rs` |
| 2026-12-14 | Phase 50 — 묶음 수량 상한(`≤ 99,999,999.99`)과 묶음 합계 상한 명시(위반 시 `422`). 기준은 [API 명세 1절 입력 검증 규칙](../02-architecture/04-api-spec.md) | `server/src/routes/items/lots.rs`, `server/src/routes/items/common.rs` |
| 2026-12-10 | **Phase 38** 다시 산 품목 합치기 — `move-to-inventory` `merge_into_item_id`·`merged_item_ids`·`409 MERGE_UNIT_MISMATCH`(4.12), 같은 품목 찾기 규칙·`냉장고에 넣기` 합치기 스위치·등록 탭 안내 카드(5.3) | `docs/03-features/06-item-lots.md` |
| 2026-12-10 | 구현 중 계약 확정 — `expiry_state` 실제 값 `EXPIRING_SOON`, 같은 기한 PATCH 허용, `NONE` 전환 시 묶음 기한 비움, `INVALID_OPEN_QUANTITY`, `opened_at` 오늘 포함, 품목 `initial_quantity` 규칙, 개봉 다이얼로그 기본값·칩 색, 5.1 공통 구현 규칙 | `docs/03-features/06-item-lots.md` |
| 2026-12-10 | 최초 작성 — 품목 묶음(로트) 모델, FIFO 소비, 개봉(분할), 하위 호환 규칙, API·Android 화면 계약 (`Phase 36`) | `docs/03-features/06-item-lots.md` |
