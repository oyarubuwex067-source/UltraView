# UltraView Desktop 0.1.0

64 位桌面预览版。将一张本地图片拖到窗口，或按 Ctrl+O 选择 JPEG、PNG、TIFF、BigTIFF。
首次建立 PNG 图块金字塔可能需要较长时间和大量空闲磁盘空间。完成后再次打开会复用缓存。
对多页文件读取默认页。未实现手机端的导出、局域网共享、按需 TIFF 和断点续传。

- 滚轮以指针为中心缩放，左键拖动，双击切换适应与原大。
- F 适应，1 原大，R 旋转，F11 全屏，Esc 退出全屏。
- 清理缓存前关闭所有 UltraView 窗口。缓存目录内是可重建的图块，取消后可能留下 .partial 目录。
- 缓存按本地路径、字节数、时间和五处采样复用。若替换原图后显示旧内容，请清理对应缓存。
- 预览版请仅打开可信的本地图片。Windows 安装器和程序均未做发行者签名。

## Build

Use a C++17 compiler and Qt 6 Widgets. Build with CMake or compile main.cpp and pyramid.cpp together.
Place the libvips 8.18.8 shared library next to the executable as vips.dll (Windows) or libvips.so.42 (Linux).
Deploy Qt libraries and platform plugins with the executable if Qt is not installed. The Windows build uses MinGW x64.
To run the offscreen UI smoke test, substitute smoke.cpp for main.cpp and pass an image file with QT_QPA_PLATFORM=offscreen.
Run check_formats.py with the Linux executable path on a sparse-file capable filesystem. This checks pixel values, cache reuse, invalid input and a pixel offset beyond 4 GiB.
