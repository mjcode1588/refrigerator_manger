#!/usr/bin/env bash
set -euo pipefail

# 실제 서명된 Release APK를 Android 에뮬레이터/실기기에 설치하고
# 부팅·프로세스 생존·Logcat 무크래시(FATAL/ANR)·UI 렌더링을 검증하는 스모크 게이트 스크립트.
# 사용법: bash scripts/smoke_test_release_apk.sh <APK_PATH>

APK_PATH="${1:-}"
PACKAGE_NAME="com.mjcode.fridgemanager"
MAIN_ACTIVITY="${PACKAGE_NAME}/com.fridge.manager.MainActivity"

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

echo "[SMOKE] Checking Logcat for FATAL EXCEPTION / ANR..."
LOGCAT_DUMP="$(adb logcat -d 2>/dev/null || true)"
if printf '%s\n' "${LOGCAT_DUMP}" | grep -E "FATAL EXCEPTION|ANR in ${PACKAGE_NAME}" >/dev/null 2>&1; then
  echo "[SMOKE][FAIL] Crash or ANR detected in Logcat!" >&2
  printf '%s\n' "${LOGCAT_DUMP}" | grep -E -C 8 "FATAL EXCEPTION|ANR in ${PACKAGE_NAME}" | tail -n 120 >&2
  exit 1
fi

echo "[SMOKE] Checking UI hierarchy dump..."
adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1 || true
UI_XML="$(adb shell cat /sdcard/window_dump.xml 2>/dev/null || true)"
if ! printf '%s' "${UI_XML}" | grep -q "${PACKAGE_NAME}"; then
  echo "[SMOKE][FAIL] ${PACKAGE_NAME} UI window not found in uiautomator dump!" >&2
  exit 1
fi

echo "[SMOKE][PASS] Release APK installed, launched, stayed alive without crash/ANR, and rendered UI."
