"""scripts/backup_db.sh 실패 경로 테스트 (Phase 57).

PATH 앞에 가짜 `docker` 를 두어 postgres 컨테이너 기동 여부와 pg_dump 성공·도중 실패를 흉내 냅니다.
원격 복사·복원 검증 스크립트는 임시 APP_DIR 의 스텁으로 바꿔 호출 여부만 기록합니다.
verify_backup.sh 의 "postgres 가 꺼져 있을 때" 동작도 같은 가짜 docker 로 확인합니다.
Phase 103: 검증 건너뜀(종료 코드 3)은 .verified 없이 성공, 백업 서비스 TimeoutStartSec 확인.
실행: python -m unittest discover -s scripts/tests -v
"""

import gzip
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import time
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parents[1]
BACKUP_SCRIPT = SCRIPTS / "backup_db.sh"
VERIFY_SCRIPT = SCRIPTS / "verify_backup.sh"

# FAKE_PG_RUNNING=1 이면 `compose ps --services` 에 postgres 가 보이고,
# FAKE_DUMP_FAIL=1 이면 pg_dump 가 일부를 출력한 뒤 실패한다.
FAKE_DOCKER = """#!/usr/bin/env bash
echo "docker $*" >> "${FAKE_DOCKER_LOG}"
[ "$1" = "compose" ] || exit 0
case " $* " in
  *" ps "*)
    [ "${FAKE_PG_RUNNING:-0}" = "1" ] && echo postgres
    exit 0 ;;
  *" pg_dump "*)
    echo "-- PostgreSQL database dump"
    echo "CREATE TABLE users (id int);"
    if [ "${FAKE_DUMP_FAIL:-0}" = "1" ]; then
      echo "pg_dump: error: connection lost" >&2
      exit 1
    fi
    echo "-- dump complete"
    exit 0 ;;
esac
exit 0
"""


def _write_exec(path, text):
    path.write_text(text)
    path.chmod(path.stat().st_mode | stat.S_IEXEC)


