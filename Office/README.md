# Office Plugin (`window.office`) / Office プラグイン

Sandboxed Microsoft Office (`.xlsx` / `.xlsm` / `.xls` read-only / `.docx` / `.docm` / `.pptx` / `.pptm`), RFC 4180 CSV, Agile password encryption, VBA macro inspection & desktop COM automation, template rendering, and OpenAI/Anthropic-compatible tool-calling plug-in for DecoTofu `WebViewer` (`WebPlugins/Office`, version `2026.10.11`), backed by shaded Apache POI `6.0.0`.

DecoTofu `WebViewer` 向けのサンドボックス付き Microsoft Office（`.xlsx` / `.xlsm` / 読取専用 `.xls` / `.docx` / `.docm` / `.pptx` / `.pptm`）・CSV・Agile パスワード暗号化・VBA マクロ検査／COM 自動実行・テンプレート差込・LLM／WebAuto 連携ツールプラグイン（`WebPlugins/Office`、バージョン `2026.10.11`）です。Apache POI `6.0.0` を同梱しており、Pure Java 操作は Microsoft Office 未インストール環境でも動作します。

---

## Overview & Security Model / 概要とセキュリティ設計

* **Global JavaScript Object / グローバルオブジェクト**: `window.office`
* **Deliverable / 成果物 JAR**: `Office/target/Office.jar` (shaded; `PluginApi` and `Gson` remain `provided`)
* **Popup Policy / ポップアップポリシー**: `PopupPolicy.ISOLATED`
* **`JsApi` Facade Isolation**: Exposes only the intentional **15** JS methods (`licenses`, `version`, `lastError`, `status`, `inspect`, `extractText`, `extractImages`, `encrypt`, `decrypt`, `excel`, `word`, `pptx`, `template`, `macro`, `tools`) while keeping host lifecycle callbacks (`initialize`, `state`, `close`) private.
* **Path Sandboxing (`SandboxPath`)**: All file paths and output directories (`extractImages`) resolve strictly inside `webPath()`. Directory traversal (`..`), symlink escapes, and any access inside `web/plugins/` (including symlinked targets) are rejected. Input files are capped at **`32 MiB`** and inserted images at **`16 MiB`**. Writes use parent directory creation + sibling temp files + atomic move (`REPLACE_EXISTING`).
* **Macro & Desktop COM Security / マクロ・COM 自動化のセキュリティ制御**:
  * **Pure Java macro operations** (`list`, `readSource`, `copyVbaProject`, `strip`, and editing `.xlsm`/`.docm`/`.pptm` while preserving `vbaProject.bin`) work cross-platform without executing macro code.
  * **Desktop automation (`office-com.ps1` / LibreOffice fallback)** (`run`, `runExcel`, `runWord`, `runPptx`, `injectModule`, `removeModule`, `exportPdf`, `convert`, `print`) is **gated to trusted local origins (`isLocalOrigin()`) by default** (override only when explicitly needed via `-Ddecotofu.office.allowRemoteMacro=true`).
  * **Global macro kill-switch**: Pass `-Ddecotofu.office.allowMacro=false` to disable COM macro execution, module injection, and module removal while still keeping Pure Java inspection/stripping and local-origin PDF export/printing available.
  * **Trust Center Note**: `injectModule` / `removeModule` require Windows Microsoft Office "Trust access to the VBA project object model" ("VBA プロジェクト オブジェクト モデルへのアクセスを信頼する") to be enabled in Office Trust Center settings.
* **Hyperlink & ZIP / TCCL Safety**: Rejects dangerous URI schemes (such as `javascript:`, `vbscript:`, `data:`) in hyperlinks, keeps Apache POI `ZipSecureFile` zip-bomb limits enabled, hardens ZIP XML entry handling, and binds the plug-in `ClassLoader` as TCCL (`OfficeClassLoader`) for every POI/XMLBeans operation.
* **Uniform JSON Envelope**: Every operation catches errors, updates `lastError()`, logs stack traces to host console, and returns `{ "ok": true, ... }` or `{ "ok": false, "error": "..." }`.

