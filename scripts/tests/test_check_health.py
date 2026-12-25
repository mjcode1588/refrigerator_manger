"""scripts/check_health.sh 테스트 (Phase 233).

임시 앱 폴더(server/.env, server/compose.prod.yml, 실제 scripts/update_caddy.sh 복사본)를 만들고
가짜 `docker`·`curl`·`openssl`·`sleep` 을 PATH 앞에 둡니다. 실제 Docker·네트워크는 쓰지 않습니다.
실행: python -m unittest discover -s scripts/tests -v
"""

import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = SCRIPTS / "check_health.sh"

FAKE_DOCKER = r"""#!/usr/bin/env bash
# docker compose -f FILE ps --services --status running
echo "docker $*" >> "$FAKE_LOG"
[ "${FAKE_DOCKER_EXIT:-0}" = 0 ] || exit "$FAKE_DOCKER_EXIT"
case "$*" in
  "compose -f "*" ps --services --status running") printf '%s\n' ${FAKE_RUNNING-api caddy postgres ai-worker ampere-watcher} ;;
  *) echo "unexpected docker call: $*" >&2; exit 64 ;;
esac
"""

FAKE_CURL = r"""#!/usr/bin/env bash
echo "curl $*" >> "$FAKE_LOG"
case "${FAKE_CURL:-ok}" in
  ok) echo '{"status":"ok"}' ;;
  empty) ;;  # Caddy 는 맞는 사이트가 없으면 빈 200 을 돌려준다
  *) exit 7 ;;
esac
"""

FAKE_OPENSSL = r"""#!/usr/bin/env bash
echo "openssl $*" >> "$FAKE_LOG"
case "$1" in
  s_client)
    [ "${FAKE_CERT_DAYS:-60}" = none ] && exit 1
    echo "-----BEGIN CERTIFICATE-----"
    ;;
  x509)
    cat >/dev/null
    [ "${FAKE_CERT_DAYS:-60}" = none ] && exit 1
    echo "notAfter=$(LC_ALL=C date -u -d "+${FAKE_CERT_DAYS:-60} days +1 hour" '+%b %e %H:%M:%S %Y GMT')"
    ;;
esac
"""