@unittest.skipUnless(shutil.which("bash") and shutil.which("gzip"), "bash/gzip required")
class BackupDbTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="backup_db_"))
        self.app = self.tmp / "app"
        (self.app / "server").mkdir(parents=True)
        (self.app / "scripts").mkdir()
        (self.app / "server" / "compose.prod.yml").write_text("services: {}\n")
        self.calls = self.tmp / "calls.log"
        for name in ("upload_backup_oci.sh", "verify_backup.sh"):
            _write_exec(self.app / "scripts" / name,
                        f'#!/usr/bin/env bash\necho "{name} $*" >> "{self.calls}"\n')
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        _write_exec(self.bin / "docker", FAKE_DOCKER)
        self.backups = self.tmp / "backups"
        self.home = self.tmp / "home"
        self.home.mkdir()
        self.env = {
            "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.home),
            "APP_DIR": str(self.app),
            "BACKUP_DIR": str(self.backups),
            "FAKE_DOCKER_LOG": str(self.tmp / "docker.log"),
        }

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def set_profiles(self, value):
        (self.app / "server" / ".env").write_text(f"POSTGRES_USER=fridge_user\nCOMPOSE_PROFILES={value}\n")

    def run_backup(self, **env):
        return subprocess.run(["bash", str(BACKUP_SCRIPT)], env={**self.env, **env},
                              capture_output=True, text=True, timeout=60)

    def files(self, pattern):
        return sorted(p.name for p in self.backups.glob(pattern)) if self.backups.exists() else []

    def test_successful_dump_is_kept_and_verified(self):
        self.set_profiles("local-db")
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        dumps = self.files("fridge_pg_*.sql.gz")
        self.assertEqual(len(dumps), 1)
        self.assertEqual(self.files("*.tmp"), [])
        with gzip.open(self.backups / dumps[0], "rt") as fh:
            self.assertIn("dump complete", fh.read())
        calls = self.calls.read_text()
        self.assertIn("upload_backup_oci.sh", calls)
        self.assertIn("verify_backup.sh", calls)

    def test_dump_failure_midway_removes_tmp_and_fails(self):
        self.set_profiles("local-db")
        res = self.run_backup(FAKE_PG_RUNNING="1", FAKE_DUMP_FAIL="1")
        self.assertNotEqual(res.returncode, 0)
        self.assertEqual(self.files("*.tmp"), [])
        self.assertEqual(self.files("fridge_pg_*"), [])
        self.assertFalse(self.calls.exists(), "upload/verify must not run after a failed dump")

    def test_local_db_configured_but_postgres_not_running_fails(self):
        self.set_profiles('"local-db,py-ai"')
        res = self.run_backup(FAKE_PG_RUNNING="0")
        self.assertEqual(res.returncode, 1, res.stdout + res.stderr)
        self.assertIn("ERROR", res.stderr)
        self.assertIn("postgres container is not running", res.stderr)
        self.assertEqual(self.files("fridge_*"), [])

    def test_compose_profiles_env_var_overrides_env_file(self):
        self.set_profiles("py-ai")
        res = self.run_backup(FAKE_PG_RUNNING="0", COMPOSE_PROFILES="local-db")
        self.assertEqual(res.returncode, 1, res.stdout + res.stderr)

    def test_no_local_db_is_skipped(self):
        # 외부 DB(Supabase 등)만 쓰는 VM: COMPOSE_PROFILES 에 local-db 없음 + SQLite 파일 없음 → 건너뜀(0)
        self.set_profiles("py-ai")
        res = self.run_backup(FAKE_PG_RUNNING="0")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertIn("skipping backup", res.stdout)
        self.assertFalse(self.calls.exists())

    def test_sqlite_fallback_still_works(self):
        self.set_profiles("")
        (self.app / "server" / "local_dev.db").write_bytes(b"SQLite format 3\x00" + b"x" * 100)
        res = self.run_backup(FAKE_PG_RUNNING="0")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertEqual(len(self.files("fridge_sqlite_*.db.gz")), 1)
        self.assertEqual(self.files("*.tmp"), [])

    def test_stale_tmp_older_than_a_day_is_removed(self):
        self.set_profiles("local-db")
        self.backups.mkdir()
        stale = self.backups / "fridge_pg_20261201_183000.sql.gz.tmp"
        fresh = self.backups / "fridge_pg_20261214_000000.sql.gz.tmp"
        other = self.backups / "notes.tmp"
        for path in (stale, fresh, other):
            path.write_bytes(b"partial")
        two_days_ago = time.time() - 2 * 86400
        os.utime(stale, (two_days_ago, two_days_ago))
        os.utime(other, (two_days_ago, two_days_ago))
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertFalse(stale.exists())
        self.assertTrue(fresh.exists(), "a tmp file younger than a day may belong to a running backup")
        self.assertTrue(other.exists(), "only fridge_*.gz.tmp files are cleaned up")

    def test_stale_tmp_is_removed_even_when_backup_fails(self):
        self.set_profiles("local-db")
        self.backups.mkdir()
        stale = self.backups / "fridge_pg_20261201_183000.sql.gz.tmp"
        stale.write_bytes(b"partial")
        two_days_ago = time.time() - 2 * 86400
        os.utime(stale, (two_days_ago, two_days_ago))
        res = self.run_backup(FAKE_PG_RUNNING="0")
        self.assertEqual(res.returncode, 1)
        self.assertFalse(stale.exists())

    # Phase 74
    def _old(self, name, days=20, verified=False):
        self.backups.mkdir(exist_ok=True)
        path = self.backups / name
        path.write_bytes(b"old")
        past = time.time() - days * 86400
        os.utime(path, (past, past))
        if verified:
            marker = self.backups / (name + ".verified")
            marker.write_bytes(b"")
        return path

    def test_successful_verification_leaves_marker(self):
        self.set_profiles("local-db")
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        dumps = self.files("fridge_pg_*.sql.gz")
        self.assertEqual(self.files("*.verified"), [dumps[0] + ".verified"])

    # Phase 103: verify_backup.sh 가 건너뛰면(종료 코드 3) 표시하지 않고, 백업은 실패로 보지 않는다
    def test_skipped_verification_leaves_no_marker_but_succeeds(self):
        self.set_profiles("local-db")
        _write_exec(self.app / "scripts" / "verify_backup.sh", "#!/usr/bin/env bash\nexit 3\n")
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertEqual(len(self.files("fridge_pg_*.sql.gz")), 1)
        self.assertEqual(self.files("*.verified"), [])
        self.assertIn("verification skipped", res.stdout)

    def test_skipped_verification_still_fails_when_upload_fails(self):
        self.set_profiles("local-db")
        _write_exec(self.app / "scripts" / "verify_backup.sh", "#!/usr/bin/env bash\nexit 3\n")
        _write_exec(self.app / "scripts" / "upload_backup_oci.sh", "#!/usr/bin/env bash\nexit 1\n")
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 1)
        self.assertEqual(self.files("*.verified"), [])

    def test_failed_verification_leaves_no_marker(self):
        self.set_profiles("local-db")
        _write_exec(self.app / "scripts" / "verify_backup.sh", "#!/usr/bin/env bash\nexit 1\n")
        res = self.run_backup(FAKE_PG_RUNNING="1")
        self.assertEqual(res.returncode, 1)
        self.assertEqual(self.files("*.verified"), [])

    def test_rotation_keeps_newest_verified_backup(self):
        self.set_profiles("local-db")
        older_verified = self._old("fridge_pg_20261101_183000.sql.gz", verified=True)
        newest_verified = self._old("fridge_pg_20261110_183000.sql.gz", verified=True)
        unverified = self._old("fridge_pg_20261111_183000.sql.gz")
        orphan = self.backups / "fridge_pg_20261001_183000.sql.gz.verified"
        orphan.write_bytes(b"")
        _write_exec(self.app / "scripts" / "verify_backup.sh", "#!/usr/bin/env bash\nexit 1\n")
        self.run_backup(FAKE_PG_RUNNING="1")
        self.assertFalse(older_verified.exists())
        self.assertFalse((self.backups / (older_verified.name + ".verified")).exists())
        self.assertTrue(newest_verified.exists(), "the newest verified backup survives rotation")
        self.assertFalse(unverified.exists())
        self.assertFalse(orphan.exists())

    def test_tag_and_skip_upload_for_predeploy_backup(self):
        self.set_profiles("local-db")
        res = self.run_backup(FAKE_PG_RUNNING="1", BACKUP_TAG="_predeploy",
                              UPLOAD_BACKUP="0", VERIFY_BACKUP="0")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        dumps = self.files("fridge_pg_*.sql.gz")
        self.assertEqual(len(dumps), 1)
        self.assertTrue(dumps[0].endswith("_predeploy.sql.gz"), dumps)
        self.assertFalse(self.calls.exists(), "upload and verify are skipped")

    def test_invalid_tag_is_rejected(self):
        self.set_profiles("local-db")
        res = self.run_backup(FAKE_PG_RUNNING="1", BACKUP_TAG="../x")
        self.assertEqual(res.returncode, 1)
        self.assertEqual(self.files("fridge_*"), [])


