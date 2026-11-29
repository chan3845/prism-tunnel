#!/usr/bin/env bash
set -euo pipefail

export DEBIAN_FRONTEND=noninteractive
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk
export GOPATH=/root/go
export PATH="/usr/local/go/bin:${GOPATH}/bin:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

echo "=== [1/5] Installing base packages and OpenJDK 21 ==="
apt-get update -qq
apt-get install -y -qq --no-install-recommends \
  openjdk-21-jdk-headless \
  curl wget unzip zip git ca-certificates build-essential pkg-config python3

echo "=== [2/5] Installing latest Go ==="
if [ ! -x /usr/local/go/bin/go ]; then
  GO_VER=$(curl -fsSL "https://go.dev/VERSION?m=text" | head -n1)
  echo "Downloading ${GO_VER}..."
  curl -fsSL "https://go.dev/dl/${GO_VER}.linux-amd64.tar.gz" -o /tmp/go.tar.gz
  rm -rf /usr/local/go
  tar -C /usr/local -xzf /tmp/go.tar.gz
  rm -f /tmp/go.tar.gz
fi
go version

echo "=== [3/5] Installing Android SDK Command Line Tools ==="
mkdir -p "${ANDROID_HOME}/cmdline-tools"
if [ ! -x "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" ]; then
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o /tmp/cmdline-tools.zip
  rm -rf /tmp/cmdline-unpack "${ANDROID_HOME}/cmdline-tools/latest"
  unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline-unpack
  mv /tmp/cmdline-unpack/cmdline-tools "${ANDROID_HOME}/cmdline-tools/latest"
  rm -rf /tmp/cmdline-tools.zip /tmp/cmdline-unpack
fi

echo "=== [4/5] Installing Android 16 (API 36) SDK, Build-Tools, and NDK r27 ==="
yes | sdkmanager --licenses >/dev/null 2>&1 || true
sdkmanager --install \
  "platform-tools" \
  "platforms;android-36" \
  "build-tools;36.0.0" \
  "ndk;27.2.12479018"

NDK_DIR="${ANDROID_HOME}/ndk/27.2.12479018"

echo "=== [5/5] Installing Gradle & gomobile ==="
GRADLE_VER="8.13"
if [ ! -x /opt/gradle/bin/gradle ]; then
  curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VER}-bin.zip" -o /tmp/gradle.zip
  rm -rf /opt/gradle /opt/gradle-${GRADLE_VER}
  unzip -q /tmp/gradle.zip -d /opt
  ln -sfn "/opt/gradle-${GRADLE_VER}" /opt/gradle
  rm -f /tmp/gradle.zip
fi

go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
ANDROID_NDK_HOME="${NDK_DIR}" gomobile init

cat >/etc/profile.d/android-sandbox.sh <<EOF
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=${ANDROID_HOME}
export ANDROID_SDK_ROOT=${ANDROID_HOME}
export ANDROID_NDK_HOME=${NDK_DIR}
export GOPATH=/root/go
export PATH="/opt/gradle/bin:/usr/local/go/bin:\${GOPATH}/bin:\${ANDROID_HOME}/cmdline-tools/latest/bin:\${ANDROID_HOME}/platform-tools:\${PATH}"
EOF

echo "=== Setup complete! ==="
java -version
go version
/opt/gradle/bin/gradle --version | head -n 4
ls -la "${ANDROID_HOME}/platforms" "${ANDROID_HOME}/ndk"

