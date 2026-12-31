#!/usr/bin/env bash
# Cross-compiles the TinyASR engine (Rust) into static libraries for the Android module.
#
#   scripts/build-tinyasr-android.sh            # arm64-v8a and x86_64
#   scripts/build-tinyasr-android.sh arm64-v8a  # one ABI
set -euo pipefail

# Pinned so every build uses the same engine. Update deliberately, then run `npm run test:native`.
TINYASR_COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
NDK_VERSION="27.1.12297006"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TINYASR_DIR="${ROOT_DIR}/third_party/tinyasr"
CPP_DIR="${ROOT_DIR}/modules/tinyasr-native/android/src/main/cpp"

if [ ! -d "${TINYASR_DIR}/.git" ]; then
  echo "Cloning TinyASR (source only, no models)..."
  git clone --filter=blob:none --no-checkout https://github.com/dkaraush/tinyasr.git "${TINYASR_DIR}"
  git -C "${TINYASR_DIR}" sparse-checkout set src include web
fi
if [ "$(git -C "${TINYASR_DIR}" rev-parse HEAD)" != "${TINYASR_COMMIT}" ] || [ ! -f "${TINYASR_DIR}/Cargo.toml" ]; then
  git -C "${TINYASR_DIR}" fetch --filter=blob:none origin "${TINYASR_COMMIT}"
  git -C "${TINYASR_DIR}" checkout --detach "${TINYASR_COMMIT}"
fi

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_HOME}/ndk/${NDK_VERSION}}"
if [ ! -d "${NDK_DIR}" ]; then
  echo "ERROR: Android NDK ${NDK_VERSION} not found. Set ANDROID_HOME, or install it with:" >&2
  echo "  sdkmanager 'ndk;${NDK_VERSION}' 'cmake;3.22.1'" >&2
  exit 1
fi
# The macOS NDK is universal but keeps the x86_64 name.
case "$(uname -s)" in
  Darwin) HOST_TAG="darwin-x86_64" ;;
  *) HOST_TAG="linux-x86_64" ;;
esac
TOOLCHAIN="${NDK_DIR}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"

mkdir -p "${CPP_DIR}/include"
cp "${TINYASR_DIR}/include/tinyasr.h" "${TINYASR_DIR}/include/tinylid.h" "${CPP_DIR}/include/"

build() {
  local abi="$1" target key
  case "${abi}" in
    arm64-v8a) target="aarch64-linux-android" ;;
    x86_64) target="x86_64-linux-android" ;;
    *) echo "ERROR: unsupported ABI '${abi}'" >&2; exit 1 ;;
  esac
  key="$(echo "${target}" | tr '[:lower:]-' '[:upper:]_')"
  echo "=== ${abi} ==="
  rustup target add "${target}" >/dev/null 2>&1 || true
  (
    cd "${TINYASR_DIR}"
    export "CARGO_TARGET_${key}_LINKER=${TOOLCHAIN}/${target}24-clang"
    export "CC_${target//-/_}=${TOOLCHAIN}/${target}24-clang"
    export "AR_${target//-/_}=${TOOLCHAIN}/llvm-ar"
    cargo build --release --features c-api --target "${target}"
  )
  mkdir -p "${CPP_DIR}/prebuilt/${abi}"
  cp "${TINYASR_DIR}/target/${target}/release/libtinyasr.a" "${CPP_DIR}/prebuilt/${abi}/"
}

if [ $# -eq 0 ]; then set -- arm64-v8a x86_64; fi
for abi in "$@"; do build "${abi}"; done

bash "${ROOT_DIR}/scripts/fetch-sherpa-onnx-aar.sh"
