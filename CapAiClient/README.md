# WebPlugins CapAiClient

CAP-AI Link Box III TCP client plug-in for `WebViewer` (`window.capaiclient`), supporting raw binary & MS932 framing and multiple concurrent controller connections.
`WebViewer` 向け CAP-AI Link Box III TCP クライアントプラグイン（JavaScript グローバル名: `window.capaiclient`、バイナリ・MS932 対応・複数台同時接続対応）です。

---

## Overview / 概要

* **CapAiClient** exposes **104 methods** on `window.capaiclient` via an isolated **`JsApi` facade** and **98 methods** on each named child handle (`InstanceJsApi`) created via `capaiclient.create(id)` / `capaiclient.create()` (`CapAiClient.jar` placed in `web/plugins/`).
* **CapAiClient** は積水樹脂製 CAP-AI Link Box III と TCP/IP 通信を行うプラグインです。専用の **`JsApi` ファサード** を通じて `window.capaiclient` に **104 メソッド**を公開し、`capaiclient.create(id)` / `capaiclient.create()` で生成した個別クライアントハンドル（`InstanceJsApi`・**98 メソッド**）により任意台数の Link Box を同時に制御できます。
* **Migration from `CapAiClient2` / `CapAiClient3` / 旧 `CapAiClient2`・`CapAiClient3` からの移行**: Replace `capaiclient2` / `capaiclient3` with `var client2 = capaiclient.create("box2");` and `var client3 = capaiclient.create("box3");` (and remove old `CapAiClient2.jar` / `CapAiClient3.jar` files from `web/plugins/`).
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `CapAiClient/target/CapAiClient.jar` into `<appDir>/web/plugins/CapAiClient.jar` (`capai-common` and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent plug-in and child instances without transferring close ownership.
3. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.capaiclient` (if undefined) and invokes global `setup()` if defined. On window close, the host calls Java `close()`, closing both the default instance and all named child instances (`closeAll()`).

---

## Quick Start / 使用例

### Basic Connection & Work Order / 基本接続・作業指示

```javascript
window.onClientStart = function () {
    console.log("LinkBox connected on port", capaiclient.getConnectionPort());
};

window.onClientStop = function () {
    console.log("LinkBox disconnected");
};

window.onClientResponse = function (command, response, jsonStr) {
    var info = JSON.parse(jsonStr); // optional null fields are omitted
    console.log("CMD:", command, "RAW:", response, "DATA:", info);
};

window.onClientError = function (errorCode, message) {
    console.error("LinkBox error 0x" + errorCode.toString(16) + ":", message);
};

function setup() {
    capaiclient.setNotifyClientStart("onClientStart");
    capaiclient.setNotifyClientStop("onClientStop");
    capaiclient.setNotifyClientResponse("onClientResponse");
    capaiclient.setNotifyClientError("onClientError");

    capaiclient.setLinkBoxClientConfig("192.168.10.51", 3000);
    if (capaiclient.openLinkBoxClient()) {
        capaiclient.initAK();
        capaiclient.setAutoATT();
        capaiclient.lightAK(1, JSON.stringify([{ unit: 1001, view: "00123" }]));
    }
    console.log("Status:", JSON.parse(capaiclient.status()));
}
```

### Multi-Instance Usage / 複数台同時接続の使用例

```javascript
window.onBox2Response = function (command, response, jsonStr) {
    console.log("Box2:", command, JSON.parse(jsonStr));
};

function setupMultipleBoxes() {
    var box1 = capaiclient.create("box1");
    var box2 = capaiclient.create("box2");

    box1.setLinkBoxClientConfig("192.168.10.51", 3000);
    box2.setLinkBoxClientConfig("192.168.10.52", 3000);
    box2.setNotifyClientResponse("onBox2Response");

    if (box1.openLinkBoxClient()) {
        box1.initAK();
    }
    if (box2.openLinkBoxClient()) {
        box2.initAK();
    }
    console.log("Active clients:", JSON.parse(capaiclient.list())); // ["box1","box2"]
}

function teardownMultipleBoxes() {
    capaiclient.remove("box1"); // Closes and removes box1 only
    capaiclient.closeAll();     // Closes all child clients and default capaiclient
}
```

### Error & Disconnect Recovery / エラー・切断からの復旧例

```javascript
function sendWithRecovery(accNo, itemsJson) {
    if (!capaiclient.isLinkBoxClientRunning()) {
        // Reconnect without resetting ports first; pass true to send PortClose before connecting
        if (!capaiclient.reconnect(false) && !capaiclient.reconnect(true)) {
            console.error("Reconnect failed:", capaiclient.lastError());
            return false;
        }
    }
    var ok = capaiclient.lightAK(accNo, itemsJson);
    if (!ok) {
        console.warn("Command failed:", capaiclient.lastError(), "lastResponse:", capaiclient.lastResponse());
        // If port exhaustion or stale session occurs, reset ports and reconnect once
        if (capaiclient.reconnect(true)) {
            return capaiclient.lightAK(accNo, itemsJson);
        }
    }
    return ok;
}
```

---

## Function Reference / 関数リファレンス (104 `JsApi` / 98 `InstanceJsApi`)

> All Link Box III command methods return **`null`** when the client is disconnected (except `portClose` / `getPortInfo`, which communicate over the admin port `50099` while stopped).
> ポート管理コマンド（`portClose` / `getPortInfo`）を除く各 Link Box III コマンドは、未接続時に **`null`** を返します。

### 0. Multi-Instance Management (`capaiclient` root only) / 複数インスタンス管理（ルートのみ）

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `InstanceJsApi create()` | Creates a child client with an auto-generated ID (`"client-1"`, ...; max `64` instances, `null` on limit).<br>自動採番 ID で新規子クライアントを生成します（上限 64 台、超過時は `null`）。 |
| `InstanceJsApi create(String id)` | Gets or creates a child client by normalized ID (1..128 chars, trimmed, no control chars; `null` if invalid or limit reached). Idempotent.<br>指定 ID の子クライアントを取得または新規生成します（同一 ID は既存ハンドルを返します）。 |
| `InstanceJsApi get(String id)` | Looks up an active child handle by ID, or returns `null`.<br>指定 ID の稼働中子ハンドルを返します（未登録時は `null`）。 |
| `Boolean has(String id)` | Returns `true` if `id` is currently registered.<br>指定 ID が登録済みかどうかを返します。 |
| `String list()` | Returns registered child IDs as a JSON array string (e.g. `'["box1","box2"]'`).<br>登録済み子 ID 一覧を JSON 配列文字列で返します。 |
| `Boolean remove(String id)` | Closes and unregisters the child client for `id`. Returns `true` if removed.<br>指定 ID の子クライアントを閉じて削除します。 |
| `void closeAll()` | Closes all child clients and the default `capaiclient` instance.<br>全子クライアントと既定インスタンスを閉じます。 |
| `String <handle>.id()` | Available on child handles (`InstanceJsApi`) only; returns the normalized instance ID.<br>子ハンドル専用。自身のインスタンス ID を返します。 |

```javascript
var lineA = capaiclient.create("lineA");
console.log(lineA.id());                     // "lineA"
console.log(capaiclient.has("lineA"));       // true
console.log(capaiclient.get("lineA") === lineA); // true
console.log(JSON.parse(capaiclient.list())); // ["lineA"]
capaiclient.remove("lineA");
```

---

### 1. Diagnostics, Config, Timings, Ports & Session / 診断・設定・接続・ポート管理

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `void licenses()` | Opens a localized non-modal dialog displaying `licenses.txt`.<br>サードパーティライセンス一覧ダイアログを表示します。 |
| `String lastError()` | Returns the most recent error message, or `null` if none. Captured even when no JS error callback is registered.<br>直近のエラーメッセージ（なければ `null`）を返します。通知コールバック未登録時でも記録されます。 |
| `String lastResponse()` | Returns the most recently parsed response as a JSON string, or `null` if no response has been received yet.<br>直近に受信・解析したレスポンスを JSON 文字列で返します。 |
| `String status()` | Returns JSON snapshot `{"running", "localAddress", "serverAddress", "connectionPort", "connectPort", "adminPort", "timeout", "lastError"}` (plus `"instances"` on root, `"id"` on child handles).<br>接続状態・設定・最新エラーを JSON 文字列で返します。 |
| `Boolean isLinkBoxClientRunning()` | Returns `true` if connected to a work-order port, otherwise `false` (never `null`).<br>作業指示ポートに接続中かどうかを返します。 |
| `Boolean setLinkBoxClientConfig(String address, int timeout)` | Sets target IP/hostname (`null` defaults to `"192.168.10.51"`) and socket read timeout in ms (`0` = infinite, negative returns `false`). Returns `null` if already running, `false` on DNS error.<br>接続先 IP（`null` 時は `"192.168.10.51"`）と受信タイムアウト（ms）を設定します（接続中は `null`）。 |
| `Boolean setLinkBoxClientTimings(int connectCloseDelayMs, int ecoModeWaitMs)` | Sets wait times after `Connect` close (default `1000` ms) and after opening the work-order socket for eco-mode wake (default `3000` ms). Returns `null` if running, `false` if negative.<br>`Connect` 切断後待機時間と省電力復帰待機時間（ms）を設定します（接続中は `null`）。 |
| `Boolean setLinkBoxClientPorts(int connectPort, int adminPort)` | Overrides handshake port (default `50001`) and port-admin port (default `50099`). Range `1..65535`. Returns `null` if running, `false` if out of range.<br>接続交渉ポートと管理ポート番号を変更します（範囲 `1..65535`、接続中は `null`）。 |
| `Boolean openLinkBoxClient()` | Runs the handshake on `connectPort`, opens the assigned work-order port with `TCP_NODELAY` & `SO_KEEPALIVE`, waits `ecoModeWaitMs`, and fires `ClientStart`. Returns `null` if already running.<br>接続交渉後に作業指示ポートへ接続して開始通知を発行します（既接続時は `null`）。 |
| `Boolean closeLinkBoxClient()` | Sends `Disconnect`, closes socket resources, resets `connectionPort` to `0`, fires `ClientStop`, and returns `true` (`null` if not running).<br>`Disconnect` を送信して切断し停止通知を発行します（未接続時は `null`）。 |
| `Boolean reconnect()` | Equivalent to `reconnect(false)`. Stops any active session and calls `openLinkBoxClient()`.<br>既存セッションを閉じて再接続します（`PortClose` は実行しません）。 |
| `Boolean reconnect(boolean resetPorts)` | Stops any active session, optionally sends `portClose()` when `resetPorts` is `true`, and calls `openLinkBoxClient()`. Returns `false` if `portClose()` or reconnect fails.<br>必要に応じて `portClose()` で全ポートを解放してから再接続します。 |
| `void close()` | Closes only this instance (default or child) and removes its listener without affecting other child instances (`closeAll()` closes everything).<br>このインスタンス自身を停止・解放します（他の子インスタンスには影響しません）。 |
| `String getLocalAddress()` | Returns local NIC addresses as a JSON array of uppercase hex byte strings (e.g. `["7F000001","C0A80A0A"]`), or `null` on `SocketException`.<br>ローカル NIC アドレス一覧を大文字 16 進文字列の JSON 配列で返します。 |
| `String getServerAddress()` | Returns the resolved target IP address string, or `null` if unset.<br>設定済みの接続先 IP アドレスを返します。 |
| `Integer getTimeout()` | Returns the configured read timeout in ms (initial `0`).<br>設定済みの受信タイムアウト（ms）を返します。 |
| `Integer getConnectionPort()` | Returns the active negotiated work-order port (`0` when disconnected).<br>割り当てられた作業指示ポート番号を返します（未接続時は `0`）。 |
| `Boolean portClose()` | Sends `PortClose` to `adminPort` (`50099`) to force-reset all Link Box ports. Also tears down the local session if currently connected. Works while stopped.<br>全ポートを強制解放します。接続中に成功した場合はローカル接続も閉じます。 |
| `Boolean portClose(int port)` | Sends `PortClose<port>` when `port > 50000`, or `PortClose` (all) otherwise. Tears down the local session if `port <= 50000` or equals `getConnectionPort()`.<br>指定ポート（`50000` 以下は全ポート）を強制解放します。 |
| `Boolean getPortInfo(int port)` | Sends `GetPortInfo<port>` to `adminPort` (`50099`). Works while stopped; check `ipAddress` / `ipAddressFormatted` in response JSON or `lastResponse()`.<br>指定ポートの接続元 PC 情報を照会します（停止中も実行可能）。 |

```javascript
capaiclient.setLinkBoxClientConfig("192.168.10.51", 3000);
capaiclient.setLinkBoxClientTimings(500, 1000);
capaiclient.setLinkBoxClientPorts(50001, 50099);

// Inspect or reset ports before connecting
capaiclient.getPortInfo(50011);
console.log("Port info:", JSON.parse(capaiclient.lastResponse()));
capaiclient.portClose(50011);

if (capaiclient.openLinkBoxClient()) {
    console.log("Work port:", capaiclient.getConnectionPort());
}
```

---

### 2. Notifications / 通知コールバック

Callbacks are validated by function name (`null` clears; invalid names log an error and clear). Notifications are queued (`QUEUE_MAX = 1024`, string cap `65,536` chars) and delivered on the JavaFX thread after the page finishes loading.

| Signature / シグネチャ | JS Callback Signature / 呼び出し引数 | Description / 説明 |
| :--- | :--- | :--- |
| `void setNotifyClientStart(String func)` | `func()` | Fired after the work-order port is connected.<br>接続完了時に呼び出されます。 |
| `void setNotifyClientStop(String func)` | `func()` | Fired on `closeLinkBoxClient()`, remote EOF/`IOException`, buffer overflow, `reboot()`, or self `portClose()`.<br>切断・再起動・自ポート強制解放時に呼び出されます。 |
| `void setNotifyClientRequest(String func)` | `func(command, request)` | Fired before transmitting a command (`request` is `""` for `Connect`).<br>コマンド送信直前に呼び出されます。 |
| `void setNotifyClientResponse(String func)` | `func(command, response, json)` | Fired when a response frame is received (`json` holds the parsed `LinkBoxResponse`).<br>レスポンス受信時に解析済み JSON 付きで呼び出されます。 |
| `void setNotifyClientError(String func)` | `func(errorCode, message)` | Fired on protocol errors, timeouts, disconnects, or exceptions.<br>プロトコルエラー・タイムアウト・切断・例外発生時に呼び出されます。 |

**Parsed Response JSON Keys (`lastResponse()` / `setNotifyClientResponse` 3rd arg)**:
`errorCode` (always present), `ipAddress`, `ipAddressFormatted`, `unitNumber`, `portNumber`, `ipAddress1`, `status`, `version` (`@`), `unitState` / `unitStateName` (`ChkAK`/`#ChkAK`), `date` (`GetDate`), `time` (`GetTime`), `switchState` (`BayLamp`), `ready` (`Reboot`), `workItems` (`[{unitNumber, status, statusName, abnormal, view}]`), `locks` (`[{unitNumber, ipAddress, ipAddressFormatted, portNumber}]`), `hostAddresses` / `hostAddressesFormatted`, `capLightBaseAddress`, `devices` (`[{address, serialPort, capLightChannel, locked, lockHostIp, lockHostIpFormatted, unitState, unitStateName, orderHostIp, orderHostIpFormatted, bcrState, bcrStateName, bcrHostIp, bcrHostIpFormatted}]`), `channelCounts` (`{"1": n, ...}`). Optional `null` or empty fields are omitted.

---

### 3. Initialization, Maintenance & Diagnostics / 初期化・メンテナンス・診断

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean initialConfig(boolean zeroRetry, boolean autoOffBatchDisplay)` | Sends `@` initial config (`zeroRetry=true`: 0 internal retries; `autoOffBatchDisplay=true`: auto-off batch display). Response JSON includes `version`.<br>`@` 初期設定を送信し、ファームウェアバージョンを取得します。 |
| `Boolean initAK()` | Sends `InitAK` to initialize all connected devices.<br>接続中の全機器を初期化します。 |
| `Boolean forceInitAK()` | Sends `#InitAK` to force-initialize all devices ignoring locks and auto-response mode.<br>ロックや自動応答モードを無視して全機器を強制初期化します。 |
| `Boolean mnt()` | Sends `Mnt` to enter maintenance mode on all channels.<br>全チャンネルをメンテナンスモードにします。 |
| `Boolean mnt(int ch)` | Enters maintenance mode on channel `ch` (`0` = all, `1..7` = specific channel).<br>指定チャンネル（`0` は全チャンネル）をメンテナンスモードにします。 |
| `Boolean mnt(String ch, boolean on)` | Controls maintenance mode on channel `"0".."7"` or `"F"` (`on`: `true` ON / `false` OFF).<br>チャンネル単位でメンテナンスモードの ON/OFF を切り替えます。 |
| `Boolean chkAK(int unit)` | Sends `ChkAK<unit:4>` to inspect an Answer-Kit unit's state (`unitState` / `unitStateName`).<br>指定ユニットの状態を照会します。 |
| `Boolean forceChkAK(int unit)` | Sends `#ChkAK<unit:4>` ignoring exclusive locks.<br>排他ロックを無視して指定ユニットの状態を照会します。 |
| `Boolean addrAK(int unit)` | Sends `AddrAK<unit:4>` to assign a unit address to the unit whose ANS key is held.<br>ANS キー長押し中の表示器へユニットアドレスを割り当てます。 |
| `Boolean setAutoATT()` | Sends `SetAutoATT` to enable push event notifications (`AKATT`) to the host server port.<br>自動応答モードを有効にします。 |
| `Boolean clearAutoATT()` | Sends `ClearAutoATT` to disable automatic push notifications (polling mode).<br>自動応答モードを解除します。 |

```javascript
capaiclient.initialConfig(false, true);
console.log("FW:", JSON.parse(capaiclient.lastResponse()).version);
capaiclient.initAK();
capaiclient.chkAK(1001);
capaiclient.mnt("1", true);
capaiclient.mnt("1", false);
capaiclient.setAutoATT();
```

---

### 4. Operating Modes — Binary & ASCII / 動作モード設定（バイナリ・ASCII）

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean set1AK(String addr, int normalByte, int ansByte, int keyByte, int speedByte, int canByte)` | Sends binary batch mode command `Set1AK` to `addr` (`4` digits or `?` wildcard, e.g. `"10??"`).<br>バイナリ一括動作モード設定を送信します。 |
| `Boolean set2AK1(String addr, String dir, String led, String seg, String buz)` | Sets normal-display mode in binary (`Set2AK1`).<br>作業表示時（通常時）モードをバイナリ形式で設定します。 |
| `Boolean set2AK2(String addr, String dir, String led, String seg, String buz)` | Sets answer-display mode in binary (`Set2AK2`).<br>押下応答時モードをバイナリ形式で設定します。 |
| `Boolean set2AK3(String addr, String dir, String led, String seg, String buz)` | Sets cancel-display mode in binary (`Set2AK3`).<br>キャンセル時モードをバイナリ形式で設定します。 |
| `Boolean set2AK4(String addr, int canRedisplay, int canKey, int ansKey)` | Sets cancel-redisplay, cancel-key, and answer-key behavior in binary (`Set2AK4`).<br>キー動作・キャンセル後再表示をバイナリ形式で設定します。 |
| `Boolean set2AK7(String addr, String view)` | Sets the post-CAN 5-char display text (`Set2AK7`).<br>キャンセル後の表示文字列を設定します。 |
| `Boolean set2AK9(String addr, String ledPattern)` | Sets the 9-digit per-state LED pattern (`Set2AK9`).<br>9 桁の状態別 LED 点灯パターンを設定します。 |
| `Boolean setM(String addr, String nmlDir, String nmlLed, String nmlSeg, String nmlBuz, String ansDir, String ansLed, String ansSeg, String ansBuz, String canDir, String canLed, String canSeg, String canBuz, int canRedisplay, int canKey, int ansKey)` | Sends ASCII batch operating mode command `SetM` (normal, answer, cancel, and key settings in one frame).<br>通常・応答・キャンセル・キー設定を ASCII 形式で一括設定します。 |
| `Boolean setAm1(String addr, String dir, String led, String seg, String buz)` | Sets normal-display mode in ASCII (`SetAm1`).<br>作業表示時（通常時）モードを ASCII 形式で設定します。 |
| `Boolean setAm2(String addr, String dir, String led, String seg, String buz)` | Sets answer-display mode in ASCII (`SetAm2`).<br>押下応答時モードを ASCII 形式で設定します。 |
| `Boolean setAm3(String addr, String dir, String led, String seg, String buz)` | Sets cancel-display mode in ASCII (`SetAm3`).<br>キャンセル時モードを ASCII 形式で設定します。 |
| `Boolean setAm4(String addr, int canRedisplay, int canKey, int ansKey)` | Sets cancel-redisplay, cancel-key, and answer-key behavior in ASCII (`SetAm4`).<br>キー動作・キャンセル後再表示を ASCII 形式で設定します。 |
| `Boolean setAm7(String addr, String view)` | Sets the post-CAN 5-char display text in ASCII (`SetAm7`).<br>キャンセル後の表示文字列を ASCII 形式で設定します。 |
| `Boolean setAm9(String addr, String ledPattern)` | Sets the 9-digit per-state LED pattern in ASCII (`SetAm9`).<br>9 桁の状態別 LED 点灯パターンを ASCII 形式で設定します。 |

**Direction / LED / SEG / BUZ Values** (case-sensitive; unknown/`null` falls back to `NONE` / `OFF`):
* `dir`: `"DOWN"`, `"UP"`, `"NO_CHANGE"`, `"NONE"`
* `led` (composite): `"RED"`, `"GREEN"`, `"BLUE"`, `"YELLOW"`, `"CYAN"`, `"MAGENTA"`, `"WHITE"`, `*_BLINK`, `*_FAST_BLINK`, `"NO_CHANGE"`, `"OFF"`
* `led` (independent RGB): `"RGB:<R>:<G>:<B>"` where each channel is `OFF` (`1`), `LIGHT` (`2`), `BLINK` (`3`), `FAST_BLINK` (`4`), or `NO_CHANGE` (`F`), e.g. `"RGB:LIGHT:OFF:BLINK"`
* `seg` / `buz`: `"LIGHT"`, `"BLINK"`, `"FAST_BLINK"`, `"NO_CHANGE"`, `"OFF"`

```javascript
capaiclient.set2AK1("10??", "DOWN", "RGB:LIGHT:OFF:BLINK", "LIGHT", "OFF");
capaiclient.set2AK4("10??", 0, 0, 0);
capaiclient.set2AK7("10??", "END");
capaiclient.set2AK9("10??", "222000111");
capaiclient.setM(
    "10??",
    "NONE", "GREEN", "LIGHT", "BLINK",
    "NONE", "OFF", "OFF", "OFF",
    "NONE", "RED", "LIGHT", "OFF",
    0, 0, 0
);
```

---

### 5. Work Orders & Display Clear / 作業指示・表示クリア

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean lightAK(int accNum, String jsonElement)` | Sends `LightAK` work orders (`accNum`: `0..99`, max `128` items). `jsonElement`: `'[{"unit":1001,"view":"00123"}]'`.<br>作業指示を送信します（最大 128 件）。 |
| `Boolean forceLightAK(int accNum, String jsonElement)` | Sends `#LightAK` work orders without option-device control (`accNum`: `0..99`, max `128` items).<br>オプション機器制御なしの強制点灯指示（`#LightAK`）を送信します。 |
| `Boolean setLightAK1(int accNum, String normalDirection, String normalLed, String normalSeg, String normalBuz, String answerDirection, String answerLed, String answerSeg, String answerBuz, String jsonElement)` | Sends binary-mode work orders (`SetLightAK1`) combining normal/answer mode bytes with unit/view items.<br>通常・応答モード付き作業指示をバイナリ形式で送信します。 |
| `Boolean setL1(int accNum, String normalDirection, String normalLed, String normalSeg, String normalBuz, String answerDirection, String answerLed, String answerSeg, String answerBuz, String jsonElement)` | Sends ASCII-mode work orders (`SetL1`) combining normal/answer mode with unit/view items.<br>通常・応答モード付き作業指示を ASCII 形式で送信します。 |
| `Boolean demoAK(int unit, String view)` | Displays up to 5 printable ASCII chars right-aligned on numeric `unit` (`DemoAK`).<br>指定ユニットへデモ表示を行います。 |
| `Boolean demoAK(String addr, String view)` | Displays demo text on a 4-char address or wildcard pattern (`"10??"`).<br>アドレスまたはワイルドカード指定でデモ表示を行います。 |
| `Boolean clearAK(String jsonElement)` | Clears work orders for a single address/wildcard string (`"10??"`) or JSON array (`'[1001,1002]'` or `'["1001","2???"]'`, max `128`).<br>指定ユニット・アドレス群またはワイルドカードの表示をクリアします。 |
| `Boolean clearAKByAcc(int accNum)` | Clears all work orders belonging to ACC block number `accNum` (`0..99`).<br>指定 ACC-No. の作業指示を一括クリアします。 |

```javascript
var items = JSON.stringify([{ unit: 1001, view: "00100" }, { unit: 1002, view: "  OK " }]);
capaiclient.lightAK(1, items);
capaiclient.setL1(1, "DOWN", "GREEN", "LIGHT", "OFF", "NONE", "OFF", "OFF", "OFF", items);
capaiclient.demoAK("10??", "88888");
capaiclient.clearAK(JSON.stringify([1001, "10??"]));
capaiclient.clearAKByAcc(1);
```

---

### 6. Batch Display, CapLight & Option / バッチ表示器・キャップライト・オプション

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean bd(String addr, String text)` | Sends 12-byte MS932 (right-aligned with spaces, half-width katakana supported) text to a batch display (`BD`).<br>バッチ表示器へ MS932 文字列（12 バイト固定・半角カナ対応）を表示します。 |
| `Boolean bdRaw(String addr, String hexBytes)` | Sends exact 12 raw bytes encoded as 24 hex chars (e.g. `"FFFFFFFFFFFFFFFFFFFFFFFF"` for full-dot test). Rejects `0x0D`.<br>バッチ表示器へ 12 バイト生データ（24 桁 16 進文字列）を送信します。 |
| `Boolean lightAN(String addr, String text)` | Sends 10-byte MS932 alphanumeric display text (`LightAN`).<br>10 桁英数字表示器へテキストを送信します。 |
| `Boolean bayLamp(String addr, boolean on)` | Turns a CapLight / signal tower on (`true`) or off (`false`). Response JSON includes `switchState`.<br>キャップライト / シグナルタワーを点灯・消灯します。 |
| `Boolean dt(int unit)` | Toggles an optional accessory device (`DT`).<br>オプション機器を制御します。 |

```javascript
capaiclient.bd("8101", "ﾋﾟｯｸ12");
capaiclient.bdRaw("8101", "FFFFFFFFFFFFFFFFFFFFFFFF");
capaiclient.lightAN("1001", "ABC123");
capaiclient.bayLamp("8001", true);
capaiclient.dt(1001);
```

---

### 7. Barcode Reader Interface / バーコードリーダ I/F

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean openIF(String addr)` | Enables a barcode reader interface (`OpenIF`, address `9101..9199` or wildcard).<br>バーコードリーダ I/F をオープンします。 |
| `Boolean closeIF(String addr)` | Disables a barcode reader interface (`CloseIF`).<br>バーコードリーダ I/F をクローズします。 |
| `Boolean watchIF(String addr, int interval)` | Sets BCR interface polling/watch interval (`1..99`).<br>バーコードリーダ I/F の監視間隔を設定します。 |
| `Boolean initIF(String addr, String hexData)` | Sends raw configuration bytes (0..30 bytes, encoded as even-length hex string; length prefix encoded automatically as 2 ASCII hex chars). Rejects `0x0D` in payload.<br>バーコードリーダ I/F へ設定バイト列（16 進文字列）を送信します。 |

```javascript
capaiclient.openIF("9101");
capaiclient.watchIF("9101", 10);
capaiclient.initIF("9101", "1B353702");
capaiclient.closeIF("9101");
```

---

### 8. Polling, Device Registration & Counts / ポーリング・機器登録・接続台数

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean getAK()` | Checks session state (returns `true` for both `0x00` polling and `0x80` auto-response mode).<br>作業進捗（ポーリング時は `0x00`）または自動応答モード状態（`0x80`）を照会します。 |
| `Boolean getAK(int unit)` | Polls work progress for a single unit (`1..7999`). Response JSON includes `workItems`.<br>指定ユニットの作業進捗を照会します。 |
| `Boolean getAKByAcc(int accNum)` | Polls work progress for all units in ACC block `accNum` (`0..99`).<br>指定 ACC-No. ブロックの作業進捗を照会します。 |
| `Boolean startDev(String jsonElement)` | `null` or `"[]"` clears all registered devices (5 s wait); JSON int array (up to `400` unique units) registers devices.<br>機器情報を登録します（`null` または空配列で全クリア）。 |
| `Boolean getDev()` | Retrieves registered devices in legacy format (`devices` array in response JSON).<br>登録済み機器情報を取得します（旧フォーマット）。 |
| `Boolean getDev2()` | Retrieves registered devices in extended format (`devices` array in response JSON).<br>登録済み機器情報を取得します（拡張フォーマット）。 |
| `Boolean getNum()` | Retrieves connected device counts for all channels (`channelCounts` map in response JSON).<br>全チャンネルの接続機器台数を取得します。 |
| `Boolean getNum(String ch)` | Retrieves connected device count for channel `"1".."7"` or `"F"`.<br>指定チャンネルの接続機器台数を取得します。 |

```javascript
capaiclient.startDev(JSON.stringify([1001, 1002]));
capaiclient.getDev2();
console.log("Devices:", JSON.parse(capaiclient.lastResponse()).devices);
capaiclient.getNum();
console.log("Counts:", JSON.parse(capaiclient.lastResponse()).channelCounts);
capaiclient.getAK(1001);
capaiclient.getAKByAcc(1);
```

---

### 9. Exclusive Locks / 排他ロック制御

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean lock(int unit)` | Acquires exclusive lock on numeric `unit`.<br>指定ユニットの排他ロックを取得します。 |
| `Boolean lockAddresses(String jsonElement)` | Acquires exclusive locks on a single address/wildcard string or JSON array.<br>アドレスまたは配列・ワイルドカード指定で排他ロックを取得します。 |
| `Boolean unLock(int unit)` | Releases exclusive lock held by this host on `unit`.<br>自ホストが保持する指定ユニットのロックを解除します。 |
| `Boolean unLockAddresses(String jsonElement)` | Releases locks on a single address/wildcard string or JSON array.<br>アドレスまたは配列・ワイルドカード指定でロックを解除します。 |
| `Boolean getLock(int unit)` | Queries lock ownership for `unit` (`locks` array in response JSON).<br>指定ユニットのロック保持状態を照会します。 |
| `Boolean getLockAddresses(String jsonElement)` | Queries lock ownership for a single address/wildcard string or JSON array.<br>アドレスまたは配列・ワイルドカード指定でロック保持状態を照会します。 |
| `Boolean clearLock(int unit)` | Force-clears exclusive lock on `unit` regardless of owner.<br>所有ホストを問わず指定ユニットのロックを強制解除します。 |
| `Boolean clearLockAddresses(String jsonElement)` | Force-clears locks for a single address/wildcard string or JSON array.<br>アドレスまたは配列・ワイルドカード指定でロックを強制解除します。 |

```javascript
capaiclient.lock(1001);
capaiclient.getLock(1001);
console.log("Locks:", JSON.parse(capaiclient.lastResponse()).locks);
capaiclient.unLock(1001);
capaiclient.lockAddresses(JSON.stringify(["1001", "10??"]));
capaiclient.clearLockAddresses("10??");
```

---

### 10. Errors, Log, Clock, Network, Reboot & Raw / エラー・ログ・時刻・ネットワーク・再起動・任意送信

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `Boolean getErrorCode()` | Reads the latest error code recorded on the Link Box board (`ipAddress1`, `errorCode`).<br>Link Box 本体に記録されている最新エラーコードを取得します。 |
| `Boolean clearErrorCode()` | Clears the Link Box error display and history.<br>Link Box のエラー表示・履歴を消去します。 |
| `Boolean logControl(boolean enable)` | Enables (`true`) or disables (`false`) local RS-232C communication log output.<br>本体 RS-232C ログ出力の有効/無効を切り替えます。 |
| `Boolean getDate()` | Reads the current Link Box date (`date` = `"yyyyMMdd"`).<br>本体の現在日付を取得します。 |
| `Boolean setDate(int year, int month, int day)` | Sets the Link Box date (`year`: `2001..2099`).<br>本体の日付を設定します。 |
| `Boolean getTime()` | Reads the current Link Box time (`time` = `"HHmmss"`).<br>本体の現在時刻を取得します。 |
| `Boolean setTime(int hour, int minute, int second)` | Sets the Link Box time (`00:00:00..23:59:59`).<br>本体の時刻を設定します。 |
| `Boolean syncDateTime()` | Sends both `setDate` and `setTime` using the host PC's current local clock.<br>PC の現在日時を本体へ同期します。 |
| `Boolean setIPAddr(String address, String mask, String gateway)` | Configures Link Box IPv4 address, subnet mask, and default gateway.<br>本体の IPv4 アドレス・サブネット・ゲートウェイを設定します。 |
| `Boolean resetIPAddr()` | Resets Link Box network configuration to factory defaults.<br>本体のネットワーク設定を初期値に戻します。 |
| `Boolean setHostAddr(String jsonElement)` | Registers up to `15` allowed host PC IPv4 addresses/hostnames (JSON array).<br>接続許可・通知先のホスト PC IPv4 アドレス（最大 15 件）を登録します。 |
| `Boolean resetHostAddr()` | Resets allowed host PC IP addresses to factory defaults.<br>登録済みホスト PC IP アドレスを初期値に戻します。 |
| `Boolean reboot()` | Executes the two-step Link Box reboot sequence (`rebootWaitMs` default `5000` ms) and automatically closes the local work session (`ClientStop` fires).<br>Link Box を再起動します（既定 5 秒待機後にローカル接続を自動クローズ）。 |
| `Boolean sendRawCommand(String command, String frame)` | Sends an arbitrary ASCII frame (without trailing `CR`) over the active work socket.<br>任意の ASCII フレーム（末尾 `CR` 不要）を送信します。 |

```javascript
capaiclient.syncDateTime();
capaiclient.getErrorCode();
capaiclient.clearErrorCode();
capaiclient.logControl(true);
capaiclient.setHostAddr(JSON.stringify(["192.168.10.101"]));
capaiclient.sendRawCommand("GetAK", "GetAK");
capaiclient.reboot(); // Automatically transitions to disconnected state
```

---

## Error Codes & Operational Notes / エラーコード・運用上の注意点

* **Client-side codes**: `256` (`0x100`: exception / socket I/O error), `257` (`0x101`: missing server address), `258` (`0x102`: work-order port acquisition failed), `259` (`0x103`: timeout / no response), `260` (`0x104`: unknown response or response overflow), `261` (`0x105`: invalid request/response data).
* **Protocol codes**: `0x00` NONE, `0x01` ACC sync mismatch, `0x11` not connected, `0x21`–`0x2B` register/zero/wildcard/locked/connection, `0x32`–`0x39` device state/barcode/address, `0x53`–`0x5F` local timeout/BCC/format, `0x61`–`0x6B` host port/cmd/param/IP/AKATT/socket, `0x71`–`0x7E` overcurrent (ch1–ch6, 5-pin, CapLight), `0x80` auto-mode operation, `0x91`–`0x94` control flags, `0xFB` forced disconnection.
* **Automatic Recovery Behavior**:
  * On remote EOF, `IOException`, or response buffer overflow (`> 65,536` bytes), the local work socket is closed immediately, `isLinkBoxClientRunning()` becomes `false`, `getConnectionPort()` resets to `0`, and `ClientStop` fires once.
  * When `IOException` occurs, only a single `0x100` error notification with the underlying cause is fired (no duplicate `0x104`).
  * After a read timeout, any stale late bytes buffered on the socket are drained before the next command is sent.
  * `lastError()` and `status().lastError` are always updated even when no `setNotifyClientError` callback is registered.
* **Blocking & Ports**: TCP commands execute synchronously on the calling FX thread; always set a positive `timeout` via `setLinkBoxClientConfig(address, timeout)` and permit outbound TCP on `50001`, `50099`, and work-order ports (`50011`–`50014`).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+.

```bash
mvn -B -pl CapAiClient -am test
mvn -B -pl CapAiClient -am package
```

* Deliverable: `CapAiClient/target/CapAiClient.jar`.
* **Licenses**: `capaiclient.licenses()` displays `licenses.txt` (**Gson**, Apache-2.0, `<scope>provided</scope>`). `capai-common` and `webviewer-plugin-kit` are shaded into `CapAiClient.jar`.
