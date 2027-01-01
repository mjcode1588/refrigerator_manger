# 04. 가구 공유 장보기 리스트 (Shopping List)

> **상태**: 확정 (Final)  
> **최종 수정일**: 2026-12-18  
> **관련 문서**: [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md), [보관 장소 및 재고 명세](./02-storage-and-inventory.md)

---

## 1. 목적 및 핵심 사용자 시나리오

가구(우리집) 구성원이 하나의 장보기 리스트를 실시간으로 공유하며, **누군가 이미 구매한 품목을 즉시 표시하여 다른 가족이 중복 구매하지 않도록 방지**하는 기능입니다.

### 핵심 시나리오
1. **장보기 품목 등록**: 가족 구성원 중 한 명이 떨어져 가는 식재료(예: `서울우유 1L`, `계란 30구`)와 수량·단위·메모를 장보기 리스트에 추가합니다.
2. **마트에서 확인 및 구매 완료 표시**: 먼저 장을 본 가족이 리스트에서 해당 품목을 체크하면 `구매 완료` 상태로 전환되며, **구매자 닉네임과 구매 시각**(예: `민지님 구매 완료 · 14:20`)이 기록됩니다.
3. **중복 구매 방지**: 다른 가족이 뒤늦게 마트에 가거나 장보기 리스트를 열었을 때, 이미 구매 완료된 품목은 **취소선 + 구매자 배지**와 함께 리스트 하단 `구매 완료` 섹션에 유지되어 **"이미 샀으니 안 사도 된다"**는 것을 즉시 확인할 수 있습니다.
4. **구매 취소 및 정리**:
   - 실수로 체크한 경우 다시 탭하여 미구매 상태로 되돌릴 수 있습니다.
   - 장보기가 모두 끝난 후에는 개별 삭제 또는 `구매 완료 비우기`로 완료 항목을 일괄 정리할 수 있습니다.
5. **냉장고 원클릭 입고 & 역방향 순환 (Phase 16)**:
   - 구매 완료 항목을 **`냉장고에 넣기`**(`POST /households/{id}/shopping-items/move-to-inventory`)로 보관 장소·선택 유통기한과 함께 일괄 입고하고 장보기 리스트에서 자동 정리할 수 있습니다.
   - **중복 입고 방지 (Phase 51)**: `냉장고에 넣기`를 두 번 누르거나 두 기기에서 동시에 같은 항목을 입고해도 품목은 1개만 생깁니다. 늦은 요청은 `409 SHOPPING_ITEM_ALREADY_MOVED`(이미 끝난 뒤면 `404`)로 끝나고 아무것도 바뀌지 않습니다.
   - **여러 항목 동시 입고 (Phase 63)**: 여러 항목을 한 번에 넣을 때 서버는 장보기 행과 합칠 품목 행을 요청 순서가 아니라 id 순으로 먼저 잠급니다. 두 기기가 같은 품목들에 서로 다른 순서로 합쳐도 교착(`500`) 없이 둘 다 처리됩니다.
   - 반대로 냉장고에서 품목을 **전량 소비**하거나 **폐기**하면 스낵바 액션(`장보기에 추가`)으로 1탭 재등록할 수 있습니다(이미 미구매 동일 품목이 있으면 중복 등록 방지).
   - **다시 산 품목 합치기 (Phase 38)**: 같은 이름·같은 단위의 품목이 냉장고에 이미 있으면 `냉장고에 넣기` 행에 `기존 품목에 묶음으로 추가` 스위치가 기본으로 켜져, 새 품목 대신 그 품목의 새 묶음(유통기한별 수량)으로 들어갑니다(`merge_into_item_id`). 규칙: [06-item-lots.md](./06-item-lots.md) 4.12·5.3
   - Android Room 오프라인 캐시(`ShoppingItemEntity`)로 마트 지하 등 통신이 불안정한 환경에서도 장보기 목록을 즉시 조회할 수 있습니다.

---

## 2. 데이터 모델 및 상태 규칙

### 2.1 가구 단일 공유 리스트
- 별도의 장보기 리스트 묶음(폴더) 없이 **가구당 하나의 공유 장보기 리스트**를 운영합니다.
- 모든 `MEMBER` 이상 가구 구성원이 품목을 추가, 수정, 구매 완료/취소 토글, 삭제할 수 있습니다.

### 2.2 품목 필드
| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `name` | `String(150)` | 필수 | 품목명 (예: `대파`, `두부 1모`) |
| `category` | `String(30)` | 선택 | `FRESH`, `MEAT_FISH`, `DAIRY`, `PROCESSED`, `BEVERAGE`, `SAUCE`, `ETC` (기본 `ETC`) |
| `quantity` | `Numeric(10, 2)` | 선택 | 구매 예정 수량 (기본 `1.00`, `> 0`) |
| `unit` | `String(30)` | 선택 | 단위 (기본 `개`) |
| `memo` | `String(500)` | 선택 | 브랜드/용량/메모 (빈 문자열은 `NULL` 정규화) |
| `is_purchased` | `Boolean` | 자동 | 구매 완료 여부 (기본 `false`) |
| `purchased_by` | `BigInt` | 자동 | 구매 완료 처리한 사용자 ID (`is_purchased=true` 시 기록, 취소 시 `NULL`) |
| `purchased_by_nickname` | `String` | 응답 | 구매자 닉네임 (UI 표시용) |
| `purchased_at` | `DateTime(TZ)` | 자동 | 구매 완료 시각 UTC (`is_purchased=true` 시 기록, 취소 시 `NULL`) |

