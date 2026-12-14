# WebAuto Plugin (`window.webauto`) / WebAuto プラグイン

Bilingual browser automation & AI agent orchestration plugin for DecoTofu WebViewer (`WebPlugins/WebAuto`, version `1.0.0`), exposing `window.webauto` for managed browser sessions, DOM/visual page control, JSON workflow execution, LLM-driven browser agents, policy enforcement, and interactive confirmation tasks.

DecoTofu WebViewer 向けのブラウザ自動操作・自律エージェント統合プラグイン（`WebPlugins/WebAuto`、バージョン `1.0.0`）です。`window.webauto` を通じてブラウザセッション管理、DOM／スクリーンショット／PDF 操作、フレーム・タブ・Cookie・Web Storage・ダウンロード・ネットワーク待機、JSON ワークフロー実行、LLM エージェント制御、セキュリティポリシー管理、承認タスク連携を提供します。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup, i18n, Theme & Security Model / ポップアップ・多言語・テーマ・セキュリティ](#popup-i18n-theme--security-model--ポップアップ多言語テーマセキュリティ)
- [Top-Level API (`WebAuto.JsApi` — 12 Methods) / トップレベル API](#top-level-api-webautojsapi--12-methods--トップレベル-api)
- [Status JSON Schema (`webauto.status()`) / ステータス JSON スキーマ](#status-json-schema-webautostatus--ステータス-json-スキーマ)
- [Sub-Facades / サブファサード API 一覧](#sub-facades--サブファサード-api-一覧)
  - [`webauto.sessions()` (`SessionApi` — 9 Methods)](#webautosessions-sessionapi--9-methods)
  - [`webauto.page()` (`PageApi` — 45 Methods)](#webautopage-pageapi--45-methods)
  - [`webauto.workflow()` (`WorkflowApi` — 3 Methods)](#webautoworkflow-workflowapi--3-methods)
  - [`webauto.agent()` (`AgentApi` — 6 Methods)](#webautoagent-agentapi--6-methods)
  - [`webauto.tools()` (`ToolsApi` — 2 Methods)](#webautotools-toolsapi--2-methods)
  - [`webauto.policy()` (`PolicyApi` — 3 Methods)](#webautopolicy-policyapi--3-methods)
  - [`webauto.tasks()` (`TaskApi` — 9 Methods)](#webautotasks-taskapi--9-methods)
- [Selectors, Keyboard Chords & Workflow Control Flow / セレクター・キー入力・ワークフロー制御](#selectors-keyboard-chords--workflow-control-flow--セレクターキー入力ワークフロー制御)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.webauto`
- **Plugin Version / バージョン (`webauto.version()`)**: `"1.0.0"` (`WebAuto.VERSION`)
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Runtime Dependencies / 実行基盤**: JDK 21（`java.net.http`, `java.desktop`）＋ ホスト JavaFX ＋ `webviewer-plugin-kit` ＋ `gson`（外部サードパーティ製 JAR への依存なし）

`WebAuto.JsApi` exposes 12 top-level methods and seven domain-specific sub-facades (`sessions`, `page`, `workflow`, `agent`, `tools`, `policy`, `tasks`).

`window.webauto`（`WebAuto.JsApi`）は 12 個のトップレベルメソッドと 7 つのサブファサードで構成されています。

---

## Popup, i18n, Theme & Security Model / ポップアップ・多言語・テーマ・セキュリティ

- **Popup Isolation (`PopupPolicy.ISOLATED`) / ポップアップ分離**:
  - Each popup or isolated frame receives its own `WebAuto` instance with separate automation sessions, safety policy settings, agent profiles, and active tasks.
  - Note that `close()` is a host-side lifecycle hook on `WebAuto` and is **not** exposed on `WebAuto.JsApi`.
  - ポップアップごとに独立した `WebAuto` インスタンスが生成されます。`close()` はホスト側ライフサイクルメソッドであり `JsApi` 上には公開されません。
- **Language & Theme Sync / 言語・テーマ同期**:
  - Implements `onLanguageChanged(Locale)` and `onThemeChanged(String)` (`PluginI18n` EN/JA resource bundles + host-synced `LicenseDialog` styling).
  - `onLanguageChanged(Locale)` および `onThemeChanged(String)` を実装しており、`PluginI18n`（EN/JA）と `LicenseDialog` が DecoTofu 本体の言語／ライト・ダーク設定に追従します。
- **Policy & Confirmation Gates / ポリシー制御と確認ゲート**:
  - `webauto.policy()` enforces execution guardrails (`allowedSchemes`, `allowedHosts`, `blockedHosts`, `confirmKeywords`, loopback CDP restriction, password redaction), and `webauto.tasks().confirm(confirmId, approved)` handles human-in-the-loop approval for gated actions.
  - All local file reads/writes (`workflow().runFile`, `uploadFile`, `screenshot`, `printToPdf`, `setDownloadDir`, `exportState`, `importState`, `readData`, `writeData`, `call`) are confined inside the sandboxed `webPath` (excluding `plugins/`).
  - `webauto.policy()` による安全ガードレール（スキーム・ホスト制御、確認キーワード、パスワードマスク、Sandbox パス制限）と `webauto.tasks().confirm(confirmId, approved)` による対話的承認をサポートします。
- **`Dbg` DevTools Integration (`WebAutoDebugBridge`) / `Dbg` DevTools 連携**:
  - `WebAuto` implements `WebAutoDebugBridge` so DecoTofu's built-in `Dbg` DevTools (`window.dbg`) can inspect, record (with password input redaction to `{{varName}}`), pick selectors, and replay workflows/steps against both `webview` and `cdp` sessions, while preserving target-page isolation (`window.dbg`, `window.webauto`, and transient bootstrap globals never remain exposed on automated pages).
  - Visible `WebView` session windows include a top-bar **DevTools** button calling `webauto.sessions().openDevTools(sessionId)` → `WebViewerDebugHost`.
  - `WebAuto` は `WebAutoDebugBridge` を実装し、DecoTofu 組み込み `Dbg` DevTools の WebAuto Studio タブから `webview` / `cdp` 両エンジンのページ検証・操作記録（パスワードは `{{変数名}}` へマスク）・ステップ／ワークフロー再生を行えます。

---

## Top-Level API (`WebAuto.JsApi` — 12 Methods) / トップレベル API

| Method / メソッド | Return / 戻り値 | Description (EN) | 説明 (JA) |
|---|---|---|---|
| `licenses()` | `void` | Opens the third-party license dialog. | 同梱ライセンスダイアログを表示します。 |
| `version()` | `String` | Returns plug-in version (`"1.0.0"`). | プラグインバージョン（`"1.0.0"`）を返します。 |
| `lastError()` | `String` | Returns the last recorded error message. | 直近のエラーメッセージを返します。 |
| `onEvent(func)` | `void` | Registers global JavaScript callback name (`func`) receiving JSON event envelopes. | イベント通知を受け取るグローバル JS 関数名を登録します。 |
| `status()` | `String` | Returns JSON snapshot of `version`, `idle`, `activeTaskCount`, `sessions`, `policy`, and `activeTasks`. | バージョン・待機状態・セッション・ポリシー・実行中タスクの JSON を返します。 |
| `sessions()` | `SessionApi` | Returns browser session lifecycle management sub-API. | ブラウザセッション管理サブ API を返します。 |
| `page()` | `PageApi` | Returns page navigation, DOM/mouse/key interaction, frames, storage, cookies, network, PDF, download, and tab sub-API. | ページ遷移・DOM/マウス/キー操作・フレーム・ストレージ・Cookie・通信・PDF・ダウンロード・タブ操作サブ API を返します。 |
| `workflow()` | `WorkflowApi` | Returns declarative workflow validation & execution sub-API. | ワークフロー検証・実行用サブ API を返します。 |
| `agent()` | `AgentApi` | Returns autonomous goal-driven browser agent sub-API. | 自律ブラウザエージェント用サブ API を返します。 |
| `tools()` | `ToolsApi` | Returns tool schema inspection and direct execution sub-API (`20` `browser_*` tools). | ツールスキーマ照会・直接実行サブ API（`20` 個の `browser_*` ツール）を返します。 |
| `policy()` | `PolicyApi` | Returns automation safety policy configuration sub-API. | 自動化セキュリティポリシー管理サブ API を返します。 |
| `tasks()` | `TaskApi` | Returns async task inspection, cancellation, and confirmation sub-API. | 非同期タスク監視・停止・承認サブ API を返します。 |

---

## Status JSON Schema (`webauto.status()`) / ステータス JSON スキーマ

```json
{
  "version": "1.0.0",
  "idle": true,
  "activeTaskCount": 0,
  "sessions": [],
  "policy": {},
  "activeTasks": []
}
```

---

## Sub-Facades / サブファサード API 一覧

### `webauto.sessions()` (`SessionApi` — 9 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `detectBrowsers()` | Scans locally installed Chrome, Edge, Chromium, or Brave executables. | ローカル環境上の Chrome / Edge / Chromium / Brave 実行ファイルを検出します。 |
| `create(String configJson)` | Asynchronously starts an isolated `"webview"` or `"cdp"` session (supports `id`, `visible`, `width`, `height`, `url`, `cdpUrl`, `executablePath`, `profileDir`, `downloadDir`, `autoDismissDialogs`, `userAgent`) and returns `taskId`. | 非同期で `"webview"` / `"cdp"` セッションを作成し `taskId` を返します。 |
| `close(String sessionId)` | Closes `sessionId`. | 指定セッション `sessionId` を閉じます。 |
| `closeAll()` | Closes all open automation sessions and returns count closed. | すべての自動化セッションを閉じ、終了件数を返します。 |
| `list()` | Returns JSON list of active sessions. | アクティブなセッション一覧 JSON を返します。 |
| `info(String sessionId)` | Asynchronously queries live metadata JSON (`sessionId`, `engine`, `visible`, `url`, `title`, `readyState`). | 非同期でライブページ情報 JSON を取得します。 |
| `show(String sessionId)` | Makes the browser window for `sessionId` visible / focused. | 指定セッションのブラウザウィンドウを表示・前面化します。 |
| `hide(String sessionId)` | Hides / minimizes the browser window for `sessionId`. | 指定セッションのブラウザウィンドウを非表示・最小化します。 |
| `openDevTools(String sessionId)` | Opens or focuses DecoTofu's built-in `Dbg` DevTools attached to `sessionId` on the `WebAuto` tab via `WebViewerDebugHost`. | DecoTofu 組み込み `Dbg` DevTools を対象セッション `sessionId` へ接続した状態で開きます。 |

### `webauto.page()` (`PageApi` — 45 Methods)

All `page()` methods run asynchronously against `sessionId` and return a `taskId` string.

`page()` の全メソッドは非同期で実行され、`taskId` 文字列を返します。

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `navigate(sessionId, url)` | Navigates `sessionId` to `url`. | 指定 `url` へ遷移します。 |
| `back(sessionId)` | Navigates back in session history. | ブラウザ履歴を 1 つ戻ります。 |
| `forward(sessionId)` | Navigates forward in session history. | ブラウザ履歴を 1 つ進みます。 |
| `reload(sessionId)` | Reloads the active page. | 現在のページを再読み込みします。 |
| `snapshot(sessionId, optionsJson)` | Captures structured interactive snapshot (`@e1`/`e1` refs, bounds, text). Supports `maxElements`, `maxTextChars`, `frame`. | 操作可能な要素参照（`e1`, `e2`, ...）とページテキストのスナップショットを取得します。 |
| `screenshot(sessionId, optionsJson)` | Captures PNG of viewport, `fullPage`, or specific element (`target`, `frame`), optionally writing to sandboxed `savePath`. | 画面・全画面・指定要素 (`target`) の PNG スクリーンショットを取得／保存します。 |
| `click(sessionId, target)` | Clicks element `target` (native pointer on CDP, DOM events on WebView). | `target` 要素をクリックします。 |
| `hover(sessionId, target)` | Moves mouse / dispatches hover events over `target`. | `target` 要素へマウスホバーします。 |
| `doubleClick(sessionId, target)` | Double-clicks `target`. | `target` 要素をダブルクリックします。 |
| `rightClick(sessionId, target)` | Right-clicks `target` (opens context menu handler). | `target` 要素を右クリックします。 |
| `dragAndDrop(sessionId, source, target)` | Drags `source` element onto `target` element. | `source` 要素を `target` 要素へドラッグ＆ドロップします。 |
| `focus(sessionId, target)` | Scrolls into view and focuses `target`. | `target` 要素へフォーカスを移します。 |
| `clear(sessionId, target)` | Clears an input, textarea, or contenteditable element. | 入力欄や編集可能要素の値をクリアします。 |
| `type(sessionId, target, text, optionsJson)` | Enters `text` into `<input>`, `<textarea>`, `contenteditable`, or `label=` target (`clear`, `submit`, `delayMs` per-character typing, `frame`). | `target` へ文字入力します（各種 `<input>` / `contenteditable` / `label=` 対応、`clear` / `submit` / `delayMs` 逐次入力対応）。 |
| `select(sessionId, target, value)` | Selects `<select>` (single/multiple), `<input list>` `<datalist>`, or custom ARIA `combobox`/`listbox` (searchable & portal popups) by value, visible text, `index=N`, or JSON array. | `<select>`・`<datalist>`・ARIA カスタムコンボボックス（検索・ポータル展開・複数選択含む）を値・表示テキスト・`index=N`・JSON 配列で選択します。 |
| `check(sessionId, target, checked)` | Sets native checkbox/radio, `<label>`, or ARIA `checkbox`/`switch`/`radio` checked state. | チェックボックス／ラジオボタン／`<label>`／ARIA `checkbox`・`switch`・`radio` の選択状態を設定します。 |
| `press(sessionId, key)` | Presses a key or shortcut chord (e.g., `Enter`, `Tab`, `Control+a`, `Shift+Tab`, `Delete`, `F5`). | キーまたはショートカット（`Control+a`, `Shift+Tab`, `F5` 等）を送信します。 |
| `scroll(sessionId, optionsJson)` | Scrolls viewport (`down`/`up`/`top`/`bottom`/`left`/`right`, `amount`) or scrolls `target` into view. | ページまたは指定要素をスクロールします。 |
| `frames(sessionId)` | Lists child `iframe` / `frame` elements with selector hints and same-origin status. | 現在のコンテキスト内の `iframe` / `frame` 一覧を取得します。 |
| `switchFrame(sessionId, frameTarget)` | Enters same-origin iframe (`selector`, `name=...`, 0-based index) or returns (`"parent"`, `"main"`). | 同一オリジン `iframe` へコンテキストを切り替えます（`"main"` / `"parent"` で復帰）。 |
| `waitFor(sessionId, conditionJson)` | Waits for DOM/text/URL/attribute/count/`checked`/`enabled`/`value`/`js`/`networkIdle` conditions. | 要素状態・文字出現/消滅・URL・件数・チェック/有効状態・JS 式・通信完了 (`networkIdle`) を待機します。 |
| `extract(sessionId, schemaJson)` | Extracts text, `attr`, `html`, `checked`, `selected`, `all` list, `table` rows, or `fields` map. | テキスト・属性・HTML・チェック状態・選択一覧・複数一致・HTML テーブル・複合スキーマを抽出します。 |
| `eval(sessionId, script)` | Evaluates JavaScript in the active window/frame context (awaits Promises on CDP). | アクティブなコンテキストで JS を評価します（CDP では Promise 待機対応）。 |
| `uploadFile(sessionId, target, localPath)` | Attaches sandboxed local file `localPath` to `<input type="file">` (CDP). | `<input type="file">` にローカルファイルを指定します（CDP）。 |
| `setViewport(sessionId, width, height)` | Resizes viewport (`320..4096 x 240..4096`). | ビューポートサイズを変更します。 |
| `cookies(sessionId)` | Returns cookies visible to the session. | セッションの Cookie 一覧を取得します。 |
| `clearCookies(sessionId)` | Clears cookies in the session. | セッションの Cookie を消去します。 |
| `setCookies(sessionId, cookiesJson)` | Sets one cookie object or array of cookies (policy-validated domain/URL). | Cookie（単体または配列）を設定します（ポリシー検証付き）。 |
| `deleteCookie(sessionId, name, optionsJson)` | Deletes cookie by `name` (optional `url`, `domain`, `path`). | 指定名・条件の Cookie を削除します。 |
| `getStorage(sessionId, type)` | Reads all entries of `"local"` (`localStorage`) or `"session"` (`sessionStorage`). On `"webview"`, `"local"` requires `profileDir`. | `localStorage` または `sessionStorage` の全エントリを取得します（`webview` の `"local"` は `profileDir` 設定時に利用可能）。 |
| `setStorage(sessionId, type, entriesJson)` | Writes key/value entries into `"local"` or `"session"` storage (`null` removes key). | `localStorage` / `sessionStorage` に値を書き込みます。 |
| `clearStorage(sessionId, type)` | Clears `"local"` or `"session"` storage. | `localStorage` / `sessionStorage` を消去します。 |
| `exportState(sessionId, savePath)` | Exports `{ version, url, title, cookies, localStorage, sessionStorage }` (optionally saving JSON to sandboxed `savePath`). | Cookie と Web Storage 状態を一括エクスポート（任意でファイル保存）します。 |
| `importState(sessionId, stateJsonOrPath)` | Restores exported session state from inline JSON or sandboxed file path. | エクスポート済みのセッション状態を JSON またはファイルから復元します。 |
| `handleDialog(sessionId, policyJson)` | Configures automatic dialog handling (`action`: `"accept"`/`"dismiss"`/`"manual"`, `promptText`, `once`). | `alert` / `confirm` / `prompt` ダイアログの自動応答ポリシーを設定します。 |
| `dialogs(sessionId)` | Returns recorded dialog events for the session. | セッション内で発生・処理されたダイアログ履歴を取得します。 |
| `setHeaders(sessionId, headersJson)` | Sets extra HTTP request headers for the session (CDP). | 追加の HTTP リクエストヘッダーを設定します（CDP）。 |
| `waitForResponse(sessionId, conditionJson)` | Waits for a matching HTTP response (`urlContains`, `urlRegex`, `status`, `method`, `includePast`, `includeBody`) (CDP). | 条件に一致する HTTP レスポンス受信を待機し詳細/ボディを取得します（CDP）。 |
| `printToPdf(sessionId, optionsJson)` | Renders the active page to PDF (`landscape`, `printBackground`, `scale`, margins, `pageRanges`, sandboxed `savePath`) (CDP). | ページを PDF 出力（Base64 またはファイル保存）します（CDP）。 |
| `setDownloadDir(sessionId, dirPath)` | Sets sandboxed download target folder for browser downloads (CDP). | ブラウザダウンロードの保存先ディレクトリを設定します（CDP）。 |
| `waitForDownload(sessionId, optionsJson)` | Waits for browser download completion (`filenameContains`, optional `downloadDir`) and returns saved path (CDP). | ダウンロード完了を待機して保存ファイル情報を返します（CDP）。 |
| `tabs(sessionId)` | Lists open page tabs (`tabId`, `url`, `title`, `active`). | 開いているタブ一覧を取得します。 |
| `newTab(sessionId, optionsJson)` | Opens a new tab (`url` or `{ url, switch }`) on CDP. | 新しいタブを開きます（CDP）。 |
| `switchTab(sessionId, tabTargetOrOptionsJson)` | Switches active tab by `tabId` or `{ index, urlContains, titleContains }` on CDP. | アクティブなタブを切り替えます（CDP）。 |
| `closeTab(sessionId, tabId)` | Closes a tab (when more than one tab is open) on CDP. | 指定タブを閉じます（CDP）。 |

### `webauto.workflow()` (`WorkflowApi` — 3 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `validate(String workflowJson)` | Validates JSON workflow definition syntax and nested steps synchronously (`{valid, stepCount, errors}`). | ワークフロー定義 JSON の構文とネストステップを同期検証します。 |
| `run(String sessionId, String workflowJson, String optionsJson)` | Executes inline JSON workflow on `sessionId` and returns `taskId`. | インライン JSON ワークフローを `sessionId` 上で実行します。 |
| `runFile(String sessionId, String path, String optionsJson)` | Loads workflow JSON from sandboxed `path` and executes it on `sessionId`. | サンドボックス内ファイル `path` のワークフローを読み込み実行します。 |

### `webauto.agent()` (`AgentApi` — 6 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `setProfile(String name, String configJson)` | Creates or updates named LLM agent profile `name` (`provider`: `"openai"` / `"anthropic"`). | 名前付きエージェントプロファイル `name` を登録・更新します。 |
| `useProfile(String name)` | Selects active agent profile `name`. | 使用する既定プロファイルを `name` へ切り替えます。 |
| `removeProfile(String name)` | Deletes profile `name`. | プロファイル `name` を削除します。 |
| `profileInfo(String name)` | Returns redacted JSON configuration for `name`. | `name` の設定情報（秘密情報マスク済み JSON）を返します。 |
| `listProfiles()` | Lists registered agent profiles. | 登録済みエージェントプロファイル一覧を返します。 |
| `run(String sessionId, String goal, String optionsJson)` | Starts an autonomous multi-step agent loop toward `goal` on `sessionId`. | 自然言語の目標 `goal` に向けて自律エージェントループを実行します。 |

### `webauto.tools()` (`ToolsApi` — 2 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `schema()` | Returns JSON schema describing the `20` built-in `browser_*` tools. | 組込み済み `20` 種の `browser_*` ツール定義 JSON スキーマを返します。 |
| `execute(String sessionId, String toolName, String argsJson)` | Invokes named automation tool `toolName` directly on `sessionId` with `argsJson`. | ツール名 `toolName` を引数 `argsJson` で直接実行します。 |

### `webauto.policy()` (`PolicyApi` — 3 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `get()` | Returns active automation safety policy JSON. | 現在の自動化セキュリティポリシー JSON を返します。 |
| `set(String configJson)` | Updates policy rules (`allowedSchemes`, `allowedHosts`, `blockedHosts`, `confirmKeywords`, `allowRemoteCdp`, `allowCustomExecutable`, `redactPasswords`, `maxSessions`, `maxWorkflowSteps`, `maxAgentSteps`, `defaultTimeoutMs`). | ポリシー設定（`configJson`）を更新します。 |
| `reset()` | Restores default safety policy rules. | ポリシー設定を既定値へリセットします。 |

### `webauto.tasks()` (`TaskApi` — 9 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `isIdle()` | Returns `true` when no workflow/agent task is running. | 実行中のワークフロー／エージェントタスクがない場合 `true` を返します。 |
| `active()` | Returns JSON array of active background tasks. | 実行中タスク一覧 JSON を返します。 |
| `list()` | Returns JSON list of active and recent tasks. | 実行中および直近タスク一覧 JSON を返します。 |
| `status(String taskId)` | Returns JSON status for `taskId`. | 指定 `taskId` の状態 JSON を返します。 |
| `result(String taskId)` | Returns completion result JSON for `taskId`. | 指定 `taskId` の完了結果 JSON を返します。 |
| `latestResult()` | Returns result JSON for the most recently completed task. | 直近完了タスクの結果 JSON を返します。 |
| `cancel(String taskId)` | Requests cancellation of `taskId`. | 指定 `taskId` のキャンセルを要求します。 |
| `cancelAll()` | Cancels all active automation tasks and returns count cancelled. | すべての実行中タスクをキャンセルし件数を返します。 |
| `confirm(String confirmId, boolean approved)` | Approves (`true`) or denies (`false`) a gated confirmation request `confirmId`. | 確認ゲート要求 `confirmId` を承認（`true`）または拒否（`false`）します。 |

---

## Selectors, Keyboard Chords & Workflow Control Flow / セレクター・キー入力・ワークフロー制御

- **Target Selectors / 対象セレクター**:
  - Snapshot ref: `e1` or `@e1`
  - CSS (including Shadow DOM traversal): `#submit`, `button.primary`
  - Label / Placeholder / ARIA role: `label=ユーザー名`, `placeholder=検索`, `role=combobox[name="都道府県"]`, `role=switch[name="Dark Mode"]`
  - Text match (interactive controls + headings/text leaves): `text=Sign In`
  - XPath: `xpath=//button[@type='submit']`
  - Disambiguation suffix: `button.item >> nth=1`, `tr.row >> nth=-1`
- **Keyboard Chords / キーボード入力**:
  - `Enter`, `Tab`, `Escape`, `Backspace`, `Delete`, `Insert`, `Home`, `End`, `PageUp`, `PageDown`, `ArrowUp/Down/Left/Right`, `F1`–`F12`, `Control+a`, `Shift+Tab`, `Alt+ArrowLeft`, `Meta+Enter`
- **Workflow Step Actions / ワークフローアクション**:
  - **Navigation & Frames / 遷移・フレーム・タブ**: `navigate` (`open`), `back`, `forward`, `reload`, `frames`, `switchFrame` (`frame`), `tabs`, `newTab`, `switchTab`, `closeTab`
  - **Input & Mouse / 入力・マウス操作**: `click`, `hover`, `doubleClick` (`dblClick`), `rightClick` (`contextMenu`), `dragAndDrop` (`drag`), `focus`, `clear`, `type` (`fill`), `select`, `check`, `press`, `scroll`, `uploadFile`
  - **Observe, Wait & Assert / 監視・待機・検証**: `waitFor` (`wait`), `assert`, `extract`, `snapshot`, `screenshot`, `printToPdf` (`pdf`), `waitForResponse`, `setDownloadDir`, `waitForDownload`, `eval`, `confirm`, `log`
  - **Cookies, Storage & Dialogs / セッション状態・ダイアログ**: `setCookies`, `clearCookies`, `deleteCookie`, `getStorage`, `setStorage`, `clearStorage`, `exportState`, `importState`, `dialog` (`handleDialog`), `dialogs`, `setHeaders`
  - **Variables, Data I/O & Control Flow / 変数・データ入出力・制御構文**:
    - `setVar` (`set`), `appendVar` (`push`)
    - `readData` (`readFile`) / `writeData` (`writeFile`, `saveFile`) — sandboxed JSON, RFC-4180 CSV (with optional `bom: true`, `append: true`, `headers`), and text
    - `if` (`condition`, `then`, `else`), `forEach` (`items`, `as`, `indexAs`, `steps`), `while` (`condition`, `maxIterations`, `indexAs`, `steps`), `try` (`try`/`steps`, `catch`, `finally`, `errorVar`), `call` (`subWorkflow` with `path`, `vars`, `saveAs`), `llmDecide`
  - **Assert / Condition Operators / 比較演算子**:
    - Variable/value checks: `equals`, `notEquals`, `contains`, `notContains`, `regex`, `notEmpty`, `gt`, `gte`, `lt`, `lte`, `length`, `minLength`, `maxLength`, `in`, plus `not: true` negation
    - DOM checks: `exists`, `visible`, `enabled`, `checked`, `state` (`visible`/`hidden`/`attached`/`detached`/`enabled`/`disabled`), `text`, `textGone`, `value`, `valueContains`, `count`, `minCount`, `maxCount`, `urlContains`, `urlRegex`, `ready`, `js`/`expression`, `networkIdle`

---

## Usage Examples / 使用例

```javascript
window.onWebAutoEvent = function (eventJson) {
    const ev = JSON.parse(eventJson);
    if (ev.event === "confirm_required") {
        // Inspect ev.action, ev.target, ev.detail before approving
        window.webauto.tasks().confirm(ev.confirmId, true);
    } else if (ev.event === "done" && ev.kind === "session_create") {
        const sid = ev.result.sessionId;
        const wf = {
            name: "export-orders",
            vars: { pageUrl: "http://127.0.0.1:8080/orders" },
            steps: [
                { action: "navigate", url: "{{pageUrl}}" },
                { action: "waitFor", selector: "table#orders", networkIdle: true },
                { action: "extract", table: "table#orders", saveAs: "rows" },
                { action: "assert", var: "rows", minLength: 1 },
                { action: "writeData", path: "output/orders.csv", var: "rows", bom: true }
            ]
        };
        window.webauto.workflow().run(sid, JSON.stringify(wf), "{}");
    } else {
        console.log("WebAuto event:", ev);
    }
};

window.webauto.onEvent("onWebAutoEvent");

// Adjust safety policy & inspect status
window.webauto.policy().set(JSON.stringify({
    allowedHosts: ["127.0.0.1", "localhost"],
    confirmKeywords: ["delete", "submit"]
}));
console.log("WebAuto status:", JSON.parse(window.webauto.status()));

// Create isolated session asynchronously (results delivered via onEvent "done")
window.webauto.sessions().create(JSON.stringify({
    engine: "webview",
    width: 1280,
    height: 800
}));
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

According to `WebAuto/pom.xml` and `WebAuto/src/main/resources/ken/mizoguch/webviewer/webauto/licenses.txt`:

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| DecoTofu `PluginKit` (`webviewer-plugin-kit`) | `2026.10.11` | Project License | Shaded |
| DecoTofu `PluginApi` (`webviewer-plugin-api`) | `2026.10.11` | Project License | `provided` |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| JDK 21 (`java.net.http`, `java.desktop`) & JavaFX | Host JDK | GPLv2 w/ Classpath Exception | Host runtime |

No external third-party JARs are shaded into `WebAuto.jar`.

外部サードパーティ製 JAR は `WebAuto.jar` にシェード同梱されていません。
