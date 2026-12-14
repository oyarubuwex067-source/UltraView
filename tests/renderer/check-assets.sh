#!/usr/bin/env bash
set -euo pipefail
archive="$(realpath "$1")"
cd "$(dirname "$0")/../../renderer/src/main"
for file in assets/deepzoom/{index.html,viewer.css,viewer.js,vendor/{LICENSE-OpenSeadragon.txt,openseadragon-6.1.1.min.js}}; do
  unzip -p "$archive" "$file" | cmp - "$file"
done
