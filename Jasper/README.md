# Jasper Plugin (`window.jasper`) / Jasper プラグイン

Bilingual JasperReports plugin for DecoTofu WebViewer (`WebPlugins/Jasper`), providing `window.jasper` backed by JasperReports Library (`7.0.8`).

DecoTofu WebViewer 向けの JasperReports 連携プラグイン（`WebPlugins/Jasper`）です。JasperReports Library（`7.0.8`）を用いて `window.jasper` を公開し、帳票の読み込み・コンパイル・データ設定・PNG プレビュー描画・印刷・各種フォーマット出力を行います。

---

## Table of Contents / 目次

- [Overview & Architecture / 概要とアーキテクチャ](#overview--architecture--概要とアーキテクチャ)
- [Popup & Security Model / ポップアップとセキュリティモデル](#popup--security-model--ポップアップとセキュリティモデル)
- [JavaScript API (`Jasper.JsApi` — 30 Methods) / JavaScript API 一覧](#javascript-api-jasperjsapi--30-methods--javascript-api-一覧)
- [Status & Page Rendering / ステータスとページプレビュー描画](#status--page-rendering--ステータスとページプレビュー描画)
- [PDF Export & Font Extensions (`7.0.8`) / PDF 出力とフォント設定](#pdf-export--font-extensions-708--pdf-出力とフォント設定)
- [Usage Examples / 使用例](#usage-examples--使用例)
- [Dependencies & Licenses / 依存ライブラリとライセンス](#dependencies--licenses--依存ライブラリとライセンス)

---

## Overview & Architecture / 概要とアーキテクチャ

- **Global JavaScript Object / グローバルオブジェクト**: `window.jasper`
- **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
- **Report Engine / 帳票エンジン**: JasperReports Library `7.0.8` (`jasperreports` + `jasperreports-json`)
- **Supported Operations / 主な機能**:
  - Load precompiled `.jasper` reports or `.jrxml` report definitions (`compile` / `jrxml`)
  - Supply report parameters, JSON data (`setJsonData`, `setJsonDataWithSelect`), and CSV data (`setCsvData`, `setCsvDataWithHeader`)
  - Render report pages directly to PNG Base64 or Data URLs (`pageCount`, `renderPageBase64`, `renderPageDataUrl`) for preview inside WebViewer
  - Print via system print services or export to PDF, HTML, XML, XLSX, CSV, DOCX, and plain text

Each instance keeps its own loaded report template, parameter map, bound JSON/CSV data source, and diagnostic error state.

各インスタンスは読み込まれた帳票テンプレート、パラメータマップ、バインド済み JSON/CSV データソース、およびエラー診断状態を個別に保持します。

---

## Popup & Security Model / ポップアップとセキュリティモデル

1. **Popup Isolation (`PopupPolicy.ISOLATED`) / ポップアップ分離**
   - Every popup window or isolated frame gets an independent `Jasper.JsApi` instance and loaded report state, cleaned up cleanly by `close()`.
   - ポップアップごとに独立した `Jasper.JsApi` インスタンスが割り当てられ、`close()` で個別に破棄されます。
2. **Origin Restriction / オリジン制限 (`isOriginAllowed()`)**
   - Access is restricted to local origins (`isLocalOrigin()`) by default; remote `http://` / `https://` origins are blocked.
   - To allow remote origins intentionally, launch with JVM flag `-Ddecotofu.jasper.allowRemoteOrigin=true`.
   - 既定ではローカルオリジン（`isLocalOrigin()`）のみを許可し、リモートオリジンは拒否されます（必要時は `-Ddecotofu.jasper.allowRemoteOrigin=true` で許可）。
3. **Compilation Guard / 実行時コンパイル制御 (`isCompileAllowed()`)**
   - Runtime `.jrxml` compilation in `jrxml(path)` and `compile(jrxmlPath, jasperPath)` can be disabled via `-Ddecotofu.jasper.allowCompile=false` when only precompiled `.jasper` templates should run.
   - `-Ddecotofu.jasper.allowCompile=false` を指定すると、`jrxml` / `compile` による実行時 `.jrxml` コンパイルを無効化できます。
4. **Sandbox, `.jasper` Deserialization Allowlist & StAX XML Hardening / サンドボックス・デシリアライズ許可リスト・XML 強化**
   - **Local Path Sandboxing (`SandboxPath`)**: Report, `.jrxml`, and export file paths are resolved and constrained under `webPath()` via `SandboxPath`.
   - **StAX XML Hardening**: `.jrxml` parsing configures `javax.xml.stream.XMLInputFactory` with `SUPPORT_DTD = false`, `IS_SUPPORTING_EXTERNAL_ENTITIES = false`, and `IS_REPLACING_ENTITY_REFERENCES = false` to mitigate XXE and DTD expansion.
   - **`.jasper` Deserialization Allowlist**: Loading compiled `.jasper` files enforces a strict `ObjectInputFilter` allowlist permitting `net.sf.jasperreports.*`, core `java.lang.*` value types, `java.math.BigDecimal` / `BigInteger`, AWT geometry/font classes (`java.awt.Color`, `Dimension`, `Font`, `Insets`, `Point`, `Rectangle`), `java.util.*`, and `java.text.*`.
   - パスは `SandboxPath` により `webPath()` 配下へ制限され、`.jrxml` 解析時は StAX `XMLInputFactory` で DTD／外部エンティティを無効化し、`.jasper` 読み込みには `ObjectInputFilter` 許可リストを適用します。

---

## JavaScript API (`Jasper.JsApi` — 30 Methods) / JavaScript API 一覧

All 30 public methods exposed on `window.jasper` (`Jasper.JsApi`):

`window.jasper`（`Jasper.JsApi`）が公開する全 30 メソッドの一覧です。

### Diagnostics & Template Loading / 診断・帳票読み込み

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `licenses()` | Returns bundled third-party license text. | 同梱サードパーティライセンス文字列を返します。 |
| `lastError()` | Returns the last error message recorded by this instance. | 直近のエラーメッセージを返します。 |
| `status()` | Returns JSON summarizing `reportLoaded`, `parameterCount`, `hasData`, `dataKind`, and `lastError`. | `reportLoaded`・`parameterCount`・`hasData`・`dataKind`・`lastError` の JSON を返します。 |
| `jasper(path)` | Loads a precompiled `.jasper` report (validated by `ObjectInputFilter`). | コンパイル済み `.jasper` 帳票を読み込みます（`ObjectInputFilter` 検証あり）。 |
| `jrxml(path)` | Loads and compiles a `.jrxml` report definition (subject to `decotofu.jasper.allowCompile`). | `.jrxml` 定義を読み込みコンパイルします（`decotofu.jasper.allowCompile` 対象）。 |
| `compile(jrxmlPath, jasperPath)` | Compiles `.jrxml` at `jrxmlPath` to `.jasper` at `jasperPath`. | `jrxmlPath` の `.jrxml` を `jasperPath` へ `.jasper` としてコンパイルします。 |
| `hasReport()` | Returns whether a report template is currently loaded. | 帳票テンプレートが読み込み済みかどうかを返します。 |
| `close()` | Releases the report state and closes this `JsApi` instance. | 帳票状態を解放し、この `JsApi` インスタンスを閉じます。 |

### Page Preview Rendering / ページプレビュー描画

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `pageCount()` | Fills the loaded report and returns the total page count (`null` if no report). | 読み込み済み帳票を差し込み生成し、総ページ数を返します（未読込時は `null`）。 |
| `renderPageBase64(pageIndex, zoom)` | Renders 0-based `pageIndex` at finite `zoom` in `(0.0, 4.0]` as PNG Base64 (`null` on invalid args/error). | 指定ページ（0 始まり）と倍率 `zoom`（`0.0 < zoom <= 4.0`）を PNG Base64 文字列で返します。 |
| `renderPageDataUrl(pageIndex, zoom)` | Renders the page and returns `"data:image/png;base64," + base64` (or `null`). | 指定ページを `"data:image/png;base64,..."` 形式の Data URL として返します（失敗時は `null`）。 |

### Parameters & Data Sources / パラメータ・データソース

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `clearParameters()` | Clears all report parameters. | 設定済み帳票パラメータをすべて消去します。 |
| `setParameters(jsonElement)` | Sets report parameters from a JSON object/element. | JSON から帳票パラメータを設定します。 |
| `clearJsonData()` | Clears any configured JSON data source. | 設定済み JSON データソースを消去します。 |
| `clearCsvData()` | Clears any configured CSV data source. | 設定済み CSV データソースを消去します。 |
| `clearData()` | Clears all bound data sources (JSON and CSV). | すべてのバインド済みデータソース（JSON / CSV）を消去します。 |
| `setJsonData(jsonElement)` | Binds JSON data as the report data source. | JSON データを帳票データソースとして設定します。 |
| `setJsonDataWithSelect(jsonElement, selectExpression)` | Binds JSON data using a JSON query `selectExpression`. | JSON クエリ式 `selectExpression` を指定して JSON データを設定します。 |
| `setCsvData(csvElement)` | Binds CSV text/data as the report data source. | CSV データを帳票データソースとして設定します。 |
| `setCsvDataWithHeader(csvElement, useFirstRowAsHeader)` | Binds CSV data, treating the first row as headers when `useFirstRowAsHeader` is true. | `useFirstRowAsHeader` に応じて先頭行をヘッダ扱いとして CSV データを設定します。 |

### Printing & Export / 印刷・エクスポート

| Method / メソッド | Description (EN) | 説明 (JA) |
|---|---|---|
| `getPrintServices()` | Lists available OS print service names. | 利用可能な OS プリンタ一覧を返します。 |
| `getDefaultPrintService()` | Returns the OS default print service name. | OS の既定プリンタ名を返します。 |
| `print(printerName)` | Prints the filled report to `printerName`. | 指定プリンタ `printerName` へ帳票を印刷します。 |
| `pdf(path)` | Exports the report to PDF at `path` (requires `jasperreports-pdf` on classpath; see note below). | 帳票を PDF ファイルへ出力します（クラスパスに `jasperreports-pdf` が必要）。 |
| `html(path)` | Exports the report to HTML at `path`. | 帳票を HTML 形式へ出力します。 |
| `xml(path)` | Exports the report to XML at `path`. | 帳票を XML 形式へ出力します。 |
| `xlsx(path)` | Exports the report to XLSX at `path`. | 帳票を XLSX 形式へ出力します。 |
| `csv(path)` | Exports the report to CSV at `path`. | 帳票を CSV 形式へ出力します。 |
| `docx(path)` | Exports the report to DOCX at `path`. | 帳票を DOCX 形式へ出力します。 |
| `text(path)` | Exports the report to plain text at `path`. | 帳票をテキスト形式へ出力します。 |

---

## Status & Page Rendering / ステータスとページプレビュー描画

### `jasper.status()`

Returns a JSON string reporting current template and data state:

現在のテンプレート・データ状態を表す JSON 文字列を返します。

```json
{
  "reportLoaded": true,
  "parameterCount": 2,
  "hasData": true,
  "dataKind": "json",
  "lastError": null
}
```

- `dataKind`: `"none"` | `"json"` | `"csv"`

### `pageCount()`, `renderPageBase64()`, `renderPageDataUrl()`

- `pageCount()` fills the loaded report and returns the number of pages (`Integer`), or `null` if no report is loaded.
- `renderPageBase64(pageIndex, zoom)` validates finite `zoom` in `(0.0, 4.0]` and `0 <= pageIndex < pages`, returning a Base64 PNG string (or `null` on invalid arguments or error).
- `renderPageDataUrl(pageIndex, zoom)` prepends `"data:image/png;base64,"` so the result can be assigned directly to an `<img src>` element.

---

## PDF Export & Font Extensions (`7.0.8`) / PDF 出力とフォント設定

By default, `Jasper/pom.xml` shades `jasperreports` and `jasperreports-json` (`7.0.8`). **`jasperreports-pdf` is NOT shaded by default.**

既定の `Jasper/pom.xml` は `jasperreports` および `jasperreports-json`（`7.0.8`）のみをシェード同梱しており、**`jasperreports-pdf` は既定では含まれていません。**

- If your workflow calls `jasper.pdf(path)`, add the matching `jasperreports-pdf` (`7.0.8`) artifact to `Jasper/pom.xml` and rebuild the plugin JAR.
- For PDF output containing Japanese or custom typefaces, also provide the corresponding JasperReports font extension JAR/configuration so fonts embed properly instead of falling back to Helvetica.
- `jasper.pdf(path)` を使用する場合は `Jasper/pom.xml` へ同一バージョン（`7.0.8`）の `jasperreports-pdf` を追加して再ビルドしてください。日本語等を含む帳票ではフォント拡張 JAR／設定の併用も推奨されます。

---

## Usage Examples / 使用例

```javascript
if (window.jasper.jrxml("reports/invoice.jrxml")) {
    window.jasper.setParameters({ title: "Monthly Invoice", year: 2026 });
    window.jasper.setJsonData({
        items: [
            { name: "Sensor Module", qty: 4, price: 12000 },
            { name: "EtherCAT Cable", qty: 8, price: 1500 }
        ]
    });

    const pages = window.jasper.pageCount();
    console.log("status:", JSON.parse(window.jasper.status()), "pages:", pages);

    if (pages && pages > 0) {
        const previewImg = document.getElementById("preview");
        previewImg.src = window.jasper.renderPageDataUrl(0, 1.5);
    }

    window.jasper.html("output/invoice.html");
    window.jasper.xlsx("output/invoice.xlsx");
} else {
    console.error("Jasper error:", window.jasper.lastError());
}
```

---

## Dependencies & Licenses / 依存ライブラリとライセンス

| Library / ライブラリ | Version / バージョン | License / ライセンス | Scope / スコープ |
|---|---|---|---|
| JasperReports Library (`jasperreports`, `jasperreports-json`) | `7.0.8` | GNU Lesser General Public License v3.0 (LGPL-3.0) | Shaded (`jasperreports-pdf` optional) |
| Gson (`gson`) | `2.14.0` | Apache License 2.0 | `provided` |
| DecoTofu `PluginApi` & `PluginKit` | `2026.10.11` | Project / PluginKit | `provided` / Shaded |
