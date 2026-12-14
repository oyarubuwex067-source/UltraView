#!/usr/bin/env bash
# Production Java cache logic on a host JVM with fake Android file descriptors and fake native tiles.
set -euo pipefail
project="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$project"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 -d "$out" app/src/main/java/com/zz/ultraview/{CacheIdentity,CacheMetadata,DeepZoomCache}.java $(find tests/deepzoom-cache -name '*.java')
java --add-opens java.base/java.io=ALL-UNNAMED -cp "$out" com.zz.ultraview.DeepZoomCacheTest
mkdir "$out/state"
run=(java --add-opens java.base/java.io=ALL-UNNAMED -cp "$out" com.zz.ultraview.DeepZoomCacheTest)
"${run[@]}" seed "$out/state"
"${run[@]}" warm "$out/state"
halt_status=0
"${run[@]}" force-die "$out/state" || halt_status=$?
test "$halt_status" = 73
"${run[@]}" force-recover "$out/state"
