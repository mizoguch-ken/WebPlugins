# WebPlugins

Modular plug-ins and shared libraries for the `WebViewer` in [DecoTofu](https://github.com/mizoguch-ken/DecoTofu) (`2026.10.11`, Java 21).
[DecoTofu](https://github.com/mizoguch-ken/DecoTofu) の `WebViewer` 向けモジュラープラグインおよび共通サポートライブラリ群（バージョン `2026.10.11`、Java 21 対応）です。

---

## Table of Contents / 目次

- [Overview / 概要](#overview--概要)
- [Modules / モジュール一覧](#modules--モジュール一覧)
- [Installation & Host Lifecycle / 導入とライフサイクル](#installation--host-lifecycle--導入とライフサイクル)
- [Security, Sandboxing & Stability Design / セキュリティ・サンドボックス・安定性設計](#security-sandboxing--stability-design--セキュリティサンドボックス安定性設計)
- [Internationalization & Theme Sync / 多言語対応・テーマ同期](#internationalization--theme-sync--多言語対応テーマ同期)
- [Build, Dependencies & Test / ビルド・依存ライブラリ・テスト](#build-dependencies--test--ビルド依存ライブラリテスト)
- [Licenses / ライセンス](#licenses--ライセンス)

---

## Overview / 概要

* **WebPlugins** comprises **14 shaded plug-in modules** and **4 unshaded support libraries** built cleanly as Maven submodules ([pom.xml](pom.xml)).
* **WebPlugins** は **14 個の shaded プラグインモジュール** と **4 個の共通サポートライブラリ** で構成されています（[pom.xml](pom.xml)）。
* DevTools (`Dbg` / `window.dbg`) has been integrated directly into [DecoTofu](https://github.com/mizoguch-ken/DecoTofu) as a built-in feature.
  * 開発者ツール（`Dbg` / `window.dbg`）は [DecoTofu](https://github.com/mizoguch-ken/DecoTofu) 本体へ組み込まれました。
* Every plug-in exposes a dedicated **`JsApi` facade** to trusted page JavaScript under `window.<objectName>`, keeping host lifecycle callbacks (`initialize`, `state`, `close`, `stage`, etc.) isolated from scripts, participating explicitly in popup windows via **`WebViewerPlugin.PopupPolicy`**, and providing **`<plugin>.licenses()`** (plus **`lastError()`** / **`status()`** diagnostics across the plug-in suite; `CapAiClient`, `CapAiServer`, `NcSim`, and `Serial` additionally support arbitrary named instances via **`create(id)` / `create()` / `get(id)` / `has(id)` / `list()` / `remove(id)` / `closeAll()`**).
* 各プラグインは専用の **`JsApi` ファサード** を通じて信頼済みページの `window.<オブジェクト名>` へ安全に API を公開し、ホスト用メソッドをスクリプトから隔離します。また **`PopupPolicy`** によるポップアップ分離・共有制御および **`licenses()`**（さらに **`lastError()`** / **`status()`** 診断）を備えています（`CapAiClient`・`CapAiServer`・`NcSim`・`Serial` は **`create(id)` / `create()` / `get(id)` / `has(id)` / `list()` / `remove(id)` / `closeAll()`** による複数インスタンス生成にも対応しています）。

---

## Modules / モジュール一覧

### Plug-ins / プラグイン (14 Shaded Modules)

Built as self-contained shaded JARs (`<Module>/target/<Module>.jar`, no version suffix in filename) and deployed into `DecoTofu`'s `web/plugins/` folder.

| Module / モジュール | Deliverable JAR / 成果物 JAR | JS Object / JS オブジェクト | `PopupPolicy` | Capabilities / 概要 | README |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **CapAiClient** | `CapAiClient.jar` | `capaiclient` | `SHARED` | CAP-AI Link Box III TCP client (multi-instance via `create(id)`) / Link Box クライアント（複数台接続対応） | [CapAiClient](CapAiClient/README.md) |
| **CapAiServer** | `CapAiServer.jar` | `capaiserver` | `SHARED` | CAP-AI Link Box TCP server (Netty `4.2.18.Final`, multi-instance via `create(id)`) / Link Box サーバー（複数待受対応） | [CapAiServer](CapAiServer/README.md) |
| **Db** | `Db.jar` | `db` | `ISOLATED` | Local-origin-gated JDBC database client & parameterized queries / JDBC 接続・SQL 実行 | [Db](Db/README.md) |
| **File** | `File.jar` | `file` | `ISOLATED` | Sandboxed local file, directory, Base64, streaming reader/writer & file dialogs / Web 配下ファイル操作 | [File](File/README.md) |
| **Ftp** | `Ftp.jar` | `ftp` | `ISOLATED` | FTP & explicit/implicit FTPS client (Apache Commons Net) / FTP・FTPS クライアント | [Ftp](Ftp/README.md) |
| **NcSim** | `NcSim.jar` | `ncsim` | `ISOLATED` | Multi-template NC simulator, mutual converter (Fanuc/ISO/Siemens/Heidenhain/Okuma/HOMAG/Biesse/SCM), virtual controller & 2D/3D viewer (`create(id)`) / マルチNCシミュレータ・相互変換・仮想コントローラ・2D/3D ビューア | [NcSim](NcSim/README.md) |
| **Jasper** | `Jasper.jar` | `jasper` | `ISOLATED` | Local-origin-gated & filter-hardened JasperReports compiler, renderer, printer & exporter / JasperReports 帳票生成・印刷 | [Jasper](Jasper/README.md) |
| **Llm** | `Llm.jar` | `llm` | `ISOLATED` | Local `LlmCore` Transformer, 3-tier CLS continual learning & memory, multi-provider SSE remote APIs, sessions, RAG & tasks / ローカル LLM・継続学習・RAG・外部 API | [Llm](Llm/README.md) |
| **Office** | `Office.jar` | `office` | `ISOLATED` | Sandboxed `.xlsx`/`.xlsm`/`.xls`(RO) / `.docx`/`.docm` / `.pptx`/`.pptm`, CSV, Agile encryption, VBA macro inspection/COM automation, templates & 41 `office_*` tools (`Apache POI`) / Excel・Word・PowerPoint 操作・暗号化・VBA マクロ・テンプレート・41種ツール | [Office](Office/README.md) |
| **OnlineArt** | `OnlineArt.jar` | `onlineArt` | `SHARED` | Online Art RS-232/485 relay & register serial link (`nrjavaserial`) / オンラインアート通信リンク | [OnlineArt](OnlineArt/README.md) |
| **Printer** | `Printer.jar` | `printer` | `ISOLATED` | Multi-page JavaFX Print API controller for text, files, images & WebView pages / テキスト・画像・Web 印刷 | [Printer](Printer/README.md) |
| **Serial** | `Serial.jar` | `serial` | `SHARED` | Serial port communication (`nrjavaserial`, multi-instance via `create(id)`, shareable with `OnlineArt`) / シリアルポート通信（複数ポート対応） | [Serial](Serial/README.md) |
| **WebAuto** | `WebAuto.jar` | `webauto` | `ISOLATED` | Dual-backend browser automation (`WebView` + Chrome/Edge CDP), workflows & LLM agent / Web 自動操作・定型フロー・自律エージェント | [WebAuto](WebAuto/README.md) |
| **WebCam** | `WebCam.jar` | `webcam` | `SHARED` | Camera capture, Base64/DataURL/Blob conversion & theme-aware preview window (`JavaCV`) / カメラ撮影・プレビュー | [WebCam](WebCam/README.md) |

### Support Libraries / サポートライブラリ (4 Unshaded Modules)

Unshaded plain JARs. `PluginApi` is supplied by the host `WebViewer` (`<scope>provided</scope>`); the remaining libraries are shaded into plug-ins that use them. Never place library JARs directly into `web/plugins/`.

| Module / モジュール | Artifact JAR / 成果物 JAR | Used By / 使用先 | Description / 概要 | README |
| :--- | :--- | :--- | :--- | :--- |
| **PluginApi** | `webviewer-plugin-api-2026.10.11.jar` | Host `WebViewer` & all plug-ins | `WebViewerPlugin` interface (`jsApi()`, `PopupPolicy`, `isLocalOrigin()`, locale/theme hooks) / ホスト・プラグイン契約 | [PluginApi](PluginApi/README.md) |
| **PluginKit** | `webviewer-plugin-kit-2026.10.11.jar` | All plug-ins (shaded) | 11 helpers: `PluginSupport`, `ServiceSupport`, `HostRef`, `InstanceRegistry`, `SandboxPath`, `ScriptFunction`, `ScriptValue`, `ScriptNotifier`, `LicenseDialog`, `PluginI18n`, `PluginTheme` / 共通基底・インスタンス管理・セキュリティ・UI・通知キット | [PluginKit](PluginKit/README.md) |
| **CapAiCommon** | `capai-common-2026.10.11.jar` | `CapAiClient`, `CapAiServer` (shaded) | `LinkBoxClient`, `LinkBoxClientPlugin`, `LinkBoxClientListener`, `LinkBoxEnums`, `CapAiSystemEnums` / CAP-AI 共通クライアント | [CapAiCommon](CapAiCommon/README.md) |
| **LlmCore** | `llm-core-2026.10.11.jar` | `Llm` (shaded) | Zero-dependency pure Java 21 Transformer, `MemoryBank`, `ContinualLearner`, `LMC2` weights / 純粋 Java 21 LLM コア | [LlmCore](LlmCore/README.md) |

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Create `web/plugins/` inside DecoTofu's `web/` directory and copy the desired `<Module>/target/<Module>.jar` files into `web/plugins/` (never copy unshaded `*-<version>.jar` artifacts).
   * DecoTofu の `web/plugins/` ディレクトリに `<Module>/target/<Module>.jar`（shaded JAR）を配置します（unshaded 版 `*-<version>.jar` は配置しないでください）。
2. **External Driver / Optional Library Rules**:
   * **Db**: Place JDBC driver JARs anywhere inside `web/` (e.g. `web/plugins/lib/postgresql.jar`) and pass the relative path to `db.connect(...)` or `db.connectWithLibraries(...)`. Requires a trusted local `file://` page under `web/` (`isLocalOrigin()`).
   * **Jasper**: To enable `jasper.pdf(path)`, declare `jasperreports-pdf` (and any custom font extension JARs) in [Jasper/pom.xml](Jasper/pom.xml) so Maven Shades it into `Jasper.jar`.
   * **Serial & OnlineArt (`SharedPluginLibraries`)**: DecoTofu loads `nrjavaserial` through a shared parent classloader so `OnlineArt` (`onlineArt.setSerialPort(serial.getSerialPort())`) and `Serial` share the same `SerialPort` classes and native binary safely.
   * **Host-Supplied Dependencies**: `Gson` (`2.14.0`) and `PluginApi` (`2026.10.11`) are `<scope>provided</scope>` and supplied by `DecoTofu` at runtime. `WebCam` additionally requires `javafx.swing` in the JDK.
3. **Lifecycle**:
   * Main window: `WebViewer` calls `initialize(this)` once, forwards `WebEngine` state transitions (`state(...)`), binds `plugin.jsApi()` onto `window.<functionName>` on trusted origins when `SUCCEEDED`, invokes `setup()` in JS, and calls Java `close()` on shutdown.
   * Popup windows: Governed per plug-in by `popupPolicy()` (`SHARED` shares the parent instance; `ISOLATED` constructs and owns an independent plug-in instance).

---

## Security, Sandboxing & Stability Design / セキュリティ・サンドボックス・安定性設計

* **`JsApi` Facade Encapsulation**: Every plug-in implements `WebViewerPlugin.jsApi()`, exposing only intentional scripting methods to `window.<functionName>` while keeping `initialize`, `state`, `close`, and host handles private.
  * **`JsApi` カプセル化**: 全プラグインが `jsApi()` を実装し、ライフサイクル管理メソッドやホスト参照をスクリプトから隠蔽しています。
* **Local-Origin Enforcement (`isLocalOrigin()`)**: High-privilege plug-ins that dynamically load code, deserialize templates, drive desktop Office COM automation, or access network/hardware resources (**`Db`** driver JARs & queries; **`Jasper`** `.jrxml` / `.jasper` templates + `ObjectInputFilter` allowlist deserialization; **`Office`** desktop COM macro execution/injection, PDF/format conversion & printing; **`CapAiClient`**, **`CapAiServer`**, **`Ftp`**, **`Serial`**, and **`WebCam`**) reject calls when displayed in a remote/HTTP(S) page unless explicitly opted in via `-Ddecotofu.<plugin>.allowRemoteOrigin=true` (`capai`, `capaiserver`, `db`, `ftp`, `jasper`, `office`, `serial`, `webcam`).
  * **ローカルオリジン限定ガード (`isLocalOrigin()`)**: JDBC ドライバ動的ロード・クエリ実行（`Db`）、レポートテンプレート・デシリアライズ処理（`Jasper`、`ObjectInputFilter` ホワイトリスト併用）、デスクトップ Office COM マクロ実行・注入・PDF変換・印刷（`Office`）、およびネットワーク／ハードウェア資源へアクセスするプラグイン（`CapAiClient`、`CapAiServer`、`Ftp`、`Serial`、`WebCam`）は、ローカル `file://` ページ以外では拒否されます（明示許可は `-Ddecotofu.<plugin>.allowRemoteOrigin=true`）。
* **Path Sandboxing (`SandboxPath`)**: File paths in `File`, `Ftp` (local paths), `NcSim`, `Jasper`, `Llm`, `Office`, `Printer`, and `WebAuto` canonicalize and verify ancestor symlinks so traversal (`..`) outside `webPath()` is blocked.
  * **パスサンドボックス (`SandboxPath`)**: `webPath()` 外へのアクセスやシンボリックリンク脱出を防止します。
* **JavaScript Injection Prevention (`ScriptFunction` & `ScriptValue`)**: Callback names in `setNotify*` / `onEvent` must match strict JS identifier paths (`ScriptFunction.isValid`), and string payloads are escaped and length-bounded (`ScriptValue`).
* **Bounded Queues & Payloads**:
  * `ScriptNotifier`: `1,024` queued FX callbacks (`DRAIN_BATCH_MAX = 64` per batch)
  * `Serial`: `65,536`-byte receive queue
  * `File`: `8 Mi` chars text / `16 MiB` Base64 binary; `Ftp`: `16 Mi` chars text / `128 MiB` binary; `Printer`: `4 MiB` text file / `32 MiB` image file.

---

## Internationalization & Theme Sync / 多言語対応・テーマ同期

* **Bilingual Support (`en` / `ja`)**: All modules (`PluginKit`, `CapAiCommon`, `LlmCore`, and all 14 plug-ins) ship UTF-8 English and Japanese bundles (`PluginI18n`), resolving `-Ddecotofu.language`, `WebViewerPlugin.locale()`, and OS display locale. Runtime updates dispatch via `onLanguageChanged(Locale)` (`LicenseDialog`, `NcSim` viewer, `WebCam` window, `WebAuto`).
* **Light / Dark Theme Sync (`PluginTheme`)**: `PluginTheme` provides built-in `plugin-light.css` and `plugin-dark.css` stylesheets and synchronizes open `LicenseDialog`s, `NcSim` viewer, `WebCam` preview stage, and `WebAuto` via `WebViewerPlugin.onThemeChanged(String)`.

---

## Build, Dependencies & Test / ビルド・依存ライブラリ・テスト

* **Requirements**: JDK **21+** (with JavaFX modules `javafx.base`, `javafx.controls`, `javafx.graphics`, `javafx.web`, plus `javafx.swing` for `WebCam`) and Apache Maven **3.8+**.

```bash
# Build all libraries and shaded plug-in JARs / 全モジュールビルド
mvn -B package

# Run full unit test suite / 全ユニットテスト実行
mvn -B test

# Build a single plug-in with reactor dependencies / 個別プラグインのみビルド
mvn -B -pl Db -am package
```

### Key Dependency Versions ([pom.xml](pom.xml))

| Library | Version | Used By |
| :--- | :--- | :--- |
| Gson *(host `provided`)* | `2.14.0` | Plug-ins & `CapAiCommon` |
| JUnit Jupiter *(test)* | `5.14.4` | All modules |
| Netty | `4.2.18.Final` | `CapAiServer` |
| Apache POI (`poi`, `poi-ooxml`) | `6.0.0` | `Office` |
| Apache Commons Net | `3.13.0` | `Ftp` |
| nrjavaserial | `5.2.1` | `Serial`, `OnlineArt` |
| JasperReports (`jasperreports`, `jasperreports-json`) | `7.0.8` | `Jasper` |
| SLF4J API *(runtime)* | `2.0.19` | `Db` (for JDBC drivers) |
| JavaCV / JavaCPP | `1.5.14` | `WebCam` |
| OpenBLAS (`org.bytedeco:openblas`) | `0.3.34-1.5.14` | `WebCam` |
| OpenCV (`org.bytedeco:opencv`) | `4.14.0-1.5.14` | `WebCam` |
| VideoInput (`org.bytedeco:videoinput`) | `0.200-1.5.9` | `WebCam` |

*Hardware tests (e.g. live camera tests in `WebCam`) are guarded and skipped unless explicitly activated (e.g. `mvn -B -pl WebCam test -Dwebcam.device=0`).*

---

## Licenses / ライセンス

* **WebPlugins Author Code**: All rights and copyright reserved by the author (`mizoguch-ken`).
  * **WebPlugins 独自コード**: 著作権は作者（`mizoguch-ken`）に留保されます。
* **Third-Party Libraries**: Each plug-in exposes `<plugin>.licenses()`, opening `LicenseDialog` with its bundled `licenses.txt`. Support modules (`PluginApi`, `PluginKit`, `CapAiCommon`, `LlmCore`) bundle no third-party binaries of their own. See each module's `README.md` for exact bundled dependencies and licenses.
