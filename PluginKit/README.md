# WebPlugins PluginKit (`webviewer-plugin-kit`)

Common base classes, thread-safe host holder, path sandboxing, JS escaping, callback validation, bounded notification queue, i18n, theme stylesheets, and searchable license dialog shared across `WebViewer` plug-ins.
`WebViewer` プラグインで共通利用される基底クラス、スレッドセーフなホスト参照保持、パスサンドボックス、JS エスケープ・関数名検証、上限付き通知キュー、日英 i18n、Light/Dark テーマ、検索機能付きライセンス表示ダイアログを提供するサポートライブラリです。

---

## Overview / 概要

* **PluginKit** (`ken.mizoguch:webviewer-plugin-kit:2026.10.11`) builds as a plain unshaded JAR (`PluginKit/target/webviewer-plugin-kit-2026.10.11.jar`). Do **not** place it in `web/plugins/`; each plug-in shades `PluginKit` into its deliverable JAR.
* **Module (`ken.mizoguch.webviewer.plugin.kit`)**: `exports ken.mizoguch.webviewer.plugin.kit;`, transitively requires `ken.mizoguch.webviewer.plugin.api`, `javafx.base`, `javafx.graphics`, and `javafx.web`, plus `javafx.controls` and `jdk.jsobject`.

```xml
<dependency>
    <groupId>ken.mizoguch</groupId>
    <artifactId>webviewer-plugin-kit</artifactId>
    <version>2026.10.11</version>
</dependency>
```

---

## API Reference / API リファレンス (All 11 Public Classes)

Package: `ken.mizoguch.webviewer.plugin.kit`

### 1. `PluginSupport` (`public abstract class PluginSupport implements WebViewerPlugin`)
Standard base class delegating `WebViewerPlugin` host calls through an internal `HostRef`.
* **Constructors & Hooks**: `protected PluginSupport()`, `initialize(WebViewerPlugin)`, `protected WebViewerPlugin webViewer()`, `abstract String functionName()`, `state(Worker.State)`, `close()`, `onLanguageChanged(Locale)`, `onThemeChanged(String)`. Note that `state(Worker.State)` delegates to `HostRef.state(state)` (a default no-op); subclasses holding page-scoped state, `ScriptNotifier` instances, open connections/approvals, or an `InstanceRegistry` must override `state(Worker.State)`.
* **Host Accessors**: `stage()`, `icons()` (returns empty list if unset), `webEngine()`, `webPath()`, `isLocalOrigin()` (fails closed to `false` when detached), `locale()`, `theme()`, `themeStylesheetUrl()`, `findPlugin(String)`, `writeStackTrace(String, Throwable)`, `write(String, String, boolean)`.
* **Security Helper**: `protected String scriptFunction(String func)` — returns `func` unchanged if `null` or `ScriptFunction.isValid(func)` is `true`; otherwise logs localized invalid-function-name error (`kit.script.invalidFunctionName`) and returns `null`.

### 2. `ServiceSupport<V>` (`public abstract class ServiceSupport<V> extends javafx.concurrent.Service<V> implements WebViewerPlugin`)
JavaFX `Service<V>` base class for background-task plug-ins (`OnlineArt`, `WebCam`). Provides identical `WebViewerPlugin` / `HostRef` delegation (`stage`, `icons`, `webEngine`, `webPath`, `isLocalOrigin`, `locale`, `theme`, `themeStylesheetUrl`, `onLanguageChanged`, `onThemeChanged`, `findPlugin`, `write*`, `scriptFunction`) alongside all inherited `Service<V>` lifecycle methods (`start`, `restart`, `cancel`, etc.). Like `PluginSupport`, its default `state(Worker.State)` is a no-op and must be overridden when page-scoped state or notifiers need resetting on navigation.

### 3. `HostRef` (`public class HostRef`)
Thread-safe (`volatile`) host wrapper instantiated internally by `PluginSupport` and `ServiceSupport` (package-private constructor).
* `setWebViewer(WebViewerPlugin)`, `webViewer()`, `boolean isSet()`, `state(Worker.State)` (no-op default), `close()` (no-op default)
* `stage()`, `icons()`, `webEngine()`, `webPath()`, `boolean isLocalOrigin()` (fails closed to `false` when detached), `findPlugin(String)`, `writeStackTrace(String, Throwable)`, `write(String, String, boolean)`
* `Locale locale()`, `String theme()`, `String themeStylesheetUrl()`, `onLanguageChanged(Locale)`, `onThemeChanged(String)` (safely fall back to default resolution when detached).

### 4. `SandboxPath` (`public final class SandboxPath`)
Canonicalizes paths and blocks directory traversal (`..`) and symlinks resolving outside `webPath()`.

