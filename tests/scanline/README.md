# Native JPEG/PNG cache host checks

Run on a 64-bit Linux machine with Git, CMake, a C++17 compiler and development
headers for zlib (for example, `zlib1g-dev` on Ubuntu). The script uses the
same libjpeg-turbo and libpng tags as Android. It does not install software or
use a paid service. Existing checkouts can be supplied with
`UV_SCANLINE_JPEG_SOURCE` and `UV_SCANLINE_PNG_SOURCE`.

```sh
bash tests/scanline/check.sh
UV_SCANLINE_LARGE=1 bash tests/scanline/check.sh
TMPDIR=/path/to/local/disk UV_SCANLINE_LARGE=4gb bash tests/scanline/check.sh
```

- Default: baseline/progressive JPEG compares an edge region to independent
  sequential decoder output; progressive mode asserts coefficient spill does
  occur. Regular and Adam7 PNG compare exact full-resolution pixel channels
  (after Android-style alpha premultiplication) and a sampled pyramid region.
- `UV_SCANLINE_LARGE=1` adds a 100,010,000-pixel PNG. Allow 700 MB temporarily.
- `UV_SCANLINE_LARGE=4gb` runs a separate 1.08 gigapixel uncompressed PNG
  case and asserts the **input** exceeds 4 GiB. Both input and decoded cache
  occupy scratch, so use an actual disk with at least 11 GiB free; a small
  RAM-backed `/tmp` is unsuitable.
- Output reports index time, validated region reads, input and logical cache
  sizes, and Linux process peak RSS. Small lookups may round down to 0 ms.
  These tests use a mock for AndroidBitmap, exclude kernel page cache from
  RSS, and do not measure phone rendering, battery, or filesystem speed.
