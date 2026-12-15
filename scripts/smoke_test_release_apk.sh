#!/usr/bin/env bash
set -euo pipefail

# 실제 서명된 Release APK를 Android 에뮬레이터/실기기에 설치하고
# 부팅·프로세스 생존·Logcat 무크래시(FATAL/ANR)·UI 렌더링을 검증하는 스모크 게이트 스크립트.
# 사용법: bash scripts/smoke_test_release_apk.sh <APK_PATH>

APK_PATH="${1:-}"
# android/app/build.gradle.kts 의 applicationId (namespace com.fridge.manager 와 다름)
PACKAGE_NAME="com.mjcode.fridgemanager"
MAIN_ACTIVITY="${PACKAGE_NAME}/com.fridge.manager.MainActivity"
# Phase 103: 정규식용(점 이스케이프). 다른 앱·시스템 프로세스의 충돌은 이 앱의 실패로 보지 않는다.
PACKAGE_RE="${PACKAGE_NAME//./\\.}"
# AndroidRuntime 의 "FATAL EXCEPTION" 다음 줄 "Process: <패키지>[:<보조 프로세스>], PID: n" 과
# ActivityManager 의 "ANR in <패키지>[:<보조 프로세스>]" 만 이 앱의 충돌로 본다.
APP_CRASH_RE="Process: ${PACKAGE_RE}(:[^ ,]+)?, PID|ANR in ${PACKAGE_RE}(:[^ ]+)?( |\$)"

if [ -z "${APK_PATH}" ] || [ ! -f "${APK_PATH}" ]; then
  echo "[SMOKE][ERROR] APK file not found: ${APK_PATH}" >&2
  exit 1
fi

echo "[SMOKE] Waiting for Android device boot..."
adb wait-for-device
for _ in $(seq 1 60); do
  BOOT_COMPLETED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
  if [ "${BOOT_COMPLETED}" = "1" ]; then
    break
  fi
  sleep 2
done
# Phase 103: 부팅이 끝나지 않았으면 설치·실행 결과를 믿을 수 없으므로 중단
if [ "${BOOT_COMPLETED:-}" != "1" ]; then
  echo "[SMOKE][FAIL] Android device did not finish booting (sys.boot_completed=${BOOT_COMPLETED:-<empty>}) after 120s." >&2
  exit 1
fi

adb shell input keyevent 82 >/dev/null 2>&1 || true

echo "[SMOKE] Installing signed Release APK: ${APK_PATH}"
adb uninstall "${PACKAGE_NAME}" >/dev/null 2>&1 || true
adb install -r -g "${APK_PATH}"

echo "[SMOKE] Clearing logcat and launching ${MAIN_ACTIVITY}..."
adb logcat -c
LAUNCH_OUT="$(adb shell am start -W -n "${MAIN_ACTIVITY}" 2>&1)"
echo "${LAUNCH_OUT}"

sleep 8

echo "[SMOKE] Checking app process liveness..."
APP_PID="$(adb shell pidof "${PACKAGE_NAME}" 2>/dev/null | tr -d '\r' || true)"
if [ -z "${APP_PID}" ]; then
  echo "[SMOKE][FAIL] App process ${PACKAGE_NAME} is not running after launch!" >&2
  adb logcat -d | tail -n 120 >&2
  exit 1
fi
echo "[SMOKE] App process is alive (PID=${APP_PID})."

echo "[SMOKE] Checking Logcat for ${PACKAGE_NAME} crash / ANR..."
LOGCAT_DUMP="$(adb logcat -d 2>/dev/null || true)"
# Phase 103: `printf | grep -q` 는 pipefail 에서 grep 이 먼저 끝나면 printf 가 SIGPIPE 로 실패해 결과가 뒤집힐 수 있어 here-string 사용
if grep -Eq "${APP_CRASH_RE}" <<< "${LOGCAT_DUMP}"; then
  echo "[SMOKE][FAIL] Crash or ANR of ${PACKAGE_NAME} detected in Logcat!" >&2
  grep -E -B 2 -A 8 "${APP_CRASH_RE}" <<< "${LOGCAT_DUMP}" | tail -n 120 >&2 || true
  exit 1
fi

echo "[SMOKE] Checking UI hierarchy dump..."
adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1 || true
UI_XML="$(adb shell cat /sdcard/window_dump.xml 2>/dev/null || true)"
if ! grep -qF "${PACKAGE_NAME}" <<< "${UI_XML}"; then
  echo "[SMOKE][FAIL] ${PACKAGE_NAME} UI window not found in uiautomator dump!" >&2
  exit 1
fi

echo "[SMOKE][PASS] Release APK installed, launched, stayed alive without crash/ANR, and rendered UI."
