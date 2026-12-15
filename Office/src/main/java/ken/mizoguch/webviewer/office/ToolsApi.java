package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.tools()}) exposing OpenAI/Anthropic-compatible
 * {@code office_*} tool schemas, direct tool execution, and multi-step batch pipelines for
 * {@code window.llm} and {@code window.webauto} integration.
 */
public final class ToolsApi {

    static final int MAX_BATCH_STEPS = 200;
    private static final String SCHEMA_JSON = OfficeJson.toCompactJson(buildCanonicalTools());

    private final Office owner_;
    private final ExcelEngine excel_;
    private final WordEngine word_;
    private final PptxEngine pptx_;
    private final TemplateEngine template_;
    private final MacroEngine macro_;

    ToolsApi(
            Office owner,
            ExcelEngine excel,
            WordEngine word,
            PptxEngine pptx,
            TemplateEngine template,
            MacroEngine macro) {
        owner_ = owner;
        excel_ = excel;
        word_ = word;
        pptx_ = pptx;
        template_ = template;
        macro_ = macro;
    }

    /**
     * Returns JSON array of OpenAI/Anthropic-compatible {@code office_*} tool definitions.
     */
    public String schema() {
        return SCHEMA_JSON;
    }

    /**
     * Executes a single canonical {@code office_*} tool call with JSON arguments.
     */
    public String execute(String toolName, String argsJson) {
        try {
            if ((toolName == null) || toolName.trim().isEmpty()) {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.tools.unknownTool", String.valueOf(toolName)));
            }
            JsonObject args = OfficeJson.parseOptionalObject(argsJson, OfficeI18n.get("office.ctx.toolArgs"));
            JsonObject result = dispatch(toolName.trim(), args);
            return OfficeJson.toJson(result);
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a sequential batch of {@code office_*} tool steps ({@code {stopOnError?, steps:[...]}}).
     */
    public String runBatch(String batchJson) {
        try {
            JsonObject batch = OfficeJson.parseObject(batchJson, OfficeI18n.get("office.ctx.batch"));
            boolean stopOnError = OfficeJson.optBoolean(batch, "stopOnError", true);
            JsonArray steps = OfficeJson.optArray(batch, "steps");
            if (steps == null) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldArray", "steps"));
            }
            if (steps.size() > MAX_BATCH_STEPS) {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.tools.tooManySteps", steps.size(), MAX_BATCH_STEPS));
            }

            JsonArray results = new JsonArray();
            boolean allOk = true;
            int completed = 0;
            int failedIndex = -1;

            for (int i = 0; i < steps.size(); i++) {
                JsonElement stepEl = steps.get(i);
                if ((stepEl == null) || !stepEl.isJsonObject()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.tools.invalidStep", i));
                }
                JsonObject stepObj = stepEl.getAsJsonObject();
                String id = OfficeJson.optString(stepObj, "id");
                String tool = OfficeJson.requireString(stepObj, "tool");
                JsonObject stepArgs = stepObj.has("args") ? parseArgsElement(stepObj.get("args")) : new JsonObject();

                JsonObject stepResult;
                boolean stepOk;
                try {
                    stepResult = dispatch(tool.trim(), stepArgs);
                    stepOk = OfficeJson.optBoolean(stepResult, "ok", true);
                } catch (IOException | RuntimeException ex) {
                    owner_.logException(ex);
                    stepResult = OfficeJson.parseObject(OfficeJson.errorJson(ex), "error");
                    stepOk = false;
                }

                JsonObject entry = new JsonObject();
                entry.addProperty("index", i);
                if (id != null) {
                    entry.addProperty("id", id);
                }
                entry.addProperty("tool", tool);
                entry.addProperty("ok", stepOk);
                entry.add("result", stepResult);
                results.add(entry);

                if (stepOk) {
                    completed++;
                } else {
                    allOk = false;
                    if (failedIndex < 0) {
                        failedIndex = i;
                    }
                    if (stopOnError) {
                        break;
                    }
                }
            }

            JsonObject out = new JsonObject();
            out.addProperty("ok", allOk);
            out.addProperty("totalSteps", steps.size());
            out.addProperty("completedSteps", completed);
            if (failedIndex >= 0) {
                out.addProperty("failedStepIndex", failedIndex);
            }
            out.add("results", results);
            return OfficeJson.toJson(out);
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    private JsonObject dispatch(String tool, JsonObject args) throws IOException {
        return switch (tool) {
            case "office_inspect" -> owner_.inspectObject(reqStr(args, "path", tool));
            case "office_extract_text" -> {
                Integer maxChars = OfficeJson.optInt(args, "maxChars");
                yield owner_.extractTextObject(
                        reqStr(args, "path", tool),
                        (maxChars != null) ? Math.max(1, maxChars.intValue()) : OfficeSandbox.MAX_TEXT_CHARS);
            }
            case "office_extract_images" -> owner_.extractImagesObject(
                    reqStr(args, "path", tool),
                    reqStr(args, "outputDir", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_encrypt" -> owner_.encryptObject(
                    reqStr(args, "path", tool),
                    reqStr(args, "password", tool),
                    OfficeJson.optString(args, "outputPath"));
            case "office_decrypt" -> owner_.decryptObject(
                    reqStr(args, "path", tool),
                    reqStr(args, "password", tool),
                    OfficeJson.optString(args, "outputPath"));

            case "office_macro_status" -> macro_.status();
            case "office_macro_list" -> macro_.list(reqStr(args, "path", tool));
            case "office_macro_read" -> macro_.readSource(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "moduleName"));
            case "office_macro_strip" -> macro_.strip(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "outputPath"));
            case "office_macro_run" -> macro_.run(
                    reqStr(args, "path", tool),
                    reqStr(args, "macroName", tool),
                    toJsonArg(args, "args", false, tool),
                    toJsonArg(args, "options", false, tool));
            case "office_export_pdf" -> macro_.exportPdf(
                    reqStr(args, "path", tool),
                    reqStr(args, "outputPath", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_convert" -> macro_.convert(
                    reqStr(args, "path", tool),
                    reqStr(args, "outputPath", tool),
                    toJsonArg(args, "options", false, tool));

            case "office_excel_info" -> excel_.info(reqStr(args, "path", tool));
            case "office_excel_read" -> {
                String path = reqStr(args, "path", tool);
                String sheet = OfficeJson.optString(args, "sheet");
                JsonObject readOpts = new JsonObject();
                copyIfPresent(args, readOpts, "range");
                copyIfPresent(args, readOpts, "headerRow");
                copyIfPresent(args, readOpts, "evaluateFormulas");
                copyIfPresent(args, readOpts, "includeFormulas");
                copyIfPresent(args, readOpts, "includeCells");
                copyIfPresent(args, readOpts, "maxRows");
                copyIfPresent(args, readOpts, "offsetRow");
                copyIfPresent(args, readOpts, "password");
                yield excel_.readSheet(path, sheet, OfficeJson.toCompactJson(readOpts));
            }
            case "office_excel_create" -> excel_.create(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "spec", false, tool));
            case "office_excel_write_range" -> excel_.writeRange(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    OfficeJson.optString(args, "startRef", "A1"),
                    toJsonArg(args, "rows", true, tool),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_append_rows" -> excel_.appendRows(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    toJsonArg(args, "rows", true, tool),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_apply" -> excel_.apply(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "operations", true, tool),
                    OfficeJson.optString(args, "outputPath"));
            case "office_excel_to_csv" -> excel_.toCsv(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    reqStr(args, "csvPath", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_from_csv" -> excel_.fromCsv(
                    reqStr(args, "csvPath", tool),
                    reqStr(args, "xlsxPath", tool),
                    OfficeJson.optString(args, "sheet"),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_find" -> excel_.find(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    reqStr(args, "query", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_replace" -> excel_.replace(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    toJsonArg(args, "replacements", true, tool),
                    toJsonArg(args, "options", false, tool));
            case "office_excel_chart" -> excel_.addChart(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    toJsonArg(args, "chart", true, tool));
            case "office_excel_validation" -> excel_.setValidation(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    reqStr(args, "range", tool),
                    toJsonArg(args, "validation", true, tool));
            case "office_excel_conditional_format" -> excel_.addConditionalFormat(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    reqStr(args, "range", tool),
                    toJsonArg(args, "rule", true, tool));
            case "office_excel_page_setup" -> excel_.setPageSetup(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    toJsonArg(args, "setup", true, tool));
            case "office_excel_sort" -> excel_.sortRange(
                    reqStr(args, "path", tool),
                    OfficeJson.optString(args, "sheet"),
                    reqStr(args, "range", tool),
                    toJsonArg(args, "options", false, tool));

            case "office_word_read" -> {
                JsonObject readOpts = new JsonObject();
                copyIfPresent(args, readOpts, "includeRuns");
                copyIfPresent(args, readOpts, "password");
                yield word_.read(reqStr(args, "path", tool), OfficeJson.toCompactJson(readOpts));
            }
            case "office_word_create" -> word_.create(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "spec", false, tool));
            case "office_word_apply" -> word_.apply(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "operations", true, tool),
                    OfficeJson.optString(args, "outputPath"));
            case "office_word_find" -> word_.find(
                    reqStr(args, "path", tool),
                    reqStr(args, "query", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_word_header_footer" -> {
                String path = reqStr(args, "path", tool);
                String hdr = toJsonArg(args, "header", false, tool);
                String ftr = toJsonArg(args, "footer", false, tool);
                boolean hSet = false;
                boolean fSet = false;
                if (hdr != null) {
                    word_.setHeader(path, hdr);
                    hSet = true;
                }
                if (ftr != null) {
                    word_.setFooter(path, ftr);
                    fSet = true;
                }
                JsonObject res = OfficeJson.ok();
                res.addProperty("path", path);
                res.addProperty("headerSet", hSet);
                res.addProperty("footerSet", fSet);
                yield res;
            }
            case "office_word_page_setup" -> word_.setPageSetup(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "setup", true, tool));
            case "office_word_merge" -> word_.merge(
                    toJsonArg(args, "paths", true, tool),
                    reqStr(args, "outputPath", tool),
                    toJsonArg(args, "options", false, tool));

            case "office_pptx_read" -> pptx_.read(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "options", false, tool));
            case "office_pptx_create" -> pptx_.create(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "spec", false, tool));
            case "office_pptx_apply" -> pptx_.apply(
                    reqStr(args, "path", tool),
                    toJsonArg(args, "operations", true, tool),
                    OfficeJson.optString(args, "outputPath"));
            case "office_pptx_render_slide" -> {
                String path = reqStr(args, "path", tool);
                int slideIndex = OfficeJson.optInt(args, "slideIndex", 1);
                String outPath = OfficeJson.optString(args, "outputPath");
                String opts = toJsonArg(args, "options", false, tool);
                yield ((outPath != null) && !outPath.trim().isEmpty())
                        ? pptx_.renderSlideToFile(path, slideIndex, outPath, opts)
                        : pptx_.renderSlide(path, slideIndex, opts);
            }
            case "office_pptx_chart" -> pptx_.addChart(
                    reqStr(args, "path", tool),
                    OfficeJson.optInt(args, "slideIndex", 1),
                    toJsonArg(args, "chart", true, tool));

            case "office_template_inspect" -> template_.inspectPlaceholders(
                    reqStr(args, "templatePath", tool));
            case "office_template_render" -> template_.render(
                    reqStr(args, "templatePath", tool),
                    reqStr(args, "outputPath", tool),
                    toJsonArg(args, "data", false, tool),
                    toJsonArg(args, "options", false, tool));
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.tools.unknownTool", tool));
        };
    }