### 2.3 정렬 및 표시 정책
- **상단 (`살 것` / 미구매)**: `is_purchased = false` 항목을 최신 등록순(`created_at DESC, id DESC`)으로 표시합니다.
- **하단 (`구매 완료`)**: `is_purchased = true` 항목을 최근 구매순(`purchased_at DESC, id DESC`)으로 구분선 아래에 유지합니다.
- 구매 완료 항목은 삭제되기 전까지 리스트 하단에 남아, 다른 구성원이 구매 여부를 확인할 수 있습니다.

### 2.4 서버 수정·삭제·상한 규칙 (Phase 91)
- **수정은 보낸 필드만**: `PATCH`는 카테고리 공유 잠금 → 장보기 행 잠금(PostgreSQL `FOR UPDATE`) 순으로 잡은 뒤 최신 행을 읽어 계산합니다. 예전에는 잠금 없이 읽은 값으로 모든 열을 다시 써, 동시에 다른 가족이 바꾼 구매 체크·메모를 되돌리거나 카테고리 삭제와 겹치면 삭제된 카테고리 코드를 되살렸습니다.
- **삭제 기록은 한 번**: `DELETE`는 먼저 지우고 실제로 1행을 지웠을 때만 `DELETED` 활동을 남깁니다. 이미 지워졌거나 `냉장고에 넣기`로 옮겨졌으면 `404 SHOPPING_ITEM_NOT_FOUND`이고 기록하지 않습니다.
- **가구당 500개 상한**: 구매 완료 항목을 포함해 가구당 500개까지 담을 수 있습니다. 넘으면 개별 추가와 AI 추천 `부족 재료 장보기에 추가` 모두 `409 SHOPPING_LIMIT_REACHED`(`장보기 목록에는 최대 500개까지 담을 수 있습니다. 구매한 항목을 정리한 뒤 다시 시도해 주세요.`)이며, 일괄 추가는 전체를 되돌립니다. 동시 추가는 가구 `Shopping` 잠금으로 직렬화합니다.
- **NUL 문자**: 이름·메모 등에 NUL 문자(`\u0000`)가 있으면 `422`(`string_pattern_mismatch`)로 거절합니다.

---

## 3. UI/UX 규칙 (Fresh Kitchen Material)

- **하단 네비게이션**: 기존 `재고·장소`, `가족·알림` 사이에 **3번째 중앙 탭 `장보기`** (`Icons.Outlined.ShoppingCart` / `Icons.Rounded.ShoppingCart`)를 배치합니다. (미구매 항목이 있을 경우 배지 점 또는 카운트 표시)
- **미구매 카드**:
  - 좌측 체크박스(또는 원형 체크 버튼) + 품목명 + 수량/단위 필(`1 팩`) + 카테고리 태그 + 메모.
  - 우측 수정/삭제 액션.
- **구매 완료 카드**:
  - `SurfaceSubtle`(`#F1F5F9`) 톤의 차분한 카드 배경, 체크된 `#00685F` 아이콘, **취소선(`TextDecoration.LineThrough`)** 품목명.
  - **구매자 배지**: `#CCFBF1` 배경 / `#00685F` 텍스트 필 형태로 `"{닉네임}님 구매 완료 · HH:mm"` 표시.

### 3.1 오프라인 구매 체크 (Phase 46, 구현 완료)

매장 안에서는 연결이 자주 끊기므로, 구매 체크(체크·해제)는 연결과 무관하게 바로 반영합니다.

| 상황 | 동작 |
| --- | --- |
| 체크를 누름 | 기기(Room)에 먼저 반영해 화면이 바로 바뀌고, 그다음 서버에 보냅니다. |
| 연결 문제로 보내지 못함 | 체크를 유지하고 `반영 대기` 상태로 둡니다. 오류 문구는 띄우지 않습니다. |
| 서버가 거절함(HTTP 오류) | 체크를 되돌리고 오류 문구를 보여 줍니다. 단 `404`(다른 가족이 먼저 지움)는 되돌리지 않고 기기 목록에서 지운 뒤 `이미 삭제된 항목이에요. 목록에서 지웠어요.`를 안내합니다(Phase 102). 그 뒤에 같은 품목을 다시 눌렀으면 되돌리지 않고 나중 탭 값을 남깁니다(Phase 107). |
| 다음 동기화(연결 복구 자동 감지, 앱 시작, 새로고침, `지금 반영`, 다른 장보기 동작 성공) | 대기 중인 체크를 먼저 서버에 보낸 뒤 목록을 받습니다. 다시 실패하면 대기 상태를 유지합니다. 연결 문제면 거기서 멈추고, 서버 거절(5xx·`401`·`429` 등)은 그 체크만 대기로 남긴 채 나머지 체크와 목록 받기를 계속합니다(Phase 102). |
| 대기 중 다른 가족이 그 품목을 삭제 | 동기화 때 기기에서도 지웁니다. |
| 같은 품목을 여러 번 바꿈 | 마지막 값만 한 번 보냅니다. 다른 가족의 변경과 겹치면 나중에 도착한 값이 남습니다. |

