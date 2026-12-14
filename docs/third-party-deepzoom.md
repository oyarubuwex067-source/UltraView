# UltraView Deep Zoom: third-party notices and corresponding source

UltraView is independent of View Large Image. This branch does not contain
that application's source, binaries, screenshots, branding or resources.

The local build requires JDK 17, Gradle 8.9, Android SDK 35 and Android NDK
27.2.12479018. On Linux install CMake, Ninja 1.11.1.4, Meson 1.8.2, pkg-config, make, git and
curl. The Ubuntu 24.04 packaged Meson 1.3.2 is too old for the pinned GLib. Then run:

```sh
export ANDROID_HOME=/path/to/android-sdk
UV_VIPS_LICENSES_OUT="$PWD/app/src/main/assets/licenses/vips-generated" bash scripts/vips-build.sh
gradle :app:assembleDebug
```

`scripts/vips-build.sh` is the exact source acquisition, configuration and
linking recipe for the distributed native library. It checks repository
commit IDs or the published archive hash before building. No source is
downloaded on the phone. All viewer assets are included in the APK.

- [libvips](https://github.com/libvips/libvips) (LGPL-2.1-or-later)
- [GLib](https://gitlab.gnome.org/GNOME/glib) (LGPL-2.1-or-later)
  Its pinned GVDB and proxy-libintl build inputs are covered by the bundled notices.
- [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) (IJG, BSD and zlib terms; see bundled notices)
- [libpng](https://github.com/pnggroup/libpng) (libpng license)
- [LibTIFF](https://gitlab.com/libtiff/libtiff) (libtiff permissive license)
- [libarchive](https://github.com/libarchive/libarchive) (BSD-style; enables DZI file output)
- [libexif](https://github.com/libexif/libexif) (LGPL-2.1-or-later; EXIF orientation)
- [libffi](https://github.com/libffi/libffi) (MIT-style)
- [PCRE2](https://github.com/PCRE2Project/pcre2) (BSD-3-Clause)
- [Expat](https://github.com/libexpat/libexpat) (MIT)
- [OpenSeadragon 6.1.1](https://github.com/openseadragon/openseadragon/tree/v6.1.1) (BSD-3-Clause; untouched distribution asset and notice under `renderer/src/main/assets/deepzoom/vendor`)
- Android system zlib via the NDK.

Native dependency licenses are included under `assets/licenses` in the APK.
Source distribution must include the UltraView code and build scripts and
offer the exact native library sources used to build it (including any
patches). Recipients have permission to modify or replace the LGPL components,
rebuild/relink the combined library and APK, and reverse engineer for
debugging such modifications. For local relinking, replace the pinned source
checkout or edit the fetched source after verification, rerun the same compiler
and linker recipe, then rebuild and sign the APK with your own Android key.
