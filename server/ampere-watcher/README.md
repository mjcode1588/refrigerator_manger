# ampere-watcher

Oracle Cloud에서 Ampere(`VM.Standard.A1.Flex`) 자리가 나면 메일/텔레그램/디스코드/ntfy로 알려주는 감시기.
`server/compose.prod.yml` 의 `ampere-watcher` 서비스로 API 서버와 함께 뜬다.

- `mode = "notify"`: 용량 리포트 API로 자리가 있는지 확인하고 알림만 보냄
- `mode = "launch"`: 인스턴스 생성을 직접 시도하고, 성공하면 알림

설정 파일이 없으면 아무것도 하지 않고 대기하므로 API 서버 배포에는 영향이 없다.
OCI SDK 는 감시를 실제로 시작할 때(`notify`/`launch`)만 불러오므로, 설정이 없거나 `mode = "off"` 이면
SDK 를 메모리에 올리지 않는다 (Phase 106).

## VM 에서 설정하기 (최초 1회)

```bash
cd ~/refrigerator_manger/server/ampere-watcher
cp config.example.toml config/config.toml
nano config/config.toml          # [oci] 값과 알림 채널 채우기
nano config/oci_api_key.pem      # OCI API 개인 키 붙여넣기
chmod 600 config/*
```

OCI API 키: 콘솔 우측 상단 프로필 > **내 프로필** > **API 키** > **API 키 추가** 에서 개인 키를 내려받고,
"구성 파일 미리보기"의 `user` / `fingerprint` / `tenancy` / `region` 을 `config.toml` 의 `[oci]` 에 옮긴다.

`config/` 안의 파일은 git 에 올라가지 않고, 배포(`git reset --hard`) 때도 지워지지 않는다.

## 확인 및 적용

```bash
cd ~/refrigerator_manger
C="docker compose -f server/compose.prod.yml"
$C run --rm ampere-watcher --test-notify   # 알림이 오는지 확인
$C run --rm ampere-watcher --once          # OCI 연결 확인 (한 번만 조회)
$C restart ampere-watcher                  # 설정 반영
$C logs -f ampere-watcher                  # 로그 보기
```

## 참고

- notify 모드의 용량 리포트는 리전 전체 기준이라, 무료(Always Free) 계정은 "AVAILABLE"로 나와도
  실제 생성 시 `Out of host capacity` 가 날 수 있다. 무료 계정이면 launch 모드가 더 확실하다.
- launch 모드는 `display_name` 과 같은 이름의 인스턴스가 이미 있으면 생성하지 않는다.
- 주기를 너무 짧게 잡으면 429(요청 제한)가 난다. 60초 정도를 권장한다.
- `oci` SDK 는 `requirements.txt` 에 정확한 버전(`oci==2.194.0`)으로 고정한다. 배포 때마다 VM 에서 이미지를 다시
  빌드하므로, 새 SDK 릴리스가 빌드를 깨지 않게 하기 위함이다. 버전을 올릴 때는 `scripts/tests` 를 새 버전으로
  돌려 보고 `.github/workflows/pr-check.yml` 의 설치 버전도 같이 바꾼다(`scripts/tests/test_ampere_watcher.py` 가 확인).
- 배포 중 감시기 빌드가 실패해도 API 배포는 계속된다(`::warning::` 만 남김). 이전 감시기 이미지가 있으면 그대로
  쓰고, 없으면(첫 배포) 그 배포에서는 감시기를 띄우지 않는다. 다음 배포나 VM 에서 `$C build ampere-watcher && $C up -d ampere-watcher`
  로 다시 올린다.
- 메모리 부족 시 api·postgres 보다 먼저 정리되도록 `oom_score_adj: 500` 이 걸려 있다(Phase 106). 정리되면
  `restart: unless-stopped` 로 다시 뜬다.

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-15 | **Phase 106** — OCI SDK 를 감시 시작 때만 불러오기(설정 없음·`mode = "off"` 에서는 불러오지 않음), `oci==2.194.0` 고정, 배포 시 감시기 빌드 실패는 경고만(이전 이미지 유지), `oom_score_adj: 500`, 단위 테스트 추가 | `server/ampere-watcher/watcher.py`, `server/ampere-watcher/requirements.txt`, `server/compose.prod.yml`, `.github/workflows/deploy-server.yml`, `scripts/tests/test_ampere_watcher.py` |
