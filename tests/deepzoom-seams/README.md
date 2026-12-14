# Deep Zoom seam regression

The harness starts a loopback-only HTTP server and renders the app's real
OpenSeadragon asset against deterministic DZI fixtures. Tiles are 256 pixels
with one neighboring pixel of overlap, including edge tiles. It measures
screen pixels (after composition), not merely whether a tile request succeeds.

Default cases cover opaque, 50%-alpha, and high-frequency PNG at DPR 1.25 and
2, 0°/90° rotation, scale 1:1 or fractional zoom, rotated crop round trip,
pointer drag and position restore. Set `SEAMS_FULL=1` for DPR 1, 1.25, 2 and
3 and all right-angle orientations. Uniform-image samples may differ by at
most 2 channel values. 1:1 high-frequency samples must come from the original
color palette. Diagnostics checks are structural, not performance claims.

Install Node.js, Playwright 1.57.0, Chromium, and Pillow (no paid service):
```sh
python3 -m pip install Pillow
deps="$(mktemp -d)"
npm install --prefix "$deps" --no-save playwright@1.57.0
"$deps/node_modules/.bin/playwright" install chromium
PLAYWRIGHT_MODULE="$deps/node_modules/playwright" bash tests/deepzoom-seams/run.sh
```
If Chromium dependencies are absent, use Playwright's documented
`install --with-deps chromium` or set `CHROME` to an existing executable.
Use `SEAMS_OUTPUT_DIR=/some/path` to retain the screenshots and JSON report.

Set `BASELINE_VIEWER` to an absolute path containing the pre-fix viewer.js to
also compare Canvas NEVER/ALWAYS/ONLY_AT_REST/blend-only and software WebGL
without changing the shipping assets. Set `EXCLUDE_CURRENT=1` if investigating
only the recorded baseline. These are host-browser checks, not Android
WebView or GPU performance measurements.
