# WebPlugins CapAiCommon (`capai-common`)

Shared Link Box III TCP protocol library, raw-byte client, response parser, enums, and `LinkBoxClientPlugin` base class for the CAP-AI plug-in suite (`CapAiClient`, `CapAiServer`).
CAP-AI プラグイン群（`CapAiClient` / `CapAiServer`）共通の Link Box III TCP プロトコルライブラリ・バイナリ対応クライアント・レスポンスパーサ・定数・`LinkBoxClientPlugin` 基底クラスです。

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

---

## Quick Java Usage / Java 使用例

```java
LinkBoxClient client = new LinkBoxClient();
client.addLinkBoxClientListener(new LinkBoxClientListener() {
    @Override public void startLinkBoxClient() {}
    @Override public void stopLinkBoxClient() {}
    @Override public void requestLinkBoxClient(String command, String request) {}
    @Override public void responseLinkBoxClient(String command, String response, Integer errorCode,
            String ipAddress, Integer unitNumber, Integer portNumber, Integer ipAddress1, String status) {}
    @Override public boolean prefersRichResponse() { return true; }
    @Override public void responseLinkBoxClient(LinkBoxResponse response) {
        System.out.println(response.getCommand() + " -> " + response.toJson());
    }
    @Override public void errorLinkBoxClient(int errorCode, String message) {
        System.err.printf("0x%X: %s%n", errorCode, message);
    }
});

client.setServerAddress("192.168.10.51");
client.setTimeout(3000);
if (client.start()) {
    client.cmdInitAK();
    client.cmdLightAK(1, 1001, "00123");
    LinkBoxResponse last = client.getLastResponse();
    client.stop();
} else {
    // Optional PortClose + reconnect
    client.reconnect(true);
}
```

---

## Public API Reference / 公開 API リファレンス (8 Public Types)

Package: `ken.mizoguch.webviewer.capai.common`

### 1. `LinkBoxClient` (`public final class LinkBoxClient`)
Raw-byte (`BufferedInputStream`/`BufferedOutputStream`, `0x0D` CR delimiter, `MAX_RESPONSE_LENGTH = 65536`, ISO-8859-1 framing + MS932 Shift_JIS encoding) TCP client with `TCP_NODELAY`, `SO_KEEPALIVE`, stale-response draining after timeout, single error notification on `IOException`, and automatic teardown on EOF / `IOException` / buffer overflow / `cmdReboot()` / self `cmdPortClose()`.

| Group / 分類 | Methods / メソッド |
| :--- | :--- |
| Config & State | `setServerAddress(...)` / `getServerAddress()`, `setConnectionPort(int)` / `getConnectionPort()`, `setConnectPort(int)` / `getConnectPort()` (`50001`), `setAdminPort(int)` / `getAdminPort()` (`50099`), `setTimeout(int)` / `getTimeout()`, `setConnectCloseDelayMs(int)` (`1000`), `setEcoModeWaitMs(int)` (`3000`), `setInitWaitMs(int)` (`100`), `setRebootWaitMs(int)` (`5000`), `setGetNumTimeoutMs(long)` (`600000`), `isRunning()`, `getLastResponse()`, `addLinkBoxClientListener(...)`, `removeLinkBoxClientListener(...)`, `exceptionCaught(Throwable)` |
| Port Admin (`50099`) | `cmdPortClose()`, `cmdPortClose(int port)`, `cmdGetPortInfo(int port)` |
| Session & Recovery | `start()`, `stop()`, `reconnect(boolean resetPorts)`, `cmdConnect()`, `cmdDisconnect()` |
| Init & Maintenance | `cmdInitialConfig(boolean, boolean)` (`@`), `cmdInitAK()`, `cmdForceInitAK()` (`#InitAK`), `cmdMnt()`, `cmdMnt(int ch)`, `cmdMnt(int ch, boolean on)`, `cmdMnt(String ch, boolean on)`, `cmdChkAK(int)`, `cmdForceChkAK(int)`, `cmdAddrAK(int)` |
| Auto-Response | `cmdSetAutoATT()`, `cmdClearAutoATT()` |
| Mode (Binary) | `cmdSet1AK(...)`, `cmdSet2AK1..3(...)` (RGB & composite), `cmdSet2AK4(...)`, `cmdSet2AK7(...)`, `cmdSet2AK9(...)` |
| Mode (ASCII) | `cmdSetM(...)` (RGB & composite), `cmdSetAm1..3(...)` (RGB & composite), `cmdSetAm4(...)`, `cmdSetAm7(...)`, `cmdSetAm9(...)` |
| Work Orders & Clear | `cmdLightAK(...)`, `cmdForceLightAK(...)` (`#LightAK`), `cmdSetLightAK1(...)`, `cmdSetL1(...)`, `cmdDemoAK(unit\|addr, view)`, `cmdClearAK(unit\|units\|addr)`, `cmdClearAKAddresses(addrs)`, `cmdClearAKByAcc(accNo)` |
| Batch / CapLight / Option | `cmdBD(addr, text)` (MS932 12 bytes), `cmdBDRaw(addr, byte[12])`, `cmdLightAN(unit\|addr, text)` (MS932 10 bytes), `cmdBayLamp(addr, on)`, `cmdDT(unit)` |
| BCR Interface | `cmdOpenIF(addr)`, `cmdCloseIF(addr)`, `cmdWatchIF(addr, interval)`, `cmdInitIF(addr, byte[]\|hexData)` (`%02X` length encoding) |
| Polling & Device Info | `cmdGetAK()`, `cmdGetAK(unit)`, `cmdGetAKByAcc(accNo)`, `cmdStartDev()` / `cmdStartDev(units)`, `cmdGetDev()`, `cmdGetDev2()`, `cmdGetNum()`, `cmdGetNum(ch)` |
| Exclusive Locks | `cmdLock`, `cmdUnLock`, `cmdGetLock`, `cmdClearLock` (unit, wildcard addr, or address list) |
| Errors, Log, Clock, Net & Raw | `cmdGetErrCode()`, `cmdClearErrCode()`, `cmdLogControl(enable)`, `cmdGetDate()`, `cmdSetDate(y,m,d)`, `cmdGetTime()`, `cmdSetTime(h,m,s)`, `cmdSyncDateTime()`, `cmdSetIPAddr(addr,mask,gw)`, `cmdResetIPAddr()`, `cmdSetHostAddr(list)`, `cmdResetHostAddr()`, `cmdReboot()`, `cmdRaw(cmd, frame)`, `cmdRawBytes(cmd, bytes)` |

