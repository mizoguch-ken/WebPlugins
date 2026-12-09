# Llm Plugin (`window.llm`) / Llm プラグイン

Bilingual local & remote LLM orchestration plugin for DecoTofu WebViewer (`WebPlugins/Llm`, version `2.0.0`), exposing `window.llm` for in-process Java CPU Transformer inference/continual learning, OpenAI-compatible remote endpoints, conversation sessions, RAG indexing, persistent instinct/cognition memory, and multi-lane async task control.

DecoTofu WebViewer 向けのローカル／リモート統合 LLM プラグイン（`WebPlugins/Llm`、バージョン `2.0.0`）です。インプロセス Java CPU Transformer（[LlmCore](../LlmCore/README.md)）による学習・生成・継続学習、リモート API 呼び出し、セッション管理、RAG 検索、永続メモリ、非同期タスク制御を `window.llm` として提供します。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup & Security Model / ポップアップとセキュリティモデル](#popup--security-model--ポップアップとセキュリティモデル)
- [Top-Level API (`Llm.JsApi` — 11 Methods) / トップレベル API](#top-level-api-llmjsapi--11-methods--トップレベル-api)
- [Status JSON Schema (`llm.status()`) / ステータス JSON スキーマ](#status-json-schema-llmstatus--ステータス-json-スキーマ)
- [Sub-Facades / サブファサード API 一覧](#sub-facades--サブファサード-api-一覧)
  - [`llm.local()` (`LocalApi` — 15 JS Methods)](#llmlocal-localapi--15-js-methods)
  - [`llm.local().continual()` (`ContinualApi` — 16 Methods)](#llmlocalcontinual-continualapi--16-methods)
  - [`llm.remote()` (`RemoteApi` — 10 JS Methods)](#llmremote-remoteapi--10-js-methods)
  - [`llm.sessions()` (`SessionApi` — 12 Methods)](#llmsessions-sessionapi--12-methods)
  - [`llm.rag()` (`RagApi` — 13 Methods)](#llmrag-ragapi--13-methods)
  - [`llm.memory()` (`MemoryApi` — 20 Methods)](#llmmemory-memoryapi--20-methods)
  - [`llm.tasks()` (`TaskApi` — 11 Methods)](#llmtasks-taskapi--11-methods)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.llm`
- **Architecture Version / バージョン (`llm.version()`)**: `"2.0.0"`
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Local Engine / ローカルエンジン**: `llm-core`（純粋 Java によるインプロセス CPU Transformer・JNI／ネイティブ依存なし）
- **Remote Transport / リモート通信**: 標準 JDK HTTP Client（`java.net.http`）による非同期・ストリーミング通信

`Llm` separates JavaScript access into a small 11-method top-level facade (`Llm.JsApi`) and seven task-oriented sub-facades (`local`, `remote`, `sessions`, `rag`, `memory`, `tasks`, plus `local().continual()`).

`window.llm`（`Llm.JsApi`）は 11 個のトップレベルメソッドと用途別の 7 つのサブファサードを通じて機能を提供します。

---

## Popup & Security Model / ポップアップとセキュリティモデル

- **Popup Isolation (`PopupPolicy.ISOLATED`) / ポップアップ分離**:
  - Every popup window or isolated frame receives a distinct `Llm` instance with independent local model state, remote profiles, sessions, RAG store, persistent memory, and task queue.
  - Note that `close()` is a host-side lifecycle hook on `Llm`, **not** exposed on `Llm.JsApi`.
  - ポップアップごとに独立した `Llm` インスタンスが生成され、モデル・プロファイル・セッション・タスクが分離されます。`close()` はホスト側ライフサイクルメソッドであり `JsApi` 上には公開されません。
- **Credential Redaction / 認証情報のマスク**:
  - `llm.status()` redacts secrets in remote profile summaries before returning JSON to page scripts.
  - `llm.status()` が返す JSON では、リモートプロファイルの秘密鍵・認証情報がマスクされます。

---

## Top-Level API (`Llm.JsApi` — 11 Methods) / トップレベル API

All 11 public methods exposed directly on `window.llm` (`Llm.JsApi`):

`window.llm`（`Llm.JsApi`）に直接公開されている全 11 メソッドです（`close()` は含みません）。

| Method / メソッド | Return / 戻り値 | Description (EN) | 説明 (JA) |
|---|---|---|---|
| `licenses()` | `String` | Returns bundled third-party license details. | 同梱サードパーティライセンス文字列を返します。 |
| `version()` | `String` | Returns plug-in architecture version (`"2.0.0"`). | プラグインアーキテクチャバージョン（`"2.0.0"`）を返します。 |
| `lastError()` | `String` | Returns the last recorded error message. | 直近のエラーメッセージを返します。 |
| `onEvent(func)` | `Boolean` / `void` | Registers global JavaScript event listener function name for streaming tokens, progress, and logs. | トークン・進捗・ログ等を受け取るグローバルイベント関数名を設定します。 |
| `status()` | `String` | Returns redacted JSON snapshot of local model, remote profiles, sessions, RAG, memory, and tasks. | ローカルモデル・リモート・セッション・RAG・メモリ・タスクの JSON スナップショットを返します。 |
| `local()` | `LocalApi` | Returns the local CPU Transformer sub-API. | ローカル CPU Transformer サブ API を返します。 |
| `remote()` | `RemoteApi` | Returns the remote HTTP profile/inference sub-API. | リモート HTTP プロファイル／推論サブ API を返します。 |
| `sessions()` | `SessionApi` | Returns the conversation session management sub-API. | 会話セッション管理サブ API を返します。 |
| `rag()` | `RagApi` | Returns the chunking, indexing, and vector retrieval sub-API. | チャンク分割・索引化・検索用 RAG サブ API を返します。 |
| `memory()` | `MemoryApi` | Returns the instinct & cognition memory sub-API. | インスティンクト／認知メモリ管理サブ API を返します。 |
| `tasks()` | `TaskApi` | Returns the multi-lane async task inspection and cancellation sub-API. | レーン別非同期タスク監視・キャンセル用サブ API を返します。 |

---

## Status JSON Schema (`llm.status()`) / ステータス JSON スキーマ

`window.llm.status()` builds a JSON object containing the following top-level fields (with remote secrets redacted):

`window.llm.status()` は以下のキーを持つ JSON オブジェクト（秘密情報はマスク済み）を返します。

| Key / キー | Type / 型 | Description (EN / JA) |
|---|---|---|
| `version` | `string` | `"2.0.0"` (`Llm.VERSION`) |
| `idle` | `boolean` | `taskApi.isIdle()`（全タスク待機中か） |
| `localIdle` | `boolean` | `taskApi.isLocalIdle()`（ローカルレーン待機中か） |
| `hasRemoteTasks` | `boolean` | `taskApi.hasRemoteTasks()`（リモートタスク実行中か） |
| `activeTaskCount` | `number` | Number of currently active tasks / 実行中タスク数 |
| `local` | `object \| null` | Local model metadata from `localService.modelInfo()` |
| `remote` | `object` | All remote profiles (`state`: `"asking"` or `"idle"`, secrets redacted) |
| `sessions` | `array` | Active session list summary / セッション一覧 |
| `rag` | `object \| null` | RAG index state summary / RAG インデックス状態 |
| `memory` | `object` | Memory status summary (`memoryApi.statusJsonObject()`) |
| `activeTasks` | `array` | List of active background task descriptors / 実行中タスク配列 |

---

## Sub-Facades / サブファサード API 一覧

### `llm.local()` (`LocalApi` — 15 JS Methods)

In-process local CPU Transformer lifecycle, tokenization, training, evaluation, generation, and continual learning access.

> **Note / 補足**: `LocalApi` also implements internal `LlmCoreListener` callbacks (`onProgress(int epoch, int epochs, long steps, double loss, double seconds)`, `onToken(String piece)`, `onLog(String message)`), which bridge progress and streamed tokens to `llm.onEvent(func)` rather than serving as JS-callable commands.

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `continual()` | Returns the `ContinualApi` sub-facade for continual learning & episodic feedback. | 継続学習・フィードバック用の `ContinualApi` を返します。 |
| `create(String configJson)` | Creates a new local Transformer model from `configJson`. | `configJson` から新規ローカル Transformer モデルを構築します。 |
| `load(String path)` | Loads a saved local model checkpoint from `path`. | `path` から保存済みローカルモデルを読み込みます。 |
| `save(String path)` | Saves the active local model checkpoint to `path`. | 現在のローカルモデルを `path` へ保存します。 |
| `unload()` | Unloads the active local model and releases memory. | アクティブなローカルモデルを解放します。 |
| `info()` | Returns JSON metadata for the active local model. | 現在のローカルモデルのメタデータ JSON を返します。 |
| `setOptimizer(String optionsJson)` | Updates optimizer hyperparameters (`optionsJson`). | オプティマイザ設定（`optionsJson`）を更新します。 |
| `tokenize(String text)` | Tokenizes `text` into a JSON array of token IDs. | `text` をトークン ID 配列 JSON へ変換します。 |
| `detokenize(String tokensJson)` | Decodes a JSON array of token IDs back into text. | トークン ID 配列 JSON を文字列へ復元します。 |
| `tokenCount(String text)` | Returns token count (`Integer`) for `text`. | `text` のトークン数を返します。 |
| `train(String texts, String optionsJson)` | Starts asynchronous training on inline `texts`. | インラインテキストで非同期学習を開始します。 |
| `trainFile(String path, String optionsJson)` | Starts asynchronous training on corpus file `path`. | コーパスファイル `path` から非同期学習を開始します。 |
| `evaluate(String texts)` | Evaluates perplexity/loss on inline `texts`. | インラインテキストで損失・パープレキシティを評価します。 |
| `evaluateFile(String path)` | Evaluates model metrics against corpus file `path`. | ファイル `path` に対して評価を実行します。 |
| `generate(String prompt, String optionsJson)` | Starts/runs local text generation from `prompt`. | `prompt` からローカル推論生成を実行します。 |

### `llm.local().continual()` (`ContinualApi` — 16 Methods)

Online adaptation, explicit user corrections, ladder/text observation, memory consolidation, and replay controls:

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `configure(String optionsJson)` | Applies continual-learning configuration JSON. | 継続学習設定（`optionsJson`）を反映します。 |
| `enable()` | Enables continual learning updates. | 継続学習を有効化します。 |
| `disable()` | Disables continual learning updates. | 継続学習を無効化します。 |
| `status()` | Returns continual-learning state JSON. | 継続学習の現在状態 JSON を返します。 |
| `addSample(String prompt, String response, String optionsJson)` | Adds a prompt/response adaptation sample. | 学習用プロンプト／応答サンプルを追加します。 |
| `correct(String inferenceId, String prompt, String correction, String optionsJson)` | Records an explicit correction paired with an inference ID. | 推論 ID に対する修正教師データを登録します。 |
| `feedback(String feedbackJson)` | Submits structured feedback payload. | 構造化フィードバック JSON を送信します。 |
| `observe(String text, String optionsJson)` | Observes raw text into continual-learning buffers. | テキストを継続学習バッファへ観測登録します。 |
| `observeLadder(String sourceKind, String payloadJson, String optionsJson)` | Ingests structured PLC ladder artifacts (`sourceKind`, `payloadJson`) into continual memory; returns ingested count. | PLC ラダー情報（`sourceKind`, `payloadJson`）を観測取り込みし件数を返します。 |
| `consolidateNow()` | Triggers immediate consolidation step and returns summary JSON. | 記憶の統合処理（consolidation）を即時実行します。 |
| `stepNow()` | Runs an immediate continual adaptation step. | 継続学習ステップを即時 1 回実行します。 |
| `searchMemory(String query, String optionsJson)` | Searches continual-learning memory entries matching `query`. | 継続学習メモリ内を `query` で検索します。 |
| `listMemory(String optionsJson)` | Lists stored continual-learning entries. | 継続学習メモリの一覧を取得します。 |
| `pinMemory(long id, boolean pinned)` | Pins or unpins entry `id` against eviction. | 指定 ID のピン留め状態を切り替えます。 |
| `forgetMemory(long id)` | Removes entry `id` from continual memory. | 指定 ID を継続学習メモリから削除します。 |
| `clearMemory()` | Clears non-pinned or all continual entries and returns count removed. | 継続学習メモリを消去し削除件数を返します。 |

### `llm.remote()` (`RemoteApi` — 10 JS Methods)

Remote OpenAI-compatible HTTP endpoint profiles and stateless requests (`chat`, `completions`, `responses`, `embeddings`, `models`).

> **Note / 補足**: `RemoteApi` also implements internal streaming callbacks (`onToken(String piece)`, `onReasoning(String piece)`, `onToolCallDelta(int index, String id, String name, String argumentsDelta)`, `onLog(String message)`) that emit events to `llm.onEvent(func)`.

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `setProfile(String name, String configJson)` | Creates or updates named remote endpoint profile `name`. | 名前付きリモートプロファイル `name` を登録・更新します。 |
| `useProfile(String name)` | Sets default active remote profile to `name`. | 既定のリモートプロファイルを `name` へ切り替えます。 |
| `removeProfile(String name)` | Deletes profile `name`. | プロファイル `name` を削除します。 |
| `profileInfo(String name)` | Returns redacted JSON details for `name`. | `name` の設定情報（秘密情報マスク済み JSON）を返します。 |
| `listProfiles()` | Lists registered profile names and summary metadata. | 登録済みプロファイル一覧を返します。 |
| `chat(String request, String profile)` | Runs a chat completions request against `profile`. | `profile` を用いて Chat Completions API を実行します。 |
| `completions(String request, String profile)` | Runs a legacy/text completions request. | Completions API リクエストを実行します。 |
| `responses(String request, String profile)` | Runs an OpenAI Responses API request. | Responses API リクエストを実行します。 |
| `embeddings(String request, String profile)` | Computes embeddings via `profile`. | Embeddings API で埋め込みベクトルを取得します。 |
| `models(String profile)` | Queries available models from `profile`. | 利用可能なモデル一覧をリモートから取得します。 |

### `llm.sessions()` (`SessionApi` — 12 Methods)

Stateful multi-turn conversation management:

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `create(String configJson)` | Creates a new session with optional system prompt, model target, and history limits. | システムプロンプトや履歴設定を指定して新規セッションを作成します。 |
| `update(String sessionId, String configJson)` | Updates configuration of existing session `sessionId`. | 既存セッションの設定を更新します。 |
| `fork(String sourceSessionId, String newSessionId)` | Clones `sourceSessionId` conversation history into `newSessionId`. | `sourceSessionId` の会話履歴を `newSessionId` へ分岐複製します。 |
| `info(String sessionId)` | Returns metadata JSON for `sessionId`. | セッションのメタデータ JSON を返します。 |
| `messages(String sessionId)` | Returns message history array JSON for `sessionId`. | セッションのメッセージ履歴 JSON を返します。 |
| `appendMessage(String sessionId, String messageJson)` | Appends a custom message object to `sessionId`. | セッション履歴へ手動でメッセージを追加します。 |
| `clear(String sessionId)` | Clears message history inside `sessionId`. | セッション内の履歴メッセージを消去します。 |
| `delete(String sessionId)` | Deletes `sessionId`. | セッションを削除します。 |
| `list()` | Lists all sessions as JSON. | 全セッション一覧の JSON を返します。 |
| `save(String sessionId, String path)` | Persists `sessionId` to `path`. | セッションを `path` へ保存します。 |
| `load(String path)` | Restores a session from `path`. | `path` からセッションを読み込みます。 |
| `send(String sessionId, String userText, String optionsJson)` | Appends `userText` and sends turn to the configured local/remote model. | `userText` を追加して対象モデルへ送信・応答生成します。 |

### `llm.rag()` (`RagApi` — 13 Methods)

Document chunking, vector upsert, indexing, similarity computation, and retrieval:

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `chunk(String text, Integer chunkSize, Integer overlap)` | Splits `text` into overlapping chunks and returns JSON array. | `text` を指定サイズ・オーバーラップでチャンク分割します。 |
| `upsert(String entriesJson)` | Inserts or updates pre-embedded entries (`entriesJson`). | ベクトル付きエントリ群を登録・更新します。 |
| `delete(String id)` | Deletes single entry `id`. | 指定 ID のエントリを削除します。 |
| `deleteByPrefix(String prefix)` | Deletes all entries whose IDs start with `prefix`. | 指定接頭辞で始まるエントリを一括削除します。 |
| `clear()` | Clears the entire RAG index. | RAG インデックスを全消去します。 |
| `info()` | Returns RAG index metadata JSON (counts, dimensions). | インデックス統計情報の JSON を返します。 |
| `search(String queryJson)` | Searches index with structured query JSON. | 構造化クエリ JSON で検索します。 |
| `cosineSimilarity(String vectorAJson, String vectorBJson)` | Computes cosine similarity between two JSON float arrays. | 2 つのベクトル JSON のコサイン類似度を算出します。 |
| `save(String path)` | Persists RAG index to `path`. | RAG インデックスを `path` へ保存します。 |
| `load(String path)` | Loads persisted RAG index from `path`. | `path` から RAG インデックスを読み込みます。 |
| `indexText(String docId, String text, String optionsJson)` | Chunks, embeds/indexes inline `text` under `docId`. | インラインテキストを `docId` として分割・索引化します。 |
| `indexFile(String docId, String path, String optionsJson)` | Reads, chunks, and indexes file `path` under `docId`. | ファイル `path` を読み込んで `docId` として索引化します。 |
| `retrieve(String queryText, String optionsJson)` | High-level query helper returning top matching chunks for `queryText`. | 自然文クエリ `queryText` に関連するチャンクを取得します。 |

### `llm.memory()` (`MemoryApi` — 20 Methods)

Persistent instinct & cognition memory management (observations, corrections, anti-patterns, curation, recall, and instinct import/export):

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `status()` | Returns memory module status summary JSON. | メモリ状態のサマリ JSON を返します。 |
| `configure(String optionsJson)` | Configures memory retention, decay, and thresholds. | 保持上限や減衰・閾値設定を更新します。 |
| `addInstinct(String entryJson)` | Directly adds an instinct rule entry. | インスティンクトエントリを直接登録します。 |
| `observe(String entryJson)` | Records a neutral observation entry. | 観測エントリを登録します。 |
| `learn(String entryJson)` | Records a reinforced positive pattern. | 成功パターン・学習事項を登録します。 |
| `correct(String entryJson)` | Records a corrective rule overriding a prior error. | 修正ルールを登録します。 |
| `avoid(String entryJson)` | Records a negative / anti-pattern constraint to avoid. | 回避すべきアンチパターンを登録します。 |
| `promote(long id)` | Promotes entry `id` in priority/confidence. | 指定 ID の優先度・確信度を昇格させます。 |
| `setPinned(long id, boolean pinned)` | Pins or unpins entry `id`. | 指定 ID のピン留めを切り替えます。 |
| `forget(long id)` | Removes entry `id`. | 指定 ID のメモリを削除します。 |
| `curate()` | Runs pruning/deduplication/curation pass and returns summary JSON. | メモリの整理・統合（curation）を実行します。 |
| `recall(String query, String optionsJson)` | Retrieves memory entries relevant to `query`. | `query` に関連する記憶を検索・想起します。 |
| `list(String optionsJson)` | Lists stored memory entries with optional filtering. | メモリ一覧を取得します。 |
| `get(long id)` | Returns full JSON entry for `id`. | 指定 ID のエントリ詳細を取得します。 |
| `save(String path)` | Saves full memory state to `path`. | メモリ状態を `path` へ保存します。 |
| `load(String path)` | Loads memory state from `path`. | `path` からメモリ状態を読み込みます。 |
| `exportInstinct(String path)` | Exports shareable instinct rules to `path`. | 共有可能なインスティンクトを `path` へ書き出します。 |
| `inheritInstinct(String path, Boolean replaceExisting)` | Imports shared instincts from `path`; returns imported count. | `path` からインスティンクトを取り込み件数を返します。 |
| `clearCognition()` | Clears transient cognition entries while preserving instincts; returns cleared count. | 一時的な認知メモリを消去し件数を返します。 |
| `resetAll()` | Resets all memory entries (both cognition and instincts). | すべてのメモリ（認知・インスティンクト）を初期化します。 |

### `llm.tasks()` (`TaskApi` — 11 Methods)

Multi-lane asynchronous background task monitoring and cancellation:

| Signature / シグネチャ | Description (EN) | 説明 (JA) |
|---|---|---|
| `isIdle()` | Returns `true` when all lanes are idle. | 全レーンが待機中の場合 `true` を返します。 |
| `isLocalIdle()` | Returns `true` when the local compute lane is idle. | ローカル計算レーンが待機中の場合 `true` を返します。 |
| `hasRemoteTasks()` | Returns `true` when remote HTTP tasks are running. | リモート HTTP タスクが実行中の場合 `true` を返します。 |
| `active()` | Returns JSON array of active task summaries. | 実行中タスク配列 JSON を返します。 |
| `list()` | Returns JSON list of active and recently finished tasks. | 実行中および直近タスク一覧 JSON を返します。 |
| `status(String taskId)` | Returns JSON status for `taskId`. | 指定 `taskId` の状態 JSON を返します。 |
| `result(String taskId)` | Returns completion result JSON for `taskId`. | 指定 `taskId` の結果 JSON を返します。 |
| `latestResult()` | Returns the result JSON of the most recently finished task. | 直近完了タスクの結果 JSON を返します。 |
| `cancel(String taskId)` | Requests cancellation of `taskId`. | 指定 `taskId` をキャンセルします。 |
| `cancelLane(String lane)` | Cancels all active tasks in `lane` and returns count cancelled. | 指定レーンの全タスクをキャンセルし件数を返します。 |
| `cancelAll()` | Cancels all active tasks across every lane and returns count cancelled. | 全レーンのタスクを一括キャンセルし件数を返します。 |

---

## Usage Examples / 使用例

```javascript
window.onLlmEvent = function (eventJson) {
    const ev = JSON.parse(eventJson);
    if (ev.type === "token") {
        process.stdout?.write?.(ev.piece);
    } else if (ev.type === "error") {
        console.error("LLM event error:", ev);
    }
};

window.llm.onEvent("onLlmEvent");

// Remote OpenAI-compatible profile example
window.llm.remote().setProfile("local-vllm", JSON.stringify({
    baseUrl: "http://127.0.0.1:8000/v1",
    apiKey: "optional-key",
    model: "qwen2.5-7b-instruct"
}));
window.llm.remote().useProfile("local-vllm");

const sessionId = window.llm.sessions().create(JSON.stringify({
    target: "remote",
    profile: "local-vllm",
    systemPrompt: "Be concise and technical."
}));

console.log("LLM status:", JSON.parse(window.llm.status()));
const taskId = window.llm.sessions().send(sessionId, "Explain EtherCAT DC Sync0 in 2 lines.", "{}");
console.log("Started task:", taskId);
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

According to `Llm/pom.xml` and `Llm/licenses.txt`:

`Llm/pom.xml` および `Llm/licenses.txt` の構成は以下のとおりです。

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| Project `llm-core` (`LlmCore`) | `2026.10.11` | Project Internal | Shaded |
| DecoTofu `PluginKit` (`webviewer-plugin-kit`) | `2026.10.11` | Project License | Shaded |
| DecoTofu `PluginApi` (`webviewer-plugin-api`) | `2026.10.11` | Project License | `provided` |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| JDK HTTP Client (`java.net.http`) | Host JDK | GPLv2 w/ Classpath Exception | Host runtime |

No external third-party JARs or native libraries are shaded into `Llm.jar`.

外部サードパーティライブラリやネイティブライブラリは `Llm.jar` へシェード同梱されていません。
