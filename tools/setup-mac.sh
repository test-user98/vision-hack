#!/usr/bin/env bash
# Bootstrap the development host, never the recording app. No remote project changes.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo "For macOS. See README for CI and other platforms."; exit 1; }
mkdir -p .tools .local
echo "Downloading and verifying speech and notes packs in parallel. No recordings are read."
python3 tools/speech_models.py >.local/speech-setup.log 2>&1 & speech=$!
python3 tools/notes_models.py --output .models >.local/notes-setup.log 2>&1 & notes=$!
if [[ ! -x "${JAVA_HOME:-/missing}/bin/javac" ]]; then
  if [[ ! -x /opt/homebrew/opt/openjdk@21/bin/javac ]]; then
    brew install openjdk@21
  fi
  export JAVA_HOME="$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home"
fi
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="$PWD/.tools/sdk" ANDROID_SDK_ROOT="$PWD/.tools/sdk"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$sdkmanager" ]]; then
  # This universal command line tools archive runs on both Intel and Apple Silicon JDKs.
  zip=.tools/android-commandline-13114758.zip
  hash=5673201e6f3869f418eeed3b5cb6c4be7401502bd0aae1b12a29d164d647a54e
  if [[ ! -f "$zip" ]] || ! echo "$hash  $zip" | shasum -a 256 -c -; then
    curl -qfL --proto '=https' --proto-redir '=https' --retry 3 \
      https://dl.google.com/android/repository/commandlinetools-mac-13114758_latest.zip -o "$zip"
    echo "$hash  $zip" | shasum -a 256 -c -
  fi
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  unpack="$(mktemp -d .tools/sdkpack.XXXXXX)"
  unzip -q "$zip" -d "$unpack"
  mv "$unpack/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
echo "Review the Android SDK licences if prompted."
"$sdkmanager" --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-36" "build-tools;35.0.0"
test -f "$ANDROID_HOME/platforms/android-36/android.jar"
"$ANDROID_HOME/platform-tools/adb" devices
status=0
wait "$speech" || { tail -n 12 .local/speech-setup.log; status=1; }
wait "$notes" || { tail -n 12 .local/notes-setup.log; status=1; }
[[ "$status" = 0 ]] || exit 1
./gradlew --version
if [[ -f app/build.gradle.kts ]]; then ./gradlew :app:dependencies --configuration debugRuntimeClasspath >.local/dependencies.log; fi
echo "Setup complete. Run python3 tools/deploy.py when ready to test the build."
