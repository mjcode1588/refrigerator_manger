# 02. 보관 장소(자유 트리) 및 재고 관리 명세

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-18  
> **관련 문서**: [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md)

---

## 1. 자유 트리 보관 장소 관리

가정마다 냉장고, 김치냉장고, 팬트리, 베란다 선반 등의 구조가 다르므로 **깊이 제한 없는 자유 트리 구조**를 제공합니다.

### 1.1 트리 예시
```text
🏠 우리집
├── 🧊 주방 양문형 냉장고
│   ├── ❄️ 냉동실
│   │   ├── 상단 선반
│   │   └── 하단 서랍 (육류)
│   └── 🥗 냉장실
│       ├── 야채칸
│       └── 문쪽 선반 (음료/소스)
├── 🥬 김치냉장고
│   └── 중칸
└── 📦 팬트리
    ├── 1단 선반 (라면/통조림)
    └── 2단 선반 (과자/음료)
```

### 1.2 핵심 기능 요구사항
- **생성/수정**: 보관 장소 이름, 유형(`FRIDGE` 냉장, `FREEZER` 냉동, `PANTRY` 팬트리, `ROOM_TEMP` 실온, `CUSTOM` 기타), 아이콘, 정렬 순서(`sort_order`) 설정.
  - **앱 내 통합 설정 UI**: `재고·장소` 탭의 보관 장소 트리 관리 바텀시트 및 `가족·알림 설정` 탭의 `보관 장소 설정` 카드 양쪽에서 보관 장소 추가·이름/유형/아이콘 수정·상위 장소 이동·정렬 순서(`▲`/`▼`) 조정·삭제를 수행할 수 있음.
  - **위·아래 이동 (Android, Phase 88)**: `▲`/`▼`는 같은 상위의 형제 목록을 화면 순서(`sort_order`, `id`)대로 `0`부터 다시 매기면서 두 장소 자리를 바꾸고, 정렬 순서가 실제로 바뀐 장소만 `PATCH`합니다(`SiblingReorder`). 같은 순서끼리 값만 맞바꾸던 예전 방식은 새 장소(모두 `0`)에서 `▲`가 아래로 가거나 그대로였습니다. 진행 중에는 버튼을 막고(연타 무시), 끝나면(일부만 저장돼 실패해도) 장소·품목 목록을 서버 기준으로 다시 받습니다. 카테고리 순서 바꾸기도 같은 규칙입니다. **Phase 101**: 카테고리 관리 시트의 위·아래 버튼도 진행 중에는 비활성으로 보여 줍니다(장소와 같은 진행 표시 `isReordering`, `ReorderButtons`). 새 장소는 `sort_order`를 보내지 않아 서버가 같은 상위의 마지막 순서 + 1로 정합니다(Phase 86).
  - **아이콘 기본값 (Android, Phase 88)**: 아이콘 선택에 `기본(유형 따라)`이 있어 아이콘 없이 저장할 수 있습니다(유형별 기본 아이콘으로 표시). 아이콘이 없는 장소를 수정해도 `kitchen`이 저장되지 않고, 수정 때는 아이콘이 바뀐 경우에만 보내며 `기본`으로 바꾸면 `"icon": ""`로 지웁니다(서버는 `null`·`""`를 지움으로 처리, `LocationIconChange`).
- **이동(Reparenting)**: 특정 보관 장소를 다른 보관 장소의 하위로 이동하거나 최상위(Root)로 승격 가능.
  - **제약**: 자기 자신 또는 자신의 하위 노드를 부모로 지정할 수 없음 (`LOCATION_CYCLE_DETECTED`). UI 트리 피커에서도 자기 자신과 하위 노드는 선택 비활성화 처리.
  - **권장 UX 깊이**: 모바일 화면 가독성을 위해 5단계 이상 중첩 시 UI에서 브레드크럼(Breadcrumb) 경로 축약 표시(`... > 냉동실 > 하단 서랍`).
  - **개수·깊이 상한 (Phase 128, 서버)**: 가구당 보관 장소 200개, 트리 깊이 5단계(최상위가 1단계, 응답 `depth`는 0부터). 넘는 생성은 `409 LOCATION_LIMIT_REACHED`, 5단계 장소 아래 생성·상위 변경(옮기는 하위 트리의 가장 깊은 장소까지 계산)·삭제 `move`로 하위 장소를 붙여 5단계를 넘기면 `409 LOCATION_DEPTH_LIMIT`. 상한 전에 만든 더 깊은 장소는 그대로 목록에 나오고 이름 수정·얕아지는 이동은 되며, 더 깊어지는 생성·이동만 막습니다. 개수·깊이 확인은 장소 트리 가구 잠금(`Locations`) 안에서 합니다(생성도 이제 잠금을 잡음). 경로·트리 계산(`build_location_paths`·`build_location_tree`)은 재귀 대신 반복문이라 비정상적으로 깊은 데이터에서도 스택이 넘치지 않으며 결과는 이전과 같습니다. 오류 문구는 서버 메시지(`보관 장소는 최대 5단계까지 …`)를 그대로 보여 줍니다.
- **삭제 정책**: 하위 보관 장소나 보관 중인 품목(`ACTIVE`)이 존재할 경우 실수 방지를 위해 3가지 중 선택:
  1. `restrict` (기본값): 하위 항목이 있으면 삭제 거부 (비어있는 장소는 즉시 확인 후 삭제)
  2. `move`: 하위 장소/품목을 지정한 다른 장소(또는 상위 장소)로 이동 후 삭제 (앱에서 이동 대상 피커 제공)
  3. `cascade`: 하위 장소 및 소속 품목 일괄 삭제 (2차 확인 다이얼로그 필수). **Phase 86**: 소비·폐기로 끝난 품목(월별 통계 기록)은 지우지 않고 지우는 트리 밖 상위 장소(없으면 트리 밖 가장 먼저 만든 장소)로 옮김
  - **마지막 보관 장소 (Phase 86)**: 지우면 가구에 장소가 하나도 남지 않는 삭제는 `409 LAST_LOCATION`. 새 장소는 정렬 순서를 보내지 않으면 같은 상위의 마지막 순서 + 1(위·아래 이동이 겹치지 않음)
  - **삭제 안내 (Android, Phase 88)**: 함께 삭제 2차 확인은 `'이름' 장소와 보관 중 품목 N개와 하위 장소 M개가 삭제되고, 소비·폐기 기록은 상위 장소로 옮겨 통계는 유지돼요.`로 안내합니다(서버 Phase 86에서 끝난 품목을 트리 밖으로 옮김). 서버가 `409 LOCATION_NOT_EMPTY`(그사이 하위 장소·품목이 생김)로 거절하면 장소·품목 목록을 다시 받고 삭제 대화상자를 옮기기·함께 삭제 선택으로 다시 엽니다. 장소가 하나뿐이면 삭제 버튼을 비활성화하고, 서버가 `409 LAST_LOCATION`을 주면 `마지막 보관 장소는 삭제할 수 없어요.`를 보여 줍니다.
- **동시 변경 안전성 (Phase 60)**: 가족 여러 명이 같은 가구를 동시에 바꿔도 트리와 품목이 깨지지 않도록 서버가 직렬화함(PostgreSQL 기준, SQLite는 쓰기 트랜잭션이 원래 직렬화됨).
  - 보관 장소 생성(상위 지정)·이동·삭제와 카테고리 생성·수정은 판단 전에 가구 단위 잠금(`pg_advisory_xact_lock`, 보관 장소·카테고리 범위 분리)을 잡음 → 두 장소를 동시에 서로의 하위로 옮겨도 하나만 성공(`LOCATION_CYCLE_DETECTED`), 같은 이름 카테고리 동시 추가도 하나만 성공(`CATEGORY_NAME_DUPLICATE`).
  - 삭제는 대상 장소 행을 `FOR UPDATE`로 잠근 뒤 비어 있는지 확인함. 품목 등록·이동·`냉장고에 넣기`는 장소 행을 `FOR KEY SHARE`로 조회하므로, 동시에 오면 먼저 끝난 쪽 기준으로 `restrict` 삭제가 거부되거나 품목 쪽이 `404 LOCATION_NOT_FOUND`가 됨. 이전에는 확인과 삭제 사이에 들어온 품목이 FK `ON DELETE CASCADE`로 조용히 함께 지워질 수 있었음(FK 정의는 그대로 두고 잠금으로 해결).
  - **잠금 순서 (Phase 63)**: 여러 행을 잠그는 요청은 모두 가구 잠금 → 보관 장소 행 → 장보기 행 → 품목 행 → 묶음 행 순서(같은 단계는 id 순)를 따름. 품목 수정은 이동할 장소를 품목보다 먼저 확인·잠그고, 카테고리 삭제는 카테고리 가구 잠금 뒤 장보기 → 품목 순으로 잠가 바꿈. 이전에는 품목 이동과 상위 장소 `cascade` 삭제, 카테고리 삭제와 `냉장고에 넣기`가 서로 기다리다 PostgreSQL 교착(`500`)이 날 수 있었음.
- **변경 없는 수정**: 보관 장소·카테고리·장보기 `PATCH`에서 실제로 바뀐 값이 없으면 활동 기록(`UPDATED`/`MOVED`)을 남기지 않음(Phase 60).
- **하위 포함 조회**: `주방 양문형 냉장고`를 선택하면 해당 장소와 모든 하위 구역의 품목을 한 번에 볼 수 있는 토글(`하위 구역 포함`) 제공.

---

## 1.5 가구(냉장고) 이름·프로필 및 커스텀 카테고리 설정

### 1.5.1 가구(냉장고) 이름 및 내 닉네임 수정
- **냉장고(가구) 이름 수정**: `가족·알림 설정` 상단 프로필 카드 및 `재고·장소` 상단 가구 스위처에서 가구(냉장고) 이름을 수정할 수 있음 (`PATCH /households/{household_id}`).
- **내 닉네임 수정**: `가족·알림 설정` 상단 프로필 카드에서 본인 닉네임을 수정할 수 있음 (`PATCH /users/me`).

### 1.5.2 가구별 커스텀 카테고리 관리 (`household_categories`)
- **개수 상한 (Phase 128, 서버)**: 가구당 카테고리 100개(기본 카테고리 포함 — 기본도 이름 변경·삭제가 되므로 똑같이 셈). 넘는 추가는 `409 CATEGORY_LIMIT_REACHED`.
- 기본 제공되는 7종 카테고리(`신선식품`, `육류/수산`, `유제품`, `가공/완제품`, `음료`, `양념/소스`, `기타`)를 가구별로 자유롭게 **이름 변경·아이콘/색상 변경·신규 추가·정렬 순서 변경·삭제**할 수 있음.
  - 예시: `"신선식품"` → `"채소/과일"`로 이름 변경, `"반찬"`, `"밀키트"`, `"간식"` 등 신규 카테고리 추가.