- **화면**: 대기 중인 체크가 있으면 목록 위에 안내 띠(`체크 N건을 기기에 저장했어요. 연결되면 자동으로 반영됩니다.` + `지금 반영`)가 나오고, 해당 행의 보조 문구에 `반영 대기`가 붙습니다. 안내 띠는 냉장고 탭의 동기화 실패 띠와 같은 모양입니다.
- **범위 밖**: 품목 추가·수정·삭제, `완료 비우기`, `냉장고에 넣기`는 지금처럼 연결이 있어야 합니다. 앱을 닫은 동안의 자동 전송(백그라운드 작업)은 하지 않으며, 앱을 다시 열어 서버에 연결될 때 보냅니다.
- **연결 복구 자동 동기화 (Phase 47)**: 앱이 켜져 있는 동안 기기의 연결이 끊겼다가 돌아오면, 보내지 못한 체크나 동기화 실패 표시가 있을 때 1.5초 뒤 스스로 동기화합니다. 밀린 일이 없으면 아무것도 하지 않습니다. 시작 화면이 연결 실패 상태였다면 연결 확인을 다시 시도합니다.
- **주의**: 대기 값은 Room 캐시(`shopping_items.pendingPurchased`)에 있습니다. 앱 데이터를 지우면 보내지 못한 체크도 함께 사라집니다.
- **로그아웃 전 전송 (Phase 55)**: `전체` 탭에서 로그아웃을 확인하면, 캐시를 지우기 전에 모든 가구의 보내지 못한 체크를 먼저 서버에 보냅니다(가구마다 최대 5초, 다음 동기화 때와 같은 전송 규칙).
  - 모두 보냈으면 그대로 로그아웃합니다.
  - 연결 문제·서버 오류로 남은 체크가 있으면 확인 대화상자 `보내지 못한 장보기 체크 N건이 있어요. 로그아웃하면 사라져요.`(`로그아웃` / `취소`)를 띄웁니다. `로그아웃`은 남은 체크를 지우고 로그아웃, `취소`는 로그아웃하지 않고 체크를 남겨 다음 동기화 때 보냅니다.
  - 대화상자는 기존 로그아웃 확인 대화상자와 같은 모양(`AlertDialog` + `FreshKitchenColors`)이라 별도 Stitch 시안은 만들지 않았습니다.
  - **세션 만료(Phase 53 → Phase 64)**: 토큰 갱신이 거절되어 토큰이 이미 지워진 경우에는 보낼 수도 물을 수도 없습니다. Phase 64부터는 남은 체크를 지우지 않고 보관합니다.
    - 캐시를 지우기 직전, 대기 체크가 있는 장보기 행을 체크한 사용자 id와 함께 기기 보관함(`PendingPurchaseVault`, 앱 전용 SharedPreferences)에 옮깁니다. 행 값 전체를 그대로 담습니다.
    - **같은 사용자가 다시 로그인**하면 보관한 행을 대기 상태 그대로 Room에 다시 넣고 보관함을 비웁니다. 전송은 기존 경로를 그대로 씁니다: 장보기 목록을 받기 전 전송(서버에서 지워진 품목 `404`는 버림, 받아 주지 않는 요청 `400`·`403`·`409`·`422`는 대기 해제), 연결 문제면 대기로 남아 연결 복구(Phase 47)·다음 동기화 때 다시 보내고, 로그아웃할 때는 위 확인 절차를 거칩니다. 지금 보고 있지 않은 가구의 체크는 그 가구로 전환할 때 보냅니다.
    - **다른 사용자가 로그인**하면 보관함을 버립니다(다른 사람 계정으로 보내지 않음). 체크한 사용자를 알 수 없는 보관분도 버립니다.
    - 만료 신호를 처리하기 전에 앱이 종료되어 캐시가 남아 있었다면, 다음 로그인이 같은 사용자일 때는 남은 체크를 그대로 보내고 다른 사용자일 때는 캐시를 모두 지웁니다.
    - 직접 로그아웃(위 확인 절차)은 보관함도 함께 지웁니다.
