# WebPlugins Serial

RS-232C / virtual COM port plug-in for `WebViewer` built on **nrjavaserial** (`5.2.1`), exposing `window.serial` to JavaScript.
**nrjavaserial**（`5.2.1`）上に構築された `WebViewer` 向けシリアルポート通信プラグインです（JavaScript グローバル名: `window.serial`）。

---

## Overview / 概要

* **Serial** (`Serial.jar` in `web/plugins/`) bundles native serial libraries via `nrjavaserial` and exposes **51 methods** on `window.serial` through an isolated **`JsApi` facade** (host lifecycle methods remain private).
* Also supports handing off the active `gnu.io.SerialPort` handle (`serial.getSerialPort()`) cleanly to [`OnlineArt`](../OnlineArt/README.md) (`DecoTofu` shares `nrjavaserial` classes across plug-ins via `SharedPluginLibraries`).

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `Serial/target/Serial.jar` into `<appDir>/web/plugins/Serial.jar` (`nrjavaserial 5.2.1` and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent port instance without transferring close ownership.
3. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.serial` and calls `setup()`. On window close, the host calls Java `serial.close()` to flush/close streams, clear callbacks, lower DTR/RTS, and release the native port.

---

## Quick Start / 使用例

```javascript
window.onSerialData = function () {
    var line;
    while ((line = serial.readLine()) !== null) {
        console.log("RX line:", line);
    }
};

window.onSerialCTS = function (state) {
    console.log("CTS changed:", state);
};

function setup() {
    try {
        console.log("Ports:", JSON.parse(serial.getPortDetails()));
        serial.setCharset("UTF-8");
        serial.setNewLineCharacter("\r\n");
        serial.setNotifyDataAvailable("onSerialData");
        serial.setNotifyCTS("onSerialCTS");

        if (serial.open("COM3", 9600, 8, 1, "NONE")) {
            serial.writeLine("PING");
            serial.writeHex("01 03 00 00 00 02");
        }
        console.log("Status:", JSON.parse(serial.status()));
    } catch (e) {
        console.error("Serial failed:", e, serial.lastError());
    }
}
```

---

## Function Reference / 関数リファレンス (51 `JsApi` methods)

### 1. Diagnostics, Port Discovery, Open, Close & Handoff / 診断・検索・開閉・引き渡し

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void serial.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`. / ライセンス一覧ダイアログを開きます。 |
| `String serial.lastError()` | Returns most recent error message, or `null`. / 直近のエラーメッセージを返します。 |
| `String serial.status()` | Returns JSON status snapshot `{"opened", "portName", "baudRate", "charset", "newLine", "available", "lastError"}`.<br>現在の接続・設定・受信バッファ件数・エラーを JSON で返します。 |
| `String serial.getPortNames()` | Returns JSON array of currently **unowned** port names (`["COM3","COM4"]`).<br>他プロセスに占有されていないシリアルポート名配列を JSON で返します。 |
| `String serial.getPortDetails()` | Returns JSON array of all ports `[{"name", "isCurrentlyOwned", "owner"}]`.<br>専有状態・所有者名を含む全シリアルポート詳細を JSON 配列で返します。 |
| `Boolean serial.open(String name, int baud, int databits, double stopbits, String parity)` *(throws comm/IO exceptions)* | Opens `name` (`databits` in `{5,6,7,8}`, `stopbits` in `{1, 1.5, 2}`, case-insensitive `parity` in `{"NONE","ODD","EVEN","MARK","SPACE"}`). Resets flow control to `NONE` and creates a `65,536`-byte receive queue. Throws on missing/in-use port (use `try/catch`).<br>指定設定でポートを開きます（`try/catch` 推奨）。 |
| `Boolean serial.isOpen()` / `Boolean isOwned()` | Returns open/owned state flags. / オープン状態および所有状態を返します。 |
| `SerialPort serial.getSerialPort()` | Disables `Serial` notifications/listeners/streams, clears buffer, and returns `gnu.io.SerialPort` for handoff to `OnlineArt` (`null` if closed). Call `serial.close()` when finished.<br>`OnlineArt` 等へポートを引き渡します（終了時は `serial.close()` 必須）。 |
| `void serial.close()` | Clears queue & all 10 notifiers, closes streams, sets DTR/RTS `false`, removes event listener, and closes native port.<br>ストリーム・通知・ネイティブポートを解放します。 |

### 2. Encoding, Delimiter & Data Read/Write / 文字コード・改行・データ送受信

Receive queue holds up to **`65,536` bytes** (excess incoming bytes dropped). `read*` methods return **`null`** when closed.

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `Boolean setCharset(String charsetName)` / `String getCharset()` | Gets/sets charset (`"UTF-8"` default; invalid/null returns `false`).<br>文字列・行送受信用文字コードを取得・設定します。 |
| `Boolean setNewLineCharacter(String nl)` / `String getNewLineCharacter()` | Gets/sets delimiter (`"\n"` default; rejects `null`/`""`).<br>`readLine`/`writeLine` の改行区切り文字を取得・設定します。 |
| `void serial.clear()` / `Integer available()` | Discards receive queue or returns buffered byte count (`0..65536`, `null` if closed).<br>受信キューをクリア・未読バイト数を返します。 |
| `Integer serial.read()` | Polls 1 unsigned byte (`0..255`), or **`null` when empty or closed**.<br>1 バイト（`0..255`）を読み取ります（空または未接続時 `null`）。 |
| `String serial.readBytes(Integer maxBytes)` / `Boolean writeBytes(String jsonArray)` *(throws `IOException`)* | Reads up to `maxBytes` (`null` = all, `<= 0` = `"[]"`) as unsigned byte JSON array `"[10,128]"`; writes/flushes byte JSON array (`0..255`).<br>0〜255 整数の JSON 配列でバイナリ送受信します。 |
| `String serial.readHex(Integer maxBytes)` / `Boolean writeHex(String hex)` *(throws `IOException`)* | Reads uppercase hex string (`"0A80FF"`); strips whitespace & writes even-length hex bytes.<br>大文字 16 進文字列でバイナリ送受信します。 |
| `String serial.readString(Integer maxBytes)` / `Boolean write(String text)` *(throws `IOException`)* | Reads/writes charset-encoded text strings.<br>設定文字コードでテキストを送受信します。 |
| `String serial.readLine()` / `Boolean writeLine(String text)` *(throws `IOException`)* | Scans buffer for `newLineCharacter` and returns decoded line **without delimiter** (`null` until complete or closed); `writeLine` appends `newLineCharacter`.<br>改行区切りまでの 1 行読込（区切り除去）と改行付き送信を行います。 |

### 3. Live Line Settings, Flow Control & Modem Signals / 回線設定・制御線

Getters return `null` when closed; setters / `sendBreak` no-op when closed.

* `String getName()`, `Integer getBaudRate()`, `Integer getDataBits()`, `Double getStopBits()`, `String getParity()`
* `void setFlowControlMode(boolean rtsctsIn, boolean rtsctsOut, boolean xonxoffIn, boolean xonxoffOut)` / `String getFlowControlMode()` (`{"NONE","RTSCTS_IN","RTSCTS_OUT","XONXOFF_IN","XONXOFF_OUT"}`)
* `Boolean isDTR()`, `void setDTR(boolean)`, `Boolean isRTS()`, `void setRTS(boolean)`
* `Boolean isCTS()`, `Boolean isDSR()`, `Boolean isCD()`, `Boolean isRI()`, `void sendBreak(int duration)`

---

## Notifications / 通知コールバック (10 Setters)

Validated via `ScriptFunction` (`null` clears; queued via `ScriptNotifier` `QUEUE_MAX = 1024`, dispatched on FX thread once `SUCCEEDED`). Setting any of the 9 non-DataAvailable setters also updates hardware event masks when open.

| Setter Method / 登録メソッド | JS Callback Arguments / 呼び出し引数 |
| :--- | :--- |
| `setNotifyDataAvailable(func)` / `setNotifyOutputEmpty(func)` | `func()` *(0 args)* |
| `setNotifyBreakInterrupt(func)` / `setNotifyFramingError(func)` / `setNotifyOverrunError(func)` / `setNotifyParityError(func)` | `func()` *(0 args)* |
| `setNotifyCarrierDetect(func)` / `setNotifyCTS(func)` / `setNotifyDSR(func)` / `setNotifyRingIndicator(func)` | `func(state)` *(JS boolean)* |

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, available serial port.

```bash
mvn -B -pl Serial -am package
mvn -B -pl Serial -am test
```

* Deliverable: `Serial/target/Serial.jar`.
* **Licenses**: `serial.licenses()` displays `licenses.txt`: **nrjavaserial** (`5.2.1`, **LGPL-2.1 with RXTX linking exception**, shaded), **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu), and notice for **Apache Commons Net** (`commons-net` excluded in `Serial/pom.xml`).
