# UltraView · Android 超大图

独立实现的本地超大图浏览器。当前主开发分支为 vNext，V0.2.0-dev 是待真机验收的测试版，不是已达成竞品完整等价的最终版。没有广告、内购、账号或图像总像素门槛。原图不修改。

- 浏览：打开图片、适应窗口、1:1、双击和捏合缩放、拖动平移；按可视区域异步解码和缓存，窗口硬件加速。
- 解码：JPEG（含渐进）与 PNG（含 Adam7）先顺序解码到私有磁盘金字塔，之后随机读取所需区域；不把原图全载入内存。索引可能需要等待和足够空间。
- TIFF/BigTIFF：libtiff、64 位定址的原生区域读取、分块/条带与 SubIFD。已验证未压缩、Deflate，现有库启用了常规 LZW/PackBits；并非任意 TIFF 子编码。无预览层的图像先给粗览，放大可读取选定原像素。极端大块的部分编码仍会明确报错。
- 导出：可框选裁剪，或改宽高后流式保存为 RGBA8 PNG。尺寸不变时保留所选区域的解码像素；主动缩小才重采样。当前不保留原文件的色深、ICC 和元数据。
- 局域网：主动选择 Wi-Fi/热点地址后分享当前图像。同网设备浏览器打开临时随机链接便可放大；无外网、云转发或目录浏览。使用未加密 HTTP，仅在可信网络开启；切换图片或退出即关。
- 原始尺寸不因免费而降低。仍受编解码标准和实际存储、内存约束。覆盖范围和证据见 [公开对标与验收](docs/benchmark-and-acceptance.md) 和 [测试记录](docs/test-report.md)。

## 构建与复测

JDK 17、Gradle 8.9、Android SDK 35、Build Tools 35.0.0、NDK 27.2.12479018、CMake 3.22.1。运行 `gradle :app:assembleDebug`。APK 为 ARM64、Android 8.0 及以上开发签名包。不同环境创建的调试证书可能不同，导致不能覆盖安装。

GitHub Actions → Build Android APK → Run workflow → 选择 vnext 分支。每次修复明确启动一次标准 Linux 构建检查，避免私有仓库自动消耗额度。工作流验证签名和 16 KB 对齐，产物保留一天。宿主上可运行 `tests/native/check.sh`、`tests/native/check-big.sh`、`tests/scanline/check.sh`，见测试记录的设备与覆盖说明。

第三方库：libtiff、libjpeg-turbo、libpng；在构建时从各自上游获取，适用各自的许可证。
