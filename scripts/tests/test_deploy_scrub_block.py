"""Phase 265: 배포 워크플로의 저장분 정리(scrub-location-data) 단계 점검.

- 글자 검사: 제한 시간, stdin 차단, 백업이 실제로 만들어졌을 때만 적용, 6시간 안의 정리 전 백업 재사용,
  상태 확인(`SWITCHED=0`) 뒤에 있는지
- 동작 검사: 그 단계만 떼어 가짜 docker·backup_db.sh 로 돌려 본다(네트워크·실제 DB 없음)

실행: python -m unittest discover -s scripts/tests -v
"""

import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import textwrap
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github" / "workflows" / "deploy-server.yml"
BACKUP_SCRIPT = ROOT / "scripts" / "backup_db.sh"
START = "SCRUB_CMD=("
END = "# Phase 180:"


def _workflow_lines() -> list[str]:
    return WORKFLOW.read_text(encoding="utf-8").splitlines()


def _block_lines() -> list[str]:
    """정리 단계(`SCRUB_CMD=(` 부터 다음 단계 주석 앞까지)의 줄."""
    lines = _workflow_lines()
    starts = [i for i, line in enumerate(lines) if line.strip().startswith(START)]
    assert len(starts) == 1, starts
    end = next(i for i in range(starts[0], len(lines)) if lines[i].strip().startswith(END))
    return lines[starts[0]:end]


def _block_code() -> str:
    return "\n".join(line for line in _block_lines() if not line.lstrip().startswith("#"))


