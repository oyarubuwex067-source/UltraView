cmake_minimum_required(VERSION 3.22.1)
project(ultraview LANGUAGES C CXX)
include(FetchContent)
include(ExternalProject)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(tiff-tools OFF CACHE BOOL "" FORCE)
set(tiff-tests OFF CACHE BOOL "" FORCE)
set(tiff-contrib OFF CACHE BOOL "" FORCE)
set(tiff-docs OFF CACHE BOOL "" FORCE)
set(tiff-cxx OFF CACHE BOOL "" FORCE)
# Initial build: baseline, LZW, PackBits and Deflate TIFFs; optional codecs disabled.
set(jpeg OFF CACHE BOOL "" FORCE)
set(zlib ON CACHE BOOL "" FORCE)
set(jbig OFF CACHE BOOL "" FORCE)
set(lzma OFF CACHE BOOL "" FORCE)
set(zstd OFF CACHE BOOL "" FORCE)
set(webp OFF CACHE BOOL "" FORCE)
set(lerc OFF CACHE BOOL "" FORCE)
set(libdeflate OFF CACHE BOOL "" FORCE)
FetchContent_Declare(libtiff GIT_REPOSITORY https://gitlab.com/libtiff/libtiff.git GIT_TAG v4.7.1 GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(libtiff)
# libjpeg-turbo deliberately does not support add_subdirectory. Its build
# stays isolated, but uses the same Android toolchain and ABI as the APK.
FetchContent_Declare(uv_jpeg
  GIT_REPOSITORY https://github.com/libjpeg-turbo/libjpeg-turbo.git
  GIT_TAG 3.2.1
  GIT_SHALLOW TRUE)
FetchContent_GetProperties(uv_jpeg)
if(NOT uv_jpeg_POPULATED)
  FetchContent_Populate(uv_jpeg)
endif()
set(UV_JPEG_BUILD "${CMAKE_CURRENT_BINARY_DIR}/jpeg-android")
file(MAKE_DIRECTORY "${UV_JPEG_BUILD}")
ExternalProject_Add(uv_jpeg_build
  SOURCE_DIR "${uv_jpeg_SOURCE_DIR}"
  BINARY_DIR "${UV_JPEG_BUILD}"
  CMAKE_ARGS
    "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
    "-DANDROID_ABI=${ANDROID_ABI}"
    "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
    "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
    "-DCMAKE_POSITION_INDEPENDENT_CODE=ON"
    "-DCMAKE_BUILD_TYPE=Release"
    "-DENABLE_SHARED=OFF"
    "-DENABLE_STATIC=ON"
    "-DWITH_TURBOJPEG=OFF"
    "-DWITH_TESTS=OFF"
    "-DWITH_TOOLS=OFF"
  BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target jpeg-static
  BUILD_BYPRODUCTS "${UV_JPEG_BUILD}/libjpeg.a"
  INSTALL_COMMAND "")
add_library(uv_jpeg_static STATIC IMPORTED)
set_target_properties(uv_jpeg_static PROPERTIES
  IMPORTED_LOCATION "${UV_JPEG_BUILD}/libjpeg.a")
add_dependencies(uv_jpeg_static uv_jpeg_build)

set(PNG_SHARED OFF CACHE BOOL "" FORCE)
set(PNG_STATIC ON CACHE BOOL "" FORCE)
set(PNG_TESTS OFF CACHE BOOL "" FORCE)
set(PNG_TOOLS OFF CACHE BOOL "" FORCE)
FetchContent_Declare(uv_png
  GIT_REPOSITORY https://github.com/pnggroup/libpng.git
  GIT_TAG v1.6.59
  GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(uv_png)

add_library(ultraview SHARED reader.cpp scanline.cpp)
add_dependencies(ultraview uv_jpeg_build)
target_include_directories(ultraview PRIVATE "${uv_jpeg_SOURCE_DIR}/src" "${UV_JPEG_BUILD}")
target_link_libraries(ultraview PRIVATE tiff uv_jpeg_static png_static android jnigraphics log)
