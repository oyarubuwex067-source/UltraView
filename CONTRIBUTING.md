# Contributing / 参与开发

请用中文或英文说明复现步骤、版本、平台、文件格式和尺寸。用生成的测试图替代私人照片。每次提交聚焦一个问题，说明测试范围和已知限制。

Use JDK 17 and Node.js 20+ from the repository root.

```sh
bash tests/renderer/run.sh
bash tests/deepzoom-cache/run.sh
bash tests/deepzoom-lan/check.sh  # ANDROID_HOME with platform 35
SEAMS_FULL=1 bash tests/deepzoom-seams/run.sh  # Pillow, Playwright and Chromium
```

For desktop changes run `python3 desktop/check_formats.py build/UltraView` with Pillow on Linux on a sparse-file capable disk. For rendering changes include a fractional zoom and landscape fullscreen regression. Preserve original resolution. See [pixel tests](tests/deepzoom-seams/README.md).

Submit only work you can contribute under Apache-2.0. Document third-party sources and retain their notices. Report sensitive issues [privately](SECURITY.md).
