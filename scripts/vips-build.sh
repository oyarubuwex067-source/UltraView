#!/usr/bin/env bash
# Open-source Android arm64 Deep Zoom SDK/source build (no generated blobs in git).
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="${UV_VIPS_WORK:-$root/build/vips-android}"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$sdk/ndk/27.2.12479018}}"
: "${UV_JOBS:=4}"
api=28
tools="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
cc="$tools/aarch64-linux-android${api}-clang"
cxx="$tools/aarch64-linux-android${api}-clang++"
[[ -x "$cc" ]] || { echo 'Set ANDROID_NDK_HOME to Android NDK r27 (or compatible).' >&2; exit 1; }
mkdir -p "$work"/{src,out,prefix}
work="$(cd "$work" && pwd)"
src="$work/src"; out="$work/out"; prefix="$work/prefix"
toolchain="$ndk/build/cmake/android.toolchain.cmake"
for tool in git curl cmake ninja meson pkg-config make; do command -v "$tool" >/dev/null; done

fetch_git() {
  local name="$1" url="$2" tag="$3" commit="$4"
  if [[ ! -d "$src/$name/.git" ]]; then
    git -c advice.detachedHead=false clone --quiet --depth 1 --branch "$tag" "$url" "$src/$name"
  fi
  test "$(git -C "$src/$name" rev-parse HEAD)" = "$commit"
}
fetch_git archive https://github.com/libarchive/libarchive.git v3.8.11 03036ffa409a2aa1c5bbad35be2202641a040fda
fetch_git jpeg https://github.com/libjpeg-turbo/libjpeg-turbo.git 3.2.1 7b4993786d856cbccabfc0ed2f923ba000e326cc
fetch_git png https://github.com/pnggroup/libpng.git v1.6.59 cd952f49f95bb27154ae77dbb103032d95f6e580
fetch_git tiff https://gitlab.com/libtiff/libtiff.git v4.7.1 5fe20d0e9aba49a6a350ed533459d1505203838f
fetch_git pcre2 https://github.com/PCRE2Project/pcre2.git pcre2-10.46 b2bd4254b379b9d7dc9a3dda060a7e27009ccdff
fetch_git expat https://github.com/libexpat/libexpat.git R_2_7_3 4575e52f83e0d6d7bd24939eab8952bbc7bc358f
fetch_git glib https://github.com/GNOME/glib.git 2.84.4 41eca60845d3fc309af361f5e7f801ba339099aa
fetch_git vips https://github.com/libvips/libvips.git v8.17.3 0c9151a4f416d2f8ae20a755db218f6637050eec
ffi_sha=bc9842a18898bfacb0ed1252c4febcc7e78fa139fd27fdc7a3e30d9d9356119b
if [[ ! -f "$src/libffi-3.4.8.tar.gz" ]]; then
  curl --fail --location --retry 2 --max-time 180 \
    https://github.com/libffi/libffi/releases/download/v3.4.8/libffi-3.4.8.tar.gz -o "$src/libffi-3.4.8.tar.gz.tmp"
  mv "$src/libffi-3.4.8.tar.gz.tmp" "$src/libffi-3.4.8.tar.gz"
fi
printf '%s  %s\n' "$ffi_sha" "$src/libffi-3.4.8.tar.gz" | sha256sum --check
[[ -x "$src/libffi-3.4.8/configure" ]] || tar -xf "$src/libffi-3.4.8.tar.gz" -C "$src"

exif_sha=4a055ed6575e61ca46c3172be3c753cc16c9becd0f99ec71d58dd0e471476c0c
if [[ ! -f "$src/libexif-0.6.26.tar.xz" ]]; then
  curl --fail --location --retry 2 --max-time 180 \
    https://github.com/libexif/libexif/releases/download/v0.6.26/libexif-0.6.26.tar.xz -o "$src/libexif-0.6.26.tar.xz.tmp"
  mv "$src/libexif-0.6.26.tar.xz.tmp" "$src/libexif-0.6.26.tar.xz"
fi
printf '%s  %s\n' "$exif_sha" "$src/libexif-0.6.26.tar.xz" | sha256sum --check
[[ -x "$src/libexif-0.6.26/configure" ]] || tar -xf "$src/libexif-0.6.26.tar.xz" -C "$src"