- **성공 후 동기화 실패 (Phase 69)**: 장보기 추가·수정·삭제는 서버 응답을 Room에 바로 반영하고, `냉장고에 넣기`는 입고한 장보기 행을 기기에서 먼저 지웁니다. 그 뒤 목록·재고·변경 이력 새로고침이 실패해도 동작은 성공으로 안내하므로, 다시 눌러 같은 항목이 두 번 추가되거나 `409 SHOPPING_ITEM_ALREADY_MOVED`가 나지 않습니다. 장보기 목록도 품목과 같은 가구별 변경 번호를 써서, 요청 뒤 끝난 변경을 늦게 도착한 목록으로 덮어쓰지 않습니다.
- **AI 추천 부족 재료 추가 중복 (Phase 72)**: `오늘 메뉴`의 `부족 재료 N개 장보기에 추가`는 서버가 받은 재료를 그대로 추가하므로, 요청이 끝날 때까지 버튼을 비활성화하고 진행 중 다시 누른 요청은 보내지 않습니다. 성공하면 추가한 재료의 체크를 풀어 다시 눌러도 같은 재료가 두 번 들어가지 않습니다.
- **완료 비우기 전 대기 체크 전송 (Phase 82)**: `완료 비우기`는 서버에 비우기 요청을 보내기 전에 대기 중인 구매 체크를 먼저 보냅니다. 오프라인에서 체크를 푼 항목이 서버에는 아직 구매 완료로 남아 함께 지워지는 일을 막기 위해서입니다. 연결 문제·서버 오류로 보내지 못했거나 대기 체크가 남아 있으면 비우지 않고 `아직 보내지 못한 구매 체크가 있어 비우지 않았어요. 연결을 확인한 뒤 다시 시도해 주세요.`를 안내합니다. 확인 대화상자의 개수는 대기 체크가 반영된 기기 목록 기준입니다.
- **냉장고에 넣기 대상 고정·중복 전송 방지 (Phase 82)**: 시트를 열 때 본 구매 완료 항목만 옮깁니다. 시트를 연 뒤 새로고침으로 들어온 다른 가족의 구매 완료 항목은 넣지 않고, 그사이 지워졌거나 체크를 푼 항목은 뺍니다(대상이 모두 사라지면 시트를 닫음). 요청이 끝날 때까지 `냉장고에 넣기` 버튼과 시트의 입고 버튼을 비활성화하고, 진행 중 다시 누른 요청은 보내지 않습니다.
- **앱 업데이트 (Phase 55)**: Room 스키마를 저장소에 보관하고 v6 이후 버전은 `Migration`을 작성하도록 바꿔, 앱 업데이트로 DB 구조가 바뀌어도 대기 체크가 경고 없이 지워지지 않습니다.
- **장보기 체크 404·계속 거절되는 대기 체크·모든 가구·연타 순서 (Phase 102)**:
  - **이미 지워진 품목 체크**: 체크·해제 `PATCH`가 `404`(Phase 92 `ShoppingItemGone`)면 이전 행을 되살리지 않고 기기 목록에서 지우고(대기 체크도 함께 사라짐) 수정과 같은 `이미 삭제된 항목이에요. 목록에서 지웠어요.`를 보여 줍니다. 그 밖의 HTTP 거절은 지금처럼 체크를 되돌리고 오류를 보여 줍니다.
  - **대기 체크 전송 규칙**(`PendingPurchaseFlushPolicy`): 연결 문제(`IOException`)는 멈추고 남은 체크를 그대로 둡니다 → 목록 새로고침도 멈춤. `404`는 기기에서 지움, `400`·`403`·`409`·`422`는 대기를 풀고 서버 값을 따름, 그 밖(5xx·`401`·`429`·응답 해석 실패)은 대기를 남기고 다음 체크로 넘어갑니다 → 목록은 받고, 남은 체크는 다음 동기화에서 다시 보냅니다. 체크 하나가 계속 거절되어도 새로고침이 매번 실패하지 않습니다.
  - **완료 비우기**: Phase 82 규칙 그대로, 전송 뒤 남은 대기 체크가 하나라도 있으면 비우지 않고 같은 안내를 보여 줍니다.
  - **연결 복구 시 모든 가구**: 연결 복구 판단은 모든 가구의 대기 체크를 보고, 서버에 연결된 상태면 새로고침 전에 대기 체크가 있는 모든 가구를 가구 번호 순으로 보냅니다(로그아웃 전 전송과 같은 함수, 가구마다 최대 5초). 한 가구가 실패해도 다른 가구는 계속 보냅니다.
  - **체크 연타 순서**: 같은 품목의 체크·해제는 품목별로 차례대로 보냅니다(Phase 79 수량 버튼과 같은 `KeyedSerialRunner`). 다른 품목은 서로 기다리지 않습니다.
- **체크 화면 즉시 반영·대기 체크 보내기 차례 (Phase 107)**:
  - **화면은 즉시, 보내기만 차례대로**: 체크·해제는 누르는 즉시 기기(Room)에 반영하고, 서버 보내기만 품목별 차례(`KeyedSerialRunner`, 저장소가 가짐)를 기다립니다. 느린 네트워크에서도 두 번째 탭이 바로 보입니다. 보낼 값은 누를 때 기기의 최신 상태의 반대로 정하므로(앞선 탭이 이미 반영됨) 세 번 눌러도 체크·해제·체크가 순서대로 갑니다(`PurchaseToggleDecision`).
  - **결과 맞추기**(`PurchaseToggleTracker`): 서버가 받아 준 응답은 그 품목의 가장 나중 탭 요청일 때만 기기 행에 씁니다. 거절되면 가장 나중 탭 요청일 때만 마지막으로 서버가 받은 상태로 되돌리고, 더 나중 탭이 있으면 그대로 둡니다(첫 요청 실패가 두 번째 탭 값을 덮어쓰지 않음). 연결 문제면 지금처럼 대기로 남깁니다.
  - **대기 체크 보내기도 같은 차례**: 연결 복구·새로고침·완료 비우기·로그아웃 전의 대기 체크 보내기도 품목마다 같은 차례를 거치고, 차례 안에서 대기 값을 다시 읽어 최신 값을 보내거나 대기가 없어졌으면 건너뜁니다. 보내는 중인 대기 체크와 사용자의 체크 해제가 순서가 뒤바뀌어 서버에 닿지 않습니다. 한 번에 한 품목의 차례만 잡고, 네트워크를 기다리는 동안 기기 반영 잠금은 잡지 않습니다.
