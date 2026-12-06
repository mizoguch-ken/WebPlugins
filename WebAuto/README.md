# WebPlugins WebAuto

## Overview / 概要

* **WebAuto** (`webauto`) is an external `WebViewer` plug-in providing unified browser automation across **isolated JavaFX `WebView` windows** (`engine: "webview"`) and **Chrome / Edge via Chrome DevTools Protocol** (`engine: "cdp"`).
* **WebAuto**（`webauto`）は、隔離された専用 **JavaFX `WebView` ウィンドウ**（`engine: "webview"`）と、**Chrome / Edge（CDP / Chrome DevTools Protocol）**（`engine: "cdp"`）の双方を同一 API で切替操作できる `WebViewer` 用外部プラグインです。
* Automation runs asynchronously on Java 21 virtual threads without blocking the JavaFX UI thread or leaking DecoTofu/WebPlugins bridges into target pages. It supports:
  1. **Deterministic business workflows** (`webauto.workflow()`): templating (`{{var}}`), retries, conditionals (`if`), loops (`forEach`), data extraction, assertions, and human-in-the-loop confirmations.
  2. **Hybrid `llmDecide` steps** and **turnkey LLM agent automation** (`webauto.agent()`): OpenAI-compatible (OpenAI, Ollama, llama.cpp, vLLM, Azure) and Anthropic Messages APIs with optional vision screenshots.
  3. **Custom JS + `window.llm` orchestration** (`webauto.tools()`): canonical OpenAI tool schemas and direct async tool execution alongside `Llm.jar`.

---

## Installation / 導入方法

1. Build `WebAuto/target/WebAuto.jar`:
   ```bash
   mvn -B -pl WebAuto -am package
   ```
2. Copy `WebAuto/target/WebAuto.jar` into `<appDir>/web/plugins/WebAuto.jar` (and `Llm/target/Llm.jar` alongside it if combining with `window.llm`).
3. Reload or restart DecoTofu. On trusted pages (`web/`), `window.webauto` is registered before `setup()` runs.

---

## Event Stream (`webauto.onEvent(func)`) / イベント通知

* Callback: `function onWebAutoEvent(eventJson) { var ev = JSON.parse(eventJson); ... }`
* Detached and queue-cleared automatically on page reload or navigation away.

| `ev.event` | Payload / 形式 |
| :--- | :--- |
| `"started"` | `{"event":"started","taskId":"task-1","kind":"...","sessionId":"..."}` |
| `"step"` | `{"event":"step","taskId":"...","sessionId":"...","step":{"index":0,"action":"click","ok":true,"elapsedMs":...}}` |
| `"agent_step"` | `{"event":"agent_step","taskId":"...","sessionId":"...","agentStep":{"step":1,"url":"...","toolCalls":[...]}}` |
| `"confirm_required"` | `{"event":"confirm_required","confirmId":"confirm-1","taskId":"...","sessionId":"...","action":"...","target":"...","detail":"..."}` |
| `"done"` | `{"event":"done","taskId":"...","kind":"...","sessionId":"...","result":<object>}` |
| `"cancelled"` | `{"event":"cancelled","taskId":"...","kind":"...","sessionId":"...","result":<object>}` |
| `"error"` | `{"event":"error","taskId":"...","kind":"...","sessionId":"...","error":{"kind":"...","taskId":"...","error":"...","code":"..."}}` |

---

## API Reference / API リファレンス (`window.webauto`)

* Top-level: `version()`, `lastError()`, `status()`, `onEvent(func)`, `licenses()`

### 1. `webauto.sessions()`
* `String detectBrowsers()` — Synchronous JSON array of locally installed Chrome / Edge / Chromium / Brave executables.
* `String create(String configJson)` — Async `taskId`. Config: `{"engine":"webview"|"cdp", "id":"my-session", "visible":true, "width":1280, "height":800, "url":"https://...", "cdpUrl":"http://127.0.0.1:9222", "executablePath":"...", "profileDir":"profiles/work", "autoDismissDialogs":true, "userAgent":"..."}`.
* `Boolean close(String sessionId)` / `Integer closeAll()` / `String list()` / `String info(String sessionId)` / `Boolean show(String sessionId)` / `Boolean hide(String sessionId)`.

