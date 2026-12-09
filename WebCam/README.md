# WebPlugins WebCam

Camera capture, Base64/Data URL/Blob streaming, and theme-aware preview window plug-in for `WebViewer` built on **JavaCV** / **OpenCV** (`window.webcam`).
**JavaCV** / **OpenCV** を用いたカメラ撮影・Base64 / Data URL / DNN Blob 出力・Light/Dark テーマ対応プレビューウィンドウ制御プラグインです（JavaScript グローバル名: `window.webcam`）。

---

## Overview / 概要

* **WebCam** (`WebCam.jar` in `web/plugins/`) extends `ServiceSupport<Void>`, enforces `PopupPolicy.SHARED`, synchronizes preview UI language and theme (`onLanguageChanged` / `onThemeChanged`), and exposes **49 methods** on `window.webcam` via an isolated **`JsApi` facade** (host/Service internals remain hidden).
* **Native Packaging & Runtime Requirements**: `WebCam/target/WebCam.jar` shades **JavaCV** (`1.5.14`), **JavaCPP** (`1.5.14`), **OpenBLAS** (`0.3.34-1.5.14`), **OpenCV** (`4.14.0-1.5.14`), and **videoInput** (`0.200-1.5.9`) for the build platform (`${javacpp.platform}`), explicitly excluding FFmpeg and other unused camera presets. Requires JDK **`javafx.swing`** at runtime.

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Ensure the host JDK includes `javafx.swing` (included in standard DecoTofu builds) and copy `WebCam/target/WebCam.jar` into `<appDir>/web/plugins/WebCam.jar` (`Gson` and `PluginApi` are provided by host `WebViewer`).
2. Configure desired resolution (`setImageSize`), FPS (`setFrameRate`), and format (`setImageType`) **before** calling `open(...)`.
3. `stop()` only pauses frame capture while keeping the camera open; call `webcam.close()` (waits up to `3,000 ms`) to release or switch cameras. On shutdown, the host calls Java `webcam.close()`.

---

## Usage Example / 使用例

```javascript
window.onWebcamDataUrl = function (dataUrl, imageType) {
    document.getElementById("preview").src = dataUrl;
};

window.onWebcamBlob = function (blobDataJson) {
    var rawBytes = new Int8Array(JSON.parse(blobDataJson));
    console.log("DNN blob bytes:", rawBytes.length);
};

function setup() {
    var cams = JSON.parse(webcam.getWebcams()); // [{"index":0,"name":"..."}]
    webcam.setImageType("jpg");     // Default: "bmp"
    webcam.setImageSize(320, 240);  // Apply BEFORE open()
    webcam.setFrameRate(15.0);
    webcam.setNotifyResultDataUrl("onWebcamDataUrl");

    // Both "size" and "mean" are required for blob callback to fire; scalefactor defaults to 0.0
    webcam.setNotifyResultBlob("onWebcamBlob", JSON.stringify({
        scalefactor: 1.0 / 255.0,
        size: { width: 224, height: 224 },
        mean: [0, 0, 0],
        swapRB: true,
        crop: false,
        ddepth: "CV_32F"
    }));

    if (cams.length > 0 && webcam.open(cams[0].index)) {
        webcam.setFitToWindow(true);
        webcam.play();
    }
    console.log("Status:", JSON.parse(webcam.status()));
}
```

---

## Function Reference / 関数リファレンス (49 `JsApi` methods)

