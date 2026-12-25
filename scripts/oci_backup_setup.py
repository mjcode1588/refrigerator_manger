#!/usr/bin/env python3
"""OCI Object Storage 백업 버킷·쓰기 전용 PAR·수명 주기 규칙 자동 설정 (Phase 40).

Phase 238: 버킷의 객체 버전 관리를 켜고(덮어써도 이전 버전이 남음), 이전 버전은
`--previous-version-days`(기본 30)일 뒤 지우는 규칙을 함께 넣는다.

VM 에서 ampere-watcher 이미지(python + oci SDK) 안에서 실행합니다. 워크플로
`.github/workflows/setup-oci-backup.yml` 이 다음처럼 호출합니다:

  docker compose -f server/compose.prod.yml run --rm -T --no-deps \
    -v "$APP_DIR/scripts:/setup:ro" -v "$PAR_DIR:/out" \
    --entrypoint python ampere-watcher /setup/oci_backup_setup.py [--no-par]

인증: ampere-watcher 의 /config/config.toml [oci] (api_key 또는 instance_principal).
api_key 의 fingerprint 는 config 값 대신 개인 키에서 다시 계산합니다
(config 의 fingerprint 형식 오류와 무관하게 동작, config 파일은 읽기만 함).

출력: /out/oci_backup_par_url (권한 600, 소유자 HOST_UID:HOST_GID). PAR 토큰은 출력하지 않습니다.
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import os
import sys
import tomllib

BUCKET = os.environ.get("OCI_BACKUP_BUCKET", "fridge-db-backups")
PAR_NAME = "fridge-db-backup-writer"
PREFIX = "db/"


def log(msg: str) -> None:
    print(f"[oci-backup-setup] {msg}", flush=True)


def fingerprint_from_pem(pem: bytes, passphrase: bytes | None = None) -> str:
    """OCI API 키 지문 = 공개 키 DER(SubjectPublicKeyInfo) 의 MD5, 콜론 구분 소문자 hex."""
    from cryptography.hazmat.primitives import serialization

    key = serialization.load_pem_private_key(pem, password=passphrase)
    der = key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
    )
    digest = hashlib.md5(der).hexdigest()
    return ":".join(digest[i : i + 2] for i in range(0, len(digest), 2))


def par_full_url(region: str, access_uri: str, full_path: str | None = None) -> str:
    if full_path:
        return full_path
    return f"https://objectstorage.{region}.oraclecloud.com{access_uri}"


def build_clients(cfg_path: str):
    import oci

    with open(cfg_path, "rb") as f:
        o = tomllib.load(f).get("oci", {})
    if o.get("auth") == "instance_principal":
        signer = oci.auth.signers.InstancePrincipalsSecurityTokenSigner()
        region = o.get("region") or signer.region
        return oci.object_storage.ObjectStorageClient({"region": region}, signer=signer), signer.tenancy_id, region
    key_file = o["key_file"]
    with open(key_file, "rb") as f:
        pem = f.read()
    passphrase = o.get("pass_phrase")
    fp = fingerprint_from_pem(pem, passphrase.encode() if passphrase else None)
    if fp != str(o.get("fingerprint", "")).strip().lower():
        log("config.toml 의 fingerprint 대신 개인 키에서 계산한 값을 사용합니다.")
    cfg = {
        "user": o["user"],
        "tenancy": o["tenancy"],
        "region": o["region"],
        "key_file": key_file,
        "fingerprint": fp,
    }
    if passphrase:
        cfg["pass_phrase"] = passphrase
    oci.config.validate_config(cfg)
    return oci.object_storage.ObjectStorageClient(cfg), cfg["tenancy"], cfg["region"]


def _versioning_warning(e) -> None:
    log(
        f"경고: 버킷 {BUCKET} 의 객체 버전 관리를 켜지 못했습니다 (HTTP {e.status} {e.code}). "
        "쓰기 전용 PAR 을 가진 쪽이 같은 이름으로 올리면 이전 백업이 덮어써집니다. "
        "콘솔에서 버킷의 Object Versioning 을 Enabled 로 바꾸거나 권한을 확인한 뒤 다시 실행하세요. "
        "백업 업로드는 영향 없음."
    )


def ensure_bucket(client, namespace: str, compartment_id: str) -> bool:
    """버킷을 확인하거나 만든다. 반환값: 객체 버전 관리가 켜져 있는지.

    Phase 238: 쓰기 전용 PAR(AnyObjectWrite)은 이름을 아는 객체를 덮어쓸 수 있다. 버전 관리를 켜 두면
    덮어써도 이전 내용이 "이전 버전"으로 남는다(PAR 로는 이전 버전을 읽거나 지울 수 없음).
    새 버킷은 켠 채로 만들고, 이미 있는 버킷은 꺼져 있을 때만 update_bucket 으로 켠다(여러 번 실행해도 같음).
    """
    import oci

    try:
        b = client.get_bucket(namespace, BUCKET).data
    except oci.exceptions.ServiceError as e:
        if e.status != 404:
            raise
        client.create_bucket(
            namespace,
            oci.object_storage.models.CreateBucketDetails(
                name=BUCKET,
                compartment_id=compartment_id,
                public_access_type="NoPublicAccess",
                storage_tier="Standard",
                versioning="Enabled",
            ),
        )
        log(f"버킷 {BUCKET} 생성 (Private, Standard, 버전 관리 켬)")
        return True
    if getattr(b, "public_access_type", "NoPublicAccess") != "NoPublicAccess":
        raise SystemExit(f"버킷 {BUCKET} 이 공개 상태입니다. 콘솔에서 Private 으로 바꾼 뒤 다시 실행하세요.")
    log(f"버킷 {BUCKET} 이미 있음 (Private)")
    if getattr(b, "versioning", None) == "Enabled":
        log("객체 버전 관리: 이미 켜져 있음")
        return True
    try:
        client.update_bucket(
            namespace, BUCKET, oci.object_storage.models.UpdateBucketDetails(versioning="Enabled")
        )
    except oci.exceptions.ServiceError as e:
        _versioning_warning(e)
        return False
    log("객체 버전 관리: 켬 (덮어써도 이전 버전이 남음)")
    return True


LIFECYCLE_RULE_NAME = "delete-old-db-backups"
# Phase 210: 사진 묶음(media/)은 바뀐 날마다 전체가 올라가므로 따로 지운다. VM 은 쓰기 전용이라 지울 수 없다.
# backup_media.sh 는 사진이 그대로여도 7일마다 다시 올리므로 30일 안에 최신 묶음이 항상 남는다.
MEDIA_PREFIX = "media/"
MEDIA_LIFECYCLE_RULE_NAME = "delete-old-media-backups"
MEDIA_RETENTION_DAYS = 30
# Phase 238: 버전 관리를 켜면 덮어쓰거나 위 규칙으로 지운 객체가 "이전 버전"으로 남는다.
# 이전 버전을 N일 뒤 지우는 규칙이 없으면 저장 공간이 계속 늘어난다(무료 20GB).
PREVIOUS_VERSIONS_RULE_NAME = "delete-previous-backup-versions"
PREVIOUS_VERSION_DAYS = 30


def merge_lifecycle_rules(existing: list, rule) -> list:
    """Phase 103: 기존 규칙은 그대로 두고 같은 이름(LIFECYCLE_RULE_NAME) 규칙만 교체(없으면 끝에 추가)."""
    merged, replaced = [], False
    for item in existing or []:
        if getattr(item, "name", None) == rule.name:
            if not replaced:
                merged.append(rule)
                replaced = True
            continue
        merged.append(item)
    if not replaced:
        merged.append(rule)
    return merged


def _lifecycle_permission_warning(e) -> None:
    log(
        f"경고: 수명 주기 규칙 설정 실패 (HTTP {e.status} {e.code}). 테넌시 루트 구획에 정책 "
        "'Allow service objectstorage-<리전 식별자> to manage object-family in tenancy' 가 필요합니다. "
        "백업 업로드는 영향 없음 — 정책 추가 후 워크플로를 다시 실행하세요."
    )


def ensure_lifecycle(
    client,
    namespace: str,
    days: int,
    previous_version_days: int = PREVIOUS_VERSION_DAYS,
    versioning_enabled: bool = True,
) -> bool:
    import oci

    m = oci.object_storage.models
    rule = m.ObjectLifecycleRule(
        name=LIFECYCLE_RULE_NAME,
        action="DELETE",
        time_amount=days,
        time_unit="DAYS",
        is_enabled=True,
        object_name_filter=m.ObjectNameFilter(inclusion_prefixes=[PREFIX]),
    )
    # Phase 103: put_object_lifecycle_policy 는 버킷의 규칙 전체를 바꾸므로 기존 정책을 먼저 읽어 합친다.
    #            정책이 없으면 404. 그 밖의 읽기 실패에서는 다른 규칙을 지우지 않도록 쓰지 않는다.
    try:
        current = client.get_object_lifecycle_policy(namespace, BUCKET).data
        existing = list(getattr(current, "items", None) or [])
    except oci.exceptions.ServiceError as e:
        if e.status != 404:
            _lifecycle_permission_warning(e)
            return False
        existing = []
    media_rule = m.ObjectLifecycleRule(
        name=MEDIA_LIFECYCLE_RULE_NAME,
        action="DELETE",
        time_amount=MEDIA_RETENTION_DAYS,
        time_unit="DAYS",
        is_enabled=True,
        object_name_filter=m.ObjectNameFilter(inclusion_prefixes=[MEDIA_PREFIX]),
    )
    items = merge_lifecycle_rules(merge_lifecycle_rules(existing, rule), media_rule)
    ours = 2
    if versioning_enabled:
        # Phase 238: 이전(현재가 아닌) 버전은 이전 버전이 된 날부터 N일 뒤 지운다. db/·media/ 둘 다.
        #            위의 현재 버전 규칙 2개는 그대로 둔다(target 기본값 "objects").
        #            버전 관리를 켜지 못한 버킷에는 넣지 않는다(이전 버전이 없고, 정책 저장이 거절될 수 있음).
        previous_rule = m.ObjectLifecycleRule(
            name=PREVIOUS_VERSIONS_RULE_NAME,
            target="previous-object-versions",
            action="DELETE",
            time_amount=previous_version_days,
            time_unit="DAYS",
            is_enabled=True,
            object_name_filter=m.ObjectNameFilter(inclusion_prefixes=[PREFIX, MEDIA_PREFIX]),
        )
        items = merge_lifecycle_rules(items, previous_rule)
        ours = 3
    try:
        client.put_object_lifecycle_policy(
            namespace, BUCKET, m.PutObjectLifecyclePolicyDetails(items=items)
        )
        kept = len(items) - ours
        log(f"수명 주기 규칙: {PREFIX} {days}일 지나면 삭제" + (f" (다른 규칙 {kept}개 유지)" if kept else ""))
        if versioning_enabled:
            log(f"수명 주기 규칙: {PREFIX}·{MEDIA_PREFIX} 이전 버전은 {previous_version_days}일 지나면 삭제")
        return True
    except oci.exceptions.ServiceError as e:
        _lifecycle_permission_warning(e)
        return False


def create_par(client, namespace: str, region: str, days_valid: int) -> tuple[str, dt.datetime, str]:
    import oci

    expires = dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=days_valid)
    par = client.create_preauthenticated_request(
        namespace,
        BUCKET,
        oci.object_storage.models.CreatePreauthenticatedRequestDetails(
            name=PAR_NAME,
            access_type="AnyObjectWrite",
            time_expires=expires,
        ),
    ).data
    return par_full_url(region, par.access_uri, getattr(par, "full_path", None)), expires, par.id


def delete_old_pars(client, namespace: str, keep_id: str) -> None:
    for p in client.list_preauthenticated_requests(namespace, BUCKET).data:
        if p.name == PAR_NAME and p.id != keep_id:
            client.delete_preauthenticated_request(namespace, BUCKET, p.id)
            log(f"이전 PAR 삭제 (만료 {p.time_expires:%Y-%m-%d})")


def write_par_file(path: str, url: str) -> None:
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(url + "\n")
    os.chmod(path, 0o600)
    uid, gid = os.environ.get("HOST_UID"), os.environ.get("HOST_GID")
    if uid and gid:
        os.chown(path, int(uid), int(gid))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", default="/config/config.toml")
    ap.add_argument("--out", default="/out/oci_backup_par_url")
    ap.add_argument("--no-par", action="store_true", help="버킷·규칙만 점검, PAR 은 새로 만들지 않음")
    ap.add_argument("--retention-days", type=int, default=int(os.environ.get("RETENTION_DAYS", "90")))
    ap.add_argument("--par-days", type=int, default=int(os.environ.get("PAR_DAYS", "365")))
    # Phase 238: 덮어쓰였거나 수명 주기로 지워진 객체의 이전 버전을 며칠 뒤 지울지
    ap.add_argument(
        "--previous-version-days",
        type=int,
        default=int(os.environ.get("PREVIOUS_VERSION_DAYS", str(PREVIOUS_VERSION_DAYS))),
    )
    a = ap.parse_args(argv)
    if a.previous_version_days < 1:
        ap.error("--previous-version-days 는 1 이상이어야 합니다")

    client, tenancy, region = build_clients(a.config)
    namespace = client.get_namespace().data
    log(f"리전 {region}, 네임스페이스 확인")
    versioning_enabled = ensure_bucket(client, namespace, tenancy)
    lifecycle_ok = ensure_lifecycle(
        client, namespace, a.retention_days, a.previous_version_days, versioning_enabled
    )
    if versioning_enabled and not lifecycle_ok:
        # Phase 238: 버전 관리는 켜졌는데 이전 버전을 지우는 규칙이 없으면 저장 공간이 계속 늘어난다
        log("경고: 버전 관리는 켜져 있지만 이전 버전 삭제 규칙을 넣지 못했습니다. 위 경고를 해결한 뒤 다시 실행하세요.")
    if a.no_par:
        log("--no-par: 기존 PAR 파일 유지")
        return 0
    url, expires, new_id = create_par(client, namespace, region, a.par_days)
    write_par_file(a.out, url)
    delete_old_pars(client, namespace, new_id)
    log(f"쓰기 전용 PAR 발급·저장 완료 (만료 {expires:%Y-%m-%d} UTC — 만료 전 워크플로를 force_new_par 로 재실행)")
    print(f"PAR_EXPIRES={expires:%Y-%m-%d}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
