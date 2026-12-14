# UltraView Renderer · Android 9+

实验性 Android 视图，显示已经切好的 PNG Deep Zoom 图块。查看器应用负责解码原图、生成金字塔、管理缓存和导出。模块内置 OpenSeadragon，无需下载脚本或加载原生解码库。当前没有发布 Maven 包。

The experimental Android view renders local PNG Deep Zoom pyramids. It bundles OpenSeadragon and requires a working Android System WebView. The host supplies the tiles. Raw image decoding, persistent caching and export live in the app.

## 接入 / Integration

Use JDK 17, Gradle 8.9 and Android SDK 35. Build with `gradle :renderer:assembleRelease`. In this checkout use `implementation project(':renderer')`. For another app, copy the resulting `renderer-release.aar` into its libs folder and use `implementation files('libs/renderer-release.aar')`.

在主线程创建视图。示例中的 container 是 Activity 内的 FrameLayout，目录由应用管理，包含 image.dzi 和 image_files/{level}/{column}_{row}.png。图块应使用 1 像素重叠，描述文件须与实际图块一致。

```java
import com.zz.ultraview.renderer.DziSource;
import com.zz.ultraview.renderer.DziView;

// In an Activity, keep view as a field and call view.close() in onDestroy().
view = new DziView(this, () -> {
    // The dead view has been removed. Offer a retry with a new DziView.
    android.widget.Toast.makeText(this, "Reopen image", android.widget.Toast.LENGTH_SHORT).show();
});
container.addView(view, -1, -1);
view.show(DziSource.directory(new java.io.File(getFilesDir(), "pyramid")));
```

After opening, use fit(), actualSize() and rotate(). Pass null to show() to clear the image. Only use app-owned, trusted directories without symlinks. Leave the WebView client and settings in place. The host must not load arbitrary pages into this view.

需要按需解码时可继承 DziSource，参考应用的 DeepZoomView.RegionSource。descriptor 和 tile 可能并发执行，每次须返回独立流。切换图像时检查取消信号，onDetach 在主线程调用，耗时的释放操作须移到后台并等待正在进行的读取结束。已释放的源不可复用。

## 验证 / Checks

- `bash tests/renderer/run.sh` checks routing, cancellation, JS syntax and the vendored script hash.
- `SEAMS_FULL=1 bash tests/deepzoom-seams/run.sh` needs Pillow, Playwright and Chromium. See [screenshot cases](../tests/deepzoom-seams/README.md).
- [OpenSeadragon license](src/main/assets/deepzoom/vendor/LICENSE-OpenSeadragon.txt) and [upstream version](src/main/assets/deepzoom/vendor/UPSTREAM.txt).

项目自有代码采用 [Apache-2.0](../LICENSE)。正式发布前仍需验证 AAR、APK 和真机交互。
