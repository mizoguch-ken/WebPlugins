# WebPlugins CapAiClient

CAP-AI Link Box III TCP client plug-in for `WebViewer` (`window.capaiclient`), supporting multiple concurrent connections.
`WebViewer` 向け CAP-AI Link Box III TCP クライアントプラグイン（JavaScript グローバル名: `window.capaiclient`、複数台同時接続対応）です。

---

## Overview / 概要

* **CapAiClient** communicates with Sekisui Jushi CAP-AI Link Box III controllers over TCP/IP, exposing **47 methods** on `window.capaiclient` via a dedicated **`JsApi` facade** and **41 methods** on each named instance handle (`InstanceJsApi`) created via `capaiclient.create(id)` / `capaiclient.create()` (`CapAiClient.jar` placed in `web/plugins/`).
* **CapAiClient** は積水樹脂製 CAP-AI Link Box III と TCP/IP 通信を行うプラグインです。専用の **`JsApi` ファサード** を通じて `window.capaiclient` に **47 メソッド**を公開し、`capaiclient.create(id)` / `capaiclient.create()` で生成した個別クライアントハンドル（`InstanceJsApi`・**41 メソッド**）により任意台数の Link Box を同時に制御できます。
* **Migration from `CapAiClient2` / `CapAiClient3` / 旧 `CapAiClient2`・`CapAiClient3` からの移行**: Replace `capaiclient2` / `capaiclient3` with `var client2 = capaiclient.create("box2");` and `var client3 = capaiclient.create("box3");` (and remove old `CapAiClient2.jar` / `CapAiClient3.jar` files from `web/plugins/`).
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `CapAiClient/target/CapAiClient.jar` into `<appDir>/web/plugins/CapAiClient.jar` (`capai-common` and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent plug-in and child instances without transferring close ownership.
3. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.capaiclient` (if undefined) and invokes global `setup()` if defined. On window close, the host calls Java `close()`, closing both the default instance and all named child instances (`closeAll()`).

---

## Quick Start / 使用例

```javascript
window.onClientStart = function () {
    console.log("LinkBox client started on port", capaiclient.getConnectionPort());
};

window.onClientResponse = function (command, response, jsonStr) {
    var info = JSON.parse(jsonStr); // null fields are omitted
    console.log("CMD:", command, "RAW:", response, "ERR:", info.errorCode, info);
};

window.onClientError = function (errorCode, message) {
    console.error("LinkBox error 0x" + errorCode.toString(16) + ":", message);
};

function setup() {
    capaiclient.setNotifyClientStart("onClientStart");
    capaiclient.setNotifyClientResponse("onClientResponse");
    capaiclient.setNotifyClientError("onClientError");

    // Configure IP ("192.168.10.51" if null) and 3000 ms socket read timeout
    capaiclient.setLinkBoxClientConfig("192.168.0.20", 3000);

    // Handshakes port 50001, connects work-order port, sleeps 3000 ms (eco-mode wait)
    if (capaiclient.openLinkBoxClient()) {
        capaiclient.initAK();
        capaiclient.startDev(JSON.stringify([1, 2]));
        capaiclient.setL1(
            1,
            "DOWN", "GREEN", "LIGHT", "OFF",
            "NONE", "OFF", "OFF", "OFF",
            JSON.stringify([{ unit: 1, view: "00100" }, { unit: 2, view: "  OK " }])
        );
    }
    console.log("Status:", JSON.parse(capaiclient.status()));
}

function disconnectLinkBox() {
    capaiclient.closeLinkBoxClient();
}
```

### Multi-Instance Usage / 複数台接続の使用例

```javascript
window.onBox2Response = function (command, response, jsonStr) {
    console.log("Box2 response:", command, JSON.parse(jsonStr));
};

function setupMultipleBoxes() {
    var box1 = capaiclient.create("box1");
    var box2 = capaiclient.create("box2");

    box1.setLinkBoxClientConfig("192.168.0.21", 3000);
    box2.setLinkBoxClientConfig("192.168.0.22", 3000);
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
    capaiclient.remove("box1"); // Closes and unregisters box1 only
    capaiclient.closeAll();     // Closes all child clients and default capaiclient
}
```

---

## Function Reference / 関数リファレンス (47 `JsApi` methods / 41 `InstanceJsApi` methods)

### 0. Multi-Instance Management (`capaiclient` only) / 複数インスタンス管理（`capaiclient` ルートのみ）

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `InstanceJsApi capaiclient.create()` | Creates a named client with an auto-generated ID (`"client-1"`, ...; max `64` instances, `null` on limit).<br>自動採番 ID で新規クライアントを生成します（上限 64 台）。 |
| `InstanceJsApi capaiclient.create(String id)` | Gets or creates a client by normalized ID (1..128 chars, trimmed, no control chars; `null` on invalid ID or limit). Idempotent across reloads.<br>指定 ID のクライアントを取得または新規生成します。 |
| `InstanceJsApi capaiclient.get(String id)` | Looks up an active child handle by ID, or returns `null`. / ID で稼働中ハンドルを取得します。 |
| `Boolean capaiclient.has(String id)` | Returns `true` if `id` is registered. / 指定 ID の登録有無を返します。 |
| `String capaiclient.list()` | Returns registered child IDs as a JSON string array. / 登録済み ID 一覧を JSON 配列で返します。 |
| `Boolean capaiclient.remove(String id)` | Closes and removes the child client for `id`. / 指定 ID のクライアントを閉じて削除します。 |
| `void capaiclient.closeAll()` | Closes all child clients and the default `capaiclient` instance. / 全子インスタンスと既定インスタンスを閉じます。 |
| `String <handle>.id()` | Available on child handles returned by `create()` / `get()`; returns its normalized ID.<br>子ハンドル（`InstanceJsApi`）でのみ利用でき、インスタンス ID を返します。 |

### 1. Diagnostics, Connection, State & Port Administration / 診断・接続・ポート管理

All methods below exist on both `capaiclient` and child handles (`var c = capaiclient.create("box1")`).

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void capaiclient.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`.<br>ライセンス一覧ダイアログを開きます。 |
| `String capaiclient.lastError()` | Returns most recent logged error message, or `null` if none.<br>直近のエラーメッセージ（なければ `null`）を返します。 |
| `String capaiclient.status()` | Returns JSON status snapshot `{"running", "localAddress", "serverAddress", "connectionPort", "timeout", "lastError"}` (plus `"instances"` array on root `capaiclient`, and `"id"` on child handles).<br>現在の接続・設定状態とエラーを JSON で返します（ルートでは `instances`、子ハンドルでは `id` を含みます）。 |
| `Boolean capaiclient.isLinkBoxClientRunning()` | Returns `true` or `false` (**never `null`**). / 接続中かどうか（常に真偽値）を返します。 |
| `Boolean capaiclient.setLinkBoxClientConfig(String address, int timeout)` | Sets target Link Box IP/host (`null` defaults to `"192.168.10.51"`) and socket read timeout in ms (`0` = infinite, initially `0`). **Returns `null` if already running**, `true` on success, `false` on `UnknownHostException`.<br>IP（`null` 時 `"192.168.10.51"`）とタイムアウト（ms）を設定します（接続中は `null`）。 |
| `String capaiclient.getServerAddress()` | Returns resolved server IP string, or `null` if unset. / 設定済み IP アドレスを返します。 |
| `Integer capaiclient.getTimeout()` | Returns configured socket timeout in ms (initial `0`). / タイムアウト（ms）を返します。 |
| `Integer capaiclient.getConnectionPort()` | Returns negotiated work-order TCP port (initial `0`). / 作業指示ポート番号を返します。 |
| `Boolean capaiclient.openLinkBoxClient()` | Connects to port `50001` (30 s connect timeout, 1,000 ms sleep), connects work-order port (30 s connect timeout), and **sleeps `3,000 ms`** for eco-mode. **Returns `null` if already running**.<br>ポート `50001` 交渉後に作業指示ポートへ接続します（約 4 秒以上ブロッキング、既接続時は `null`）。 |
| `Boolean capaiclient.closeLinkBoxClient()` | Sends `"Disconnect\r"`, closes TCP resources, fires stop callback, returns `true` (**`null` if not running**).<br>切断してソケットを閉じます（未接続時は `null`）。 |
| `void capaiclient.close()` | Stops only that client instance (default or child) and clears its callbacks without affecting other registered child instances (`capaiclient.closeAll()` closes everything).<br>そのクライアント自身のソケットとコールバックのみを停止・解除します（他の子インスタンスには影響しません）。 |
| `String capaiclient.getLocalAddress()` | Returns JSON array of **uppercase hex-encoded byte strings** for local NICs (e.g. `["7F000001","C0A80A0A"]`), or `null` on `SocketException`.<br>ローカル NIC IP アドレス一覧を大文字 16 進文字列配列の JSON で返します。 |
| `Boolean capaiclient.portClose()` | **Works even while stopped (never `null`).** Connects to port **`50099`** (5 s connect, `5000 + timeout` read timeout) and sends `"PortClose\r"`. Returns `false` (`0x101`) if server address unset.<br>未接続時でもポート `50099` 経由で作業ポート初期化（`PortClose`）を行います。 |
| `Boolean capaiclient.portClose(int port)` | **Works even while stopped (never `null`).** Connects to port `50099` and sends `"PortClose" + port + "\r"` if `port > 50000` (else `"PortClose\r"`).<br>指定ポートの強制クローズをポート `50099` 経由で実行します。 |
| `Boolean capaiclient.getPortInfo(int port)` | **Works even while stopped (never `null`).** Connects to port `50099` and sends `"GetPortInfo" + port + "\r"` (details via `response` callback).<br>指定ポートの接続状態情報を照会します。 |

### 2. Link Box Commands (Require Running Client — Return `null` When Stopped) / 制御コマンド（未接続時は `null`）

All commands below send `<frame>\r` over the active work-order socket, wait synchronously for a `\r`-terminated response (max `8,192` chars), returning `null` if stopped, `true` on protocol success, or `false` (+ `ClientError` callback & `lastError()`) on error/timeout.

| Signature / シグネチャ | Wire Command & Behavior / 送信電文と仕様 |
| :--- | :--- |
| `Boolean capaiclient.initAK()` | `"InitAK\r"` (`100 + timeout` ms read timeout, sleeps `100 ms`). Initializes connected units. / 機器初期化。 |
| `Boolean capaiclient.mnt()` / `mnt(int ch)` | `"Mnt\r"` (or `"Mnt" + ch + "\r"` when `ch > 0`). Maintenance mode (all LEDs / addresses). / メンテナンスモード。 |
| `Boolean capaiclient.addrAK(int unit)` | `"AddrAK%04d\r"`. Configures unit address. / 機器アドレス設定。 |
| `Boolean capaiclient.setAutoATT()` / `clearAutoATT()` | `"SetAutoATT\r"` / `"ClearAutoATT\r"`. Enables/disables auto-response mode. / 自動応答モード開始・解除。 |
| `Boolean capaiclient.setL1(int accNum, String normalDirection, String normalLed, String normalSeg, String normalBuz, String answerDirection, String answerLed, String answerSeg, String answerBuz, String jsonElement)` | `"SetL1%02d..."`. Converts composite LED names into RGB triples and encodes unit/view array from `jsonElement` JSON (`false` if invalid/missing JSON). See enums below.<br>作業指示（`SetL1`）を送信します。 |
| `Boolean capaiclient.getAK()` | `"GetAK\r"`. **Quirk**: returns `true` **only when `errorCode == 0x80`** (`ERROR_AUTO_MODE_OPERATION`); other codes return `false` and fire `ClientError`.<br>通信状態照会（仕様上 `0x80` 受信時のみ `true`、それ以外は `false`＋エラー通知）。 |
| `Boolean capaiclient.startDev(String jsonElement)` | `null` → `"StartDev\r"`, else JSON int array `"[1,2]"` → `"StartDev00010002...\r"` (`1000 * count + timeout` ms timeout).<br>機器情報登録。 |
| `Boolean capaiclient.demoAK(int unit, String view)` | `"DemoAK%04d%5s\r"` (`view` 5-char right-aligned). / デモ表示。 |
| `Boolean capaiclient.clearAK(String jsonElement)` | Non-null JSON int array `"[1,2]"` → `"ClearAK%04d...\r"`. / 指定ユニットの表示クリア。 |
| `Boolean capaiclient.lock(int unit)` / `unLock(unit)` / `getLock(unit)` / `clearLock(unit)` | `"Lock%04d\r"`, `"UnLock%04d\r"`, `"GetLock%04d\r"`, `"ClearLock%04d\r"`. / ロック取得・解除・照会・強制解除。 |
| `Boolean capaiclient.getErrorCode()` / `clearErrorCode()` | `"GetErrCode\r"` (`ipAddress1` & `errorCode` in response JSON) / `"ClearErrCode\r"`. / エラー履歴取得・消去。 |
| `Boolean capaiclient.setIPAddr(String address, String mask, String gateway)` | IPv4 configuration (`false` + `0x100` if `null`/IPv6). / IPv4 設定。 |
| `Boolean capaiclient.setHostAddr(String jsonElement)` | Non-null JSON array of IPv4 strings/hostnames (`'["192.168.10.10"]'`). Rejects IPv6/malformed JSON. / ホスト PC IP 登録。 |
| `Boolean capaiclient.reboot()` | `"Reboot\r"` then `"RebootR5F70855\r"` and **sleeps `5,000 ms`**. / Link Box 再起動（5 秒待機）。 |

---

## `setL1` Enum Values & JSON Schemas / パラメータ・JSON 形式

### Case-Sensitive `setL1` Constants (Unknown/`null` falls back to `NONE`/`OFF`)

| Parameter(s) | Allowed Exact Strings / 指定可能文字列 | Default Fallback |
| :--- | :--- | :--- |
| `normalDirection`, `answerDirection` | `"DOWN"`, `"UP"`, `"NO_CHANGE"`, `"NONE"` | `"NONE"` |
| `normalLed`, `answerLed` | `"RED"`, `"GREEN"`, `"BLUE"`, `"YELLOW"`, `"CYAN"`, `"MAGENTA"`, `"WHITE"`, `"*_BLINK"` *(all 7 colors)*, `"*_FAST_BLINK"` *(all 7 colors)*, `"NO_CHANGE"`, `"OFF"` | `"OFF"` |
| `normalSeg`, `answerSeg`, `normalBuz`, `answerBuz` | `"LIGHT"`, `"BLINK"`, `"FAST_BLINK"`, `"NO_CHANGE"`, `"OFF"` | `"OFF"` |

* **`setL1(..., jsonElement)`**: `'[{"unit":1,"view":"00100"},{"unit":2,"view":"  OK "}]'`
* **`startDev(jsonElement)`**: `null` or `"[1, 2, 3]"`
* **`clearAK(jsonElement)`**: `"[1, 2]"` (`null` rejected)
* **`setHostAddr(jsonElement)`**: `'["192.168.10.10"]'`

---

## Notifications / 通知コールバック

Validated via `ScriptFunction` (`null` clears; invalid names log error via `PluginI18n` and clear). Queued in `ScriptNotifier` (`QUEUE_MAX = 1024`, string cap `4,096` chars) and executed on the FX thread once `SUCCEEDED`.

| Setter / 登録メソッド | JS Callback Arguments / 呼び出し引数 |
| :--- | :--- |
| `setNotifyClientStart(String func)` | `func()` *(0 args)* |
| `setNotifyClientStop(String func)` | `func()` *(0 args)* |
| `setNotifyClientRequest(String func)` | `func(command, request)` *(2 strings; `Connect` passes `""` for `request`)* |
| `setNotifyClientResponse(String func)` | `func(command, response, json)` *(3 strings; parse `JSON.parse(json)`)* |
| `setNotifyClientError(String func)` | `func(errorCode, message)` *(`int`, `String`)* |

* **`json` keys in `setNotifyClientResponse`** (`Gson` omits `null` fields): `"errorCode"` (always present), `"ipAddress"` (`GetPortInfo`/`GetLock`), `"unitNumber"` / `"portNumber"` (25-char `GetLock`), `"ipAddress1"` (`GetErrCode`), `"status"` (`GetAK`).

---

## Error Codes & Threading / エラーコード・注意点

* **Client-side codes**: `256` (`0x100`: exception), `257` (`0x101`: missing server address), `258` (`0x102`: port acquisition failed), `259` (`0x103`: timeout / no response / `> 8,192` chars), `260` (`0x104`: unknown response frame), `261` (`0x105`: malformed request/response data).
* **Protocol codes (`0x21`–`0xFB`)**: `0x00` NONE, `0x21`–`0x2B` register/zero/wildcard/locked/connection, `0x32`–`0x39` device state/barcode/address, `0x53`–`0x5F` local timeout/BCC/format, `0x61`–`0x6B` host port/cmd/param/IP/AKATT/socket, `0x71`–`0x76` ch1–ch6 overcurrent, `0x80` auto-mode operation (`cmdGetAK` success), `0x91`–`0x94` control flags, `0xFB` forced disconnection.
* **Synchronous Blocking & Ports**: All TCP calls block the calling FX UI thread, and default `timeout` is `0` (infinite read wait). Always set a positive timeout (`setLinkBoxClientConfig(address, timeout)`), expect ~4 s on `openLinkBoxClient()` and 5 s on `reboot()`, and permit outbound TCP on `50001`, `50099`, and negotiated ports (`50011`–`50014`).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, reachable Link Box controller.

```bash
mvn -B -pl CapAiClient -am package
mvn -B -pl CapAiClient -am test
```

* Deliverable: `CapAiClient/target/CapAiClient.jar`.
* **Licenses**: `capaiclient.licenses()` opens `LicenseDialog` showing `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu). `capai-common` and `webviewer-plugin-kit` are shaded into `CapAiClient.jar`.
