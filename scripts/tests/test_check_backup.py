"""scripts/check_backup.sh 테스트 (Phase 182).

임시 폴더에 백업 파일·검증 표시·로그를 만들고 가짜 `systemctl` 을 PATH 앞에 둡니다.
실행: python -m unittest discover -s scripts/tests -v
"""

import datetime
import gzip
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import time
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_backup.sh"
HOUR = 3600


@unittest.skipUnless(shutil.which("bash") and shutil.which("gzip"), "bash/gzip required")
class CheckBackupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="check_backup_"))
        self.app = self.tmp / "app"
        (self.app / "server").mkdir(parents=True)
        (self.app / "server" / ".env").write_text("COMPOSE_PROFILES=local-db,py-ai\n")
        self.backups = self.tmp / "backups"
        self.backups.mkdir()
        self.par = self.tmp / "par_url"
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        fake = self.bin / "systemctl"
        fake.write_text(
            '#!/usr/bin/env bash\n'
            'case "$1" in\n'
            '  is-active) echo "${FAKE_TIMER:-active}" ;;\n'
            '  is-failed) echo "${FAKE_SERVICE:-inactive}" ;;\n'
            '  show) echo "${FAKE_SVC_USER:-}" ;;\n'
            'esac\n'
        )
        fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def backup(self, name="fridge_pg_20261222_183000.sql.gz", age_hours=2, verified=True, text=None):
        path = self.backups / name
        with gzip.open(path, "wb") as f:
            f.write((text or "".join(f"INSERT INTO items VALUES ({i * 7919 % 1000}, 'item{i}');\n" for i in range(60))).encode())
        when = time.time() - age_hours * HOUR
        os.utime(path, (when, when))
        if verified:
            marker = self.backups / (name + ".verified")
            marker.write_text("")
            os.utime(marker, (when, when))
        return path

    def upload_log(self, age_hours):
        when = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=age_hours)
        line = f"[{when:%Y-%m-%d %H:%M:%S} UTC] Uploaded to OCI Object Storage: db/x.sql.gz (10 bytes)\n"
        (self.backups / "backup.log").write_text("[2026-01-01 00:00:00 UTC] Rotation complete\n" + line)

    def run_check(self, **env):
        full = {
            **os.environ,
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "APP_DIR": str(self.app),
            "BACKUP_DIR": str(self.backups),
            "OCI_BACKUP_PAR_FILE": str(self.par),
            **env,
        }
        return subprocess.run(["bash", str(SCRIPT)], env=full, capture_output=True, text=True, timeout=30)

    def test_healthy_with_remote_copy(self):
        self.backup()
        self.par.write_text("https://objectstorage.example/p/SECRET-TOKEN/n/ns/b/bucket/o/\n")
        self.upload_log(age_hours=2)
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("RESULT: backups are healthy.", r.stdout)
        self.assertNotIn("SECRET-TOKEN", r.stdout + r.stderr)

    def test_missing_remote_copy_is_exit_12(self):
        self.backup()
        r = self.run_check()
        self.assertEqual(r.returncode, 12, r.stdout + r.stderr)
        self.assertIn("off-VM copy is NOT set up", r.stdout)

    def test_stale_backup_is_a_problem(self):
        self.backup(age_hours=40)
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("40 hours old", r.stdout)

    def test_no_backup_and_inactive_timer(self):
        r = self.run_check(FAKE_TIMER="inactive")
        self.assertEqual(r.returncode, 1)
        self.assertIn("no backup file exists", r.stdout)
        self.assertIn("timer (fridge-db-backup.timer) is not active", r.stdout)
        self.assertIn("RESULT: 2 problem(s).", r.stdout)

    def test_damaged_backup_is_a_problem(self):
        path = self.backup()
        when = path.stat().st_mtime
        path.write_bytes(b"not gzip" * 100)
        os.utime(path, (when, when))
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("empty or damaged", r.stdout)

    def test_restore_check_too_old(self):
        self.backup("fridge_pg_20261215_183000.sql.gz", age_hours=7 * 24, verified=True)
        self.backup("fridge_pg_20261222_183000.sql.gz", age_hours=2, verified=False)
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("restore check for 7 days", r.stdout)

    def test_remote_configured_but_upload_stale_or_missing(self):
        self.backup()
        self.par.write_text("https://objectstorage.example/p/t/n/ns/b/bucket/o/\n")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("no successful upload", r.stdout)
        self.upload_log(age_hours=50)
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("50 hours ago", r.stdout)

    def test_media_upload_does_not_hide_a_stale_db_upload(self):
        # Phase 207: 사진 묶음 업로드 줄은 DB 업로드로 세지 않는다
        self.backup()
        self.par.write_text("https://objectstorage.example/p/T/n/ns/b/bucket/o/\n")
        self.upload_log(age_hours=50)
        with (self.backups / "backup.log").open("a") as fh:
            now = datetime.datetime.now(datetime.timezone.utc)
            fh.write(f"[{now:%Y-%m-%d %H:%M:%S} UTC] Uploaded to OCI Object Storage: media/media_x.tar.gz (9 bytes)\n")
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("50 hours ago", r.stdout)

    def test_last_nights_failure_is_caught_the_same_morning(self):
        # 어젯밤 백업이 빠지면 가장 최근 파일은 그 전날 것(18:30 → 다음다음 날 20:17, 25시간 47분 전)이다
        self.backup(age_hours=25.75)
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("25 hours old (limit 25)", r.stdout)

    def test_a_backup_from_last_night_is_fine_even_when_the_check_runs_late(self):
        # GitHub 예약 실행이 몇 시간 늦어도 정상 백업은 문제로 보지 않는다
        self.backup(age_hours=6)
        self.par.write_text("https://objectstorage.example/p/T/n/ns/b/bucket/o/\n")
        self.upload_log(age_hours=6)
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_predeploy_backup_does_not_hide_a_stale_daily_backup(self):
        self.backup("fridge_pg_20261221_183000.sql.gz", age_hours=50)
        self.backup("fridge_pg_20261223_100000_predeploy.sql.gz", age_hours=3, verified=False)
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("fridge_pg_20261221_183000.sql.gz) is 50 hours old", r.stdout)

    def test_failed_service_is_a_problem(self):
        self.backup()
        r = self.run_check(FAKE_SERVICE="failed")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("the last backup run failed", r.stdout)

    def test_unreadable_env_is_a_problem_not_no_database(self):
        (self.app / "server" / ".env").unlink()
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("cannot read server/.env", r.stdout)

    def test_vm_without_local_db_is_ok(self):
        (self.app / "server" / ".env").write_text("COMPOSE_PROFILES=py-ai\n")
        r = self.run_check()
        self.assertEqual(r.returncode, 0)
        self.assertIn("no local database", r.stdout)


if __name__ == "__main__":
    unittest.main()
