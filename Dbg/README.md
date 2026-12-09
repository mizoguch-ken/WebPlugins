# WebPlugins Dbg

Offline 6-tab DevTools debugger window, Light/Dark UI theme sync, console/network journal, and legacy Firebug Lite plug-in for `WebViewer` (`window.dbg`).
`WebViewer` 向けのオフライン DevTools デバッガー（Light/Dark テーマ・日英動的切替・Console/Network 記録・互換用 Firebug Lite）プラグインです（JavaScript グローバル名: `window.dbg`）。

---

## Overview / 概要

* **Dbg** (`Dbg.jar` in `web/plugins/`) provides a `960×640` non-modal DevTools window (`Console`, `Elements`, `Sources`, `Network`, `Storage`, `About`) capturing `console.*`, uncaught page errors/rejections, and `XMLHttpRequest` / `fetch` traffic.
* Implements **`PopupPolicy.ISOLATED`** and separates surface privileges via two facades:
  * **Page Bridge (`PageJsApi` — 26 methods)** bound to `window.dbg` on inspected pages.
  * **Panel Bridge (`PanelJsApi` — 12 methods)** bound to `window.dbg` inside the internal DevTools panel (including `theme()` and `setTheme(theme)`).
* **Ephemeral Session Temp Directory**: Panel/agent assets unpack into a private `dbg_<random>` temp directory, automatically deleted recursively on `close()`.

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `Dbg/target/Dbg.jar` into `<appDir>/web/plugins/Dbg.jar` (all DevTools/Firebug assets and `webviewer-plugin-kit` are shaded).
2. On `Worker.State.SUCCEEDED`, `WebViewer` binds `window.dbg` (`PageJsApi`) and invokes `setup()` if defined.
3. On shutdown (or popup close), host calls Java `dbg.close()`, closing DevTools, resetting hook/Firebug flags, and deleting the session temp directory.

---

## Quick Start & Standalone Execution / 使用例・単体テスト起動

```javascript
function setup() {
    dbg.setConsoleOut(true); // Mirror page/dbg logs to host DecoTofu console
    dbg.log("Application initialized");
    dbg.devtools();          // Enables console/network hook and opens DevTools
    console.log("Dbg status:", JSON.parse(dbg.status()));
}

function saveSessionLogs() {
    var saved = JSON.parse(dbg.save("console", "session-console.json"));
    console.log("Temp export:", saved.file, "entries:", saved.count);
}
```

### Standalone Mode (`Harness`) / DecoTofu なしでの単体起動

```bash
mvn -B -pl PluginApi,PluginKit install -DskipTests
mvn -B -pl Dbg package

# Windows (;)
java --add-modules javafx.controls,javafx.web -cp "Dbg/target/Dbg.jar;PluginApi/target/webviewer-plugin-api-2026.10.11.jar" ken.mizoguch.webviewer.dbg.Dbg sample.html

# Linux / macOS (:)
java --add-modules javafx.controls,javafx.web -cp "Dbg/target/Dbg.jar:PluginApi/target/webviewer-plugin-api-2026.10.11.jar" ken.mizoguch.webviewer.dbg.Dbg sample.html
```

---

## Function Reference / 関数リファレンス

