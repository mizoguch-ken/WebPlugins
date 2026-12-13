# WebPlugins CapAiCommon (`capai-common`)

Shared Link Box III TCP protocol client, enums, and `LinkBoxClientPlugin` base class for the CAP-AI plug-in suite (`CapAiClient`, `CapAiServer`).
CAP-AI プラグイン群（`CapAiClient` / `CapAiServer`）共通の Link Box III TCP ソケット通信クライアント・プロトコル定数・`LinkBoxClientPlugin` 基底クラスを提供するライブラリです。

---

## Overview / 概要

* **CapAiCommon** (`ken.mizoguch:capai-common:2026.10.11`) builds as a plain unshaded JAR (`CapAiCommon/target/capai-common-2026.10.11.jar`). Do **not** place it in `web/plugins/`; each CAP-AI plug-in shades `CapAiCommon` into its own deliverable JAR.
* *CAP-AI System is a product of Sekisui Jushi CAP-AI System Co., Ltd. / CAP-AI System は積水樹脂キャップアイシステム株式会社の製品です。*

---

## Module & Dependencies / モジュール・依存関係

* **Artifact**: `ken.mizoguch:capai-common:2026.10.11`
* **Java Module**: `ken.mizoguch.webviewer.capai.common`
  * `exports ken.mizoguch.webviewer.capai.common;`
  * `requires transitive ken.mizoguch.webviewer.plugin.api;`
  * `requires transitive ken.mizoguch.webviewer.plugin.kit;`
  * `requires javafx.base;`, `requires javafx.graphics;`, `requires javafx.web;`, `requires java.desktop;`
  * `requires com.google.gson;` *(host-supplied `<scope>provided</scope>`)*
* Note: The TCP test server belongs to [`CapAiServer`](../CapAiServer/README.md), not `CapAiCommon`.

---

## Public API Reference / 公開 API リファレンス (All 5 Public Types)

Package: `ken.mizoguch.webviewer.capai.common`

### 1. `LinkBoxClient` (`public final class LinkBoxClient`)
TCP/UTF-8 CR-delimited (`\r`) protocol client for CAP-AI Link Box III.

* **Ports & Framing / 通信ポート・電文**:
  * **Port `50001`**: Initial `Connect` handshake (`30 s` TCP connect timeout, reads negotiated work-order hex port, sleeps `1,000 ms`).
  * **Port `50099`**: Port-admin commands `cmdPortClose()` / `cmdPortClose(int)` / `cmdGetPortInfo(int)` (work even while stopped; `5 s` connect timeout).
  * **Negotiated Work-Order Port** (e.g. `50011`–`50014`): Opened by `start()` with `3,000 ms` eco-mode wake sleep; all frames end with `\r` (max `8,192` chars per response line).
* **Concurrency**: `sendRequest(...)` and `checkResponse(...)` are `synchronized`; `serverAddress_`, `clientPort_`, `clientTimeout_`, and `isRunning_` are `volatile`. Lifecycle calls (`start()`, `stop()`) and listener registration are not safe against concurrent callers.