### 2. `webauto.page()` *(all return async `taskId`)*
* Navigation: `navigate(sessionId, url)`, `back(sessionId)`, `forward(sessionId)`, `reload(sessionId)`
* Observation:
  * `snapshot(sessionId, optionsJson)` — Returns `{url, title, readyState, elements:[{ref:"e1", tag, type, label, text, value, rect}], text}` and maps `e1`, `e2`, ... on the page. Password values are masked (`"***"`) when `policy.redactPasswords` is `true`.
  * `screenshot(sessionId, optionsJson)` — `{fullPage?, savePath?, includeDataUrl?}` (`savePath` sandboxed under `webPath`, excluding `plugins/`; ignored during autonomous agent runs).
* Interaction: `click(sessionId, target)`, `type(sessionId, target, text, optionsJson)`, `select(sessionId, target, value)`, `check(sessionId, target, checked)`, `press(sessionId, key)`, `scroll(sessionId, optionsJson)`, `waitFor(sessionId, conditionJson)`
* Data & Browser State: `extract(sessionId, schemaJson)`, `eval(sessionId, script)`, `uploadFile(sessionId, target, localPath)` *(CDP engine, sandboxed)*, `setViewport(sessionId, width, height)`, `cookies(sessionId)`, `clearCookies(sessionId)`

> **Target syntax** (`target`): element ref (`"e3"`), CSS selector (`"#submit-btn"`), visible text (`"text=Submit"`), or XPath (`"xpath=//button[contains(.,'Save')]"`).

### 3. `webauto.workflow()`
* `String validate(String workflowJson)` — Synchronous validation `{valid, stepCount, errors}`.
* `String run(String sessionId, String workflowJson, String optionsJson)` — Async `taskId`.
* `String runFile(String sessionId, String path, String optionsJson)` — Async `taskId` reading JSON file inside `webPath`.
* Step actions: `navigate`, `back`, `forward`, `reload`, `waitFor`, `click`, `type`/`fill`, `select`, `check`, `press`, `scroll`, `extract`, `assert`, `snapshot`, `screenshot`, `eval`, `uploadFile`, `confirm`, `setVar`, `if`, `forEach`, and hybrid `llmDecide`. Supports `{{var}}` / `{{a.b}}` templating, `retries`, `retryDelayMs`, `timeoutMs`, and `continueOnError`.

### 4. `webauto.agent()`
* Profile management: `setProfile(name, configJson)`, `useProfile(name)`, `removeProfile(name)`, `profileInfo(name)`, `listProfiles()`.
* `String run(String sessionId, String goal, String optionsJson)` — Async `taskId`. Options: `{"profile":"default", "maxSteps":15, "startUrl":"https://...", "includeScreenshot":false, "confirmActions":["browser_click"], "systemPrompt":"...", "temperature":0.1, "maxTokens":2048}`.

### 5. `webauto.tools()`
* `String schema()` — Synchronous JSON array of OpenAI-compatible `browser_*` tools (`browser_navigate`, `browser_snapshot`, `browser_click`, `browser_type`, `browser_select`, `browser_check`, `browser_press`, `browser_scroll`, `browser_wait`, `browser_extract`, `browser_screenshot`, `browser_back`, `browser_done`).
* `String execute(String sessionId, String toolName, String argsJson)` — Async `taskId`.

### 6. `webauto.policy()`
* `String get()` / `String set(String configJson)` / `String reset()`
* Defaults: `allowedSchemes: ["http","https"]`, `allowedHosts: []`, `blockedHosts: []`, `allowRemoteCdp: false` (loopback only), `allowCustomExecutable: false` (auto-detected Chromium binaries only unless explicitly allowed), `redactPasswords: true`, `maxSessions: 4`, `maxWorkflowSteps: 500`, `maxAgentSteps: 100`, `defaultTimeoutMs: 15000`, `confirmKeywords: []`.
* Both `webview` and `cdp` enforce `allowedSchemes` / `allowedHosts` / `blockedHosts` on HTTP redirects, history navigation, and in-page transitions.

