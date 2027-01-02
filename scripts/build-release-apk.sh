#!/usr/bin/env bash
# Builds a standalone release APK: dist/TinyDictate-v<version>.apk
# With --play as the first argument, builds the Google Play bundle instead: dist/TinyDictate-v<version>.aab
#
# Set TINYDICTATE_STORE_FILE, TINYDICTATE_STORE_PASSWORD, TINYDICTATE_KEY_ALIAS and
# TINYDICTATE_KEY_PASSWORD to sign with your own key. Without them the APK is signed with the public
# Android debug key: fine for trying things out, not for sharing.
# Extra arguments go to Gradle, e.g. -PreactNativeArchitectures=x86_64 for an emulator.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"
VERSION="$(node -p "require('./app.json').expo.version")"
TASK=assembleRelease
BUILT=android/app/build/outputs/apk/release/app-release.apk
export EXPO_PUBLIC_STORE=
if [ "${1:-}" = "--play" ]; then
  shift
  TASK=bundleRelease
  BUILT=android/app/build/outputs/bundle/release/app-release.aab
  export EXPO_PUBLIC_STORE=play # read in src/app/about.tsx and plugins/withTinyDictate.js
  if [ -z "${TINYDICTATE_STORE_FILE:-}" ]; then
    echo "ERROR: a Play bundle must be signed. Set the TINYDICTATE_* signing variables." >&2
    exit 1
  fi
fi
OUT="${ROOT_DIR}/dist/TinyDictate-v${VERSION}.${BUILT##*.}"
rm -f "${OUT}" # so a failed build cannot leave an old file that looks new

if [ ! -f modules/tinyasr-native/android/src/main/cpp/prebuilt/arm64-v8a/libtinyasr.a ]; then
  bash scripts/build-tinyasr-android.sh arm64-v8a
fi
bash scripts/fetch-sherpa-onnx-aar.sh

if [ -n "${TINYDICTATE_STORE_FILE:-}" ]; then
  # Passed through the environment so passwords never show up in the process list.
  export ORG_GRADLE_PROJECT_TINYDICTATE_STORE_FILE="$(cd "$(dirname "${TINYDICTATE_STORE_FILE}")" && pwd)/$(basename "${TINYDICTATE_STORE_FILE}")"
  export ORG_GRADLE_PROJECT_TINYDICTATE_STORE_PASSWORD="${TINYDICTATE_STORE_PASSWORD}"
  export ORG_GRADLE_PROJECT_TINYDICTATE_KEY_ALIAS="${TINYDICTATE_KEY_ALIAS}"
  export ORG_GRADLE_PROJECT_TINYDICTATE_KEY_PASSWORD="${TINYDICTATE_KEY_PASSWORD}"
else
  echo "No signing key set: using the Android debug key."
fi

CI=1 npx expo prebuild --platform android --clean
(cd android && NODE_ENV=production ./gradlew :app:${TASK} "$@")

mkdir -p dist
cp "${BUILT}" "${OUT}"
ls -lh "${OUT}"