- **하위 호환성**: 기본 7종은 기존 코드(`FRESH`, `MEAT_FISH`, `DAIRY`, `PROCESSED`, `BEVERAGE`, `SAUCE`, `ETC`)를 그대로 유지하며, 신규 가구 생성 시 자동 시드(기존 가구는 최초 조회 시 자동 시드)됨.
- **카테고리 삭제 안전 정책**:
  - **Phase 83**: 품목·장보기 등록·수정, `냉장고에 넣기`, 부족 재료 장보기 추가는 카테고리 코드를 확인할 때 가구 카테고리 잠금을 공유 모드로 잡음. 카테고리 생성·수정·삭제(배타 모드)와 서로 기다리므로, 확인한 카테고리가 커밋 전에 지워져 없는 코드가 남는 PostgreSQL 경합이 없음. 카테고리 확인은 장소·장보기·품목 행 잠금보다 먼저 함.
  - 최소 1개 이상의 카테고리는 유지되어야 함(마지막 카테고리 삭제 불가).
  - 삭제하려는 카테고리에 속한 재고 품목(`items`)이나 장보기 품목(`shopping_items`)이 있는 경우, 지정한 대체 카테고리(`move_to_code`, 기본값 `ETC` 또는 첫 번째 잔여 카테고리)로 일괄 이관한 뒤 삭제함.
- **앱 전역 반영**: 수정된 카테고리 목록은 `재고·장소`(필터, 카드 배지, 품목 등록/수정), `장보기 리스트`(카테고리 선택)에 즉시 반영됨.

---

## 2. 식재료 및 완제품 재고 관리

### 2.1 품목 속성
| 필드 | 필수 | 설명 |
|---|:---:|---|
| `name` | O | 품목명 (예: 대파, 신라면 5입, 코카콜라 제로) |
| `location_id` | O | 보관 장소 ID (트리의 어느 노드에든 배치 가능) |
| `category` | O | 가구별 커스텀 카테고리 코드 (기본 7종: 신선식품, 육류/수산, 유제품, 가공/완제품, 음료, 양념/소스, 기타 + 사용자 추가 카테고리) |
| `quantity` / `unit` | O | 수량(소수점 허용, 예: `1.5`) + 단위(개, 팩, 병, g, kg, ml, 봉 등 자유 입력/프리셋) |
| `expiry_date` | X | 유통기한 또는 소비기한 (`YYYY-MM-DD`) |
| `expiry_type` | O | `USE_BY`(소비기한), `BEST_BEFORE`(유통기한), `NONE`(기한 없음) |
| `memo` | X | 구매처, 개봉일, 보관 팁 등 자유 메모 |
| `detail_image_key` / `thumb_image_key` | X | 상세보기용(`1280px` WebP, ≤500KB) 및 목록 카드용(`400px` WebP, ≤100KB) 이미지 키 (클라이언트 압축 업로드, 소비·폐기 후 30일 경과 시 `detail` 자동 정리) |

### 2.1.1 사진 압축 처리 규칙 (Android, Phase 61)
등록·수정 시 첨부한 사진(카메라 촬영·앨범 선택)은 앱에서 아래 순서로 처리한 뒤 WebP 두 장(상세·썸네일)으로 올립니다(`core/media/ImageCompressor.kt`).
1. **크기 먼저 읽기**: 원본을 바로 디코딩하지 않고 `inJustDecodeBounds`로 가로·세로만 읽습니다.
2. **줄여서 디코딩**: 디코딩한 그림의 긴 변이 상세 기준(`1280px`) 이상이 되는 가장 큰 2의 거듭제곱을 `inSampleSize`로 써서 디코딩합니다(`computeSampleSize`). 50MP 이상 사진도 수 MB 수준 메모리로 처리합니다. 원본이 기준보다 작으면 줄이지 않습니다.
3. **방향 반영**: `ExifInterface`로 EXIF 방향(`Orientation`)을 읽어 회전(90°/180°/270°)·좌우 반전을 적용합니다(`exifTransform`). 방향 정보가 없거나 읽지 못하면 그대로 둡니다. 상세·썸네일 모두 회전된 그림에서 만듭니다.
4. **크기·품질 맞추기**: 긴 변을 상세 `1280px`·썸네일 `400px`로 줄인 뒤 WebP 품질 `85`부터 `10`씩 낮춰(최저 `35`) 용량 제한(상세 `500KB`=512,000바이트, 썸네일 `100KB`=102,400바이트, 서버 `photo-upload-url` 검증과 같음) 이하가 되면 사용합니다.
5. **용량 초과 시 크기 축소**: 최저 품질로도 제한을 넘으면 가로·세로를 `0.8`배로 줄여 4단계를 다시 시도합니다(최대 6회). 그래도 넘으면 제한을 넘는 결과를 올리지 않고 `사진 용량이 너무 커서 첨부할 수 없어요. 다른 사진을 선택해 주세요.`를 사진 영역에 보여 줍니다.
6. **선택 순서 (Phase 88)**: 카메라·앨범에서 고를 때마다 번호를 매기고(`PhotoPickSequencer`), 압축이 끝났을 때 번호가 최신일 때만 결과를 씁니다. 두 장을 연달아 고르면 마지막에 고른 사진이 남고, 압축 중에 사진을 지우면(`사진 제거`) 끝나도 되살아나지 않습니다. 품목 수정 시트와 등록 화면 모두 같습니다(등록 화면은 Phase 79 `초기화`·가져오기 때의 번호와 합침).
7. **실행 실패 (Phase 88)**: 카메라·앨범 앱이 없거나 정책으로 막혀 실행 예외(`ActivityNotFoundException` 등)가 나면 앱을 종료하지 않고 `카메라 앱을 열 수 없어요. 앨범에서 사진을 골라 주세요.`/`사진을 고를 수 있는 앱을 열 수 없어요.`를 보여 주며 촬영 임시 파일을 지웁니다. 앱을 처음 시작할 때 `cache/camera_photos`에 하루 넘게 남은 촬영 임시 파일을 지웁니다(`CameraTempFiles.cleanupStale`).
8. **오류 문구**: 사진을 열 수 없으면 `이미지를 읽을 수 없습니다.`, 디코딩할 수 없는 형식이면 `지원하지 않는 이미지 형식입니다.`, 메모리 부족이면 `사진이 너무 커서 처리할 수 없어요. 다른 사진을 선택해 주세요.`를 보여 줍니다. **Phase 108**: 이 문구들과 앱 예외(`UserFacingException`)만 그대로 보여 주고, 그 밖의 시스템 예외(영문 원문·사진 주소가 들어갈 수 있음)는 `이미지를 처리할 수 없습니다.`로 바꿉니다(카메라 준비 실패는 `카메라를 실행할 수 없습니다.`, `PhotoErrorText`). 압축기의 읽기 실패·형식·메모리 부족 오류는 `PhotoProcessingException`(앱 예외)으로 던집니다.
9. **화면 이탈·회전 (Phase 108)**: `등록` 탭의 압축은 화면이 아닌 뷰모델 범위(`MainViewModel.compressDraftPhoto`)에서 돌려, 압축 중 회전·탭 전환으로 화면이 사라져도 결과가 초안에 들어가고 오류 문구도 초안(`photoError`)에 남습니다. 등록 탭·수정 시트 모두 성공·실패·취소 어느 길이든 `압축 중` 표시를 내리고 촬영 임시 파일을 지웁니다(`PhotoPickRun`). 그래서 `등록하기`가 영영 꺼진 채 남지 않습니다. 수정 시트에서 압축 중 회전하면 그 선택은 취소되고(다시 골라야 함), 이미 고른 새 사진은 두 장 합계 400KB 이하일 때 회전 뒤에도 유지합니다(`EditSheetPhotoSaving`, 크면 저장 상태 크기 제한 때문에 새 사진만 빠짐).

