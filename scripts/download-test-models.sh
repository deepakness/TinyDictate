#!/usr/bin/env bash
# Downloads the models used by scripts/test-native-tinyasr.sh. The app downloads its own.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSETS_DIR="${ROOT_DIR}/assets/tinyasr_models"
BASE_URL="https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"

mkdir -p "${ASSETS_DIR}"

download_if_missing() {
  local FILE="$1"
  local DEST="${ASSETS_DIR}/${FILE}"
  if [ -f "${DEST}" ] && [ -s "${DEST}" ]; then
    echo "Already present: ${FILE} ($(du -h "${DEST}" | cut -f1))"
    return
  fi
  echo "Downloading ${FILE} from Hugging Face..."
  curl -fL --retry 3 --retry-delay 2 -o "${DEST}.tmp" "${BASE_URL}/${FILE}"
  gzip -t "${DEST}.tmp"
  mv "${DEST}.tmp" "${DEST}"
  echo "Verified gzip: ${FILE} ($(du -h "${DEST}" | cut -f1))"
}

download_if_missing "silero_vad.onnx.gz"
download_if_missing "tinypar.tpar.gz"
download_if_missing "tinylid.bin.gz"
download_if_missing "en-ru-uk.tzf.gz"

echo "=== Test models ready in ${ASSETS_DIR} ==="
ls -lh "${ASSETS_DIR}"