@unittest.skipUnless(shutil.which("bash") and shutil.which("gzip"), "bash/gzip required")
class VerifyBackupPostgresDownTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="verify_down_"))
        self.app = self.tmp / "app"
        (self.app / "server").mkdir(parents=True)
        (self.app / "server" / "compose.prod.yml").write_text("services: {}\n")
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        _write_exec(self.bin / "docker", FAKE_DOCKER)
        self.backup = self.tmp / "fridge_pg_20261214_183000.sql.gz"
        with gzip.open(self.backup, "wt") as fh:
            fh.write("CREATE TABLE users (id int);\n")
        self.env = {
            "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.tmp),
            "APP_DIR": str(self.app),
            "BACKUP_DIR": str(self.tmp),
            "FAKE_DOCKER_LOG": str(self.tmp / "docker.log"),
            "FAKE_PG_RUNNING": "0",
        }

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_verify(self, profiles):
        (self.app / "server" / ".env").write_text(f"COMPOSE_PROFILES={profiles}\n")
        return subprocess.run(["bash", str(VERIFY_SCRIPT), str(self.backup)], env=self.env,
                              capture_output=True, text=True, timeout=60)

    def test_fails_when_local_db_configured(self):
        res = self.run_verify("local-db")
        self.assertEqual(res.returncode, 1, res.stdout + res.stderr)
        self.assertIn("VERIFY FAILED", res.stderr)

    def test_skips_without_local_db(self):
        # Phase 103: 건너뜀은 종료 코드 3 (backup_db.sh 가 .verified 를 만들지 않도록)
        res = self.run_verify("py-ai")
        self.assertEqual(res.returncode, 3, res.stdout + res.stderr)
        self.assertIn("skipping verification", res.stdout)

    def test_no_backup_file_is_skipped_with_code_3(self):
        (self.app / "server" / ".env").write_text("COMPOSE_PROFILES=local-db\n")
        empty = self.tmp / "empty"
        empty.mkdir()
        res = subprocess.run(["bash", str(VERIFY_SCRIPT)], env={**self.env, "BACKUP_DIR": str(empty)},
                             capture_output=True, text=True, timeout=60)
        self.assertEqual(res.returncode, 3, res.stdout + res.stderr)
        self.assertIn("skipping verification", res.stdout)


# Phase 103: fridge-db-backup.service 가 멈춘 pg_dump 때문에 영원히 끝나지 않으면 이후 예약이 모두 건너뛰어진다
class BackupServiceUnitTest(unittest.TestCase):
    def test_service_has_start_timeout(self):
        unit = (SCRIPTS / "systemd" / "fridge-db-backup.service").read_text(encoding="utf-8")
        lines = [ln.strip() for ln in unit.splitlines() if ln.strip() and not ln.strip().startswith("#")]
        service = lines[lines.index("[Service]") + 1:]
        self.assertIn("Type=oneshot", service)
        self.assertIn("TimeoutStartSec=2h", service)


if __name__ == "__main__":
    unittest.main()