### 2. `LinkBoxProtocol` (`public final class LinkBoxProtocol`)
Protocol constants (`DEFAULT_HOST`, default ports, limits, `CR`, `LF`, `REBOOT_PASSWORD`, `MS932`), `errorMessage(int)` lookup, validators (`formatUnit`, `validateAddress`, `formatAccNo`, `isValidView`, `formatView5`, `validateSet2AK9Pattern`, `validateChannel`), encoders (`encodeFixedShiftJis`, `parseHexBytes`, `toHex`, `hexIpToDotted`, `ipv4To12Digits`, `ledToRgb`, `encodeBinaryMode3`, `encodeAsciiMode6`, `encodeKeyByte`, `encodeKeyAscii8`, `encodeSet1AKDisplayByte`, `encodeSet1AKSpeedByte`), and state mappers (`unitStateName`, `workStatusName`).

### 3. `LinkBoxResponse` (`public final class LinkBoxResponse`)
Immutable parsed response model with nested value classes `WorkItem`, `LockInfo`, and `DeviceInfo`, plus `toJson()` (always includes `errorCode`, omits `null`/empty fields).

### 4. `LinkBoxResponseParser` (`public final class LinkBoxResponseParser`)
Parses Link Box III response frames including `@` version, `ChkAK`/`#ChkAK`, `BayLamp`, `GetAK` (`0x00`/`0x80`, `<view>`, multi-item blocks), `GetLock` (multi-entry), `GetDev`/`GetDev2`, `GetNum` (all/single CH + `GetDev` header quirk), `GetDate`/`GetTime`/`SetTime` (`GetTime00` quirk), `GetPortInfo`, `Connect`, `GetErrCode`, and `Reboot00<READY>`.

### 5. `LinkBoxClientListener` (`public interface LinkBoxClientListener extends EventListener`)
5-method listener interface plus `default boolean prefersRichResponse()` and `default void responseLinkBoxClient(LinkBoxResponse)`.

### 6. `LinkBoxClientPlugin` (`public abstract class LinkBoxClientPlugin extends PluginSupport implements LinkBoxClientListener`)
Reusable `WebViewerPlugin` base class with `PopupPolicy.SHARED`, `InstanceRegistry` multi-instance support, persistent listener registration (capturing `lastError()` even with no JS callbacks), `prefersRichResponse() == true`, `65,536`-char script response limit, `RGB:R:G:B` parsing, **`JsApi` facade (104 methods)**, and **`InstanceJsApi` facade (98 methods)**.

### 7. `LinkBoxEnums` (`public enum LinkBoxEnums`)
Link Box III error codes (`0x00`, `0x01`, `0x11`, `0x21..0x2B`, `0x32..0x39`, `0x53..0x5F`, `0x61..0x6B`, `0x71..0x7E`, `0x80`, `0x91..0x94`, `0xFB`, client codes `0x100..0x105`) and LED/SEG/BUZ/direction constants.

### 8. `CapAiSystemEnums` (`public enum CapAiSystemEnums`)
Bilingual EN (`0`) / JA (`1`) status and error descriptions aligned with `LinkBoxEnums` (dynamically follows `PluginI18n.isJapanese()` unless overridden via `setLang`).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+.

```bash
mvn -B -pl CapAiCommon -am test
mvn -B -pl CapAiCommon -am package
```

* Output: `CapAiCommon/target/capai-common-2026.10.11.jar` (unshaded).
* **Licenses**: Uses `Gson` (Apache-2.0, `<scope>provided</scope>` from DecoTofu).
