#!/usr/bin/env bash
# Optional JNI integration smoke on a Linux JVM, not an Android device test.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a Linux JDK}"
: "${UV_VIPS_HOST_LIB:?set UV_VIPS_HOST_LIB to the full path to a Linux libvips.so}"
: "${UV_VIPS_INCLUDE_PREFIX:?set UV_VIPS_INCLUDE_PREFIX to an installed libvips/GLib header prefix}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pref="$UV_VIPS_INCLUDE_PREFIX"
"${CXX:-c++}" -std=c++17 -O2 -shared -fPIC \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -isystem "$pref/include" \
  -isystem "$pref/include/glib-2.0" -isystem "$pref/lib/glib-2.0/include" \
  "$root/app/src/main/cpp/vips_bridge.cpp" "$UV_VIPS_HOST_LIB" -l:libtiff.so.6 \
  -Wl,-rpath,"$(dirname "$UV_VIPS_HOST_LIB")" -o "$tmp/libultraview_vips.so"
"$JAVA_HOME/bin/javac" -d "$tmp" "$root/scripts/vips-smoke/VipsBridge.java"
"$JAVA_HOME/bin/java" -Djava.library.path="$tmp" -Djava.awt.headless=true \
  -cp "$tmp" com.zz.ultraview.VipsBridge "$tmp"
