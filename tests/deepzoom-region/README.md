# Viewport TIFF JNI verification

This Linux test exercises the **production** JNI bridge and Java RegionPyramid against host libvips. It is not an Android device test. Requires JDK 17, a C++ compiler, headers from the Android dependency recipe, libtiff.so.6 (4.5+) on the Linux host, and compatible host libvips (tested 8.17.3).

```sh
JAVA_HOME=... UV_VIPS_INCLUDE_PREFIX=... UV_VIPS_HOST_LIB=... tests/deepzoom-region/run.sh
```

Set `UV_GIANT_REGION_TEST=1` and `TMPDIR` on a filesystem with at least 4.8 GiB available for the optional physically allocated >4 GiB test. That check seeks to and verifies exact decoded RGBA for a tile located past byte offset 2^32.

The region engine is opt-in only for suitable tiled, contiguous TIFF/BigTIFF. It records supported Deep Zoom levels individually; an app should not advertise the other levels. Only the source's exact-size embedded tiled SubIFDs and one bounded 2× nearest reduction per source level are served. A single-level TIFF can serve full-resolution detail immediately, but a low-resolution overview still needs a separate preview/materialization strategy. No entire-image RAM allocation or image-derived disk cache is created by a region request. TIFF directory memory and codec scratch buffers are separate from the raster crop; directory/tile checks reject unusually big metadata or source tiles as ineligible for this mode. Java synchronizes region reads and handle disposal; cancellation is checked before and after each bounded native tile operation.
