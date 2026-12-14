# WebPlugins PluginApi (`webviewer-plugin-api`)

Host-to-plug-in contract (`WebViewerPlugin`) connecting `DecoTofu` `WebViewer` with external and built-in plug-ins.
`DecoTofu` の `WebViewer` とすべてのプラグインをつなぐ `WebViewerPlugin` インターフェースを定義するモジュールです。

---

## Overview / 概要

* **PluginApi** (`webviewer-plugin-api`) defines the `ken.mizoguch.webviewer.plugin.WebViewerPlugin` interface, the `PopupPolicy` enum, `JsApi` facade binding (`jsApi()`), origin locality (`isLocalOrigin()`), and live localization/theme synchronization hooks (`locale()`, `onLanguageChanged()`, `theme()`, `themeStylesheetUrl()`, `onThemeChanged()`).
* It builds as a plain library JAR (`webviewer-plugin-api-2026.10.11.jar`). Never place it in `web/plugins` or shade it into a plug-in JAR: `WebViewer` loads plug-ins with itself as parent classloader, so both host and plug-in must share the same `WebViewerPlugin` interface (`<scope>provided</scope>`).
* 通常のライブラリ JAR であり、`web/plugins` への配置やプラグインへの shade は禁止です（`<scope>provided</scope>` としてホスト側の同一クラス定義を共有します）。

---

## Module & Maven Dependency / モジュールと Maven 設定

* **Artifact**: `ken.mizoguch:webviewer-plugin-api:2026.10.11`
* **Java Module**: `ken.mizoguch.webviewer.plugin.api`
  * `exports ken.mizoguch.webviewer.plugin;`
  * `requires javafx.base;` *(non-transitive)*
  * `requires transitive javafx.graphics;` *(propagates `Stage`, `Image`)*
  * `requires transitive javafx.web;` *(propagates `WebEngine`)*
* Because `javafx.base` is not `transitive`, plug-ins overriding `state(Worker.State)` must declare `requires javafx.base;` (or depend on `PluginKit`, which requires `javafx.base` transitively).

```xml
<dependency>
    <groupId>ken.mizoguch</groupId>
    <artifactId>webviewer-plugin-api</artifactId>
    <version>2026.10.11</version>
    <scope>provided</scope>
</dependency>
```

---

## Interface Reference / インターフェース仕様 (`WebViewerPlugin`)

Package: `ken.mizoguch.webviewer.plugin`

### `WebViewerPlugin.PopupPolicy` Enum