- **편집 시트 보존·바뀐 필드만 전송·이미 지워진 항목 (Phase 92)**: 바로 추가 입력, 편집 시트 열림 여부와 편집 대상(항목 id, 최신 목록에서 다시 찾음), 편집 입력값은 `rememberSaveable`로 저장해 화면 회전·프로세스 종료 뒤에도 유지합니다. 수량은 품목 수정과 같은 검사(빈 값·형식 오류·0 이하(반올림 포함)·`99,999,999.99` 초과)로 칸 아래에 이유를 보여 줍니다. 수정은 시트를 열 때 값과 비교해 **사용자가 바꾼 필드 중 목록의 최신 값과 다른 것만** `PATCH`로 보내고(손대지 않은 필드는 다른 가족이 바꾼 값을 되돌리지 않음), 메모는 사용자가 지웠을 때만 `clear_memo`를 보냅니다. 바뀐 것이 없으면 요청을 보내지 않습니다. 이미 지워진 항목 삭제(`404`)는 성공으로 보고 기기 목록에서도 지우며, 수정 `404`는 기기 목록에서 지우고 `이미 삭제된 항목이에요. 목록에서 지웠어요.`를 안내합니다. 구매 시각은 오늘(KST)이 아니면 `M/d HH:mm`으로 날짜를 함께 보여 주고, 수량은 재고와 같은 표기(큰 수량도 지수 표기 없음)를 씁니다. 행의 수정·삭제 버튼은 터치 영역 48dp에 `이름 수정/삭제` 이름을 갖고, 바로 추가 입력칸에도 이름을 붙였습니다. `냉장고에 넣기` 시트의 장소 선택은 목록이 갱신되어도 고른 장소가 남아 있으면 유지합니다.
- **약한 네트워크 쓰기 (Phase 138)**: 장보기 추가(빠른 추가·편집 시트·`장보기에 추가`)는 저장 이름별 중복 방지 키(`Idempotency-Key`)를 보내고, 같은 내용으로 다시 시도하면 같은 키를 씁니다(성공하면 지움, 시간 초과 뒤 두 번 담기지 않음). 항목 삭제는 진행 중이면 다시 묻지 않고, 연결 오류면 스낵바 `다시 시도`(이미 지워졌으면 `404` 성공, Phase 92). 오프라인이면 추가·수정·삭제·`구매 완료 비우기`·`냉장고에 넣기`는 바로 오프라인 안내(구매 체크는 3.1절 대기열 그대로). `냉장고에 넣기` 묶음이 시간 초과·연결 끊김으로 실패하면 실제로는 옮겨졌을 수 있어 품목·장보기 목록을 다시 받고, 다시 보낸 묶음이 `409 SHOPPING_ITEM_ALREADY_MOVED`면 이미 넣은 것으로 보고 다음 묶음을 이어 보냅니다(모두 끝나면 시트 닫힘, Phase 113 나눠 보내기 유지).
- **이미 옮김 부분 실패·중복 방지 키 보완 (Phase 139)**: 서버는 `409 SHOPPING_ITEM_ALREADY_MOVED`면 그 묶음 전체를 되돌리므로, 앱은 장보기 목록을 다시 받아 그 묶음에서 실제로 사라진 항목만 옮긴 것으로 셉니다(목록을 못 받으면 0개). 모두 사라졌으면 다음 묶음을 이어 보내고, 남은 항목이 있으면 멈춰 품목·장보기 목록을 다시 받은 뒤 `N개 넣었고, 나머지 M개는 넣지 못했어요. 일부 품목은 이미 냉장고에 넣어져 있었어요. 목록을 새로 받았으니 남은 품목을 다시 넣어 주세요.`로 안내하고 시트는 열어 둡니다. 장보기 추가의 중복 방지 키는 만든 뒤 10분 안의 같은 내용 다시 시도에만 쓰고, 편집 시트를 성공 없이 닫거나 장보기 목록을 다시 받으면(그 전에 실패로 끝난 키만) 버립니다. 추가 응답에 `Idempotent-Replayed: true`가 있으면 예전 응답(그사이 지워졌을 수 있음)을 넣지 않고 목록을 다시 받습니다.

