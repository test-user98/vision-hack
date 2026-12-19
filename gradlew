#!/usr/bin/env bash
# Source-only wrapper. Cache the verified upstream jar in a project-local directory.
set -euo pipefail
cd "$(dirname "$0")"
if [[ -x .tools/jdk/Contents/Home/bin/javac ]]; then
  export JAVA_HOME="$PWD/.tools/jdk/Contents/Home"
elif [[ -z "${JAVA_HOME:-}" && -x /usr/local/opt/openjdk@21/bin/java ]]; then
  export JAVA_HOME=/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
elif [[ -z "${JAVA_HOME:-}" && -x /opt/homebrew/opt/openjdk@21/bin/java ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
fi
if [[ -d .tools/sdk/platforms/android-36 ]]; then
  export ANDROID_HOME="$PWD/.tools/sdk" ANDROID_SDK_ROOT="$PWD/.tools/sdk"
fi
sha=81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f
jar=gradle/wrapper/gradle-wrapper.jar
verify() { echo "$sha  $1" | shasum -a 256 -c - >/dev/null; }
if [[ ! -f "$jar" ]] || ! verify "$jar"; then
  curl -qfLsS --retry 3 --proto '=https' --proto-redir '=https' --output "$jar.part" \
    https://raw.githubusercontent.com/gradle/gradle/v8.13.0/gradle/wrapper/gradle-wrapper.jar
  verify "$jar.part"
  mv "$jar.part" "$jar"
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx128m -classpath "$jar" org.gradle.wrapper.GradleWrapperMain "$@"