| Method / メソッド | Behavior / 仕様 |
| :--- | :--- |
| `resolve(Path directory, String path)` | Equivalent to `resolve(directory, directory, path)`. |
| `resolve(Path directory, Path page, String path)` | Returns `null` if `directory == null`, `path == null`, or trimmed `path` is empty. `~`-prefixed paths resolve relative to `page` (falling back to `directory` when `page == null`). Rejects `InvalidPathException`, escaped normalized paths, and existing ancestor symlinks (`LinkOption.NOFOLLOW_LINKS`) whose `toRealPath()` escapes `base.toRealPath()`.<br>`~` 始まりは `page` 基準、それ以外は `directory` 基準で正規化し、`..` やシンボリックリンク脱出を拒否して `null` を返します。 |
| `require(Path directory, String path)` / `require(directory, page, path)` | Calls `resolve(...)` and throws `IOException("Incorrect file path [" + path + "]")` on failure.<br>解決失敗時に `IOException` を送出します。 |

### 5. `ScriptFunction` (`public final class ScriptFunction`)
* `public static boolean isValid(String name)`: Matches `[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*` (`false` if `null` or empty), preventing JS injection in callback names. Validates ASCII identifier / dotted property-path syntax only (does not check semantic safety of existing global properties).

### 6. `ScriptValue` (`public final class ScriptValue`, `MAX_LENGTH = 4096`)
* `public static String quote(String value)` / `quote(String value, int maxLength)`: Returns `""` for `null`, truncates safely at UTF-16 surrogate boundaries (`maxLength < 0` uses `4096`), and escapes `\`, `'`, `"`, `\r`, `\n`, `\t`, control chars `< 0x20` (`\uXXXX`), `\u2028`, `\u2029`.
* `public static String literal(String value)` / `literal(String value, int maxLength)`: Wraps `quote(...)` in single quotes `'...'`.

### 7. `ScriptNotifier` (`public final class ScriptNotifier`, `QUEUE_MAX = 1024`, `DRAIN_BATCH_MAX = 64`)
Bounded asynchronous callback dispatcher marshaling calls onto the JavaFX Application Thread via `Platform.runLater`.

| Member / メンバー | Behavior / 仕様 |
| :--- | :--- |
| `ScriptNotifier(WebViewerPlugin host, String dropped)` | Fixed overflow error message constructor. |
| `ScriptNotifier(WebViewerPlugin host, Supplier<String> droppedSupplier)` | Locale-aware lazy error message supplier overload. |
| `ScriptNotifier(WebViewerPlugin host, Supplier<String> droppedSupplier, boolean resetOnNavigation)` | Optional automatic function/queue reset when `setState(...)` leaves `SUCCEEDED` on page navigation.<br>ページ遷移時に通知登録を自動リセットするオーバーロード。 |
| `setFunction(String)` / `String function()` | Sets or reads validated JS callback name. |
| `setEngine(WebEngine)` / `setState(Worker.State)` | Tracks active `WebEngine` & load state; drains up to `DRAIN_BATCH_MAX = 64` queued notifications per FX pulse once `SUCCEEDED`. |
| `int pending()` / `void clear()` | Queries queue size or clears pending notifications. |
| `void send()` | Schedules coalesced 0-argument `function();` invocation (`AtomicBoolean`). |
| `void send(String arguments)` | Enqueues `function(arguments);` (drops and logs overflow above `1024`). Escape string args beforehand with `ScriptValue`. |

### 8. `LicenseDialog` (`public class LicenseDialog`)
Theme-aware, localized, searchable dialog displaying bundled `licenses.txt` notices.

| Member / メンバー | Behavior / 仕様 |
| :--- | :--- |
| `protected LicenseDialog()` / `public LicenseDialog(String licenses)` | Reads `<subclass package>/licenses.txt` (UTF-8) or uses explicit text. |
| `String text()` | Returns loaded license text. |
| `void show()` / `void show(WebViewerPlugin host)` | Opens non-modal resizable stage styled with host theme/icons, live find bar (`Ctrl+F`), Copy All button, and `en`/`ja` labels (`Platform.runLater` safe).<br>検索バー・全文コピー・テーマ連動対応のライセンス表示ダイアログを開きます。 |
| `static void applyThemeToOpenDialogs(String theme)` | Synchronizes stylesheets of open license dialogs to `"light"` or `"dark"`.<br>開いているライセンスダイアログのテーマを更新します。 |
| `static void refreshOpenDialogsLocale()` | Re-applies `en`/`ja` labels on open license dialogs.<br>開いているライセンスダイアログの言語表示を更新します。 |
| `static void closeOpenDialogs(WebViewerPlugin host)` | Closes dialogs owned by `host` when a window/plug-in shuts down.<br>指定ホストに紐づくダイアログを閉じます。 |

