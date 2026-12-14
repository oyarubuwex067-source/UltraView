# Dependency notices

The Apache-2.0 grant covers original UltraView work. Keep all upstream copyright and license notices.

* The source tree includes [OpenSeadragon 6.1.1](renderer/src/main/assets/deepzoom/vendor/UPSTREAM.txt) under its [BSD-3-Clause license](renderer/src/main/assets/deepzoom/vendor/LICENSE-OpenSeadragon.txt).
* Android builds fetch libvips, GLib, libexif and codecs. See the [component terms and relink instructions](docs/third-party-deepzoom.md) and [pinned build inputs](scripts/vips-build.sh). Generated libraries and their generated notices are outside this source archive.
* Desktop builds use Qt 6 Core, Gui, Widgets and platform plugins plus libvips 8.18.8. Qt, libvips, plugins, codecs and compiler runtimes carry independent terms. See [Qt licensing](https://www.qt.io/licensing/open-source-lgpl-obligations) and the notices from each exact build.

Before distributing binaries, inventory every bundled file, collect its license, corresponding sources and patches where required, and verify replacement or relinking with the shipped build instructions. Preserve rights to debug modified components. Include the resulting materials alongside each applicable download.
