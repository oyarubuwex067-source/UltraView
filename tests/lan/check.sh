#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
project="$(cd "$here/../.." && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" ]]; then
  echo 'Set ANDROID_HOME to Android SDK (platform 35 required).' >&2
  exit 2
fi
android="$sdk/platforms/android-35/android.jar"
root="$(mktemp -d)"
trap 'rm -rf "$root"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -encoding UTF-8 -cp "$android" -d "$root" \
  "$here/ImageSource.java" "$here/LanStatic.java" \
  "$here/LanViewer.java"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$android:$root" com.zz.ultraview.LanStatic "$root/viewer.js"
node --check "$root/viewer.js"
