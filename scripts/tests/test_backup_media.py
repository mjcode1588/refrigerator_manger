"""scripts/backup_media.sh 테스트 (Phase 207).

가짜 `docker` 가 `compose exec -T api <명령>` 을 이 기계에서 그대로 실행하고, MEDIA_PATH 를 임시 폴더로 돌린다.
실행: python -m unittest discover -s scripts/tests -v
"""

import os
import pathlib
import shutil
import stat
import subprocess
import tarfile
import tempfile
import time
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = SCRIPTS / "backup_media.sh"
BACKUP_DB = SCRIPTS / "backup_db.sh"

FAKE_DOCKER = """#!/usr/bin/env bash
[ "$1" = "compose" ] || exit 0
case " $* " in
  *" ps "*)
    [ "${FAKE_API_RUNNING:-1}" = "1" ] && echo api
    [ "${FAKE_PG_RUNNING:-0}" = "1" ] && echo postgres
    exit 0 ;;
  *" pg_dump "*) echo "CREATE TABLE users (id int);"; exit 0 ;;
esac
while [ $# -gt 0 ] && [ "$1" != "api" ]; do shift; done
shift
if [ "${FAKE_TAR_FAIL:-0}" = "1" ] && [ "$1" = "tar" ]; then
  echo "tar: error" >&2
  exit 2
fi
exec "$@"
"""


def _write_exec(path, text):
    path.write_text(text)
    path.chmod(path.stat().st_mode | stat.S_IEXEC)


@unittest.skipUnless(shutil.which("bash") and shutil.which("tar"), "bash/tar required")
class BackupMediaTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="backup_media_"))
        self.app = self.tmp / "app"
        (self.app / "server").mkdir(parents=True)
        (self.app / "scripts").mkdir()
        (self.app / "server" / "compose.prod.yml").write_text("services: {}\n")
        self.calls = self.tmp / "calls.log"
        self.upload = self.app / "scripts" / "upload_backup_oci.sh"
        _write_exec(self.upload, f'#!/usr/bin/env bash\necho "upload $(basename "$1") $2" >> "{self.calls}"\n')
        _write_exec(self.app / "scripts" / "verify_backup.sh", "#!/usr/bin/env bash\nexit 0\n")
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        _write_exec(self.bin / "docker", FAKE_DOCKER)
        self.media = self.tmp / "media"
        (self.media / "items" / "7").mkdir(parents=True)
        (self.media / "items" / "7" / "a.jpg").write_bytes(b"\xff\xd8photo-a")
        (self.media / "items" / "7" / "b.jpg").write_bytes(b"\xff\xd8photo-b")
        self.backups = self.tmp / "backups"
        self.env = {
            "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.tmp),
            "APP_DIR": str(self.app),
            "BACKUP_DIR": str(self.backups),
            "MEDIA_PATH": str(self.media),
        }

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_script(self, script=SCRIPT, **env):
        return subprocess.run(["bash", str(script)], env={**self.env, **env},
                              capture_output=True, text=True, timeout=60)

    def archives(self):
        return sorted(p.name for p in self.backups.glob("media_*.tar.gz")) if self.backups.exists() else []

    def uploads(self):
        return self.calls.read_text().splitlines() if self.calls.exists() else []

    def test_archive_holds_every_photo_and_is_uploaded_under_media(self):
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        names = self.archives()
        self.assertEqual(len(names), 1)
        with tarfile.open(self.backups / names[0]) as tar:
            files = sorted(m.name for m in tar.getmembers() if m.isfile())
        self.assertEqual(files, ["./items/7/a.jpg", "./items/7/b.jpg"])
        self.assertEqual(self.uploads(), [f"upload {names[0]} media/"])
        self.assertEqual(stat.S_IMODE((self.backups / names[0]).stat().st_mode), 0o600)
        self.assertIn("2 files", r.stdout)

    def test_unchanged_photos_are_not_archived_or_uploaded_again(self):
        self.assertEqual(self.run_script().returncode, 0)
        first = self.archives()
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("Media unchanged", r.stdout)
        self.assertEqual(self.archives(), first)
        self.assertEqual(len(self.uploads()), 1)

    def test_unchanged_photos_are_uploaded_again_after_the_refresh_period(self):
        # Phase 210: 원격 media/ 는 30일 뒤 지워지므로 그대로여도 주기적으로 다시 올린다
        self.assertEqual(self.run_script().returncode, 0)
        old = time.time() - 8 * 86400
        os.utime(self.backups / "media.signature", (old, old))
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("Media unchanged", r.stdout)
        self.assertEqual(len(self.uploads()), 2)

    def test_unreadable_media_folder_is_an_error_not_no_photos(self):
        r = self.run_script(MEDIA_PATH=str(self.tmp / "missing"))
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("could not list", r.stdout)

    def test_runs_when_this_vm_has_no_local_database(self):
        shutil.copy(SCRIPT, self.app / "scripts" / "backup_media.sh")
        (self.app / "server" / ".env").write_text("COMPOSE_PROFILES=py-ai\n")
        r = self.run_script(BACKUP_DB)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(self.archives()), 1)

    def test_a_new_photo_makes_a_new_archive_and_old_ones_are_trimmed(self):
        self.backups.mkdir()
        for stamp in ("20260101_000000", "20260102_000000", "20260103_000000"):
            (self.backups / f"media_{stamp}.tar.gz").write_bytes(b"old")
        (self.backups / "media.signature").write_text("something-else\n")
        r = self.run_script(MEDIA_KEEP="2")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        names = self.archives()
        self.assertEqual(len(names), 2)
        self.assertEqual(names[0], "media_20260103_000000.tar.gz")
        self.assertNotEqual(names[1], "media_20260103_000000.tar.gz")

    def test_failed_upload_is_an_error_and_retried_next_time(self):
        _write_exec(self.upload, f'#!/usr/bin/env bash\necho "upload" >> "{self.calls}"\nexit 1\n')
        self.assertEqual(self.run_script().returncode, 1)
        self.assertFalse((self.backups / "media.signature").exists())
        self.assertEqual(self.run_script().returncode, 1)
        self.assertEqual(len(self.uploads()), 2)

    def test_failed_tar_leaves_no_archive(self):
        r = self.run_script(FAKE_TAR_FAIL="1")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.archives(), [])
        self.assertEqual(list(self.backups.glob("*.tmp")), [])

    def test_no_photos_or_no_api_is_not_an_error(self):
        shutil.rmtree(self.media / "items")
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("No media files", r.stdout)
        r = self.run_script(FAKE_API_RUNNING="0")
        self.assertEqual(r.returncode, 0)
        self.assertIn("api container is not running", r.stdout)
        self.assertEqual(self.archives(), [])

    def test_daily_db_backup_runs_it_but_predeploy_backup_does_not(self):
        shutil.copy(SCRIPT, self.app / "scripts" / "backup_media.sh")
        (self.app / "server" / ".env").write_text("COMPOSE_PROFILES=local-db\n")
        r = self.run_script(BACKUP_DB, FAKE_PG_RUNNING="1", BACKUP_TAG="_predeploy",
                            UPLOAD_BACKUP="0", VERIFY_BACKUP="0")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.archives(), [])
        r = self.run_script(BACKUP_DB, FAKE_PG_RUNNING="1")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(self.archives()), 1)
        # DB 백업의 보관·점검 규칙(fridge_*.gz)에 사진 묶음이 섞이지 않는다
        self.assertEqual(len(list(self.backups.glob("fridge_*.gz"))), 2)


if __name__ == "__main__":
    unittest.main()
