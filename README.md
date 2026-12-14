# UltraView

[English](README.en.md) · [桌面演示](docs/media/demo.mp4) · [参与开发](CONTRIBUTING.md)

离线浏览超大 JPEG、PNG、TIFF 和 BigTIFF。把图像拆成不同清晰度的小块，放大时优先读取眼前的区域。首次转换需要时间和额外磁盘空间，重开时可复用缓存。

![Linux 桌面版显示生成的分形测试图](docs/media/desktop.jpg)

演示由 Linux 离屏窗口截图串联，展示适应、原大、放大和旋转。播放速度不代表加载速度。

| 平台 | 预览版 | 使用方式 |
| --- | --- | --- |
| Android 9+ ARM64 | 0.4.0 | 点文件夹打开，双指缩放，可裁剪、导出和恢复位置 |
| Windows / Linux x64 | 0.1.0 | 拖入图片，滚轮缩放，按 R 旋转、F11 全屏 |

Android 局域网共享默认关闭。链接没有加密，拿到链接的人可以查看整张图，用完请主动停止。桌面版暂不支持共享、导出或断点续传。显示和编辑导出按每通道 8 位处理，科研分析请保留原文件。

## 从源码运行

- Android 需要 JDK 17、Gradle 8.9、SDK 35 和 NDK 27.2.12479018。先按[构建步骤](docs/third-party-deepzoom.md)生成原生库，再运行 `gradle :app:assembleDebug`。[渲染模块](renderer/README.md)可单独集成。
- 桌面版需要 CMake 3.21+、C++17、Qt 6.5+。执行 `cmake -S desktop -B build` 和 `cmake --build build --config Release`，按[桌面说明](desktop/README.md)部署 libvips 和 Qt 插件。

[性能对照](docs/performance-04.md)记录的是主机测试。更早的版本报告只描述当时的实现。大文件测试覆盖超过 4 GiB 的像素偏移，实际容量取决于格式、内存和磁盘。

自有代码采用 [Apache-2.0](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md) · [安全反馈](SECURITY.md) · [发布检查](docs/release.md)
