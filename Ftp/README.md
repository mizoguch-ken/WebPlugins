# Ftp Plugin (`window.ftp`) / Ftp プラグイン

Bilingual FTP / FTPS client plugin for DecoTofu WebViewer (`WebPlugins/Ftp`), providing `window.ftp` backed by Apache Commons Net (`3.13.0`).

DecoTofu WebViewer 向けの FTP / FTPS クライアントプラグイン（`WebPlugins/Ftp`）です。Apache Commons Net（`3.13.0`）を用いてブラウザ上の JavaScript へ `window.ftp` を公開します。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup & Security Model / ポップアップとセキュリティモデル](#popup--security-model--ポップアップとセキュリティモデル)
- [Critical Call Order / 重要な呼び出し順序](#critical-call-order--重要な呼び出し順序)
- [JavaScript API (`Ftp.JsApi` — 34 Methods) / JavaScript API 一覧](#javascript-api-ftpjsapi--34-methods--javascript-api-一覧)
- [Status & Directory JSON Schemas / ステータス・ディレクトリ JSON スキーマ](#status--directory-json-schemas--ステータスディレクトリ-json-スキーマ)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.ftp`
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Transport / 通信ライブラリ**: Apache Commons Net `3.13.0`（標準 FTP および Explicit / Implicit FTPS に対応）
- **Text / Binary Limits / サイズ上限**:
  - `TEXT_MAX_LENGTH`: `16 * 1024 * 1024` 文字（`readAsText` / `writeAsText`）
  - `BINARY_MAX_BYTES`: `128 * 1024 * 1024` バイト / 128 MiB（`get` / `put`）

Each instance maintains its own FTP/FTPS client connection, passive/active preference, transfer mode, control encoding, newline setting, and diagnostic error state.

各インスタンスは独立した FTP/FTPS クライアント接続、パッシブ／アクティブ設定、転送モード、制御文字コード、改行設定、およびエラー診断状態を保持します。

---

## Popup & Security Model / ポップアップとセキュリティモデル

1. **Popup Isolation (`PopupPolicy.ISOLATED`) / ポップアップ分離**
   - Every popup window or isolated frame receives its own dedicated `Ftp.JsApi` instance and underlying FTP session.
   - Closing or disposing a context via `close()` cleans up only that instance's connection without disturbing other windows.
   - ポップアップウィンドウごとに専用の `Ftp.JsApi` インスタンスが生成され、`close()` でそのインスタンスの接続のみを安全に破棄できます。
2. **Local Path Sandboxing (`SandboxPath`) / ローカルパスサンドボックス**
   - Local file paths used in `get(from, to)` and `put(from, to)` are validated through `SandboxPath` and restricted to `webPath()`, and paths targeting or resolving inside `web/plugins/` (including via symbolic links) are rejected for both `get` and `put`.
   - Path traversal outside `webPath()` is rejected and recorded in `lastError()`.
   - `get(from, to)` と `put(from, to)` が扱うローカル側パスは `SandboxPath` によって `webPath()` 配下へ制限され、`web/plugins/` 配下（シンボリックリンク経由を含む）へのアクセスも `get`・`put` の双方で拒否されます。

---

## Critical Call Order / 重要な呼び出し順序

Follow this sequence when establishing a session so socket options and server negotiations apply correctly:

接続時の設定が正しく反映されるよう、以下の順序で呼び出してください。

1. **Before `open*` / 接続前**:
   - Call `charset(...)` (control encoding) and `setTimeout(int)` / `setNewLineCharacter(String)` before connecting so the control socket initializes with those settings.
   - 制御接続の文字コード（`charset`）やタイムアウト・改行設定は `open` / `openWithPort` / `openFtps` より前に設定します。
2. **Connect / 接続**:
   - Call `open(host, username, password)`, `openWithPort(host, port, username, password)`, or `openFtps(host, port, username, password, implicit)`.
   - `open`、`openWithPort`、`openFtps` のいずれかで接続し、ログインします。
3. **After `open*` / 接続後**:
   - Call `passive()` / `active()` and `binary()` / `ascii()` **after** a connection is open.
   - NAT やファイアウォール環境では接続成功後に `passive()` と `binary()` を呼び出してください。
4. **Cleanup / 終了時**:
   - Call `disconnect()` to close the FTP session, or `close()` to release the plugin instance.
   - 切断時は `disconnect()`、インスタンス全体の解放時は `close()` を呼び出します。

---

## JavaScript API (`Ftp.JsApi` — 34 Methods) / JavaScript API 一覧

All 34 public methods exposed on `window.ftp` (`Ftp.JsApi`):

`window.ftp`（`Ftp.JsApi`）が公開する全 34 メソッドの一覧です。

### Diagnostics & Instance / 診断・インスタンス管理

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `licenses()` | Returns bundled third-party license text. | 同梱サードパーティライセンス文字列を返します。 |
| `lastError()` | Returns the last recorded error message, or `null`/empty if none. | 直近のエラーメッセージを返します。 |
| `status()` | Returns JSON string summarizing connection, mode, encoding, TLS, and `lastError`. | 接続状態・モード・文字コード・TLS・`lastError` の JSON を返します。 |
| `close()` | Disconnects if needed and closes this `JsApi` instance. | 必要に応じて切断し、この `JsApi` インスタンスを閉じます。 |

### Configuration & Connection / 設定・接続制御

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `charset(String)` | Sets control connection encoding (call before `open*`). | 制御接続の文字コードを設定します（`open*` の前に呼び出し）。 |
| `setTimeout(int)` | Sets connection/socket timeout in milliseconds. | ソケット／接続タイムアウト（ミリ秒）を設定します。 |
| `getTimeout()` | Returns the configured timeout in milliseconds. | 設定中のタイムアウト（ミリ秒）を返します。 |
| `binary()` | Switches transfer type to binary (`IMAGE`); call after connecting. | 転送モードをバイナリへ切り替えます（接続後に呼び出し）。 |
| `ascii()` | Switches transfer type to ASCII; call after connecting. | 転送モードを ASCII へ切り替えます（接続後に呼び出し）。 |
| `open(host, username, password)` | Connects to an FTP server on the default port and logs in. | 標準ポートで FTP サーバーへ接続しログインします。 |
| `openWithPort(host, port, username, password)` | Connects to an FTP server on the specified `port` and logs in. | 指定ポート `port` で FTP サーバーへ接続しログインします。 |
| `openFtps(host, port, username, password, implicit)` | Connects over FTPS (implicit when `implicit` is true, explicit otherwise) and logs in. | FTPS（`implicit` が true なら暗黙的、false なら明示的 TLS）で接続しログインします。 |
| `disconnect()` | Logs out and disconnects the active FTP/FTPS session. | 現在の FTP/FTPS セッションを切断します。 |
| `isConnected()` | Returns whether the client is currently connected. | 現在接続中かどうかを返します。 |
| `replyCode()` | Returns the last numeric FTP reply code from the server. | サーバーからの直近の数値応答コードを返します。 |
| `replyString()` | Returns the last raw FTP reply string from the server. | サーバーからの直近の応答文字列を返します。 |
| `getNewLineCharacter()` | Returns the newline sequence used by text helpers. | テキスト転送補助で使用される改行文字を返します。 |
| `setNewLineCharacter(String)` | Sets the newline sequence used by text helpers. | テキスト転送補助で使用される改行文字を設定します。 |
| `passive()` | Enables passive data connection mode (call after connecting). | パッシブモードを有効にします（接続後に呼び出し）。 |
| `active()` | Enables active data connection mode (call after connecting). | アクティブモードを有効にします（接続後に呼び出し）。 |
| `noop()` | Sends an FTP `NOOP` keep-alive command. | 接続維持のため `NOOP` コマンドを送信します。 |

### Directory & File Operations / ディレクトリ・ファイル操作

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `ls()` | Lists entries in the current remote directory as raw `FTPFile[]` JSON. | カレントディレクトリのエントリを `FTPFile[]` 形式の JSON で返します。 |
| `lsDir(path)` | Lists entries in `path` as raw `FTPFile[]` JSON. | 指定パス `path` のエントリを `FTPFile[]` 形式の JSON で返します。 |
| `listEntries(path)` | Lists entries in `path` as a normalized JSON summary array (`null` if disconnected). | 指定パス `path` のエントリを正規化された JSON サマリ配列で返します（未接続時は `null`）。 |
| `pwd()` | Returns the current remote working directory. | リモートのカレント作業ディレクトリを返します。 |
| `cd(path)` | Changes the remote working directory to `path`. | リモートの作業ディレクトリを `path` へ変更します。 |
| `mkdir(path)` | Creates remote directory `path`. | リモートディレクトリ `path` を作成します。 |
| `rmdir(path)` | Removes empty remote directory `path`. | 空のリモートディレクトリ `path` を削除します。 |
| `delete(path)` | Deletes remote file `path`. | リモートファイル `path` を削除します。 |
| `rename(from, to)` | Renames or moves a remote file/directory from `from` to `to`. | リモート上の `from` を `to` へリネーム・移動します。 |
| `get(from, to)` | Downloads remote file `from` to local path `to` (within `webPath()`, max 128 MiB). | リモートの `from` をローカル `to`（`webPath()` 配下・最大 128 MiB）へダウンロードします。 |
| `put(from, to)` | Uploads local file `from` (within `webPath()`, max 128 MiB) to remote `to`. | ローカル `from`（`webPath()` 配下・最大 128 MiB）をリモート `to` へアップロードします。 |
| `readAsText(path, charset)` | Downloads and decodes remote file `path` as text using `charset` (max `TEXT_MAX_LENGTH`). | リモートの `path` を指定文字コード `charset` の文字列として読み込みます（上限 `TEXT_MAX_LENGTH`）。 |
| `writeAsText(path, text, charset)` | Encodes `text` with `charset` and uploads to remote file `path` (max `TEXT_MAX_LENGTH`). | 文字列 `text` を `charset` で符号化してリモート `path` へ書き込みます（上限 `TEXT_MAX_LENGTH`）。 |

---

## Status & Directory JSON Schemas / ステータス・ディレクトリ JSON スキーマ

### `ftp.status()`

Returns a JSON string with the following keys:

次のキーを持つ JSON 文字列を返します。

```json
{
  "connected": true,
  "replyCode": 250,
  "passiveMode": true,
  "timeoutMillis": 30000,
  "controlEncoding": "UTF-8",
  "tls": true,
  "lastError": null
}
```

### `ftp.listEntries(path)`

Unlike `ls()` / `lsDir(path)` which serialize Apache Commons Net `FTPFile[]` directly, `listEntries(path)` returns a flat, normalized JSON array (or `null` when disconnected):

`ls()` / `lsDir(path)`（`FTPFile[]` の直接シリアライズ）と異なり、`listEntries(path)` は扱いやすい正規化済み JSON 配列（未接続時は `null`）を返します。

```json
[
  {
    "name": "logs",
    "type": "directory",
    "size": 0,
    "timestampMillis": 1733616000000
  },
  {
    "name": "current.log",
    "type": "symlink",
    "size": 42,
    "timestampMillis": 1733616010000,
    "link": "2026-12-09.log"
  },
  {
    "name": "report.csv",
    "type": "file",
    "size": 1024,
    "timestampMillis": 1733616020000
  }
]
```

- `type`: `"directory"` | `"symlink"` | `"file"` | `"unknown"`
- `link`: Included when the entry is a symbolic link and has a link target.

---

## Usage Examples / 使用例

```javascript
window.ftp.charset("UTF-8");
window.ftp.setTimeout(10000);

if (window.ftp.openFtps("ftp.example.com", 21, "user", "pass", false)) {
    window.ftp.passive();
    window.ftp.binary();

    console.log("status:", JSON.parse(window.ftp.status()));
    const entries = JSON.parse(window.ftp.listEntries("/pub") || "[]");
    console.log("entries:", entries);

    // Local paths are sandboxed under webPath()
    window.ftp.get("/pub/archive.zip", "downloads/archive.zip");
    const note = window.ftp.readAsText("/pub/readme.txt", "UTF-8");
    console.log(note);

    window.ftp.disconnect();
} else {
    console.error("FTP error:", window.ftp.lastError(), window.ftp.replyString());
}
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| Apache Commons Net (`commons-net`) | `3.13.0` | Apache License 2.0 | Shaded |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| DecoTofu `PluginApi` & `PluginKit` | `2026.10.11` | Project / PluginKit | `provided` / Shaded |