### 1. Diagnostics, Device Lifecycle & Snapshots / 診断・デバイス・撮影制御

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void webcam.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`. / ライセンス一覧ダイアログを開きます。 |
| `String webcam.lastError()` | Returns most recent error string, or `null`. / 直近のエラー文字列を返します。 |
| `String webcam.status()` | Returns JSON status snapshot `{"opened", "playing", "showing", "imageType", "imageColor", "imageSize", "frameRate", "lastError"}`.<br>現在のオープン・再生・ウィンドウ表示・解像度・FPS・エラーを JSON で返します。 |
| `String webcam.getWebcams()` | Enumerates cameras via Windows DirectShow `videoInput` returning JSON array `[{"index":0,"name":"..."}]`.<br>接続カメラ一覧を JSON 配列で返します。 |
| `Boolean webcam.open(int deviceNumber)` *(throws `FrameGrabber.Exception`)* | Opens `OpenCVFrameGrabber(deviceNumber)` applying `setImageSize`/`setFrameRate` (`> 0`) and starts grabbing (`false` if already open).<br>カメラを開きます（事前設定解像度・FPS 反映）。 |
| `Boolean webcam.isOpened()` / `play()` / `stop()` / `isPlaying()` | Queries open/playing state or starts/pauses capture loop (`stop()` keeps device open; frames capture while preview/callbacks/save/snapshot are active).<br>カメラ開閉状態確認・撮影ループ開始/一時停止を行います。 |
| `Boolean webcam.save(String path)` *(throws `FrameGrabber.Exception`)* | **`null` if closed**. Resolves `path` safely via `SandboxPath` (`webPath()`). Format follows extension via OpenCV `imwrite`.<br>`webPath()` 配下の指定パスへ静止画保存します（未オープン時は `null`）。 |
| `String webcam.captureBase64()` / `captureDataUrl()` *(throws `FrameGrabber.Exception`)* | Captures 1 frame (`1,000 ms` timeout while playing), applies `setImageColor`, encodes with `getImageType()`, updates `getResultImageBase64()`, and returns Base64 or `"data:<mime>;base64,"` Data URL.<br>1 フレームを撮影し Base64 / Data URL 文字列を返します。 |
| `String webcam.getResultImage()` / `getResultImageBase64()` / `getResultBlob()` | Returns latest signed-byte JSON array, Base64 string, or raw DNN blob signed-byte JSON array (`null` if none).<br>直近の画像配列・Base64・Blob 配列結果を返します。 |
| `void webcam.close()` | Stops capture (`<= 3,000 ms` wait), releases grabber & preview stage, and clears cached results.<br>撮影停止・カメラハンドルおよびプレビューウィンドウを解放します。 |

### 2. Format, Resolution, FPS, Color & Callbacks / 形式・解像度・色変換・通知

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `String getImageType()` / `Boolean setImageType(String type)` | Gets/sets `ImageIO` suffix (`"bmp"` default; `null` returns `null`, unsupported returns `false`).<br>画像エンコード形式を取得・設定します。 |
| `String getImageSize()` / `void setImageSize(int w, int h)` | Gets `{"width":w,"height":h}` JSON or sets target capture size (applied next `open()`) + preview size.<br>解像度の取得・設定を行います。 |
| `Integer getCaptureWidth()` / `getCaptureHeight()` | Actual open grabber width/height, or `null` if closed.<br>オープン中デバイスの実解像度を返します。 |
| `Boolean setFrameRate(Double fps)` / `Double getFrameRate()` | Target FPS (`>= 0.0`, `0.0` = uncapped). Applied on `open()` and playback throttle.<br>目標フレームレートを設定・取得します。 |
| `int getImageColor()` / `String getImageColorName()` / `void setImageColor(String)` / `String getSupportedImageColors()` | Gets/sets OpenCV `COLOR_*` constant (e.g. `"COLOR_BGR2GRAY"`), clears via `null`/blank/`"NONE"`, or lists all supported color names as a JSON array.<br>OpenCV 色空間変換の取得・設定および対応一覧 JSON 取得を行います。 |
| `void setNotifyResultImage(String func)` | Invokes `func(imageDataJson, imageType)` with signed byte array JSON (throttled until prior callback returns).<br>署名付きバイト配列 JSON での画像通知を設定します。 |
| `void setNotifyResultBase64(String func)` / `setNotifyResultDataUrl(String func)` | Invokes `func(base64, imageType)` or `func(dataUrl, imageType)` on FX thread when `SUCCEEDED`.<br>Base64 文字列または Data URL 形式での画像通知を設定します。 |
| `void setNotifyResultBlob(String func, String blobInfo)` | Merges `blobInfo` JSON and invokes `func(blobDataJson)`. Requires both `size` and `mean` (`1–4` elems); set `scalefactor` explicitly (`0.0` default); valid `ddepth`: `CV_8U`, `CV_8S`, `CV_16U`, `CV_16S`, `CV_32S`, `CV_32F`, `CV_64F`, `CV_16F`.<br>OpenCV DNN Blob 配列通知を設定します。 |

### 3. Preview Window Control / プレビューウィンドウ制御

* `Boolean isFitToWindow()` / `void setFitToWindow(boolean fit)`: Scales preview image smoothly to preview window size when `true`.
* The following 15 window controls require `isOpened() == true` (`false`/`null` otherwise):
  `isShowing()`, `show()`, `hide()`, `getWidth()`, `getHeight()`, `isFocused()`, `requestFocus()`, `getOpacity()`, `setOpacity(value)`, `isAlwaysOnTop()`, `setAlwaysOnTop(state)`, `getX()`, `setX(x)`, `getY()`, `setY(y)`.

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with **`javafx.swing`**, `javafx.controls`, `javafx.graphics`, `javafx.web`), Maven 3.8+, connected webcam.

```bash
mvn -B -pl WebCam -am test
# Run live capture test on camera index 0
mvn -B -pl WebCam -am test -Dwebcam.device=0
mvn -B -pl WebCam -am package
```

* Deliverable: `WebCam/target/WebCam.jar`.
* **Licenses**: `webcam.licenses()` displays `licenses.txt`: **JavaCV** (`1.5.14`), **JavaCPP** (`1.5.14`), **OpenBLAS** (`0.3.34-1.5.14`), **OpenCV** (`4.14.0-1.5.14`), **videoInput** (`0.200-1.5.9`) [Apache-2.0 / GPLv2 w/ Classpath exception], and **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu). FFmpeg, FlyCapture, libdc1394, libfreenect, librealsense, ARToolKitPlus, Leptonica, Tesseract, and `org.openjfx:*` are excluded in [pom.xml](pom.xml).
