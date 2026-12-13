# WebPlugins CapAiServer

CAP-AI Link Box III asynchronous TCP server plug-in built on **Netty** (`4.2.18.Final`) and [`CapAiCommon`](../CapAiCommon/README.md), exposing `window.capaiserver` to `WebViewer` JavaScript.
**Netty**（`4.2.18.Final`）と [`CapAiCommon`](../CapAiCommon/README.md) 上に構築された Link Box III 受信用非同期 TCP サーバープラグインです（JavaScript グローバル名: `window.capaiserver`）。

---

## Overview / 概要

* **CapAiServer** (`CapAiServer.jar` in `web/plugins/`) listens for incoming Link Box III `AKATT` frames over TCP (default port `50021`, configurable range `50001..65535`) and exposes **22 methods** on `window.capaiserver` through an isolated **`JsApi` facade** as well as **16 methods** on each named child server handle (`InstanceJsApi`) created via `capaiserver.create(id)` / `capaiserver.create()`.
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `CapAiServer/target/CapAiServer.jar` into `<appDir>/web/plugins/CapAiServer.jar` (`Netty 4.2.18.Final`, `capai-common`, and `webviewer-plugin-kit` are shaded; `Gson` and `PluginApi` are provided by host `WebViewer`).
2. Configure the Link Box unit's host address to point to the host PC and allow each configured TCP port (`50001..65535`, default `50021`) through the firewall.
3. **`PopupPolicy.SHARED`**: Popup `WebViewer` windows share the parent server and child instances cleanly without transferring close ownership.
4. On `Worker.State.SUCCEEDED` for a trusted origin, `WebViewer` binds `window.capaiserver` and invokes `setup()`. On window shutdown, DecoTofu calls Java `close()`, stopping Netty for both the default server and all named child servers (`closeAll()`).

---

## Quick Start / 使用例

```javascript
window.onServerStart = function () {
    console.log("CapAiServer listening on port", capaiserver.getListenPort());
};

window.onServerRequest = function (command, request, jsonStr) {
    var data = JSON.parse(jsonStr); // null fields are omitted
    console.log("Incoming", command, "unit:", data.unitNumber, "status:", data.status, "view:", data.view);
};

window.onServerError = function (errorCode, message) {
    console.error("CapAiServer error 0x" + errorCode.toString(16) + ":", message);
};

function setup() {
    capaiserver.setNotifyServerStart("onServerStart");
    capaiserver.setNotifyServerRequest("onServerRequest");
    capaiserver.setNotifyServerError("onServerError");

    // Optional: configure port (50001..65535) BEFORE openLinkBoxServer()
    capaiserver.setListenPort(50021);
    capaiserver.openLinkBoxServer(); // starts asynchronously
    console.log("Server status:", JSON.parse(capaiserver.status()));
}
```

### Multi-Instance Usage / 複数待受ポートの使用例

```javascript
window.onSrv2Request = function (command, request, jsonStr) {
    console.log("Port 50022 incoming:", JSON.parse(jsonStr));
};

function setupMultipleServers() {
    var srv1 = capaiserver.create("lineA");
    var srv2 = capaiserver.create("lineB");

    srv1.setListenPort(50021);
    srv1.setNotifyServerRequest("onServerRequest");
    srv1.openLinkBoxServer();

    srv2.setListenPort(50022);
    srv2.setNotifyServerRequest("onSrv2Request");
    srv2.openLinkBoxServer();

    console.log("Active servers:", JSON.parse(capaiserver.list())); // ["lineA","lineB"]
}

function teardownServers() {
    capaiserver.remove("lineA"); // Stops lineA only
    capaiserver.closeAll();      // Stops all child servers and default capaiserver
}
```

---

## Function Reference / 関数リファレンス (22 `JsApi` methods / 16 `InstanceJsApi` methods)

### Multi-Instance Management (`capaiserver` only) / 複数インスタンス管理（`capaiserver` ルートのみ）

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `InstanceJsApi capaiserver.create()` | Creates a named server with an auto-generated ID (`"server-1"`, ...; max `64` instances, `null` on limit).<br>自動採番 ID で新規サーバーを生成します（上限 64 台）。 |
| `InstanceJsApi capaiserver.create(String id)` | Gets or creates a server by normalized ID (1..128 chars, trimmed, no control chars; `null` on invalid ID or limit). Idempotent across reloads.<br>指定 ID のサーバーを取得または新規生成します。 |
| `InstanceJsApi capaiserver.get(String id)` | Looks up an active child server handle by ID, or returns `null`. / ID で稼働中ハンドルを取得します。 |
| `Boolean capaiserver.has(String id)` | Returns `true` if `id` is registered. / 指定 ID の登録有無を返します。 |
| `String capaiserver.list()` | Returns registered child IDs as a JSON string array. / 登録済み ID 一覧を JSON 配列で返します。 |
| `Boolean capaiserver.remove(String id)` | Stops and removes the child server for `id`. / 指定 ID のサーバーを停止・削除します。 |
| `void capaiserver.closeAll()` | Stops all child servers and the default `capaiserver` instance. / 全子サーバーと既定インスタンスを停止します。 |
| `String <handle>.id()` | Available on child handles returned by `create()` / `get()`; returns its normalized ID.<br>子ハンドル（`InstanceJsApi`）でのみ利用でき、インスタンス ID を返します。 |