### Page Facade (`PageJsApi` — 26 methods on `window.dbg`)

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void dbg.licenses()` | Opens theme-synced localized `LicenseDialog` displaying `licenses.txt`. / ライセンス一覧ダイアログを開きます。 |
| `String dbg.lastError()` | Returns most recent error string, or `null`. / 直近のエラー文字列を返します。 |
| `String dbg.status()` | Returns JSON `{"devtools", "hook", "consoleOut", "firebug", "consoleCount", "networkCount", "dropped", "version", "lastError"}`.<br>ウィンドウ状態・フック状態・各ログ件数・ドロップ数・エラーを JSON で返します。 |
| `void dbg.devtools()` / `devtoolsClose()` / `boolean isDevtools()` | Opens/focuses DevTools window (auto-enables console hook), closes it (retaining hook & journals), or queries open state.<br>DevTools ウィンドウの開閉・状態確認を行います。 |
| `void dbg.setConsoleHook(boolean)` / `boolean isConsoleHook()` | Injects/removes `agent.js` (`window.__dbg`) hooking 17 `console.*` methods, `window.onerror`, `unhandledrejection`, `XHR`, and `fetch` across reloads.<br>コンソール／エラー／通信フックを切り替えます。 |
| `String dbg.journal(String kind, String limit)` | Returns oldest-first JSON array (`kind === "network"` → network, else console; string `limit` clamps up to `2000` console / `500` network; `<= 0` → `"[]"`).<br>記録ログを JSON 配列で返します（`kind`: `"network"` / `"console"`）。 |
| `String dbg.cmd(String name, String arguments)` | Validates action via `ScriptFunction` and calls `window.__dbg.exec(...)` (`arguments` truncated at `262,144` chars). Returns `{"id":...}` or error JSON.<br>ページ側エージェントコマンドを実行します。 |
| `void dbg.up(String kind, String json)` | Internal agent bridge upload (`"log"`, `"net"`, `"result"`, `"inspect"`, `"notice"`).<br>エージェントからの内部ブリッジ受信用エンドポイントです。 |
| `void dbg.clear()` / `clearConsole()` / `clearNetwork()` | `clear()` clears both journals and resets `dropped` to `0`; per-journal clear keeps `dropped`.<br>ログ履歴およびドロップカウンタを消去します。 |
| `boolean dbg.copyText(String text)` | Copies `text` to OS clipboard on FX thread (`false` if `null`). / OS クリップボードへコピーします。 |
| `String dbg.save(String kind, String file)` | Writes `"network"` or console entries (`.txt` plain text, else JSON) into ephemeral session dir (`SandboxPath`, default `"journal.json"`). Deleted on `close()`.<br>一時ディレクトリへログを保存します（終了時自動削除）。 |
| `String dbg.exportJournal(String kind)` | Opens OS `FileChooser` (`*.txt` / `*.json`, initial dir `webPath()`, FX thread only) and saves journal permanently (`{"file","count"}` or `{"cancelled":true}` / `{"error"}`).<br>保存ダイアログからログを永続ファイルへ書き出します。 |
| `String dbg.version()` | Returns JAR `Implementation-Version` (`"dev"` fallback). / バージョン文字列を返します。 |
| `void dbg.setConsoleOut(boolean)` / `boolean isConsoleOut()` | Enables/queries mirroring of `dbg.*` & hooked logs to DecoTofu host console.<br>ホストコンソールへのミラー出力を設定・確認します。 |
| `void dbg.firebug()` *(throws `IOException`)* | Injects legacy Firebug Lite (`#startOpened`) across reloads until `close()`.<br>互換用 Firebug Lite を注入します。 |
| `void dbg.debug(v)`, `info(v)`, `log(v)`, `error(v)`, `warn(v)` | Logs directly to page `console.<level>(...)` (escaped & capped at `4,096` chars via `ScriptValue`).<br>ページコンソールへエスケープ済み文字列を出力します（最大 `4,096` 文字）。 |

### DevTools Panel Facade (`PanelJsApi` — 12 methods inside DevTools window)
Exposes `licenses()`, `cmd()`, `journal()`, `save()`, `exportJournal()`, `clear()`, `clearConsole()`, `clearNetwork()`, `copyText()`, `version()`, plus `String theme()` and `void setTheme(String theme)` (`"light"` / `"dark"` UI theme control).

---

## Journal & Command Schemas, Limits & Engine Notes / 仕様と制限

* **Console Entry**: `{"level":"log|info|warn|error|debug|...","time":<epochMs>,"src":"page|webviewer","args":[{"t":"string","v":"..."}]}`
* **Network Entry**: `{"id":<int>,"method":"GET|POST|...","url":"...","status":<int>,"text":"...","mime":"...","kind":"xhr|fetch","time":<epochMs>,"duration":<ms>,"size":<int>,"body":"..."}`
* **Agent `cmd` Actions**: `page`, `children`, `node`, `styles`, `setAttr`, `delAttr`, `setText`, `removeNode`, `setStyle`, `setHtml`, `insertChild`, `html`, `search`, `scripts`, `scriptText`, `sheets`, `sheetText`, `storage`, `writeStorage`, `readValue`, `writeSource`, `find`, `cookies`, `writeCookie`, `highlight`, `unhighlight`, `inspect`, `scrollIntoView`, `exec`, `netText`, `netFiles`, `info`, `probe`, `unhook`.
* **Buffer & Engine Limits**:
  * Console ring buffer: `2,000` entries; Network ring buffer: `500` entries; max journal entry payload: `64 KiB` (`65,536` chars).
  * In-page `agent.js` `MAX_NET = 100` response bodies, max `60` headers, `4,096`-char value truncation (`60,000` chars for HTML/script/stylesheet source), `Bridge.MAX_MESSAGE = 262,144` chars.
  * JavaFX `WebEngine` has no native JS debugger protocol (no stepping/breakpoints), and only JS-initiated `XHR`/`fetch` requests appear in Network.

---

## Internationalization & Theme Sync / 多言語・テーマ同期

* Both window UI chrome and the internal DevTools panel (`devtools/index.html`, `devtools/devtools.js`, `devtools/devtools.css`) support live English (`en`) / Japanese (`ja`) switching (`onLanguageChanged(Locale)` → `dbgUi.state`) and Light/Dark theme synchronization (`onThemeChanged(String)` → `dbgUi.theme`).

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (`javafx.controls`, `javafx.web`, `jdk.jsobject`), Maven 3.8+.

```bash
mvn -B -pl Dbg -am test
mvn -B -pl Dbg -am package
```

* Deliverable: `Dbg/target/Dbg.jar`.
* **Licenses**: `dbg.licenses()` displays `licenses.txt`: **Firebug Lite** (`BSD-3-Clause`, shaded).