### 2.1.2 사진 키 발급·재사용 방지·미사용 정리 (서버, Phase 62)
- **업로드 순서**: 앱은 `photo-upload-url`로 detail·thumb 키를 받고 두 파일을 `PUT /media/upload/{key}`로 올린 뒤 품목 등록·수정에 두 키를 담습니다(`FridgeRepository.uploadItemPhotos`). 서버는 발급한 키를 가구·발급자·만료 시각(300초)과 함께 `media_uploads`에 기록합니다.
- **업로드 허용**: 발급된 키에, 키를 발급받은 사용자만, 만료 전에 올릴 수 있습니다. 품목에 연결되기 전에는 같은 키로 다시 올려도 덮어씁니다(응답을 못 받은 네트워크 재시도·토큰 갱신 뒤 재전송 대비). 품목에 연결된 키는 다시 올릴 수 없어 다른 구성원이 남의 사진을 덮어쓰지 못합니다.
- **한 키 한 품목**: 품목 등록·수정은 같은 가구에 발급되어 업로드까지 끝났고 다른 품목이 쓰지 않는 키만 받고, 같은 트랜잭션에서 품목에 연결합니다. 그래서 한 품목의 삭제·사진 교체가 다른 품목의 사진 파일을 지우지 않습니다. 지금 쓰는 키를 그대로 보내는 수정은 통과합니다(배포 전에 등록된 품목은 마이그레이션이 연결된 키로 기록).
- **정리**: 사진 교체·삭제, 품목 삭제, 보관 장소 일괄 삭제, 소비·폐기 30일 뒤 `detail` 정리 때 이전 키 기록과 파일을 지웁니다. 업로드 뒤 품목 등록이 실패해(다시 `등록하기`를 누르면 새 키를 받음) 쓰이지 않은 키와 파일은 만료 24시간 뒤 주기 정리 작업이 지웁니다. 모두 DB 커밋 뒤 파일을 지웁니다(Phase 56과 같은 순서).
- 오류 코드·규칙 상세: [API 명세 2.5.1절](../02-architecture/04-api-spec.md#251-품목-사진-파일-media).

### 2.2 빠른 재고 액션 및 상세정보 조회·수정 (모바일 UX 최적화)
- **식재료 상세정보 창(모달 바텀시트)**: 리스트 내 식재료 카드를 클릭하면 카테고리·D-Day 상태 배지, 현재 보유 수량(`-`/`+` 스테퍼), 먹고 남긴 양 기록, 보관 장소 전체 경로(브레드크럼) 및 `장소 이동`, 기한 정보(유형·날짜·임박 진행 바), 메모, `정보 수정`, `폐기`·`소비 완료` 액션을 한눈에 확인·조작할 수 있는 상세정보 바텀시트를 제공.
- **품목 정보 수정**: 상세정보 바텀시트에서 `수정` 버튼을 눌러 품목명, 카테고리, 보관 장소, 수량/단위, 유통기한/기한 유형(기한 제거 포함), 메모를 즉시 수정할 수 있음 (`PATCH /households/{household_id}/items/{item_id}`).
  - **유통기한 다른 병 추가 (Phase 132)**: 수정 시트의 기한 입력 아래(묶음 2개 이상이면 잠금 안내 아래)에 `+ 유통기한 다른 병 추가` 버튼(보관 중 품목만, 묶음 50개면 끄고 `묶음은 최대 50개까지예요`). 상세 시트와 같은 묶음 추가 창을 열고(묶음 명세 5절), 성공해도 수정 시트는 열린 채 품목의 새 합계·대표 기한으로 수량·기한 입력칸과 비교 기준을 맞춥니다(다른 입력은 그대로). 새 값을 받기 전과 묶음이 2개 이상인 동안은 `저장`에 수량·기한을 담지 않아 옛 입력값이 새 합계를 덮어쓰지 않습니다. 묶음이 2개 이상이면 수량·기한 칸 대신 `합계 3병 · 대표 기한 ~12/18`과 병마다 수량·기한은 묶음별로 관리한다는 안내를 보여 줍니다.
  - **지난 날짜 확인 (Phase 134)**: 묶음이 1개 이하라 수량·기한을 바꿀 수 있는 수정 시트에서 기한 유형이 `기한 없음`이 아니고 기한을 오늘(KST)보다 이전 날짜로 **바꾸면**, `수정 내용 저장` 전에 `이미 지난 날짜예요` / `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 저장할까요?` / `날짜 고치기`·`그대로 저장` 확인 창을 띄웁니다. 원래부터 지난 날짜였고 바꾸지 않았으면(이름·메모 등만 수정) 묻지 않으며, 묶음이 2개 이상이라 기한이 잠긴 시트도 묻지 않습니다(묶음 창 확인은 묶음 명세 5절). `그대로 저장`은 원래 저장(Phase 92 저장 중 막기)을 그대로 진행하고, 확인 창은 회전해도 유지됩니다.
  - **사진 변경·삭제 (Phase 32)**: 수정 시트 상단 사진 영역에서 현재 사진을 미리 보고, `카메라 촬영`/`앨범에서 선택`으로 교체하거나 `사진 삭제`로 지울 수 있음. 새 사진은 등록 때와 같이 2단계 WebP로 압축해 `photo-upload-url`로 올린 뒤 `저장` 시 PATCH에 `detail_image_key`·`thumb_image_key`를 담아 교체하고(서버가 이전 파일 삭제), 삭제는 `clear_images=true`로 보냄. 사진을 건드리지 않으면 이미지 필드를 보내지 않음. 시트는 저장 즉시 닫히며, 업로드·수정 실패 시 스낵바로 알리고 기존 사진은 그대로 유지.
- **남은 양 프로그레스 바**: 리스트 카드 내 보관 장소/메모 아래에 기준 수량 대비 현재 남은 양(`현재 / 기준 단위 · 퍼센트%`)과 상태별 색상 진행 바(충분 Primary, 절반 이하 임박 배지색, 25% 이하 만료 배지색 — 색상 값은 [UI 디자인 지침 3.2절](../04-guides/05-ui-design-guidelines.md))를 시각화.
- **빠른 수량 조절**: 리스트 카드에서 `-` / `+` 버튼으로 수량을 즉시 조정 (수량이 `0`이 되면 "소비 완료 처리할까요?" 스낵바/팝업 제안).
- **부분 소비 및 남은 양 기록 (상세정보 바텀시트 통합)**:
  - 리스트 카드의 `소비` 버튼 또는 카드 클릭으로 **식재료 상세정보 및 소비 기록 통합 바텀시트**를 열어, 현재 보유 수량 스테퍼 바로 아래 인라인 영역에서 먹은 양과 남은 양을 함께 기록할 수 있음.
  - **빠른 비율 프리셋**: `1/4 먹음 (75% 남음)`, `절반 먹음 (50% 남음)`, `3/4 먹음 (25% 남음)`, `전부 먹음 (소비 완료)` 원터치 선택 지원.
  - **1개 단위 프리셋 (Phase 35)**: 위 비율 프리셋은 **전체 수량** 기준입니다(김 3개에서 `절반 먹음` = 1.5개 먹음). 여러 개 중 하나를 일부만 먹은 경우를 위해, 아래 조건에서 `1{단위} 기준` 프리셋 줄을 전체 기준 줄 위에 추가로 보여줍니다.
    - **표시 조건**: 현재 수량이 `1`보다 크고, 단위가 셀 수 있는 단위일 때. 무게·부피 단위(`g`, `kg`, `mg`, `ml`, `mL`, `l`, `L`, `cc`, `그램`, `킬로그램`, `리터`, `밀리리터`, 대소문자·앞뒤 공백 무시)이면 표시하지 않습니다. 단위가 비어 있으면 `개`로 표시합니다.
    - **프리셋**: `1/4` (먹은 양 0.25), `반` (0.5), `1{단위} 다` (1) — 보조 문구는 기록 후 남는 양(예: `2.5개 남음`). 먹은 양이 현재 수량을 넘는 프리셋은 표시하지 않습니다.
    - 1개 단위 줄이 보일 때는 전체 기준 프리셋 이름을 `전체 1/4`, `전체 절반`, `전체 3/4`, `전부 먹음`으로 바꿔 구분합니다. 조건에 맞지 않으면 기존 이름(`1/4 먹음` 등)을 그대로 씁니다.
    - 예: 김 3개 → `1개 기준`의 `반` 선택 → 먹은 양 0.5, 남은 양 2.5개 → `남은 양 기록`.
    - 서버 API는 그대로입니다(`POST /items/{id}/consume`의 `remaining_quantity`).
  - **기본값 (Phase 33)**: 카드를 열면 먹은 양 `0`, 남은 양은 현재 수량 그대로(100%)이며 프리셋은 선택되어 있지 않음. 프리셋을 누르거나 값을 입력해 먹은 양이 0보다 커져야 `남은 양 기록` 버튼이 활성화됨.
  - **먹은 양 ↔ 남은 양 양방향 연동 입력**: 소수점(`0.5개`, `1.5팩`, `250g` 등)을 포함해 `먹은 양` 또는 `남은 양` 중 편한 쪽을 입력하면 나머지 값이 자동 계산됨.
  - **선택적 소비/보관 메모**: 예) `"반만 쓰고 지퍼백 보관"` 같은 한 줄 메모를 함께 남기면 변경 이력(`activity_logs`)에 기록됨.
  - 부분 소비 시 수량만 차감(`ACTIVE` 유지)되며, 남은 양이 `0`이 되거나 전량 소비 시 `status = CONSUMED`로 전환.
- **묶음(로트) (Phase 36)**: 한 품목 안에 유통기한·개봉일이 다른 수량을 묶음으로 나눠 관리합니다. 품목 수량·유통기한은 묶음의 합계·가장 빠른 기한이며, 묶음 미지정 소비는 개봉분 → 기한 빠른 순으로 차감합니다. 상세: [06-item-lots.md](./06-item-lots.md).
- **폐기 처리**: 상했거나 기한이 지나 버린 품목은 `status = DISCARDED`로 처리하여 소비와 구분.
- **다 먹었어요·폐기 되돌리기 (Phase 154)**: `다 먹었어요`(전부 소비)·`폐기`(확인 창 뒤)·마지막 묶음 소비·폐기가 성공하면 알림 `'우유'를 다 먹음으로 정리했어요` / `'우유'를 버렸어요`에 `되돌리기`·`장보기에 추가`(Phase 72·143 다시 담기와 한 알림으로 통합) 두 버튼을 약 8초 보여 줍니다. `되돌리기`는 처리할 때 잡은 가구로 `POST /households/{id}/items/{item_id}/restore`(알림 하나에 한 번 만든 중복 방지 키)를 보내고 품목 목록을 다시 받습니다 — 성공 `되돌렸어요`, 실패 `되돌리지 못했어요`, 오프라인이면 다른 쓰기와 같이 막음. 서버는 끝낸 지 24시간 안·같은 가구만, 마지막 끝냄 활동의 묶음 사용량으로 묶음·수량·기한을 되살리고 `finished_at`을 비워 월간 통계에서도 뺍니다(앞선 일부 소비·메모는 그대로, API 명세 2.5절).
- **잘못 등록한 품목 삭제 (Phase 154)**: 수정 시트 맨 아래 `잘못 등록했어요 · 삭제` → 확인 창 `이 품목을 지울까요?` / `통계에 남지 않아요.` / `삭제`·`취소` → `DELETE /households/{id}/items/{item_id}`, 기기 목록(Room)에서 지우면 시트가 닫히고 `삭제했어요`(이미 지워진 품목 `404`도 성공으로 보고 지움). 실패하면 시트를 남기고 오류 문구, 오프라인이면 막음. 폐기와 달리 월간 통계에 버린 것으로 잡히지 않습니다.
- **보관 장소 이동**: 예) 냉장실에 있던 고기를 냉동실로 옮길 때 트리 피커(Picker)로 1~2탭 만에 이동.

### 2.2.1 품목 등록 시트 작성 내용 유지 (Phase 27)

> Phase 30부터 등록 화면은 바텀시트가 아닌 `등록` 탭 페이지입니다(2.2.3절). 아래 초안 유지 규칙은 페이지에도 그대로 적용되며, "시트 열림 여부"·"시트 유지" 관련 항목은 더 이상 해당하지 않습니다.

`새 품목 등록` 시트의 입력값(이름·보관 장소·카테고리·수량·단위·기한 유형/날짜·메모·촬영 모드·첨부 사진)과 시트 열림 여부는 화면이 아닌 `MainViewModel`의 초안 상태(`AddItemDraftState`)에 보관합니다.

- **유지 범위**: 앱 프로세스가 살아 있는 동안 유지합니다. 시트를 쓸어내리거나 바깥을 눌러 닫아도, 다른 탭에 다녀와도, 백그라운드 동기화로 보관 장소·카테고리 목록이 갱신되어도 입력이 남습니다. 시트가 열린 채 다른 탭으로 이동했다면 돌아왔을 때 시트가 다시 열립니다. 앱을 완전히 종료하면 초안은 사라집니다(디스크 저장 없음).
- **초기화 시점**: 등록 성공, 시트의 `초기화` 버튼, 로그아웃, 가구 전환 시에만 비웁니다.
- **등록 실패**: 시트를 닫지 않고 입력을 그대로 둔 채 시트 안에 오류 문구를 표시합니다. 요청 중에는 `등록하기` 버튼을 비활성화해 중복 등록을 막습니다. **Phase 108**: `등록 중` 표시는 누른 즉시(저장소 읽기 같은 첫 일시 중단 전에) 켜서 빠른 두 번 누름이 두 품목을 만들지 않게 합니다(`기존 품목에 묶음 추가`도 같음, `DraftSubmitGate`). 가구 정보가 없어 보내지 못하면 표시를 다시 내립니다.
- **목록 갱신 내성**: 동기화 중 보관 장소 목록이 순간적으로 비어도 마지막으로 받은 목록으로 시트를 유지합니다. 초안의 보관 장소·카테고리가 갱신 후 더 이상 존재하지 않을 때만 기본값(현재 선택된 장소 / 첫 카테고리)으로 대체합니다.

### 2.2.3 품목 등록 탭 페이지 (Phase 30)

`새 품목 등록`은 하단 내비게이션의 독립 탭 **`등록`** 페이지입니다(바텀시트 아님).