---

## Top-Level API (`Office.JsApi` — 15 Methods) / トップレベル API

| Method / メソッド | Return / 戻り値 | Description / 概要 |
|---|---|---|
| `office.licenses()` | `void` | Opens localized, theme-aware `LicenseDialog` (`licenses.txt`). / 同梱ライセンスダイアログを表示します。 |
| `office.version()` | `String` | Returns `"2026.10.11"`. / バージョン文字列を返します。 |
| `office.lastError()` | `String` | Returns most recent error message, or `null`. / 直近のエラーメッセージを返します。 |
| `office.status()` | `String` | Returns JSON `{"version", "initialized", "webPath", "localOrigin", "macroAllowed", "remoteMacroAllowed", "lastError"}`. / 状態スナップショット JSON を返します。 |
| `office.inspect(path)` | `String` | Inspects metadata/structure (`format`, `macroEnabled`, `hasMacros`, sheets/paragraphs/slides, etc.) of `.xlsx`, `.xlsm`, `.xls`, `.docx`, `.docm`, `.pptx`, or `.pptm`. |
| `office.extractText(path)` | `String` | Extracts plain text from `.xlsx`, `.xlsm`, `.xls`, `.docx`, `.docm`, `.pptx`, or `.pptm`. |
| `office.extractImages(path, outputDir, optionsJson)` | `String` | Extracts embedded images from any supported workbook, document, or presentation into sandboxed `outputDir` (supports `options.password`). |
| `office.encrypt(path, password, outputPath)` | `String` | Encrypts an OOXML file (`.xlsx`, `.xlsm`, `.docx`, `.docm`, `.pptx`, `.pptm`) using Agile password encryption. |
| `office.decrypt(path, password, outputPath)` | `String` | Decrypts a password-protected OOXML file into plaintext OOXML. |
| `office.excel()` | `ExcelApi` | Returns Excel (`.xlsx` / `.xlsm` / `.xls` read & CSV) sub-facade. / Excel 操作サブ API を返します。 |
| `office.word()` | `WordApi` | Returns Word (`.docx` / `.docm`) sub-facade. / Word 操作サブ API を返します。 |
| `office.pptx()` | `PptxApi` | Returns PowerPoint (`.pptx` / `.pptm`) sub-facade. / PowerPoint 操作サブ API を返します。 |
| `office.template()` | `TemplateApi` | Returns template inspection & rendering sub-facade. / テンプレート差込サブ API を返します。 |
| `office.macro()` | `MacroApi` | Returns VBA inspection/stripping & Windows Office COM / LibreOffice automation sub-facade. / マクロ・COM 自動化サブ API を返します。 |
| `office.tools()` | `ToolsApi` | Returns 41 `office_*` tool schemas, direct executor, and batch pipeline sub-facade. / LLM 連携ツールサブ API を返します。 |

---

## Sub-Facades / サブファサード API

### 1. `office.excel()` (`ExcelApi`)

Coordinates use A1 cell/range references (`"A1"`, `"A1:D10"`) and 1-based row/column numbers. Supports `.xlsx` and `.xlsm` (read/write, preserving VBA macros), read-only `.xls` (`inspect`, `extractText`, `info`, `readSheet`, `readCell`, `find`, `toCsv`; writes return an error), and `options.password` on encrypted OOXML reads.

