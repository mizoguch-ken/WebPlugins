# WebPlugins CapAiClient2

CAP-AI Link Box III TCP client plug-in #2 for `WebViewer` (`window.capaiclient2`).
`WebViewer` 向け CAP-AI Link Box III TCP クライアントプラグイン 2 号機（JavaScript グローバル名: `window.capaiclient2`）です。

---

## Overview / 概要

* **CapAiClient2** communicates with a second Sekisui Jushi CAP-AI Link Box III controller over TCP/IP, exposing **40 methods** on `window.capaiclient2` via a dedicated **`JsApi` facade** (`CapAiClient2.jar` placed in `web/plugins/`).
* Pair with [CapAiClient](../CapAiClient/README.md) (`capaiclient`) and [CapAiClient3](../CapAiClient3/README.md) (`capaiclient3`) to drive up to three Link Box units simultaneously from one page. All three share [`CapAiCommon`](../CapAiCommon/README.md).
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `CapAiClient2/target/CapAiClient2.jar` into `<appDir>/web/plugins/CapAiClient2.jar` (`capai-common` and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent instance without transferring close ownership.
3. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.capaiclient2` and calls `setup()`. On close, the host calls Java `close()` cleanly.

---

## Quick Start / 使用例

```javascript
window.onClient2Start = function () {
    console.log("LinkBox #2 started on port", capaiclient2.getConnectionPort());
};

window.onClient2Response = function (command, response, jsonStr) {
    var info = JSON.parse(jsonStr); // null fields are omitted
    console.log("CMD2:", command, "RAW:", response, "ERR:", info.errorCode, info);
};

window.onClient2Error = function (errorCode, message) {
    console.error("LinkBox #2 error 0x" + errorCode.toString(16) + ":", message);
};

function setup() {
    capaiclient2.setNotifyClientStart("onClient2Start");
    capaiclient2.setNotifyClientResponse("onClient2Response");
    capaiclient2.setNotifyClientError("onClient2Error");

    capaiclient2.setLinkBoxClientConfig("192.168.0.30", 3000);
    if (capaiclient2.openLinkBoxClient()) {
        capaiclient2.initAK();
        capaiclient2.startDev(JSON.stringify([1, 2]));
        capaiclient2.setL1(
            1,
            "DOWN", "GREEN", "LIGHT", "OFF",
            "NONE", "OFF", "OFF", "OFF",
            JSON.stringify([{ unit: 1, view: "00100" }])
        );
    }
    console.log("Status:", JSON.parse(capaiclient2.status()));
}

function disconnectLinkBox2() {
    capaiclient2.closeLinkBoxClient();
}
```

---

## Function Reference / 関数リファレンス (40 `JsApi` methods)

### 1. Diagnostics, Connection, State & Port Administration / 診断・接続・ポート管理

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void capaiclient2.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`.<br>ライセンス一覧ダイアログを開きます。 |
| `String capaiclient2.lastError()` | Returns most recent logged error message, or `null` if none.<br>直近のエラーメッセージ（なければ `null`）を返します。 |
| `String capaiclient2.status()` | Returns JSON status snapshot `{"running", "localAddress", "serverAddress", "connectionPort", "timeout", "lastError"}`.<br>現在の接続・設定状態とエラーを JSON で返します。 |
| `Boolean capaiclient2.isLinkBoxClientRunning()` | Returns `true` or `false` (**never `null`**). / 接続中かどうか（常に真偽値）を返します。 |
| `Boolean capaiclient2.setLinkBoxClientConfig(String address, int timeout)` | Sets target Link Box IP/host (`null` defaults to `"192.168.10.51"`) and socket read timeout in ms (`0` = infinite, initially `0`). **Returns `null` if already running**, `true` on success, `false` on `UnknownHostException`.<br>IP（`null` 時 `"192.168.10.51"`）とタイムアウト（ms）を設定します（接続中は `null`）。 |
| `String capaiclient2.getServerAddress()` | Returns resolved server IP string, or `null` if unset. / 設定済み IP アドレスを返します。 |
| `Integer capaiclient2.getTimeout()` | Returns configured socket timeout in ms (initial `0`). / タイムアウト（ms）を返します。 |
| `Integer capaiclient2.getConnectionPort()` | Returns negotiated work-order TCP port (initial `0`). / 作業指示ポート番号を返します。 |
| `Boolean capaiclient2.openLinkBoxClient()` | Handshakes port `50001` (30 s connect timeout, 1,000 ms sleep), connects work-order port, and **sleeps `3,000 ms`** for eco-mode. **Returns `null` if already running**.<br>ポート `50001` 交渉後に作業指示ポートへ接続します（約 4 秒以上ブロッキング）。 |
| `Boolean capaiclient2.closeLinkBoxClient()` | Sends `"Disconnect\r"`, closes TCP resources, fires stop callback (`null` if not running).<br>切断してソケットを閉じます（未接続時は `null`）。 |
| `void capaiclient2.close()` | Stops the TCP client if running and clears all notification callbacks.<br>稼働中クライアントの停止と全コールバック解除を行います。 |
| `String capaiclient2.getLocalAddress()` | Returns JSON array of **uppercase hex-encoded byte strings** for local NICs, or `null` on `SocketException`.<br>ローカル NIC IP アドレス一覧を大文字 16 進文字列配列で返します。 |
| `Boolean capaiclient2.portClose()` / `portClose(int port)` | **Works even while stopped.** Sends `"PortClose\r"` or `"PortClose" + port + "\r"` (`port > 50000`) to port `50099`.<br>未接続時でもポート `50099` 経由でポート初期化を行います。 |
| `Boolean capaiclient2.getPortInfo(int port)` | **Works even while stopped.** Queries port `50099` with `"GetPortInfo" + port + "\r"`.<br>指定ポートの接続状態情報を照会します。 |

### 2. Link Box Commands (Require Running Client — Return `null` When Stopped) / 制御コマンド（未接続時は `null`）

| Signature / シグネチャ | Wire Command & Behavior / 送信電文と仕様 |
| :--- | :--- |
| `Boolean capaiclient2.initAK()` | `"InitAK\r"` (`100 + timeout` ms timeout, sleeps `100 ms`). / 接続機器を初期化します。 |
| `Boolean capaiclient2.mnt()` / `mnt(int ch)` | `"Mnt\r"` (or `"Mnt" + ch + "\r"` when `ch > 0`). / メンテナンスモード実行。 |
| `Boolean capaiclient2.addrAK(int unit)` | `"AddrAK%04d\r"`. / 機器アドレス設定。 |
| `Boolean capaiclient2.setAutoATT()` / `clearAutoATT()` | `"SetAutoATT\r"` / `"ClearAutoATT\r"`. / 自動応答モード開始・解除。 |
| `Boolean capaiclient2.setL1(int accNum, String normalDirection, String normalLed, String normalSeg, String normalBuz, String answerDirection, String answerLed, String answerSeg, String answerBuz, String jsonElement)` | `"SetL1%02d..."` work instruction using exact-case enums and unit/view JSON array. Returns `false` on invalid/missing JSON.<br>作業指示（`SetL1`）を送信します。 |
| `Boolean capaiclient2.getAK()` | `"GetAK\r"`. **Quirk**: returns `true` **only when `errorCode == 0x80`** (`ERROR_AUTO_MODE_OPERATION`).<br>通信状態照会（仕様上 `0x80` 受信時のみ `true`）。 |
| `Boolean capaiclient2.startDev(String jsonElement)` | `null` → `"StartDev\r"`, else JSON int array `"[1,2]"` (`1000 * count + timeout` ms). / 機器情報登録。 |
| `Boolean capaiclient2.demoAK(int unit, String view)` | `"DemoAK%04d%5s\r"`. / 指定ユニットにデモ表示。 |
| `Boolean capaiclient2.clearAK(String jsonElement)` | Non-null JSON int array `"[1,2]"` → `"ClearAK%04d...\r"`. / 表示消灯・完了。 |
| `Boolean capaiclient2.lock(unit)` / `unLock(unit)` / `getLock(unit)` / `clearLock(unit)` | `"Lock%04d\r"`, `"UnLock%04d\r"`, `"GetLock%04d\r"`, `"ClearLock%04d\r"`. / ロック操作。 |
| `Boolean capaiclient2.getErrorCode()` / `clearErrorCode()` | `"GetErrCode\r"` / `"ClearErrCode\r"`. / エラー履歴取得・消去。 |
| `Boolean capaiclient2.setIPAddr(String address, String mask, String gateway)` | IPv4 config (`false` + `0x100` if `null`/IPv6). / Link Box の IPv4 設定。 |
| `Boolean capaiclient2.setHostAddr(String jsonElement)` | Non-null JSON IPv4 string array (`'["192.168.10.10"]'`). / ホスト PC IP 登録。 |
| `Boolean capaiclient2.reboot()` | `"Reboot\r"` then `"RebootR5F70855\r"` and **sleeps `5,000 ms`**. / 再起動（5 秒待機）。 |

---

## `setL1` Enum Values & JSON Schemas / パラメータ・JSON 形式

| Parameter(s) | Allowed Exact Strings / 指定可能文字列 | Default Fallback |
| :--- | :--- | :--- |
| `normalDirection`, `answerDirection` | `"DOWN"`, `"UP"`, `"NO_CHANGE"`, `"NONE"` | `"NONE"` |
| `normalLed`, `answerLed` | `"RED"`, `"GREEN"`, `"BLUE"`, `"YELLOW"`, `"CYAN"`, `"MAGENTA"`, `"WHITE"`, `"*_BLINK"` *(all 7 colors)*, `"*_FAST_BLINK"` *(all 7 colors)*, `"NO_CHANGE"`, `"OFF"` | `"OFF"` |
| `normalSeg`, `answerSeg`, `normalBuz`, `answerBuz` | `"LIGHT"`, `"BLINK"`, `"FAST_BLINK"`, `"NO_CHANGE"`, `"OFF"` | `"OFF"` |

* **`setL1(..., jsonElement)`**: `'[{"unit":1,"view":"00100"},{"unit":2,"view":"  OK "}]'`
* **`startDev(jsonElement)`**: `null` or `"[1, 2]"`
* **`clearAK(jsonElement)`**: `"[1, 2]"` (`null` rejected)
* **`setHostAddr(jsonElement)`**: `'["192.168.10.10"]'`

---

## Notifications, Error Codes & Threading / 通知・エラーコード・注意点

| Setter / 登録メソッド | JS Callback Arguments / 呼び出し引数 |
| :--- | :--- |
| `setNotifyClientStart(func)` / `setNotifyClientStop(func)` | `func()` *(0 args)* |
| `setNotifyClientRequest(func)` | `func(command, request)` *(2 strings; `Connect` passes `""`)* |
| `setNotifyClientResponse(func)` | `func(command, response, json)` *(3 strings; `errorCode`, `ipAddress`, `unitNumber`, `portNumber`, `ipAddress1`, `status`)* |
| `setNotifyClientError(func)` | `func(errorCode, message)` *(`int`, `String`)* |

* **Error Codes**: Client-side `0x100`–`0x105` (`256`–`261`); protocol `0x00`..`0xFB` (`0x80` = auto-mode operation). See [`CapAiClient`](../CapAiClient/README.md) for full breakdown.
* **Threading & Ports**: TCP commands execute **synchronously** on the FX thread (`timeout` defaults to `0` = infinite read wait); configure a positive timeout via `setLinkBoxClientConfig`. Uses TCP ports `50001`, `50099`, and `50011`–`50014`.

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, reachable Link Box controller.

```bash
mvn -B -pl CapAiClient2 -am package
mvn -B -pl CapAiClient2 -am test
```

* Deliverable: `CapAiClient2/target/CapAiClient2.jar`.
* **Licenses**: `capaiclient2.licenses()` displays `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu). `capai-common` and `webviewer-plugin-kit` are shaded into `CapAiClient2.jar`.
