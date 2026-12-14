# UltraView vNext 验证记录

版本：0.2.0-dev，2026-12-08。结论：核心分块与大偏移的 Linux 宿主回归通过；**不是 Android 真机性能验收或竞品完全等价宣告。**

## 测试环境与方法

Dot 云电脑，Linux x86-64。用 AndroidBitmap 测试替身调用原生 C++ 解码器，PNG/JPEG 与 Android 使用同版本的 libpng 1.6.59 / libjpeg-turbo 3.2.1，TIFF 宿主测试使用 libtiff 4.7.1。匹配独立像素参考（JPEG 用相同解码器完整解码作参考）。耗时是指定操作的单次样本，操作系统缓存不能严格清空；RSS 是宿主测试过程峰值，不包含 Android 界面、GPU、系统文件缓存。GB 和 GiB 不混用。

| 样本/动作 | 实际结果 |
| --- | --- |
| 4 种 TIFF/BigTIFF：分块或条带 | 1×、2×、4×，含边缘，逐像素通过 |
| 分块 BigTIFF 25,000 × 12,000 | 3 亿像素，右下区域逐像素通过 |
| 单大条带未压缩 TIFF | 单条带 1,100 万像素，1× 和 4× 区域回读精确 |
| 两级 Deflate BigTIFF | 用不同图案核对 SubIFD 选择，1×、2× 精确 |
| 33,024 × 32,768 BigTIFF，4,328,720,164 B | 约 10.82 亿像素；真实磁盘分配 4,328,722,432 B；末瓦片偏移 4,328,259,600 B，超过 2³² |
| 上述 BigTIFF：指定尾瓦片 | 开文件 0.024 ms；首次读取 0.298 ms、暖读 0.179 ms；尾部 RGBA FNV-1a64 为 `ba03fd85270bfed2` |
| 上述 BigTIFF：跨块边缘 | 384 × 369，0.990 ms，逐像素精确，FNV-1a64 `acd86104c36e8aa5`；本次宿主 RSS 峰值 4,204 KiB（含样本生成） |
| JPEG 基线 / 渐进 | 边缘 RGBA 与参考解码一致；渐进样本系数落盘 38,534,400 B |
| PNG 普通 / Adam7 | 原尺寸和采样层验证通过，含一像素宽的交错图 |
| PNG 100,010,000 像素 | 索引 1,363 ms（同次 JPEG/PNG 过程峰值 RSS 19,196 KiB）；磁盘金字塔 533,413,992 B；两次已核对的区域读取均低于 1 ms |
| PNG 10,000 × 108,000，4,326,977,132 B | 10.8 亿像素，索引 6,770 ms；磁盘金字塔 5,760,017,460 B；两个已核对区域不足 1 ms，宿主 RSS 峰值 2,904 KiB |
| 裁剪与缩放导出 | 宿主 PNG 回读：跨图块 RGBA 精确、透明边缘插值、超宽行分段输出、取消和越界保护 |
| 局域网模块 | Java API 35 编译；JavaScript 语法、内容安全校验、拒绝非局域网地址；未替代双设备端到端验证 |
| ARM64 APK | 云端 Gradle 构建；签名和对齐由构建流水线与交付前校验。此项不是功能验收。 |

## 复测

```bash
bash tests/native/check.sh
bash tests/native/check-big.sh
UV_SCANLINE_LARGE=1 bash tests/scanline/check.sh
TMPDIR=/path/to/physical/scratch UV_SCANLINE_LARGE=4gb bash tests/scanline/check.sh
bash tests/lan/check.sh  # Android SDK 35 + JDK + Node.js
```

大 PNG 源与解码缓存同时占用空间，使用真实磁盘，预留至少 11 GiB。两个大样本不宜并行。不会把测试图或临时缓存上传至 GitHub。

## 尚未通过最终验收的项目

- 尚无 Neo8 实机：无法给出真实文件选择器、首屏时间、PSS、掉帧、手机存储峰值及热点跨设备验证。建议以同一套输入各做 3 次冷打开和暖加载，分别观察首屏、尾部 1:1、连续缩放、裁剪、分享和停止访问。
- JPEG 压缩的 TIFF、其他未启用的可选 TIFF 编码和极端大压缩条带仍未验证或不支持。标准 TIFF 容器与 BigTIFF 64 位偏移通过，不代表所有编码组合都通过。
- 显示和 PNG 导出归一到 RGBA8，不能当作 16 位科学像素或 ICC/EXIF 无损保留。当前导出仅 PNG。PNG/JPEG 首次需建磁盘金字塔；跨进程重开会重建。
