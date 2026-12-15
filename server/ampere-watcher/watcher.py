"""OCI Ampere(A1) 용량 감시기 (compose.prod.yml 의 ampere-watcher 서비스).

mode = "notify" : 용량 리포트 API로 자리가 났는지 확인하고 알림만 보냄
mode = "launch" : 인스턴스 생성을 직접 시도하고, 성공하면 알림 (가장 확실함)

설정은 /config/config.toml (호스트의 server/ampere-watcher/config/) 에서 읽는다.
설정이 없거나 할 일이 끝나면 종료하지 않고 대기한다(restart 정책에 의한 재시작 루프 방지).
OCI SDK(`oci`)는 감시를 실제로 시작할 때(notify/launch)만 불러온다 — 설정이 없거나 꺼져 있으면
SDK 를 메모리에 올리지 않는다 (Phase 106).

    python watcher.py                # 계속 감시
    python watcher.py --once         # 한 번만 확인
    python watcher.py --test-notify  # 알림 설정 테스트
"""

from __future__ import annotations

import argparse
import json
import logging
import smtplib
import sys
import time
import tomllib
import urllib.parse
import urllib.request
from email.message import EmailMessage
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:  # 형식 표기 전용 — 실행 시에는 불러오지 않음
    import oci

log = logging.getLogger("watcher")


# ---------------------------------------------------------------- 알림


def _post_json(url: str, payload: dict) -> None:
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json", "User-Agent": "oci-ampere-watcher"},
    )
    urllib.request.urlopen(req, timeout=20).read()


def send_email(cfg: dict, subject: str, body: str) -> None:
    msg = EmailMessage()
    msg["Subject"] = subject
    msg["From"] = cfg["username"]
    msg["To"] = cfg.get("to") or cfg["username"]
    msg.set_content(body)
    with smtplib.SMTP(cfg.get("host", "smtp.gmail.com"), cfg.get("port", 587), timeout=30) as s:
        s.starttls()
        s.login(cfg["username"], cfg["password"])
        s.send_message(msg)


def send_telegram(cfg: dict, subject: str, body: str) -> None:
    _post_json(
        f"https://api.telegram.org/bot{cfg['bot_token']}/sendMessage",
        {"chat_id": cfg["chat_id"], "text": f"{subject}\n\n{body}"},
    )


def send_discord(cfg: dict, subject: str, body: str) -> None:
    _post_json(cfg["webhook_url"], {"content": f"**{subject}**\n{body}"})


def send_ntfy(cfg: dict, subject: str, body: str) -> None:
    req = urllib.request.Request(
        f"{cfg.get('server', 'https://ntfy.sh').rstrip('/')}/{cfg['topic']}",
        data=body.encode("utf-8"),
        headers={"Title": urllib.parse.quote(subject), "Priority": "high"},
    )
    urllib.request.urlopen(req, timeout=20).read()


SENDERS = {
    "email": send_email,
    "telegram": send_telegram,
    "discord": send_discord,
    "ntfy": send_ntfy,
}


def notify(config: dict, subject: str, body: str) -> bool:
    """활성화된 모든 채널로 발송. 하나라도 성공하면 True."""
    ok = False
    for name, sender in SENDERS.items():
        cfg = config.get("notify", {}).get(name, {})
        if not cfg.get("enabled"):
            continue
        try:
            sender(cfg, subject, body)
            log.info("알림 발송 완료: %s", name)
            ok = True
        except Exception as e:  # 한 채널 실패가 다른 채널을 막지 않게
            log.error("알림 발송 실패 (%s): %s", name, e)
    if not ok:
        log.warning("발송에 성공한 알림 채널이 없습니다. config.toml 의 [notify.*] 를 확인하세요.")
    return ok


# ---------------------------------------------------------------- OCI


def _oci():
    """OCI SDK 를 필요한 시점에 불러온다 (Phase 106: 모듈 import 시 불러오지 않음)."""
    import oci

    return oci


def oci_clients(o: dict):
    """(tenancy, region, ComputeClient, IdentityClient)"""
    oci = _oci()
    no_retry = oci.retry.NoneRetryStrategy()
    if o.get("auth", "api_key") == "instance_principal":
        signer = oci.auth.signers.InstancePrincipalsSecurityTokenSigner()
        cfg = {"region": o.get("region") or signer.region}
        return (
            signer.tenancy_id,
            cfg["region"],
            oci.core.ComputeClient(cfg, signer=signer, retry_strategy=no_retry),
            oci.identity.IdentityClient(cfg, signer=signer),
        )
    cfg = {k: o[k] for k in ("user", "fingerprint", "tenancy", "region", "key_file")}
    oci.config.validate_config(cfg)
    return (
        cfg["tenancy"],
        cfg["region"],
        oci.core.ComputeClient(cfg, retry_strategy=no_retry),
        oci.identity.IdentityClient(cfg),
    )