### 9. `PluginI18n` (`public final class PluginI18n`)
UTF-8 `messages.properties` (EN fallback) / `messages_ja.properties` (JA) bundle helper with `{0}`, `{1}`, ... placeholder formatting.
* **Constants**: `PROPERTY_LANGUAGE = "decotofu.language"`, `LANG_AUTO = "auto"`, `LANG_EN = "en"`, `LANG_JA = "ja"`.
* **Static Methods**: `resolveLocale()`, `resolveLocale(WebViewerPlugin)`, `isJapanese()`, `isJapanese(Locale)`, `isJapanese(WebViewerPlugin)`, `bundle(Class<?>)`, `replacePlaceholders(String, Object...)`.
* **`PluginI18n.Bundle`**: `get(String, Object...)`, `get(WebViewerPlugin, String, Object...)`, `get(Locale, String, Object...)`, `englishKeys()`, `japaneseKeys()`, `englishBundle()`, `japaneseBundle()`.

### 10. `PluginTheme` (`public final class PluginTheme`)
Light/Dark theme resolution and stylesheet helper bundling `plugin-light.css` and `plugin-dark.css`.
* **Constants**: `PROPERTY_THEME = "decotofu.theme"`, `THEME_LIGHT = "light"`, `THEME_DARK = "dark"`.
* **Static Methods**: `normalize(String)`, `resolve()`, `resolve(WebViewerPlugin)`, `isDark(String)`, `isDark(WebViewerPlugin)`, `Color backgroundColor(String)`, `String stylesheetUrl(String)`, `applyToScene(Scene, WebViewerPlugin)`, `applyToScene(Scene, WebViewerPlugin, String overrideTheme)`, `String id(boolean dark)`.

### 11. `InstanceRegistry<T extends WebViewerPlugin>` (`public final class InstanceRegistry<T>`)
Thread-safe manager for named child plug-in instances (`CapAiClient`, `CapAiServer`, `Serial`) propagating `initialize`, `state`, and `closeAll` lifecycle events.
* **Constants**: `MAX_INSTANCES = 64`, `MAX_ID_LENGTH = 128`.
* **Constructors**: `InstanceRegistry(owner, autoPrefix, factory, errorReporter)` and `InstanceRegistry(owner, autoPrefix, factory, errorReporter, maxInstances)`.
* **Methods**: `static String normalizeId(String)`, `T create()`, `T create(String id)` (closes partially initialized children if `initialize`/`state` throws and propagates factory/lifecycle exceptions without registering), `T get(String id)`, `boolean has(String id)`, `List<String> listIds()`, `int size()`, `boolean remove(String id)`, `void initialize(WebViewerPlugin)`, `void state(Worker.State)`, `void closeAll()`.

---

## Usage Examples / 使い方

```java
package example;

import javafx.concurrent.Worker;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.*;

public class MyPlugin extends PluginSupport {
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(MyPlugin.class);
    private final ScriptNotifier done_ = new ScriptNotifier(
        this, () -> I18N.get(this, "myplugin.notify.dropped"), true);

    public static final class JsApi {
        private final MyPlugin owner_;
        private JsApi(MyPlugin owner) { owner_ = owner; }
        public void licenses() { owner_.licenses(); }
        public void setNotifyDone(String fn) { owner_.setNotifyDone(fn); }
    }

    @Override public String functionName() { return "myplugin"; }
    @Override public Object jsApi() { return new JsApi(this); }
    @Override public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        done_.setEngine(webEngine());
    }
    @Override public void state(Worker.State state) { done_.setState(state); }
    @Override public void onThemeChanged(String theme) { LicenseDialog.applyThemeToOpenDialogs(theme); }
    @Override public void onLanguageChanged(java.util.Locale locale) { LicenseDialog.refreshOpenDialogsLocale(); }
    @Override public void close() {
        done_.clear();
        LicenseDialog.closeOpenDialogs(this);
    }

    public void licenses() { new Licenses().show(this); }
    public void setNotifyDone(String func) { done_.setFunction(scriptFunction(func)); }
    public static class Licenses extends LicenseDialog {}
}
```

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ with JavaFX (`javafx.base`, `javafx.controls`, `javafx.graphics`, `javafx.web`) and `jdk.jsobject`; Maven 3.8+.
* **Build & Test**:

```bash
mvn -B -pl PluginKit -am package
mvn -B -pl PluginKit -am test
```

* Output: `PluginKit/target/webviewer-plugin-kit-2026.10.11.jar` (unshaded).
* **Licenses**: Contains no third-party libraries; author copyright reserved (`mizoguch-ken`).
