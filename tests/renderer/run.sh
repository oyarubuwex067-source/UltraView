#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -source 17 -target 17 -d "$out" renderer/src/main/java/com/zz/ultraview/renderer/DziSource.java tests/renderer/SourceTest.java
java -cp "$out" com.zz.ultraview.renderer.SourceTest "$out"
assets=renderer/src/main/assets/deepzoom
node --check "$assets/viewer.js"
(cd "$assets/vendor" && echo '14d587cd3ee7c4861f1a41077ce642029364a21029956ba635bd8fb1202cf9ad  openseadragon-6.1.1.min.js' | sha256sum -c -)