- **구매한 N개 냉장고에 넣기 — 품목별 장소·유통기한 (Phase 144)**: `냉장고에 넣기` 시트 제목은 `구매한 N개 냉장고에 넣기`, 품목마다 한 줄(`이름 · 수량`)에 보관 장소 드롭다운과 선택 유통기한 버튼(`유통기한 선택` / 고른 날짜, 지우기 버튼)을 둡니다. 장소 기본값은 이 가구에서 같은 이름(정규화)을 마지막으로 넣은 장소(기기 등록 기록·사용 중 품목, 그 장소가 아직 있을 때), 없으면 첫 장소입니다. 유통기한은 기본 비움(기한 없음, 이전의 일괄 `+7일` 프리셋은 없앰). 기존 품목에 묶음으로 합치는 줄은 장소 대신 `기존 품목에 묶음으로 추가 · 대상`을 보여 주고, 기한 없는 품목에 합치면 기한 버튼을 숨깁니다(Phase 38). 고른 날짜가 오늘(KST)보다 이전이면 넣기 전에 `이미 지난 날짜예요` 확인(`날짜 고치기`·`그대로 넣기`, Phase 133 판정). 아래 버튼 `N개 냉장고에 넣기`는 기존 `move-to-inventory` 요청에 품목별 `location_id`·`expiry_date`를 담아 보내고, 나눠 보내기·부분 실패 안내·이미 옮김 처리(Phase 113·138·139)는 그대로입니다. 고른 장소·날짜는 회전 뒤에도 남습니다.
- **긴 목록 성능·톡백 (Phase 159)**: 서버가 최대 500개까지 받으므로 안 산 목록·산 목록은 항목마다 지연 목록 한 칸으로 그립니다(키는 구역별 `u-<id>`·`p-<id>`). 첫 행은 위 모서리, 끝 행은 아래 모서리를 둥글게 하고(하나면 네 모서리) 행 사이에 구분선을 넣어 한 장의 카드처럼 보이며, 하나를 체크해도 그 행만 다시 그리고 톡백은 행마다 따로 넘어갑니다. `구매 완료 N`·`냉장고에 넣기` 머리글, 빈 목록 안내, 체크·수정·삭제, 넣기 흐름(Phase 113·138·144·155)은 그대로입니다.

---

