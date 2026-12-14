# BigTIFF offset and pixel acceptance (Linux host)

Run `bash tests/native/check-big.sh` on a Linux filesystem with at least
4.6 GiB scratch free, a C++17 compiler, pkg-config, and libtiff 4.5 or newer.
Set `TMPDIR` to select the filesystem. For a local static build use
`TIFF_CFLAGS="-I/path/to/libtiff/libtiff -I/path/to/build/libtiff"` and
`TIFF_LIBS="/path/to/build/libtiff/libtiff.a -lz -lm"`. The fixture is cleaned
up on success and normal shell exit, including handled termination signals.

The test writes a **physically allocated** uncompressed RGBA BigTIFF at
33,024 × 32,768 pixels. It checks file length, allocated disk blocks, and the
actual recorded offset of the last tile (> 2^32) before passing a read-only fd
to the application decoder. It checks near-header and near-end tiles,
cross-tile boundaries, 1:1 and 2x sampling and the destination stride.
An independent coordinate-based pixel oracle checks every returned channel;
a hash of output bytes helps reproduce the findings.

A separate two-level Deflate BigTIFF checks genuine SubIFD selection using
distinct pixel patterns for native 1x and 2x output.

Timings are single-run elapsed times, not percentile benchmarks. A successful
`POSIX_FADV_DONTNEED` call is a best-effort hint, not a confirmed cold
system cache. Peak RSS is from the host test process (also generated the
fixture), and depends on the machine, not Android heap or application PSS.
These tests mock the Android bitmap interface while executing the real C++
decoder; Android device performance, GPU rendering, gesture latency and a
4 GiB file selected through Android's document picker are separate tests.
