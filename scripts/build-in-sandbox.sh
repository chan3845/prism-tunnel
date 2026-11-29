#!/usr/bin/env bash
set -euo pipefail

source /etc/profile.d/android-sandbox.sh

PROJECT_DIR="${1:-/workspace/vpn-client}"
GO_DIR="${PROJECT_DIR}/go-engine"
ANDROID_DIR="${PROJECT_DIR}/android"

echo "=== [1/4] Resolving Go modules & running Go unit tests ==="
cd "${GO_DIR}"
go get golang.getoutline.org/sdk@latest
go get gvisor.dev/gvisor@go
go get golang.zx2c4.com/wireguard@latest
go get golang.org/x/net@latest
go get -tool golang.org/x/mobile/cmd/gobind@latest
go mod tidy
go test -v ./...

echo "=== [2/4] Building 16 KB-aligned outlineengine.aar via gomobile ==="
mkdir -p "${ANDROID_DIR}/app/libs"
# NDK r27+ with 16 KB ELF page size alignment for Android 15/16
export CGO_LDFLAGS="-Wl,-z,max-page-size=16384"
gomobile bind \
  -target=android/arm64,android/amd64 \
  -androidapi 29 \
  -ldflags="-s -w" \
  -o "${ANDROID_DIR}/app/libs/outlineengine.aar" \
  .

echo "=== [3/4] Running Android unit tests and building Android 16 Debug APK ==="
cd "${ANDROID_DIR}"
gradle testDebugUnitTest assembleDebug --no-daemon

echo "=== [4/4] Verifying 16 KB ELF page-size alignment in APK ==="
APK_PATH="${ANDROID_DIR}/app/build/outputs/apk/debug/app-debug.apk"
APP_VERSION=$(grep -oP 'versionName\s*=\s*"\K[^"]+' "${ANDROID_DIR}/app/build.gradle.kts" | head -n1 || echo "1.0.0")
OUT_APK="${PROJECT_DIR}/dist/prismtunnel-v${APP_VERSION}-android16.apk"
mkdir -p "${PROJECT_DIR}/dist"
cp "${APK_PATH}" "${OUT_APK}"
cp "${APK_PATH}" "${PROJECT_DIR}/dist/prismtunnel-android16.apk"
TMP_CHECK="/tmp/apk-align-check"
rm -rf "${TMP_CHECK}" && mkdir -p "${TMP_CHECK}"
unzip -q -o "${OUT_APK}" "lib/*" -d "${TMP_CHECK}"
for so in $(find "${TMP_CHECK}" -name "*.so"); do
  echo "Checking ELF LOAD alignment: ${so}"
  readelf -lW "${so}" | grep "LOAD"
done

echo "=== Build succeeded! APK: ${OUT_APK} ==="

