"""scripts/oci_backup_setup.py 단위 테스트 (Phase 40).

OCI 호출은 가짜 ObjectStorageClient 로 대체합니다. `oci`·`cryptography` 패키지가 없으면 건너뜁니다
(Phase 103: PR 검사(`pr-check.yml`)는 두 패키지를 설치한 뒤 실행하므로 CI 에서는 건너뛰지 않음).
실행: python -m unittest discover -s scripts/tests -v
"""

import datetime as dt
import importlib.util
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import types
import unittest
from unittest import mock

HERE = pathlib.Path(__file__).resolve().parents[1]
HAS_OCI = importlib.util.find_spec("oci") is not None
HAS_CRYPTO = importlib.util.find_spec("cryptography") is not None

spec = importlib.util.spec_from_file_location("oci_backup_setup", HERE / "oci_backup_setup.py")
setup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(setup)


def _resp(data):
    return types.SimpleNamespace(data=data)


class FakeClient:
    def __init__(self, bucket_exists=True, public=False, lifecycle_error=False, old_pars=(),
                 existing_rules=None, lifecycle_get_status=None, versioning="Disabled",
                 update_bucket_status=None):
        import oci

        self.oci = oci
        self.bucket_exists = bucket_exists
        self.public = public
        self.lifecycle_error = lifecycle_error
        self.created_bucket = None
        # Phase 238: 기존 버킷의 버전 관리 상태, update_bucket 호출 기록·실패 코드
        self.versioning = versioning
        self.update_bucket_status = update_bucket_status
        self.bucket_updates = []
        self.lifecycle = None
        # Phase 103: None 이면 정책 없음(404), 목록이면 기존 규칙
        self.existing_rules = existing_rules
        self.lifecycle_get_status = lifecycle_get_status
        self.par_details = None
        self.pars = [types.SimpleNamespace(id=p, name=setup.PAR_NAME, time_expires=dt.datetime(2026, 1, 1, tzinfo=dt.timezone.utc)) for p in old_pars]
        self.pars.append(types.SimpleNamespace(id="other", name="someone-else", time_expires=dt.datetime(2027, 1, 1, tzinfo=dt.timezone.utc)))
        self.deleted = []

    def get_namespace(self):
        return _resp("tenancyns")

    def get_bucket(self, ns, name):
        if not self.bucket_exists:
            raise self.oci.exceptions.ServiceError(404, "BucketNotFound", {}, "not found")
        return _resp(types.SimpleNamespace(
            public_access_type="ObjectRead" if self.public else "NoPublicAccess",
            versioning=self.versioning,
        ))

    def create_bucket(self, ns, details):
        self.created_bucket = details

    def update_bucket(self, ns, bucket, details):
        if self.update_bucket_status:
            raise self.oci.exceptions.ServiceError(self.update_bucket_status, "Err", {}, "update failed")
        self.bucket_updates.append((bucket, details))
        self.versioning = details.versioning

    def get_object_lifecycle_policy(self, ns, bucket):
        if self.lifecycle_get_status:
            raise self.oci.exceptions.ServiceError(self.lifecycle_get_status, "Err", {}, "get failed")
        if self.existing_rules is None:
            raise self.oci.exceptions.ServiceError(404, "LifecyclePolicyNotFound", {}, "no policy")
        return _resp(types.SimpleNamespace(items=list(self.existing_rules)))

    def put_object_lifecycle_policy(self, ns, bucket, details):
        if self.lifecycle_error:
            raise self.oci.exceptions.ServiceError(403, "InsufficientServicePermissions", {}, "no policy")
        self.lifecycle = details

    def create_preauthenticated_request(self, ns, bucket, details):
        self.par_details = details
        par = types.SimpleNamespace(
            id="new",
            access_uri="/p/SECRETTOKEN/n/tenancyns/b/fridge-db-backups/o/",
            full_path=None,
            name=details.name,
            time_expires=details.time_expires,
        )
        self.pars.append(par)
        return _resp(par)

    def list_preauthenticated_requests(self, ns, bucket):
        return _resp(list(self.pars))

    def delete_preauthenticated_request(self, ns, bucket, par_id):
        self.deleted.append(par_id)


