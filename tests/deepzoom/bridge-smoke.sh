#!/usr/bin/env bash
# Real OpenJDK JNI smoke; not the ARM64 APK's dependency/linking test.
set -euo pipefail
: "${JAVA_HOME:?OpenJDK 17 home required}"
: "${VIPS_INCLUDE_PREFIX:?Path to matching libvips headers required}"
: "${VIPS_HOST_LIBRARY:?Absolute path to Linux x86-64 libvips shared library required}"
repo="$(cd "$(dirname "$0")/../.." && pwd)"
scratch="$(mktemp -d "${TMPDIR:-/tmp}/ultraview-bridge.XXXXXXXX")"
trap 'rm -rf -- "$scratch"' EXIT
mkdir "$scratch/out"

# ndk JNI takes JNIEnv**; host OpenJDK takes void**. No production source edit.
old='AttachCurrentThread(&env,nullptr)'
if grep -Fq "$old" "$repo/app/src/main/cpp/vips_bridge.cpp"; then
    sed 's/AttachCurrentThread(\&env,nullptr)/AttachCurrentThread(reinterpret_cast<void**>(\&env),nullptr)/' \
        "$repo/app/src/main/cpp/vips_bridge.cpp" > "$scratch/bridge.cpp"
else
    cp "$repo/app/src/main/cpp/vips_bridge.cpp" "$scratch/bridge.cpp"
fi
"${CXX:-c++}" -shared -fPIC -std=c++17 -O2 \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    -I"$VIPS_INCLUDE_PREFIX/include" -I"$VIPS_INCLUDE_PREFIX/include/glib-2.0" \
    -I"$VIPS_INCLUDE_PREFIX/lib/glib-2.0/include" \
    "$scratch/bridge.cpp" "$VIPS_HOST_LIBRARY" -Wl,-rpath,"$(dirname "$VIPS_HOST_LIBRARY")" \
    -l:libtiff.so.6 -o "$scratch/libultraview_vips.so"
"$JAVA_HOME/bin/javac" -d "$scratch" "$repo/app/src/main/java/com/zz/ultraview/VipsBridge.java" \
    "$repo/tests/deepzoom/BridgeSmoke.java"
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$repo/tests/deepzoom${PYTHONPATH:+:$PYTHONPATH}" python3 - "$scratch" <<'PY'
from pathlib import Path
import sys
from verify import fixture_small, v
print("Fixture libvips", [v.version(i) for i in range(3)], flush=True)
for name in ("jpg", "png", "tif", "tiled_bigtiff.tif", "progressive_rotated.jpg", "adam7.png"):
    fixture_small(Path(sys.argv[1])/("source."+name), name)
PY
"$JAVA_HOME/bin/java" -Djava.library.path="$scratch" -cp "$scratch" com.zz.ultraview.BridgeSmoke \
    "$scratch/out" "$scratch/source.jpg" "$scratch/source.png" "$scratch/source.tif" \
    "$scratch/source.tiled_bigtiff.tif" "$scratch/source.progressive_rotated.jpg" "$scratch/source.adam7.png"
