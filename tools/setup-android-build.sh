#!/usr/bin/env bash
# Installs what ai-reader needs to build on a fresh Linux (Ubuntu 24.04) machine:
# JDK 25 and the Android SDK packages under /opt/android-sdk, then writes local.properties.
# Needs network access to the Ubuntu package mirrors and dl.google.com. Safe to run again.
set -e
cd "$(dirname "$0")/.."
if [ ! -d /usr/lib/jvm/java-25-openjdk-amd64 ]; then apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-25-jdk-headless; fi
S=${ANDROID_HOME:-/opt/android-sdk}
if [ ! -x "$S/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$S/cmdline-tools" && curl -sfL -o /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
  unzip -qo /tmp/clt.zip -d "$S/cmdline-tools" && mv "$S/cmdline-tools/cmdline-tools" "$S/cmdline-tools/latest" && rm /tmp/clt.zip
  yes | "$S/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
  "$S/cmdline-tools/latest/bin/sdkmanager" "cmdline-tools;latest" >/dev/null
fi
B=$(ls -d "$S/cmdline-tools/latest-2/bin" 2>/dev/null || echo "$S/cmdline-tools/latest/bin")
yes | "$B/sdkmanager" --licenses >/dev/null 2>&1 || true
"$B/sdkmanager" "platforms;android-37.0" "build-tools;36.0.0" "build-tools;37.0.0" "platform-tools" "ndk;28.2.13676358" "cmake;3.22.1" >/dev/null
echo "sdk.dir=$S" > local.properties
echo "Ready. Build with: JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 ./gradlew :app:assembleDebug"