    private static String reqStr(JsonObject args, String key, String tool) {
        String val = OfficeJson.optString(args, key);
        if ((val == null) || val.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.tools.missingParam", key, tool));
        }
        return val;
    }

    private static String toJsonArg(JsonObject args, String key, boolean required, String tool) {
        JsonElement el = args.get(key);
        if ((el == null) || el.isJsonNull()) {
            if (required) {
                throw new IllegalArgumentException(OfficeI18n.get("office.tools.missingParam", key, tool));
            }
            return null;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return OfficeJson.toCompactJson(el);
    }

    private static JsonObject parseArgsElement(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return new JsonObject();
        }
        if (el.isJsonObject()) {
            return el.getAsJsonObject();
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return OfficeJson.parseOptionalObject(el.getAsString(), OfficeI18n.get("office.ctx.toolArgs"));
        }
        throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", "args"));
    }

    private static void copyIfPresent(JsonObject src, JsonObject dst, String key) {
        if (src.has(key) && !src.get(key).isJsonNull()) {
            dst.add(key, src.get(key));
        }
    }

    private static JsonArray buildCanonicalTools() {
        JsonArray arr = new JsonArray();
        arr.add(toolDef("office_inspect", "Inspect metadata and structure of an Office file (.xlsx, .xlsm, .xls, .docx, .docm, .pptx, .pptm).",
                prop("path", "string", "Sandboxed file path inside webPath", true)));
        arr.add(toolDef("office_extract_text", "Extract plain text from an Office file (.xlsx, .xlsm, .xls, .docx, .docm, .pptx, .pptm).",
                prop("path", "string", "Sandboxed file path inside webPath", true),
                prop("maxChars", "integer", "Optional maximum character cap", false)));
        arr.add(toolDef("office_extract_images", "Extract embedded pictures from a workbook, Word document, or PowerPoint presentation into outputDir.",
                prop("path", "string", "Sandboxed Office file path inside webPath", true),
                prop("outputDir", "string", "Target sandboxed directory path to save extracted images", true),
                prop("options", "object", "Optional password for encrypted files", false)));
        arr.add(toolDef("office_encrypt", "Encrypt an OOXML document (.xlsx, .xlsm, .docx, .docm, .pptx, .pptm) with an Agile password.",
                prop("path", "string", "Source sandboxed OOXML file path", true),
                prop("password", "string", "Non-empty encryption password", true),
                prop("outputPath", "string", "Optional output path (in-place when omitted)", false)));
        arr.add(toolDef("office_decrypt", "Decrypt a password-protected OOXML document to plaintext OOXML.",
                prop("path", "string", "Source encrypted sandboxed OOXML path", true),
                prop("password", "string", "Password used to decrypt the file", true),
                prop("outputPath", "string", "Optional output path (in-place when omitted)", false)));

        arr.add(toolDef("office_macro_status", "Inspect VBA/COM macro execution availability and origin policy status.",
                prop("unused", "string", "No parameters required", false)));
        arr.add(toolDef("office_macro_list", "List VBA modules and procedure names embedded in a macro-enabled Office file.",
                prop("path", "string", "Sandboxed Office file path (.xlsm, .docm, .pptm, .xls)", true)));
        arr.add(toolDef("office_macro_read", "Read VBA module source code from a macro-enabled Office file.",
                prop("path", "string", "Sandboxed Office file path", true),
                prop("moduleName", "string", "Optional VBA module name (all modules when omitted)", false)));
        arr.add(toolDef("office_macro_strip", "Remove embedded VBA macro project from an Office file in Pure Java.",
                prop("path", "string", "Source sandboxed Office file path", true),
                prop("outputPath", "string", "Optional output path (in-place when omitted)", false)));
        arr.add(toolDef("office_macro_run", "Execute a VBA macro via Microsoft Office COM automation on trusted local origins.",
                prop("path", "string", "Sandboxed Office file path", true),
                prop("macroName", "string", "Macro/procedure name to run (e.g. Module1.Main)", true),
                prop("args", "array", "Optional array of up to 30 primitive macro arguments", false),
                prop("options", "object", "Optional timeoutMs, save, visible settings", false)));
        arr.add(toolDef("office_export_pdf", "Export an Excel, Word, or PowerPoint file to PDF via desktop Office COM or LibreOffice fallback.",
                prop("path", "string", "Source sandboxed Office file path", true),
                prop("outputPath", "string", "Target sandboxed .pdf output path", true),
                prop("options", "object", "Optional export settings", false)));
        arr.add(toolDef("office_convert", "Convert between Office document formats via desktop Office COM or LibreOffice fallback.",
                prop("path", "string", "Source sandboxed Office file path", true),
                prop("outputPath", "string", "Target sandboxed output path with target extension", true),
                prop("options", "object", "Optional conversion settings", false)));

        arr.add(toolDef("office_excel_info", "Inspect sheets, dimensions, merged regions, and properties of an .xlsx, .xlsm, or .xls workbook.",
                prop("path", "string", "Sandboxed Excel file path", true)));
        arr.add(toolDef("office_excel_read", "Read cell values, headers, records, or formulas from an .xlsx, .xlsm, or .xls sheet.",
                prop("path", "string", "Sandboxed Excel file path", true),
                prop("sheet", "string", "Sheet name or 0-based index (default first sheet)", false),
                prop("range", "string", "Optional A1 range such as A1:F50", false),
                prop("headerRow", "boolean", "Use first row as header keys and return records array", false),
                prop("evaluateFormulas", "boolean", "Evaluate formula cells before reading (default true)", false),
                prop("includeFormulas", "boolean", "Include raw formula strings map", false),
                prop("includeCells", "boolean", "Include per-cell metadata array", false),
                prop("maxRows", "integer", "Max rows to read (default 10000, max 50000)", false),
                prop("offsetRow", "integer", "0-based row offset within selection", false),
                prop("password", "string", "Optional password for encrypted files", false)));
        arr.add(toolDef("office_excel_create", "Create a new .xlsx or .xlsm workbook from a structured JSON specification.",
                prop("path", "string", "Target sandboxed .xlsx/.xlsm file path", true),
                prop("spec", "object", "Workbook spec with properties and sheets array", false)));
        arr.add(toolDef("office_excel_write_range", "Write a 2D array or object array into an Excel worksheet starting at startRef.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name (default first/Sheet1)", false),
                prop("startRef", "string", "Top-left A1 cell reference (default A1)", false),
                prop("rows", "array", "Array of row arrays or array of record objects", true),
                prop("options", "object", "Optional headers, writeHeaders, clearSheet, style, headerStyle, autoSizeColumns", false)));
        arr.add(toolDef("office_excel_append_rows", "Append rows after the last populated row of an Excel worksheet.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("rows", "array", "Array of row arrays or array of record objects", true),
                prop("options", "object", "Optional headers, style, evaluateFormulas", false)));
        arr.add(toolDef("office_excel_apply", "Execute multiple Excel operations (cells, styles, charts, validations, etc.) in one pass.",
                prop("path", "string", "Source/target sandboxed .xlsx/.xlsm file path", true),
                prop("operations", "array", "Array of operation objects (max 500)", true),
                prop("outputPath", "string", "Optional output .xlsx/.xlsm path to keep source untouched", false)));
        arr.add(toolDef("office_excel_to_csv", "Export an Excel (.xlsx, .xlsm, .xls) worksheet to an RFC 4180 CSV file.",
                prop("path", "string", "Source sandboxed Excel file path", true),
                prop("sheet", "string", "Sheet name or 0-based index", false),
                prop("csvPath", "string", "Target sandboxed .csv path", true),
                prop("options", "object", "Optional delimiter, charset, bom, evaluateFormulas, password", false)));
        arr.add(toolDef("office_excel_from_csv", "Import an RFC 4180 CSV file into an Excel worksheet.",
                prop("csvPath", "string", "Source sandboxed .csv path", true),
                prop("xlsxPath", "string", "Target sandboxed .xlsx/.xlsm path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("options", "object", "Optional delimiter, charset, parseNumbers, clearSheet, autoSizeColumns", false)));
        arr.add(toolDef("office_excel_find", "Search Excel cells matching query (supports regex, matchCase, wholeCell, searchFormulas).",
                prop("path", "string", "Sandboxed .xlsx/.xlsm/.xls file path", true),
                prop("sheet", "string", "Optional sheet filter (all sheets when omitted)", false),
                prop("query", "string", "Search query string or regex pattern", true),
                prop("options", "object", "Optional regex, matchCase, wholeCell, searchFormulas, limit, password", false)));
        arr.add(toolDef("office_excel_replace", "Replace text across Excel string cells in one sheet or across the whole workbook.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Optional sheet filter (all sheets when omitted)", false),
                prop("replacements", "object", "Map or array of {find, replace, regex, matchCase, wholeCell} rules", true),
                prop("options", "object", "Optional regex, matchCase, wholeCell, range, evaluateFormulas", false)));
        arr.add(toolDef("office_excel_chart", "Add a chart (column, bar, line, pie, area, scatter) to an Excel worksheet.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("chart", "object", "Chart spec with type, title, categoriesRange, series, anchor", true)));
        arr.add(toolDef("office_excel_validation", "Add a data validation rule (list, integer, decimal, textLength, date, formula) to a range.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("range", "string", "Target A1 range (e.g. B2:B20)", true),
                prop("validation", "object", "Validation spec with type, values/formula/operator/min/max", true)));
        arr.add(toolDef("office_excel_conditional_format", "Add a conditional formatting rule (operator/formula with fill/font styling) to a range.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("range", "string", "Target A1 range", true),
                prop("rule", "object", "Conditional formatting spec with operator/formula1/fillColor/fontColor/bold", true)));
        arr.add(toolDef("office_excel_page_setup", "Configure Excel worksheet print setup (orientation, paperSize, fitWidth, fitHeight, margins).",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("setup", "object", "Page setup options", true)));
        arr.add(toolDef("office_excel_sort", "Sort rows in an Excel cell range by a key column.",
                prop("path", "string", "Sandboxed .xlsx/.xlsm file path", true),
                prop("sheet", "string", "Target sheet name", false),
                prop("range", "string", "Target A1 range (e.g. A1:D20)", true),
                prop("options", "object", "Optional column, ascending/order, hasHeader", false)));

        arr.add(toolDef("office_word_read", "Read paragraphs, tables, headers, footers, footnotes, comments, images, and text from a Word file.",
                prop("path", "string", "Sandboxed .docx/.docm file path", true),
                prop("includeRuns", "boolean", "Include per-run styling metadata", false),
                prop("password", "string", "Optional password for encrypted files", false)));
        arr.add(toolDef("office_word_create", "Create a new .docx/.docm document from properties, headers/footers, and content blocks.",
                prop("path", "string", "Target sandboxed .docx/.docm file path", true),
                prop("spec", "object", "Word document spec", false)));
        arr.add(toolDef("office_word_apply", "Execute multiple Word document operations in a single pass.",
                prop("path", "string", "Source/target sandboxed .docx/.docm file path", true),
                prop("operations", "array", "Array of Word operations (max 500)", true),
                prop("outputPath", "string", "Optional output .docx/.docm path", false)));
        arr.add(toolDef("office_word_find", "Search body paragraphs, tables, headers, and footers in a Word document.",
                prop("path", "string", "Sandboxed .docx/.docm file path", true),
                prop("query", "string", "Search query string or regex pattern", true),
                prop("options", "object", "Optional regex, matchCase, limit, password", false)));
        arr.add(toolDef("office_word_header_footer", "Set or replace the default header and/or footer (with optional page numbers) in a Word file.",
                prop("path", "string", "Sandboxed .docx/.docm file path", true),
                prop("header", "object", "Optional header string or paragraph spec", false),
                prop("footer", "object", "Optional footer string or paragraph spec (supports pageNumbers/runs)", false)));
        arr.add(toolDef("office_word_page_setup", "Configure Word section page size, orientation, and margins in points.",
                prop("path", "string", "Sandboxed .docx/.docm file path", true),
                prop("setup", "object", "Page setup spec (paperSize, orientation, marginTop/Bottom/Left/Right)", true)));
        arr.add(toolDef("office_word_merge", "Merge multiple Word documents sequentially into a single output file.",
                prop("paths", "array", "Non-empty array of source .docx/.docm paths", true),
                prop("outputPath", "string", "Target sandboxed .docx/.docm output path", true),
                prop("options", "object", "Optional pageBreak boolean (default true)", false)));

        arr.add(toolDef("office_pptx_read", "Read slide metadata, titles, shapes, tables, images, and notes from a PowerPoint file.",
                prop("path", "string", "Sandboxed .pptx/.pptm file path", true),
                prop("options", "object", "Optional read options including password", false)));
        arr.add(toolDef("office_pptx_create", "Create a new .pptx/.pptm presentation with slideSize, properties, and slides array.",
                prop("path", "string", "Target sandboxed .pptx/.pptm file path", true),
                prop("spec", "object", "Presentation spec with slideSize, properties, and slides", false)));
        arr.add(toolDef("office_pptx_apply", "Execute multiple PowerPoint slide operations in a single pass.",
                prop("path", "string", "Source/target sandboxed .pptx/.pptm file path", true),
                prop("operations", "array", "Array of PowerPoint operations (max 500)", true),
                prop("outputPath", "string", "Optional output .pptx/.pptm path", false)));
        arr.add(toolDef("office_pptx_render_slide", "Render a 1-based PowerPoint slide to a PNG image (file output when outputPath provided, else Base64).",
                prop("path", "string", "Sandboxed .pptx/.pptm file path", true),
                prop("slideIndex", "integer", "1-based slide index (default 1)", false),
                prop("outputPath", "string", "Optional target sandboxed .png path", false),
                prop("options", "object", "Optional scale (0.1..4.0), backgroundColor, password", false)));
        arr.add(toolDef("office_pptx_chart", "Add a chart (column, bar, line, pie, area, scatter) to a 1-based PowerPoint slide.",
                prop("path", "string", "Sandboxed .pptx/.pptm file path", true),
                prop("slideIndex", "integer", "1-based slide index (default 1)", false),
                prop("chart", "object", "Chart spec with type, title, categories, series, x, y, w, h", true)));

        arr.add(toolDef("office_template_inspect", "Inspect scalar, repeating array, and image placeholders inside an Office template.",
                prop("templatePath", "string", "Sandboxed template path (.xlsx, .xlsm, .docx, .docm, .pptx, or .pptm)", true)));
        arr.add(toolDef("office_template_render", "Render an Office template (.xlsx/.xlsm/.docx/.docm/.pptx/.pptm) with JSON data, pipes, and conditionals.",
                prop("templatePath", "string", "Sandboxed template path", true),
                prop("outputPath", "string", "Sandboxed output file path", true),
                prop("data", "object", "Template data object (supports nested objects, arrays, $index/$count, pipes, #if/#unless, @images)", false),
                prop("options", "object", "Optional tables, removeEmptyRepeatRow, evaluateFormulas", false)));
        return arr;
    }

    private record PropSpec(String name, String type, String description, boolean required) {
    }

    private static PropSpec prop(String name, String type, String description, boolean required) {
        return new PropSpec(name, type, description, required);
    }

    private static JsonObject toolDef(String name, String description, PropSpec... props) {
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        for (PropSpec spec : props) {
            JsonObject pObj = new JsonObject();
            pObj.addProperty("type", spec.type());
            pObj.addProperty("description", spec.description());
            properties.add(spec.name(), pObj);
            if (spec.required()) {
                required.add(spec.name());
            }
        }
        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        if (!required.isEmpty()) {
            parameters.add("required", required);
        }

        JsonObject fn = new JsonObject();
        fn.addProperty("name", name);
        fn.addProperty("description", description);
        fn.add("parameters", parameters);

        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("type", "function");
        wrapper.add("function", fn);
        return wrapper;
    }
}