* `create(path, specJson)` / `info(path)` / `readSheet(path, sheetName, optionsJson)` / `readCell(path, sheetName, cellRef)` (includes `hyperlink` metadata)
* `writeCell(path, sheetName, cellRef, valueJson)` / `writeRange(path, sheetName, startRef, rowsJson, optionsJson)` / `appendRows(path, sheetName, rowsJson, optionsJson)`
* `setStyle(path, sheetName, rangeRef, styleJson)` / `mergeCells(path, sheetName, rangeRef)` / `unmergeCells(path, sheetName, rangeRef)`
* `addSheet(path, sheetName)` / `renameSheet(path, oldName, newName)` / `deleteSheet(path, sheetName)` / `copySheet(path, sourceName, targetName)` / `setSheetVisibility(path, sheetName, visibility)` (`"visible"`, `"hidden"`, `"veryHidden"`)
* `find(path, sheetName, query, optionsJson)` (`regex`, `matchCase`, `wholeCell`, `searchFormulas`, `limit`, `password`) / `replace(path, sheetName, replacementsJson, optionsJson)`
* `insertRows(path, sheetName, startRow, count)` / `deleteRows(path, sheetName, startRow, count)` / `setColumnWidth(path, sheetName, columnsSpec, widthChars)` / `autoSizeColumns(path, sheetName, columnsSpec)` / `setRowHeight(path, sheetName, rowNum, heightPoints)`
* `freezePane(path, sheetName, cols, rows)` / `autoFilter(path, sheetName, rangeRef)` / `sortRange(path, sheetName, rangeRef, optionsJson)`
* `setHyperlink(path, sheetName, cellRef, target, optionsJson)` / `setValidation(path, sheetName, rangeRef, validationJson)` / `addConditionalFormat(path, sheetName, rangeRef, ruleJson)` / `addChart(path, sheetName, chartJson)`
* `listNames(path)` / `setName(path, name, formula, scopeSheet)` / `deleteName(path, name)` / `setPageSetup(path, sheetName, setupJson)` / `protectSheet(path, sheetName, password)`
* `insertImage(path, sheetName, imagePath, anchorJson)` / `extractImages(path, outputDir, optionsJson)` / `evaluateFormulas(path)`
* `apply(path, operationsJson, outputPath)`: Runs up to `500` operations in a single pass.
* `toCsv(path, sheetName, csvPath, optionsJson)` / `fromCsv(csvPath, xlsxPath, sheetName, optionsJson)`: RFC 4180 CSV export/import (`delimiter`, `charset`, `bom`, `parseNumbers`, `clearSheet`, `autoSizeColumns`, `password`).

### 2. `office.word()` (`WordApi`)

Supports `.docx` and `.docm` (with `options.password` on reads/searches/image extraction).

* `create(path, specJson)`: Builds `.docx`/`.docm` from `{properties?, pageSetup?, header?, footer?, blocks: [...]}` (`heading`, `paragraph` with styled runs & hyperlinks, `list`, `table`, `image`, `pageBreak`).
* `read(path, optionsJson)`: Extracts `format`, `macroEnabled`, `hasMacros`, `properties`, `headers`, `footers`, `footnotes`, `comments`, `paragraphs`, `tables`, ordered `blocks`, `images`, and `text`.
* `extractText(path)` / `find(path, query, optionsJson)`
* `appendParagraph(path, paragraphJson)` / `appendTable(path, tableJson)` / `addTableRow(path, tableIndex, cellsJson, optionsJson)` / `deleteTableRow(path, tableIndex, rowIndex)` / `updateTableCell(path, tableIndex, rowIndex, colIndex, cellJson)`
* `setHeader(path, specJson)` / `setFooter(path, specJson)`: Supports styled runs, `{{PAGE}}` / `{{NUMPAGES}}` fields, and `{pageNumbers: true}`.
* `setPageSetup(path, setupJson)` / `merge(pathsJson, outputPath, optionsJson)`
* `insertImage(path, imagePath, optionsJson)` / `extractImages(path, outputDir, optionsJson)` / `replaceText(path, replacementsJson, outputPath)` / `apply(path, operationsJson, outputPath)`.

### 3. `office.pptx()` (`PptxApi`)

Supports `.pptx` and `.pptm`, 1-based `slideIndex`, points coordinates (`x`, `y`, `w`, `h`), and `options.password` on read/find/render/extractImages.