export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig:$prefix/share/pkgconfig"
unset PKG_CONFIG_PATH
mkdir -p "$prefix/lib/pkgconfig"
cat >"$prefix/lib/pkgconfig/zlib.pc" <<'PC'
Name: zlib
Description: Android NDK system zlib
Version: 1.2.13
Libs: -lz
Cflags:
PC

cmake_dep() {
  local name="$1" source="$2";shift 2
  cmake -S "$source" -B "$out/$name" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$toolchain" -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM="android-$api" -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF \
    -DCMAKE_PREFIX_PATH="$prefix" -DCMAKE_INSTALL_PREFIX="$prefix" \
    -DCMAKE_INSTALL_LIBDIR=lib "$@"
  cmake --build "$out/$name" --parallel "$UV_JOBS"
  cmake --install "$out/$name"
}
cmake_dep jpeg "$src/jpeg" -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_TURBOJPEG=OFF -DWITH_TESTS=OFF -DWITH_TOOLS=OFF
cmake_dep png "$src/png" -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF
cmake_dep tiff "$src/tiff" -Dtiff-tools=OFF -Dtiff-tests=OFF -Dtiff-contrib=OFF -Dtiff-docs=OFF -Dtiff-cxx=OFF \
  -Djpeg=ON -Dold-jpeg=OFF -DJPEG_INCLUDE_DIR="$prefix/include" -DJPEG_LIBRARY="$prefix/lib/libjpeg.a" \
  -Dzlib=ON -Djbig=OFF -Dlzma=OFF -Dzstd=OFF -Dwebp=OFF -Dlerc=OFF -Dlibdeflate=OFF
cmake_dep pcre2 "$src/pcre2" -DPCRE2_BUILD_TESTS=OFF -DPCRE2_BUILD_PCRE2GREP=OFF -DPCRE2_BUILD_PCRE2_8=ON -DPCRE2_SUPPORT_JIT=OFF
cmake_dep expat "$src/expat/expat" -DEXPAT_SHARED_LIBS=OFF -DEXPAT_BUILD_TOOLS=OFF -DEXPAT_BUILD_EXAMPLES=OFF -DEXPAT_BUILD_TESTS=OFF -DEXPAT_BUILD_DOCS=OFF
# libvips gates even the filesystem dzsave operation behind libarchive.
cmake_dep archive "$src/archive" -DENABLE_TEST=OFF -DENABLE_TAR=OFF -DENABLE_CPIO=OFF -DENABLE_CAT=OFF -DENABLE_UNZIP=OFF \
  -DENABLE_OPENSSL=OFF -DENABLE_MD=OFF -DENABLE_LIBB2=OFF -DENABLE_LZ4=OFF -DENABLE_LZO=OFF \
  -DENABLE_LZMA=OFF -DENABLE_ZSTD=OFF -DENABLE_BZip2=OFF -DENABLE_LIBXML2=OFF -DENABLE_BSDXML=OFF \
  -DENABLE_EXPAT=OFF -DENABLE_PCREPOSIX=OFF -DENABLE_PCRE2POSIX=OFF -DENABLE_LIBGCC=OFF \
  -DENABLE_XATTR=OFF -DENABLE_ACL=OFF -DENABLE_ICONV=OFF -DENABLE_ZLIB=ON
mkdir -p "$out/ffi"
(
  cd "$out/ffi"
  if [[ ! -f Makefile ]]; then
    CC="$cc" AR="$tools/llvm-ar" RANLIB="$tools/llvm-ranlib" CFLAGS='-O2 -fPIC' \
      "$src/libffi-3.4.8/configure" --host=aarch64-linux-android --prefix="$prefix" \
      --libdir="$prefix/lib" --disable-shared --enable-static --with-pic --disable-docs
  fi
  make -j "$UV_JOBS"
  make install
)
mkdir -p "$out/exif"
(
  cd "$out/exif"
  if [[ ! -f Makefile ]]; then
    CC="$cc" AR="$tools/llvm-ar" RANLIB="$tools/llvm-ranlib" CFLAGS='-O2 -fPIC' \
      "$src/libexif-0.6.26/configure" --host=aarch64-linux-android --prefix="$prefix" \
      --libdir="$prefix/lib" --disable-shared --enable-static --with-pic --disable-docs --disable-nls
  fi
  make -j "$UV_JOBS"
  make install
)
cat >"$work/android-arm64.ini" <<CROSS
[binaries]
c = '$cc'
cpp = '$cxx'
ar = '$tools/llvm-ar'
strip = '$tools/llvm-strip'
pkg-config = 'pkg-config'

