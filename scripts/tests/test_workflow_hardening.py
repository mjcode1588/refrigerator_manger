"""Phase 238/239: VM 작업 워크플로의 임시 파일 위치·호스트 키 경고 점검 (글자 검사, 네트워크 없음).

실행: python -m unittest discover -s scripts/tests -v
"""

import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github" / "workflows"
VM_WORKFLOWS = ("backup-check.yml", "deploy-server.yml", "setup-oci-backup.yml")


def _code_lines(name: str) -> list[str]:
    """주석 줄을 뺀 줄 목록 (주석에는 예전 경로를 설명으로 남겨 둔다)."""
    text = (WORKFLOWS / name).read_text(encoding="utf-8")
    return [line for line in text.splitlines() if not line.lstrip().startswith("#")]


class PrivateUploadDirTest(unittest.TestCase):
    def test_no_fixed_tmp_paths_for_uploads(self):
        for name in ("deploy-server.yml", "setup-oci-backup.yml"):
            for line in _code_lines(name):
                self.assertNotRegex(line, r"/tmp/fridge", f"{name}: {line.strip()}")
                self.assertNotRegex(line, r":/tmp/", f"{name}: scp must not target /tmp: {line.strip()}")

    def test_uploads_go_to_a_private_mktemp_dir_that_is_removed(self):
        for name, var in (("deploy-server.yml", "REMOTE_DIR"), ("setup-oci-backup.yml", "REMOTE_PAR_DIR")):
            code = "\n".join(_code_lines(name))
            self.assertIn("umask 077", code, name)
            self.assertIn('mktemp -d "$HOME/.fridge_deploy.XXXXXX"', code, name)
            # 원격 경로는 안전한 글자만 받은 뒤에 쓴다
            # 문자열 전체 일치(여러 줄 출력은 통과하지 못한다)
            self.assertIn(r"\.fridge_deploy\.[A-Za-z0-9]{6}$'", code, name)
            self.assertIn('=~ $DIR_RE ]]', code, name)
            self.assertNotIn("grep -Eqx '/[A-Za-z0-9/._-]+/", code, name)
            self.assertRegex(code, r"rm -rf -- '\$\{" + var + r"\}'", name)
            # scp 대상은 그 폴더 안
            targets = re.findall(r"\$\{OCI_USER\}@\$\{OCI_HOST\}:(\S+?)\"", code)
            self.assertTrue(targets, name)
            for target in targets:
                self.assertTrue(target.startswith("${REMOTE_DIR}/"), f"{name}: {target}")

    def test_remote_scripts_check_the_directory_before_using_it(self):
        deploy = "\n".join(_code_lines("deploy-server.yml"))
        self.assertIn('"$HOME"/.fridge_deploy.??????) ;;', deploy)
        self.assertIn('gunzip -c "$IMAGE_DIR/fridge-server.tar.gz" | docker load', deploy)
        self.assertIn('gunzip -c "$IMAGE_DIR/fridge-ai-worker.tar.gz" | docker load', deploy)
        self.assertIn("trap cleanup_remote_dir EXIT", deploy)
        setup = "\n".join(_code_lines("setup-oci-backup.yml"))
        self.assertIn('"$HOME"/.fridge_deploy.??????) ;;', setup)
        self.assertIn('"$PAR_TMP_DIR/par_url" "$PAR_DIR/oci_backup_par_url"', setup)
        self.assertIn("trap cleanup_par_tmp EXIT", setup)
        self.assertIn("if: always() && env.REMOTE_PAR_DIR != ''", setup)


