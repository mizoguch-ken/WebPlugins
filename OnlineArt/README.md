# WebPlugins OnlineArt

Online Art RS-232C/RS-485 cyclic serial link plug-in for `WebViewer` (`window.onlineArt`).
`WebViewer` 向けの Online Art RS-232C / RS-485 周期シリアルリンク通信プラグイン（JavaScript グローバル名: `window.onlineArt`）です。

---

## Overview / 概要

* **OnlineArt** (`OnlineArt.jar` in `web/plugins/`) implements the Online Art master/slave cyclic relay & register exchange protocol over RS-232C/RS-485 (`nrjavaserial 5.2.1`) and exposes **62 methods** on `window.onlineArt` via an isolated **`JsApi` facade** (host lifecycle and JavaFX `Service` methods remain hidden).
* **Two Ways to Attach a Serial Port / シリアルポート接続の 2 方式**:
  1. **Standalone Direct Open**: Open a serial port directly with `onlineArt.getPortNames()`, `onlineArt.openSerial(portName, baudRate)` (8N1) or `openSerial(portName, baudRate, dataBits, stopBits, parity)`, and `onlineArt.closeSerial()`.
  2. **Shared Handoff from [`Serial`](../Serial/README.md)**: Attach `serial.getSerialPort()` via `onlineArt.setSerialPort(serial.getSerialPort())`. DecoTofu shares `nrjavaserial` across both plug-ins using `SharedPluginLibraries` so the live `gnu.io.SerialPort` instance transfers cleanly.
* **Frame Format**: `[STX][Destination Unit][Source Unit][Data Type][Command][Data...][4-char Hex CRC][CR][LF]`

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `OnlineArt/target/OnlineArt.jar` into `<appDir>/web/plugins/OnlineArt.jar` (optionally alongside `Serial.jar` if handing off a `SerialPort`; `Gson` and `PluginApi` are provided by host `WebViewer`, and `nrjavaserial 5.2.1` + `webviewer-plugin-kit` are shaded/shared).
2. **`PopupPolicy.SHARED`**: Popup windows reuse the parent link instance without transferring close ownership.
3. On shutdown, the host calls Java `onlineArt.close()` (waits up to `3,000 ms`, frees buffers, closes attached streams and owned serial port, and clears callbacks). If handing off from `Serial`, shut down in order: `onlineArt.close()`, then `serial.close()`.

---

## Master vs Slave Setup & Usage Examples / マスタ・スレーブ設定と使用例

* **Master (`unitNumber == 1`)**: Broadcasts periodic `Synchronize` frames; configure `setUnitNumber(1)`, `setMaxUnitNumber(...)`, `setBaseTime(...)`, `setDelayTime(...)`, `setRetryNumber(...)`, and `setMaxRegisterNumber(...)` before `linkStart(...)`.
* **Slave (`unitNumber` `2..15`)**: Responds to master polling; configure matching parameters (`0` = inactive).

```javascript
window.onArtError = function (code, message) {
    console.error("OnlineArt error [" + code + "]:", message);
};

window.onArtReceiveRes = function (dest, src, dataType, command) {
    console.log("Response dest=" + dest + " src=" + src + " type=" + dataType + " cmd=0x" + command.toString(16));
};

function setup() {
    // Option A: Open serial port directly via OnlineArt
    console.log("Available ports:", JSON.parse(onlineArt.getPortNames()));
    if (!onlineArt.openSerial("COM3", 19200)) {
        console.error("Failed to open COM3:", onlineArt.lastError());
        return;
    }

    // Option B: Or hand off an opened SerialPort from Serial plug-in
    // if (serial.open("COM3", 19200, 8, 1, "NONE")) {
    //     onlineArt.setSerialPort(serial.getSerialPort());
    // }

    onlineArt.setUnitNumber(1);
    onlineArt.setMaxUnitNumber(4);
    onlineArt.setMaxRegisterNumber(64);
    onlineArt.setBaseTime(1);    // 100 ms units
    onlineArt.setDelayTime(1);   // 100 ms units
    onlineArt.setRetryNumber(2);

    onlineArt.setNotifyError("onArtError");
    onlineArt.setNotifyReceiveResponse("onArtReceiveRes");

    // Allocates 16 relay words (= 256 bits) and 16 register words
    if (onlineArt.linkStart(16, 16)) {
        onlineArt.setRelayBit(true, 0, 0);
        onlineArt.setRegister(1234, 2);
        onlineArt.setRelayAll(JSON.stringify([1, 0, 255]));
    }
    console.log("Status:", JSON.parse(onlineArt.status()));
}

function shutdownLink() {
    onlineArt.close(); // Stops link, frees buffers, closes streams/owned port
}
```