[properties]
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'

[built-in options]
c_args = ['-fPIC']
cpp_args = ['-fPIC']
c_link_args = ['-Wl,-z,max-page-size=16384']
cpp_link_args = ['-Wl,-z,max-page-size=16384']
CROSS

meson_dep() {
  local name="$1";shift
  if [[ -f "$out/$name/build.ninja" ]]; then
    meson setup --reconfigure "$out/$name" "$src/$name" "$@"
  else
    meson setup "$out/$name" "$src/$name" --cross-file "$work/android-arm64.ini" \
      --prefix "$prefix" --libdir lib --buildtype release --default-library static "$@"
  fi
  meson compile -C "$out/$name" -j "$UV_JOBS"
  meson install -C "$out/$name" --no-rebuild
}
meson_dep glib -Dnls=disabled -Dtests=false -Dinstalled_tests=false -Dintrospection=disabled \
  -Dlibmount=disabled -Dselinux=disabled -Dxattr=false -Dlibelf=disabled -Dsysprof=disabled -Dman-pages=disabled
disable=()
for f in cfitsio cgif fftw fontconfig heif imagequant jpeg-xl lcms magick matio nifti openexr openjpeg openslide highway orc pangocairo pdfium poppler quantizr rsvg spng webp; do
  disable+=("-D$f=disabled")
done
meson_dep vips "${disable[@]}" -Dintrospection=disabled -Dmodules=disabled -Dvapi=false -Dexamples=false \
  -Darchive=enabled -Dexif=enabled -Dcplusplus=false -Ddocs=false -Dnsgif=false -Dppm=false -Danalyze=false -Dradiance=false -Djpeg=enabled -Dtiff=enabled -Dpng=enabled -Dzlib=enabled

dest="${UV_VIPS_JNI_OUT:-$root/app/src/main/jniLibs/arm64-v8a}"
notices="${UV_VIPS_LICENSES_OUT:-$work/licenses}"
mkdir -p "$dest" "$notices"
binary="$work/libultraview_vips.so"
read -r -a flags <<< "$(pkg-config --static --cflags --libs vips)"
"$cxx" -std=c++17 -O2 -fPIC -shared -static-libstdc++ -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
  -Wl,--exclude-libs,ALL -Wl,-soname,libultraview_vips.so -o "$binary" "$root/app/src/main/cpp/vips_bridge.cpp" \
  -Wl,--start-group "${flags[@]}" -Wl,--end-group -landroid -llog
# Require registered operation code before stripping static-library symbols.
"$tools/llvm-nm" --defined-only "$binary" >"$work/link-symbols.txt"
grep -q 'vips_foreign_save_dz_get_type' "$work/link-symbols.txt"
"$tools/llvm-strip" --strip-unneeded "$binary"
"$tools/llvm-readelf" -lW "$binary" | awk '/ LOAD / && $NF != "0x4000" {bad=1} END {exit bad}'
for spec in archive:COPYING libexif-0.6.26:COPYING jpeg:LICENSE.md jpeg:README.ijg png:LICENSE tiff:LICENSE.md pcre2:LICENCE.md pcre2:COPYING expat:expat/COPYING glib:COPYING glib/subprojects/gvdb:COPYING glib/subprojects/proxy-libintl:COPYING vips:LICENSE libffi-3.4.8:LICENSE; do
  dep="${spec%%:*}"; file="${spec#*:}"; cp "$src/$dep/$file" "$notices/${dep//\//_}-${file##*/}"
done
install -m 755 "$binary" "$dest/.libultraview_vips.so.tmp"
mv -f "$dest/.libultraview_vips.so.tmp" "$dest/libultraview_vips.so"
echo "built $dest/libultraview_vips.so"
