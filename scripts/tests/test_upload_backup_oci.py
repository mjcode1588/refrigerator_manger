"""scripts/upload_backup_oci.sh 단위 테스트 (Phase 40).

로컬 HTTP 서버를 OCI Object Storage PAR 엔드포인트처럼 띄우고, curl 래퍼로
https://objectstorage... URL 을 로컬 서버로 돌려 업로드 동작을 검증합니다.
실행: python -m unittest discover -s scripts/tests -v
"""

import base64
import hashlib
import http.server
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import threading
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "upload_backup_oci.sh"
PAR = "https://objectstorage.ap-chuncheon-1.oraclecloud.com/p/TOKEN123/n/ns/b/fridge-db-backups/o/"


class _Handler(http.server.BaseHTTPRequestHandler):
    def do_PUT(self):  # noqa: N802
        srv = self.server
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        srv.requests.append((self.path, dict(self.headers), body))
        code = srv.responses.pop(0) if srv.responses else 200
        if code == 200:
            want = base64.b64encode(hashlib.md5(body).digest()).decode()
            if self.headers.get("Content-MD5") != want:
                code = 400
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *args):
        pass


@unittest.skipUnless(shutil.which("curl") and shutil.which("openssl"), "curl/openssl required")
class UploadBackupOciTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.server = http.server.HTTPServer(("127.0.0.1", 0), _Handler)
        self.server.requests = []
        self.server.responses = []
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        port = self.server.server_address[1]
        # https PAR URL 을 로컬 http 서버로 바꿔 실제 curl 을 호출하는 래퍼
        wrapper = self.tmp / "curl"
        wrapper.write_text(
            "#!/usr/bin/env bash\n"
            "args=()\n"
            'for a in "$@"; do\n'
            '  case "$a" in https://objectstorage.*) a="http://127.0.0.1:' + str(port) + '/${a#https://*/}";; esac\n'
            '  args+=("$a")\n'
            "done\n"
            'exec curl "${args[@]}"\n'
        )
        wrapper.chmod(wrapper.stat().st_mode | stat.S_IEXEC)
        self.backup = self.tmp / "fridge_pg_20261214_183000.sql.gz"
        self.backup.write_bytes(os.urandom(4096))
        self.home = self.tmp / "home"
        self.home.mkdir()
        self.env = {
            "PATH": os.environ["PATH"],
            "HOME": str(self.home),
            "CURL_BIN": str(wrapper),
            "OCI_BACKUP_RETRY_BASE_SECONDS": "0",
        }

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_script(self, *args, **env):
        return subprocess.run(
            ["bash", str(SCRIPT), *args],
            env={**self.env, **env},
            capture_output=True,
            text=True,
            timeout=60,
        )

    def write_par_file(self, url=PAR):
        par = self.home / ".config" / "fridge" / "oci_backup_par_url"
        par.parent.mkdir(parents=True)
        par.write_text(url + "\n")
        par.chmod(0o600)

    def test_uploads_file_with_md5_and_prefix(self):
        self.write_par_file()
        r = self.run_script(str(self.backup))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(self.server.requests), 1)
        path, headers, body = self.server.requests[0]
        self.assertEqual(path, "/p/TOKEN123/n/ns/b/fridge-db-backups/o/db/" + self.backup.name)
        self.assertEqual(body, self.backup.read_bytes())
        self.assertEqual(headers["Content-Type"], "application/gzip")
        self.assertIn("Uploaded to OCI Object Storage: db/" + self.backup.name, r.stdout)
        self.assertNotIn("TOKEN123", r.stdout + r.stderr, "PAR token must not be logged")

    def test_skips_when_par_not_configured(self):
        r = self.run_script(str(self.backup))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("not configured", r.stdout)
        self.assertEqual(self.server.requests, [])

    def test_retries_transient_errors(self):
        self.server.responses = [503, 500]
        r = self.run_script(str(self.backup), OCI_BACKUP_PAR_URL=PAR)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(self.server.requests), 3)

    def test_fails_after_max_attempts(self):
        self.server.responses = [503] * 10
        r = self.run_script(str(self.backup), OCI_BACKUP_PAR_URL=PAR, OCI_BACKUP_MAX_ATTEMPTS="3")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(len(self.server.requests), 3)
        self.assertIn("upload failed after 3 attempts", r.stdout)
        self.assertNotIn("TOKEN123", r.stdout + r.stderr)

    def test_rejects_non_bucket_par(self):
        r = self.run_script(str(self.backup), OCI_BACKUP_PAR_URL="https://example.com/upload")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.server.requests, [])

    def test_accepts_par_without_trailing_slash(self):
        r = self.run_script(str(self.backup), OCI_BACKUP_PAR_URL=PAR.rstrip("/"))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(self.server.requests[0][0].endswith("/o/db/" + self.backup.name))

    def test_missing_file_is_usage_error(self):
        r = self.run_script(str(self.tmp / "nope.gz"), OCI_BACKUP_PAR_URL=PAR)
        self.assertEqual(r.returncode, 2)


if __name__ == "__main__":
    unittest.main()