* `create(path, specJson)` / `read(path, optionsJson)` / `extractText(path)` / `find(path, query, optionsJson)`
* `addSlide(path, slideSpecJson)` / `deleteSlide(path, slideIndex)` / `duplicateSlide(path, slideIndex, insertAtIndex)` / `reorderSlide(path, fromIndex, toIndex)`
* `updateSlideText(path, slideIndex, replacementsJson)` / `replaceText(path, replacementsJson, outputPath)`
* `insertImage(path, slideIndex, imagePath, anchorJson)` / `extractImages(path, outputDir, optionsJson)` / `addChart(path, slideIndex, chartJson)`
* `renderSlide(path, slideIndex, optionsJson)` (`base64` & `dataUrl` PNG, `scale` in `(0.1, 4.0]`) / `renderSlideToFile(path, slideIndex, outputPath, optionsJson)`
* `apply(path, operationsJson, outputPath)`.

### 4. `office.template()` (`TemplateApi`)

* **Template Formats**: `.xlsx`, `.xlsm`, `.docx`, `.docm`, `.pptx`, `.pptm` (preserves `.xlsm`/`.docm`/`.pptm` macro containers).
* **Placeholder Syntax / プレースホルダ構文**:
  * Scalar / Nested dot-path: `{{title}}`, `{{customer.name}}`, `{{items[0].name}}`
  * Repeating row + loop variables: `{{items[].name}}`, `{{$index}}` (1-based), `{{$index0}}` (0-based), `{{$count}}` (expands Excel rows, Word `CTRow` tables, and PowerPoint tables; updates Excel cloned formulas & `SUM` ranges and preserves numeric/boolean cell types)
  * Formatting pipes: `{{price|number:#,##0.00}}`, `{{rate|percent:1}}`, `{{code|trim|upper}}`, `{{note|lower}}`, `{{missing|default:N/A}}`
  * Conditionals: inline `{{#if cond}}...{{else}}...{{/if}}` / `{{#unless cond}}...{{/unless}}`, plus standalone row/paragraph block markers in Excel & Word (`{{#if cond}}` ... `{{else}}` ... `{{/if}}`)
  * Word Image: `{{@logo}}` where data value is a sandboxed image path or `{path, widthPt?, heightPt?, align?}`
* **Methods**: `inspectPlaceholders(templatePath)`, `render(templatePath, outputPath, dataJson, optionsJson)`, `renderExcel(...)`, `renderWord(...)`, `renderPptx(...)`.

### 5. `office.macro()` (`MacroApi` — 15 Methods)

* **Pure Java (Cross-Platform)**:
  * `status()` / `detect()`: Reports origin policy, kill-switch flags, Windows COM availability (`excel`, `word`, `pptx`), and LibreOffice CLI detection.
  * `list(path)`: Lists embedded VBA modules (`name`, `type`, `lineCount`) and parsed `Sub`/`Function`/`Property` signatures.
  * `readSource(path, moduleName)`: Reads VBA source code of one module or all modules.
  * `copyVbaProject(sourcePath, targetPath, outputPath)`: Copies `vbaProject.bin` from `.xlsm` onto another workbook producing `.xlsm`.
  * `strip(path, outputPath)`: Strips VBA macro projects and macro content types/relationships cleanly into macro-free OOXML (`.xlsx`/`.docx`/`.pptx`).
* **Local-Origin Desktop COM / LibreOffice Automation**:
  * `run(path, macroName, argsJson, optionsJson)` / `runExcel(...)` / `runWord(...)` / `runPptx(...)`: Runs a named VBA procedure (up to `30` primitive args; optional `save`, `saveAs`, `exportPdf`, `readOnly`, `visible`, `enableEvents`, `automationSecurity`, `timeoutMs`).
  * `injectModule(path, moduleName, vbaCode, optionsJson)` / `removeModule(path, moduleName, optionsJson)` (requires Office Trust Center VBA access).
  * `exportPdf(path, outputPdfPath, optionsJson)` / `convert(inputPath, outputPath, optionsJson)` / `print(path, optionsJson)` (PDF/format conversion fall back to LibreOffice `soffice` if Office COM is unavailable; `.xlsm`->`.xlsx`/`.docm`->`.docx`/`.pptm`->`.pptx` convert strips directly in Pure Java).

