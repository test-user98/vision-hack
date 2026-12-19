#!/usr/bin/env bash
# Downloads run only on the development Mac. No meeting files are accessed.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo "For macOS. See README for CI and other platforms."; exit 1; }
mkdir -p .tools .local
export ANDROID_HOME="$PWD/.tools/sdk" ANDROID_SDK_ROOT="$PWD/.tools/sdk"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

matches_sha() {
  [[ -f "$1" ]] && echo "$2  $1" | shasum -a 256 -c - >/dev/null 2>&1
}

# A partial download is never extracted. Reuse a partial on an interrupted transfer.
fetch_verified() {
  local file="$1" hash="$2" url="$3" attempt
  if matches_sha "$file" "$hash"; then return 0; fi
  echo "Fetching $file"
  for attempt in 1 2 3; do
    if ! matches_sha "$file.part" "$hash"; then
      if [[ "$attempt" == 3 ]]; then rm -f "$file.part"; fi
      if ! curl -qfsSL --connect-timeout 30 --proto '=https' --proto-redir '=https' \
           --continue-at - -o "$file.part" "$url"; then
        echo "Transfer interrupted. Retrying $file" >&2
        sleep 2
        continue
      fi
    fi
    if matches_sha "$file.part" "$hash"; then
      mv "$file.part" "$file"
      echo "Verified $file"
      return 0
    fi
    echo "Incomplete or invalid $file. Retrying from the start." >&2
    rm -f "$file.part"
  done
  echo "Could not verify $file. Rerun setup to retry." >&2
  return 1
}

install_sdk_tools() {
  if [[ -x "$sdkmanager" ]]; then return 0; fi
  local zip=.tools/android-commandline-13114758.zip unpack
  fetch_verified "$zip" 5673201e6f3869f418eeed3b5cb6c4be7401502bd0aae1b12a29d164d647a54e \
    https://dl.google.com/android/repository/commandlinetools-mac-13114758_latest.zip
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  unpack="$(mktemp -d .tools/sdkpack.XXXXXX)"
  unzip -q "$zip" -d "$unpack"
  [[ ! -e "$ANDROID_HOME/cmdline-tools/latest" ]] || { echo "Existing Android command line tools directory is incomplete." >&2; return 1; }
  mv "$unpack/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  test -x "$sdkmanager"
}

install_java() {
  local home archive hash machine unpack
  for home in "${JAVA_HOME:-/missing}" "$PWD/.tools/jdk/Contents/Home" \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home; do
    if [[ -x "$home/bin/javac" ]] && "$home/bin/javac" -version 2>&1 | grep -Eq '^javac (1[7-9]|2[0-3])([.]|$)'; then
      export JAVA_HOME="$home"
      return 0
    fi
  done
  case "$(uname -m)" in
    arm64) machine=aarch64; hash=3e566c5b2760dc4f2199ac68b09a1b7c5381f228a336f3514a1aad4c113d474a ;;
    x86_64) machine=x64; hash=83095d9de2fe412151eede49e0373eeb5290bc0b82cc60cedb35e1da2d0a5ecc ;;
    *) echo "Unsupported Mac. Supply JAVA_HOME for JDK 21." >&2; return 1 ;;
  esac
  archive="amazon-corretto-21.0.13.1.2-macosx-$machine.tar.gz"
  fetch_verified ".tools/$archive" "$hash" "https://corretto.aws/downloads/resources/21.0.13.1.2/$archive"
  unpack="$(mktemp -d .tools/jdkpack.XXXXXX)"
  tar -xzf ".tools/$archive" -C "$unpack"
  local compiler
  compiler="$(find "$unpack" -type f -path '*/Contents/Home/bin/javac' -print -quit)"
  [[ -n "$compiler" && -x "$compiler" ]] || { echo "Invalid Java archive layout." >&2; return 1; }
  [[ ! -e .tools/jdk ]] || { echo "Existing .tools/jdk directory is incomplete." >&2; return 1; }
  mv "${compiler%/Contents/Home/bin/javac}" .tools/jdk
  export JAVA_HOME="$PWD/.tools/jdk/Contents/Home"
}

echo "Preparing local Java, Android and model files in parallel."
python3 tools/speech_models.py >.local/speech-setup.log 2>&1 & speech=$!
python3 tools/notes_models.py --output .models >.local/notes-setup.log 2>&1 & notes=$!
install_sdk_tools & sdk=$!
install_java
export PATH="$JAVA_HOME/bin:$PATH"
"$JAVA_HOME/bin/javac" -version
./gradlew --version >.local/gradle-setup.log 2>&1 & wrapper=$!
wait "$sdk"
echo "Review the Android SDK licences if prompted."
"$sdkmanager" --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-36" "build-tools;35.0.0"
test -f "$ANDROID_HOME/platforms/android-36/android.jar"
test -x "$ANDROID_HOME/build-tools/35.0.0/aapt"
"$ANDROID_HOME/platform-tools/adb" start-server
echo "Unlock your phone and authorise USB debugging if prompted."
result=0
wait "$speech" || { tail -n 12 .local/speech-setup.log; result=1; }
wait "$notes" || { tail -n 12 .local/notes-setup.log; result=1; }
wait "$wrapper" || { tail -n 12 .local/gradle-setup.log; result=1; }
[[ "$result" = 0 ]] || exit 1
echo "Setup complete. Running Android compilation and JVM checks."
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --console=plain 2>&1 | tee .local/build.log
echo "Build passed. Run python3 tools/deploy.py for USB installation."