## 4. 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-01 | Phase 269: 구매한 품목이 있으면 `구매한 N개 냉장고에 넣기` 를 화면 아래에 고정, 큰 글씨에서 이름 2줄·메모 따로 한 줄 | `ShoppingListScreen.kt`, `Phase269Policies.kt` |
| 2027-01-01 | Phase 263: 추천 메뉴에서 담은 장보기 메모에 가격·매장을 넣지 않음(`메뉴용 · 필요량`) | `Phase143Policies.kt` |
| 2026-12-31 | Phase 253: 내가 추가한 품목이 보이도록 목록을 맨 위로, 키보드 위로 마지막 줄까지 스크롤, 수정 창의 저장 버튼 고정, 첫 읽기 전 `불러오는 중이에요…` | `ShoppingListScreen.kt`, `Phase253Policies.kt` |
| 2026-12-31 | Phase 248: 제목 줄·바로 추가 칸·안내를 목록 밖 위쪽에 고정(목록만 스크롤) | `ShoppingListScreen.kt` |
| 2026-12-25 | Phase 236: 장보기 중복 확인·품목 수정·냉장고로 옮기기가 화면에 보이는 목록 대신 저장된 목록을 읽어 판단 | `MainViewModel.kt`, `Phase236Policies.kt` |
| 2026-12-25 | Phase 231: 바로 추가 칸에 `우유, 계란, 두부`처럼 여러 개를 적으면 한 줄씩 추가(쉼표·줄바꿈, 한 번에 10개, 이미 있는 이름은 건너뜀, 실패하면 남은 이름을 입력칸에 둠) | `ShoppingListScreen.kt`, `Phase231Policies.kt` |
| 2026-12-25 | Phase 221: 냉장고로 옮기기 창의 줄마다 `+3일`·`+1주`·`+1개월`(달력을 열지 않고 기한 입력) | `ShoppingListScreen.kt`, `Phase208Policies.kt` |
| 2026-12-25 | Phase 213: `최근 다 먹은 것` 칩을 최근 순으로(`sort=recent`), 연달아 누른 추가를 차례로 처리, 받은 지 5분 안이면 다시 받지 않음, 긴 이름 줄임 | `FridgeRepository.kt`, `MainViewModel.kt`, `ShoppingListScreen.kt` |
| 2026-12-25 | Phase 211: 바로 추가 칸 아래 `최근 다 먹은 것` 칩(냉장고·장보기에 없는 최근 소비 품목 최대 8개, 눌러서 다시 담기). Stitch 화면 `cbcc7836f2764a2ebb7f3c5c06ff8e5e` | `ShoppingListScreen.kt`, `MainViewModel.kt`, `Phase208Policies.kt` |
| 2026-12-25 | Phase 208: 장보기 목록 글로 공유(머리글 공유 버튼), 바로 추가 칸의 `이미 장보기에 있어요`·`냉장고에 있어요 · 장소 · 수량` 안내, 품목 상세 창 `장보기에 추가`. Stitch 화면 `e573edceb5ca4a2e8b11755dccf34e57` | `ShoppingListScreen.kt`, `Phase208Policies.kt` |
| 2026-12-24 | Phase 184: 앱을 다시 띄우면 목록을 새로 받음(30초 간격), `반영 대기` 체크를 5·15·45·120초 뒤 다시 보냄, `냉장고에 넣기`에서 없는 품목·장소면 목록을 다시 받고 안내 | `MainViewModel.kt`, `Phase184Policies.kt`, `Phase138Policies.kt` |
| 2026-12-18 | Phase 144 — `구매한 N개 냉장고에 넣기` 시트: 품목마다 장소 드롭다운(같은 이름 지난번 장소 기본)·선택 유통기한(날짜 고르기·지우기, 지난 날짜 확인), `N개 냉장고에 넣기`, 기존 넣기 요청·부분 실패 안내 유지, 새 품목으로 넣은 항목은 기기 등록 기록에 남김 | `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase144Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-15 | Phase 139 — `냉장고에 넣기` `409 SHOPPING_ITEM_ALREADY_MOVED`는 실제로 사라진 항목만 옮긴 것으로 세고 나머지는 실패 안내(시트 유지), 장보기 추가 키 10분 유효·시트 닫기·목록 받기 때 버림, 재생 응답은 목록 다시 받기 | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase139Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt` |
| 2026-12-15 | Phase 138 — 장보기 추가 중복 방지 키, 삭제 진행 중 막기·연결 오류 `다시 시도`, 오프라인 쓰기 바로 안내(구매 체크 대기열 제외), `냉장고에 넣기` 시간 초과 동기화·`409 SHOPPING_ITEM_ALREADY_MOVED` 성공 처리 | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt` |
| 2026-12-15 | Phase 122 — 변경 이력 표의 Phase 16 행 끝에 붙어 있던 `2026-12-14` 목록 줄(로그아웃 `정리 중` 표시)을 별도 행으로 정리(내용 변경 없음) | `docs/03-features/04-shopping-list.md` |
| 2026-12-15 | Phase 116 — 장보기 빠른 추가·편집 시트(추가·수정)의 저장 진행 중 표시와 결과를 뷰모델(`SaveRequestTracker`)에 둬 저장 중 화면을 돌려도 복원된 시트의 저장 버튼이 막혀 있고(두 번째 요청 무시), 결과가 오면 복원된 시트도 닫히거나 문구를 보여 줌(빠른 추가는 보낸 입력과 같을 때만 비움) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase116Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/SaveResultEffect.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 113 — `냉장고에 넣기`는 50개씩 나눠 차례로 보내고 실패한 묶음에서 멈춰 `N개 넣었고, 나머지 M개는 …` 안내(성공한 묶음은 기기에서 지움), 모두 성공했을 때만 시트 닫기, `MERGE_UNIT_MISMATCH`는 품목 이름으로 안내하고 그 품목 합치기 끄기, 빠른 추가·편집 시트는 성공했을 때만 비우거나 닫고 실패 문구는 입력칸 근처에, 입력 상한(이름 150·단위 30·메모 500), 체크 행 체크 상자 역할, 합치기 후보 이름 NFC, 수량 표시 폭 제한·`1개` 표기 통일, 장소가 없으면 버튼을 두고 안내, 시트·확인 창 회전 유지 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase113Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ValidationErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/SameItemMatcher.kt` |
| 2026-12-15 | Phase 107 — 체크·해제는 누르는 즉시 기기에 반영하고 서버 보내기만 품목별 차례(보낼 값은 기기 최신 상태의 반대), 거절 시 되돌리기는 가장 나중 탭 요청일 때만(마지막으로 서버가 받은 상태로), 대기 체크 보내기도 같은 품목별 차례를 거치고 차례 안에서 대기 값을 다시 읽음 | `android/app/src/main/java/com/fridge/manager/domain/shopping/Phase107Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/coroutines/KeyedSerialRunner.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 102 — 체크 `404`는 행을 지우고 `이미 삭제된 항목` 안내, 대기 체크 전송은 연결 문제일 때만 멈추고 그 밖의 거절은 대기를 남긴 채 다음 체크·목록 받기 계속(완료 비우기는 남은 대기가 있으면 거절 유지), 연결 복구 시 모든 가구 대기 체크 전송, 같은 품목 체크·해제 차례 전송 | `android/app/src/main/java/com/fridge/manager/domain/shopping/Phase102Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 92 — 바로 추가·편집 시트·편집 입력값 `rememberSaveable` 보존(편집 대상은 id), 수량 검사·칸 아래 오류(품목 수정과 같음), 바꾼 필드만 전송·메모는 지웠을 때만 `clear_memo`, 삭제 `404`는 성공·수정 `404`는 목록에서 지우고 `이미 삭제된 항목` 안내, 구매 시각 날짜 표시(KST 오늘이 아니면), 수량 표기 통일, 수정·삭제 버튼 48dp·이름, 옮기기 시트 장소 선택 유지 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/ShoppingItemGone.kt` |
| 2026-12-15 | Phase 91 — 서버: 장보기 수정은 카테고리 공유 잠금·행 잠금 뒤 읽어 보낸 필드만 반영, 삭제는 먼저 지우고 1행일 때만 기록(아니면 `404`), 가구당 500개 상한 `409 SHOPPING_LIMIT_REACHED`(부족 재료 일괄 추가 포함), 이름·메모 NUL 문자 `422` | `server/src/routes/shopping_items.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/routes/diagnostics/pyval.rs`, `server/tests/phase91_hardening.rs` |
| 2026-12-15 | Phase 82 — `완료 비우기` 전 대기 구매 체크 먼저 전송(못 보내면 비우지 않음), `냉장고에 넣기` 대상을 시트를 열 때 본 항목으로 고정, 진행 중 버튼 비활성·중복 요청 방지 | `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/MoveToInventorySnapshot.kt` |
| 2026-12-15 | Phase 72 — `부족 재료 N개 장보기에 추가` 진행 중 버튼 비활성·중복 요청 방지, 성공 뒤 선택 해제 | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt` |
| 2026-12-15 | Phase 69 — 장보기 추가·수정·삭제 응답 즉시 Room 반영, `냉장고에 넣기` 후 장보기 행 먼저 삭제, 뒤따르는 동기화 실패를 성공으로 처리, 늦은 목록 응답 무시 | `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-14 | Phase 63 — 여러 항목 `냉장고에 넣기` 시 장보기 행·합칠 품목 행을 id 순으로 먼저 잠가 교착 방지 | `docs/03-features/04-shopping-list.md`, `server/src/routes/shopping_items.rs` |
| 2026-12-14 | Phase 64 — 세션 만료 시 보내지 못한 체크를 사용자와 함께 보관, 같은 사용자 재로그인 때 전송·다른 사용자면 삭제(3.1) | `android/app/src/main/java/com/fridge/manager/core/datastore/PendingPurchaseVault.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-14 | Phase 55 — 로그아웃 전 보내지 못한 체크 전송·남으면 확인 대화상자, 세션 만료 시 동작, 앱 업데이트 시 대기 체크 보존(3.1) | `docs/03-features/04-shopping-list.md`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/LogoutPendingDecision.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt` |
| 2026-12-14 | Phase 51 — `냉장고에 넣기` 동시 중복 입고 방지(`409 SHOPPING_ITEM_ALREADY_MOVED`) | `docs/03-features/04-shopping-list.md`, `server/src/routes/shopping_items.rs` |
| 2026-12-14 | Phase 47 — 연결 복구 자동 동기화 추가(3.1) | `docs/03-features/04-shopping-list.md`, `android/app/src/main/java/com/fridge/manager/core/network/NetworkAvailabilityMonitor.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-14 | Phase 46 — 3.1 오프라인 구매 체크(기기 우선 반영, 대기·재전송, 안내 띠) 추가 | `docs/03-features/04-shopping-list.md`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Daos.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt` |
| 2026-11-26 | 가구 공유 장보기 리스트(중복 구매 방지용 구매자·시각 표시 및 하단 유지) 기능 명세 최초 작성 | `docs/03-features/04-shopping-list.md` |
| 2026-12-10 | Phase 38 — `냉장고에 넣기`에서 같은 품목이 있으면 기존 품목의 묶음으로 합치기(`merge_into_item_id`) | `docs/03-features/04-shopping-list.md` |
| 2026-12-05 | Phase 16 반영 — 구매 완료 → 냉장고 일괄 입고(`move-to-inventory`), 전량 소비/폐기 → 장보기 1탭 추가, Room 오프라인 캐시 명세 추가 | `docs/03-features/04-shopping-list.md` |
| 2026-12-14 | 로그아웃 전 대기 체크를 보내는 동안 `전체` 탭 `로그아웃` 버튼에 `정리 중` 진행 표시, 다시 눌러도 한 번만 진행 (Phase 55 보완. Phase 122에서 표 행 끝에 붙어 있던 목록 줄을 별도 행으로 정리) | `docs/03-features/04-shopping-list.md` |
| 2026-12-15 | Phase 80: `냉장고에 넣기` 새 품목 항목의 기한 없음(`NONE`) + 기한 `422`, 합치는 항목은 장소 id 미검사, `ETC`를 지운 가구에서 카테고리 없는 장보기 등록은 첫 카테고리 | `server/src/routes/shopping_items.rs` |
| 2026-12-18 | Phase 143: AI 추천 부족 재료를 담을 때 메모 `된장찌개용 · 200g · 이마트 1,980원`(메뉴 이름 + 필요량 + 가장 싼 구매처, 500자 안, 수량·단위 칸은 그대로), 담은 뒤 알림 `장보기 보기`로 장보기 탭 이동 | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase143Policies.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-18 | Phase 159: 장보기 안 산·산 목록을 항목마다 지연 목록 한 칸(구역별 키, 첫·끝 행 모서리·행 사이 구분선으로 카드 모양 유지), 체크 하나에 전체 재배치 없음·톡백 행마다 | `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase159Policies.kt`, `android/app/src/test/java/com/fridge/manager/ui/main/Phase159PoliciesTest.kt` |
