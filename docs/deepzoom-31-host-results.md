# UltraView 0.3.1 host regression

Measured on the x86-64 Linux cloud host with pyvips 3.1.1, libvips 8.17.3
(same engine version, **not** the Android binary), two libvips threads, DZI
one-pixel depth, 256-pixel PNG tiles, and one-pixel overlap. Peak child RSS
is `/proc/self/status` `VmHWM`. Disk figures are completed tile-file payload
and allocated blocks, not transient peak disk usage. One observed run per
case; the filesystem was not guaranteed cold.

## Detailed real-world image and compression variants

[NIRCam Image of the “Cosmic Cliffs” in Carina](https://esawebb.org/images/weic2205a/),
ESA/Webb `weic2205a`, published full-size 14,575 × 8,441 (123,027,575 px).
Credit: **NASA, ESA, CSA, and STScI**. [ESA/Webb asset terms: CC BY 4.0](https://esawebb.org/copyright/).
This is a genuine released observation, not a synthetic enlargement or raw
instrument data. Downloaded bytes matched the ESA page's published SHA-256:
`591c5b9f712816805c3dc4a6ff17844bbb41b27cd455a9ca3f85e0c53c24beed`.
The original and losslessly derived inputs are 8-bit sRGB; their real TIFF
compression, strip/tile and container tags were checked independently.

| Full-resolution input | File bytes | SHA scan | Separate 512px preview / peak RSS | Full pyramid / peak RSS |
|---|---:|---:|---:|---:|
| ESA original: classic TIFF, LZW strips | 143,651,652 | 0.113 s | 1.438 s / 100,668 KiB | 5.983 s / 96,148 KiB |
| Derived classic TIFF: Deflate strips | 138,834,144 | 0.119 s | 1.130 s / 117,396 KiB | 8.227 s / 98,092 KiB |
| Derived BigTIFF: LZW tiles (256×256) | 140,383,608 | 0.160 s | 1.675 s / 99,696 KiB | 10.122 s / 98,460 KiB |

Each generated 2,574 tiles across 15 levels, with identical PNG storage totals:
250,670,050 payload bytes / 255,930,368 allocated bytes. Each checked full
level/coordinate coverage, exact decoded RGB in four highest-level tiles,
and exact neighboring two-pixel overlap strips (horizontal and vertical)
at levels 14 and 13. All eight checked hashes matched across the three
encodings. Exact sample hashes:

| Level / output sample | SHA-256 of decoded bytes |
|---|---|
| 14 / 0_0 | `c26a760ffd1012912e301737c3f17fa80bde3d2a906e0939d99e4d12770eb0b1` |
| 14 / 18_15 | `643d956e5378713189b43f25e6827553292c36d8f15a73418e67abe82ab52f2d` |
| 14 / 37_24 | `81ec2a38dab22cf1773911fe14164693c3af41cacb81ef3f9e0454f700f98d96` |
| 14 / 56_32 | `3de3b3ae30bdf9b70a93cd49d8be634517110bda5d41a27f8b90f1e21bd04a41` |
| 14 / shared columns | `bb99aed001558d4009eea13df777de8ed0c313c790cf88467f9008f1ca3eba8f` |
| 14 / shared rows | `f3280358a4e08d424e794543ca041d4e434d93a96aebb739e79f2dd59fcc111f` |
| 13 / shared columns | `293ccd92d4df5fe9a5ab5234ec01cbe4e1ecb9a4272d8781f27fcc501e134d2e` |
| 13 / shared rows | `d2ea3fae45990d1010c4e5ba39f75be7b38fb739840e692b752f192c77919f95` |

## Separately regenerated synthetic corpus

| Fixture | Image size | SHA scan | 512px preview / peak RSS | Full pyramid / peak RSS | Cache payload / allocated |
|---|---|---:|---:|---:|---:|
| Ordinary PNG | 12,288×10,240 (125,829,120 px) | 0.012 s | 0.224 s / 106,048 KiB | 2.741 s / 86,692 KiB | 19,881,181 / 22,200,320 B |
| Uncompressed BigTIFF | 33,024×32,768 (1,082,130,432 px) | 2.921 s | 6.353 s / 361,336 KiB | 19.108 s / 233,472 KiB | 142,759,823 / 165,351,424 B |

The giant fixture is 4,328,720,164 logical bytes, 4,328,726,528 allocated bytes
(non-sparse); its final encoded source tile starts at 4,328,259,600, beyond
2^32. It generated 22,109 tiles in 17 levels, and all four exact sampled
RGB-alpha hashes matched the previous tests and independent coordinate oracle.
Its far-corner decoded SHA-256 is
`80ceffd4b7a3125b6adee7602fca17a8a3ff4c00d42ae0cd86afc9e07e1e3df7`.
The PNG produced 2,572 tiles in 15 levels; all three previous spatial hashes
matched. A staged copy was deliberately omitted in this rerun to avoid a
second giant file; the source, final tile children and all fixtures were read
locally and the synthetic/derived temporary files were removed.

Repro: [photo fixture](../tests/deepzoom-photo/README.md) and
[synthetic suites](../tests/deepzoom/README.md). No large binaries in source.
An exact overlap does **not** validate texture blending, renderer seams,
Android process-death cache reuse, actual phone memory, or user-visible
performance. The isolated thumbnail timing is not the app's first frame.
