"""scripts/verify_backup.sh 통합 테스트 (Phase 45).

임시 PostgreSQL 서버를 실제로 띄워 백업 복원 검증을 돌립니다. PostgreSQL 서버 실행 파일(initdb 등)이
없거나 서버를 띄울 수 없으면 건너뜁니다. Phase 103: 검증을 건너뛰면 종료 코드 3(성공 0과 구분).
실행: python -m unittest discover -s scripts/tests -v
"""

import glob
import gzip
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = HERE / "verify_backup.sh"
PORT = "55439"
DB_USER = "fridge_user"

SCHEMA_SQL = """
create table users(id int primary key, name text);
insert into users values (1, 'a'), (2, 'b');
create table households(id int primary key);
insert into households values (1);
create table items(id int primary key, name text);
insert into items select g, 'x' from generate_series(1, 5) g;
"""


def _pg_bin_dir():
    if shutil.which("initdb") and shutil.which("pg_ctl"):
        return os.path.dirname(shutil.which("initdb"))
    candidates = sorted(glob.glob("/usr/lib/postgresql/*/bin"))
    return candidates[-1] if candidates else None


class VerifyBackupTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.bin = _pg_bin_dir()
        if not cls.bin or not shutil.which("bash"):
            raise unittest.SkipTest("PostgreSQL server binaries required")
        cls.tmp = tempfile.mkdtemp(prefix="verify_backup_")
        os.chmod(cls.tmp, 0o755)
        # PostgreSQL 서버는 root 로 실행할 수 없으므로 root 일 때는 postgres 계정으로 띄운다
        cls.as_pg = []
        if os.geteuid() == 0:
            if not shutil.which("runuser"):
                shutil.rmtree(cls.tmp, ignore_errors=True)
                raise unittest.SkipTest("cannot run PostgreSQL server as root")
            cls.as_pg = ["runuser", "-u", "postgres", "--"]
            shutil.chown(cls.tmp, "postgres")
        cls.data = os.path.join(cls.tmp, "data")
        cls.env = dict(os.environ, PATH=cls.bin + os.pathsep + os.environ["PATH"], PGHOST=cls.tmp, PGPORT=PORT)
        try:
            subprocess.run(
                cls.as_pg + [f"{cls.bin}/initdb", "-D", cls.data, "-U", DB_USER, "-A", "trust"],
                check=True, capture_output=True, cwd=cls.tmp,
            )
            subprocess.run(
                cls.as_pg + [f"{cls.bin}/pg_ctl", "-D", cls.data, "-w", "-l", os.path.join(cls.tmp, "log"),
                             "-o", f"-p {PORT} -k {cls.tmp} -c listen_addresses=''", "start"],
                check=True, capture_output=True, cwd=cls.tmp,
            )
        except (subprocess.CalledProcessError, OSError) as err:
            shutil.rmtree(cls.tmp, ignore_errors=True)
            raise unittest.SkipTest(f"could not start a temporary PostgreSQL server: {err}")
        cls.started = True
        cls._psql("postgres", "create database fridge")
        cls._psql("fridge", SCHEMA_SQL)
        cls.backup_dir = os.path.join(cls.tmp, "backups")
        os.mkdir(cls.backup_dir)
        dump = subprocess.run(
            ["pg_dump", "-U", DB_USER, "-d", "fridge", "--clean", "--if-exists"],
            check=True, capture_output=True, env=cls.env,
        ).stdout
        cls.good = os.path.join(cls.backup_dir, "fridge_pg_20261214_000000.sql.gz")
        with gzip.open(cls.good, "wb") as fh:
            fh.write(dump)

    @classmethod
    def tearDownClass(cls):
        if getattr(cls, "started", False):
            subprocess.run(cls.as_pg + [f"{cls.bin}/pg_ctl", "-D", cls.data, "-m", "immediate", "stop"],
                           capture_output=True, cwd=cls.tmp)
        if getattr(cls, "tmp", None):
            shutil.rmtree(cls.tmp, ignore_errors=True)

    @classmethod
    def _psql(cls, db, sql):
        return subprocess.run(
            ["psql", "-U", DB_USER, "-d", db, "-v", "ON_ERROR_STOP=1", "-X", "-q", "-At", "-c", sql],
            check=True, capture_output=True, text=True, env=cls.env,
        ).stdout.strip()

    def _write(self, name, sql):
        path = os.path.join(self.tmp, name)
        with gzip.open(path, "wt") as fh:
            fh.write(sql)
        return path

    def _run(self, *args, **env):
        merged = dict(self.env, VERIFY_PG_MODE="direct", BACKUP_DIR=self.backup_dir,
                      POSTGRES_USER=DB_USER, POSTGRES_DB="fridge")
        merged.update(env)
        return subprocess.run(["bash", str(SCRIPT), *args], capture_output=True, text=True, env=merged)

    def tearDown(self):
        # 성공·실패와 무관하게 임시 DB 가 남지 않아야 하고, 운영 DB 는 그대로여야 한다
        self.assertEqual(self._psql("postgres", "select count(*) from pg_database where datname like 'fridge_verify_%'"), "0")
        self.assertEqual(self._psql("fridge", "select count(*) from items"), "5")

    def test_latest_backup_is_restored_and_verified(self):
        result = self._run()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Backup verified by restore: fridge_pg_20261214_000000.sql.gz", result.stdout)
        self.assertIn("3 tables, 8 rows", result.stdout)
        self.assertIn("users=2 households=1 items=5", result.stdout)

    def test_truncated_archive_fails(self):
        bad = os.path.join(self.tmp, "truncated.sql.gz")
        with open(self.good, "rb") as src, open(bad, "wb") as dst:
            dst.write(src.read()[:200])
        result = self._run(bad)
        self.assertEqual(result.returncode, 1)
        self.assertIn("not a valid gzip archive", result.stderr)

    def test_empty_file_fails(self):
        empty = os.path.join(self.tmp, "empty.sql.gz")
        open(empty, "wb").close()
        result = self._run(empty)
        self.assertEqual(result.returncode, 1)
        self.assertIn("backup file is empty", result.stderr)

    def test_sql_error_during_restore_fails(self):
        result = self._run(self._write("badsql.sql.gz", "create tabel broken;\n"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("restore into temporary database failed", result.stderr)

    def test_missing_required_table_fails(self):
        result = self._run(self._write("partial.sql.gz", "create table users(id int); insert into users values (1);\n"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("required table 'households' is missing", result.stderr)

    def test_required_table_empty_while_live_has_rows_fails(self):
        sql = ("create table users(id int); insert into users values (1);\n"
               "create table households(id int); insert into households values (1);\n"
               "create table items(id int);\n")
        result = self._run(self._write("emptyitems.sql.gz", sql))
        self.assertEqual(result.returncode, 1)
        self.assertIn("required table 'items' is empty in the backup but has 5 rows", result.stderr)

    def test_no_backup_is_skipped(self):
        # Phase 103: 건너뜀은 성공(0)과 구분되는 종료 코드 3
        result = self._run(BACKUP_DIR=os.path.join(self.tmp, "nowhere"))
        self.assertEqual(result.returncode, 3, result.stderr)
        self.assertIn("skipping verification", result.stdout)

    def test_missing_file_argument_fails(self):
        result = self._run(os.path.join(self.tmp, "nope.sql.gz"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("backup file not found", result.stderr)


if __name__ == "__main__":
    unittest.main()
