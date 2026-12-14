#!/usr/bin/env bash
# Generates and deletes one physically allocated 4.03 GiB BigTIFF.
# Supply TIFF_CFLAGS/TIFF_LIBS when using a custom libtiff installation.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/ultraview-big.XXXXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
if [[ -z "${TIFF_CFLAGS:-}" && -z "${TIFF_LIBS:-}" ]]; then
  pkg-config --atleast-version=4.5 libtiff-4
  TIFF_CFLAGS="$(pkg-config --cflags libtiff-4)"
  TIFF_LIBS="$(pkg-config --libs libtiff-4)"
fi
read -r -a cflags <<<"$TIFF_CFLAGS"
read -r -a libs <<<"$TIFF_LIBS"
"${CXX:-c++}" -std=c++17 -O2 -I"$here/include" -I"$here/../../app/src/main/cpp" \
  "${cflags[@]}" "$here/check_big.cpp" "${libs[@]}" -o "$tmp/check-big"
cd "$tmp"
./check-big
