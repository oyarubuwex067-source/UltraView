#!/usr/bin/env bash
# Real OpenJDK JNI smoke with the production RegionPyramid class (Linux; not an Android device).
set -euo pipefail
: "${JAVA_HOME:?set path to Linux OpenJDK17}"
: "${UV_VIPS_HOST_LIB:?set absolute path to Linux libvips shared library}"
: "${UV_VIPS_INCLUDE_PREFIX:?set libvips, TIFF and GLib header prefix}"
repo="$(cd "$(dirname "$0")/../.." && pwd)"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
pref="$UV_VIPS_INCLUDE_PREFIX"
"${CXX:-c++}" -std=c++17 -O2 -shared -fPIC \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -isystem "$pref/include" \
  -isystem "$pref/include/glib-2.0" -isystem "$pref/lib/glib-2.0/include" \
  "$repo/app/src/main/cpp/vips_bridge.cpp" "$UV_VIPS_HOST_LIB" \
  -Wl,-rpath,"$(dirname "$UV_VIPS_HOST_LIB")" -l:libtiff.so.6 -o "$scratch/libultraview_vips.so"
"${CXX:-c++}" -std=c++17 -O2 -I"$pref/include" "$(dirname "$0")/fixture.cpp" -l:libtiff.so.6 -o "$scratch/fixture"
"$scratch/fixture" "$scratch"
if [[ ${UV_GIANT_REGION_TEST:-0} == 1 ]]; then
    "${CXX:-c++}" -std=c++17 -O2 -I"$pref/include" "$repo/tests/deepzoom/make_bigtiff.cpp" -l:libtiff.so.6 -o "$scratch/giant-fixture"
    (cd "$scratch" && ./giant-fixture giant.tif)
fi
sources="$repo/app/src/main/java/com/zz/ultraview"
"$JAVA_HOME/bin/javac" -d "$scratch" "$sources/VipsBridge.java" "$sources/RegionPyramid.java" "$(dirname "$0")/Check.java"
"$JAVA_HOME/bin/java" -Djava.library.path="$scratch" -Djava.awt.headless=true \
  -cp "$scratch" com.zz.ultraview.Check "$scratch"
