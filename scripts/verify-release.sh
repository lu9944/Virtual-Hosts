#!/usr/bin/env bash
set -euo pipefail

APK="${1:-}"
if [[ -z "${APK}" || ! -f "${APK}" ]]; then
  echo "Usage: scripts/verify-release.sh <path-to-release.apk>" >&2
  exit 2
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "${SDK_ROOT}" || ! -d "${SDK_ROOT}/build-tools" ]]; then
  echo "ANDROID_HOME/ANDROID_SDK_ROOT with build-tools is required" >&2
  exit 2
fi

BUILD_TOOLS="$(find "${SDK_ROOT}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
APKSIGNER="${BUILD_TOOLS}/apksigner"
AAPT2="${BUILD_TOOLS}/aapt2"
if [[ ! -x "${APKSIGNER}" || ! -x "${AAPT2}" ]]; then
  echo "apksigner/aapt2 not found in ${BUILD_TOOLS}" >&2
  exit 2
fi

echo "== apksigner verification =="
SIGN_INFO="$("${APKSIGNER}" verify --verbose --print-certs "${APK}")"
echo "${SIGN_INFO}"

if grep -q "CN=Android Debug" <<<"${SIGN_INFO}"; then
  echo "Refusing to verify a debug-signed APK as a formal release" >&2
  exit 1
fi

CERT_SHA256="$(grep -m1 -E '(Signer #1|V[0-9](\.[0-9])? Signer): certificate SHA-256 digest:' <<<"${SIGN_INFO}" | awk -F': ' '{print $NF}' | tr -d ' ' | tr '[:upper:]' '[:lower:]')"
if [[ -z "${CERT_SHA256}" ]]; then
  echo "Unable to read signer certificate SHA-256 digest" >&2
  exit 1
fi
if [[ -n "${EXPECTED_CERT_SHA256:-}" ]]; then
  EXPECTED="$(tr '[:upper:]' '[:lower:]' <<<"${EXPECTED_CERT_SHA256}" | tr -d ':' | tr -d ' ')"
  ACTUAL="$(tr -d ':' <<<"${CERT_SHA256}")"
  if [[ "${EXPECTED}" != "${ACTUAL}" ]]; then
    echo "Certificate SHA-256 mismatch: expected ${EXPECTED}, got ${ACTUAL}" >&2
    exit 1
  fi
fi

BADGING="$("${AAPT2}" dump badging "${APK}")"
PACKAGE_NAME="$(grep -m1 '^package:' <<<"${BADGING}" | sed -nE "s/^package: name='([^']+)'.*/\1/p")"
ACTUAL_VERSION_CODE="$(grep -m1 '^package:' <<<"${BADGING}" | sed -nE "s/^package:.* versionCode='([^']+)'.*/\1/p")"
ACTUAL_VERSION_NAME="$(grep -m1 '^package:' <<<"${BADGING}" | sed -nE "s/^package:.* versionName='([^']+)'.*/\1/p")"
if [[ "${PACKAGE_NAME}" != "com.github.xfalcon.vhosts" ]]; then
  echo "Unexpected package name: ${PACKAGE_NAME}" >&2
  exit 1
fi
if [[ -n "${VERSION_NAME:-}" && "${ACTUAL_VERSION_NAME}" != "${VERSION_NAME}" ]]; then
  echo "Version name mismatch: expected ${VERSION_NAME}, got ${ACTUAL_VERSION_NAME}" >&2
  exit 1
fi
if [[ -n "${VERSION_CODE:-}" && "${ACTUAL_VERSION_CODE}" != "${VERSION_CODE}" ]]; then
  echo "Version code mismatch: expected ${VERSION_CODE}, got ${ACTUAL_VERSION_CODE}" >&2
  exit 1
fi
if grep -q '^application-debuggable' <<<"${BADGING}"; then
  echo "Release APK must not be debuggable" >&2
  exit 1
fi
if ! basename "${APK}" | grep -q "arm64-v8a"; then
  echo "Release APK filename must identify the arm64-v8a split" >&2
  exit 1
fi
if unzip -l "${APK}" 2>/dev/null | grep -q ' lib/'; then
  if unzip -l "${APK}" | grep -E ' lib/' | grep -qv ' lib/arm64-v8a/'; then
    echo "Release APK contains non-arm64-v8a native libraries" >&2
    exit 1
  fi
fi
if ! grep -q "minSdkVersion:'23'" <<<"${BADGING}"; then
  echo "minSdk check failed (expected 23)" >&2
  exit 1
fi
if ! grep -qE "targetSdkVersion:'36'" <<<"${BADGING}"; then
  echo "targetSdk check failed (expected 36)" >&2
  exit 1
fi
if grep -q 'android.permission.USE_EXACT_ALARM\|application-label.*Debug' <<<"${BADGING}"; then
  echo "Unexpected debug artifact marker" >&2
  exit 1
fi

APK_SHA256="$(sha256sum "${APK}" | awk '{print $1}')"
COMMIT_SHA="${GITHUB_SHA:-$(git rev-parse HEAD 2>/dev/null || echo unknown)}"
INFO_FILE="${RELEASE_INFO_FILE:-}"
SUMMARY="package=${PACKAGE_NAME}
versionName=${ACTUAL_VERSION_NAME}
versionCode=${ACTUAL_VERSION_CODE}
abi=arm64-v8a
debuggable=false
minSdk=23
targetSdk=36
signingCertSha256=${CERT_SHA256}
apkSha256=${APK_SHA256}
commit=${COMMIT_SHA}"
if [[ -n "${INFO_FILE}" ]]; then
  printf '%s\n' "${SUMMARY}" > "${INFO_FILE}"
fi
echo "== release checks passed =="
printf '%s\n' "${SUMMARY}"
