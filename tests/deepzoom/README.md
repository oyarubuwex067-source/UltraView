# Deep Zoom host acceptance

Representative x86-64 Linux test of public libvips `dzsave` and the APK's tile
contract. It does not invoke the APK, benchmark Android, or move personal files.
Synthetic fixtures are created under disposable scratch and removed.

```sh
python3 -m venv /tmp/ultraview-dz-venv
. /tmp/ultraview-dz-venv/bin/activate
pip install -r tests/deepzoom/requirements.txt
VIPS_CONCURRENCY=2 python3 tests/deepzoom/verify.py
```

The default tests baseline JPEG, progressive JPEG with EXIF orientation 6,
baseline PNG, Adam7 PNG, strip TIFF and tiled BigTIFF. It checks the descriptor,
every level and tile extent including overlap and exact decoded pixels of
three full-resolution PNG tiles including a corner. The JPEG oracle is decoded
JPEG, not its pre-encoding source. The small lossless fixtures match each other.

```sh
python3 tests/deepzoom/verify.py --suite large
python3 tests/deepzoom/verify.py --suite giant --scratch /large/scratch --stage
python3 tests/deepzoom/verify.py --suite codec-stress
```

The giant test needs a C++17 compiler, pkg-config and libtiff development files.
Allow at least 5 GiB free scratch (10 GiB with a staging copy). For a local
libtiff use `TIFF_CFLAGS` and `TIFF_LIBS`. The test confirms actual disk allocation
and a real tile offset above 4 GiB before decoding. Highest-level PNG tiles
are compared against an independent coordinate-based RGBA oracle. `--stage`
measures a bounded host copy plus fsync. Reported disk totals are final file
bytes/allocated blocks, not peak temporary space. Run one giant job at a time.

A separate 512-pixel thumbnail is timed; it does not measure Android first
paint. A full-file hash is likewise separate and does not prove phone warm-open
latency. Timings are elapsed wall time; peak child RSS is not Android heap or
PSS. The filesystem may be warm. `codec-stress` may be memory-heavy and is not
part of the default smoke suite.

## VipsBridge JNI smoke

The optional `tests/deepzoom/bridge-smoke.sh` compiles the production bridge
against Linux host libvips **8.17.3** and calls it from OpenJDK 17. On the host
used here, `VIPS_INCLUDE_PREFIX` was the 8.17.3 build prefix containing
`include/vips`, `include/glib-2.0`, and `lib/glib-2.0/include`;
`VIPS_HOST_LIBRARY` was the x86-64 `libvips-*.so.42` from
`pyvips-binary==8.17.3` (installed in a separate target directory).
Set `JAVA_HOME` and expose the Python fixture dependencies on `PYTHONPATH`.
Use matching header and runtime versions. A temporary bridge copy adapts the
OpenJDK AttachCurrentThread void-pointer signature; production code is not
changed. Verifies JNI build, preview, overlap/corner handling, exact PNG
pixels, bounded-codec dispatch, and immediate cancellation. It does not test
the APK's Android link/load path or Java-to-bounded-decoder handoff.