class ScrubBlockTextTest(unittest.TestCase):
    def test_block_runs_after_the_health_check_switch(self):
        lines = _workflow_lines()
        code = [(i, line.strip()) for i, line in enumerate(lines) if not line.lstrip().startswith("#")]
        scrub = next(i for i, line in code if line.startswith(START))
        final_exit = next(i for i, line in code if line == 'exit "$CADDY_FAILED"')
        # 정리 단계 바로 앞의 `SWITCHED=0`(되돌리기 함수 안의 것이 아니라 상태 확인을 통과한 자리)
        switched = max(i for i, line in code if line == "SWITCHED=0" and i < scrub)
        health = max(i for i, line in code
                     if "curl -fsS http://127.0.0.1:8000/api/v1/health" in line and i < switched)
        image_check = max(i for i, line in code if 'if [ "$RUNNING_IMAGE" != "$EXPECTED_IMAGE" ]' in line)
        self.assertLess(health, image_check)
        self.assertLess(image_check, switched)
        # 새 버전이 정상 기동한 뒤(되돌리지 않는 구간)이고, 배포 결과를 정하는 exit 보다 앞이다
        self.assertLess(switched, scrub)
        self.assertLess(scrub, final_exit)
        # 정리 단계 뒤의 단계(Caddy 이미지 갱신·이미지 정리)는 그대로 이어진다
        after = "\n".join(line for i, line in code if scrub < i < final_exit)
        self.assertIn("bash scripts/update_caddy.sh </dev/null || true", after)
        self.assertIn("docker image prune -f", after)

    def test_scrub_commands_have_a_timeout_and_no_stdin(self):
        code = _block_code()
        # (a) 미리보기·적용 모두 같은 명령 배열을 쓰고, 그 배열이 timeout 300 으로 시작한다
        self.assertIn(
            "SCRUB_CMD=(timeout 300 docker compose -f server/compose.prod.yml exec -T api"
            " /app/fridge-server scrub-location-data)",
            code,
        )
        self.assertIn('SCRUB_PREVIEW=$("${SCRUB_CMD[@]}" </dev/null 2>&1)', code)
        self.assertIn('"${SCRUB_CMD[@]}" --apply </dev/null', code)
        # ssh `bash -s` 로 전달되는 스크립트: docker·backup 호출이 stdin 을 물려받으면 뒤 스크립트를 삼킨다
        for line in code.splitlines():
            if "docker compose" in line and "exec" in line:
                self.assertIn("exec -T", line)
            if '"${SCRUB_CMD[@]}"' in line or "scripts/backup_db.sh" in line:
                self.assertIn("</dev/null", line, line.strip())
        self.assertEqual(code.count("docker compose"), 1)

    def test_apply_needs_a_backup_that_was_really_created(self):
        code = _block_code()
        # (b) 백업 출력의 "backup created" 줄이 있어야 적용한다 — backup_db.sh 가 실제로 그 줄을 적는다
        self.assertIn(
            "SCRUB_BACKUP_OUT=$(BACKUP_TAG=_prescrub UPLOAD_BACKUP=0 VERIFY_BACKUP=0"
            " bash scripts/backup_db.sh </dev/null 2>&1)",
            code,
        )
        self.assertIn("grep -q 'backup created: '", code)
        self.assertIn("no backup was created; stored data was NOT scrubbed", code)
        self.assertIn('if [ "$SCRUB_BACKUP_OK" = 1 ]; then', code)
        self.assertEqual(code.count("--apply </dev/null"), 1)
        backup = BACKUP_SCRIPT.read_text(encoding="utf-8")
        self.assertIn("PostgreSQL backup created: ${OUT_FILE}", backup)
        self.assertIn("SQLite backup created: ${OUT_FILE}", backup)
        self.assertIn("skipping backup.", backup)
        # 적용 줄은 백업 확인 안쪽에만 있다
        lines = code.splitlines()
        guard = next(i for i, line in enumerate(lines) if 'if [ "$SCRUB_BACKUP_OK" = 1 ]; then' in line)
        apply = next(i for i, line in enumerate(lines) if "--apply </dev/null" in line)
        self.assertEqual(apply, guard + 1)

    def test_recent_prescrub_backup_is_reused(self):
        code = _block_code()
        # (c) backup_db.sh 의 폴더·이름 규칙과 같다: ${BACKUP_DIR:-$HOME/fridge_backups}/fridge_<종류>_<시각><표시>.<확장자>.gz
        self.assertIn('SCRUB_BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"', code)
        self.assertIn("-name 'fridge_*_prescrub*.gz'", code)
        self.assertIn("-mmin -360", code)
        backup = BACKUP_SCRIPT.read_text(encoding="utf-8")
        self.assertIn('BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"', backup)
        self.assertIn('OUT_FILE="${BACKUP_DIR}/fridge_pg_${TIMESTAMP}${BACKUP_TAG}.sql.gz"', backup)
        self.assertIn('OUT_FILE="${BACKUP_DIR}/fridge_sqlite_${TIMESTAMP}${BACKUP_TAG}.db.gz"', backup)
        # 재사용을 먼저 보고, 없을 때만 새 백업을 만든다
        self.assertLess(code.index("RECENT_PRESCRUB=$("), code.index("bash scripts/backup_db.sh"))
        self.assertIn('if [ -n "$RECENT_PRESCRUB" ]; then', code)
        self.assertIn("elif SCRUB_BACKUP_OUT=$(", code)

    def test_failures_only_warn(self):
        code = _block_code()
        self.assertNotIn("exit", code)
        self.assertNotIn("::error::", code)
        self.assertGreaterEqual(code.count("::warning::"), 4)


PREVIEW_CHANGES = "위치·가격 정보 정리: 미리보기(아무것도 바꾸지 않았습니다).\n- households.region_name: 바꿀 1행"
PREVIEW_CLEAN = PREVIEW_CHANGES + "\n바꿀 것이 없습니다."

FAKE_DOCKER = """#!/usr/bin/env bash
# 가짜 docker: 인자를 기록하고 stdin 이 막혀 있는지 확인한다
if [ -t 0 ] || [ -n "$(cat)" ]; then echo "stdin-not-null" >> "$FAKE_LOG"; fi
echo "docker $*" >> "$FAKE_LOG"
case " $* " in
  *" --apply "*) echo "applied"; exit "${FAKE_APPLY_RC:-0}" ;;
  *) [ "${FAKE_PREVIEW_SLEEP:-0}" = 0 ] || sleep "$FAKE_PREVIEW_SLEEP"
     printf '%s\\n' "$FAKE_PREVIEW"; exit "${FAKE_PREVIEW_RC:-0}" ;;
esac
"""