class Watcher:
    def __init__(self, config: dict):
        self.config = config
        self.tenancy, self.region, self.compute, self.identity = oci_clients(config["oci"])

        i = config.get("instance", {})
        self.shape = i.get("shape", "VM.Standard.A1.Flex")
        self.ocpus = float(i.get("ocpus", 4))
        self.memory = float(i.get("memory_gb", 24))
        self.ads = i.get("availability_domains") or [
            ad.name for ad in self.identity.list_availability_domains(self.tenancy).data
        ]

        lc = config.get("launch", {})
        self.compartment = lc.get("compartment_id") or self.tenancy
        self.display_name = lc.get("display_name", "ampere-vm")
        self.image_id = lc.get("image_id") or None
        log.info(
            "리전=%s  shape=%s (%g OCPU / %g GB)  AD=%s",
            self.region,
            self.shape,
            self.ocpus,
            self.memory,
            ", ".join(self.ads),
        )

    def available_ads(self) -> list[str]:
        """용량 리포트 기준으로 자리가 있는 AD 목록."""
        m = _oci().core.models
        found = []
        for ad in self.ads:
            report = self.compute.create_compute_capacity_report(
                m.CreateComputeCapacityReportDetails(
                    compartment_id=self.tenancy,  # 용량 리포트는 루트 컴파트먼트 필수
                    availability_domain=ad,
                    shape_availabilities=[
                        m.CreateCapacityReportShapeAvailabilityDetails(
                            instance_shape=self.shape,
                            instance_shape_config=m.CapacityReportInstanceShapeConfig(
                                ocpus=self.ocpus, memory_in_gbs=self.memory
                            ),
                        )
                    ],
                )
            ).data
            for sa in report.shape_availabilities:
                log.info("[%s] %s", ad, sa.availability_status)
                if sa.availability_status == "AVAILABLE":
                    found.append(ad)
        return found

    def existing_instance(self) -> oci.core.models.Instance | None:
        """같은 이름의 살아있는 인스턴스 (중복 생성 방지)."""
        for inst in self.compute.list_instances(
            self.compartment, display_name=self.display_name
        ).data:
            if inst.lifecycle_state not in ("TERMINATED", "TERMINATING"):
                return inst
        return None

    def latest_image_id(self) -> str:
        """image_id 미지정 시 shape 과 호환되는 최신 Ubuntu 이미지."""
        images = self.compute.list_images(
            self.compartment,
            operating_system="Canonical Ubuntu",
            shape=self.shape,
            sort_by="TIMECREATED",
            sort_order="DESC",
        ).data
        images = [i for i in images if "Minimal" not in i.display_name] or images
        if not images:
            raise ValueError("호환되는 Ubuntu 이미지가 없습니다. [launch] image_id 를 지정하세요.")
        log.info("이미지 자동 선택: %s", images[0].display_name)
        return images[0].id

    def try_launch(self) -> oci.core.models.Instance | None:
        """각 AD에 생성 시도. 성공하면 Instance, 자리가 없으면 None."""
        m = _oci().core.models
        lc = self.config["launch"]
        if not self.image_id:
            self.image_id = self.latest_image_id()
        for ad in self.ads:
            details = m.LaunchInstanceDetails(
                availability_domain=ad,
                compartment_id=self.compartment,
                display_name=self.display_name,
                shape=self.shape,
                shape_config=m.LaunchInstanceShapeConfigDetails(
                    ocpus=self.ocpus, memory_in_gbs=self.memory
                ),
                source_details=m.InstanceSourceViaImageDetails(
                    image_id=self.image_id, boot_volume_size_in_gbs=lc.get("boot_volume_gb", 50)
                ),
                create_vnic_details=m.CreateVnicDetails(
                    subnet_id=lc["subnet_id"], assign_public_ip=lc.get("assign_public_ip", True)
                ),
                metadata={"ssh_authorized_keys": lc["ssh_public_key"].strip()},
            )
            try:
                inst = self.compute.launch_instance(details).data
                log.info("[%s] 생성 성공! %s", ad, inst.id)
                return inst
            except _oci().exceptions.ServiceError as e:
                if e.status == 500 and "capacity" in (e.message or "").lower():
                    log.info("[%s] 자리 없음 (Out of host capacity)", ad)
                elif e.status == 429:
                    log.info("[%s] 요청 제한(429) - 다음 주기에 재시도", ad)
                else:
                    raise
        return None