### 6. `office.tools()` (`ToolsApi` — 41 Tools)

* `schema()`: Returns OpenAI/Anthropic-compatible JSON array of **41 `office_*` tools**:
  * Top-level & Security: `office_inspect`, `office_extract_text`, `office_extract_images`, `office_encrypt`, `office_decrypt`
  * Macro & Conversion: `office_macro_status`, `office_macro_list`, `office_macro_read`, `office_macro_strip`, `office_macro_run`, `office_export_pdf`, `office_convert`
  * Excel: `office_excel_info`, `office_excel_read`, `office_excel_create`, `office_excel_write_range`, `office_excel_append_rows`, `office_excel_apply`, `office_excel_to_csv`, `office_excel_from_csv`, `office_excel_find`, `office_excel_replace`, `office_excel_chart`, `office_excel_validation`, `office_excel_conditional_format`, `office_excel_page_setup`, `office_excel_sort`
  * Word: `office_word_read`, `office_word_create`, `office_word_apply`, `office_word_find`, `office_word_header_footer`, `office_word_page_setup`, `office_word_merge`
  * PowerPoint: `office_pptx_read`, `office_pptx_create`, `office_pptx_apply`, `office_pptx_render_slide`, `office_pptx_chart`
  * Templates: `office_template_inspect`, `office_template_render`
* `execute(toolName, argsJson)`: Executes any `office_*` tool directly.
* `runBatch(batchJson)`: Executes `{stopOnError?, steps: [{id?, tool, args}]}` sequentially (up to `200` steps).

---

## Quick Start / 使用例

```javascript
function setup() {
    // 1. Create and read an Excel workbook
    office.excel().create("reports/sales.xlsx", JSON.stringify({
        sheets: [{
            name: "Summary",
            headers: ["Item", "Qty", "Price", "Total"],
            headerStyle: { bold: true, fillColor: "#2B579A", fontColor: "#FFFFFF" },
            rows: [
                ["Widget A", 2, 1500, { formula: "B2*C2", style: { numberFormat: "#,##0" } }],
                ["Widget B", 3, 2200, { formula: "B3*C3", style: { numberFormat: "#,##0" } }]
            ],
            autoSizeColumns: true
        }]
    }));
    const data = JSON.parse(office.excel().readSheet("reports/sales.xlsx", "Summary", JSON.stringify({ headerRow: true })));
    console.log("Records:", data.records);

    // 2. Render a Word template with repeating rows, pipes, conditionals & logo
    office.template().render(
        "templates/invoice.docx",
        "output/invoice_001.docx",
        JSON.stringify({
            customer: { name: "Acme Corp" },
            logo: "assets/logo.png",
            items: [
                { name: "Service A", amount: 50000 },
                { name: "Service B", amount: 30000 }
            ]
        }),
        null
    );

    // 3. Inspect or strip VBA macros cross-platform, or run COM macros on trusted local pages
    const macroList = JSON.parse(office.macro().list("workbooks/macro.xlsm"));
    console.log("VBA Modules:", macroList.moduleCount);

    // 4. Expose all 41 office_* tools alongside webauto.tools() for window.llm
    const officeTools = JSON.parse(office.tools().schema());
    console.log("Registered office tools:", officeTools.length);
}
```

---

## Build, Test & Licenses / ビルド・テスト・ライセンス

```bash
mvn -B -pl Office -am package
mvn -B -pl Office -am test
```

* Deliverable: `Office/target/Office.jar`
* Third-Party Libraries (bundled in `Office.jar`): Apache POI `6.0.0`, Apache XMLBeans `5.4.1`, Apache Commons (Codec, Collections4, Compress, IO, Lang3, Math3), Apache Log4j API `2.26.1`, SparseBitSet `1.3` (all `Apache-2.0`), CurvesAPI `1.08` (`BSD-3-Clause`). Host-provided: `webviewer-plugin-api`, Gson `2.14.0` (`Apache-2.0`). See `office.licenses()` / [licenses.txt](src/main/resources/ken/mizoguch/webviewer/office/licenses.txt).