class ApkDeployPrivateUploadDirTest(unittest.TestCase):
    """Phase 239: APK 배포 워크플로도 같은 방식(비공개 폴더·경고)을 쓴다."""

    NAME = "deploy-android-apk.yml"

    def test_apk_is_not_uploaded_to_tmp(self):
        for line in _code_lines(self.NAME):
            self.assertNotRegex(line, r":/tmp/", line.strip())
            self.assertNotIn("REMOTE_TMP_APK", line)
            self.assertNotRegex(line, r"/tmp/\$\{APK_NAME\}", line.strip())

    def test_apk_goes_to_a_private_mktemp_dir_that_is_removed(self):
        lines = _code_lines(self.NAME)
        code = "\n".join(lines)
        self.assertIn("umask 077", code)
        self.assertIn('mktemp -d "$HOME/.fridge_deploy.XXXXXX"', code)
        self.assertIn("-name '.fridge_deploy.*' -mmin +120", code)
        self.assertIn(r"DIR_RE='^/[A-Za-z0-9/._-]+/\.fridge_deploy\.[A-Za-z0-9]{6}$'", code)
        self.assertIn('if ! [[ "$REMOTE_DIR" =~ $DIR_RE ]]; then', code)
        self.assertRegex(code, r"rm -rf -- '\$\{REMOTE_DIR\}'")
        targets = re.findall(r"\$\{OCI_USER\}@\$\{OCI_HOST\}:(\S+?)\"", code)
        self.assertEqual(targets, ["${REMOTE_DIR}/${APK_NAME}"])
        # 순서: 폴더 만들기 → 글자 검사 → 지우기 예약(trap) → 올리기 → 원격 스크립트
        order = [
            next(i for i, line in enumerate(lines) if needle in line)
            for needle in (
                'mktemp -d "$HOME/.fridge_deploy.XXXXXX"',
                "=~ $DIR_RE ]]",
                "trap cleanup_remote_dir EXIT",
                ":${REMOTE_DIR}/${APK_NAME}",
                "printf 'export REMOTE_DIR=%q",
            )
        ]
        self.assertEqual(order, sorted(order))

    def test_remote_script_checks_the_directory_before_moving_the_apk(self):
        lines = _code_lines(self.NAME)
        code = "\n".join(lines)
        self.assertIn('"$HOME"/.fridge_deploy.??????) ;;', code)
        self.assertIn('[ ! -O "$REMOTE_DIR" ]', code)
        move = 'mv -f "${REMOTE_DIR}/${APK_NAME}" "${REMOTE_RELEASES_DIR}/${APK_NAME}"'
        self.assertIn(move, code)
        check = next(i for i, line in enumerate(lines) if '"$HOME"/.fridge_deploy.??????) ;;' in line)
        self.assertLess(check, next(i for i, line in enumerate(lines) if move in line))
        # 낮은 versionCode 가 latest.json 을 되돌리지 않는 검사는 그대로
        self.assertIn('[ "${VERSION_CODE}" -lt "${CURRENT_CODE}" ]', code)

    def test_host_key_fallback_warns(self):
        lines = _code_lines(self.NAME)
        fallback = [i for i, line in enumerate(lines) if 'SSH_STRICT_HOST_KEY="accept-new"' in line]
        self.assertEqual(len(fallback), 1)
        warning = lines[fallback[0] - 1]
        self.assertIn("::warning title=SSH host key is not verified::", warning)
        self.assertIn("OCI_SSH_KNOWN_HOSTS", warning)
        self.assertIn("ssh-keyscan -t ed25519 HOST", warning)
        self.assertIn('SSH_STRICT_HOST_KEY="yes"', "\n".join(lines))

    def test_warning_text_is_identical_across_vm_workflows(self):
        def warning(name):
            found = [line.strip() for line in _code_lines(name) if "::warning title=SSH host key is not verified::" in line]
            self.assertEqual(len(found), 1, name)
            return found[0]

        expected = warning("deploy-server.yml")
        for name in VM_WORKFLOWS + (self.NAME,):
            self.assertEqual(warning(name), expected, name)


class HostKeyFallbackWarningTest(unittest.TestCase):
    def test_fallback_is_kept_but_warns(self):
        for name in VM_WORKFLOWS:
            lines = _code_lines(name)
            fallback = [i for i, line in enumerate(lines) if 'SSH_STRICT_HOST_KEY=accept-new" >> "$GITHUB_ENV"' in line]
            self.assertEqual(len(fallback), 1, name)
            warning = lines[fallback[0] - 1]
            self.assertIn("::warning", warning, name)
            self.assertIn("OCI_SSH_KNOWN_HOSTS", warning, name)
            self.assertIn("ssh-keyscan -t ed25519 HOST", warning, name)
            self.assertIn("not verified", warning, name)
            # 비밀값이 있으면 엄격 검사 그대로
            self.assertIn('echo "SSH_STRICT_HOST_KEY=yes" >> "$GITHUB_ENV"', "\n".join(lines), name)


class BackupParCommentTest(unittest.TestCase):
    def test_upload_script_says_a_leaked_par_can_overwrite(self):
        text = (ROOT / "scripts" / "upload_backup_oci.sh").read_text(encoding="utf-8")
        self.assertNotIn("읽기·목록·삭제는 불가(쓰기만 가능)", text)
        self.assertIn("덮어쓸 수 있다", text)
        self.assertIn("버전 관리", text)


if __name__ == "__main__":
    unittest.main()