FAKE_BACKUP = """#!/usr/bin/env bash
echo "backup tag=${BACKUP_TAG:-} upload=${UPLOAD_BACKUP:-} verify=${VERIFY_BACKUP:-}" >> "$FAKE_LOG"
case "${FAKE_BACKUP_MODE:-created}" in
  created)
    mkdir -p "$HOME/fridge_backups"
    out="$HOME/fridge_backups/fridge_pg_20270101_000000${BACKUP_TAG}.sql.gz"
    echo data > "$out"
    echo "[2027-01-01 00:00:00 UTC] PostgreSQL backup created: $out"
    echo "[2027-01-01 00:00:00 UTC] Rotation complete (retention=14d)." ;;
  skipped)
    echo "[2027-01-01 00:00:00 UTC] No local PostgreSQL (COMPOSE_PROFILES without local-db) or SQLite file; skipping backup." ;;
  failed)
    echo "[2027-01-01 00:00:00 UTC] ERROR: no backup was created." >&2
    exit 1 ;;
esac
"""


@unittest.skipUnless(shutil.which("bash") and shutil.which("timeout"), "bash·timeout 이 필요합니다")
class ScrubBlockBehaviourTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="scrub-block-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        (self.tmp / "bin").mkdir()
        (self.tmp / "scripts").mkdir()
        (self.tmp / "home").mkdir()
        for path, body in ((self.tmp / "bin" / "docker", FAKE_DOCKER),
                           (self.tmp / "scripts" / "backup_db.sh", FAKE_BACKUP)):
            path.write_text(body, encoding="utf-8")
            path.chmod(path.stat().st_mode | stat.S_IXUSR)
        block = textwrap.dedent("\n".join(_block_lines()))
        (self.tmp / "block.sh").write_text(
            "set -euo pipefail\n" + block + "\necho AFTER_BLOCK\n", encoding="utf-8")
        self.log = self.tmp / "log"

    def run_block(self, preview=PREVIEW_CHANGES, block=None, **env):
        self.log.write_text("", encoding="utf-8")
        full_env = {
            "PATH": f"{self.tmp / 'bin'}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.tmp / "home"),
            "FAKE_LOG": str(self.log),
            "FAKE_PREVIEW": preview,
            **{k: str(v) for k, v in env.items()},
        }
        done = subprocess.run(
            ["bash", str(block or self.tmp / "block.sh")], cwd=self.tmp, env=full_env,
            stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60, check=False)
        calls = self.log.read_text(encoding="utf-8").splitlines()
        # 어떤 경우에도 실패로 끝나지 않고 다음 단계로 넘어간다
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual(done.stdout.splitlines()[-1], "AFTER_BLOCK", done.stdout)
        self.assertNotIn("stdin-not-null", calls)
        return done, calls

    def backups(self, calls):
        return [c for c in calls if c.startswith("backup ")]

    def applies(self, calls):
        return [c for c in calls if c.startswith("docker ") and c.endswith(" --apply")]

    def test_clean_database_takes_no_backup_and_applies_nothing(self):
        done, calls = self.run_block(preview=PREVIEW_CLEAN)
        self.assertIn("Location data scrub: nothing to change.", done.stdout)
        self.assertEqual(
            calls, ["docker compose -f server/compose.prod.yml exec -T api /app/fridge-server scrub-location-data"])
        self.assertEqual(done.stderr, "")

    def test_changes_are_applied_after_a_created_backup(self):
        done, calls = self.run_block()
        self.assertEqual(self.backups(calls), ["backup tag=_prescrub upload=0 verify=0"])
        self.assertEqual(len(self.applies(calls)), 1)
        self.assertLess(calls.index(self.backups(calls)[0]), calls.index(self.applies(calls)[0]))
        self.assertIn("backup created: ", done.stdout)
        self.assertNotIn("::warning::", done.stderr)

    def test_no_local_database_means_no_scrub(self):
        # backup_db.sh 는 로컬 DB 가 없으면 0 으로 끝난다 — 백업 없이 적용하면 안 된다
        done, calls = self.run_block(FAKE_BACKUP_MODE="skipped")
        self.assertEqual(len(self.backups(calls)), 1)
        self.assertEqual(self.applies(calls), [])
        self.assertIn("::warning::no backup was created; stored data was NOT scrubbed.", done.stderr)

    def test_failed_backup_means_no_scrub(self):
        done, calls = self.run_block(FAKE_BACKUP_MODE="failed")
        self.assertEqual(self.applies(calls), [])
        self.assertIn("::warning::pre-scrub backup failed", done.stderr)
        # 백업이 실패한 까닭(스크립트 출력)은 로그에 남는다
        self.assertIn("ERROR: no backup was created.", done.stdout)

    def _existing_backup(self, name, age_minutes, size=4):
        folder = self.tmp / "home" / "fridge_backups"
        folder.mkdir(exist_ok=True)
        path = folder / name
        path.write_bytes(b"x" * size)
        when = time.time() - age_minutes * 60
        os.utime(path, (when, when))
        return path

    def test_recent_prescrub_backup_is_reused_instead_of_dumping_again(self):
        self._existing_backup("fridge_pg_20270101_000000_prescrub.sql.gz", 300)
        done, calls = self.run_block()
        self.assertEqual(self.backups(calls), [])
        self.assertEqual(len(self.applies(calls)), 1)
        self.assertIn("reusing the pre-scrub backup made within the last 6 hours"
                      " (fridge_pg_20270101_000000_prescrub.sql.gz)", done.stdout)
        # 다른 폴더(BACKUP_DIR)를 쓰는 VM 에서도 같은 폴더를 본다
        other = self.tmp / "elsewhere"
        other.mkdir()
        done, calls = self.run_block(BACKUP_DIR=other)
        self.assertEqual(len(self.backups(calls)), 1)

    def test_old_or_unrelated_backups_are_not_reused(self):
        self._existing_backup("fridge_pg_20261231_000000_prescrub.sql.gz", 361)  # 6시간 넘음
        self._existing_backup("fridge_pg_20270101_000000_predeploy.sql.gz", 5)  # 다른 표시
        self._existing_backup("fridge_pg_20270101_000000.sql.gz", 5)  # 정기 백업
        self._existing_backup("fridge_pg_20270101_010000_prescrub.sql.gz.tmp", 5)  # 쓰다 만 파일
        self._existing_backup("fridge_pg_20270101_020000_prescrub.sql.gz.verified", 5)  # 검증 표시
        self._existing_backup("fridge_pg_20270101_030000_prescrub.sql.gz", 5, size=0)  # 빈 파일
        done, calls = self.run_block()
        self.assertEqual(len(self.backups(calls)), 1)
        self.assertEqual(len(self.applies(calls)), 1)
        self.assertNotIn("reusing", done.stdout)

    def test_preview_failure_changes_nothing(self):
        done, calls = self.run_block(FAKE_PREVIEW_RC=1)
        self.assertEqual(self.backups(calls) + self.applies(calls), [])
        self.assertIn("::warning::scrub-location-data preview failed or timed out; nothing was changed.",
                      done.stderr)

    def test_apply_failure_only_warns(self):
        done, calls = self.run_block(FAKE_APPLY_RC=1)
        self.assertEqual(len(self.applies(calls)), 1)
        self.assertIn("::warning::scrub-location-data --apply failed or timed out", done.stderr)

    def test_hung_preview_is_cut_off_by_the_timeout(self):
        # 같은 단계를 제한 시간만 1초로 바꿔 돌린다(멈춘 명령이 배포를 붙잡지 않는지)
        text = (self.tmp / "block.sh").read_text(encoding="utf-8")
        self.assertEqual(text.count("SCRUB_CMD=(timeout 300 "), 1)
        quick = self.tmp / "quick.sh"
        quick.write_text(text.replace("SCRUB_CMD=(timeout 300 ", "SCRUB_CMD=(timeout 1 "), encoding="utf-8")
        started = time.monotonic()
        done, calls = self.run_block(block=quick, FAKE_PREVIEW_SLEEP=20)
        self.assertLess(time.monotonic() - started, 15)
        self.assertEqual(self.backups(calls) + self.applies(calls), [])
        self.assertIn("preview failed or timed out", done.stderr)


if __name__ == "__main__":
    unittest.main()
