# UltraView V2 — Deep Zoom architecture

Status: implementation in progress; no APK or performance certification yet.

## Design
- Use independently integrated upstream libvips (LGPL compliance including notices, source availability and relinking requirements), libjpeg-turbo, libpng and libtiff with Android NDK arm64-v8a and 16 KiB page alignment. Pin and audit versions. Do not reuse proprietary APK code or assets.
- Ingest Android SAF files through bounded streaming to app-private storage when the descriptor is not seekable. Use 64-bit file offsets and preserve original bytes. Verify storage budget and report physical resource limits rather than impose pixel/paywall limits.
- Use sequential access and disk-backed temporary storage for non-random-access formats. Generate a complete DZI pyramid using libvips dzsave with 256-pixel tiles, overlap 1, PNG lossless display tiles (8-bit display conversion explicitly disclosed for higher bit-depth sources), onepixel depth. Preserve original dimensions; never replace original image with preview. Publish only on success using staging directory and atomic rename. For very large tiled TIFF, consider a separate on-demand tile source to avoid full preprocessing.
- Use bundled upstream OpenSeadragon in Android WebView, Canvas preferred, local origin via intercepted assets; no CDN, no remote navigation, no JavaScript bridge required. Support fit, 1:1, pinch, pan, double-tap, smooth transitions and bounded cache. Tune cache and concurrency with device measurements.
- Crop and resize using native libvips streaming output; use separate destination, keep source intact. LAN sharing disabled by default; explicit opt-in, random access token, bind only as needed, read-only tile access, stop on demand. No ads, payments or telemetry.
- Report preparation progress and disk usage, support cancellation and cleanup, reuse validated caches keyed by source fingerprint and pyramid parameters. Never publish incomplete tiles as a completed image.

## Acceptance gates
1. Build real ARM64 APK with bundled native libs and bundled viewer; verify signing, ABI, ELF and APK 16 KiB alignment.
2. Run image fixtures JPEG/PNG/TIFF/BigTIFF, tiled and stripped, alpha, orientations, compressed TIFF, odd dimensions; compare decoded display tiles to known reference pixels (account for display color conversion).
3. Exercise >=100 million and >=1 billion pixels and a physically >4 GiB file, not merely a sparse-file offset test. Report preparation time, time to first view, pan/zoom latency, peak RSS/PSS, storage amplification, errors and device details. Host tests do not establish Android performance.
4. Verify lifecycle, cancellation, repeated opening, low disk, malformed input, offline mode and LAN access control. Test on actual ARM64 Android before claiming parity.
5. Deliver APK, complete independent source, third-party notices and actual test report. Never equate compilation with validation.

## Cost constraint
No paid services, billable CI runs or paid dependencies without owner approval. Keep workflows manual until free quota is verified.


## Current implementation notes

A cache key covers the full source file SHA-256 and a rendering schema
version. A hit reuses the generated tiles, but still reads the source once.
On a cache miss the first interactive image currently waits for the complete
atomic pyramid; direct viewport-driven TIFF rendering before the pyramid is
ready is not yet implemented. This distinction is part of acceptance, not an
assumption of performance parity.

Source files are not edited. Android SAF fds that can be reopened are
read directly; other providers are staged only when necessary. The DZI is
an sRGB display asset with full geometric dimensions; display and the current
DZI-derived PNG exporter are 8-bit, not archival round-trip or original ICC
preservation. Temporary storage and final disk overhead depend on content and
compression. The viewer and export do not require cloud services.
