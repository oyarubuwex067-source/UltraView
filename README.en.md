# UltraView

[中文](README.md) · [Desktop walkthrough](docs/media/demo.mp4) · [Contributing](CONTRIBUTING.md)

Browse large JPEG, PNG, TIFF and BigTIFF files offline. UltraView loads tiles at the level of detail needed for the viewport. Initial conversion takes time and disk space. Subsequent opens reuse a local cache.

![Linux viewer showing a generated fractal](docs/media/desktop.jpg)

The clip sequences offscreen Linux screenshots. Timing is illustrative.

## Android 0.4.0 preview

Android 9+, ARM64. Open a document, pinch to zoom, crop or export. Display and edited output use 8 bits per channel. Keep the original for analysis. Optional LAN sharing is off by default and uses plain HTTP. Anyone with the link on the network can view the entire image. Stop sharing explicitly before leaving.

Use JDK 17, Gradle 8.9, SDK 35 and NDK 27.2.12479018. Follow the [native build recipe](docs/third-party-deepzoom.md) before running `gradle :app:assembleDebug`. See the [renderer guide](renderer/README.md) for embedding.

## Windows and Linux 0.1.0 preview

Use CMake 3.21+, C++17 and Qt 6.5+. Run `cmake -S desktop -B build` then `cmake --build build --config Release`. Deploy libvips and Qt plugins per the [desktop guide](desktop/README.md). Drag in a local file, scroll to zoom, press R to rotate or F11 for full screen. Desktop lacks export, sharing and interrupted conversion resume.

[Host benchmarks](docs/performance-04.md) · [Release checks](docs/release.md) · [Security](SECURITY.md) · [Apache-2.0](LICENSE) · [Dependency licenses](THIRD_PARTY_NOTICES.md)
