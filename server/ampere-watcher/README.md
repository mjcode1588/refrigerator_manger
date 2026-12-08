# ampere-watcher

Oracle Cloud에서 Ampere(`VM.Standard.A1.Flex`) 자리가 나면 메일/텔레그램/디스코드/ntfy로 알려주는 감시기.
`server/compose.prod.yml` 의 `ampere-watcher` 서비스로 API 서버와 함께 뜬다.

- `mode = "notify"`: 용량 리포트 API로 자리가 있는지 확인하고 알림만 보냄
- `mode = "launch"`: 인스턴스 생성을 직접 시도하고, 성공하면 알림

설정 파일이 없으면 아무것도 하지 않고 대기하므로 API 서버 배포에는 영향이 없다.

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