def is_transient(e: Exception) -> bool:
    oci = _oci()
    if isinstance(e, oci.exceptions.ServiceError):
        return e.status == 429 or e.status >= 500
    return isinstance(e, oci.exceptions.RequestException | OSError)


def run(config: dict, once: bool) -> str:
    """감시 루프. 더 할 일이 없어지면 그 사유를 반환한다."""
    mode = config.get("mode", "off")
    if mode not in ("notify", "launch"):
        return 'mode 가 "notify" 또는 "launch" 가 아니라서 감시하지 않습니다.'
    interval = max(30, int(config.get("interval_seconds", 60)))
    renotify = int(config.get("renotify_minutes", 30)) * 60
    w = Watcher(config)
    spec = f"{w.shape} ({w.ocpus:g} OCPU / {w.memory:g} GB)"
    last_notified = 0.0  # 마지막 '자리 있음' 알림 시각. 0 이면 현재 자리 없음 상태

    log.info("감시 시작: mode=%s, 주기=%d초", mode, interval)
    while True:
        try:
            if mode == "launch":
                if inst := w.existing_instance():
                    return f"'{inst.display_name}' 인스턴스가 이미 있음 ({inst.lifecycle_state})"
                if inst := w.try_launch():
                    notify(
                        config,
                        "[OCI] Ampere 인스턴스 생성 성공!",
                        f"리전: {w.region}\nAD: {inst.availability_domain}\n사양: {spec}\n"
                        f"이름: {inst.display_name}\nOCID: {inst.id}\n\n"
                        "콘솔에서 프로비저닝 상태와 공인 IP를 확인하세요.",
                    )
                    return "인스턴스 생성 완료."
            else:
                ads = w.available_ads()
                if not ads:
                    last_notified = 0.0
                elif time.time() - last_notified >= renotify and notify(
                    config,
                    "[OCI] Ampere 자리 났습니다!",
                    f"리전: {w.region}\nAD: {', '.join(ads)}\n사양: {spec}\n\n"
                    "지금 바로 콘솔에서 생성하세요:\n"
                    f"https://cloud.oracle.com/compute/instances/create?region={w.region}",
                ):
                    last_notified = time.time()
        except Exception as e:
            if not is_transient(e):
                notify(config, "[OCI] Ampere 감시기가 오류로 멈췄습니다", str(e))
                return f"복구 불가능한 오류: {e}"
            log.warning("일시적 오류 - 다음 주기에 재시도: %s", e)
        if once:
            return "1회 확인 완료."
        time.sleep(interval)


def main() -> int:
    ap = argparse.ArgumentParser(description="OCI Ampere 용량 감시기")
    ap.add_argument("-c", "--config", default="/config/config.toml")
    ap.add_argument("--once", action="store_true", help="한 번만 확인하고 종료")
    ap.add_argument("--test-notify", action="store_true", help="테스트 알림 발송 후 종료")
    ap.add_argument("--stay-alive", action="store_true", help="할 일이 끝나도 종료하지 않고 대기")
    args = ap.parse_args()

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
        datefmt="%Y-%m-%d %H:%M:%S",
        stream=sys.stdout,
    )
    cfg_path = Path(args.config)
    try:
        if not cfg_path.exists():
            reason = f"{cfg_path} 가 없습니다. config.example.toml 을 참고해 만드세요."
        else:
            config = tomllib.loads(cfg_path.read_text(encoding="utf-8"))
            if args.test_notify:
                ok = notify(config, "[OCI] 테스트 알림", "알림 설정이 정상 동작합니다.")
                return 0 if ok else 1
            reason = run(config, args.once)
    except KeyboardInterrupt:
        return 0
    except Exception as e:  # 설정/인증 오류 등 시작 단계 실패
        reason = f"시작 실패: {type(e).__name__}: {e}"

    log.warning("감시 중지: %s", reason)
    if args.stay_alive:
        log.info("대기 상태로 전환합니다. 설정을 고친 뒤 컨테이너를 재시작하세요.")
        while True:
            time.sleep(3600)
    return 0


if __name__ == "__main__":
    sys.exit(main())
