#!/usr/bin/env bash
# Fetch Android build tooling (repo-relative): JDK 21, build-tools 35, platform android-35
set -euo pipefail

T="$(cd "$(dirname "$0")/.." && pwd)/tools"
mkdir -p "$T"
cd "$T"

# ---------- 1) JDK 21 ----------
if [ ! -x jdk21/bin/javac ]; then
  echo "== Downloading Temurin JDK 21 =="
  curl -L --fail --retry 3 -o jdk21.tar.gz \
    "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse"
  rm -rf jdk21 && mkdir jdk21
  tar xzf jdk21.tar.gz -C jdk21 --strip-components=1
  rm -f jdk21.tar.gz
fi
./jdk21/bin/javac -version

# ---------- 2) build-tools 35 ----------
if [ ! -x build-tools-35/aapt2 ]; then
  echo "== Downloading Android build-tools 35 =="
  curl -L --fail --retry 3 -o bt35.zip \
    "https://dl.google.com/android/repository/build-tools_r35_linux.zip"
  rm -rf bt35x build-tools-35 && mkdir bt35x
  unzip -q bt35.zip -d bt35x
  mv "$(ls -d bt35x/*/ | head -1)" build-tools-35
  rm -rf bt35x bt35.zip
fi

# ---------- 3) platform android-35 ----------
if [ ! -f platforms/android-35/android.jar ]; then
  echo "== Downloading platform android-35 =="
  curl -L --fail --retry 3 -o plat35.zip \
    "https://dl.google.com/android/repository/platform-35_r02.zip"
  rm -rf plat35x && mkdir plat35x
  unzip -q plat35.zip -d plat35x
  mkdir -p platforms
  mv "$(ls -d plat35x/*/ | head -1)" platforms/android-35
  rm -rf plat35x plat35.zip
fi

echo "TOOLS_READY"
