# Deep Zoom host validation

Status: host-only acceptance of the selected libvips pipeline and lossless
display-tile contract. This is not an Android install/gesture/renderer benchmark.

## Method

- x86-64 Linux cloud host, pyvips 3.1.1 and libvips 8.18.8 binary wheel;
  `VIPS_CONCURRENCY=2`, libvips operation cache disabled for the harness.
- DZI, 256-pixel tiles, 1-pixel overlap, one-pixel depth, PNG compression level
  3, no blank tile skipping, metadata removed. EXIF row-reordering transforms
  are fed a random-access (may spill to disk) loader before autorotation.
- Source is normalized to an 8-bit display representation. JPEG checks use
  the source's decoded pixels, not pre-compression RGB. The large BigTIFF
  checks use an independent RGBA pattern oracle, not another decoder.
- Per-child wall time and peak RSS include different work for each column;
  cold OS cache is not guaranteed. Allocated cache blocks are reported
  separately from logical bytes; peak temporary allocations and Android
  app PSS are not measured.

## Functional checks

All six basic host cases passed: baseline JPEG, progressive EXIF 6 JPEG
(777 × 513 source appears 513 × 777), ordinary and Adam7-interlaced PNG,
strip TIFF and tiled BigTIFF. Each checks DZI width, height, tile size, overlap,
all eleven levels, completeness and expected dimensions of every tile, and
exact source pixels in three highest-resolution sample tiles including an edge.
All four small lossless variants have identical verified sample SHA-256 hashes.
The EXIF 6 case reproduces a real limitation: `access=sequential` +
`autorot` failed with `VipsJpeg: out of order read at line 513`. Loading
with random access for the row-reordering orientation passed.

The 125,829,120-pixel PNG produced 2,572 tiles over 15 levels. The physically
allocated 1,082,130,432-pixel uncompressed BigTIFF (33,024 × 32,768) produced
22,109 tiles over 17 levels. Its file is 4,328,720,164 bytes and occupies
4,328,726,528 bytes. The last real source tile starts at byte 4,328,259,600,
strictly above the 4 GiB boundary. Four highest-level destination tiles
matched the independent oracle byte for byte, including the far corner
with SHA-256 `80ceffd4b7a3125b6adee7602fca17a8a3ff4c00d42ae0cd86afc9e07e1e3df7`.

## Measured results

Peak RSS below is Linux `/proc/self/status` VmHWM for each isolated child after
exec; fixture generation and verification are outside the measured phase.

| Fixture | Full-file SHA-256 scan | Optional stage + fsync | Standalone 512px preview / peak RSS | Full DZI / peak RSS | Final DZI tile data (logical / allocated) |
|---|---:|---:|---:|---:|---:|
| 125.83 MP ordinary PNG | 0.012 s | 0.043 s | 0.237 s / 92,780 KiB | 1.983 s / 86,148 KiB | 19,879,405 / 22,200,320 B |
| 1.082 GP physically 4.03 GiB BigTIFF | 3.059 s | 1.916 s | 8.378 s / 359,912 KiB | 22.496 s / 231,732 KiB | 142,760,020 / 165,351,424 B |

A repeat on the same host recorded a 4.054 s staging copy, 6.420 s standalone
thumbnail, and 22.902 s complete pyramid on the giant file. Treat these as
example run times, not speed promises or percentile values.

Controlled stress, deliberately feeding the **unbounded generic libvips
path** rather than UltraView's bounded fallback:

| Fixture | Full DZI | Peak child RSS | Highest-level checks |
|---|---:|---:|---|
| 125.83 MP progressive JPEG | 3.683 s | 838,000 KiB | Three sample tiles exactly match the decoded JPEG |
| 125.83 MP Adam7 PNG | 3.592 s | 439,700 KiB | Three sample tiles exactly match the source |

These figures expose why the generic progressive/Adam7 path should not be
used blindly on phones. They are not measurements of the APK's fallback.

## Performance boundaries

Full disk materialization is not on-demand source decoding: a previously unseen
image must be processed before the full-resolution tile cache is ready. A direct
seekable file avoids a staging copy, not the source hash or pyramid write. Cache
hits still scan the entire original under content-key validation. Even the
separately timed 512px thumbnail is neither instantaneous nor necessarily a memory
win on the non-pyramidal 4 GiB test image. A selective native TIFF source path
or an embedded preview would be a different design, not a capability proven here.
Progressive JPEG and interlaced PNG should be pressure-tested separately because
a fixed bitmap cache does not cap decoder working memory. Usable-space checks and
cleanup bound disk work operationally, not by imposing an image pixel limit.

See `tests/deepzoom/README.md` for reproduction and fixture requirements. APK
SAF >4 GiB, GPU texture churn, frame stats, latency, and PSS still require Android
hardware or suitable device instrumentation.

## Pinned-engine JNI smoke

The production JNI bridge was also built and called through OpenJDK 17 on
x86-64 Linux, using matching libvips **8.17.3** headers and a real 8.17.3
host shared library. The only host adaptation was the JDK's
`AttachCurrentThread` parameter signature in a temporary source copy.

- Native build and preview passed for baseline JPEG, PNG, strip TIFF, and
  tiled BigTIFF. PNG decoded bytes matched exactly for a tile including
  overlap and the odd-size far corner; progress callbacks ended at 100%.
- EXIF-6 progressive JPEG and Adam7 PNG were correctly identified for the
  bounded fallback before creating a DZI; this validates dispatch, not
  the effectiveness or performance of that fallback.
- Cancellation before materialization published no DZI.

This is stronger than invoking libvips alone, but still does not validate
ARM64 APK dependency packaging, JNI on Android, or rendering performance.
