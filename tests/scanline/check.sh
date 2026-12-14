#!/usr/bin/env bash
# Host test of actual UltraView native JPEG/PNG cache, using a stand-in for AndroidBitmap.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
jpeg="${UV_SCANLINE_JPEG_SOURCE:-$tmp/jpeg}"
png="${UV_SCANLINE_PNG_SOURCE:-$tmp/png}"
if [[ ! -d "$jpeg" ]]; then git clone -q --depth 1 --branch 3.2.1 https://github.com/libjpeg-turbo/libjpeg-turbo.git "$jpeg"; fi
if [[ ! -d "$png" ]]; then git clone -q --depth 1 --branch v1.6.59 https://github.com/pnggroup/libpng.git "$png"; fi
cm="${CMAKE:-cmake}"
"$cm" -S "$jpeg" -B "$tmp/jb" -DCMAKE_BUILD_TYPE=Release -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_TURBOJPEG=OFF -DWITH_TOOLS=OFF -DWITH_TESTS=OFF -DWITH_SIMD=OFF
"$cm" --build "$tmp/jb" --target jpeg-static --parallel 4
"$cm" -S "$png" -B "$tmp/pb" -DCMAKE_BUILD_TYPE=Release -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF
"$cm" --build "$tmp/pb" --target png_static --parallel 4
png_archive="$(find "$tmp/pb" -type f -name 'libpng*.a' -print -quit)"
test -n "$png_archive"
"${CXX:-c++}" -std=c++17 -O2 -I"$root/tests/scanline/include" -I"$root/app/src/main/cpp" \
    -I"$jpeg/src" -I"$tmp/jb" -I"$png" -I"$tmp/pb" \
    "$root/tests/scanline/check.cpp" "$tmp/jb/libjpeg.a" "$png_archive" -lz -lm -o "$tmp/check"
cd "$tmp"
if [[ -x /usr/bin/time ]]; then /usr/bin/time -f 'scanline host process: %e s wall, %M KiB peak RSS' ./check
else ./check; fi