### Server Control & Diagnostics (`capaiserver` & child handles) / サーバー制御・診断

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void capaiserver.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`.<br>ライセンス一覧ダイアログを開きます。 |
| `String capaiserver.lastError()` | Returns most recent logged error message, or `null` if none.<br>直近のエラーメッセージ（なければ `null`）を返します。 |
| `String capaiserver.status()` | Returns JSON status snapshot `{"running", "listenPort", "localAddress", "lastError"}` (plus `"instances"` array on root `capaiserver`, and `"id"` on child handles).<br>稼働状態・待受ポート・ローカル NIC・最新エラーを JSON で返します（ルートでは `instances`、子ハンドルでは `id` を含みます）。 |
| `Boolean capaiserver.isLinkBoxServerRunning()` | Returns `true` or `false` (**never `null`**). / サーバーが稼働中かどうかを返します。 |
| `Integer capaiserver.getListenPort()` | Returns configured listen port (`50021` default, **never `null`**).<br>現在の待受ポート番号（既定 `50021`）を返します。 |
| `Boolean capaiserver.setListenPort(int port)` | Sets listen port (`50001..65535`). Returns `true` if updated, `false` if outside `50001..65535`, or **`null` if already running**.<br>待受ポートを設定します（`50001..65535` 範囲外は `false`、稼働中は `null`）。 |
| `Boolean capaiserver.openLinkBoxServer()` | Starts the Netty server asynchronously on a background `Service` thread and returns `true` (**or `null` if already running**). Socket bind failures report asynchronously via `setNotifyServerError`.<br>Netty サーバーを非同期起動します（既稼働時は `null`、バインド失敗はエラー通知へ報告）。 |
| `Boolean capaiserver.closeLinkBoxServer()` | Stops the Netty server and worker loops, returning `true` (**or `null` if not running**).<br>待受サーバーを停止します（停止中は `null`）。 |
| `void capaiserver.close()` | Stops only that server instance (default or child) and clears its notification callbacks without affecting other registered child instances (`capaiserver.closeAll()` stops everything).<br>そのサーバー自身と通知コールバックのみを停止・解除します（他の子サーバーには影響しません）。 |
| `String capaiserver.getLocalAddress()` | Returns JSON array of **uppercase hex-encoded byte strings** for local NICs (e.g. `["7F000001","C0A80A0A"]`), or `null` on `SocketException`.<br>ローカル NIC IP アドレス一覧を大文字 16 進文字列配列で返します。 |
| `void capaiserver.setNotifyServerStart(String func)` | Registers/clears JS start callback (`null` clears). / サーバー起動通知を設定します。 |
| `void capaiserver.setNotifyServerStop(String func)` | Registers/clears JS stop callback (`null` clears). / サーバー停止通知を設定します。 |
| `void capaiserver.setNotifyServerRequest(String func)` | Registers/clears JS request callback (`null` clears). / 受信通知を設定します。 |
| `void capaiserver.setNotifyServerResponse(String func)` | Registers/clears JS response callback (`null` clears). / 応答通知を設定します。 |
| `void capaiserver.setNotifyServerError(String func)` | Registers/clears JS error callback (`null` clears). / エラー通知を設定します。 |

---

## Protocol Framing & Notifications / 電文処理・通知コールバック

### Wire Framing Behavior / フレーム解析仕様
* Incoming TCP frames are delimited by CR (`0x0d`, stripped) with LF (`0x0a`) ignored, capped at **`4,096` bytes** (oversized frames trigger error `"LinkBox frame exceeds maximum length"` and close the channel).
* Only **`"AKATT"`-prefixed frames** are processed:
  * Valid 13-char or 20-char `"AKATT"` frames reply `"O\n"` (or `"N\n"` on numeric parse error) and fire `ServerRequest` + `ServerResponse`.
  * Malformed `"AKATT"`-prefixed frames reply `"N\n"` and fire `ServerRequest` (with unparsed fields omitted) + `ServerResponse`.
  * Frames not starting with `"AKATT"` are silently ignored.

### Notification Callback Signatures / 通知コールバック引数
Validated by `ScriptFunction`, queued via `ScriptNotifier` (`QUEUE_MAX = 1024`, string cap `4,096` chars), and dispatched on the FX thread after `Worker.State.SUCCEEDED`.

| Setter / 登録メソッド | JS Callback Signature / 呼び出し仕様 |
| :--- | :--- |
| `setNotifyServerStart(func)` | `func()` *(fires when background `Service` task starts, before bind finishes)* |
| `setNotifyServerStop(func)` | `func()` *(fires in `finally` after Netty loops shut down)* |
| `setNotifyServerRequest(func)` | `func(command, request, json)` *(3 strings; `command` = `"AKATT"`, `request` = raw frame)* |
| `setNotifyServerResponse(func)` | `func(command, response)` *(`command` = `"AKATT"`, `response` = `"O"` or `"N"`)* |
| `setNotifyServerError(func)` | `func(errorCode, message)` *(`errorCode` = `256` / `0x100` `ERROR_EXCEPTION`, `message` = string)* |

* **`json` Schema in `setNotifyServerRequest`** (`Gson` omits `null` values):
  * `"errorCode"` (number parsed from hex `request[5..7)`), `"unitNumber"` (number parsed from decimal `request[7..11)`), `"status"` (number parsed from hex `request[11..13)`), `"view"` (5-char string `request[14..19)` on 20-char frames only).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, available TCP port in `50001..65535` (default `50021`).

```bash
mvn -B -pl CapAiServer -am package
mvn -B -pl CapAiServer -am test
```

* Deliverable: `CapAiServer/target/CapAiServer.jar`.
* **Licenses**: `capaiserver.licenses()` displays `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu) and **Netty** (`Apache-2.0`, `4.2.18.Final` shaded alongside `capai-common` and `webviewer-plugin-kit`).