### 7. `webauto.tasks()`
* `Boolean isIdle()`, `String active()`, `String list()`, `String status(taskId)`, `String result(taskId)`, `String latestResult()`, `Boolean cancel(taskId)`, `Integer cancelAll()`, `Boolean confirm(confirmId, approved)`.

---

## Examples / 使用例

### 1. Deterministic Business Workflow (`webview` / `cdp` Switchable) / 定型業務ワークフロー
```javascript
var pending = {};

window.onWebAuto = function (json) {
    var ev = JSON.parse(json);
    if (ev.event === "confirm_required") {
        // Confirm critical action before proceeding
        var ok = window.confirm(ev.action + " -> " + ev.target + "\n" + ev.detail);
        webauto.tasks().confirm(ev.confirmId, ok);
    } else if (ev.event === "done" && pending[ev.taskId]) {
        pending[ev.taskId](ev.result);
        delete pending[ev.taskId];
    }
};

function runPortalWorkflow(useChrome) {
    webauto.onEvent("onWebAuto");
    var tCreate = webauto.sessions().create(JSON.stringify({
        id: "portal",
        engine: useChrome ? "cdp" : "webview",
        visible: true
    }));
    pending[tCreate] = function () {
        var wf = {
            name: "Daily Status Export",
            vars: { portalUrl: "https://intranet.example.com/orders", keyword: "PENDING" },
            steps: [
                { action: "navigate", url: "{{portalUrl}}" },
                { action: "waitFor", target: "#order-table", state: "visible" },
                { action: "type", target: "#filter", text: "{{keyword}}", submit: true, retries: 2 },
                { action: "extract", saveAs: "orders", table: "#order-table", maxRows: 50 },
                { action: "assert", var: "orders", notEmpty: true },
                { action: "confirm", message: "Submit batch approval?" },
                { action: "click", target: "text=Approve All" }
            ]
        };
        var tWf = webauto.workflow().run("portal", JSON.stringify(wf), null);
        pending[tWf] = function (res) {
            console.log("Extracted orders:", JSON.stringify(res.extracted.orders));
        };
    };
}
```

### 2. JS + `window.llm` Custom Orchestration (`webauto.tools()`) / `Llm` プラグインとの組み合わせ
```javascript
function askLlmWithBrowserTools(sessionId, userGoal) {
    var tools = JSON.parse(webauto.tools().schema());
    var messages = [
        { role: "system", content: "Use the browser_* tools to inspect and interact with the page." },
        { role: "user", content: userGoal }
    ];
    // Pass tools to window.llm.remote().chat(...), then on each tool_call execute:
    // var taskId = webauto.tools().execute(sessionId, tc.name, tc.arguments);
}
```

### 3. Autonomous Agent (`webauto.agent()`) & Hybrid `llmDecide` / 自律エージェントとハイブリッド処理
```javascript
function runAutonomousTask() {
    webauto.agent().setProfile("ollama", JSON.stringify({
        provider: "openai",
        baseUrl: "http://127.0.0.1:11434/v1",
        model: "qwen2.5:14b"
    }));
    // Either run end-to-end autonomously:
    webauto.agent().run("portal", "Search for invoice INV-2026 and extract the total amount.", JSON.stringify({
        startUrl: "https://intranet.example.com",
        maxSteps: 12,
        includeScreenshot: false,
        confirmActions: ["browser_click"]
    }));
}
```

---

## Build & Test / ビルド・テスト

```bash
mvn -B -pl WebAuto -am test
mvn -B -pl WebAuto -am package
```

## Licenses / ライセンス

* `webauto.licenses()` displays `licenses.txt`. `WebAuto.jar` bundles `PluginKit` (`webviewer-plugin-kit`) and uses standard JDK 21 `java.net.http` and host-supplied `Gson`.