| Group / 分類 | Public Methods / 公開メソッド |
| :--- | :--- |
| Constructor & Listeners | `LinkBoxClient()`, `addLinkBoxClientListener(LinkBoxClientListener)`, `removeLinkBoxClientListener(LinkBoxClientListener)` |
| State & Config | `isRunning()`, `setServerAddress(InetAddress\|String\|byte,byte,byte,byte)`, `getServerAddress()`, `getConnectionPort()`, `setConnectionPort(int)`, `getTimeout()`, `setTimeout(int)` (`ms`, `0` = infinite) |
| Lifecycle & Error | `start()`, `stop()`, `exceptionCaught(Throwable)` |
| Port Admin (stopped OK) | `cmdPortClose()`, `cmdPortClose(int port)`, `cmdGetPortInfo(int port)` |
| Connection & Maintenance | `cmdConnect()`, `cmdDisconnect()`, `cmdInitAK()`, `cmdMnt()`, `cmdMnt(int ch)`, `cmdAddrAK(int unit)` |
| Auto-Response & Work Indication | `cmdSetAutoATT()`, `cmdClearAutoATT()`, `cmdGetAK()`, `cmdStartDev(List<Integer>)`, `cmdDemoAK(int unit, String view)`, `cmdClearAK(int unit\|List<Integer>)` |
| `cmdSetL1` Overloads (4) | RGB single & `List<Integer>/<String>` overloads; Composite LED single & `List<Integer>/<String>` overloads (`accNumber`, normal & answer `Direction`/`Led*`/`Seg`/`Buz`, `unit`, `view`) |
| Lock, Error & IP Config | `cmdLock(unit)`, `cmdUnLock(unit)`, `cmdGetLock(unit)`, `cmdClearLock(unit)`, `cmdGetErrCode()`, `cmdClearErrCode()`, `cmdSetIPAddr(address, mask, gateway)`, `cmdSetHostAddr(List<String>)`, `cmdReboot()` (`5,000 ms` sleep) |

### 2. `LinkBoxClientListener` (`public interface LinkBoxClientListener extends EventListener`)
* `startLinkBoxClient()`, `stopLinkBoxClient()`, `requestLinkBoxClient(command, request)`, `responseLinkBoxClient(command, response, errorCode, ipAddress, unitNumber, portNumber, ipAddress1, status)`, `errorLinkBoxClient(errorCode, message)`.

### 3. `LinkBoxClientPlugin` (`public abstract class LinkBoxClientPlugin extends PluginSupport implements LinkBoxClientListener`)
Reusable `WebViewerPlugin` base class for Link Box clients with `PopupPolicy.SHARED`, bilingual `PluginI18n` error reporting, `lastError()`/`status()` diagnostics, multi-instance registry management via `InstanceRegistry` (`create()`, `create(id)`, `get(id)`, `has(id)`, `list()`, `remove(id)`, `closeAll()`), a nested **`JsApi` facade** (47 public JS methods), and a child **`InstanceJsApi` facade** (41 public JS methods including `id()`). Concrete subclass [`CapAiClient`](../CapAiClient/README.md) supplies `functionName()` (`"capaiclient"`) and `licenses()`. See [`CapAiClient`](../CapAiClient/README.md) for the complete JS reference.

### 4. `LinkBoxEnums` (`public enum LinkBoxEnums`)
Protocol/client error codes (`0x00`, `0x21..0xFB`, `0x100..0x105`) and LED/display hex constants (`DIRECTION_*`, composite `LED_*`, discrete `LEDR_*`/`LEDG_*`/`LEDB_*`, `SEG_*`, `BUZ_*`). Methods: `int getNumber()`, `String getString()`.

### 5. `CapAiSystemEnums` (`public enum CapAiSystemEnums`)
Bilingual English (`0`) / Japanese (`1`) status and error descriptions aligned with `LinkBoxEnums`. Methods: `void setLang(int)`, `String toString()`.

---

## Java Usage Example / Java 使用例

```java
import ken.mizoguch.webviewer.capai.common.*;

LinkBoxClient client = new LinkBoxClient();
client.setServerAddress("192.168.10.51");
client.setTimeout(3000);
if (client.start()) {
    client.cmdInitAK();
    client.cmdSetL1(1,
        LinkBoxEnums.DIRECTION_UP, LinkBoxEnums.LED_GREEN, LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF,
        LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_NO_CHANGE, LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF,
        1, "12345");
    client.stop();
}
```

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+.
* **Build & Test**:

```bash
mvn -B -pl CapAiCommon -am package
mvn -B -pl CapAiCommon -am test
```

* Output: `CapAiCommon/target/capai-common-2026.10.11.jar` (unshaded).
* **Licenses**: Uses `Gson` (Apache-2.0, `<scope>provided</scope>` from DecoTofu); no third-party code is shaded directly into `CapAiCommon`.