- **하단 탭 구성 (5개)**: `냉장고` · `장보기` · **`등록`**(가운데, `AddCircle` 아이콘) · `오늘 메뉴` · `전체`.
- **진입**: `등록` 탭을 누르거나, `냉장고` 탭의 `품목 추가` 버튼을 누르면 `등록` 탭으로 이동합니다. `냉장고` 탭에서 특정 보관 장소를 필터로 고른 상태라면 그 장소를 기본 보관 장소로 넘깁니다(사용자가 이미 고른 장소가 있으면 덮어쓰지 않음).
- **페이지 구성**: 상단 제목 `새 품목 등록`과 `초기화`(입력이 있을 때만), 스크롤 본문(AI로 자동 채우기 → 사진 → 품목명 → 보관 장소 → 카테고리 → 수량·단위 → 기한 → 메모), **하단 고정 `등록하기` 버튼**. 키보드가 올라오면 하단 버튼이 키보드 위로 올라옵니다. 닫기(×) 버튼은 없습니다.
- **입력 유지**: 다른 탭에 다녀와도 Phase 27 초안(`AddItemDraftState`)이 그대로 남습니다. 초기화 시점은 등록 성공·`초기화`·로그아웃·가구 전환으로 동일합니다.
- **등록 성공**: 입력을 비우고 스낵바 `'{이름}'을(를) 등록했어요.`를 표시합니다. **Phase 131**: 등록한 품목을 바로 볼 수 있게 `냉장고` 탭으로 이동합니다(`기존 품목에 묶음 추가` 성공도 같음). 단, AI 가져오기 대기열에 다음 품목이 남아 있어 그 품목이 채워졌으면(Phase 28) `등록` 탭에 머물고, 마지막 품목을 등록하면 이동합니다. 이동 요청은 뷰모델의 번호로 남겨 화면이 처리한 뒤 비우므로 회전해도 다시 이동하지 않으며, 등록 중 다른 탭으로 갔으면 그 탭을 그대로 둡니다.
- **등록 실패**: 입력을 유지하고 `등록하기` 버튼 위에 오류 문구를 표시합니다.
- **지난 날짜 확인 (Phase 133)**: `등록하기`나 `기존 품목에 묶음 추가`를 누를 때 기한 유형이 `기한 없음`이 아니고 수량·기한 행(첫 행과 `유통기한이 다른 묶음 추가` 행) 중 오늘(KST)보다 이전 날짜가 있으면, 보내기 전에 확인 창 `이미 지난 날짜예요` / `유통기한 YYYY-MM-DD은(는) 오늘보다 이전이에요. 이대로 등록할까요?`(가장 이른 지난 날짜)를 띄웁니다. `날짜 고치기`는 창만 닫고, `그대로 등록`은 원래 보내기(Phase 108 중복 방지·Phase 131 냉장고 이동 포함)를 그대로 진행합니다. 오늘 날짜는 지난 날짜가 아니며, 창은 회전해도 유지됩니다. 품목 수정 시트·묶음 추가·수정 창의 확인은 Phase 134(2.2절, 묶음 명세 5절).
- **유통기한 달력·점 날짜 입력 (Phase 155)**: 등록 묶음 줄의 날짜 칸 빈 곳이나 달력 버튼(`달력에서 날짜 고르기`)을 누르면 달력 창(`확인`·`취소`, 처음 날짜는 칸 값 또는 오늘 KST)이 열리고, 글자 입력도 그대로 됩니다. 포장지 표기 `2027-01-15`·`2027.01.15`·`2027.1.15`·`2027/1/15`·`27.1.15`(→ 2027년)·`20270115`·`2027. 1. 15.`(끝 점·공백)를 받고, 달력에 없는 날짜(2월 30일 등)는 오류로 표시합니다. 칸에서 벗어나면 `YYYY-MM-DD`로 바꿔 보여 주고 서버에도 그 형식으로 보냅니다. 품목 `수정` 시트 기한 칸·묶음 추가/수정·개봉 창 날짜 칸도 같습니다(같은 달력 창을 장보기 `냉장고에 넣기`와 공용). 지난 날짜 확인(Phase 133·134)은 이 표기에도 그대로 적용됩니다. AI 가져오기는 자체 날짜 해석(Phase 28)을 그대로 씁니다. **Phase 157**: 칸에서 벗어나지 않고 바로 `등록`을 눌러도(한 줄 등록 포함) 보낼 때 언제나 `YYYY-MM-DD`로 바꿔 보냅니다(장보기 `냉장고에 넣기`도). 두 자리 연도(`15.01.27`)를 `20yy`로 읽은 날짜가 오늘(KST)보다 365일 넘게 지났으면(유럽식 일.월.년 오해 방지) 받지 않고 `연도는 네 자리로 적어 주세요 (예: 2027.01.15)`로 안내합니다(네 자리 연도는 그대로).
- **수량 직접 입력 (Phase 155)**: 등록 묶음 줄 수량 숫자(`수량 직접 입력, 지금 1개`)를 누르면 그 자리에 소수 키보드 입력 칸이 열립니다. 검증은 수정 시트 수량 칸(Phase 79)과 같아 0 이하·숫자 아님·99,999,999.99 초과는 오류 문구를 보이고, 완료·칸 벗어남 때 올바른 값만 반영합니다(소수 둘째 자리 반올림, 쉼표 소수 허용). 단위가 `g`·`ml`면 `100`·`500`·`1000`, `kg`·`L`면 `0.5`·`1`·`2` 빠른 칩이 줄 아래에 보이고 누르면 그 값으로 정합니다. `−`·`+` 1씩 버튼은 그대로입니다.
- **월간 리포트 지난 달 보기 (Phase 155)**: 설정 탭 `YYYY-MM 소비 리포트` 카드 위에 `◀ 지난 달`·`다음 달 ▶` 버튼. 지난 달은 `GET /households/{id}/items/stats?month=YYYY-MM`로 받아 보여 주고(불러오는 중 표시, 실패하면 `리포트를 불러오지 못했어요.`·`다시 시도`), 이번 달에서는 `다음 달 ▶`이 꺼지며 24달 전까지만 거슬러 갑니다. 고른 달은 화면 회전에도 남고, 가구를 바꾸면 이번 달로 돌아갑니다. 이번 달은 기존 새로고침 결과를 그대로 씁니다.
- **보관 장소 없음**: 가구에 보관 장소가 하나도 없으면 폼 대신 `보관 장소를 먼저 만들어 주세요` 안내와 `냉장고 탭으로 이동` 버튼을 표시합니다.

### 2.2.2 AI 챗봇 사진 인식 결과(JSON) 붙여넣기 자동 채우기 (Phase 28)

`새 품목 등록` 시트의 `AI로 자동 채우기` 섹션에서 외부 AI 챗봇의 사진 인식 결과를 가져옵니다. 앱은 LLM을 직접 호출하지 않으며 사진도 앱 밖(챗봇)에서만 전달됩니다.

1. **프롬프트 복사**: 앱이 안내 프롬프트를 클립보드에 복사합니다. 프롬프트에는 오늘 날짜, 현재 가구의 카테고리 목록(`code`: 이름), 보관 장소 전체 경로 목록(Phase 88, 예: `주방 냉장고 > 냉장실` — 이름이 같은 장소 구분), 출력 JSON 형식과 규칙(코드 블록·설명 없이 JSON만 출력, 모르는 값은 `null`)이 들어갑니다.
2. **챗봇에 전달**: 사용자가 ChatGPT·Claude·Gemini 등에 프롬프트와 재료 사진·유통기한 사진을 함께 보냅니다.
3. **붙여넣기 → 내용 채우기**: 챗봇의 답을 복사해 앱에 붙여 넣고 `내용 채우기`를 누르면 등록 폼이 채워집니다. 사용자가 확인·수정한 뒤 `등록하기`로 등록합니다(자동 등록하지 않음).

**사진 한 번 찍기 (Phase 131)**: 챗봇 앱에서 사진을 찍고 앱에서 제품 사진을 다시 찍던 이중 작업을 없앴습니다. 섹션 맨 위의 `사진 찍고 AI에 보내기`(카메라, `TakePicture`라 카메라 권한 불필요) 또는 `앨범 사진으로 AI에 보내기`로 한 장을 고르면:

1. 그 사진을 `사진` 칸에서 고른 것과 똑같이 압축(Phase 108, 뷰모델 범위)해 품목 사진으로 넣습니다.
2. 유통기한 글자를 읽기 좋도록 원본 사본을 `cache/ai_share`에 만듭니다(JPEG이고 4MB 이하면 그대로, 아니면 긴 변 2560px·품질 90 JPEG로 다시 만들며 EXIF 방향 반영).
3. `프롬프트 복사`와 같은 프롬프트를 클립보드에 복사하고, 사진(FileProvider 주소, 읽기 권한)과 프롬프트를 담은 `ACTION_SEND`(image/jpeg)를 선택 창으로 띄워 챗봇 앱(ChatGPT·Gemini·Claude 등)에 보냅니다. 안내 `챗봇 앱에서 보낸 뒤 답을 복사해 아래에 붙여 넣으세요. 프롬프트는 클립보드에도 복사했어요.`를 보여 줍니다.
4. 챗봇의 답을 붙여 넣어 `내용 채우기`를 하면 폼은 채워지고 **AI 공유로 찍은 사진은 그대로 유지**됩니다(압축 중이어도 유지). `사진` 칸에서 직접 고른 사진은 예전처럼 가져올 때 지웁니다(다른 품목에 엉뚱한 사진이 남지 않게).
5. 여러 품목이면 대기열 아래 `대기열 품목에도 같은 사진 쓰기`(기본 켬)가 보이며, 켜져 있으면 등록 뒤(또는 건너뛰기 뒤) 다음 품목에 같은 압축 사진을 다시 붙입니다. 사진은 메모리에만 두며 Phase 94 저장 상태에 넣지 않아 프로세스가 종료되면 사진만 빠집니다.

- 촬영을 취소하면 아무것도 바뀌지 않습니다. 카메라·앨범을 열 수 없거나 사진을 받을 앱이 없으면(`ActivityNotFoundException`) 섹션 안에 안내 문구를 보여 주고 `프롬프트 복사`로 직접 보내는 기존 흐름을 쓰면 됩니다.
- 원본 사본은 다시 찍을 때(앞 사본), 대기열이 끝날 때(마지막 품목 등록), `초기화`·로그아웃·가구 전환 때 지우고, 지우지 못한 파일은 앱 시작 때 하루가 지났으면 지웁니다.
- 기존 `프롬프트 복사`·`붙여넣기` 흐름은 그대로입니다.

**JSON 형식** (최대 30개, `{"items": [...]}`·배열·단일 객체 모두 허용)

```json
{"items": [
  {"name": "우유", "category": "DAIRY", "location": "냉장실", "quantity": 1, "unit": "팩",
   "expiry_type": "BEST_BEFORE", "expiry_date": "2026-12-20", "memo": null}
]}
```

