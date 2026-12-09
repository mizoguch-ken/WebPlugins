# WebAuto Plugin (`window.webauto`) / WebAuto プラグイン

Bilingual browser automation & AI agent orchestration plugin for DecoTofu WebViewer (`WebPlugins/WebAuto`, version `1.0.0`), exposing `window.webauto` for managed browser sessions, DOM/visual page control, JSON workflow execution, LLM-driven browser agents, policy enforcement, and interactive confirmation tasks.

DecoTofu WebViewer 向けのブラウザ自動操作・自律エージェント統合プラグイン（`WebPlugins/WebAuto`、バージョン `1.0.0`）です。`window.webauto` を通じてブラウザセッション管理、DOM／スクリーンショット操作、JSON ワークフロー実行、LLM エージェント制御、セキュリティポリシー管理、承認タスク連携を提供します。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup, i18n, Theme & Security Model / ポップアップ・多言語・テーマ・セキュリティ](#popup-i18n-theme--security-model--ポップアップ多言語テーマセキュリティ)
- [Top-Level API (`WebAuto.JsApi` — 12 Methods) / トップレベル API](#top-level-api-webautojsapi--12-methods--トップレベル-api)
- [Status JSON Schema (`webauto.status()`) / ステータス JSON スキーマ](#status-json-schema-webautostatus--ステータス-json-スキーマ)
- [Sub-Facades / サブファサード API 一覧](#sub-facades--サブファサード-api-一覧)
  - [`webauto.sessions()` (`SessionApi` — 8 Methods)](#webautosessions-sessionapi--8-methods)
  - [`webauto.page()` (`PageApi` — 19 Methods)](#webautopage-pageapi--19-methods)
  - [`webauto.workflow()` (`WorkflowApi` — 3 Methods)](#webautoworkflow-workflowapi--3-methods)
  - [`webauto.agent()` (`AgentApi` — 6 Methods)](#webautoagent-agentapi--6-methods)
  - [`webauto.tools()` (`ToolsApi` — 2 Methods)](#webautotools-toolsapi--2-methods)
  - [`webauto.policy()` (`PolicyApi` — 3 Methods)](#webautopolicy-policyapi--3-methods)
  - [`webauto.tasks()` (`TaskApi` — 9 Methods)](#webautotasks-taskapi--9-methods)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.webauto`
- **Plugin Version / バージョン (`webauto.version()`)**: `"1.0.0"` (`WebAuto.VERSION`)
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Runtime Dependencies / 実行基盤**: JDK 21（`java.net.http`, `java.desktop`）＋ ホスト JavaFX ＋ `webviewer-plugin-kit`（外部サードパーティ製 JAR への依存なし）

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
  - `webauto.policy()` enforces execution guardrails, and `webauto.tasks().confirm(confirmId, approved)` handles human-in-the-loop approval for gated actions.
  - `webauto.policy()` による安全ガードレールと `webauto.tasks().confirm(confirmId, approved)` による対話的承認をサポートします。

---

## Top-Level API (`WebAuto.JsApi` — 12 Methods) / トップレベル API

All 12 public methods exposed directly on `window.webauto` (`WebAuto.JsApi`):

`window.webauto`（`WebAuto.JsApi`）に直接公開されている全 12 メソッドです（`close()` は含みません）。

| Method / メソッド | Return / 戻り値 | Description (EN) | 説明 (JA) |
|---|---|---|---|
| `licenses()` | `String` | Returns bundled third-party license text. | 同梱ライセンス情報を返します。 |
| `version()` | `String` | Returns plug-in version (`"1.0.0"`). | プラグインバージョン（`"1.0.0"`）を返します。 |
| `lastError()` | `String` | Returns the last recorded error message. | 直近のエラーメッセージを返します。 |
| `onEvent(func)` | `Boolean` / `void` | Registers global JavaScript callback name (`func`) for progress, confirmation prompts, and agent events. | 進捗・確認要求・エージェントイベントを受け取るコールバック関数名を登録します。 |
| `status()` | `String` | Returns JSON snapshot of `version`, `idle`, `activeTaskCount`, `sessions`, `policy`, and `activeTasks`. | バージョン・待機状態・セッション・ポリシー・実行中タスクの JSON を返します。 |
| `sessions()` | `SessionApi` | Returns browser session lifecycle management sub-API. | ブラウザセッション管理サブ API を返します。 |
| `page()` | `PageApi` | Returns page navigation, DOM interaction, and extraction sub-API. | ページ遷移・DOM 操作・抽出用サブ API を返します。 |
| `workflow()` | `WorkflowApi` | Returns declarative workflow validation & execution sub-API. | ワークフロー検証・実行用サブ API を返します。 |
| `agent()` | `AgentApi` | Returns autonomous goal-driven browser agent sub-API. | 自律ブラウザエージェント用サブ API を返します。 |
| `tools()` | `ToolsApi` | Returns tool schema inspection and direct execution sub-API. | ツールスキーマ照会・直接実行サブ API を返します。 |
| `policy()` | `PolicyApi` | Returns automation safety policy configuration sub-API. | 自動化セキュリティポリシー管理サブ API を返します。 |
| `tasks()` | `TaskApi` | Returns async task inspection, cancellation, and confirmation sub-API. | 非同期タスク監視・停止・承認サブ API を返します。 |

---

## Status JSON Schema (`webauto.status()`) / ステータス JSON スキーマ

`window.webauto.status()` returns a JSON object with the following fields:

`window.webauto.status()` は次のキーを含む JSON 文字列を返します。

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

### `webauto.sessions()` (`SessionApi` — 8 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `detectBrowsers()` | Scans installed compatible browsers/drivers on the host and returns JSON summary. | システム上で利用可能なブラウザ・ドライバを検出します。 |
| `create(String configJson)` | Opens a new browser automation session (`webview` / `cdp`, headless/visible, viewport, etc.) and returns session ID JSON. | 設定 JSON に基づき新しいブラウザセッションを開始します。 |
| `close(String sessionId)` | Closes `sessionId`. | 指定セッション `sessionId` を閉じます。 |
| `closeAll()` | Closes all open automation sessions and returns count closed. | すべての自動化セッションを閉じ、終了件数を返します。 |
| `list()` | Returns JSON list of active sessions. | アクティブなセッション一覧 JSON を返します。 |
| `info(String sessionId)` | Returns detailed metadata JSON for `sessionId`. | 指定セッションの詳細情報 JSON を返します。 |
| `show(String sessionId)` | Makes the browser window for `sessionId` visible. | 指定セッションのブラウザウィンドウを表示します。 |
| `hide(String sessionId)` | Hides the browser window for `sessionId`. | 指定セッションのブラウザウィンドウを非表示にします。 |

### `webauto.page()` (`PageApi` — 19 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `navigate(String sessionId, String url)` | Navigates `sessionId` to `url`. | 指定 `url` へ遷移します。 |
| `back(String sessionId)` | Navigates back in session history. | ブラウザ履歴を 1 つ戻ります。 |
| `forward(String sessionId)` | Navigates forward in session history. | ブラウザ履歴を 1 つ進みます。 |
| `reload(String sessionId)` | Reloads the active page. | 現在のページを再読み込みします。 |
| `snapshot(String sessionId, String optionsJson)` | Captures structured accessibility/DOM snapshot JSON for scripts or LLM reasoning. | ページ構造・DOM スナップショット JSON を取得します。 |
| `screenshot(String sessionId, String optionsJson)` | Captures page screenshot (PNG Base64/Data or file as configured). | ページのスクリーンショットを取得します。 |
| `click(String sessionId, String target)` | Clicks element identified by selector/reference `target`. | `target` で指定された要素をクリックします。 |
| `type(String sessionId, String target, String text, String optionsJson)` | Types `text` into `target` with options (clear, submit, delay, etc.). | `target` へテキスト `text` を入力します。 |
| `select(String sessionId, String target, String value)` | Selects dropdown option `value` on `target`. | セレクト要素 `target` の値 `value` を選択します。 |
| `check(String sessionId, String target, boolean checked)` | Sets checkbox/radio checked state on `target`. | チェックボックス／ラジオ `target` の選択状態を `checked` に設定します。 |
| `press(String sessionId, String key)` | Dispatches keyboard key press `key`. | キーボード入力 `key` を送信します。 |
| `scroll(String sessionId, String optionsJson)` | Scrolls the viewport or target container according to `optionsJson`. | `optionsJson` に従いページまたは要素をスクロールします。 |
| `waitFor(String sessionId, String conditionJson)` | Waits until DOM/URL/network condition in `conditionJson` is satisfied. | `conditionJson` の条件が満たされるまで待機します。 |
| `extract(String sessionId, String schemaJson)` | Extracts structured data from the page matching `schemaJson`. | `schemaJson` に沿ってページから構造化データを抽出します。 |
| `eval(String sessionId, String script)` | Evaluates JavaScript `script` inside the page context of `sessionId`. | 対象ページのコンテキストで JavaScript `script` を評価します。 |
| `uploadFile(String sessionId, String target, String localPath)` | Attaches file `localPath` to file input `target`. | ファイル入力 `target` へローカルファイル `localPath` を指定します。 |
| `setViewport(String sessionId, int width, int height)` | Resizes the session viewport to `width x height`. | ビューポートサイズを `width x height` に変更します。 |
| `cookies(String sessionId)` | Returns cookies for `sessionId` as JSON. | 対象セッションの Cookie 一覧 JSON を返します。 |
| `clearCookies(String sessionId)` | Clears cookies in `sessionId`. | 対象セッションの Cookie を消去します。 |

### `webauto.workflow()` (`WorkflowApi` — 3 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `validate(String workflowJson)` | Validates JSON workflow definition syntax and step schemas without running it. | ワークフロー定義 JSON の構文とステップ構造を検証します。 |
| `run(String sessionId, String workflowJson, String optionsJson)` | Executes inline JSON workflow on `sessionId`. | インライン JSON ワークフローを `sessionId` 上で実行します。 |
| `runFile(String sessionId, String path, String optionsJson)` | Loads workflow JSON from `path` and executes it on `sessionId`. | ファイル `path` のワークフローを読み込み `sessionId` 上で実行します。 |

### `webauto.agent()` (`AgentApi` — 6 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `setProfile(String name, String configJson)` | Creates or updates named LLM agent profile `name`. | 名前付きエージェントプロファイル `name` を登録・更新します。 |
| `useProfile(String name)` | Selects active agent profile `name`. | 使用する既定プロファイルを `name` へ切り替えます。 |
| `removeProfile(String name)` | Deletes profile `name`. | プロファイル `name` を削除します。 |
| `profileInfo(String name)` | Returns redacted JSON configuration for `name`. | `name` の設定情報（秘密情報マスク済み JSON）を返します。 |
| `listProfiles()` | Lists registered agent profiles. | 登録済みエージェントプロファイル一覧を返します。 |
| `run(String sessionId, String goal, String optionsJson)` | Starts an autonomous multi-step agent loop toward `goal` on `sessionId`. | 自然言語の目標 `goal` に向けて自律エージェントループを実行します。 |

### `webauto.tools()` (`ToolsApi` — 2 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `schema()` | Returns JSON schema describing built-in browser automation tools available to agents. | エージェント向けに公開された組込みブラウザ操作ツールの JSON スキーマを返します。 |
| `execute(String sessionId, String toolName, String argsJson)` | Invokes named automation tool `toolName` directly on `sessionId` with `argsJson`. | ツール名 `toolName` を引数 `argsJson` で直接実行します。 |

### `webauto.policy()` (`PolicyApi` — 3 Methods)

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `get()` | Returns active automation safety policy JSON. | 現在の自動化セキュリティポリシー JSON を返します。 |
| `set(String configJson)` | Updates policy rules (`configJson`). | ポリシー設定（`configJson`）を更新します。 |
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

## Usage Examples / 使用例

```javascript
window.onWebAutoEvent = function (eventJson) {
    const ev = JSON.parse(eventJson);
    if (ev.type === "confirmRequired") {
        // Prompt user or inspect ev before approving
        window.webauto.tasks().confirm(ev.confirmId, true);
    } else {
        console.log("WebAuto event:", ev);
    }
};

window.webauto.onEvent("onWebAutoEvent");

// Adjust safety policy & inspect status
window.webauto.policy().set(JSON.stringify({ requireConfirmForSubmit: true }));
console.log("WebAuto status:", JSON.parse(window.webauto.status()));

// Create session (e.g. built-in WebView or Chrome CDP), navigate, snapshot, click, run workflow
const session = JSON.parse(window.webauto.sessions().create(JSON.stringify({
    engine: "webview",
    width: 1280,
    height: 800
})));

const sid = session.sessionId;
window.webauto.page().navigate(sid, "http://127.0.0.1:8080/");
const snap = JSON.parse(window.webauto.page().snapshot(sid, "{}"));
console.log("Snapshot:", snap);

window.webauto.page().click(sid, "#login-btn");

const wf = JSON.stringify({
    steps: [
        { action: "waitFor", condition: { selector: "#dashboard" } },
        { action: "extract", schema: { title: "h1" } }
    ]
});
window.webauto.workflow().run(sid, wf, "{}");
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

According to `WebAuto/pom.xml` and `WebAuto/licenses.txt`:

`WebAuto/pom.xml` および `WebAuto/licenses.txt` の構成は以下のとおりです。

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| DecoTofu `PluginKit` (`webviewer-plugin-kit`) | `2026.10.11` | Project License | Shaded |
| DecoTofu `PluginApi` (`webviewer-plugin-api`) | `2026.10.11` | Project License | `provided` |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| JDK 21 (`java.net.http`, `java.desktop`) & JavaFX | Host JDK | GPLv2 w/ Classpath Exception | Host runtime |

No external third-party JARs are shaded into `WebAuto.jar`.

外部サードパーティ製 JAR は `WebAuto.jar` にシェード同梱されていません。