| Value / 定数 | Behavior in Popup `WebViewer` Windows / ポップアップウィンドウでの動作 |
| :--- | :--- |
| **`ISOLATED`** | Calls `createPopupInstance()` to construct a dedicated plug-in instance owned and closed by the popup window (used by `Db`, `File`, `Ftp`, `Jasper`, `Llm`, `Printer`, `WebAuto`, plus DecoTofu's built-in `Dbg`).<br>ポップアップごとに `createPopupInstance()` で独立インスタンスを生成・終了時に解放します。 |
| **`SHARED`** *(default)* | Reuses the parent window's plug-in instance without transferring close ownership (`CapAi*`, `OnlineArt`, `Serial`, `WebCam`).<br>親ウィンドウのインスタンスを共有し、クローズ所有権は移譲しません。 |
| **`NONE`** | Excludes the plug-in from popup windows.<br>ポップアップウィンドウからは除外されます。 |

### Lifecycle, Facade & Popup Methods Implemented by the Plug-in / プラグイン実装メソッド

| Signature / シグネチャ | Behavior / 仕様 |
| :--- | :--- |
| `String functionName()` | Returns property name under `window` where `jsApi()` is bound (`null`/empty skips JS binding). May be called before `initialize(...)`.<br>`window.<functionName>` として公開する名前を返します（`null`/空文字は未登録）。 |
| `void initialize(WebViewerPlugin webViewer)` | Called once on the FX Application Thread after instantiation, providing the host handle.<br>FX スレッド上で 1 度呼ばれ、ホスト参照を受け取ります。 |
| `void state(javafx.concurrent.Worker.State state)` | Called on the FX Application Thread when `WebEngine` load state changes (never `SUCCEEDED` for untrusted origins).<br>ページ読み込み状態遷移ごとに通知されます（信頼外オリジンでは `SUCCEEDED` になりません）。 |
| `void close()` | Releases resources on window shutdown (FX thread) or JVM shutdown hook fallback.<br>終了時にリソースを解放します。 |
| `default Object jsApi()` | Returns the facade object bound to `window.<functionName>` (defaults to `this`). Built-in and official plug-ins return a dedicated `JsApi` facade hiding lifecycle/host internals.<br>JavaScript に公開するファサードオブジェクトを返します。 |
| `default PopupPolicy popupPolicy()` | Controls popup participation (defaults to `PopupPolicy.SHARED`).<br>ポップアップ時の扱い（既定 `SHARED`）を返します。 |
| `default WebViewerPlugin createPopupInstance() throws ReflectiveOperationException` | Creates a fresh uninitialized instance for `ISOLATED` popups (defaults to `getClass().getDeclaredConstructor().newInstance()`).<br>`ISOLATED` ポップアップ用の新規インスタンスを生成します。 |

### Host Service Methods Provided by `WebViewer` / ホスト (`WebViewer`) 提供メソッド

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `javafx.stage.Stage stage()` | Host primary JavaFX `Stage`, or `null` when detached.<br>ホストの `Stage` を返します。 |
| `java.util.List<javafx.scene.image.Image> icons()` | Shared window icon list, or `null`/empty when detached.<br>共有ウィンドウアイコン一覧を返します。 |
| `javafx.scene.web.WebEngine webEngine()` | Host `WebEngine`, or `null` when detached.<br>ホストの `WebEngine` を返します。 |
| `java.nio.file.Path webPath()` | Trusted root `web` directory (`SandboxPath` boundary), or `null` when detached.<br>サンドボックス境界となる `web` ディレクトリの `Path` を返します。 |
| `default boolean isLocalOrigin()` | `true` when displaying a trusted local `file://` page under `webPath()`, `false` for remote HTTP(S) origins (defaults to `true`). Used by security-sensitive plug-ins (`Db`, `Jasper`).<br>`web/` 配下のローカルページ表示中なら `true`、HTTP(S) 等の場合は `false` を返します。 |
| `void write(String name, String msg, boolean err)` | Logs normal (`err=false`) or error (`err=true`) message to DecoTofu console/log.<br>DecoTofu コンソール・ログへメッセージを出力します。 |
| `void writeStackTrace(String name, Throwable throwable)` | Logs `throwable` stack trace to DecoTofu console/log.<br>例外スタックトレースを出力します。 |

### Localization & Theme Hooks / 多言語・テーマ同期フック

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `default Locale locale()` | Active host locale (`Locale.JAPANESE` or `Locale.ENGLISH`). Default reads system property `decotofu.language` (`ja` / `auto` / other→`en`) then `Locale.getDefault(Locale.Category.DISPLAY)`.<br>現在の表示ロケールを返します。 |
| `default void onLanguageChanged(Locale locale)` | Called on the FX Application Thread when host language changes live.<br>実行時に言語が切り替わった際に呼び出されます。 |
| `default String theme()` | Active host theme id (`"dark"` or `"light"`, defaulting via system property `decotofu.theme`).<br>現在のテーマ ID（`"light"` / `"dark"`）を返します。 |
| `default String themeStylesheetUrl()` | External URL of the host application's active JavaFX theme stylesheet, or `null` when unavailable.<br>ホスト側アクティブ JavaFX テーマ CSS の URL（取得不可時は `null`）を返します。 |
| `default void onThemeChanged(String theme)` | Called on the FX Application Thread when host visual theme switches (`"light"` / `"dark"`).<br>実行時にテーマが切り替わった際に呼び出されます。 |
| `default WebViewerPlugin findPlugin(String functionName)` | Resolves a peer plug-in bound to the same host window (including matching isolated popup instances) by `functionName`, or `null` when absent.<br>同一ホストウィンドウ上の別プラグイン（分離ポップアップ内の対応インスタンスを含む）を `functionName` で検索します。 |

### Inter-Plugin Capabilities / プラグイン間連携 SPI

* **`WebViewerDebugHost`** (`openForAutomationSession(String sessionId, String initialTab)`): Implemented by a debugger plug-in (such as DecoTofu's built-in `Dbg`) so automation plug-ins can open DevTools attached to an automation session.<br>デバッガー（DecoTofu 組み込み `Dbg` 等）が実装し、自動化セッションに接続した DevTools を開くための SPI です。
* **`WebAutoDebugBridge`**: Non-blocking bridge contract (nested `DebugEventListener` + session, navigation, `attachDebugger`, `dispatchAgentCommand`, `setSessionRecording`, workflow/step/snapshot/target-test/confirm/event-listener methods using `java.base` types only) implemented by automation plug-ins (such as `WebAuto`).<br>自動化プラグイン（`WebAuto` 等）が実装する非同期ブリッジ SPI です。

---

## Usage Example / 使い方

```java
package example;

import javafx.concurrent.Worker;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;

public class MyPlugin extends PluginSupport {

    public static final class JsApi {
        private final MyPlugin owner_;
        private JsApi(MyPlugin owner) { owner_ = owner; }
        public String hello(String name) { return owner_.hello(name); }
    }

    @Override public String functionName() { return "myplugin"; }
    @Override public Object jsApi() { return new JsApi(this); }
    @Override public PopupPolicy popupPolicy() { return PopupPolicy.ISOLATED; }
    @Override public void state(Worker.State state) {}
    @Override public void close() {}

    public String hello(String name) { return "hello " + name; }
}
```

* With `PluginKit`'s `PluginSupport`, host delegation (`stage()`, `icons()`, `webEngine()`, `webPath()`, `isLocalOrigin()`, `locale()`, `theme()`, `themeStylesheetUrl()`, `write*`) is handled automatically, while `JsApi` keeps `initialize`/`state`/`close` private from JavaScript.

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ with JavaFX (`javafx.base`, `javafx.graphics`, `javafx.web`), Maven 3.8+.
* **Build & Test**:

```bash
mvn -B -pl PluginApi package
mvn -B -pl PluginApi test
```

* Output: `PluginApi/target/webviewer-plugin-api-2026.10.11.jar` (unshaded).
* **Licenses**: Contains no third-party libraries; author copyright reserved (`mizoguch-ken`).