@unittest.skipUnless(HAS_CRYPTO and shutil.which("openssl"), "cryptography/openssl required")
class FingerprintTest(unittest.TestCase):
    def test_matches_openssl_md5_of_public_der(self):
        tmp = pathlib.Path(tempfile.mkdtemp())
        try:
            key = tmp / "k.pem"
            subprocess.run(["openssl", "genrsa", "-out", str(key), "2048"], check=True, capture_output=True)
            pub = subprocess.run(["openssl", "rsa", "-in", str(key), "-pubout", "-outform", "DER"], check=True, capture_output=True).stdout
            want = subprocess.run(["openssl", "md5", "-c"], input=pub, check=True, capture_output=True).stdout.decode().split()[-1]
            self.assertEqual(setup.fingerprint_from_pem(key.read_bytes()), want)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


class ParUrlTest(unittest.TestCase):
    def test_builds_url_from_access_uri(self):
        self.assertEqual(
            setup.par_full_url("ap-chuncheon-1", "/p/T/n/ns/b/b/o/"),
            "https://objectstorage.ap-chuncheon-1.oraclecloud.com/p/T/n/ns/b/b/o/",
        )

    def test_prefers_full_path(self):
        self.assertEqual(setup.par_full_url("r", "/p/x", "https://full/"), "https://full/")