- **너그러운 해석**: 앞뒤 설명 문장·코드 펜스(```` ```json ````)가 섞여 있어도 JSON 부분만 추출합니다. `expiryDate`/`expiryType` 같은 camelCase 키와 문자열 숫자(`"2"`)도 허용합니다. 날짜는 `YYYY-MM-DD` 외에 `YYYY.MM.DD`, `YYYY/MM/DD`, `YYYYMMDD`를 정규화하고, 해석할 수 없으면 비웁니다.
- **매칭 규칙**: `category`는 가구 카테고리의 `code` 또는 이름과(대소문자 무시) 일치할 때만 적용하고, `location`은 전체 경로와 먼저 맞추고(구분자 `>` 주변 공백 무시), 아니면 이름이 하나뿐인 장소와 맞춥니다(Phase 88 — 이름이 같은 장소가 여럿이면 첫 장소에 넣지 않음). 일치하지 않으면 기존 기본값을 유지합니다.
- **기한 유형**: `USE_BY`(소비기한)/`BEST_BEFORE`(유통기한)/`NONE`. 유형이 없거나 잘못된 경우 날짜가 있으면 `BEST_BEFORE`, 없으면 `NONE`으로 둡니다.
- **제조일자 구분 (Phase 133)**: 챗봇이 유통기한 대신 제조일자를 읽어 지난 날짜가 대표 기한으로 저장되면 기한이 많이 남은 품목이 `D+839 만료`처럼 `임박`에 뜹니다. 프롬프트 규칙에 ① 제조일자·제조일·생산일·포장일·LOT/로트 번호는 기한이 아니므로 `expiry_date`에 넣지 않음, ② `제조일로부터 N개월까지`·`N년까지` 표시는 제조일자에 더해 계산, ③ 읽은 날짜가 오늘 날짜보다 이전이면 제조일자인지 다시 확인하고 확실하지 않으면 `null`·memo에 `제조일 YYYY-MM-DD`를 넣었습니다(출력 형식은 같음).
- **지난 날짜 보류 (Phase 133)**: 가져온 품목의 기한이 오늘(KST)보다 이전이면 폼에 채우지 않고 유형을 `기한 없음`으로 둡니다(유형만 남기면 화면이 기본 날짜 오늘+7일을 보여 주게 되므로). `기한 관리` 카드 아래에 `AI가 읽은 날짜(YYYY-MM-DD)가 이미 지났어요. 제조일자일 수 있어요.`와 `이 날짜 그대로 쓰기`(받은 유형과 날짜를 그대로 적용)를 보이며, 사용자가 유형이나 날짜를 직접 고르면 숨깁니다. 대기열의 품목도 채울 때마다 같은 규칙을 적용하고, 보류한 날짜·유형은 Phase 94 저장 상태에 함께 넣습니다.
- **여러 품목**: 첫 품목을 폼에 채우고 나머지는 대기열에 둡니다. 등록에 성공하면 다음 품목이 자동으로 채워지고(시트 유지), `이 품목 건너뛰기`로 지금 입력 중인 품목을 등록하지 않고 넘길 수 있습니다(Phase 88: 예전 `다음 품목: X [건너뛰기]`는 X가 아니라 지금 품목을 버려 헷갈렸음 → `지금 입력 중: 이름` 줄 옆에 두고, 다음 품목은 아래 줄에 표시. 가져온 뒤 고친 내용이 있으면 건너뛰기 전에 확인). 대기열은 Phase 27 초안 상태에 함께 보관되어 시트를 닫아도 유지됩니다.
- **오류**: JSON을 찾을 수 없거나 이름이 있는 품목이 하나도 없으면 폼을 바꾸지 않고 시트 안에 오류 문구를 표시합니다.
- **프로세스 종료 뒤 보존 (Phase 94)**: 사진을 찍으러 나간 사이 앱이 종료돼도 붙여 넣은 답변·남은 대기열·폼 입력값(추가 묶음·기본 장소 포함)을 되살립니다(`SavedStateHandle`, JSON). 사진 바이트·제출 중 표시·오류 문구는 저장하지 않으며, 100KB를 넘으면 답변·대기열을 빼고 저장합니다. 입력칸 라벨은 `AI 답변`.

### 2.2.4 자주 등록한 품목 칩 (Phase 144)

- **위치**: 등록 탭 `품목명` 칸 위 가로 칩 줄 `자주 등록한 품목`(최대 8개). 칩이 없으면 줄을 숨깁니다.
- **고르는 기준**: 이 가구에서 최근 90일 등록 기록을 이름(공백·대소문자 무시, NFC)별로 묶어 횟수 많은 순 → 최근 순 → 이름 순. 서버는 끝난 품목을 기기에 남기지 않으므로 기기에 가구별 등록 기록(이름·카테고리·장소·단위·수량·시각, 90일·가구당 300개, `item_registration_history`)을 남깁니다 — 등록 탭 등록 성공, 장보기 `냉장고에 넣기`로 새 품목이 된 항목. 기록에 없는 이름의 사용 중 품목은 마지막 수정 시각에 한 번 등록한 것으로 봅니다(이 기능 전 품목, 같은 이름은 두 번 세지 않음). 로그아웃하면 기록을 지웁니다. **Phase 147**: 지울 때마다 세션 세대를 올리고(같은 잠금 안), 등록 직후 시작한 늦은 기록 쓰기는 시작 때 받은 세대가 바뀌었으면 쓰지 않아 이전 계정 기록이 남지 않습니다.
- **누르면**: 이름·카테고리·장소(아직 있는 장소일 때만)·단위·수량을 가장 최근 등록 값으로 채웁니다. 유통기한·사진·메모는 그대로 둡니다. 등록 중에는 칩을 누를 수 없습니다.

### 2.3 검색 및 필터링
- **검색**: 품목명 및 메모 키워드 검색 (Room 로컬 캐시 기반 즉시 필터링 + 서버 검색).
- **필터**: 보관 장소(하위 포함), 카테고리, 상태(`보관 중` / `소비 완료` / `폐기`), 기한 상태(`만료` / `임박` / `여유` / `기한 없음`).
- **장소 탭 줄 순서 (Phase 131)**: 냉장고 화면 위 가로 탭 줄은 `최상위 장소들 · 임박 N(임박 품목이 있거나 켜져 있을 때) · 전체 N` 순서로 `전체`가 맨 끝입니다. 선택 기본값은 그대로 `전체`이며, 줄이 넘쳐 `전체`가 안 보이면 처음 표시 때 한 번만 애니메이션 없이 끝으로 이동합니다(그 뒤 사용자 스크롤은 건드리지 않음). 필터 시트의 카테고리 `전체` 칩은 바꾸지 않습니다.
- **정렬**: 유통기한 임박순(기본값, 기한 없는 품목은 하단 배치), 최근 등록순, 이름순.
- **품목 수·끝난 품목 목록 상한 (Phase 128, 서버)**: 가구당 `ACTIVE` 품목은 2000개까지입니다. 품목 등록, `냉장고에 넣기`의 새 품목, 다 먹은 품목을 묶음 추가·합치기로 되살리는 경우 모두 세고, 넘으면 `409 ITEM_LIMIT_REACHED`(같은 가구 동시 요청은 `Items` 가구 잠금으로 직렬화). 목록 조회 `status=CONSUMED`·`DISCARDED`는 끝난 시각 최근 500개만 돌려주고, `ACTIVE`(앱이 쓰는 기본 목록)는 상한 없이 전부입니다. Android 앱은 지금 `status=ACTIVE`로만 목록을 받으므로(`FridgeRepository`) 영향이 없습니다.
- **가구 전환 시 초기화 (Phase 53)**: 다른 가구(냉장고)로 바꾸면 보관 장소·카테고리·검색어 필터와 검색창 열림 상태를 처음 상태로 되돌립니다. 이전 가구의 보관 장소 ID가 남아 목록이 비어 보이던 문제를 막습니다.
- **검색 NFC·이름순·필터 정리 (Phase 110)**: 검색은 검색어·이름·메모를 NFC로 맞춘 뒤 대소문자 구분 없이 비교해 macOS·iOS에서 붙여 넣은 분리형 한글 이름도 찾습니다. 이름순은 NFC 이름을 한국어 정렬 규칙(`Collator`)으로 비교하고 같으면 id 순이며, 임박순에서 기한이 같으면 같은 이름 규칙을 씁니다. 선택한 보관 장소·카테고리가 지워지면 선택을 풀고, 가구를 바꾸면 `임박` 필터도 풉니다(알림으로 연 `임박`은 그 가구에서 유지). 목록 카드 이름 옆에 묶음이 2개 이상이면 `묶음 N`, 개봉한 묶음이 있으면 `개봉` 칩을 보여 줍니다. 폐기 확인 창은 품목 id로 지금 목록에서 다시 찾아, 그사이 다른 구성원이 처리했으면 닫습니다. 월별 리포트는 앱을 켜 둔 채 KST 월이 바뀌면 앱 시작·자정 확인 때 다시 불러옵니다.
- **필터 초기화·자정 갱신 (Phase 84)**: 필터 시트의 `초기화`는 보관 장소·카테고리·기한 필터·정렬과 함께 검색어도 지우고 검색창을 닫습니다(빈 목록 안내의 `필터 초기화`와 같음). D-day 기준 날짜(KST)는 화면 복귀(`ON_START`) 때뿐 아니라 화면에 보이는 동안 다음 KST 자정에도 다시 계산하고, 화면이 보이지 않으면(`ON_STOP`) 멈춥니다.

### 2.4 화면 상태·오류 안내 (Phase 53)
- **D-Day 날짜 갱신**: D-Day·임박 개수는 KST 오늘 날짜 기준으로 계산하며, 앱을 켜 둔 채 자정(KST)을 넘긴 뒤 화면에 돌아오면(`ON_START`) 새 날짜로 다시 계산합니다(`KstToday` → `FridgeRepository.observeActiveItems(today)`). 품목 등록·수정·장보기 `냉장고에 넣기`의 `+N일` 빠른 입력도 기기 시간대가 아니라 KST 오늘을 기준으로 합니다.
- **품목 동작 오류 문구**: 수량 변경·소비·폐기·장소 이동·초대 코드 생성이 실패하면 서버 오류 메시지 → 연결 문제 안내 → 기본 문구(`수량 변경에 실패했습니다.` 등) 순으로 보여 줍니다. OkHttp 영문 문구나 `HTTP 409` 같은 Retrofit 문구는 보여 주지 않습니다(`NetworkErrorMessages.userMessage`).
- **동작 성공 후 이력 새로고침**: 소비·폐기·수량 변경·이동이 성공한 뒤 변경 이력 새로고침이 실패해도 동작 실패로 안내하지 않습니다.
- **늦은 새로고침 응답 (Phase 69)**: 품목·보관 장소 목록은 가구별 변경 번호를 둡니다. 서버가 성공한 변경(등록·수정·수량 변경·이동·소비·폐기·묶음 변경, 보관 장소 추가·수정·삭제, 카테고리 삭제)은 Room 반영과 함께 번호를 올리고, 목록 새로고침은 요청을 보내기 전 번호를 읽어 두었다가 응답이 왔을 때 번호가 그대로일 때만 Room을 통째로 바꿉니다. 그 사이 변경이 있었으면 늦은 응답은 버리고 한 번 더 받으며, 그래도 겹치면 캐시를 그대로 두고 다음 새로고침에 맡깁니다. 유통기한 알림 워커도 같은 동기화를 씁니다.
- **카테고리 목록도 같은 방식 (Phase 84)**: 카테고리 목록도 가구별 변경 번호를 둡니다. 카테고리 추가·수정은 서버 응답을 Room에 바로 넣고 번호를 올리며, 삭제도 번호를 올립니다. 그래서 새로고침 중에 늦게 도착한 예전 카테고리 목록이 방금 만든 카테고리를 지우지 않고, 한 번 더 받아 봅니다. 내보내진 가구의 저장된 카테고리·품목·보관 장소·장보기는 지웁니다([인증·가구 명세 2.1](./01-auth-and-household.md)).
- **기본 유통기한 날짜·동기화 실패 문구 (Phase 72)**: `등록` 탭의 기본 유통기한 날짜(오늘 + 7일)도 기기 시간대가 아니라 KST 오늘 기준입니다. 동기화 안내 띠는 시간 초과·연결 문제·서버 오류가 아닌 예외에도 예외 원문 대신 `동기화에 실패해 오프라인 캐시를 표시 중입니다.`를 보여 줍니다. **Phase 101**: 동기화·AI 메뉴 추천 실패를 진단 기록에 남길 때도 앱 예외만 원문을 싣고, 그 밖은 예외 종류와 호스트·IP를 `<host>`로 가린 원문만 싣습니다(Phase 89 진단 요약 규칙, `DiagnosticSummaries.exceptionHint`).
- **가구 전환 뒤 늦은 결과 (Phase 72)**: 가구 A에서 시작한 소비·폐기·수량 변경·묶음 작업의 `다시 담기` 안내, 월별 통계, 변경 이력은 결과가 도착했을 때 A가 아직 현재 가구일 때만 반영합니다. 품목 등록·묶음 추가 중 B로 전환하면 B의 등록 입력은 지우지 않습니다.
- **등록 기본 기한·수정 시트·수량 버튼 (Phase 79)**: `등록` 탭 초안은 사용자가 고른 기한 날짜만 기억하고, 고르지 않았으면 화면에 보이거나 등록할 때마다 KST 오늘 + 7일로 다시 계산합니다(초안을 며칠 열어 두어도 지난 날짜로 저장되지 않음). `초기화` 중에 압축이 끝난 사진은 초안에 넣지 않습니다. 품목 수정 시트는 최신 목록에서 품목을 id로 다시 찾고, 열 때의 값과 비교해 **바꾼 필드만** `PATCH`로 보냅니다(다른 가족이 그사이 바꾼 수량을 메모 수정으로 되돌리지 않음, 기한·메모·사진 지우기는 사용자가 지웠을 때만). 열어 둔 사이 묶음이 2개 이상이 되면 수량·기한 칸을 숨깁니다. 수량 칸은 잘못된 값이면 이유를 칸 아래에 보여 주고 `1,5`처럼 쉼표 소수를 받습니다. 수량 −/+ 는 같은 품목끼리 차례로 처리하며 실행 시점의 최신 수량에 더해 빠르게 연달아 눌러도 누른 만큼 반영됩니다. 앱의 수량 반올림은 서버와 같은 소수 둘째 자리 HALF_EVEN이며, `NaN`·`Infinity`·지수 표기 입력은 받지 않습니다.
- **성공 후 동기화 실패 (Phase 69)**: 보관 장소 추가·수정은 서버 응답을 Room에 먼저 넣고, 보관 장소 추가·수정·삭제와 카테고리 삭제 뒤의 목록·이력 새로고침은 실패해도 기록만 남기고 동작은 성공으로 안내합니다(다음 새로고침에 맞춰짐).
- **화면 회전·수정 저장·마지막 수량·접근성 (Phase 92)**: 선택한 탭, 열린 품목 상세·수정 시트(품목 id)와 수정 시트 입력값은 `rememberSaveable`로 저장해 화면 회전이나 카메라 앱에 다녀오는 사이 앱이 종료되어도 유지합니다(새 사진 바이트는 저장하지 않음, 복원 직후 목록이 비어 있는 동안은 시트를 닫지 않음). 수정 시트의 `수정 내용 저장`은 결과를 기다리는 동안 `저장하는 중...`으로 바뀌고 연타를 무시하며, 성공했을 때만 시트를 닫고 실패하면 입력을 그대로 둔 채 오류 문구를 시트 안과 스낵바에 보여 줍니다. 상세 시트 `−`로 수량이 0 이하가 되면 `모두 먹음으로 처리할까요?` 확인 창을 띄운 뒤 소비 완료로 처리합니다(연타로 화면 값보다 먼저 0이 되면 확인 없이 처리하지 않고 `남은 수량이 바뀌었어요. 다시 확인한 뒤 눌러 주세요.`). 상세 시트 `−`/`+`는 터치 영역 48dp·버튼 역할·`이름 1 줄이기/늘리기` 이름을 갖고, 검색·먹은 양·남은 양·소비 메모 입력칸에도 이름을 붙였습니다. 검색어 앞뒤 공백은 무시하고, 서버가 형식이 어긋난 기한 날짜를 보내면 목록 전체가 실패하지 않고 기한 없음으로 봅니다.
- **끝난 품목 캐시 정리 (Phase 102)**: 소비·폐기·묶음 변경 응답의 품목 상태가 `ACTIVE`가 아니면(`CONSUMED`·`DISCARDED`) 기기 품목 표(Room `items`)에 저장하지 않고 그 행을 지웁니다(`ItemCachePolicy`). 끝난 품목이 로그아웃할 때까지 기기에 쌓이지 않습니다. 부분 소비처럼 `ACTIVE`로 남은 응답은 그대로 저장합니다.
- **복원된 시트 대상이 끝내 없을 때 (Phase 98)**: 프로세스 종료 중 다른 가족이 지운 품목처럼 복원한 상세·수정 시트 대상이 한 번도 목록에 나타나지 않으면, 지금 가구의 목록을 로컬 DB에서 한 번 읽은 뒤에도 없을 때 숨은 시트 상태를 지웁니다. 읽기 전(복원 직후 빈 목록)에는 기다립니다. 장보기 편집 시트도 같습니다(`RestoredSheetTarget`, 뷰모델 `activeItemsSnapshot`·`shoppingItemsSnapshot`).
- **약한 네트워크 쓰기 (Phase 138)**: 품목 등록·`기존 품목에 묶음 추가`·`유통기한 다른 병 추가`·묶음 일부 개봉·보관 장소 추가는 제출마다 만든 중복 방지 키(`Idempotency-Key`, Phase 137)를 보내고, 같은 내용으로 다시 시도하면 같은 키를 씁니다(시간 초과 뒤 다시 눌러도 두 번 생기지 않음, 내용을 고치면 새 키). 등록 탭 키는 초안에 두고 등록 성공(다음 대기열 품목 포함)·`초기화`·가구 전환 때 비우며, 같은 사진으로 다시 시도하면 첫 시도에 올린 사진 키를 그대로 씁니다. 앞선 요청이 아직 처리 중이면(`409 IDEMPOTENCY_IN_PROGRESS`) `앞선 요청을 처리하고 있어요. 잠시 후 다시 시도해 주세요.` 기기가 오프라인이면 상단 띠 `오프라인 — 변경 사항이 저장되지 않아요`를 보이고 등록·수정·수량·소비·폐기·이동·묶음·장소·카테고리 쓰기는 보내지 않고 바로 `네트워크 연결을 확인한 뒤 다시 시도해 주세요.` 서버 문구 없는 `5xx`(프록시 502·503·504)는 `서버에 일시적인 문제가 있어요. 잠시 후 다시 시도해 주세요.`, 생성 요청의 `504`는 `저장됐을 수 있어요. 목록을 확인한 뒤 다시 시도해 주세요.` 상세 시트의 소비·폐기·이동은 품목별로 하나만 진행하고(진행 중 버튼 비활성), 수량 `−`/`+`는 막지 않고 수량 자리에 진행 표시만 보입니다. 수량·소비·폐기·이동과 카테고리·장소 삭제가 연결 오류(끊김·시간 초과)로 실패하면 스낵바 `다시 시도`로 같은 동작을 다시 보냅니다(수량은 차이, 소비는 남은 양·양, 삭제는 `404`를 성공으로 보므로 안전). 카테고리·장소 삭제가 `404`(이미 지워짐)면 성공으로 보고 목록을 다시 받습니다.
- **다시 시도·중복 방지 키 보완 (Phase 139)**: 수량 `−`/`+`(차이 `quantity_delta`)와 먹은 양(`amount`) 소비는 시간 초과 뒤 실제로 저장됐으면 다시 보낼 때 한 번 더 적용되므로 연결 오류에도 `다시 시도`를 주지 않고, 품목 목록을 다시 받은 뒤 `… 목록을 새로 받았어요. 수량을 확인해 주세요.`를 보여 줍니다(목록도 못 받으면 `연결이 돌아오면 수량을 확인해 주세요.`). 남은 양·다 먹음 소비, 폐기, 이동, 카테고리·장소 삭제는 그대로 `다시 시도`. 중복 방지 키는 만든 뒤 10분 안의 같은 내용 다시 시도에만 쓰고(등록 탭 키 포함), `유통기한 다른 병 추가`·일부 개봉·보관 장소 추가 창을 성공 없이 닫거나 새로고침으로 목록을 받으면(그 전에 실패로 끝난 키만) 버립니다 — 나중에 같은 내용을 일부러 다시 만들면 새로 만들어집니다. 생성 응답에 `Idempotent-Replayed: true`가 있으면 예전 응답을 기기에 넣지 않고 목록을 다시 받습니다(못 받으면 응답을 넣음). 사진 올리기는 호출 전체 시간 제한이 120초입니다(그 밖의 요청은 45초).
- **앱 종료 뒤 복원 (Phase 140)**: `등록`을 누른 채 다른 앱으로 가 앱이 종료되면 되살린 초안의 등록 버튼 위에 `직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요.`를 보여 주고, 등록 중복 방지 키(만든 지 10분 안)도 되살려 같은 내용으로 다시 등록하면 서버가 처음 응답을 돌려줍니다. 사진이 있던 초안은 사진이 빠졌다고(`앱이 다시 시작돼 사진이 빠졌어요. 다시 넣어 주세요.`) 알리고, 챗봇에 보낸 AI 공유 사본은 파일이 남아 있으면 다시 맡아 나중에 지웁니다. 카테고리·보관 장소·장보기 추가 창이 결과를 기다리던 중 종료됐으면 `직전 저장이 끝났는지 확인한 뒤 다시 저장하세요.`. 품목 수정 시트는 비교 기준값을 회전·복원에도 그대로 두고(다른 가족이 바꾼 칸을 되돌리지 않음), 저장 중 표시·결과는 뷰모델 저장 추적(`item-update:<id>`)으로 회전 뒤에도 저장 버튼을 막고 성공하면 닫습니다. 냉장고 이름 수정 창 입력, 폐기 확인, 보관 장소 삭제 두 번째 확인, AI 가져오기 건너뛰기 확인도 회전에 유지됩니다.

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-18 | Phase 157 — 등록 한 줄도 보낼 때 `YYYY-MM-DD`(점 날짜 422 방지)·장보기 넣기도 ISO, 두 자리 연도가 1년 넘게 지난 날짜면 거절·네 자리 연도 안내 | `android/app/src/main/java/com/fridge/manager/domain/item/ExpiryDateText.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase157Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt` |
| 2026-12-18 | Phase 155 — 유통기한 날짜 칸 달력 창(등록 묶음 줄·수정 시트·묶음 창, 장보기와 공용)·포장지 표기(`2027.1.15`·`27.1.15`·`20270115`·`/`) 입력과 `YYYY-MM-DD` 정리, 등록 묶음 수량 숫자 눌러 직접 입력(수정 시트와 같은 검증)·`g`·`ml`·`kg`·`L` 빠른 칩, 월간 리포트 `◀ 지난 달 · 다음 달 ▶`(`?month=`, 24달 전까지·미래 막음) | `android/app/src/main/java/com/fridge/manager/domain/item/ExpiryDateText.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase155Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ExpiryDatePickerDialog.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/MonthlyReportCard.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt` |
| 2026-12-18 | Phase 154 — 다 먹었어요·폐기 뒤 `되돌리기`(약 8초, 처리한 가구 고정, 서버 restore 24시간 안)·`장보기에 추가` 한 알림, 폐기 알림 문구 `'우유'를 버렸어요`, 수정 시트 `잘못 등록했어요 · 삭제`(확인 창, 서버 삭제·기기 목록 제거) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase154Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/UndoSnackbar.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `server/src/routes/items/restore.rs` |
| 2026-12-18 | Phase 144 — 등록 탭 `자주 등록한 품목` 칩(최근 90일 횟수 → 최근 순, 최대 8개, 이름·카테고리·장소·단위·수량 채움, 유통기한·사진 유지), 가구별 기기 등록 기록(로그아웃 때 지움), 오늘 메뉴 `이 메뉴로 요리했어요`의 다 씀·일부 씀은 기존 소비·수량 차이 경로 사용(2.2.4절, AI 메뉴 4.4절) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase144Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/ItemRegistrationHistory.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-16 | Phase 140 — 등록 중 종료 시 직전 등록 확인 안내·중복 방지 키 복원, 추가 창 직전 저장 확인 안내, 수정 시트 기준값 보존·저장 추적(`item-update:<id>`), AI 공유 사본 정리·사진 빠짐 안내, 작은 화면 상태 `rememberSaveable` | `android/app/src/main/java/com/fridge/manager/ui/main/Phase140Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/SaveResultEffect.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 139 — 수량 차이·`amount` 소비 연결 오류는 `다시 시도` 대신 목록 다시 받기·수량 확인 안내, 중복 방지 키 10분 유효·창 닫기·목록 받기 때 버림, 재생 응답(`Idempotent-Replayed`)은 목록 다시 받기, 사진 올리기 시간 제한 120초 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase139Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/network/CallTimeoutTag.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt` |
| 2026-12-15 | Phase 138 — 생성 요청 중복 방지 키(같은 제출은 같은 키, 등록 다시 시도는 올린 사진 키 재사용, `409 IDEMPOTENCY_IN_PROGRESS` 안내), 오프라인 상단 띠·쓰기 바로 안내, `5xx`·생성 `504` 문구, 소비·폐기·이동 진행 중 막기·수량 진행 표시, 연결 오류 `다시 시도`, 카테고리·장소 삭제 `404` 성공 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt` |
| 2026-12-15 | Phase 134 — 품목 수정 시트(묶음 1개 이하)에서 기한을 오늘(KST) 이전으로 바꾸면 저장 전 `이미 지난 날짜예요` 확인(`날짜 고치기`·`그대로 저장`, 바꾸지 않은 지난 날짜는 묻지 않음), Phase 133 보류 문구 갱신 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase134Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt` |
| 2026-12-15 | Phase 133 — AI 프롬프트 제조일자·생산일·포장일·로트 번호 구분 규칙(`제조일로부터 N개월` 계산, 지난 날짜면 다시 확인·불확실하면 `null`), AI 가져오기에서 오늘(KST)보다 이전 기한은 채우지 않고 안내·`이 날짜 그대로 쓰기`, `등록하기`·`기존 품목에 묶음 추가` 전 지난 날짜 확인 창(추가 묶음 행 포함) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase133Policies.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/AiItemImport.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt` |
| 2026-12-15 | Phase 132 — 품목 수정 시트에 `유통기한 다른 병 추가`(상세 시트와 같은 묶음 추가 창, 성공 뒤 시트 유지·새 합계·대표 기한으로 입력과 비교 기준 맞춤, 그동안·묶음 2개 이상이면 수량·기한 안 보냄), 잠긴 품목 합계·대표 기한·묶음별 관리 안내 | `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase132Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 131 — 등록·묶음 추가 성공 뒤 `냉장고` 탭으로 이동(AI 대기열의 다음 품목이 채워지면 머묾), 장소 탭 줄 `전체`를 `임박` 뒤 맨 끝으로(처음 표시 때 안 보이면 끝으로 이동), `AI로 자동 채우기`의 `사진 찍고 AI에 보내기`·`앨범 사진으로 AI에 보내기`(한 장으로 품목 사진 + 챗봇 공유, 답을 채워도 사진 유지, `대기열 품목에도 같은 사진 쓰기`) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase131Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/media/AiShareFiles.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 128 — 서버 상한: 보관 장소 가구당 200개·깊이 5단계(생성·상위 변경·삭제 `move`, 상한 전 데이터는 더 깊어질 때만 거절), 경로·트리 계산 반복문, 카테고리 가구당 100개(기본 포함), `ACTIVE` 품목 가구당 2000개, 끝난 상태 목록 최근 500개 | `server/src/routes/locations.rs`, `server/src/services/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/services/household_lock.rs` |
| 2026-12-15 | Phase 117 — 품목 묶음: 묶음별 진행 중 표시로 같은 묶음의 남은 양 기록·개봉·수정·폐기 반복 요청을 막고, 개봉·수정·폐기·추가 창은 성공했을 때만 닫고 실패 문구는 창 안에(저장 중 회전 뒤에도 같음), 묶음 창·입력·소비 카드 입력 회전 유지(묶음 id로 찾고 사라지면 닫기), 남은 양 소수 2자리 반올림 값으로 검사·전송·문구, 묶음 수량 `422`(`INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`)와 묶음 추가 `404`에도 품목 다시 받기, 묶음 날짜 1900-01-01~9999-12-31 범위 안내, 묶음 행 버튼 역할·펼침 상태·메모 합치기 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase117Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ItemLots.kt` |
| 2026-12-15 | Phase 116 — 카테고리·보관 장소 추가·수정 창의 저장 진행 중 표시와 결과를 뷰모델에 둬 저장 중 회전 뒤에도 저장 버튼을 막고 결과로 복원된 창을 닫거나 문구 표시(중복 생성 방지). 품목 수정 시트의 새 사진은 저장 상태 대신 캐시 파일(`cache/edit_sheet_photos`, 저장 상태에는 키만)에 두어 약 1MB 한도를 넘지 않게 함(파일이 없으면 새 사진만 빠짐, 바꾸거나 닫으면 지움, 하루 지난 파일은 앱 시작 때 정리) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase116Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/media/EditSheetPhotoFiles.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-15 | Phase 114 — 카테고리·보관 장소 추가·수정 창은 서버가 받아들였을 때만 닫고 실패 문구는 창 안에(입력 유지·저장 중 버튼 막기), 이름 상한 카테고리 50·장소 100 코드 포인트(서버와 같음), 시트 안 창·장소 삭제 방식 재선택·편집 입력 회전 유지(id 저장·사라지면 닫기), 행별 버튼 설명에 항목 이름·카테고리 색상 견본 라디오 역할 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase114Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 110 — 재고 검색 NFC 비교, 이름순 한국어 `Collator`(NFC·같으면 id, 임박순 같은 기한도 같은 규칙), 월이 바뀌면 월별 리포트 다시 불러오기, 지워진 장소·카테고리 선택 해제·가구 전환 시 `임박` 해제, 폐기 확인 창 id로 다시 찾기, 목록 키·검색 닫기·헤더 버튼 48dp·묶음 펼치기 버튼 역할, 목록 카드 `묶음 N`·`개봉` 칩 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase110Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ItemLotSection.kt` |
| 2026-12-15 | Phase 108 — 등록 탭 사진 압축을 뷰모델 범위에서 실행(압축 중 회전·탭 전환에도 `등록하기`가 꺼진 채 남지 않음, 모든 길에서 압축 중 표시 해제·임시 파일 삭제), `등록 중`을 첫 일시 중단 전에 켜 두 번 누름 방지(묶음 추가 포함), 사진 오류는 앱 문구만 원문·그 밖은 `이미지를 처리할 수 없습니다.`, 수정 시트 새 사진을 회전에도 유지(합계 400KB 이하) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase108Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemPhotoPicker.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/media/ImageCompressor.kt` |
| 2026-12-15 | Phase 102 — 소비·폐기 등 응답 상태가 `ACTIVE`가 아니면 기기 품목 행 삭제(끝난 품목 캐시 누적 방지) | `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Daos.kt`, `android/app/src/main/java/com/fridge/manager/domain/shopping/Phase102Policies.kt` |
| 2026-12-15 | Phase 101 — 카테고리 관리 시트 위·아래 버튼을 순서 바꾸기 진행 중 비활성, 동기화·AI 메뉴 추천 실패 진단 `hint`는 앱 예외만 원문·그 밖은 예외 종류와 호스트·IP 가린 원문 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase101Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/CategoryManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/core/network/DiagnosticInterceptor.kt`, `android/app/src/main/java/com/fridge/manager/core/diagnostics/LaunchConnectionDiagnostics.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 98 — 복원된 품목 상세·수정 시트와 장보기 편집 대상이 끝내 목록에 없으면 첫 목록 읽기 뒤 지움(읽은 가구 번호와 함께 두는 목록 스냅숏) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase98Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt` |
| 2026-12-15 | Phase 94 — 등록 초안(AI 가져오기 답변·대기열·입력값, 사진 제외)을 `SavedStateHandle`에 JSON으로 보존(100KB 상한), 가져오기 입력칸 라벨 `AI 답변` | `android/app/src/main/java/com/fridge/manager/ui/main/Phase94Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt` |
| 2026-12-15 | Phase 92 — 탭·상세·수정 시트와 수정 입력값 `rememberSaveable` 보존, 수정 저장 중 표시·성공했을 때만 닫기·실패 시 입력 유지, 상세 `−`로 0 이하면 `모두 먹음으로 처리할까요?` 확인, 상세 `−`/`+` 48dp·이름, 이름 없는 입력칸 이름 부여, 검색어 공백 제거, 기한 날짜 해석 실패는 기한 없음, 쓰지 않는 `FreshItemCard` 삭제 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase92Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/domain/usecase/CalculateDDayUseCase.kt` |
| 2026-12-15 | Phase 88 — 장소·카테고리 위·아래 이동(형제 목록 0부터 다시 매김·바뀐 것만 전송·연타 막음·끝나면 다시 받음), 새 장소 `sort_order` 미전송, 장소 아이콘 `기본(유형 따라)`·바뀐 경우만 전송·`""`로 지움, 삭제 안내 문구(소비·폐기 기록 보존)·`409` 때 다시 선택·마지막 장소 삭제 막음, 사진 선택 번호(늦은 결과·지운 뒤 결과 버림), 카메라·앨범 실행 실패 안내·하루 지난 촬영 임시 파일 정리, AI 가져오기 `이 품목 건너뛰기`·전체 경로 장소 매칭 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase88Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/StorageLocationManagementSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/media/PhotoPickSequencer.kt`, `android/app/src/main/java/com/fridge/manager/core/media/CameraTempFiles.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemPhotoPicker.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/AiItemImport.kt` |
| 2026-12-15 | Phase 86: 새 장소 정렬 순서 기본값, `cascade` 삭제 소비·폐기 기록 보존, 마지막 장소 `409 LAST_LOCATION` | `server/src/routes/locations.rs` |
| 2026-12-15 | Phase 84 — 카테고리 목록 가구별 변경 번호(추가·수정은 Room에 바로 반영, 늦은 목록 응답이 새 카테고리를 지우지 않음), 내보내진 가구 저장 데이터 삭제, 필터 `초기화`가 검색어도 지움, 화면에 보이는 동안 KST 자정에 D-day 재계산 | `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/database/Daos.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/domain/usecase/KstToday.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 83: 카테고리 확인 공유 잠금(삭제 경합 방지), 월별 통계 오래된 달 `500` 수정 | `server/src/services/categories.rs`, `server/src/services/household_lock.rs`, `server/src/routes/items.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/menu_recommendations.rs` |
| 2026-12-15 | Phase 72 — 기본 유통기한 날짜 KST 기준, 동기화 실패 문구에서 예외 원문 제거, 가구 전환 뒤 이전 가구 결과(다시 담기 안내·통계·이력·등록 초안 초기화) 반영 안 함 | `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 69 — 가구별 변경 번호로 늦은 품목·보관 장소 목록 응답이 방금 한 변경을 덮어쓰지 않게 함, 보관 장소·카테고리 변경 후 동기화 실패를 성공으로 처리 | `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/HouseholdSyncGuard.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/ExpiryCheckWorker.kt` |
| 2026-11-21 | Android 전량 소비(`consumeItem`) 호출 시 Retrofit `@Body` null 전달 오류 수정 및 소비·폐기 완료 스낵바 피드백 추가 | `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-11-21 | 식재료 카드 클릭 시 상세정보 모달 바텀시트(`FoodItemDetailSheetContent`) 표시 명세 및 Android UI 구현 반영 | `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `docs/04-guides/05-ui-design-guidelines.md` |
| 2026-11-21 | `재고·장소 관리` 품목 카드(`FreshItemCard`)에 기준 수량 대비 남은 양 프로그레스 바 및 퍼센트 표시 구현 | `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `docs/04-guides/05-ui-design-guidelines.md` |
| 2026-11-21 | 품목 속성에 2단계 WebP 사진(`detail_image_key`, `thumb_image_key`) 및 클라이언트 압축·TTL 정리 정책 추가 | `docs/03-features/02-storage-and-inventory.md` |
| 2026-11-21 | 부분 소비 및 남은 양 기록(빠른 비율 프리셋, 먹은 양↔남은 양 양방향 입력, 소비/보관 메모) 기능 명세 추가 | `docs/03-features/02-storage-and-inventory.md` |
| 2026-11-21 | 상세정보 바텀시트와 소비·남은 양 기록 UI를 단일 통합 바텀시트로 통합 반영 | `docs/03-features/02-storage-and-inventory.md` |
| 2026-11-30 | 앱 내 가구(냉장고) 이름·닉네임 수정, 가구별 커스텀 카테고리(`household_categories`) CRUD·이관 삭제, 품목 상세 정보 수정 및 보관 장소 통합 설정(유형/아이콘/이동/정렬/삭제 전략) 명세 추가 | `docs/03-features/02-storage-and-inventory.md` |
| 2026-12-09 | 품목 등록 시트 작성 내용 유지 정책 추가(`Phase 27`) — 초안 상태를 `MainViewModel`에 보관, 등록 성공·초기화·로그아웃·가구 전환 시에만 비움, 등록 실패 시 입력 유지, 목록 갱신 시 시트 유지 | `docs/03-features/02-storage-and-inventory.md`, `android/` |
| 2026-12-09 | AI 챗봇 사진 인식 결과(JSON) 붙여넣기 자동 채우기 추가(`Phase 28`) — 안내 프롬프트 복사, JSON 형식·너그러운 해석·카테고리/보관 장소 매칭·여러 품목 대기열 규칙 | `docs/03-features/02-storage-and-inventory.md`, `android/` |
| 2026-12-09 | 품목 등록을 바텀시트에서 하단 `등록` 탭 페이지로 전환(`Phase 30`) — 5개 탭 구성, `품목 추가` 버튼의 탭 이동, 하단 고정 CTA, 등록 성공 후 연속 등록·스낵바, 보관 장소 없음 안내 | `docs/03-features/02-storage-and-inventory.md`, `android/` |
| 2026-12-09 | 품목 수정 시 사진 변경·삭제 추가(`Phase 32`) — 수정 시트 사진 영역, 업로드 후 `detail_image_key`·`thumb_image_key` 교체 / `clear_images` 삭제. 남은 양 진행 바 색상을 디자인 지침 참조로 변경(`Phase 31`) | `docs/03-features/02-storage-and-inventory.md`, `android/` |
| 2026-12-09 | 먹고 남긴 양 기록 기본값을 50%에서 100% 남음(프리셋 미선택)으로 변경, 먹은 양 입력 전 기록 버튼 비활성(`Phase 33`) | `docs/03-features/02-storage-and-inventory.md`, `android/` |
| 2026-12-10 | 여러 개 중 1개를 일부만 먹은 경우를 위한 `1{단위} 기준` 프리셋(`1/4`·`반`·`1{단위} 다`) 추가, 표시 조건(수량 > 1, 셀 수 있는 단위)과 전체 기준 프리셋 이름 구분(`Phase 35`) | `docs/03-features/02-storage-and-inventory.md`, `android/.../ui/screens/InventoryScreen.kt`, `android/.../domain/item/ConsumePresets.kt` |
| 2026-12-14 | 화면 상태·오류 처리 정리(`Phase 53`) — 가구 전환 시 필터 초기화, 자정(KST) 이후 화면 복귀 시 D-Day 재계산, `+N일` 빠른 입력 KST 기준, 품목 동작 오류 문구 통일, 소비 성공 후 이력 새로고침 실패 분리 | `docs/03-features/02-storage-and-inventory.md`, `android/.../ui/screens/InventoryScreen.kt`, `android/.../domain/usecase/KstToday.kt`, `android/.../ui/main/MainViewModel.kt`, `android/.../core/network/NetworkErrorMessages.kt` |
| 2026-12-14 | 동시 변경 안전성(`Phase 60`) — 보관 장소 삭제·순환 검사·카테고리 이름 중복을 가구 단위 잠금·장소 행 잠금으로 직렬화, 변경 없는 `PATCH`는 활동 기록 제외 | `server/src/services/household_lock.rs`, `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/shopping_items.rs` |
| 2026-12-14 | 사진 압축 처리 규칙 추가(`Phase 61`) — 크기만 먼저 읽고 `inSampleSize`로 줄여 디코딩, EXIF 방향(회전·반전) 반영, 최저 품질로도 용량을 넘으면 크기를 `0.8`배씩 줄여 다시 압축·끝내 넘으면 첨부 거절 | `docs/03-features/02-storage-and-inventory.md`, `android/.../core/media/ImageCompressor.kt` |
| 2026-12-14 | 잠금 순서 통일(`Phase 63`) — 품목 수정은 장소를 먼저 잠금, 카테고리 삭제는 가구 잠금 뒤 장보기 → 품목 순, 전역 잠금 순서 문서화 | `server/src/services/household_lock.rs`, `server/src/routes/items.rs`, `server/src/routes/categories.rs` |
| 2026-12-14 | 사진 키 발급·재사용 방지·미사용 정리(`Phase 62`, 서버) — 발급된 키만·발급자만·만료 전 업로드, 연결 전 재업로드 허용·연결 후 거부, 한 키 한 품목, 미사용 키 만료 24시간 뒤 정리. 앱 흐름 변경 없음 | `docs/03-features/02-storage-and-inventory.md`, `server/src/routes/media.rs`, `server/src/routes/items.rs`, `server/src/services/media.rs` |
| 2026-12-14 | 보관 장소 연쇄 삭제는 품목 행을 먼저 잠근 뒤 사진 키 기록을 정리(Phase 62·63 병합 보완, 품목 수정·삭제·사진 정리와 교착 방지) | `server/src/routes/locations.rs`, `server/src/services/household_lock.rs` |
| 2026-12-15 | Phase 78: 소비·폐기된 품목은 다시 소비·폐기·묶음 변경 불가(`409 ITEM_NOT_ACTIVE`), 기한 없음(`NONE`) 품목은 묶음 없는 등록·`PATCH`로도 기한 입력 불가(`422`), 수량은 소수 둘째 자리로 반올림한 값으로 저장·비교. 앱은 이 `409`·`404`를 받으면 오류 문구를 보여 주고 품목 목록을 다시 받음. 끝난 품목에 묶음 추가·`냉장고에 넣기` 합치기로 다시 `ACTIVE`가 되면 지난달 통계에서 빠지는 문제는 보류(로드맵 Phase 78) | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/tests/item_lots.rs` |
| 2026-12-15 | Phase 79: 등록 기본 기한을 표시·등록 시점 KST 기준으로 계산, 수정 시트는 최신 품목 기준·바꾼 필드만 전송, 수량 −/+ 품목별 차례 처리, 수량 반올림 `BigDecimal`(HALF_EVEN)·유한한 수만 허용, 수정 시트 수량 오류 표시·쉼표 소수, `초기화` 뒤 압축 사진 버림 | `android/app/src/main/java/com/fridge/manager/ui/main/AddItemDraftState.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/ItemEditRequest.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/domain/item/ConsumePresets.kt` |
| 2026-12-15 | Phase 80: 보관 장소 기본 삭제(`restrict`)는 진행 중 품목만 막고 소비·폐기 기록은 상위(없으면 다른) 장소로 옮긴 뒤 삭제, 장소 아이콘 지우기(`null`·`""`), `ETC`를 지운 가구에서 카테고리 없는 등록은 첫 카테고리 | `server/src/routes/locations.rs`, `server/src/services/categories.rs`, `server/tests/inventory_locations_items.rs` |
| 2026-12-18 | Phase 143: 용어 통일 — 다 먹는 동작은 `다 먹었어요`(상세 시트·수량 0 확인 창), 확인 창 `다 먹음으로 처리할까요?`, 알림 `다 먹음으로 정리했어요.`·`'우유'를 다 먹음으로 정리했어요`, 부분 기록 `일부 먹음`, 끝난 품목 상태 `다 먹음`, 등록 탭 `유통기한 다른 병 추가`, 재고 칩 `임박·만료 N`(`소비기한`·통계 라벨은 그대로). 등록 탭 AI 가져오기는 챗봇 공유 뒤 돌아오면 클립보드를 확인해 `AI 답을 찾았어요 · 우유 외 2개 [채우기]` 카드, 아니면 붙여넣기 영역을 펼치고 `AI 답을 복사한 뒤 여기를 누르세요` | `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/AiItemImportSection.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase143Policies.kt` |
| 2026-12-18 | Phase 147 — 자주 등록한 품목 기록: 로그아웃(모두 지우기)마다 세션 세대를 올리고 늦은 쓰기는 세대가 바뀌었으면 버림(2.2.4절) | `android/app/src/main/java/com/fridge/manager/core/datastore/ItemRegistrationHistory.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase147Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