---

## Function Reference / 関数リファレンス (62 `JsApi` methods)

### 1. Diagnostics, Port Control, Link Lifecycle & Status / 診断・ポート・リンク制御

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void onlineArt.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`. / ライセンス一覧ダイアログを開きます。 |
| `String onlineArt.lastError()` | Returns most recent error string, or `null`. / 直近のエラー文字列を返します。 |
| `String onlineArt.status()` | Returns JSON status `{"linkRunning", "serialPortSet", "ownedSerialOpen", "relayCount", "registerCount", "commandBusy", "unitNumber", "connectionUnits", "lastError"}`.<br>現在のリンク・ポート状態とエラーを JSON で返します。 |
| `String onlineArt.getPortNames()` | Returns JSON array of unowned serial ports (`["COM3"]`).<br>利用可能なシリアルポート名配列を JSON で返します。 |
| `Boolean onlineArt.openSerial(String portName, int baudRate)` *(throws comm/IO)* | Opens port directly with 8N1 (`DATABITS_8`, `STOPBITS_1`, `PARITY_NONE`).<br>指定ポートを 8N1 設定で直接オープンします。 |
| `Boolean onlineArt.openSerial(String portName, int baudRate, int dataBits, int stopBits, int parity)` *(throws comm/IO)* | Opens port directly with custom framing (`dataBits`: 5..8, `stopBits` / `parity`: `SerialPort` constants).<br>フレーミングを指定してポートを直接オープンします。 |
| `Boolean onlineArt.closeSerial()` | Closes attached streams and any serial port opened directly by `OnlineArt`.<br>接続中のストリームと自前オープンポートを閉じます。 |
| `Boolean onlineArt.setSerialPort(Object serial)` *(throws `IOException`)* | Wraps a `gnu.io.SerialPort` (e.g. `serial.getSerialPort()`) streams; returns `false` if `null`.<br>`serial.getSerialPort()` から引き渡されたポートを設定します。 |
| `Boolean onlineArt.linkStart(int relayNumber, int registerNumber)` | Allocates `int[relayNumber]` / `int[registerNumber]` (16-bit words, `>= 0`) and starts the cyclic task.<br>リレー・レジスタ配列を確保して周期リンク通信を開始します。 |
| `Boolean onlineArt.linkStop()` | Stops link task (waits up to `3,000 ms`) while **keeping serial streams open**.<br>シリアルポートを開いたままリンク通信を停止します。 |
| `Boolean onlineArt.isLinkRunning()` / `isSerialPortSet()` / `isCommandBusy()` | Queries active link task, attached streams, and pending direct command state.<br>稼働状態・ストリーム設定・直接コマンド送信中の有無を返します。 |
| `Integer onlineArt.getRelayCount()` / `getRegisterCount()` | Active 16-bit word array sizes (`0` when stopped). / 確保済みリレー・レジスタワード数を返します。 |
| `void onlineArt.close()` | Stops link (`<= 3,000 ms`), closes streams/owned port, frees buffers, and clears all 6 callbacks.<br>リンク停止・ストリーム/ポートクローズ・通知解除を行います。 |

### 2. Local Memory Image Access (Requires Running Link) / ローカルイメージ読み書き

Returns `null` (getters) or `false` (setters) when stopped; bits within a 16-bit word are indexed `0..15`.

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `String getRelayAll()` / `Boolean setRelayAll(String jsonArray)` | Gets/sets decimal integer JSON array `"[0,1,255]"` (`0 < len <= relayCount`).<br>全リレーワードを 10 進整数の JSON 配列で取得・設定します。 |
| `Boolean getRelayBit(int pos, int bit)` / `Boolean setRelayBit(boolean val, int pos, int bit)` | Gets/sets `bit` (`0..15`) of relay word `pos`. / 指定ワード・ビットを読み書きします。 |
| `Integer getRelay(int pos)` / `Boolean setRelay(int val, int pos)` | Gets (`0..65535`) or sets 16-bit relay word `pos`. / リレーワードを読み書きします。 |
| `String getRegisterAll()` / `Boolean setRegisterAll(String jsonArray)` | Gets/sets decimal integer JSON array (`0 < len <= registerCount`).<br>全レジスタワードを 10 進整数の JSON 配列で取得・設定します。 |
| `Boolean getRegisterBit(int pos, int bit)` / `Boolean setRegisterBit(boolean val, int pos, int bit)` | Gets/sets `bit` (`0..15`) of register word `pos`. / レジスタビットを読み書きします。 |
| `Integer getRegister(int pos)` / `Boolean setRegister(int val, int pos)` | Gets (`0..65535`) or sets 16-bit register word `pos`. / レジスタワードを読み書きします。 |

### 3. Direct Unit Commands / ダイレクトコマンド送信

Require running link and `!isCommandBusy()`. `cmdReadRelay`/`cmdWriteRelay` use **BIT** addresses & counts; `cmdReadRegister`/`cmdWriteRegister` use **WORD** addresses & counts.

| Signature / シグネチャ | Command / 仕様 |
| :--- | :--- |
| `Boolean cmdReadRelay(dest, startAddress, receiveOffset, sendOffset, count)` | `0x01` Read Relay (bit addressing) |
| `Boolean cmdReadRegister(dest, startAddress, receiveOffset, sendOffset, count)` | `0x02` Read Register (word addressing) |
| `Boolean cmdWriteRelay(dest, startAddress, receiveOffset, sendOffset, count)` | `0x11` Write Relay (bit addressing) |
| `Boolean cmdWriteRegister(dest, startAddress, receiveOffset, sendOffset, count)` | `0x12` Write Register (word addressing) |

### 4. Link Configuration & Timing Metrics / 通信パラメータ・タイミング取得

* `int getUnitNumber()` / `setUnitNumber(int)` (`0` inactive, `1` Master, `2..15` Slave)
* `int getMaxUnitNumber()` / `setMaxUnitNumber(int)`, `int getMaxRegisterNumber()` / `setMaxRegisterNumber(int)`
* `int getBaseTime()` / `setBaseTime(int)` (`100 ms`), `int getDelayTime()` / `setDelayTime(int)` (`100 ms`), `int getRetryNumber()` / `setRetryNumber(int)`
* `int getReceiveAddressOffset()` / `setReceiveAddressOffset(int)`, `int getSendAddressOffset()` / `setSendAddressOffset(int)`
* `int getTriggerUnitNumber()` / `setTriggerUnitNumber(int)`, `int getConnectionUnits()` (connected station bitmask `1 << (unit - 1)`)
* `long getSynchronizeTime()` (**ns** `System.nanoTime()`), `long getRequestWaitTime()` (`base + delay`, `100 ms`), `long getSendWaitTime()` (`100 ms`), `long getSendDelayTime()` (`delay`, `100 ms`), `long getOneCycleTime()` (`100 ms`)

---

## Notifications / 通知コールバック

Validated via `ScriptFunction` (`null` clears; queued via `ScriptNotifier` `QUEUE_MAX = 1024`, dispatched on FX thread when `SUCCEEDED`).

| Setter / 登録メソッド | JS Callback Signature / 呼び出し引数 |
| :--- | :--- |
| `setNotifyReceiveRequest(func)` / `setNotifyReceiveResponse(func)` | `func(dest, src, dataType, command)` *(4 JS numbers)* |
| `setNotifySendRequest(func)` / `setNotifySendResponse(func)` / `setNotifySendRetry(func)` | `func(dest, src, dataType, command)` *(4 JS numbers)* |
| `setNotifyError(func)` | `func(code, message)` *(2 JS strings: `"exception_response"` or `"io"` [rate-limited on consecutive identical I/O errors])* |

* **Numeric Codes**: `dest`: `0x00` broadcast or `0x01..0x0F`; `dataType`: `1` (`Request`), `2` (`Response`), `130` (`0x82` `Exception Response`); `command`: `90` (`0x5A` Synchronize), `165` (`0xA5` Status), `1` (`ReadRelay`), `2` (`ReadRegister`), `17` (`WriteRelay`), `18` (`WriteRegister`).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, serial port hardware (`Serial.jar` optional when opening directly via `openSerial`).

```bash
mvn -B -pl OnlineArt -am package
mvn -B -pl OnlineArt -am test
```

* Deliverable: `OnlineArt/target/OnlineArt.jar`.
* **Licenses**: `onlineArt.licenses()` displays `licenses.txt`: **NRJavaSerial** (`Apache-2.0` notice / bundled LGPL-2.1 w/ RXTX exception), **Java Native Access (JNA)** & **JNA Platform**, **Apache Commons Net** (`commons-net` excluded in `pom.xml`), and **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu).