@unittest.skipUnless(HAS_OCI, "oci SDK required")
class SetupFlowTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.out = self.tmp / "oci_backup_par_url"

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_main(self, client, *args):
        with mock.patch.object(setup, "build_clients", return_value=(client, "ocid1.tenancy.oc1..t", "ap-chuncheon-1")):
            return setup.main(["--out", str(self.out), *args])

    def test_creates_bucket_lifecycle_and_write_only_par(self):
        c = FakeClient(bucket_exists=False, old_pars=["old1"])
        self.assertEqual(self.run_main(c), 0)
        self.assertEqual(c.created_bucket.name, "fridge-db-backups")
        self.assertEqual(c.created_bucket.public_access_type, "NoPublicAccess")
        self.assertEqual(c.created_bucket.compartment_id, "ocid1.tenancy.oc1..t")
        rule = c.lifecycle.items[0]
        self.assertEqual((rule.action, rule.time_amount, rule.time_unit), ("DELETE", 90, "DAYS"))
        self.assertEqual(rule.object_name_filter.inclusion_prefixes, ["db/"])
        self.assertEqual(c.par_details.access_type, "AnyObjectWrite")
        days = (c.par_details.time_expires - dt.datetime.now(dt.timezone.utc)).days
        self.assertIn(days, (364, 365))
        self.assertEqual(
            self.out.read_text().strip(),
            "https://objectstorage.ap-chuncheon-1.oraclecloud.com/p/SECRETTOKEN/n/tenancyns/b/fridge-db-backups/o/",
        )
        self.assertEqual(stat.S_IMODE(os.stat(self.out).st_mode), 0o600)
        self.assertEqual(c.deleted, ["old1"], "only previous PARs with our name are deleted")

    def test_existing_bucket_is_not_recreated(self):
        c = FakeClient(bucket_exists=True)
        self.assertEqual(self.run_main(c), 0)
        self.assertIsNone(c.created_bucket)

    # Phase 238: 쓰기 전용 PAR 로 덮어써도 이전 백업이 남도록 버전 관리를 켠다
    def test_new_bucket_is_created_with_versioning_enabled(self):
        c = FakeClient(bucket_exists=False)
        self.assertEqual(self.run_main(c), 0)
        self.assertEqual(c.created_bucket.versioning, "Enabled")
        self.assertEqual(c.bucket_updates, [], "new bucket needs no update")

    def test_existing_bucket_gets_versioning_enabled_once(self):
        for state in ("Disabled", "Suspended"):
            c = FakeClient(bucket_exists=True, versioning=state)
            self.assertEqual(self.run_main(c), 0)
            self.assertEqual(len(c.bucket_updates), 1, state)
            bucket, details = c.bucket_updates[0]
            self.assertEqual((bucket, details.versioning), ("fridge-db-backups", "Enabled"))
            # 버전 관리 말고는 아무것도 바꾸지 않는다
            self.assertIsNone(details.public_access_type)
            self.assertIsNone(details.name)
            # 다시 실행해도 또 바꾸지 않는다
            self.assertEqual(self.run_main(c, "--no-par"), 0)
            self.assertEqual(len(c.bucket_updates), 1, state)

    def test_existing_versioned_bucket_is_not_updated(self):
        c = FakeClient(bucket_exists=True, versioning="Enabled")
        self.assertEqual(self.run_main(c), 0)
        self.assertEqual(c.bucket_updates, [])

    def test_public_bucket_is_not_updated(self):
        c = FakeClient(bucket_exists=True, public=True)
        with self.assertRaises(SystemExit):
            self.run_main(c)
        self.assertEqual(c.bucket_updates, [])

    def test_versioning_failure_is_warning_only_and_skips_previous_version_rule(self):
        from io import StringIO

        c = FakeClient(bucket_exists=True, update_bucket_status=403)
        buf = StringIO()
        with mock.patch.object(sys, "stdout", buf):
            self.assertEqual(self.run_main(c), 0)
        self.assertIn("버전 관리를 켜지 못했습니다", buf.getvalue())
        self.assertEqual([r.name for r in c.lifecycle.items], ["delete-old-db-backups", "delete-old-media-backups"])
        self.assertTrue(self.out.exists(), "PAR is still issued")

    def test_previous_versions_rule_covers_db_and_media(self):
        c = FakeClient(bucket_exists=False)
        self.assertEqual(self.run_main(c), 0)
        db, media, prev = c.lifecycle.items
        # 현재 버전 규칙 2개는 그대로(target 을 지정하지 않음 = objects)
        self.assertIsNone(db.target)
        self.assertIsNone(media.target)
        self.assertEqual(prev.name, "delete-previous-backup-versions")
        self.assertEqual(prev.target, "previous-object-versions")
        self.assertEqual((prev.action, prev.time_amount, prev.time_unit, prev.is_enabled), ("DELETE", 30, "DAYS", True))
        self.assertEqual(prev.object_name_filter.inclusion_prefixes, ["db/", "media/"])

    def test_previous_version_days_option_and_env(self):
        c = FakeClient()
        self.assertEqual(self.run_main(c, "--previous-version-days", "14"), 0)
        self.assertEqual(c.lifecycle.items[-1].time_amount, 14)
        c = FakeClient()
        with mock.patch.dict(os.environ, {"PREVIOUS_VERSION_DAYS": "45"}):
            self.assertEqual(self.run_main(c), 0)
        self.assertEqual(c.lifecycle.items[-1].time_amount, 45)
        with self.assertRaises(SystemExit):
            self.run_main(FakeClient(), "--previous-version-days", "0")

    def test_previous_versions_rule_is_replaced_not_duplicated(self):
        m = self.oci.object_storage.models
        old_prev = m.ObjectLifecycleRule(
            name="delete-previous-backup-versions", target="previous-object-versions", action="DELETE",
            time_amount=5, time_unit="DAYS", is_enabled=True,
            object_name_filter=m.ObjectNameFilter(inclusion_prefixes=["db/"]),
        )
        other = self._rule("archive-logs")
        c = FakeClient(existing_rules=[old_prev, other], versioning="Enabled")
        self.assertEqual(self.run_main(c), 0)
        names = [r.name for r in c.lifecycle.items]
        self.assertEqual(names, ["delete-previous-backup-versions", "archive-logs", "delete-old-db-backups", "delete-old-media-backups"])
        self.assertEqual(c.lifecycle.items[0].time_amount, 30)
        self.assertEqual(c.lifecycle.items[0].object_name_filter.inclusion_prefixes, ["db/", "media/"])
        self.assertIs(c.lifecycle.items[1], other)

    def test_lifecycle_failure_with_versioning_warns_about_growth(self):
        from io import StringIO

        c = FakeClient(lifecycle_error=True)
        buf = StringIO()
        with mock.patch.object(sys, "stdout", buf):
            self.assertEqual(self.run_main(c), 0)
        self.assertIn("이전 버전 삭제 규칙을 넣지 못했습니다", buf.getvalue())

    def test_public_bucket_aborts(self):
        c = FakeClient(bucket_exists=True, public=True)
        with self.assertRaises(SystemExit):
            self.run_main(c)
        self.assertIsNone(c.par_details)

    def test_lifecycle_failure_is_warning_only(self):
        c = FakeClient(lifecycle_error=True)
        self.assertEqual(self.run_main(c), 0)
        self.assertTrue(self.out.exists())

    # Phase 103: 수명 주기 정책 전체를 덮어쓰지 않고 같은 이름 규칙만 교체
    def _rule(self, name, days=30, prefix="logs/"):
        m = self.oci.object_storage.models
        return m.ObjectLifecycleRule(
            name=name, action="DELETE", time_amount=days, time_unit="DAYS", is_enabled=True,
            object_name_filter=m.ObjectNameFilter(inclusion_prefixes=[prefix]),
        )

    @property
    def oci(self):
        import oci

        return oci

    def test_lifecycle_keeps_other_rules_and_replaces_ours(self):
        other = self._rule("archive-logs", 30, "logs/")
        old_ours = self._rule("delete-old-db-backups", 7, "db/")
        c = FakeClient(existing_rules=[other, old_ours])
        self.assertEqual(self.run_main(c, "--retention-days", "120"), 0)
        names = [r.name for r in c.lifecycle.items]
        self.assertEqual(names, ["archive-logs", "delete-old-db-backups", "delete-old-media-backups", "delete-previous-backup-versions"])
        self.assertIs(c.lifecycle.items[0], other)
        self.assertEqual(c.lifecycle.items[1].time_amount, 120)

    def test_lifecycle_appends_when_our_rule_missing(self):
        other = self._rule("archive-logs")
        c = FakeClient(existing_rules=[other])
        self.assertEqual(self.run_main(c), 0)
        self.assertEqual([r.name for r in c.lifecycle.items], ["archive-logs", "delete-old-db-backups", "delete-old-media-backups", "delete-previous-backup-versions"])

    def test_lifecycle_404_means_no_policy(self):
        c = FakeClient(existing_rules=None)
        self.assertEqual(self.run_main(c), 0)
        self.assertEqual([r.name for r in c.lifecycle.items], ["delete-old-db-backups", "delete-old-media-backups", "delete-previous-backup-versions"])
        # Phase 210: 사진 묶음(media/)은 30일 뒤 지운다
        media = c.lifecycle.items[1]
        self.assertEqual(media.object_name_filter.inclusion_prefixes, ["media/"])
        self.assertEqual((media.time_amount, media.time_unit, media.action), (30, "DAYS", "DELETE"))

    def test_lifecycle_read_failure_does_not_overwrite(self):
        c = FakeClient(lifecycle_get_status=403)
        self.assertEqual(self.run_main(c), 0)
        self.assertIsNone(c.lifecycle, "unknown existing rules must not be replaced")
        self.assertTrue(self.out.exists())

    def test_no_par_keeps_existing_file(self):
        self.out.write_text("https://existing/o/\n")
        c = FakeClient()
        self.assertEqual(self.run_main(c, "--no-par"), 0)
        self.assertIsNone(c.par_details)
        self.assertEqual(self.out.read_text(), "https://existing/o/\n")

    def test_token_not_printed(self):
        c = FakeClient()
        from io import StringIO

        buf = StringIO()
        with mock.patch.object(sys, "stdout", buf):
            self.run_main(c)
        self.assertNotIn("SECRETTOKEN", buf.getvalue())


if __name__ == "__main__":
    unittest.main()