@unittest.skipUnless(shutil.which("bash"), "bash required")
class CheckHealthTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="check_health_"))
        self.app = self.tmp / "app"
        (self.app / "server").mkdir(parents=True)
        (self.app / "scripts").mkdir()
        self.env_file = self.app / "server" / ".env"
        self.write_env()
        (self.app / "server" / "compose.prod.yml").write_text("services: {}\n")
        shutil.copy(SCRIPTS / "update_caddy.sh", self.app / "scripts" / "update_caddy.sh")
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self.log = self.tmp / "calls.log"
        self.log.write_text("")
        for name, body in (
            ("docker", FAKE_DOCKER),
            ("curl", FAKE_CURL),
            ("openssl", FAKE_OPENSSL),
            ("sleep", "#!/usr/bin/env bash\nexit 0\n"),
        ):
            fake = self.bin / name
            fake.write_text(body)
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def write_env(self, site="fridge.example.com", profiles="local-db,py-ai"):
        self.env_file.write_text(
            f"COMPOSE_PROFILES={profiles}\n"
            "JWT_SECRET=SECRET-TOKEN-VALUE\n"
            "POSTGRES_PASSWORD=SECRET-DB-PASSWORD\n"
            f"SITE_ADDRESS={site}\n"
        )

    def env(self, **env):
        return {
            **os.environ,
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "APP_DIR": str(self.app),
            "FAKE_LOG": str(self.log),
            "HEALTH_TRIES": "2",
            "MIN_FREE_MB": "1",
            **env,
        }

    def run_check(self, **env):
        return subprocess.run(["bash", str(SCRIPT)], env=self.env(**env), capture_output=True, text=True, timeout=60)

    def calls(self):
        return self.log.read_text()

    def test_healthy(self):
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        for svc in ("api", "caddy", "postgres", "ai-worker", "ampere-watcher"):
            self.assertIn(f"OK: the {svc} container is running.", r.stdout)
        self.assertIn("OK: the API answers through caddy", r.stdout)
        self.assertIn("OK: the TLS certificate for fridge.example.com is valid for 60 more days.", r.stdout)
        self.assertIn("MB free on the root filesystem.", r.stdout)
        self.assertEqual(r.stdout.strip().splitlines()[-1], "RESULT: the service is healthy.")
        self.assertNotIn("PROBLEM", r.stdout)
        # Caddy 를 거쳐(사이트 이름 + 127.0.0.1) 확인하고, 인증서도 사이트 이름(SNI)으로 묻는다
        self.assertIn("--resolve fridge.example.com:443:127.0.0.1 https://fridge.example.com/api/v1/health", self.calls())
        self.assertIn("openssl s_client -servername fridge.example.com -connect 127.0.0.1:443", self.calls())

    def test_prints_no_secrets(self):
        for env in ({}, {"FAKE_RUNNING": "caddy", "FAKE_CURL": "down", "FAKE_CERT_DAYS": "5"}):
            r = self.run_check(**env)
            self.assertNotIn("SECRET", r.stdout + r.stderr)

    def test_api_container_missing_is_a_problem(self):
        r = self.run_check(FAKE_RUNNING="caddy postgres ai-worker ampere-watcher")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: the api container is not running.", r.stdout)
        self.assertIn("OK: the caddy container is running.", r.stdout)
        self.assertEqual(r.stdout.strip().splitlines()[-1], "RESULT: 1 problem(s).")

    def test_postgres_missing_is_a_problem_only_with_the_local_db_profile(self):
        r = self.run_check(FAKE_RUNNING="api caddy")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: the postgres container is not running.", r.stdout)
        self.write_env(profiles="py-ai")
        r = self.run_check(FAKE_RUNNING="api caddy ai-worker ampere-watcher")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("postgres", r.stdout)

    def test_optional_services_absent_is_only_a_note(self):
        r = self.run_check(FAKE_RUNNING="api caddy postgres")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("NOTE: the optional ai-worker container is not running.", r.stdout)
        self.assertIn("NOTE: the optional ampere-watcher container is not running.", r.stdout)
        self.assertIn("RESULT: the service is healthy.", r.stdout)

    def test_ai_worker_is_not_mentioned_without_its_profile(self):
        self.write_env(profiles="local-db")
        r = self.run_check(FAKE_RUNNING="api caddy postgres ampere-watcher")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertNotIn("ai-worker", r.stdout)

    def test_docker_compose_failure_is_a_problem(self):
        r = self.run_check(FAKE_DOCKER_EXIT="1")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: docker compose could not list the containers.", r.stdout)

    def test_caddy_not_answering_is_a_problem(self):
        for mode in ("down", "empty"):
            self.log.write_text("")
            r = self.run_check(FAKE_CURL=mode)
            self.assertEqual(r.returncode, 1, r.stdout)
            self.assertIn("PROBLEM: the API does not answer through caddy (/api/v1/health, 2 tries).", r.stdout)
            self.assertEqual(self.calls().count("curl "), 2)

    def test_certificate_expiring_in_5_days_is_a_problem(self):
        r = self.run_check(FAKE_CERT_DAYS="5")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: the TLS certificate for fridge.example.com expires in 5 day(s) (limit 14)", r.stdout)

    def test_certificate_limit_boundary_and_override(self):
        r = self.run_check(FAKE_CERT_DAYS="14")
        self.assertEqual(r.returncode, 1, r.stdout)
        r = self.run_check(FAKE_CERT_DAYS="15")
        self.assertEqual(r.returncode, 0, r.stdout)
        r = self.run_check(FAKE_CERT_DAYS="5", CERT_MIN_DAYS="3")
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_expired_or_unreadable_certificate_is_a_problem(self):
        r = self.run_check(FAKE_CERT_DAYS="-3")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: the TLS certificate for fridge.example.com has expired.", r.stdout)
        r = self.run_check(FAKE_CERT_DAYS="none")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: could not read the TLS certificate served for fridge.example.com.", r.stdout)

    def test_http_sites_skip_the_certificate_quietly(self):
        for site in (":80", "", "http://fridge.example.com", "203.0.113.7"):
            self.log.write_text("")
            self.write_env(site=site)
            r = self.run_check(FAKE_CERT_DAYS="5")
            self.assertEqual(r.returncode, 0, f"{site!r}: {r.stdout}{r.stderr}")
            self.assertNotIn("certificate", r.stdout)
            self.assertNotIn("openssl", self.calls())
            self.assertIn("OK: the API answers through caddy", r.stdout)

    def test_first_site_address_is_used(self):
        self.write_env(site="https://fridge.example.com:443, www.example.com")
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertIn("certificate for fridge.example.com is valid", r.stdout)

    def test_missing_openssl_skips_the_certificate_quietly(self):
        # bash 내장 명령만으로는 부족하므로 필요한 도구만 연결한 PATH 를 만든다 (openssl 없음)
        (self.bin / "openssl").unlink()
        for tool in ("bash", "env", "grep", "tail", "cut", "tr", "date", "df", "awk", "sed", "seq", "dirname", "timeout", "cat"):
            real = shutil.which(tool)
            if real is None:
                self.skipTest(f"{tool} required")
            (self.bin / tool).symlink_to(real)
        r = self.run_check(PATH=str(self.bin))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("certificate", r.stdout)
        self.assertIn("RESULT: the service is healthy.", r.stdout)

    def test_low_disk_space_is_a_problem(self):
        r = self.run_check(MIN_FREE_MB="999999999")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("MB is free on the root filesystem (limit 999999999).", r.stdout)

    def test_several_problems_are_counted(self):
        r = self.run_check(FAKE_RUNNING="postgres", FAKE_CURL="down", FAKE_CERT_DAYS="5")
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertEqual(r.stdout.strip().splitlines()[-1], "RESULT: 4 problem(s).")

    def test_unreadable_app_folder_is_a_problem(self):
        self.env_file.unlink()
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("cannot read server/.env", r.stdout)
        self.assertEqual(self.calls(), "")

    def test_old_update_caddy_without_check_only_is_never_run(self):
        # --check-only 를 모르는 예전 스크립트를 부르면 Caddy 이미지를 갱신해 버린다
        marker = self.tmp / "ran"
        (self.app / "scripts" / "update_caddy.sh").write_text(f"#!/usr/bin/env bash\ntouch {marker}\n")
        r = self.run_check()
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("PROBLEM: scripts/update_caddy.sh (with --check-only) is missing", r.stdout)
        self.assertFalse(marker.exists())

    def test_changes_nothing_on_the_vm(self):
        # 읽기 전용: docker 는 ps 한 번만 부른다 (가짜 docker 는 다른 호출을 64 로 거부한다)
        self.run_check()
        docker_calls = [line for line in self.calls().splitlines() if line.startswith("docker ")]
        self.assertEqual(len(docker_calls), 1, docker_calls)
        self.assertTrue(docker_calls[0].endswith("ps --services --status running"))

    def test_runs_from_stdin_like_the_workflow(self):
        # backup-check.yml: ssh ... bash -s -- "$OCI_APP_DIR" < scripts/check_health.sh
        env = self.env()
        del env["APP_DIR"]
        with SCRIPT.open() as fh:
            r = subprocess.run(["bash", "-s", "--", str(self.app)], stdin=fh, env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(r.stdout.strip().splitlines()[-1], "RESULT: the service is healthy.")
        self.assertIn("OK: the TLS certificate", r.stdout)


if __name__ == "__main__":
    unittest.main()
