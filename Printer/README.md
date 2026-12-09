# Printer Plugin (`window.printer`) / Printer プラグイン

Bilingual printing plugin for DecoTofu WebViewer (`WebPlugins/Printer`), exposing `window.printer` backed by the JavaFX Print API and `PrintPages`.

DecoTofu WebViewer 向けの印刷プラグイン（`WebPlugins/Printer`）です。JavaFX Print API と `PrintPages` を基盤に `window.printer` を公開し、テキスト・テキストファイル・画像・HTML ページの印刷およびプリンタ設定制御を提供します。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup & Security Model / ポップアップとセキュリティモデル](#popup--security-model--ポップアップとセキュリティモデル)
- [JavaScript API (`Printer.JsApi` — 50 Methods) / JavaScript API 一覧](#javascript-api-printerjsapi--50-methods--javascript-api-一覧)
- [Status, Info & Completion Schemas / ステータス・設定情報・完了通知スキーマ](#status-info--completion-schemas--ステータス設定情報完了通知スキーマ)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.printer`
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Print Backend / 印刷バックエンド**: JavaFX Print API + `PrintPages`
- **File Limits / ファイルサイズ上限**:
  - `TEXT_FILE_MAX_BYTES`: `4 MiB` (`4 * 1024 * 1024` バイト、`printTextFile`)
  - `IMAGE_FILE_MAX_BYTES`: `32 MiB` (`32 * 1024 * 1024` バイト、`printImage`)

Each plugin instance manages sticky page/printer preferences, active job coordination, asynchronous completion notifications (`setNotifyDone` / `result`), and error diagnostics (`lastError`).

各インスタンスはプリンタや用紙などの粘着設定（sticky settings）、同時印刷ジョブの排他制御、非同期完了通知（`setNotifyDone` / `result`）、およびエラー診断（`lastError`）を保持します。

---

## Popup & Security Model / ポップアップとセキュリティモデル

1. **Popup Isolation (`PopupPolicy.ISOLATED`) / ポップアップ分離**
   - Every popup window or isolated frame receives its own dedicated `Printer.JsApi` instance with isolated print preferences and job state, cleaned up via `close()`.
   - ポップアップごとに独立した `Printer.JsApi` インスタンスが生成され、`close()` で個別に破棄されます。
2. **Local Path Sandboxing (`SandboxPath`) / ローカルパスサンドボックス**
   - File paths passed to `printTextFile(path, charset)` and `printImage(path)` are resolved through `SandboxPath` and confined under `webPath()`, preventing reads outside the WebViewer root.
   - `printTextFile` および `printImage` に渡すファイルパスは `SandboxPath` によって `webPath()` 配下へ制限されます。

---

## JavaScript API (`Printer.JsApi` — 50 Methods) / JavaScript API 一覧

All 50 public methods exposed on `window.printer` (`Printer.JsApi`):

`window.printer`（`Printer.JsApi`）が公開する全 50 メソッドの一覧です。

### Diagnostics, State & Completion / 診断・状態確認・完了通知

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `licenses()` | Returns bundled third-party license text. | 同梱サードパーティライセンス文字列を返します。 |
| `lastError()` | Returns the last recorded error message. | 直近のエラーメッセージを返します。 |
| `status()` | Returns a 15-key JSON summary of job state, settings, and `lastError`. | ジョブ状態・各種印刷設定・`lastError` を含む 15 キーの JSON を返します。 |
| `info()` | Returns detailed JSON state including printable width/height in millimeters and margins. | 印字可能寸法（mm）や余白を含む詳細状態の JSON を返します。 |
| `isIdle()` | Returns `true` when no print job is currently active. | 現在印刷ジョブが実行中でない場合 `true` を返します。 |
| `result()` | Returns the JSON result of the most recent finished print job. | 直近に完了した印刷ジョブの結果 JSON を返します。 |
| `setNotifyDone(func)` | Registers a JavaScript callback name (`func`) invoked with completion JSON when a job ends. | ジョブ完了時に結果 JSON を受け取る JavaScript コールバック関数名を設定します。 |
| `reset()` | Resets all sticky print preferences to defaults; returns `false` while a print job is active. | 全設定を初期値へ戻します（印刷実行中は `false` を返します）。 |
| `close()` | Stops active work if needed and closes this `JsApi` instance. | 必要に応じて印刷を停止し、この `JsApi` インスタンスを閉じます。 |

### Printer & Capability Discovery / プリンタ・機能照会

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `printers()` | Returns JSON array/list of installed OS printer names. | OS に登録されているプリンタ名一覧を返します。 |
| `printer()` | Returns the active/selected printer name. | 現在選択されているプリンタ名を返します。 |
| `setPrinter(name)` | Selects target printer by name. | 名前を指定して印刷先プリンタを選択します。 |
| `papers()` | Returns supported paper names for the chosen printer. | 選択中プリンタが対応する用紙サイズ一覧を返します。 |
| `supportedSides()` | Returns supported duplex/sides modes for the chosen printer. | 対応する両面印刷モード一覧を返します。 |
| `supportedColors()` | Returns supported print color modes for the chosen printer. | 対応するカラー／モノクロ設定一覧を返します。 |
| `maxCopies()` | Returns maximum supported copies for the chosen printer. | 選択中プリンタが対応する最大部数を返します。 |
| `supportsPageRanges()` | Returns whether the chosen printer supports page range selection. | ページ範囲指定に対応しているかを返します。 |

### Page, Layout & Text Preferences / 用紙・レイアウト・文字設定

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `paper()` | Returns configured paper name. | 設定中の用紙名を返します。 |
| `setPaper(name)` | Sets paper size name. | 用紙サイズ名を設定します。 |
| `orientation()` | Returns configured page orientation. | 設定中の用紙向きを返します。 |
| `setOrientation(name)` | Sets page orientation (e.g., portrait / landscape). | 用紙向き（縦／横など）を設定します。 |
| `sides()` | Returns configured sides (simplex / duplex) mode. | 設定中の片面／両面印刷モードを返します。 |
| `setSides(name)` | Sets sides mode. | 片面／両面印刷モードを設定します。 |
| `color()` | Returns configured color printing flag (`Boolean`). | カラー印刷設定（`Boolean`）を返します。 |
| `setColor(Boolean)` | Enables or disables color printing. | カラー印刷の有効／無効を設定します。 |
| `copies()` | Returns configured copy count. | 設定中の印刷部数を返します。 |
| `setCopies(int)` | Sets copy count. | 印刷部数を設定します。 |
| `margin()` | Returns configured margins JSON. | 設定中の余白設定 JSON を返します。 |
| `setMargin(top, right, bottom, left)` | Sets page margins. | ページ余白（上・右・下・左）を設定します。 |
| `pageRange()` | Returns configured page range string. | 設定中のページ範囲文字列を返します。 |
| `setPageRange(first, last)` | Sets 1-based inclusive page range (`first` to `last`). | 印刷ページ範囲（開始・終了ページ）を設定します。 |
| `jobName()` | Returns configured print job name. | 印刷ジョブ名を返します。 |
| `setJobName(name)` | Sets print job name shown in OS spooler. | OS スプーラに表示される印刷ジョブ名を設定します。 |
| `fontFamily()` | Returns configured font family for text printing (`null` for default). | テキスト印刷用フォントファミリを返します（既定時は `null`）。 |
| `setFontFamily(family)` | Sets font family; `null` resets to default, while empty/blank returns `false` and logs an error. | フォントファミリを設定します（`null` で既定へ戻し、空白文字のみは `false` でエラー記録）。 |
| `fontSize()` | Returns configured text font size in points. | テキスト印刷の文字サイズ（pt）を返します。 |
| `setFontSize(Double)` | Sets text font size in points. | テキスト印刷の文字サイズ（pt）を設定します。 |
| `lineWidth()` | Returns configured line character width for text wrapping. | テキスト折り返し用の 1 行文字幅を返します。 |
| `setLineWidth(Integer)` | Sets line character width for text printing. | テキスト印刷時の 1 行文字幅を設定します。 |
| `fitToPage()` | Returns whether oversized page nodes scale down to fit printable bounds. | ページノードを印刷可能領域へ縮小フィットさせるかを返します。 |
| `setFitToPage(Boolean)` | Enables or disables scaling down oversized nodes to fit printable bounds (`Boolean.TRUE.equals(fit)`). | はみ出すノードを印刷領域内に自動縮小する設定を切り替えます。 |

### Print Actions & Dialogs / 印刷実行・ダイアログ操作

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `print()` | Prints the captured JavaFX WebView page node without showing a print dialog. | ダイアログを表示せず現在の WebView ページノードを印刷します。 |
| `printText(text)` | Paginates and prints plain `text` using configured font and `lineWidth`. | 文字列 `text` を設定済みフォント・行幅でページ分割して印刷します。 |
| `printTextFile(path, charset)` | Reads `path` (under `webPath()`, max `4 MiB`) using `charset` and prints its text. | `path`（`webPath()` 配下・最大 `4 MiB`）を `charset` で読み込み印刷します。 |
| `printImage(path)` | Reads image at `path` (under `webPath()`, max `32 MiB`) and prints it. | 画像 `path`（`webPath()` 配下・最大 `32 MiB`）を読み込み印刷します。 |
| `printDialog()` | Opens the OS print dialog and prints the page node using the chosen settings. | OS 印刷ダイアログを開き、選択設定でページノードを印刷します。 |
| `printWebPage()` | Prints the full WebEngine HTML document via `WebEngine.print(PrinterJob)` without dialog. | `WebEngine.print(PrinterJob)` により HTML ドキュメント全体を直接印刷します。 |
| `printWebPageDialog()` | Opens the OS print dialog and prints the full WebEngine HTML document via `WebEngine.print(PrinterJob)`; returns `false` if busy or missing window/webEngine/printer. | OS 印刷ダイアログを開いて `WebEngine.print(PrinterJob)` で HTML 全体を印刷します（ビジー・ウィンドウ／エンジン／プリンタ欠如時は `false`）。 |
| `pageSetupDialog()` | Opens the OS page setup dialog to adjust layout/margins interactively. | OS ページ設定ダイアログを開き、用紙や余白を対話的に調整します。 |
| `stop()` | Requests cancellation of an in-flight print job. | 実行中の印刷ジョブの中止を要求します。 |

---

## Status, Info & Completion Schemas / ステータス・設定情報・完了通知スキーマ

### `printer.status()` (15 keys)

Returns a JSON string summarizing active state and sticky configuration:

```json
{
  "working": false,
  "work": "idle",
  "printer": "Microsoft Print to PDF",
  "paper": "A4",
  "orientation": "PORTRAIT",
  "sides": "ONE_SIDED",
  "color": true,
  "copies": 1,
  "pageRange": null,
  "jobName": "printer",
  "fontFamily": null,
  "fontSize": 10.0,
  "lineWidth": 80,
  "fitToPage": false,
  "lastError": null
}
```

### `printer.info()`

Returns a JSON object describing both sticky choices and resolved printable bounds in millimeters:

`work`, `printer`, `chosen`, `paper`, `orientation`, `sides`, `color`, `copies`, `pageRange`, `jobName`, `fontFamily`, `fontSize`, `lineWidth`, `fitToPage`, `printableWidth` (mm), `printableHeight` (mm), `margin`.

### Completion Notification (`setNotifyDone` & `result()`)

When an asynchronous print job finishes, the JSON payload is stored for `result()` and passed to the callback registered with `setNotifyDone(func)`.

非同期印刷が完了すると結果 JSON が保持され、`result()` で取得できるほか、`setNotifyDone(func)` に登録したコールバックへも通知されます。

---

## Usage Examples / 使用例

```javascript
window.onPrintFinished = function (resultJson) {
    console.log("Print done:", JSON.parse(resultJson));
};

window.printer.setNotifyDone("onPrintFinished");
window.printer.setPaper("A4");
window.printer.setOrientation("PORTRAIT");
window.printer.setFitToPage(true);
window.printer.setFontFamily("Consolas");
window.printer.setFontSize(10.5);

console.log("status:", JSON.parse(window.printer.status()));
console.log("info:", JSON.parse(window.printer.info()));

if (window.printer.isIdle()) {
    window.printer.printWebPageDialog();
} else {
    console.warn("Printer busy:", window.printer.lastError());
}
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| DecoTofu `PluginKit` (`webviewer-plugin-kit`) | `2026.10.11` | Project License | Shaded |
| DecoTofu `PluginApi` (`webviewer-plugin-api`) | `2026.10.11` | Project License | `provided` |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| JavaFX Print API & WebEngine | Host JDK | GPLv2 w/ Classpath Exception | Host runtime |
