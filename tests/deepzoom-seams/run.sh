#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
workdir="$(mktemp -d)"
trap 'rm -rf "$workdir"' EXIT
mkdir -p "$workdir/fixtures" "$workdir/screenshots"
python3 "$here/fixture.py" "$workdir/fixtures"
node "$here/seam-capture.cjs" "$workdir/fixtures" "$workdir/screenshots"
if [[ -n "${SEAMS_OUTPUT_DIR:-}" ]]; then
  mkdir -p "$SEAMS_OUTPUT_DIR"
  cp "$workdir/screenshots/"* "$SEAMS_OUTPUT_DIR/"
fi
