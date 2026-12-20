# WebPlugins CapAiServer

CAP-AI Link Box III asynchronous TCP server plug-in built on **Netty** (`4.2.18.Final`) and [`CapAiCommon`](../CapAiCommon/README.md), exposing `window.capaiserver` to `WebViewer` JavaScript.
**Netty**（`4.2.18.Final`）と [`CapAiCommon`](../CapAiCommon/README.md) 上に構築された Link Box III 受信用非同期 TCP サーバープラグインです（JavaScript グローバル名: `window.capaiserver`）。

---

## Overview / 概要

* **CapAiServer** (`CapAiServer.jar` in `web/plugins/`) listens for Link Box III push frames (**`AKATT`**, **`t`** single barcode, and **`SCANAK`** single/multi-packet barcode reassembly) over TCP (default port `50021`, configurable range `50001..65535`), replies with CR-terminated **`"O\r"` / `"N\r"`**, and exposes **35 methods** on `window.capaiserver` (**`JsApi`**) and **29 methods** on each named child server handle (**`InstanceJsApi`**).
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `CapAiServer/target/CapAiServer.jar` into `<appDir>/web/plugins/CapAiServer.jar` (`Netty 4.2.18.Final`, `capai-common`, and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. Configure the Link Box host address to point to this PC and allow each configured listen port (`50001..65535`, default `50021`) through the firewall.
3. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent server and child instances without transferring close ownership.
4. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.capaiserver` and invokes `setup()` if defined. On window close, the host calls Java `close()`, stopping Netty for both the default server and all named child servers (`closeAll()`).

---

## Quick Start / 使用例

### Basic Server Setup / 基本待受の例

```javascript
window.onServerStart = function () {
    console.log("CapAiServer listening on port", capaiserver.getListenPort());
};

window.onServerStop = function () {
    console.log("CapAiServer stopped");
};

window.onAkatt = function (unitNumber, status, view, jsonStr) {
    console.log("AKATT unit:", unitNumber, "status:", status, "view:", view, JSON.parse(jsonStr));
};

window.onBarcode = function (command, unitNumber, barcode, jsonStr) {
    console.log("BARCODE (" + command + ") unit:", unitNumber, "data:", barcode, JSON.parse(jsonStr));
};

window.onServerError = function (errorCode, message) {
    console.error("CapAiServer error 0x" + errorCode.toString(16) + ":", message);
};

function setup() {
    capaiserver.setNotifyServerStart("onServerStart");
    capaiserver.setNotifyServerStop("onServerStop");
    capaiserver.setNotifyAkatt("onAkatt");
    capaiserver.setNotifyBarcode("onBarcode");
    capaiserver.setNotifyServerError("onServerError");

    capaiserver.setBindAddress(null);    // wildcard (all interfaces)
    capaiserver.setListenPort(50021);
    capaiserver.setMaxNakRetries(3);
    capaiserver.openLinkBoxServer();     // starts asynchronously
}
```

### Multi-Instance Usage / 複数待受ポートの使用例

```javascript
window.onLineBRequest = function (command, request, jsonStr) {
    console.log("Line B:", command, JSON.parse(jsonStr));
};

function setupMultipleServers() {
    var lineA = capaiserver.create("lineA");
    var lineB = capaiserver.create("lineB");

    lineA.setListenPort(50021);
    lineA.setNotifyAkatt("onAkatt");
    lineA.openLinkBoxServer();

    lineB.setListenPort(50022);
    lineB.setNotifyServerRequest("onLineBRequest");
    lineB.openLinkBoxServer();

    console.log("Servers:", JSON.parse(capaiserver.list())); // ["lineA","lineB"]
}

function teardownServers() {
    capaiserver.remove("lineA"); // Stops and removes lineA only
    capaiserver.closeAll();      // Stops all child servers and default capaiserver
}
```

### Error Handling & Restart / エラー確認・再起動の例

```javascript
function restartOnPort(newPort) {
    if (capaiserver.isLinkBoxServerRunning()) {
        capaiserver.closeLinkBoxServer();
    }
    if (!capaiserver.setListenPort(newPort)) {
        console.error("Invalid port:", newPort, "lastError:", capaiserver.lastError());
        return false;
    }
    capaiserver.clearPendingScans();
    return Boolean(capaiserver.openLinkBoxServer());
}
```

---

## Function Reference / 関数リファレンス (35 `JsApi` / 29 `InstanceJsApi`)

### 0. Multi-Instance Management (`capaiserver` root only) / 複数インスタンス管理（ルートのみ）

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `InstanceJsApi create()` | Creates a child server with an auto-generated ID (`"server-1"`, ...; max `64` instances, `null` on limit).<br>自動採番 ID で新規子サーバーを生成します（上限 64 台、超過時は `null`）。 |
| `InstanceJsApi create(String id)` | Gets or creates a child server by normalized ID (1..128 chars, trimmed, no control chars; `null` on invalid ID or limit). Idempotent.<br>指定 ID の子サーバーを取得または新規生成します。 |
| `InstanceJsApi get(String id)` | Looks up an active child server handle by ID, or returns `null`.<br>指定 ID の稼働中子ハンドルを取得します。 |
| `Boolean has(String id)` | Returns `true` if `id` is currently registered.<br>指定 ID の登録有無を返します。 |
| `String list()` | Returns registered child IDs as a JSON array string.<br>登録済み子 ID 一覧を JSON 配列文字列で返します。 |
| `Boolean remove(String id)` | Stops and removes the child server for `id`.<br>指定 ID の子サーバーを停止・削除します。 |
| `void closeAll()` | Stops all child servers and the default `capaiserver` instance.<br>全子サーバーと既定インスタンスを停止します。 |
| `String <handle>.id()` | Available on child handles (`InstanceJsApi`) only; returns the normalized instance ID.<br>子ハンドル専用。自身のインスタンス ID を返します。 |

---

### 1. Server Control, Configuration & Diagnostics / サーバー制御・設定・診断

| Signature / シグネチャ | Description & Return Value / 説明・戻り値 |
| :--- | :--- |
| `void licenses()` | Opens a localized non-modal dialog displaying `licenses.txt`.<br>ライセンス一覧ダイアログを開きます。 |
| `String lastError()` | Returns the most recent error message, or `null` if none. Captured even when no JS error callback is registered.<br>直近のエラーメッセージ（なければ `null`）を返します。通知コールバック未登録時でも記録されます。 |
| `String lastRequest()` | Returns the most recently parsed `LinkBoxServerMessage` as a JSON string, or `null`.<br>直近に受信・解析した電文を JSON 文字列で返します。 |
| `String status()` | Returns JSON snapshot `{"running", "listenPort", "bindAddress", "maxNakRetries", "localAddress", "connectedPeers", "stats", "lastError"}` (plus `"instances"` on root, `"id"` on child handles).<br>稼働状態・設定・接続ピア・統計・最新エラーを JSON 文字列で返します。 |
| `String getConnectedPeers()` | Returns a JSON array of currently connected remote IP address strings.<br>現在接続中のリモート IP アドレス一覧を JSON 配列で返します。 |
| `String getStats()` | Returns JSON counters `{"akattCount", "barcodeSingleCount", "barcodeMultiCount", "ackCount", "nakCount", "errorCount", "pendingScans", "connectedPeers"}`.<br>受信件数・ACK/NAK 件数・エラー件数・待機中スキャン数・接続数を JSON で返します。 |
| `void resetStats()` | Resets all traffic counters (`akattCount`, `barcodeSingleCount`, `barcodeMultiCount`, `ackCount`, `nakCount`, `errorCount`) to `0`.<br>統計カウンタを 0 にリセットします。 |
| `void clearPendingScans()` | Clears pending multi-packet `SCANAK` buffers, completed-retry cache, and consecutive NAK counters.<br>分割 `SCANAK` 組み立てバッファと NAK カウンタをクリアします。 |
| `Boolean isLinkBoxServerRunning()` | Returns `true` if the server is running, otherwise `false` (never `null`).<br>待受サーバーが稼働中かどうかを返します。 |
| `Integer getListenPort()` | Returns the configured TCP listen port (default `50021`).<br>設定済みの待受ポート番号を返します。 |
| `Boolean setListenPort(int port)` | Sets listen port (`50001..65535`). Returns `false` if out of range, **`null` if already running**.<br>待受ポートを設定します（`50001..65535` 範囲外は `false`、稼働中は `null`）。 |
| `String getBindAddress()` | Returns the resolved bind IP string, or `null` for wildcard (all interfaces).<br>バインドアドレス（全インターフェース待受時は `null`）を返します。 |
| `Boolean setBindAddress(String address)` | Sets optional local bind IP/hostname (`null` or blank resets to wildcard). Returns `false` on DNS error, **`null` if already running**.<br>バインドするローカル IP/ホスト名を設定します（稼働中は `null`）。 |
| `Integer getMaxNakRetries()` | Returns the consecutive NAK escalation threshold (default `0` = always reply `"N\r"`).<br>連続 NAK 時の ACK 昇格回数を返します。 |
| `Boolean setMaxNakRetries(int retries)` | Sets consecutive NAK escalation threshold (`0` = disabled; `> 0` replies `"O\r"` on the Nth consecutive malformed frame from the same peer). Returns `false` if negative.<br>連続 NAK が指定回数に達した場合に `"O\r"` を返して再送ループを防ぐ閾値を設定します。 |
| `Boolean openLinkBoxServer()` | Starts the Netty server asynchronously (per-session isolated; `SO_REUSEADDR`, `TCP_NODELAY`, `SO_KEEPALIVE`). Returns `null` if already running. Bind failures are reported via `setNotifyServerError` and `lastError()`.<br>Netty サーバーを非同期起動します（既稼働時は `null`、バインド失敗はエラー通知へ報告）。 |
| `Boolean closeLinkBoxServer()` | Closes all active peer channels and stops the Netty server cleanly (`null` if not running).<br>全接続と待受サーバーを安全に停止します（停止中は `null`）。 |
| `void close()` | Stops only this server instance (default or child) and clears its callbacks without affecting other child instances (`closeAll()` stops everything).<br>このサーバー自身と通知コールバックのみを停止・解除します。 |
| `String getLocalAddress()` | Returns local NIC addresses as a JSON array of uppercase hex byte strings, or `null` on `SocketException`.<br>ローカル NIC アドレス一覧を大文字 16 進文字列の JSON 配列で返します。 |

```javascript
console.log("Local NICs:", JSON.parse(capaiserver.getLocalAddress()));
console.log("Peers:", JSON.parse(capaiserver.getConnectedPeers()));
console.log("Stats:", JSON.parse(capaiserver.getStats()));
capaiserver.resetStats();
console.log("Last request:", capaiserver.lastRequest());
```

---

### 2. Notification Callbacks / 通知コールバック

Callbacks are validated by function name (`null` clears; invalid names log an error and clear). Notifications are queued (`QUEUE_MAX = 1024`, string cap `65,536` chars) and dispatched on the JavaFX thread once the page is loaded.

| Signature / シグネチャ | JS Callback Signature / 呼び出し引数 | Description / 説明 |
| :--- | :--- | :--- |
| `void setNotifyServerStart(String func)` | `func()` | Fired after the TCP bind succeeds.<br>待受ポートのバインド成功後に呼び出されます。 |
| `void setNotifyServerStop(String func)` | `func()` | Fired after the Netty session shuts down.<br>サーバー停止完了後に呼び出されます。 |
| `void setNotifyServerRequest(String func)` | `func(command, request, json)` | Fired for every parsed frame (`"AKATT"`, `"t"`, or `"SCANAK"`).<br>受信電文（`AKATT` / `t` / `SCANAK`）解析時に呼び出されます。 |
| `void setNotifyServerResponse(String func)` | `func(command, response)` | Fired when sending `"O"` (ACK) or `"N"` (NAK).<br>応答（`"O"` または `"N"`）送信時に呼び出されます。 |
| `void setNotifyServerError(String func)` | `func(errorCode, message)` | Fired on bind failures, oversized frames (`> 4,096` bytes), write failures, or Netty exceptions (`256` / `0x100`).<br>バインド失敗・異常フレーム・送信失敗・例外発生時に呼び出されます。 |
| `void setNotifyAkatt(String func)` | `func(unitNumber, status, view, json)` | Fired for valid `AKATT` frames.<br>正常な `AKATT` 受信時に呼び出されます。 |
| `void setNotifyBarcode(String func)` | `func(command, unitNumber, barcode, json)` | Fired when a valid non-abnormal single (`t`/`SCANAK`) or fully assembled multi-packet (`SCANAK`) barcode completes.<br>バーコード受信完了時（分割受信は結合完了時）に呼び出されます。 |
| `void setNotifyClientConnect(String func)` | `func(remoteAddress)` | Fired when a Link Box opens a TCP connection.<br>クライアント接続時に呼び出されます。 |
| `void setNotifyClientDisconnect(String func)` | `func(remoteAddress)` | Fired when a Link Box disconnects (also resets that peer's consecutive NAK counter).<br>クライアント切断時に呼び出されます（同時に連続 NAK カウンタをリセット）。 |

```javascript
capaiserver.setNotifyClientConnect("onPeerConnect");
capaiserver.setNotifyClientDisconnect("onPeerDisconnect");
capaiserver.setNotifyServerResponse("onServerResponse");

window.onPeerConnect = function (ip) { console.log("Connected:", ip); };
window.onPeerDisconnect = function (ip) { console.log("Disconnected:", ip); };
window.onServerResponse = function (cmd, reply) { console.log("Reply", cmd, "->", reply); };
```

---

## Incoming Frame Formats & Parsed JSON Schema / 受信電文・JSON 形式

* **Framing**: Raw-byte `0x0D` (`CR`) delimiter preserving MS932 half-width katakana and embedded `0x0A` bytes inside payloads; trailing `\r\n` between frames is tolerated (`4,096`-byte max frame size). Unrecognized frames are ignored.
* **Reply**: Valid frames receive `"O\r"`; malformed frames receive `"N\r"` (escalating to `"O\r"` on the Nth consecutive NAK when `maxNakRetries > 0`).
* **Supported Frames**:
  * `AKATT`: 13-char or 20-char `<view>` completion/status frame (`statusName`: `"NORMAL"`, `"CAN"`, `"ERROR"`). Clears any stale pending scan session for the same unit.
  * `t`: Single-packet barcode frame (MS932 payload up to 29 bytes) or 7-byte error frame.
  * `SCANAK`: Single-packet barcode frame (up to 30 bytes), error frame (13 bytes), or multi-packet sequence (`00` header + `01..NN` chunks with `retry=0`/`1` deduplication, abandoned-session replacement on a fresh `00` header, out-of-order rejection with `"N\r"`, post-completion retry ACK without duplicate `onBarcode`, and 5-minute TTL eviction).
* **Parsed Message JSON Fields** (`null` fields omitted): `errorCode`, `unitNumber`, `status`, `statusName`, `abnormal`, `view`, `remoteAddress`, `barcode`, `dataLength`, `rawDataHex`, `retry`, `multipart`, `sequence`, `finalSequence`, `totalLength`, `assembledBarcode`, `complete`.
* **Recovery & Reliability**: Rapid `closeLinkBoxServer()` → `openLinkBoxServer()` cycles are isolated per session so shutdown of an old session never interferes with a new session. `SO_KEEPALIVE` detects half-open links, write failures trigger `setNotifyServerError` and close the socket, and `lastError()` is always recorded even without JS callbacks.

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, TCP port in `50001..65535` (default `50021`).

```bash
mvn -B -pl CapAiServer -am test
mvn -B -pl CapAiServer -am package
```

* Deliverable: `CapAiServer/target/CapAiServer.jar`.
* **Licenses**: `capaiserver.licenses()` displays `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>`), **Netty** (`Apache-2.0`, `4.2.18.Final` shaded).
