"""server/ampere-watcher/watcher.py 단위 테스트 (Phase 106).

- 모듈 import·설정 없음·mode="off" 에서는 OCI SDK(`oci`)를 불러오지 않음 (메모리 절약)
- notify 모드에서는 감시를 시작할 때 SDK 를 불러와 사용
- requirements.txt 는 정확한 버전으로 고정, PR 검사 설치 버전과 같음

실행: python -m unittest discover -s scripts/tests -v
"""

import importlib.util
import pathlib
import re
import subprocess
import sys
import tempfile
import types
import unittest
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
WATCHER_DIR = ROOT / "server" / "ampere-watcher"
WATCHER = WATCHER_DIR / "watcher.py"
HAS_OCI = importlib.util.find_spec("oci") is not None


def _run_isolated(code: str) -> str:
    """새 인터프리터에서 watcher 를 불러와 code 를 실행하고 마지막 줄을 돌려준다."""
    prelude = f"import sys\nsys.path.insert(0, {str(WATCHER_DIR)!r})\nimport watcher\n"
    out = subprocess.run(
        [sys.executable, "-c", prelude + code],
        capture_output=True,
        text=True,
        timeout=60,
        check=True,
    ).stdout
    return out.strip().splitlines()[-1]


def _load_watcher():
    spec = importlib.util.spec_from_file_location("ampere_watcher_under_test", WATCHER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class LazyImportTest(unittest.TestCase):
    def test_import_does_not_load_oci(self):
        self.assertEqual(_run_isolated("print('oci' in sys.modules)"), "False")

    def test_missing_config_does_not_load_oci(self):
        code = (
            "sys.argv = ['watcher.py', '--config', '/nonexistent/config.toml']\n"
            "rc = watcher.main()\n"
            "print(rc, 'oci' in sys.modules)\n"
        )
        self.assertEqual(_run_isolated(code), "0 False")

    def test_mode_off_does_not_load_oci(self):
        with tempfile.TemporaryDirectory() as tmp:
            cfg = pathlib.Path(tmp) / "config.toml"
            cfg.write_text('mode = "off"\n\n[oci]\nregion = "ap-tokyo-1"\n', encoding="utf-8")
            code = (
                f"sys.argv = ['watcher.py', '--config', {str(cfg)!r}, '--once']\n"
                "rc = watcher.main()\n"
                "print(rc, 'oci' in sys.modules)\n"
            )
            self.assertEqual(_run_isolated(code), "0 False")

    def test_run_mode_off_returns_reason_without_oci(self):
        watcher = _load_watcher()
        with mock.patch.object(watcher, "_oci", side_effect=AssertionError("oci loaded")):
            reason = watcher.run({"mode": "off"}, once=True)
        self.assertIn("감시하지 않습니다", reason)

    def test_notify_mode_loads_oci_when_watching(self):
        watcher = _load_watcher()

        class FakeCompute:
            def __init__(self, cfg, **kwargs):
                self.cfg = cfg

            def create_compute_capacity_report(self, details):
                sa = types.SimpleNamespace(availability_status="OUT_OF_HOST_CAPACITY")
                return types.SimpleNamespace(data=types.SimpleNamespace(shape_availabilities=[sa]))

        class FakeIdentity:
            def __init__(self, cfg, **kwargs):
                pass

        class ServiceError(Exception):
            status = 500

        models = types.SimpleNamespace(
            CreateComputeCapacityReportDetails=lambda **kw: kw,
            CreateCapacityReportShapeAvailabilityDetails=lambda **kw: kw,
            CapacityReportInstanceShapeConfig=lambda **kw: kw,
        )
        fake_oci = types.SimpleNamespace(
            retry=types.SimpleNamespace(NoneRetryStrategy=lambda: None),
            config=types.SimpleNamespace(validate_config=lambda cfg: None),
            core=types.SimpleNamespace(ComputeClient=FakeCompute, models=models),
            identity=types.SimpleNamespace(IdentityClient=FakeIdentity),
            exceptions=types.SimpleNamespace(ServiceError=ServiceError, RequestException=OSError),
        )
        config = {
            "mode": "notify",
            "oci": {
                "user": "u",
                "fingerprint": "f",
                "tenancy": "t",
                "region": "ap-tokyo-1",
                "key_file": "/config/k.pem",
            },
            "instance": {"availability_domains": ["AD-1"]},
        }
        with mock.patch.dict(sys.modules, {"oci": fake_oci}):
            reason = watcher.run(config, once=True)
        self.assertEqual(reason, "1회 확인 완료.")

    @unittest.skipUnless(HAS_OCI, "oci 패키지가 없음")
    def test_is_transient_uses_real_sdk(self):
        import oci

        watcher = _load_watcher()
        self.assertTrue(watcher.is_transient(oci.exceptions.ServiceError(429, "TooMany", {}, "x")))
        self.assertTrue(watcher.is_transient(oci.exceptions.ServiceError(503, "Down", {}, "x")))
        self.assertFalse(watcher.is_transient(oci.exceptions.ServiceError(400, "Bad", {}, "x")))
        self.assertFalse(watcher.is_transient(ValueError("x")))


class PinTest(unittest.TestCase):
    def _pinned(self):
        lines = [
            ln.strip()
            for ln in (WATCHER_DIR / "requirements.txt").read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        self.assertEqual(len(lines), 1, lines)
        match = re.fullmatch(r"oci==(\d+\.\d+\.\d+)", lines[0])
        self.assertIsNotNone(match, f"oci must be pinned to an exact version: {lines[0]!r}")
        return match.group(1)

    def test_requirements_pin_exact_version(self):
        self._pinned()

    def test_pr_check_installs_pinned_version(self):
        workflow = (ROOT / ".github" / "workflows" / "pr-check.yml").read_text(encoding="utf-8")
        self.assertIn(f'"oci=={self._pinned()}"', workflow)


if __name__ == "__main__":
    unittest.main()
