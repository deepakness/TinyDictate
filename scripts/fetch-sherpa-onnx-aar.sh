#!/usr/bin/env bash
# Fetches the pinned Sherpa-ONNX Android AAR (static-linked ONNX Runtime, 16 KB page-aligned)
# and verifies its SHA-256 checksum. Safe to run repeatedly.
set -euo pipefail

SHERPA_VERSION="2.0.4"
SHERPA_AAR="sherpa-onnx-static-link-onnxruntime-${SHERPA_VERSION}.aar"
SHERPA_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/${SHERPA_AAR}"
SHERPA_SHA256="0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIBS_DIR="${ROOT_DIR}/modules/tinyasr-native/android/libs"
DEST="${LIBS_DIR}/${SHERPA_AAR}"

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

mkdir -p "${LIBS_DIR}"

if [ -f "${DEST}" ]; then
  ACTUAL="$(sha256_of "${DEST}")"
  if [ "${ACTUAL}" = "${SHERPA_SHA256}" ]; then
    echo "Sherpa-ONNX AAR already present and verified: ${DEST}"
    exit 0
  fi
  echo "Existing Sherpa-ONNX AAR checksum mismatch; re-downloading..." >&2
  rm -f "${DEST}"
fi

TMP="${DEST}.tmp"
rm -f "${TMP}"
echo "Downloading ${SHERPA_AAR}..."
curl -fSL --retry 3 --retry-delay 2 -o "${TMP}" "${SHERPA_URL}"

ACTUAL="$(sha256_of "${TMP}")"
if [ "${ACTUAL}" != "${SHERPA_SHA256}" ]; then
  rm -f "${TMP}"
  echo "ERROR: SHA-256 mismatch for ${SHERPA_AAR}: expected ${SHERPA_SHA256}, got ${ACTUAL}" >&2
  exit 1
fi

mv "${TMP}" "${DEST}"
echo "Verified ${DEST}"
