#!/usr/bin/env bash
# Linux host smoke test. Requires a C++ compiler, pkg-config and libtiff >= 4.5.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pkg-config --atleast-version=4.5 libtiff-4
# Flags come from the local libtiff installation.
read -r -a flags <<<"$(pkg-config --cflags --libs libtiff-4)"
"${CXX:-c++}" -std=c++17 -O2 -I"$here/include" -I"$here/../../app/src/main/cpp"   "$here/check.cpp" "${flags[@]}" -o "$tmp/ultraview-native-check"
cd "$tmp"
./ultraview-native-check
