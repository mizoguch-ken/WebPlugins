package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.hpsf.DocumentSummaryInformation;
import org.apache.poi.hpsf.SummaryInformation;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ooxml.POIXMLProperties;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.ComparisonOperator;
import org.apache.poi.ss.usermodel.ConditionalFormattingRule;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Drawing;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.FontFormatting;
import org.apache.poi.ss.usermodel.FontUnderline;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.Name;
import org.apache.poi.ss.usermodel.PageMargin;
import org.apache.poi.ss.usermodel.PaperSize;
import org.apache.poi.ss.usermodel.PatternFormatting;
import org.apache.poi.ss.usermodel.Picture;
import org.apache.poi.ss.usermodel.PictureData;
import org.apache.poi.ss.usermodel.PrintOrientation;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.BarGrouping;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.LegendPosition;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChart;
import org.apache.poi.xddf.usermodel.chart.XDDFChartAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFChartLegend;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFDataValidationHelper;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFHyperlink;
import org.apache.poi.xssf.usermodel.XSSFPicture;
import org.apache.poi.xssf.usermodel.XSSFPrintSetup;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFSheetConditionalFormatting;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;

/**
 * Sandboxed Excel ({@code .xlsx}, {@code .xlsm}, read-only {@code .xls}) and RFC 4180 CSV engine backed by Apache POI.
 */
final class ExcelEngine {

    static final int DEFAULT_MAX_ROWS = 10_000;
    static final int MAX_READ_ROWS = 50_000;
    static final int MAX_OPERATIONS = 500;
    static final int MAX_CSV_ROWS = 100_000;

    private static final double EXACT_JS_INT_LIMIT = 9_007_199_254_740_991.0d;
    private static final DateTimeFormatter DATE_ONLY_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final Office owner_;

    ExcelEngine(Office owner) {
        owner_ = owner;
    }

    JsonObject create(String path, String specJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = resolveWritableNewOrOverwriteWorkbook(webPath, path);
        String ext = OfficeSandbox.extensionOf(target);
        JsonObject spec = OfficeJson.parseOptionalObject(specJson, OfficeI18n.get("office.ctx.excelSpec"));

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = createEmptyWorkbook(ext)) {
                StyleCache styleCache = new StyleCache(wb);
                applyWorkbookProperties(wb, OfficeJson.optObject(spec, "properties"));

                JsonArray sheets = OfficeJson.optArray(spec, "sheets");
                if ((sheets == null) || sheets.isEmpty()) {
                    wb.createSheet("Sheet1");
                } else {
                    for (int i = 0; i < sheets.size(); i++) {
                        JsonElement el = sheets.get(i);
                        if ((el == null) || !el.isJsonObject()) {
                            throw new IllegalArgumentException(
                                    OfficeI18n.get("office.json.mustBeObject", "sheets[" + i + "]"));
                        }
                        buildSheetFromSpec(wb, styleCache, el.getAsJsonObject(), webPath, i);
                    }
                }

                boolean eval = OfficeJson.optBoolean(spec, "evaluateFormulas", true);
                if (eval) {
                    evaluateAllSafe(wb);
                }

                OfficeSandbox.atomicWrite(target, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("sheetCount", wb.getNumberOfSheets());
                out.add("sheets", sheetSummaryArray(wb));
                return out;
            }
        });
    }

    JsonObject info(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        return OfficeClassLoader.runIO(() -> inspect(webPath, file));
    }

    JsonObject inspect(Path webPath, Path file) throws IOException {
        String ext = OfficeSandbox.extensionOf(file);
        try (Workbook wb = openReadWorkbook(file, null)) {
            JsonObject out = OfficeJson.ok();
            out.addProperty("format", ext);
            out.addProperty("macroEnabled", MacroEngine.isMacroEnabledExtension(ext)
                    || ((wb instanceof XSSFWorkbook xwb) && (xwb.getWorkbookType() == XSSFWorkbookType.XLSM)));
            out.addProperty("hasMacros", MacroEngine.hasVbaProject(file));
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("sizeBytes", Files.size(file));
            out.addProperty("sheetCount", wb.getNumberOfSheets());
            out.add("properties", readWorkbookProperties(wb));
            out.add("sheets", sheetSummaryArray(wb));
            return out;
        }
    }

    String extractPlainText(Path file, int maxChars) throws IOException {
        try (Workbook wb = openReadWorkbook(file, null)) {
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            StringBuilder sb = new StringBuilder();
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                if (s > 0) {
                    sb.append('\n');
                }
                sb.append("=== ").append(sheet.getSheetName()).append(" ===\n");
                int firstRow = sheet.getFirstRowNum();
                int lastRow = sheet.getLastRowNum();
                for (int r = firstRow; r <= lastRow; r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    short firstCol = row.getFirstCellNum();
                    short lastCol = row.getLastCellNum();
                    if ((firstCol < 0) || (lastCol <= 0)) {
                        continue;
                    }
                    boolean any = false;
                    StringBuilder line = new StringBuilder();
                    for (int c = firstCol; c < lastCol; c++) {
                        if (c > firstCol) {
                            line.append('\t');
                        }
                        Cell cell = row.getCell(c);
                        String text = (cell != null) ? formatCellText(cell, formatter, evaluator) : "";
                        if (!text.isEmpty()) {
                            any = true;
                            line.append(text);
                        }
                    }
                    if (any) {
                        sb.append(line).append('\n');
                    }
                    if (sb.length() >= maxChars) {
                        return OfficeJson.truncate(sb.toString(), maxChars);
                    }
                }
            }
            return OfficeJson.truncate(sb.toString(), maxChars);
        }
    }

    JsonObject readSheet(String path, String sheetName, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        String password = OfficeJson.optString(opts, "password");
        String rangeStr = OfficeJson.optString(opts, "range");
        boolean eval = OfficeJson.optBoolean(opts, "evaluateFormulas", true);
        boolean includeFormulas = OfficeJson.optBoolean(opts, "includeFormulas", false);
        boolean includeCells = OfficeJson.optBoolean(opts, "includeCells", false);
        int offsetRow = Math.max(0, OfficeJson.optInt(opts, "offsetRow", 0));
        int maxRows = Math.clamp(OfficeJson.optInt(opts, "maxRows", DEFAULT_MAX_ROWS), 1, MAX_READ_ROWS);

        JsonElement headerRowEl = opts.get("headerRow");
        boolean useHeaderRow = false;
        int explicitHeaderRowOneBased = -1;
        if ((headerRowEl != null) && !headerRowEl.isJsonNull()) {
            if (headerRowEl.isJsonPrimitive() && headerRowEl.getAsJsonPrimitive().isBoolean()) {
                useHeaderRow = headerRowEl.getAsBoolean();
            } else if (headerRowEl.isJsonPrimitive() && headerRowEl.getAsJsonPrimitive().isNumber()) {
                explicitHeaderRowOneBased = OfficeJson.optInt(opts, "headerRow", 1);
                useHeaderRow = explicitHeaderRowOneBased >= 1;
            } else {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldBoolean", "headerRow"));
            }
        }

        final boolean headerEnabled = useHeaderRow;
        final int headerRowOneBased = explicitHeaderRowOneBased;

        return OfficeClassLoader.runIO(() -> {
            try (Workbook wb = openReadWorkbook(file, password)) {
                Sheet sheet = resolveReadSheet(wb, sheetName);
                int sheetIdx = wb.getSheetIndex(sheet);
                DataFormatter formatter = new DataFormatter(Locale.ROOT);
                FormulaEvaluator evaluator = eval ? wb.getCreationHelper().createFormulaEvaluator() : null;

                int startRow;
                int endRow;
                int startCol;
                int endCol;

                if ((rangeStr != null) && !rangeStr.trim().isEmpty()) {
                    CellRangeAddress range = parseRange(rangeStr);
                    startRow = range.getFirstRow();
                    endRow = range.getLastRow();
                    startCol = range.getFirstColumn();
                    endCol = range.getLastColumn();
                } else {
                    if (sheet.getPhysicalNumberOfRows() == 0) {
                        JsonObject empty = OfficeJson.ok();
                        empty.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                        empty.addProperty("sheetName", sheet.getSheetName());
                        empty.addProperty("sheetIndex", sheetIdx);
                        empty.addProperty("rowCount", 0);
                        empty.addProperty("colCount", 0);
                        empty.addProperty("truncated", false);
                        empty.add("rows", new JsonArray());
                        if (headerEnabled) {
                            empty.add("headers", new JsonArray());
                            empty.add("records", new JsonArray());
                        }
                        empty.add("mergedRegions", mergedRegionsJson(sheet));
                        return empty;
                    }
                    startRow = sheet.getFirstRowNum();
                    endRow = sheet.getLastRowNum();
                    startCol = 0;
                    int maxCol = -1;
                    for (int r = startRow; r <= endRow; r++) {
                        Row row = sheet.getRow(r);
                        if ((row != null) && (row.getLastCellNum() > 0)) {
                            maxCol = Math.max(maxCol, row.getLastCellNum() - 1);
                        }
                    }
                    endCol = Math.max(0, maxCol);
                }

                List<String> headerNames = null;
                int dataStartRow = startRow + offsetRow;
                if (headerEnabled) {
                    int hdrRowIdx = (headerRowOneBased >= 1) ? (headerRowOneBased - 1) : startRow;
                    headerNames = readHeaderNames(sheet.getRow(hdrRowIdx), startCol, endCol, formatter, evaluator);
                    if ((headerRowOneBased < 1) && (offsetRow == 0)) {
                        dataStartRow = hdrRowIdx + 1;
                    }
                }

                int readEndRow = Math.min(endRow, dataStartRow + maxRows - 1);
                boolean truncated = readEndRow < endRow;

                JsonArray rowsArr = new JsonArray();
                JsonArray recordsArr = headerEnabled ? new JsonArray() : null;
                JsonArray cellsArr = includeCells ? new JsonArray() : null;
                JsonObject formulasObj = includeFormulas ? new JsonObject() : null;

                for (int r = dataStartRow; r <= readEndRow; r++) {
                    Row row = sheet.getRow(r);
                    JsonArray rowArr = new JsonArray();
                    JsonObject recordObj = headerEnabled ? new JsonObject() : null;

                    for (int c = startCol; c <= endCol; c++) {
                        Cell cell = (row != null) ? row.getCell(c) : null;
                        JsonElement valEl = readCellValueJson(cell, evaluator);
                        rowArr.add(valEl);

                        if (headerEnabled && (recordObj != null) && (headerNames != null)) {
                            String colKey = headerNames.get(c - startCol);
                            recordObj.add(colKey, valEl);
                        }
                        if ((cell != null) && includeFormulas && (cell.getCellType() == CellType.FORMULA)) {
                            formulasObj.addProperty(new CellReference(r, c).formatAsString(), cell.getCellFormula());
                        }
                        if (includeCells && (cell != null) && (cell.getCellType() != CellType.BLANK)) {
                            cellsArr.add(buildCellInfoObject(cell, formatter, evaluator));
                        }
                    }
                    rowsArr.add(rowArr);
                    if (recordsArr != null) {
                        recordsArr.add(recordObj);
                    }
                }

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("sheetIndex", sheetIdx);
                out.addProperty("rowCount", rowsArr.size());
                out.addProperty("colCount", Math.max(0, endCol - startCol + 1));
                out.addProperty("startRow", dataStartRow + 1);
                out.addProperty("startCol", startCol + 1);
                out.addProperty("endRow", Math.max(dataStartRow, readEndRow) + 1);
                out.addProperty("endCol", endCol + 1);
                out.addProperty("truncated", truncated);
                out.add("rows", rowsArr);
                if (headerEnabled && (headerNames != null)) {
                    JsonArray hdrArr = new JsonArray();
                    headerNames.forEach(hdrArr::add);
                    out.add("headers", hdrArr);
                    out.add("records", recordsArr);
                }
                out.add("mergedRegions", mergedRegionsJson(sheet));
                if (includeFormulas) {
                    out.add("formulas", formulasObj);
                }
                if (includeCells) {
                    out.add("cells", cellsArr);
                }
                return out;
            }
        });
    }

    JsonObject readCell(String path, String sheetName, String cellRef) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        CellReference ref = parseCellRef(cellRef);

        return OfficeClassLoader.runIO(() -> {
            try (Workbook wb = openReadWorkbook(file, null)) {
                Sheet sheet = resolveReadSheet(wb, sheetName);
                Row row = sheet.getRow(ref.getRow());
                Cell cell = (row != null) ? row.getCell(ref.getCol()) : null;
                DataFormatter formatter = new DataFormatter(Locale.ROOT);
                FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("ref", new CellReference(ref.getRow(), ref.getCol()).formatAsString());
                out.addProperty("row", ref.getRow() + 1);
                out.addProperty("col", ref.getCol() + 1);

                if (cell == null) {
                    out.addProperty("type", "BLANK");
                    out.add("value", JsonNull.INSTANCE);
                    out.addProperty("formatted", "");
                    out.add("formula", JsonNull.INSTANCE);
                } else {
                    JsonObject info = buildCellInfoObject(cell, formatter, evaluator);
                    out.addProperty("type", OfficeJson.optString(info, "type", "BLANK"));
                    out.add("value", info.get("value"));
                    out.addProperty("formatted", OfficeJson.optString(info, "formatted", ""));
                    out.add("formula", info.has("formula") ? info.get("formula") : JsonNull.INSTANCE);
                    if (cell.getCellStyle() instanceof XSSFCellStyle xStyle) {
                        out.add("style", readStyleSummary(xStyle));
                    }
                    if (cell.getCellComment() != null) {
                        out.addProperty("comment", cell.getCellComment().getString().getString());
                    }
                    if (cell.getHyperlink() != null) {
                        out.add("hyperlink", hyperlinkToJson(cell.getHyperlink()));
                    }
                }
                return out;
            }
        });
    }

    JsonObject writeCell(String path, String sheetName, String cellRef, String valueJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = resolveWritableNewOrExistingWorkbook(webPath, path);
        String ext = OfficeSandbox.extensionOf(target);
        CellReference ref = parseCellRef(cellRef);
        JsonElement valueEl = OfficeJson.parseCellValueInput(valueJson, OfficeI18n.get("office.ctx.excelValue"));

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(target, ext)) {
                StyleCache styleCache = new StyleCache(wb);
                XSSFSheet sheet = resolveOrCreateSheet(wb, sheetName);
                XSSFRow row = getOrCreateRow(sheet, ref.getRow());
                XSSFCell cell = getOrCreateCell(row, ref.getCol());

                applyCellPayload(wb, sheet, cell, valueEl, styleCache);
                evaluateAllSafe(wb);
                OfficeSandbox.atomicWrite(target, wb::write);

                DataFormatter formatter = new DataFormatter(Locale.ROOT);
                XSSFFormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("ref", new CellReference(ref.getRow(), ref.getCol()).formatAsString());
                out.add("value", readCellValueJson(cell, evaluator));
                out.addProperty("formatted", formatCellText(cell, formatter, evaluator));
                return out;
            }
        });
    }

    JsonObject writeRange(String path, String sheetName, String startRef, String rowsJson, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path target = resolveWritableNewOrExistingWorkbook(webPath, path);
        String ext = OfficeSandbox.extensionOf(target);
        CellReference start = ((startRef == null) || startRef.trim().isEmpty())
                ? new CellReference(0, 0)
                : parseCellRef(startRef);
        JsonArray rows = OfficeJson.parseArray(rowsJson, OfficeI18n.get("office.ctx.excelRows"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(target, ext)) {
                StyleCache styleCache = new StyleCache(wb);
                XSSFSheet sheet = resolveOrCreateSheet(wb, sheetName);

                if (OfficeJson.optBoolean(opts, "clearSheet", false)) {
                    clearSheetRows(sheet);
                }
                int written = writeRowsIntoSheet(wb, sheet, start.getRow(), start.getCol(), rows, opts, styleCache);

                if (OfficeJson.optBoolean(opts, "autoSizeColumns", false)) {
                    autoSizeSheetColumns(sheet, start.getCol(), estimateMaxCols(rows, opts));
                }
                if (OfficeJson.optBoolean(opts, "evaluateFormulas", true)) {
                    evaluateAllSafe(wb);
                }

                OfficeSandbox.atomicWrite(target, wb::write);
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("startRef", new CellReference(start.getRow(), start.getCol()).formatAsString());
                out.addProperty("rowsWritten", written);
                return out;
            }
        });
    }

    JsonObject appendRows(String path, String sheetName, String rowsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = resolveWritableNewOrExistingWorkbook(webPath, path);
        String ext = OfficeSandbox.extensionOf(target);
        JsonArray rows = OfficeJson.parseArray(rowsJson, OfficeI18n.get("office.ctx.excelRows"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(target, ext)) {
                StyleCache styleCache = new StyleCache(wb);
                XSSFSheet sheet = resolveOrCreateSheet(wb, sheetName);
                boolean isEmptySheet = sheet.getPhysicalNumberOfRows() == 0;
                int appendStartRow = isEmptySheet ? 0 : (sheet.getLastRowNum() + 1);

                JsonObject effectiveOpts = opts.deepCopy();
                if (!isEmptySheet && !effectiveOpts.has("headers")) {
                    XSSFRow firstRow = sheet.getRow(sheet.getFirstRowNum());
                    if (firstRow != null) {
                        List<String> existingHeaders = readExistingHeadersRaw(firstRow);
                        if (!existingHeaders.isEmpty()) {
                            JsonArray hdrArr = new JsonArray();
                            existingHeaders.forEach(hdrArr::add);
                            effectiveOpts.add("headers", hdrArr);
                            effectiveOpts.addProperty("writeHeaders", false);
                        }
                    }
                } else if (!isEmptySheet && !effectiveOpts.has("writeHeaders")) {
                    effectiveOpts.addProperty("writeHeaders", false);
                }

                int written = writeRowsIntoSheet(wb, sheet, appendStartRow, 0, rows, effectiveOpts, styleCache);
                if (OfficeJson.optBoolean(opts, "evaluateFormulas", true)) {
                    evaluateAllSafe(wb);
                }

                OfficeSandbox.atomicWrite(target, wb::write);
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("startRow", appendStartRow + 1);
                out.addProperty("rowsAppended", written);
                return out;
            }
        });
    }

    JsonObject setStyle(String path, String sheetName, String rangeRef, String styleJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellRangeAddress range = parseRange(rangeRef);
        JsonObject styleObj = OfficeJson.parseObject(styleJson, OfficeI18n.get("office.ctx.excelStyle"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                StyleCache styleCache = new StyleCache(wb);
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                int styledCells = applyStyleToRange(sheet, range, styleObj, styleCache);

                OfficeSandbox.atomicWrite(file, wb::write);
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", range.formatAsString());
                out.addProperty("styledCells", styledCells);
                return out;
            }
        });
    }

    JsonObject mergeCells(String path, String sheetName, String rangeRef) throws IOException {
        return updateMergedRegion(path, sheetName, rangeRef, true);
    }

    JsonObject unmergeCells(String path, String sheetName, String rangeRef) throws IOException {
        return updateMergedRegion(path, sheetName, rangeRef, false);
    }

    private JsonObject updateMergedRegion(String path, String sheetName, String rangeRef, boolean merge)
            throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellRangeAddress range = parseRange(rangeRef);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                if (merge) {
                    sheet.addMergedRegion(range);
                } else {
                    List<Integer> toRemove = new ArrayList<>();
                    for (int i = 0; i < sheet.getNumMergedRegions(); i++) {
                        CellRangeAddress existing = sheet.getMergedRegion(i);
                        if (existing.equals(range) || existing.intersects(range)) {
                            toRemove.add(i);
                        }
                    }
                    for (int i = toRemove.size() - 1; i >= 0; i--) {
                        sheet.removeMergedRegion(toRemove.get(i));
                    }
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", range.formatAsString());
                out.addProperty("mergedRegionCount", sheet.getNumMergedRegions());
                return out;
            }
        });
    }

    JsonObject addSheet(String path, String sheetName) throws IOException {
        if ((sheetName == null) || sheetName.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidSheetName", String.valueOf(sheetName)));
        }
        Path webPath = owner_.webPath();
        Path target = resolveWritableNewOrExistingWorkbook(webPath, path);
        String ext = OfficeSandbox.extensionOf(target);

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(target, ext)) {
                if (wb.getSheet(sheetName) != null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", sheetName));
                }
                validateSheetName(sheetName);
                XSSFSheet created = wb.createSheet(sheetName);
                OfficeSandbox.atomicWrite(target, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("sheetName", created.getSheetName());
                out.addProperty("sheetIndex", wb.getSheetIndex(created));
                out.addProperty("sheetCount", wb.getNumberOfSheets());
                return out;
            }
        });
    }

    JsonObject renameSheet(String path, String oldName, String newName) throws IOException {
        if ((newName == null) || newName.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidSheetName", String.valueOf(newName)));
        }
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, oldName);
                String previous = sheet.getSheetName();
                if (!previous.equals(newName) && (wb.getSheet(newName) != null)) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", newName));
                }
                validateSheetName(newName);
                int idx = wb.getSheetIndex(sheet);
                wb.setSheetName(idx, newName);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("oldName", previous);
                out.addProperty("newName", wb.getSheetName(idx));
                out.addProperty("sheetIndex", idx);
                return out;
            }
        });
    }

    JsonObject deleteSheet(String path, String sheetName) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                if (wb.getNumberOfSheets() <= 1) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.cannotDeleteLastSheet"));
                }
                String removed = sheet.getSheetName();
                wb.removeSheetAt(wb.getSheetIndex(sheet));
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("deletedSheet", removed);
                out.addProperty("sheetCount", wb.getNumberOfSheets());
                return out;
            }
        });
    }

    JsonObject copySheet(String path, String sourceName, String targetName) throws IOException {
        if ((targetName == null) || targetName.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidSheetName", String.valueOf(targetName)));
        }
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet src = resolveSheet(wb, sourceName);
                if (wb.getSheet(targetName) != null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", targetName));
                }
                validateSheetName(targetName);
                int srcIdx = wb.getSheetIndex(src);
                XSSFSheet cloned = wb.cloneSheet(srcIdx, targetName);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sourceName", src.getSheetName());
                out.addProperty("targetName", cloned.getSheetName());
                out.addProperty("sheetIndex", wb.getSheetIndex(cloned));
                out.addProperty("sheetCount", wb.getNumberOfSheets());
                return out;
            }
        });
    }

    JsonObject insertImage(String path, String sheetName, String imagePath, String anchorJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imagePath);
        JsonObject anchorObj = OfficeJson.parseOptionalObject(anchorJson, OfficeI18n.get("office.ctx.excelAnchor"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                addPictureToSheet(wb, sheet, img, anchorObj);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("imagePath", OfficeSandbox.relativeDisplayPath(webPath, img.path()));
                out.addProperty("widthPx", img.widthPx());
                out.addProperty("heightPx", img.heightPx());
                return out;
            }
        });
    }

    JsonObject evaluateFormulas(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFFormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
                int evaluatedCount = 0;
                JsonArray errors = new JsonArray();

                for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                    XSSFSheet sheet = wb.getSheetAt(s);
                    for (Row row : sheet) {
                        for (Cell cell : row) {
                            if (cell.getCellType() == CellType.FORMULA) {
                                evaluatedCount++;
                                try {
                                    CellType resultType = evaluator.evaluateFormulaCell(cell);
                                    if (resultType == CellType.ERROR) {
                                        JsonObject err = new JsonObject();
                                        err.addProperty("sheet", sheet.getSheetName());
                                        err.addProperty("ref", new CellAddress(cell).formatAsString());
                                        err.addProperty("error",
                                                FormulaError.forInt(cell.getErrorCellValue()).getString());
                                        errors.add(err);
                                    }
                                } catch (RuntimeException ex) {
                                    JsonObject err = new JsonObject();
                                    err.addProperty("sheet", sheet.getSheetName());
                                    err.addProperty("ref", new CellAddress(cell).formatAsString());
                                    err.addProperty("error",
                                            (ex.getMessage() != null) ? ex.getMessage() : ex.getClass().getSimpleName());
                                    errors.add(err);
                                }
                            }
                        }
                    }
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("evaluatedCount", evaluatedCount);
                out.addProperty("errorCount", errors.size());
                out.add("errors", errors);
                return out;
            }
        });
    }

    JsonObject apply(String path, String operationsJson, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path source = hasOutput
                ? resolveWritableExistingWorkbook(webPath, path)
                : resolveWritableNewOrExistingWorkbook(webPath, path);
        Path destination = hasOutput
                ? resolveWritableNewOrOverwriteWorkbook(webPath, outputPath)
                : source;
        String targetExt = OfficeSandbox.extensionOf(destination);

        JsonArray ops = OfficeJson.parseArray(operationsJson, OfficeI18n.get("office.ctx.excelOperations"));
        if (ops.size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.excel.tooManyOperations", ops.size(), MAX_OPERATIONS));
        }

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(source, targetExt)) {
                StyleCache styleCache = new StyleCache(wb);
                int applied = 0;

                for (int i = 0; i < ops.size(); i++) {
                    JsonElement el = ops.get(i);
                    if ((el == null) || !el.isJsonObject()) {
                        throw new IllegalArgumentException(
                                OfficeI18n.get("office.json.mustBeObject", "operations[" + i + "]"));
                    }
                    executeBatchOperation(wb, styleCache, el.getAsJsonObject(), webPath);
                    applied++;
                }

                evaluateAllSafe(wb);
                OfficeSandbox.atomicWrite(destination, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("operationsApplied", applied);
                out.addProperty("sheetCount", wb.getNumberOfSheets());
                out.add("sheets", sheetSummaryArray(wb));
                return out;
            }
        });
    }

    JsonObject toCsv(String path, String sheetName, String csvPath, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path excelFile = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        Path csvTarget = OfficeSandbox.resolveWriteFile(webPath, csvPath, "csv", "txt");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        String password = OfficeJson.optString(opts, "password");
        String delimiterStr = OfficeJson.optString(opts, "delimiter", ",");
        if (delimiterStr.isEmpty()) {
            delimiterStr = ",";
        }
        char delimiter = delimiterStr.charAt(0);
        Charset charset = resolveCharset(OfficeJson.optString(opts, "charset", "UTF-8"));
        boolean bom = OfficeJson.optBoolean(opts, "bom", false);
        boolean eval = OfficeJson.optBoolean(opts, "evaluateFormulas", true);
        boolean sanitizeFormulas = OfficeJson.optBoolean(opts, "sanitizeFormulas", false);

        return OfficeClassLoader.runIO(() -> {
            try (Workbook wb = openReadWorkbook(excelFile, password)) {
                Sheet sheet = resolveReadSheet(wb, sheetName);
                DataFormatter formatter = new DataFormatter(Locale.ROOT);
                FormulaEvaluator evaluator = eval ? wb.getCreationHelper().createFormulaEvaluator() : null;

                int firstRow = sheet.getFirstRowNum();
                int lastRow = sheet.getLastRowNum();
                int maxCol = -1;
                if (sheet.getPhysicalNumberOfRows() > 0) {
                    for (int r = firstRow; r <= lastRow; r++) {
                        Row row = sheet.getRow(r);
                        if ((row != null) && (row.getLastCellNum() > 0)) {
                            maxCol = Math.max(maxCol, row.getLastCellNum() - 1);
                        }
                    }
                }

                int[] writtenRows = { 0 };
                final int finalMaxCol = maxCol;
                int colCount = Math.max(0, finalMaxCol + 1);
                String srcSheetName = sheet.getSheetName();

                OfficeSandbox.atomicWrite(csvTarget, out -> {
                    if (bom && StandardCharsets.UTF_8.equals(charset)) {
                        out.write(0xEF);
                        out.write(0xBB);
                        out.write(0xBF);
                    }
                    try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, charset))) {
                        if (bom && !StandardCharsets.UTF_8.equals(charset)) {
                            writer.write('\uFEFF');
                        }
                        if (sheet.getPhysicalNumberOfRows() > 0) {
                            for (int r = firstRow; r <= lastRow; r++) {
                                Row row = sheet.getRow(r);
                                for (int c = 0; c <= finalMaxCol; c++) {
                                    if (c > 0) {
                                        writer.write(delimiter);
                                    }
                                    Cell cell = (row != null) ? row.getCell(c) : null;
                                    String val = (cell != null) ? formatCellText(cell, formatter, evaluator) : "";
                                    if (sanitizeFormulas && isCsvFormulaTrigger(val)) {
                                        val = "'" + val;
                                    }
                                    writer.write(escapeCsvField(val, delimiter));
                                }
                                writer.write("\r\n");
                                writtenRows[0]++;
                            }
                        }
                        writer.flush();
                    }
                });

                JsonObject res = OfficeJson.ok();
                res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, csvTarget));
                res.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, excelFile));
                res.addProperty("sheetName", srcSheetName);
                res.addProperty("rowCount", writtenRows[0]);
                res.addProperty("colCount", colCount);
                res.addProperty("charset", charset.name());
                return res;
            }
        });
    }

    private static boolean isCsvFormulaTrigger(String val) {
        if ((val == null) || val.isEmpty()) {
            return false;
        }
        char first = val.charAt(0);
        return (first == '=') || (first == '+') || (first == '-') || (first == '@')
                || (first == '\t') || (first == '\r');
    }

    JsonObject fromCsv(String csvPath, String xlsxPath, String sheetName, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path csvFile = OfficeSandbox.resolveReadFile(webPath, csvPath, "csv", "txt");
        Path xlsxTarget = resolveWritableNewOrExistingWorkbook(webPath, xlsxPath);
        String ext = OfficeSandbox.extensionOf(xlsxTarget);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        String delimiterStr = OfficeJson.optString(opts, "delimiter", ",");
        if (delimiterStr.isEmpty()) {
            delimiterStr = ",";
        }
        char delimiter = delimiterStr.charAt(0);
        Charset charset = resolveCharset(OfficeJson.optString(opts, "charset", "UTF-8"));
        boolean parseNumbers = OfficeJson.optBoolean(opts, "parseNumbers", false);
        boolean clearSheet = OfficeJson.optBoolean(opts, "clearSheet", true);
        boolean autoSize = OfficeJson.optBoolean(opts, "autoSizeColumns", false);

        List<List<String>> parsedRows = parseCsvFile(csvFile, charset, delimiter);

        return OfficeClassLoader.runIO(() -> {
            try (XSSFWorkbook wb = openOrCreateWorkbook(xlsxTarget, ext)) {
                String targetSheetName = ((sheetName == null) || sheetName.trim().isEmpty())
                        ? ((wb.getNumberOfSheets() > 0) ? wb.getSheetAt(0).getSheetName() : "Sheet1")
                        : sheetName;
                XSSFSheet sheet = resolveOrCreateSheet(wb, targetSheetName);
                if (clearSheet) {
                    clearSheetRows(sheet);
                }
                int maxCols = 0;
                for (int r = 0; r < parsedRows.size(); r++) {
                    List<String> fields = parsedRows.get(r);
                    maxCols = Math.max(maxCols, fields.size());
                    XSSFRow row = getOrCreateRow(sheet, r);
                    for (int c = 0; c < fields.size(); c++) {
                        XSSFCell cell = getOrCreateCell(row, c);
                        setCsvCellValue(cell, fields.get(c), parseNumbers);
                    }
                }
                if (autoSize && (maxCols > 0)) {
                    autoSizeSheetColumns(sheet, 0, maxCols);
                }
                OfficeSandbox.atomicWrite(xlsxTarget, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, xlsxTarget));
                out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, csvFile));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("rowCount", parsedRows.size());
                out.addProperty("colCount", maxCols);
                return out;
            }
        });
    }

    JsonObject find(String path, String sheetName, String query, String optionsJson) throws IOException {
        if ((query == null) || query.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "query"));
        }
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        String password = OfficeJson.optString(opts, "password");
        boolean regex = OfficeJson.optBoolean(opts, "regex", false);
        boolean matchCase = OfficeJson.optBoolean(opts, "matchCase", OfficeJson.optBoolean(opts, "caseSensitive", false));
        boolean wholeCell = OfficeJson.optBoolean(opts, "wholeCell", OfficeJson.optBoolean(opts, "exact", false));
        boolean searchFormulas = OfficeJson.optBoolean(opts, "searchFormulas", false);
        int limit = Math.clamp(OfficeJson.optInt(opts, "limit", 500), 1, 5000);
        Pattern pattern = regex ? Pattern.compile(query, matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)) : null;

        return OfficeClassLoader.runIO(() -> {
            try (Workbook wb = openReadWorkbook(file, password)) {
                DataFormatter formatter = new DataFormatter(Locale.ROOT);
                FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
                List<Sheet> sheetsToSearch = new ArrayList<>();
                if ((sheetName == null) || sheetName.trim().isEmpty()) {
                    for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                        sheetsToSearch.add(wb.getSheetAt(s));
                    }
                } else {
                    sheetsToSearch.add(resolveReadSheet(wb, sheetName));
                }

                JsonArray matches = new JsonArray();
                boolean truncated = false;
                outer:
                for (Sheet sheet : sheetsToSearch) {
                    if (sheet.getPhysicalNumberOfRows() == 0) {
                        continue;
                    }
                    for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
                        Row row = sheet.getRow(r);
                        if (row == null) {
                            continue;
                        }
                        short firstCol = row.getFirstCellNum();
                        short lastCol = row.getLastCellNum();
                        if ((firstCol < 0) || (lastCol <= 0)) {
                            continue;
                        }
                        for (int c = firstCol; c < lastCol; c++) {
                            Cell cell = row.getCell(c);
                            if ((cell == null) || (cell.getCellType() == CellType.BLANK)) {
                                continue;
                            }
                            String formatted = formatCellText(cell, formatter, evaluator);
                            String rawStr = (cell.getCellType() == CellType.STRING) ? cell.getStringCellValue() : formatted;
                            String formula = (searchFormulas && (cell.getCellType() == CellType.FORMULA))
                                    ? ("=" + cell.getCellFormula()) : null;
                            boolean hit = matchesQuery(formatted, pattern, query, matchCase, wholeCell)
                                    || (!rawStr.equals(formatted) && matchesQuery(rawStr, pattern, query, matchCase, wholeCell))
                                    || ((formula != null) && matchesQuery(formula, pattern, query, matchCase, wholeCell));
                            if (hit) {
                                JsonObject m = buildCellInfoObject(cell, formatter, evaluator);
                                m.addProperty("sheet", sheet.getSheetName());
                                matches.add(m);
                                if (matches.size() >= limit) {
                                    truncated = true;
                                    break outer;
                                }
                            }
                        }
                    }
                }

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("matchCount", matches.size());
                out.addProperty("truncated", truncated);
                out.add("matches", matches);
                return out;
            }
        });
    }

    JsonObject replace(String path, String sheetName, String replacementsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        JsonElement repEl = OfficeJson.parse(replacementsJson, OfficeI18n.get("office.ctx.excelReplacements"));
        if (!repEl.isJsonObject() && !repEl.isJsonArray()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", OfficeI18n.get("office.ctx.excelReplacements")));
        }
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                int replaced = applyReplacementsToWorkbook(wb, sheetName, repEl, opts);
                if (OfficeJson.optBoolean(opts, "evaluateFormulas", true)) {
                    evaluateAllSafe(wb);
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("replacementCount", replaced);
                return out;
            }
        });
    }

    JsonObject insertRows(String path, String sheetName, int startRow, int count) throws IOException {
        if (startRow < 1) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(startRow)));
        }
        int safeCount = Math.clamp(count, 1, 10_000);
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                insertRowsIntoSheet(sheet, startRow - 1, safeCount);
                evaluateAllSafe(wb);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("startRow", startRow);
                out.addProperty("insertedCount", safeCount);
                return out;
            }
        });
    }

    JsonObject deleteRows(String path, String sheetName, int startRow, int count) throws IOException {
        if (startRow < 1) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(startRow)));
        }
        int safeCount = Math.clamp(count, 1, 10_000);
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                deleteRowsFromSheet(sheet, startRow - 1, safeCount);
                evaluateAllSafe(wb);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("startRow", startRow);
                out.addProperty("deletedCount", safeCount);
                return out;
            }
        });
    }

    JsonObject setColumnWidth(String path, String sheetName, String columnsSpec, double widthChars) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        List<Integer> cols = parseColumnListSpec(columnsSpec);
        int poiWidth = (int) Math.min(255 * 256, Math.max(0, Math.round(widthChars * 256)));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                for (int c : cols) {
                    sheet.setColumnWidth(c, poiWidth);
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("columnsUpdated", cols.size());
                out.addProperty("width", widthChars);
                return out;
            }
        });
    }

    JsonObject autoSizeColumns(String path, String sheetName, String columnsSpec) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        List<Integer> cols = ((columnsSpec != null) && !columnsSpec.trim().isEmpty())
                ? parseColumnListSpec(columnsSpec)
                : null;

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                int count;
                if (cols != null) {
                    for (int c : cols) {
                        autoSizeColumnSafe(sheet, c);
                    }
                    count = cols.size();
                } else {
                    count = autoSizeAllColumnsCount(sheet);
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("columnsSized", count);
                return out;
            }
        });
    }

    JsonObject setRowHeight(String path, String sheetName, int rowNum, double heightPoints) throws IOException {
        if (rowNum < 1) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(rowNum)));
        }
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                float h = (float) Math.clamp(heightPoints, 0.0, 409.0);
                getOrCreateRow(sheet, rowNum - 1).setHeightInPoints(h);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("row", rowNum);
                out.addProperty("height", h);
                return out;
            }
        });
    }

    JsonObject freezePane(String path, String sheetName, int cols, int rows) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        int safeCols = Math.max(0, cols);
        int safeRows = Math.max(0, rows);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                sheet.createFreezePane(safeCols, safeRows);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("cols", safeCols);
                out.addProperty("rows", safeRows);
                return out;
            }
        });
    }

    JsonObject autoFilter(String path, String sheetName, String rangeRef) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        boolean clear = (rangeRef == null) || rangeRef.trim().isEmpty();
        CellRangeAddress range = clear ? null : parseRange(rangeRef);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                if (clear) {
                    if (sheet.getCTWorksheet().isSetAutoFilter()) {
                        sheet.getCTWorksheet().unsetAutoFilter();
                    }
                } else {
                    sheet.setAutoFilter(range);
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", (range != null) ? range.formatAsString() : "");
                out.addProperty("cleared", clear);
                return out;
            }
        });
    }

    JsonObject setSheetVisibility(String path, String sheetName, String visibility) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        SheetVisibility vis = parseSheetVisibility(visibility);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                wb.setSheetVisibility(wb.getSheetIndex(sheet), vis);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("visibility", vis.name().toLowerCase(Locale.ROOT));
                return out;
            }
        });
    }

    JsonObject setHyperlink(String path, String sheetName, String cellRef, String target, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellReference ref = parseCellRef(cellRef);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String label = OfficeJson.optString(opts, "label");
        String explicitType = OfficeJson.optString(opts, "type");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                applyHyperlinkToCell(wb, cell, target, label, explicitType);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("ref", new CellReference(ref.getRow(), ref.getCol()).formatAsString());
                out.add("hyperlink", hyperlinkToJson(cell.getHyperlink()));
                return out;
            }
        });
    }

    JsonObject setValidation(String path, String sheetName, String rangeRef, String validationJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellRangeAddress range = parseRange(rangeRef);
        JsonObject spec = OfficeJson.parseObject(validationJson, OfficeI18n.get("office.ctx.excelValidation"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                applyDataValidation(sheet, range, spec);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", range.formatAsString());
                out.addProperty("validationCount", sheet.getDataValidations().size());
                return out;
            }
        });
    }

    JsonObject addConditionalFormat(String path, String sheetName, String rangeRef, String ruleJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellRangeAddress range = parseRange(rangeRef);
        JsonObject spec = OfficeJson.parseObject(ruleJson, OfficeI18n.get("office.ctx.excelCondFormat"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                applyConditionalFormatting(wb, sheet, range, spec);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", range.formatAsString());
                out.addProperty("conditionalFormattingCount", sheet.getSheetConditionalFormatting().getNumConditionalFormattings());
                return out;
            }
        });
    }

    JsonObject addChart(String path, String sheetName, String chartJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        JsonObject spec = OfficeJson.parseObject(chartJson, OfficeI18n.get("office.ctx.excelChart"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                String chartTitle = applyChartToSheet(wb, sheet, spec);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("chartCount", sheet.createDrawingPatriarch().getCharts().size());
                out.addProperty("title", nonNull(chartTitle));
                return out;
            }
        });
    }

    JsonObject listNames(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");

        return OfficeClassLoader.runIO(() -> {
            try (Workbook wb = openReadWorkbook(file, null)) {
                JsonArray names = new JsonArray();
                for (Name n : wb.getAllNames()) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("name", nonNull(n.getNameName()));
                    obj.addProperty("formula", nonNull(n.getRefersToFormula()));
                    int idx = n.getSheetIndex();
                    obj.addProperty("sheetIndex", idx);
                    obj.addProperty("sheetName", (idx >= 0 && idx < wb.getNumberOfSheets()) ? wb.getSheetName(idx) : "");
                    obj.addProperty("comment", nonNull(n.getComment()));
                    names.add(obj);
                }
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("nameCount", names.size());
                out.add("names", names);
                return out;
            }
        });
    }

    JsonObject setName(String path, String name, String formula, String scopeSheet) throws IOException {
        if ((name == null) || name.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "name"));
        }
        if ((formula == null) || formula.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "formula"));
        }
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                applyDefinedName(wb, name.trim(), formula.trim(), scopeSheet);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("name", name.trim());
                out.addProperty("formula", formula.trim());
                out.addProperty("nameCount", wb.getAllNames().size());
                return out;
            }
        });
    }

    JsonObject deleteName(String path, String name) throws IOException {
        if ((name == null) || name.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "name"));
        }
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                int removed = removeDefinedName(wb, name.trim());
                if (removed == 0) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.nameNotFound", name.trim()));
                }
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("deletedName", name.trim());
                out.addProperty("removedCount", removed);
                out.addProperty("nameCount", wb.getAllNames().size());
                return out;
            }
        });
    }

    JsonObject setPageSetup(String path, String sheetName, String setupJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        JsonObject spec = OfficeJson.parseObject(setupJson, OfficeI18n.get("office.ctx.excelPageSetup"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                applyPageSetup(sheet, spec);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("landscape", sheet.getPrintSetup().getLandscape());
                out.addProperty("paperSize", sheet.getPrintSetup().getPaperSizeEnum().name());
                return out;
            }
        });
    }

    JsonObject protectSheet(String path, String sheetName, String password) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        String effectivePassword = ((password == null) || password.isEmpty()) ? null : password;

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                sheet.protectSheet(effectivePassword);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("protected", sheet.getProtect());
                return out;
            }
        });
    }

    JsonObject sortRange(String path, String sheetName, String rangeRef, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = resolveWritableExistingWorkbook(webPath, path);
        CellRangeAddress range = parseRange(rangeRef);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                XSSFSheet sheet = resolveSheet(wb, sheetName);
                int sortedRows = applySortRange(wb, sheet, range, opts);
                evaluateAllSafe(wb);
                OfficeSandbox.atomicWrite(file, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sheetName", sheet.getSheetName());
                out.addProperty("range", range.formatAsString());
                out.addProperty("sortedRows", sortedRows);
                return out;
            }
        });
    }

    JsonObject extractImages(String path, String outputDir, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        return OfficeClassLoader.runIO(() -> extractImages(webPath, file, outputDir, password));
    }

    JsonObject extractImages(Path webPath, Path file, String outputDir, String password) throws IOException {
        Path outDir = OfficeSandbox.resolveOutputDirectory(webPath, outputDir);
        try (Workbook wb = openReadWorkbook(file, password)) {
            List<? extends PictureData> pictures = wb.getAllPictures();
            JsonArray saved = new JsonArray();
            int index = 1;
            for (PictureData pic : pictures) {
                if ((pic == null) || (pic.getData() == null)) {
                    continue;
                }
                saved.add(Office.saveExtractedImage(
                        webPath, outDir, index++, pic.suggestFileExtension(), pic.getMimeType(), pic.getData()));
            }
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("outputDir", OfficeSandbox.relativeDisplayPath(webPath, outDir));
            out.addProperty("imageCount", saved.size());
            out.add("images", saved);
            return out;
        }
    }

    // ---- Internal Helpers shared with TemplateEngine ----

    static CellReference parseCellRef(String ref) {
        if ((ref == null) || ref.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(ref)));
        }
        try {
            CellReference cellRef = new CellReference(ref.trim());
            if ((cellRef.getRow() < 0) || (cellRef.getCol() < 0)
                    || (cellRef.getRow() >= SpreadsheetVersion.EXCEL2007.getMaxRows())
                    || (cellRef.getCol() >= SpreadsheetVersion.EXCEL2007.getMaxColumns())) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", ref));
            }
            return cellRef;
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", ref), ex);
        }
    }

    static CellRangeAddress parseRange(String rangeRef) {
        if ((rangeRef == null) || rangeRef.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRange", String.valueOf(rangeRef)));
        }
        try {
            CellRangeAddress addr = CellRangeAddress.valueOf(rangeRef.trim());
            if ((addr.getFirstRow() < 0) || (addr.getFirstColumn() < 0)
                    || (addr.getLastRow() >= SpreadsheetVersion.EXCEL2007.getMaxRows())
                    || (addr.getLastColumn() >= SpreadsheetVersion.EXCEL2007.getMaxColumns())) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRange", rangeRef));
            }
            return addr;
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRange", rangeRef), ex);
        }
    }

    static Sheet resolveReadSheet(Workbook wb, String sheetName) {
        int count = wb.getNumberOfSheets();
        if (count == 0) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetNotFound", String.valueOf(sheetName)));
        }
        if ((sheetName == null) || sheetName.trim().isEmpty()) {
            return wb.getSheetAt(0);
        }
        Sheet byName = wb.getSheet(sheetName);
        if (byName != null) {
            return byName;
        }
        String trimmed = sheetName.trim();
        try {
            int idx = Integer.parseInt(trimmed);
            if ((idx >= 0) && (idx < count)) {
                return wb.getSheetAt(idx);
            }
        } catch (NumberFormatException ignored) {
            // Fall through to sheet-not-found error.
        }
        throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetNotFound", sheetName));
    }

    static XSSFSheet resolveSheet(XSSFWorkbook wb, String sheetName) {
        return (XSSFSheet) resolveReadSheet(wb, sheetName);
    }

    static XSSFSheet resolveOrCreateSheet(XSSFWorkbook wb, String sheetName) {
        if ((sheetName == null) || sheetName.trim().isEmpty()) {
            return (wb.getNumberOfSheets() > 0) ? wb.getSheetAt(0) : wb.createSheet("Sheet1");
        }
        XSSFSheet existing = wb.getSheet(sheetName);
        if (existing != null) {
            return existing;
        }
        validateSheetName(sheetName);
        return wb.createSheet(sheetName);
    }

    static void validateSheetName(String name) {
        try {
            WorkbookUtil.validateSheetName(name);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidSheetName", name), ex);
        }
    }

    static void evaluateAllSafe(Workbook wb) {
        try {
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
        } catch (RuntimeException ignored) {
            // Individual formula errors should not abort saving the workbook.
        }
    }

    static JsonElement readCellValueJson(Cell cell, FormulaEvaluator evaluator) {
        if (cell == null) {
            return JsonNull.INSTANCE;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            if (evaluator != null) {
                try {
                    CellValue cv = evaluator.evaluate(cell);
                    if (cv != null) {
                        return switch (cv.getCellType()) {
                            case NUMERIC -> numericOrDateJson(cell, cv.getNumberValue());
                            case STRING -> new JsonPrimitive(cv.getStringValue());
                            case BOOLEAN -> new JsonPrimitive(cv.getBooleanValue());
                            case ERROR -> new JsonPrimitive(FormulaError.forInt(cv.getErrorValue()).getString());
                            case BLANK -> JsonNull.INSTANCE;
                            default -> JsonNull.INSTANCE;
                        };
                    }
                } catch (RuntimeException ignored) {
                    // Fallback to cached formula result below.
                }
            }
            CellType cached = cell.getCachedFormulaResultType();
            return switch (cached) {
                case NUMERIC -> numericOrDateJson(cell, cell.getNumericCellValue());
                case STRING -> new JsonPrimitive(cell.getStringCellValue());
                case BOOLEAN -> new JsonPrimitive(cell.getBooleanCellValue());
                case ERROR -> new JsonPrimitive(FormulaError.forInt(cell.getErrorCellValue()).getString());
                default -> JsonNull.INSTANCE;
            };
        }
        return switch (type) {
            case NUMERIC -> numericOrDateJson(cell, cell.getNumericCellValue());
            case STRING -> new JsonPrimitive(cell.getStringCellValue());
            case BOOLEAN -> new JsonPrimitive(cell.getBooleanCellValue());
            case ERROR -> new JsonPrimitive(FormulaError.forInt(cell.getErrorCellValue()).getString());
            case BLANK -> JsonNull.INSTANCE;
            default -> JsonNull.INSTANCE;
        };
    }

    private static JsonElement numericOrDateJson(Cell cell, double num) {
        if (DateUtil.isCellDateFormatted(cell)) {
            LocalDateTime dt = cell.getLocalDateTimeCellValue();
            if (dt != null) {
                String text = (dt.toLocalTime().toSecondOfDay() == 0)
                        ? dt.format(DATE_ONLY_FMT)
                        : dt.format(DATE_TIME_FMT);
                return new JsonPrimitive(text);
            }
        }
        if (Double.isFinite(num) && (num == Math.rint(num)) && (Math.abs(num) <= EXACT_JS_INT_LIMIT)) {
            return new JsonPrimitive(Long.valueOf((long) num));
        }
        return new JsonPrimitive(Double.valueOf(num));
    }

    static String formatCellText(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.FORMULA) {
            if (evaluator != null) {
                try {
                    return formatter.formatCellValue(cell, evaluator);
                } catch (RuntimeException ignored) {
                    // Fallback to cached value if formula evaluation fails.
                }
            }
            CellType cached = cell.getCachedFormulaResultType();
            return switch (cached) {
                case STRING -> cell.getStringCellValue();
                case NUMERIC -> formatter.formatRawCellContents(
                        cell.getNumericCellValue(),
                        cell.getCellStyle().getDataFormat(),
                        cell.getCellStyle().getDataFormatString());
                case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                case ERROR -> FormulaError.forInt(cell.getErrorCellValue()).getString();
                default -> "";
            };
        }
        return formatter.formatCellValue(cell);
    }

    static XSSFWorkbook openOrCreateWorkbook(Path target) throws IOException {
        return openOrCreateWorkbook(target, OfficeSandbox.extensionOf(target));
    }

    static XSSFWorkbook openOrCreateWorkbook(Path target, String ext) throws IOException {
        if (Files.exists(target)) {
            try (InputStream in = Files.newInputStream(target)) {
                XSSFWorkbook wb = new XSSFWorkbook(in);
                if ("xlsm".equalsIgnoreCase(ext) && (wb.getWorkbookType() != XSSFWorkbookType.XLSM)) {
                    wb.setWorkbookType(XSSFWorkbookType.XLSM);
                }
                return wb;
            }
        }
        return createEmptyWorkbook(ext);
    }

    private static XSSFWorkbook createEmptyWorkbook(String ext) {
        return "xlsm".equalsIgnoreCase(ext)
                ? new XSSFWorkbook(XSSFWorkbookType.XLSM)
                : new XSSFWorkbook();
    }

    private static Workbook openReadWorkbook(Path file, String password) throws IOException {
        String ext = OfficeSandbox.extensionOf(file);
        if ("xls".equals(ext)) {
            try (InputStream in = Files.newInputStream(file)) {
                if ((password != null) && !password.isEmpty()) {
                    return WorkbookFactory.create(in, password);
                }
                return WorkbookFactory.create(in);
            } catch (EncryptedDocumentException ex) {
                if ((password == null) || password.isEmpty()) {
                    throw new IOException(
                            OfficeI18n.get("office.crypto.passwordRequired", file.getFileName().toString()), ex);
                }
                throw new IOException(OfficeI18n.get("office.crypto.invalidPassword"), ex);
            }
        }
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password)) {
            return new XSSFWorkbook(in);
        }
    }

    private static Path resolveWritableNewOrOverwriteWorkbook(Path webPath, String path) throws IOException {
        rejectXlsWrite(path);
        return OfficeSandbox.resolveWriteFile(webPath, path, "xlsx", "xlsm");
    }

    private static Path resolveWritableNewOrExistingWorkbook(Path webPath, String path) throws IOException {
        rejectXlsWrite(path);
        return OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "xlsx", "xlsm");
    }

    private static Path resolveWritableExistingWorkbook(Path webPath, String path) throws IOException {
        rejectXlsWrite(path);
        return OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm");
    }

    private static void rejectXlsWrite(String path) {
        if ((path != null) && path.trim().toLowerCase(Locale.ROOT).endsWith(".xls")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.xlsReadOnly"));
        }
    }

    private static XSSFRow getOrCreateRow(XSSFSheet sheet, int rowIdx) {
        XSSFRow row = sheet.getRow(rowIdx);
        return (row != null) ? row : sheet.createRow(rowIdx);
    }

    private static XSSFCell getOrCreateCell(XSSFRow row, int colIdx) {
        XSSFCell cell = row.getCell(colIdx);
        return (cell != null) ? cell : row.createCell(colIdx);
    }

    private static void buildSheetFromSpec(
            XSSFWorkbook wb, StyleCache styleCache, JsonObject spec, Path webPath, int index) throws IOException {
        String name = OfficeJson.optString(spec, "name");
        if ((name == null) || name.trim().isEmpty()) {
            name = "Sheet" + (index + 1);
        }
        validateSheetName(name);
        XSSFSheet sheet = wb.createSheet(name);

        int currentRow = 0;
        List<String> headers = OfficeJson.optStringList(spec, "headers");
        JsonObject headerStyle = OfficeJson.optObject(spec, "headerStyle");
        if (headers != null) {
            XSSFRow hdrRow = getOrCreateRow(sheet, currentRow);
            for (int c = 0; c < headers.size(); c++) {
                XSSFCell cell = getOrCreateCell(hdrRow, c);
                cell.setCellValue(headers.get(c));
                if (headerStyle != null) {
                    cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), headerStyle));
                }
            }
            currentRow++;
        }

        JsonArray rows = OfficeJson.optArray(spec, "rows");
        if (rows != null) {
            JsonObject rowOpts = new JsonObject();
            if (headers != null) {
                JsonArray hdrArr = new JsonArray();
                headers.forEach(hdrArr::add);
                rowOpts.add("headers", hdrArr);
                rowOpts.addProperty("writeHeaders", false);
            }
            JsonObject bodyStyle = OfficeJson.optObject(spec, "style");
            if (bodyStyle != null) {
                rowOpts.add("style", bodyStyle);
            }
            if (headerStyle != null) {
                rowOpts.add("headerStyle", headerStyle);
            }
            writeRowsIntoSheet(wb, sheet, currentRow, 0, rows, rowOpts, styleCache);
        }

        JsonArray cells = OfficeJson.optArray(spec, "cells");
        if (cells != null) {
            for (int i = 0; i < cells.size(); i++) {
                JsonElement el = cells.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "cells[" + i + "]"));
                }
                JsonObject cObj = el.getAsJsonObject();
                CellReference ref = parseCellRef(OfficeJson.requireString(cObj, "ref"));
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                applyCellPayload(wb, sheet, cell, cObj, styleCache);
            }
        }

        List<String> merges = OfficeJson.optStringList(spec, "merges");
        if (merges != null) {
            for (String rangeStr : merges) {
                sheet.addMergedRegion(parseRange(rangeStr));
            }
        }

        JsonObject colWidths = OfficeJson.optObject(spec, "columnWidths");
        if (colWidths != null) {
            for (Map.Entry<String, JsonElement> entry : colWidths.entrySet()) {
                int colIdx = parseColumnIdentifier(entry.getKey());
                double widthChars = entry.getValue().getAsDouble();
                sheet.setColumnWidth(colIdx, (int) Math.min(255 * 256, Math.round(widthChars * 256)));
            }
        }

        JsonObject rowHeights = OfficeJson.optObject(spec, "rowHeights");
        if (rowHeights != null) {
            for (Map.Entry<String, JsonElement> entry : rowHeights.entrySet()) {
                int rowNum = Integer.parseInt(entry.getKey().trim());
                if (rowNum < 1) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.excel.invalidRef", entry.getKey()));
                }
                XSSFRow row = getOrCreateRow(sheet, rowNum - 1);
                row.setHeightInPoints((float) entry.getValue().getAsDouble());
            }
        }

        JsonObject freeze = OfficeJson.optObject(spec, "freezePane");
        if (freeze != null) {
            int cols = Math.max(0, OfficeJson.optInt(freeze, "cols", OfficeJson.optInt(freeze, "colSplit", 0)));
            int rws = Math.max(0, OfficeJson.optInt(freeze, "rows", OfficeJson.optInt(freeze, "rowSplit", 0)));
            sheet.createFreezePane(cols, rws);
        }

        String autoFilter = OfficeJson.optString(spec, "autoFilter");
        if ((autoFilter != null) && !autoFilter.trim().isEmpty()) {
            sheet.setAutoFilter(parseRange(autoFilter));
        }

        JsonArray images = OfficeJson.optArray(spec, "images");
        if (images != null) {
            for (int i = 0; i < images.size(); i++) {
                JsonElement el = images.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "images[" + i + "]"));
                }
                JsonObject imgObj = el.getAsJsonObject();
                String imgPath = OfficeJson.requireString(imgObj, "path");
                OfficeSandbox.ImageData imgData = OfficeSandbox.resolveImageFile(webPath, imgPath);
                addPictureToSheet(wb, sheet, imgData, imgObj);
            }
        }

        if (OfficeJson.optBoolean(spec, "autoSizeColumns", false)) {
            autoSizeAllColumns(sheet);
        }

        String visibility = OfficeJson.optString(spec, "visibility");
        if ((visibility != null) && !visibility.trim().isEmpty()) {
            wb.setSheetVisibility(wb.getSheetIndex(sheet), parseSheetVisibility(visibility));
        }

        JsonArray hyperlinks = OfficeJson.optArray(spec, "hyperlinks");
        if (hyperlinks != null) {
            for (int i = 0; i < hyperlinks.size(); i++) {
                JsonElement el = hyperlinks.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "hyperlinks[" + i + "]"));
                }
                JsonObject hObj = el.getAsJsonObject();
                CellReference ref = parseCellRef(OfficeJson.requireString(hObj, "ref"));
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                String target = OfficeJson.optString(hObj, "target", OfficeJson.optString(hObj, "url"));
                applyHyperlinkToCell(wb, cell, target, OfficeJson.optString(hObj, "label"), OfficeJson.optString(hObj, "type"));
            }
        }

        JsonArray validations = OfficeJson.optArray(spec, "validations");
        if (validations != null) {
            for (int i = 0; i < validations.size(); i++) {
                JsonElement el = validations.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "validations[" + i + "]"));
                }
                JsonObject vObj = el.getAsJsonObject();
                applyDataValidation(sheet, parseRange(OfficeJson.requireString(vObj, "range")), vObj);
            }
        }

        JsonArray condFormats = OfficeJson.optArray(spec, "conditionalFormats");
        if (condFormats != null) {
            for (int i = 0; i < condFormats.size(); i++) {
                JsonElement el = condFormats.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "conditionalFormats[" + i + "]"));
                }
                JsonObject cObj = el.getAsJsonObject();
                applyConditionalFormatting(wb, sheet, parseRange(OfficeJson.requireString(cObj, "range")), cObj);
            }
        }

        JsonArray charts = OfficeJson.optArray(spec, "charts");
        if (charts != null) {
            for (int i = 0; i < charts.size(); i++) {
                JsonElement el = charts.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "charts[" + i + "]"));
                }
                applyChartToSheet(wb, sheet, el.getAsJsonObject());
            }
        }

        JsonObject pageSetup = OfficeJson.optObject(spec, "pageSetup");
        if (pageSetup != null) {
            applyPageSetup(sheet, pageSetup);
        }

        String protectPw = OfficeJson.optString(spec, "protectPassword");
        if ((protectPw != null) && !protectPw.isEmpty()) {
            sheet.protectSheet(protectPw);
        }
    }

    private static int writeRowsIntoSheet(
            XSSFWorkbook wb,
            XSSFSheet sheet,
            int startRow,
            int startCol,
            JsonArray rows,
            JsonObject opts,
            StyleCache styleCache) {
        if (rows.isEmpty()) {
            return 0;
        }
        JsonObject cellStyleSpec = OfficeJson.optObject(opts, "style");
        JsonObject headerStyleSpec = OfficeJson.optObject(opts, "headerStyle");
        boolean writeHeaders = OfficeJson.optBoolean(opts, "writeHeaders", true);
        List<String> explicitHeaders = OfficeJson.optStringList(opts, "headers");

        boolean objectRows = false;
        for (JsonElement el : rows) {
            if ((el != null) && el.isJsonObject()) {
                objectRows = true;
                break;
            }
        }

        int rowOffset = 0;
        if (objectRows) {
            List<String> keys = (explicitHeaders != null)
                    ? explicitHeaders
                    : collectObjectKeys(rows);
            if (writeHeaders && !keys.isEmpty()) {
                XSSFRow hdrRow = getOrCreateRow(sheet, startRow + rowOffset);
                for (int c = 0; c < keys.size(); c++) {
                    XSSFCell cell = getOrCreateCell(hdrRow, startCol + c);
                    cell.setCellValue(keys.get(c));
                    if (headerStyleSpec != null) {
                        cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), headerStyleSpec));
                    }
                }
                rowOffset++;
            }
            for (int r = 0; r < rows.size(); r++) {
                JsonElement rowEl = rows.get(r);
                if ((rowEl == null) || rowEl.isJsonNull()) {
                    rowOffset++;
                    continue;
                }
                if (!rowEl.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "rows[" + r + "]"));
                }
                JsonObject obj = rowEl.getAsJsonObject();
                XSSFRow row = getOrCreateRow(sheet, startRow + rowOffset);
                for (int c = 0; c < keys.size(); c++) {
                    JsonElement val = obj.get(keys.get(c));
                    XSSFCell cell = getOrCreateCell(row, startCol + c);
                    applyCellPayload(wb, sheet, cell, val, styleCache);
                    if (cellStyleSpec != null) {
                        cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), cellStyleSpec));
                    }
                }
                rowOffset++;
            }
            return rowOffset;
        }

        for (int r = 0; r < rows.size(); r++) {
            JsonElement rowEl = rows.get(r);
            if ((rowEl == null) || rowEl.isJsonNull()) {
                rowOffset++;
                continue;
            }
            if (!rowEl.isJsonArray()) {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.json.mustBeArray", "rows[" + r + "]"));
            }
            JsonArray arr = rowEl.getAsJsonArray();
            XSSFRow row = getOrCreateRow(sheet, startRow + rowOffset);
            for (int c = 0; c < arr.size(); c++) {
                XSSFCell cell = getOrCreateCell(row, startCol + c);
                applyCellPayload(wb, sheet, cell, arr.get(c), styleCache);
                if (cellStyleSpec != null) {
                    cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), cellStyleSpec));
                }
            }
            rowOffset++;
        }
        return rowOffset;
    }

    private static List<String> collectObjectKeys(JsonArray rows) {
        Set<String> keys = new LinkedHashSet<>();
        for (JsonElement el : rows) {
            if ((el != null) && el.isJsonObject()) {
                keys.addAll(el.getAsJsonObject().keySet());
            }
        }
        return new ArrayList<>(keys);
    }

    private static void applyCellPayload(
            XSSFWorkbook wb, XSSFSheet sheet, XSSFCell cell, JsonElement payload, StyleCache styleCache) {
        if ((payload == null) || payload.isJsonNull()) {
            cell.setBlank();
            return;
        }
        if (payload.isJsonPrimitive()) {
            setPrimitiveCellValue(cell, payload.getAsJsonPrimitive());
            return;
        }
        if (!payload.isJsonObject()) {
            cell.setCellValue(OfficeJson.toCompactJson(payload));
            return;
        }

        JsonObject obj = payload.getAsJsonObject();
        if (OfficeJson.optBoolean(obj, "clear", false)) {
            cell.setBlank();
        }
        String formula = OfficeJson.optString(obj, "formula");
        if ((formula != null) && !formula.trim().isEmpty()) {
            String normalized = formula.trim();
            if (normalized.startsWith("=")) {
                normalized = normalized.substring(1);
            }
            cell.setCellFormula(normalized);
        } else if (obj.has("value")) {
            JsonElement val = obj.get("value");
            if ((val == null) || val.isJsonNull()) {
                cell.setBlank();
            } else if (val.isJsonPrimitive()) {
                setPrimitiveCellValue(cell, val.getAsJsonPrimitive());
            } else {
                cell.setCellValue(OfficeJson.toCompactJson(val));
            }
        }

        JsonObject style = OfficeJson.optObject(obj, "style");
        if (style != null) {
            cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), style));
        }

        if (obj.has("comment")) {
            String commentText = OfficeJson.optString(obj, "comment");
            if (commentText == null) {
                cell.removeCellComment();
            } else {
                setCellComment(wb, sheet, cell, commentText);
            }
        }
    }

    private static void setPrimitiveCellValue(XSSFCell cell, JsonPrimitive prim) {
        if (prim.isBoolean()) {
            cell.setCellValue(prim.getAsBoolean());
        } else if (prim.isNumber()) {
            cell.setCellValue(prim.getAsDouble());
        } else {
            String s = prim.getAsString();
            if (s.startsWith("=") && (s.length() > 1)) {
                cell.setCellFormula(s.substring(1));
            } else {
                cell.setCellValue(s);
            }
        }
    }

    private static void setCellComment(XSSFWorkbook wb, XSSFSheet sheet, XSSFCell cell, String commentText) {
        if (cell.getCellComment() != null) {
            cell.removeCellComment();
        }
        CreationHelper factory = wb.getCreationHelper();
        Drawing<?> drawing = sheet.createDrawingPatriarch();
        ClientAnchor anchor = factory.createClientAnchor();
        anchor.setCol1(cell.getColumnIndex());
        anchor.setCol2(cell.getColumnIndex() + 3);
        anchor.setRow1(cell.getRowIndex());
        anchor.setRow2(cell.getRowIndex() + 2);
        Comment comment = drawing.createCellComment(anchor);
        comment.setString(factory.createRichTextString(commentText));
        cell.setCellComment(comment);
    }

    private static int applyStyleToRange(
            XSSFSheet sheet, CellRangeAddress range, JsonObject styleObj, StyleCache styleCache) {
        int count = 0;
        for (int r = range.getFirstRow(); r <= range.getLastRow(); r++) {
            XSSFRow row = getOrCreateRow(sheet, r);
            for (int c = range.getFirstColumn(); c <= range.getLastColumn(); c++) {
                XSSFCell cell = getOrCreateCell(row, c);
                cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), styleObj));
                count++;
            }
        }
        return count;
    }

    private static void executeBatchOperation(
            XSSFWorkbook wb, StyleCache styleCache, JsonObject opObj, Path webPath) throws IOException {
        String op = OfficeJson.optString(opObj, "op");
        if ((op == null) || op.trim().isEmpty()) {
            op = OfficeJson.requireString(opObj, "type");
        }
        String normalizedOp = op.trim().toLowerCase(Locale.ROOT);

        switch (normalizedOp) {
            case "addsheet" -> {
                String name = OfficeJson.requireString(opObj, "name");
                if (wb.getSheet(name) != null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", name));
                }
                validateSheetName(name);
                wb.createSheet(name);
            }
            case "renamesheet" -> {
                String oldName = OfficeJson.optString(opObj, "oldName", OfficeJson.optString(opObj, "sheet"));
                String newName = OfficeJson.requireString(opObj, "newName");
                XSSFSheet sheet = resolveSheet(wb, oldName);
                if (!sheet.getSheetName().equals(newName) && (wb.getSheet(newName) != null)) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", newName));
                }
                validateSheetName(newName);
                wb.setSheetName(wb.getSheetIndex(sheet), newName);
            }
            case "deletesheet" -> {
                String name = OfficeJson.optString(opObj, "name", OfficeJson.optString(opObj, "sheet"));
                XSSFSheet sheet = resolveSheet(wb, name);
                if (wb.getNumberOfSheets() <= 1) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.cannotDeleteLastSheet"));
                }
                wb.removeSheetAt(wb.getSheetIndex(sheet));
            }
            case "copysheet" -> {
                String srcName = OfficeJson.optString(opObj, "source", OfficeJson.optString(opObj, "sheet"));
                String dstName = OfficeJson.optString(opObj, "target", OfficeJson.optString(opObj, "newName"));
                if ((dstName == null) || dstName.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidSheetName", String.valueOf(dstName)));
                }
                XSSFSheet src = resolveSheet(wb, srcName);
                if (wb.getSheet(dstName) != null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.sheetExists", dstName));
                }
                validateSheetName(dstName);
                wb.cloneSheet(wb.getSheetIndex(src), dstName);
            }
            case "setcell" -> {
                XSSFSheet sheet = resolveOrCreateSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellReference ref = parseCellRef(OfficeJson.requireString(opObj, "ref"));
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                applyCellPayload(wb, sheet, cell, opObj, styleCache);
            }
            case "setformula" -> {
                XSSFSheet sheet = resolveOrCreateSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellReference ref = parseCellRef(OfficeJson.requireString(opObj, "ref"));
                String formula = OfficeJson.requireString(opObj, "formula").trim();
                if (formula.startsWith("=")) {
                    formula = formula.substring(1);
                }
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                cell.setCellFormula(formula);
                JsonObject style = OfficeJson.optObject(opObj, "style");
                if (style != null) {
                    cell.setCellStyle(styleCache.getOrCreate(cell.getCellStyle(), style));
                }
            }
            case "setrange" -> {
                XSSFSheet sheet = resolveOrCreateSheet(wb, OfficeJson.optString(opObj, "sheet"));
                String startStr = OfficeJson.optString(opObj, "startRef", OfficeJson.optString(opObj, "ref", "A1"));
                CellReference start = parseCellRef(startStr);
                JsonArray rows = OfficeJson.optArray(opObj, "rows");
                if (rows == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldArray", "rows"));
                }
                JsonObject opts = OfficeJson.optObject(opObj, "options");
                writeRowsIntoSheet(wb, sheet, start.getRow(), start.getCol(),
                        rows, (opts != null) ? opts : opObj, styleCache);
            }
            case "appendrows" -> {
                XSSFSheet sheet = resolveOrCreateSheet(wb, OfficeJson.optString(opObj, "sheet"));
                JsonArray rows = OfficeJson.optArray(opObj, "rows");
                if (rows == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldArray", "rows"));
                }
                int appendStartRow = (sheet.getPhysicalNumberOfRows() == 0) ? 0 : (sheet.getLastRowNum() + 1);
                JsonObject opts = OfficeJson.optObject(opObj, "options");
                JsonObject effective = (opts != null) ? opts.deepCopy() : new JsonObject();
                if ((sheet.getPhysicalNumberOfRows() > 0) && !effective.has("writeHeaders")) {
                    effective.addProperty("writeHeaders", false);
                }
                writeRowsIntoSheet(wb, sheet, appendStartRow, 0, rows, effective, styleCache);
            }
            case "setstyle" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                String rangeStr = OfficeJson.optString(opObj, "range", OfficeJson.optString(opObj, "ref"));
                CellRangeAddress range = parseRange(rangeStr);
                JsonObject style = OfficeJson.optObject(opObj, "style");
                if (style == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldObject", "style"));
                }
                applyStyleToRange(sheet, range, style, styleCache);
            }
            case "merge" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                sheet.addMergedRegion(parseRange(OfficeJson.requireString(opObj, "range")));
            }
            case "unmerge" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellRangeAddress range = parseRange(OfficeJson.requireString(opObj, "range"));
                for (int i = sheet.getNumMergedRegions() - 1; i >= 0; i--) {
                    CellRangeAddress existing = sheet.getMergedRegion(i);
                    if (existing.equals(range) || existing.intersects(range)) {
                        sheet.removeMergedRegion(i);
                    }
                }
            }
            case "setcolumnwidth" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                double widthChars = OfficeJson.optDouble(opObj, "width", 12.0);
                int poiWidth = (int) Math.min(255 * 256, Math.max(0, Math.round(widthChars * 256)));
                if (opObj.has("col")) {
                    int colIdx = parseColumnElement(opObj.get("col"));
                    sheet.setColumnWidth(colIdx, poiWidth);
                } else if (opObj.has("cols")) {
                    JsonArray cols = OfficeJson.optArray(opObj, "cols");
                    if (cols != null) {
                        for (JsonElement cEl : cols) {
                            sheet.setColumnWidth(parseColumnElement(cEl), poiWidth);
                        }
                    }
                }
            }
            case "autosizecolumns" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                JsonArray cols = OfficeJson.optArray(opObj, "cols");
                if (cols != null) {
                    for (JsonElement cEl : cols) {
                        autoSizeColumnSafe(sheet, parseColumnElement(cEl));
                    }
                } else {
                    autoSizeAllColumns(sheet);
                }
            }
            case "setrowheight" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                int rowNum = OfficeJson.optInt(opObj, "row", 1);
                if (rowNum < 1) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(rowNum)));
                }
                double height = OfficeJson.optDouble(opObj, "height", 20.0);
                getOrCreateRow(sheet, rowNum - 1).setHeightInPoints((float) height);
            }
            case "freezepane" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                int cols = Math.max(0, OfficeJson.optInt(opObj, "cols", OfficeJson.optInt(opObj, "colSplit", 0)));
                int rows = Math.max(0, OfficeJson.optInt(opObj, "rows", OfficeJson.optInt(opObj, "rowSplit", 0)));
                sheet.createFreezePane(cols, rows);
            }
            case "autofilter" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                sheet.setAutoFilter(parseRange(OfficeJson.requireString(opObj, "range")));
            }
            case "insertimage" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                String imgPath = OfficeJson.optString(opObj, "imagePath", OfficeJson.optString(opObj, "path"));
                if ((imgPath == null) || imgPath.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "imagePath"));
                }
                OfficeSandbox.ImageData imgData = OfficeSandbox.resolveImageFile(webPath, imgPath);
                JsonObject anchor = OfficeJson.optObject(opObj, "anchor");
                addPictureToSheet(wb, sheet, imgData, (anchor != null) ? anchor : opObj);
            }
            case "insertrows" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                int startRowOneBased = OfficeJson.optInt(opObj, "startRow", 1);
                int count = Math.clamp(OfficeJson.optInt(opObj, "count", 1), 1, 10_000);
                if (startRowOneBased < 1) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.excel.invalidRef", String.valueOf(startRowOneBased)));
                }
                insertRowsIntoSheet(sheet, startRowOneBased - 1, count);
            }
            case "deleterows" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                int startRowOneBased = OfficeJson.optInt(opObj, "startRow", 1);
                int count = Math.max(1, OfficeJson.optInt(opObj, "count", 1));
                int startIdx = startRowOneBased - 1;
                if (startIdx < 0) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.excel.invalidRef", String.valueOf(startRowOneBased)));
                }
                deleteRowsFromSheet(sheet, startIdx, count);
            }
            case "replace" -> {
                JsonElement reps = opObj.has("replacements") ? opObj.get("replacements") : opObj;
                applyReplacementsToWorkbook(wb, OfficeJson.optString(opObj, "sheet"), reps, opObj);
            }
            case "setsheetvisibility" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                wb.setSheetVisibility(wb.getSheetIndex(sheet),
                        parseSheetVisibility(OfficeJson.requireString(opObj, "visibility")));
            }
            case "sethyperlink" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellReference ref = parseCellRef(OfficeJson.requireString(opObj, "ref"));
                XSSFCell cell = getOrCreateCell(getOrCreateRow(sheet, ref.getRow()), ref.getCol());
                String target = OfficeJson.optString(opObj, "target", OfficeJson.optString(opObj, "url"));
                applyHyperlinkToCell(wb, cell, target,
                        OfficeJson.optString(opObj, "label"), OfficeJson.optString(opObj, "type"));
            }
            case "setvalidation" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellRangeAddress range = parseRange(OfficeJson.requireString(opObj, "range"));
                JsonObject spec = OfficeJson.optObject(opObj, "validation");
                applyDataValidation(sheet, range, (spec != null) ? spec : opObj);
            }
            case "addconditionalformat" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellRangeAddress range = parseRange(OfficeJson.requireString(opObj, "range"));
                JsonObject rule = OfficeJson.optObject(opObj, "rule");
                applyConditionalFormatting(wb, sheet, range, (rule != null) ? rule : opObj);
            }
            case "addchart" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                JsonObject chart = OfficeJson.optObject(opObj, "chart");
                applyChartToSheet(wb, sheet, (chart != null) ? chart : opObj);
            }
            case "setname" -> applyDefinedName(
                    wb,
                    OfficeJson.requireString(opObj, "name"),
                    OfficeJson.requireString(opObj, "formula"),
                    OfficeJson.optString(opObj, "scopeSheet", OfficeJson.optString(opObj, "sheet")));
            case "deletename" -> {
                String nm = OfficeJson.requireString(opObj, "name");
                if (removeDefinedName(wb, nm) == 0) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.nameNotFound", nm));
                }
            }
            case "setpagesetup" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                JsonObject setup = OfficeJson.optObject(opObj, "pageSetup");
                applyPageSetup(sheet, (setup != null) ? setup : opObj);
            }
            case "protectsheet" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                String pw = OfficeJson.optString(opObj, "password");
                sheet.protectSheet(((pw == null) || pw.isEmpty()) ? null : pw);
            }
            case "sortrange" -> {
                XSSFSheet sheet = resolveSheet(wb, OfficeJson.optString(opObj, "sheet"));
                CellRangeAddress range = parseRange(OfficeJson.requireString(opObj, "range"));
                JsonObject opts = OfficeJson.optObject(opObj, "options");
                applySortRange(wb, sheet, range, (opts != null) ? opts : opObj);
            }
            case "evaluateformulas" -> evaluateAllSafe(wb);
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.unknownOperation", op));
        }
    }

    private static void insertRowsIntoSheet(XSSFSheet sheet, int startIdx, int count) {
        if ((sheet.getPhysicalNumberOfRows() == 0) || (startIdx > sheet.getLastRowNum())) {
            return;
        }
        sheet.shiftRows(startIdx, sheet.getLastRowNum(), count, true, false);
    }

    private static void deleteRowsFromSheet(XSSFSheet sheet, int startIdx, int count) {
        int lastRow = sheet.getLastRowNum();
        if (startIdx > lastRow) {
            return;
        }
        int endIdx = Math.min(lastRow, startIdx + count - 1);
        for (int r = startIdx; r <= endIdx; r++) {
            XSSFRow row = sheet.getRow(r);
            if (row != null) {
                sheet.removeRow(row);
            }
        }
        int removed = endIdx - startIdx + 1;
        if (endIdx < lastRow) {
            sheet.shiftRows(endIdx + 1, lastRow, -removed, true, false);
        }
    }

    private static boolean matchesQuery(
            String candidate, Pattern regexPattern, String query, boolean matchCase, boolean wholeCell) {
        if (candidate == null) {
            return false;
        }
        if (regexPattern != null) {
            return wholeCell ? regexPattern.matcher(candidate).matches() : regexPattern.matcher(candidate).find();
        }
        if (wholeCell) {
            return matchCase ? candidate.equals(query) : candidate.equalsIgnoreCase(query);
        }
        return matchCase
                ? candidate.contains(query)
                : candidate.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    private record ReplaceRule(Pattern findPattern, String findText, String replaceText, boolean matchCase, boolean wholeCell) {
    }

    private static int applyReplacementsToWorkbook(
            XSSFWorkbook wb, String sheetName, JsonElement repEl, JsonObject opts) {
        boolean defaultRegex = OfficeJson.optBoolean(opts, "regex", false);
        boolean defaultCase = OfficeJson.optBoolean(opts, "matchCase", OfficeJson.optBoolean(opts, "caseSensitive", false));
        boolean defaultWhole = OfficeJson.optBoolean(opts, "wholeCell", OfficeJson.optBoolean(opts, "exact", false));
        String rangeStr = OfficeJson.optString(opts, "range");
        CellRangeAddress filterRange = ((rangeStr != null) && !rangeStr.trim().isEmpty()) ? parseRange(rangeStr) : null;

        List<ReplaceRule> rules = new ArrayList<>();
        if (repEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : repEl.getAsJsonObject().entrySet()) {
                String find = e.getKey();
                if (find.isEmpty()) {
                    continue;
                }
                String repl = ((e.getValue() != null) && !e.getValue().isJsonNull()) ? e.getValue().getAsString() : "";
                int flags = (defaultCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
                Pattern p = Pattern.compile(defaultRegex ? find : Pattern.quote(find), flags);
                rules.add(new ReplaceRule(p, find, repl, defaultCase, defaultWhole));
            }
        } else if (repEl.isJsonArray()) {
            for (JsonElement el : repEl.getAsJsonArray()) {
                if ((el == null) || !el.isJsonObject()) {
                    continue;
                }
                JsonObject rObj = el.getAsJsonObject();
                String find = OfficeJson.requireString(rObj, "find");
                String repl = OfficeJson.optString(rObj, "replace", "");
                boolean rgx = OfficeJson.optBoolean(rObj, "regex", defaultRegex);
                boolean mc = OfficeJson.optBoolean(rObj, "matchCase", defaultCase);
                boolean wc = OfficeJson.optBoolean(rObj, "wholeCell", defaultWhole);
                int flags = (mc ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
                Pattern p = Pattern.compile(rgx ? find : Pattern.quote(find), flags);
                rules.add(new ReplaceRule(p, find, repl, mc, wc));
            }
        }
        if (rules.isEmpty()) {
            return 0;
        }

        List<XSSFSheet> sheets = new ArrayList<>();
        if ((sheetName == null) || sheetName.trim().isEmpty()) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                sheets.add(wb.getSheetAt(s));
            }
        } else {
            sheets.add(resolveSheet(wb, sheetName));
        }

        int replacedCells = 0;
        for (XSSFSheet sheet : sheets) {
            if (sheet.getPhysicalNumberOfRows() == 0) {
                continue;
            }
            int rStart = (filterRange != null) ? filterRange.getFirstRow() : sheet.getFirstRowNum();
            int rEnd = (filterRange != null) ? Math.min(sheet.getLastRowNum(), filterRange.getLastRow()) : sheet.getLastRowNum();
            for (int r = rStart; r <= rEnd; r++) {
                XSSFRow row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                int cStart = (filterRange != null) ? filterRange.getFirstColumn() : Math.max(0, row.getFirstCellNum());
                int cEnd = (filterRange != null) ? filterRange.getLastColumn() : Math.max(-1, row.getLastCellNum() - 1);
                for (int c = cStart; c <= cEnd; c++) {
                    XSSFCell cell = row.getCell(c);
                    if ((cell == null) || (cell.getCellType() != CellType.STRING)) {
                        continue;
                    }
                    String original = cell.getStringCellValue();
                    String updated = original;
                    for (ReplaceRule rule : rules) {
                        if (rule.wholeCell()) {
                            boolean eq = rule.findPattern().matcher(updated).matches();
                            if (eq) {
                                updated = rule.replaceText();
                            }
                        } else {
                            updated = rule.findPattern().matcher(updated).replaceAll(Matcher.quoteReplacement(rule.replaceText()));
                        }
                    }
                    if (!updated.equals(original)) {
                        cell.setCellValue(updated);
                        replacedCells++;
                    }
                }
            }
        }
        return replacedCells;
    }

    private static List<Integer> parseColumnListSpec(String columnsSpec) {
        if ((columnsSpec == null) || columnsSpec.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(columnsSpec)));
        }
        String trimmed = columnsSpec.trim();
        List<Integer> cols = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            JsonArray arr = OfficeJson.parseArray(trimmed, OfficeI18n.get("office.ctx.options"));
            for (JsonElement el : arr) {
                cols.add(parseColumnElement(el));
            }
        } else {
            for (String token : trimmed.split(",")) {
                String t = token.trim();
                if (t.isEmpty()) {
                    continue;
                }
                int colon = t.indexOf(':');
                if (colon > 0) {
                    int start = parseColumnIdentifier(t.substring(0, colon));
                    int end = parseColumnIdentifier(t.substring(colon + 1));
                    if (end < start) {
                        throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRange", t));
                    }
                    for (int c = start; c <= end; c++) {
                        cols.add(c);
                    }
                } else {
                    cols.add(parseColumnIdentifier(t));
                }
            }
        }
        if (cols.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", columnsSpec));
        }
        return cols;
    }

    private static SheetVisibility parseSheetVisibility(String visibility) {
        if ((visibility == null) || visibility.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidVisibility", String.valueOf(visibility)));
        }
        return switch (visibility.trim().toLowerCase(Locale.ROOT)) {
            case "visible" -> SheetVisibility.VISIBLE;
            case "hidden" -> SheetVisibility.HIDDEN;
            case "veryhidden", "very_hidden" -> SheetVisibility.VERY_HIDDEN;
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidVisibility", visibility));
        };
    }

    private static void applyHyperlinkToCell(
            XSSFWorkbook wb, XSSFCell cell, String rawTarget, String label, String explicitType) {
        if ((rawTarget == null) || rawTarget.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", String.valueOf(rawTarget)));
        }
        String trimmed = rawTarget.trim();
        if ((trimmed.indexOf('\r') >= 0) || (trimmed.indexOf('\n') >= 0)) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawTarget));
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawTarget));
        }

        HyperlinkType linkType;
        if ((explicitType != null) && !explicitType.trim().isEmpty()) {
            linkType = switch (explicitType.trim().toLowerCase(Locale.ROOT)) {
                case "url", "http", "https" -> HyperlinkType.URL;
                case "document", "sheet", "internal" -> HyperlinkType.DOCUMENT;
                case "email", "mailto" -> HyperlinkType.EMAIL;
                case "file" -> HyperlinkType.FILE;
                default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", explicitType));
            };
        } else if (lower.startsWith("mailto:")) {
            linkType = HyperlinkType.EMAIL;
        } else if (trimmed.startsWith("#") || trimmed.matches("^[^/\\\\:]+![A-Za-z]{1,3}[0-9]+$")) {
            linkType = HyperlinkType.DOCUMENT;
        } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
            linkType = HyperlinkType.URL;
        } else if (trimmed.contains(":")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawTarget));
        } else {
            linkType = HyperlinkType.FILE;
        }

        String address = (linkType == HyperlinkType.DOCUMENT && trimmed.startsWith("#"))
                ? trimmed.substring(1)
                : trimmed;
        XSSFHyperlink link = wb.getCreationHelper().createHyperlink(linkType);
        link.setAddress(address);
        if ((label != null) && !label.isEmpty()) {
            link.setLabel(label);
            cell.setCellValue(label);
        } else if (cell.getCellType() == CellType.BLANK) {
            cell.setCellValue(trimmed);
        }
        cell.setHyperlink(link);
    }

    private static JsonObject hyperlinkToJson(Hyperlink link) {
        JsonObject obj = new JsonObject();
        obj.addProperty("address", nonNull(link.getAddress()));
        obj.addProperty("label", nonNull(link.getLabel()));
        obj.addProperty("type", link.getType().name().toLowerCase(Locale.ROOT));
        return obj;
    }

    private static void applyDataValidation(XSSFSheet sheet, CellRangeAddress range, JsonObject spec) {
        XSSFDataValidationHelper helper = new XSSFDataValidationHelper(sheet);
        String type = OfficeJson.optString(spec, "type", "list").trim().toLowerCase(Locale.ROOT);
        DataValidationConstraint constraint;
        switch (type) {
            case "list" -> {
                JsonArray vals = OfficeJson.optArray(spec, "values");
                String formula = OfficeJson.optString(spec, "formula");
                if ((vals != null) && !vals.isEmpty()) {
                    String[] items = new String[vals.size()];
                    for (int i = 0; i < vals.size(); i++) {
                        items[i] = ((vals.get(i) != null) && !vals.get(i).isJsonNull())
                                ? vals.get(i).getAsString() : "";
                    }
                    constraint = helper.createExplicitListConstraint(items);
                } else if ((formula != null) && !formula.trim().isEmpty()) {
                    constraint = helper.createFormulaListConstraint(formula.trim());
                } else {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidValidation", "missing values/formula"));
                }
            }
            case "integer", "whole", "decimal", "textlength", "date" -> {
                int op = parseValidationOperator(OfficeJson.optString(spec, "operator", "between"));
                String f1 = OfficeJson.optString(spec, "formula1", OfficeJson.optString(spec, "min"));
                String f2 = OfficeJson.optString(spec, "formula2", OfficeJson.optString(spec, "max"));
                if ((f1 == null) || f1.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidValidation", "missing formula1/min"));
                }
                constraint = switch (type) {
                    case "integer", "whole" -> helper.createIntegerConstraint(op, f1.trim(), (f2 != null) ? f2.trim() : null);
                    case "decimal" -> helper.createDecimalConstraint(op, f1.trim(), (f2 != null) ? f2.trim() : null);
                    case "textlength" -> helper.createTextLengthConstraint(op, f1.trim(), (f2 != null) ? f2.trim() : null);
                    default -> helper.createDateConstraint(op, f1.trim(), (f2 != null) ? f2.trim() : null,
                            OfficeJson.optString(spec, "dateFormat", "yyyy-MM-dd"));
                };
            }
            case "formula", "custom" -> {
                String formula = OfficeJson.requireString(spec, "formula");
                constraint = helper.createCustomConstraint(formula);
            }
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidValidation", type));
        }

        CellRangeAddressList regions = new CellRangeAddressList(
                range.getFirstRow(), range.getLastRow(), range.getFirstColumn(), range.getLastColumn());
        DataValidation validation = helper.createValidation(constraint, regions);
        validation.setEmptyCellAllowed(OfficeJson.optBoolean(spec, "allowEmpty", true));
        boolean showError = OfficeJson.optBoolean(spec, "showErrorBox", true);
        validation.setShowErrorBox(showError);
        String errTitle = OfficeJson.optString(spec, "errorTitle");
        String errMsg = OfficeJson.optString(spec, "errorMessage");
        if ((errTitle != null) || (errMsg != null)) {
            validation.createErrorBox(nonNull(errTitle), nonNull(errMsg));
        }
        String promptTitle = OfficeJson.optString(spec, "promptTitle");
        String promptMsg = OfficeJson.optString(spec, "promptMessage");
        if ((promptTitle != null) || (promptMsg != null)) {
            validation.setShowPromptBox(OfficeJson.optBoolean(spec, "showPromptBox", true));
            validation.createPromptBox(nonNull(promptTitle), nonNull(promptMsg));
        }
        sheet.addValidationData(validation);
    }

    private static int parseValidationOperator(String op) {
        return switch (op.trim().toLowerCase(Locale.ROOT)) {
            case "between" -> DataValidationConstraint.OperatorType.BETWEEN;
            case "notbetween", "not_between" -> DataValidationConstraint.OperatorType.NOT_BETWEEN;
            case "equal", "eq", "==" -> DataValidationConstraint.OperatorType.EQUAL;
            case "notequal", "not_equal", "ne", "!=" -> DataValidationConstraint.OperatorType.NOT_EQUAL;
            case "greaterthan", "greater_than", "gt", ">" -> DataValidationConstraint.OperatorType.GREATER_THAN;
            case "lessthan", "less_than", "lt", "<" -> DataValidationConstraint.OperatorType.LESS_THAN;
            case "greaterorequal", "greater_or_equal", "ge", "gte", ">=" -> DataValidationConstraint.OperatorType.GREATER_OR_EQUAL;
            case "lessorequal", "less_or_equal", "le", "lte", "<=" -> DataValidationConstraint.OperatorType.LESS_OR_EQUAL;
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidValidation", op));
        };
    }

    private static void applyConditionalFormatting(
            XSSFWorkbook wb, XSSFSheet sheet, CellRangeAddress range, JsonObject spec) {
        XSSFSheetConditionalFormatting scf = sheet.getSheetConditionalFormatting();
        ConditionalFormattingRule rule;
        String formula = OfficeJson.optString(spec, "formula");
        if ((formula != null) && !formula.trim().isEmpty()) {
            rule = scf.createConditionalFormattingRule(formula.trim());
        } else {
            byte op = parseComparisonOperator(OfficeJson.optString(spec, "operator", "gt"));
            String f1 = OfficeJson.optString(spec, "formula1", OfficeJson.optString(spec, "value"));
            String f2 = OfficeJson.optString(spec, "formula2");
            if ((f1 == null) || f1.trim().isEmpty()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidCondFormat", "missing formula1/value"));
            }
            rule = scf.createConditionalFormattingRule(op, f1.trim(), (f2 != null) ? f2.trim() : null);
        }

        String fillColor = OfficeJson.optString(spec, "fillColor", OfficeJson.optString(spec, "bgColor"));
        if ((fillColor != null) && !fillColor.trim().isEmpty()) {
            PatternFormatting pf = rule.createPatternFormatting();
            pf.setFillBackgroundColor(parseHexColor(wb, fillColor));
            pf.setFillPattern(PatternFormatting.SOLID_FOREGROUND);
        }

        String fontColor = OfficeJson.optString(spec, "fontColor");
        Boolean bold = OfficeJson.optBoolean(spec, "bold");
        Boolean italic = OfficeJson.optBoolean(spec, "italic");
        if (((fontColor != null) && !fontColor.trim().isEmpty()) || (bold != null) || (italic != null)) {
            FontFormatting ff = rule.createFontFormatting();
            if ((fontColor != null) && !fontColor.trim().isEmpty()) {
                ff.setFontColor(parseHexColor(wb, fontColor));
            }
            if ((bold != null) || (italic != null)) {
                ff.setFontStyle(Boolean.TRUE.equals(bold), Boolean.TRUE.equals(italic));
            }
        }

        scf.addConditionalFormatting(new CellRangeAddress[] { range }, rule);
    }

    private static byte parseComparisonOperator(String op) {
        return switch (op.trim().toLowerCase(Locale.ROOT)) {
            case "between" -> ComparisonOperator.BETWEEN;
            case "notbetween", "not_between" -> ComparisonOperator.NOT_BETWEEN;
            case "equal", "eq", "==" -> ComparisonOperator.EQUAL;
            case "notequal", "not_equal", "ne", "!=" -> ComparisonOperator.NOT_EQUAL;
            case "greaterthan", "greater_than", "gt", ">" -> ComparisonOperator.GT;
            case "lessthan", "less_than", "lt", "<" -> ComparisonOperator.LT;
            case "greaterorequal", "greater_or_equal", "ge", "gte", ">=" -> ComparisonOperator.GE;
            case "lessorequal", "less_or_equal", "le", "lte", "<=" -> ComparisonOperator.LE;
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidCondFormat", op));
        };
    }

    private record SheetRangeRef(XSSFSheet sheet, CellRangeAddress range) {
    }

    private static SheetRangeRef resolveSheetAndRange(XSSFWorkbook wb, XSSFSheet defaultSheet, String rawRef) {
        if ((rawRef == null) || rawRef.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRange", String.valueOf(rawRef)));
        }
        String trimmed = rawRef.trim();
        int bang = trimmed.lastIndexOf('!');
        if (bang > 0) {
            String sh = trimmed.substring(0, bang).trim();
            if (sh.startsWith("'") && sh.endsWith("'") && (sh.length() >= 2)) {
                sh = sh.substring(1, sh.length() - 1).replace("''", "'");
            }
            return new SheetRangeRef(resolveSheet(wb, sh), parseRange(trimmed.substring(bang + 1)));
        }
        return new SheetRangeRef(defaultSheet, parseRange(trimmed));
    }

    private static String applyChartToSheet(XSSFWorkbook wb, XSSFSheet sheet, JsonObject spec) {
        String typeStr = OfficeJson.optString(spec, "type", "column").trim().toLowerCase(Locale.ROOT);
        ChartTypes chartType = switch (typeStr) {
            case "column", "col", "bar" -> ChartTypes.BAR;
            case "line" -> ChartTypes.LINE;
            case "pie" -> ChartTypes.PIE;
            case "area" -> ChartTypes.AREA;
            case "scatter" -> ChartTypes.SCATTER;
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidChart", typeStr));
        };

        JsonArray seriesArr = OfficeJson.optArray(spec, "series");
        if ((seriesArr == null) || seriesArr.isEmpty()) {
            if (spec.has("valuesRange")) {
                seriesArr = new JsonArray();
                JsonObject single = new JsonObject();
                single.addProperty("name", OfficeJson.optString(spec, "seriesName", "Series 1"));
                single.addProperty("valuesRange", OfficeJson.requireString(spec, "valuesRange"));
                if (spec.has("categoriesRange")) {
                    single.addProperty("categoriesRange", OfficeJson.requireString(spec, "categoriesRange"));
                }
                seriesArr.add(single);
            } else {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidChart", "missing series"));
            }
        }

        XSSFDrawing drawing = sheet.createDrawingPatriarch();
        XSSFClientAnchor anchor = wb.getCreationHelper().createClientAnchor();
        JsonObject anchorObj = OfficeJson.optObject(spec, "anchor");
        JsonObject effAnchor = (anchorObj != null) ? anchorObj : new JsonObject();
        String ref = OfficeJson.optString(effAnchor, "ref");
        String endRef = OfficeJson.optString(effAnchor, "endRef");
        CellReference startCell = ((ref != null) && !ref.isEmpty()) ? parseCellRef(ref) : null;
        CellReference endCell = ((endRef != null) && !endRef.isEmpty()) ? parseCellRef(endRef) : null;
        int col1 = (startCell != null) ? startCell.getCol() : Math.max(0, OfficeJson.optInt(effAnchor, "col1", 4));
        int row1 = (startCell != null) ? startCell.getRow() : Math.max(0, OfficeJson.optInt(effAnchor, "row1", 1));
        int col2 = (endCell != null) ? endCell.getCol() : Math.max(col1 + 1, OfficeJson.optInt(effAnchor, "col2", col1 + 8));
        int row2 = (endCell != null) ? endCell.getRow() : Math.max(row1 + 1, OfficeJson.optInt(effAnchor, "row2", row1 + 16));
        anchor.setCol1(col1);
        anchor.setRow1(row1);
        anchor.setCol2(col2);
        anchor.setRow2(row2);

        XSSFChart chart = drawing.createChart(anchor);
        String title = OfficeJson.optString(spec, "title");
        if ((title != null) && !title.isEmpty()) {
            chart.setTitleText(title);
            chart.setTitleOverlay(false);
        }
        String legendPos = OfficeJson.optString(spec, "legendPosition", "bottom").trim().toLowerCase(Locale.ROOT);
        if (!"none".equals(legendPos)) {
            XDDFChartLegend legend = chart.getOrAddLegend();
            legend.setPosition(switch (legendPos) {
                case "top" -> LegendPosition.TOP;
                case "left" -> LegendPosition.LEFT;
                case "right" -> LegendPosition.RIGHT;
                case "topright", "top_right" -> LegendPosition.TOP_RIGHT;
                default -> LegendPosition.BOTTOM;
            });
        }

        XDDFChartData data;
        if (chartType == ChartTypes.PIE) {
            data = chart.createData(ChartTypes.PIE, null, null);
        } else if (chartType == ChartTypes.SCATTER) {
            XDDFValueAxis bottomAxis = chart.createValueAxis(AxisPosition.BOTTOM);
            XDDFValueAxis leftAxis = chart.createValueAxis(AxisPosition.LEFT);
            bottomAxis.setCrosses(AxisCrosses.AUTO_ZERO);
            leftAxis.setCrosses(AxisCrosses.AUTO_ZERO);
            data = chart.createData(ChartTypes.SCATTER, bottomAxis, leftAxis);
        } else {
            XDDFCategoryAxis bottomAxis = chart.createCategoryAxis(AxisPosition.BOTTOM);
            XDDFValueAxis leftAxis = chart.createValueAxis(AxisPosition.LEFT);
            String catTitle = OfficeJson.optString(spec, "categoryTitle");
            String valTitle = OfficeJson.optString(spec, "valueTitle");
            if (catTitle != null) {
                bottomAxis.setTitle(catTitle);
            }
            if (valTitle != null) {
                leftAxis.setTitle(valTitle);
            }
            leftAxis.setCrosses(AxisCrosses.AUTO_ZERO);
            data = chart.createData(chartType, bottomAxis, leftAxis);
            if (data instanceof XDDFBarChartData barData) {
                barData.setBarDirection("bar".equals(typeStr) ? BarDirection.BAR : BarDirection.COL);
                barData.setBarGrouping(OfficeJson.optBoolean(spec, "stacked", false)
                        ? BarGrouping.STACKED
                        : BarGrouping.CLUSTERED);
            }
        }

        String defaultCats = OfficeJson.optString(spec, "categoriesRange");
        for (int i = 0; i < seriesArr.size(); i++) {
            JsonElement el = seriesArr.get(i);
            if ((el == null) || !el.isJsonObject()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", "series[" + i + "]"));
            }
            JsonObject sObj = el.getAsJsonObject();
            String valRangeRaw = OfficeJson.requireString(sObj, "valuesRange");
            SheetRangeRef valRef = resolveSheetAndRange(wb, sheet, valRangeRaw);
            String catRangeRaw = OfficeJson.optString(sObj, "categoriesRange", defaultCats);
            if ((catRangeRaw == null) || catRangeRaw.trim().isEmpty()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidChart", "missing categoriesRange"));
            }
            SheetRangeRef catRef = resolveSheetAndRange(wb, sheet, catRangeRaw);

            XDDFDataSource<?> cats = (chartType == ChartTypes.SCATTER)
                    ? XDDFDataSourcesFactory.fromNumericCellRange(catRef.sheet(), catRef.range())
                    : XDDFDataSourcesFactory.fromStringCellRange(catRef.sheet(), catRef.range());
            XDDFNumericalDataSource<Double> vals = XDDFDataSourcesFactory.fromNumericCellRange(valRef.sheet(), valRef.range());
            XDDFChartData.Series series = data.addSeries(cats, vals);
            String sName = OfficeJson.optString(sObj, "name");
            if (sName != null) {
                series.setTitle(sName, null);
            }
        }
        chart.plot(data);
        return title;
    }

    private static void applyDefinedName(XSSFWorkbook wb, String name, String formula, String scopeSheet) {
        int scopeIdx = ((scopeSheet != null) && !scopeSheet.trim().isEmpty())
                ? wb.getSheetIndex(resolveSheet(wb, scopeSheet))
                : -1;
        Name existing = null;
        for (Name n : wb.getAllNames()) {
            if (name.equalsIgnoreCase(n.getNameName()) && (n.getSheetIndex() == scopeIdx)) {
                existing = n;
                break;
            }
        }
        Name target = (existing != null) ? existing : wb.createName();
        target.setNameName(name);
        if (scopeIdx >= 0) {
            target.setSheetIndex(scopeIdx);
        }
        target.setRefersToFormula(formula);
    }

    private static int removeDefinedName(XSSFWorkbook wb, String name) {
        List<Name> matches = new ArrayList<>();
        for (Name n : wb.getAllNames()) {
            if (name.equalsIgnoreCase(n.getNameName())) {
                matches.add(n);
            }
        }
        for (Name n : matches) {
            wb.removeName(n);
        }
        return matches.size();
    }

    private static void applyPageSetup(XSSFSheet sheet, JsonObject spec) {
        XSSFPrintSetup ps = sheet.getPrintSetup();
        String orientation = OfficeJson.optString(spec, "orientation");
        if (orientation != null) {
            boolean landscape = "landscape".equalsIgnoreCase(orientation.trim());
            ps.setOrientation(landscape ? PrintOrientation.LANDSCAPE : PrintOrientation.PORTRAIT);
            ps.setLandscape(landscape);
        }
        String paperSize = OfficeJson.optString(spec, "paperSize");
        if ((paperSize != null) && !paperSize.trim().isEmpty()) {
            ps.setPaperSize(switch (paperSize.trim().toUpperCase(Locale.ROOT)) {
                case "LETTER", "LETTER_PAPER" -> PaperSize.LETTER_PAPER;
                case "LEGAL", "LEGAL_PAPER" -> PaperSize.LEGAL_PAPER;
                case "TABLOID", "TABLOID_PAPER" -> PaperSize.TABLOID_PAPER;
                case "EXECUTIVE", "EXECUTIVE_PAPER" -> PaperSize.EXECUTIVE_PAPER;
                case "A3", "A3_PAPER" -> PaperSize.A3_PAPER;
                case "A5", "A5_PAPER" -> PaperSize.A5_PAPER;
                case "B4", "B4_PAPER" -> PaperSize.B4_PAPER;
                case "B5", "B5_PAPER" -> PaperSize.B5_PAPER;
                default -> PaperSize.A4_PAPER;
            });
        }
        Integer fitWidth = OfficeJson.optInt(spec, "fitWidth");
        Integer fitHeight = OfficeJson.optInt(spec, "fitHeight");
        if ((fitWidth != null) || (fitHeight != null)) {
            sheet.setFitToPage(true);
            if (fitWidth != null) {
                ps.setFitWidth((short) Math.max(0, fitWidth.intValue()));
            }
            if (fitHeight != null) {
                ps.setFitHeight((short) Math.max(0, fitHeight.intValue()));
            }
        }
        Integer scale = OfficeJson.optInt(spec, "scale");
        if (scale != null) {
            ps.setScale((short) Math.clamp(scale.intValue(), 10, 400));
        }
        Double mTop = OfficeJson.optDouble(spec, "marginTop");
        if (mTop != null) {
            sheet.setMargin(PageMargin.TOP, mTop.doubleValue());
        }
        Double mBottom = OfficeJson.optDouble(spec, "marginBottom");
        if (mBottom != null) {
            sheet.setMargin(PageMargin.BOTTOM, mBottom.doubleValue());
        }
        Double mLeft = OfficeJson.optDouble(spec, "marginLeft");
        if (mLeft != null) {
            sheet.setMargin(PageMargin.LEFT, mLeft.doubleValue());
        }
        Double mRight = OfficeJson.optDouble(spec, "marginRight");
        if (mRight != null) {
            sheet.setMargin(PageMargin.RIGHT, mRight.doubleValue());
        }
        Boolean gridlines = OfficeJson.optBoolean(spec, "gridlines");
        if (gridlines != null) {
            sheet.setPrintGridlines(gridlines.booleanValue());
        }
        Boolean centerH = OfficeJson.optBoolean(spec, "centerHorizontally");
        if (centerH != null) {
            sheet.setHorizontallyCenter(centerH.booleanValue());
        }
        Boolean centerV = OfficeJson.optBoolean(spec, "centerVertically");
        if (centerV != null) {
            sheet.setVerticallyCenter(centerV.booleanValue());
        }
        String repeatRows = OfficeJson.optString(spec, "repeatRows");
        if ((repeatRows != null) && !repeatRows.trim().isEmpty()) {
            sheet.setRepeatingRows(parseRange(repeatRows));
        }
        String repeatCols = OfficeJson.optString(spec, "repeatColumns");
        if ((repeatCols != null) && !repeatCols.trim().isEmpty()) {
            sheet.setRepeatingColumns(parseRange(repeatCols));
        }
    }

    private record CellSnapshot(
            CellType type,
            double numValue,
            String strValue,
            boolean boolValue,
            byte errValue,
            String formula,
            XSSFCellStyle style,
            String comment) {
    }

    private record SortableRow(int originalRowIndex, CellSnapshot keyCell, List<CellSnapshot> cells) {
    }

    private static int applySortRange(XSSFWorkbook wb, XSSFSheet sheet, CellRangeAddress range, JsonObject opts) {
        boolean hasHeader = OfficeJson.optBoolean(opts, "hasHeader", true);
        boolean ascending = OfficeJson.optBoolean(opts, "ascending",
                !"desc".equalsIgnoreCase(OfficeJson.optString(opts, "order", "asc")));
        int keyColIdx;
        if (opts.has("column")) {
            JsonElement colEl = opts.get("column");
            if (colEl.isJsonPrimitive() && colEl.getAsJsonPrimitive().isNumber()) {
                int rel = colEl.getAsInt();
                if ((rel < 1) || (rel > (range.getLastColumn() - range.getFirstColumn() + 1))) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(rel)));
                }
                keyColIdx = range.getFirstColumn() + rel - 1;
            } else {
                keyColIdx = parseColumnElement(colEl);
            }
        } else {
            keyColIdx = range.getFirstColumn();
        }
        if ((keyColIdx < range.getFirstColumn()) || (keyColIdx > range.getLastColumn())) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(keyColIdx + 1)));
        }

        int dataStart = range.getFirstRow() + (hasHeader ? 1 : 0);
        int dataEnd = range.getLastRow();
        if (dataStart >= dataEnd) {
            return Math.max(0, dataEnd - dataStart + 1);
        }

        int relKey = keyColIdx - range.getFirstColumn();
        List<SortableRow> rows = new ArrayList<>();
        for (int r = dataStart; r <= dataEnd; r++) {
            XSSFRow row = sheet.getRow(r);
            List<CellSnapshot> snapshots = new ArrayList<>();
            for (int c = range.getFirstColumn(); c <= range.getLastColumn(); c++) {
                XSSFCell cell = (row != null) ? row.getCell(c) : null;
                snapshots.add(snapshotCell(cell));
            }
            rows.add(new SortableRow(r, snapshots.get(relKey), snapshots));
        }

        Comparator<CellSnapshot> cellCmp = (a, b) -> compareCellSnapshots(a, b, ascending);
        rows.sort(Comparator.comparing(SortableRow::keyCell, cellCmp)
                .thenComparingInt(SortableRow::originalRowIndex));

        for (int i = 0; i < rows.size(); i++) {
            int targetRowIdx = dataStart + i;
            XSSFRow row = getOrCreateRow(sheet, targetRowIdx);
            List<CellSnapshot> snapshots = rows.get(i).cells();
            for (int c = 0; c < snapshots.size(); c++) {
                XSSFCell cell = getOrCreateCell(row, range.getFirstColumn() + c);
                restoreCellSnapshot(wb, sheet, cell, snapshots.get(c));
            }
        }
        return rows.size();
    }

    private static CellSnapshot snapshotCell(XSSFCell cell) {
        if (cell == null) {
            return new CellSnapshot(CellType.BLANK, 0.0, null, false, (byte) 0, null, null, null);
        }
        String comment = (cell.getCellComment() != null) ? cell.getCellComment().getString().getString() : null;
        XSSFCellStyle style = cell.getCellStyle();
        return switch (cell.getCellType()) {
            case NUMERIC -> new CellSnapshot(CellType.NUMERIC, cell.getNumericCellValue(), null, false, (byte) 0, null, style, comment);
            case STRING -> new CellSnapshot(CellType.STRING, 0.0, cell.getStringCellValue(), false, (byte) 0, null, style, comment);
            case BOOLEAN -> new CellSnapshot(CellType.BOOLEAN, 0.0, null, cell.getBooleanCellValue(), (byte) 0, null, style, comment);
            case ERROR -> new CellSnapshot(CellType.ERROR, 0.0, null, false, cell.getErrorCellValue(), null, style, comment);
            case FORMULA -> new CellSnapshot(CellType.FORMULA, 0.0, null, false, (byte) 0, cell.getCellFormula(), style, comment);
            default -> new CellSnapshot(CellType.BLANK, 0.0, null, false, (byte) 0, null, style, comment);
        };
    }

    private static void restoreCellSnapshot(XSSFWorkbook wb, XSSFSheet sheet, XSSFCell cell, CellSnapshot snap) {
        cell.setBlank();
        switch (snap.type()) {
            case NUMERIC -> cell.setCellValue(snap.numValue());
            case STRING -> cell.setCellValue(snap.strValue());
            case BOOLEAN -> cell.setCellValue(snap.boolValue());
            case ERROR -> cell.setCellErrorValue(snap.errValue());
            case FORMULA -> cell.setCellFormula(snap.formula());
            default -> cell.setBlank();
        }
        if (snap.style() != null) {
            cell.setCellStyle(snap.style());
        }
        if (snap.comment() != null) {
            setCellComment(wb, sheet, cell, snap.comment());
        } else if (cell.getCellComment() != null) {
            cell.removeCellComment();
        }
    }

    private static int compareCellSnapshots(CellSnapshot a, CellSnapshot b, boolean ascending) {
        boolean aBlank = (a == null) || (a.type() == CellType.BLANK);
        boolean bBlank = (b == null) || (b.type() == CellType.BLANK);
        if (aBlank && bBlank) {
            return 0;
        }
        if (aBlank) {
            return 1;
        }
        if (bBlank) {
            return -1;
        }
        int base;
        if ((a.type() == CellType.NUMERIC) && (b.type() == CellType.NUMERIC)) {
            base = Double.compare(a.numValue(), b.numValue());
        } else if ((a.type() == CellType.BOOLEAN) && (b.type() == CellType.BOOLEAN)) {
            base = Boolean.compare(a.boolValue(), b.boolValue());
        } else {
            String sa = snapshotAsSortString(a);
            String sb = snapshotAsSortString(b);
            base = sa.compareToIgnoreCase(sb);
            if (base == 0) {
                base = sa.compareTo(sb);
            }
        }
        return ascending ? base : -base;
    }

    private static String snapshotAsSortString(CellSnapshot s) {
        return switch (s.type()) {
            case NUMERIC -> Double.toString(s.numValue());
            case STRING -> nonNull(s.strValue());
            case BOOLEAN -> Boolean.toString(s.boolValue());
            case FORMULA -> nonNull(s.formula());
            default -> "";
        };
    }

    static XSSFColor parseHexColor(XSSFWorkbook wb, String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (clean.length() != 6) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex));
        }
        try {
            int rgb = Integer.parseInt(clean, 16);
            byte[] bytes = new byte[] {
                (byte) ((rgb >> 16) & 0xFF),
                (byte) ((rgb >> 8) & 0xFF),
                (byte) (rgb & 0xFF)
            };
            return new XSSFColor(bytes, wb.getStylesSource().getIndexedColors());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex), ex);
        }
    }

    private static void addPictureToSheet(
            XSSFWorkbook wb, XSSFSheet sheet, OfficeSandbox.ImageData img, JsonObject anchorObj) {
        int poiPictureType = toWorkbookPictureType(img.pictureType());
        int pictureIdx = wb.addPicture(img.bytes(), poiPictureType);

        XSSFDrawing drawing = sheet.createDrawingPatriarch();
        XSSFClientAnchor anchor = wb.getCreationHelper().createClientAnchor();

        String ref = OfficeJson.optString(anchorObj, "ref");
        String endRef = OfficeJson.optString(anchorObj, "endRef");

        int col1;
        int row1;
        if ((ref != null) && !ref.trim().isEmpty()) {
            CellReference startCell = parseCellRef(ref);
            col1 = startCell.getCol();
            row1 = startCell.getRow();
        } else {
            col1 = Math.max(0, OfficeJson.optInt(anchorObj, "col", 1) - 1);
            row1 = Math.max(0, OfficeJson.optInt(anchorObj, "row", 1) - 1);
        }
        anchor.setCol1(col1);
        anchor.setRow1(row1);

        boolean hasEndAnchor = false;
        if ((endRef != null) && !endRef.trim().isEmpty()) {
            CellReference endCell = parseCellRef(endRef);
            anchor.setCol2(endCell.getCol());
            anchor.setRow2(endCell.getRow());
            hasEndAnchor = true;
        } else if (anchorObj.has("endCol") || anchorObj.has("endRow")) {
            int col2 = Math.max(col1 + 1, OfficeJson.optInt(anchorObj, "endCol", col1 + 2));
            int row2 = Math.max(row1 + 1, OfficeJson.optInt(anchorObj, "endRow", row1 + 2));
            anchor.setCol2(col2);
            anchor.setRow2(row2);
            hasEndAnchor = true;
        }

        XSSFPicture picture = drawing.createPicture(anchor, pictureIdx);
        if (!hasEndAnchor) {
            double scaleX = OfficeJson.optDouble(anchorObj, "scaleX", 1.0);
            double scaleY = OfficeJson.optDouble(anchorObj, "scaleY", 1.0);
            picture.resize(scaleX, scaleY);
        }
    }

    private static int toWorkbookPictureType(PictureType type) {
        return switch (type) {
            case PNG -> Workbook.PICTURE_TYPE_PNG;
            case JPEG -> Workbook.PICTURE_TYPE_JPEG;
            case DIB, BMP -> Workbook.PICTURE_TYPE_DIB;
            default -> Workbook.PICTURE_TYPE_PNG;
        };
    }

    private static int parseColumnIdentifier(String colText) {
        String trimmed = colText.trim();
        try {
            int oneBased = Integer.parseInt(trimmed);
            if (oneBased >= 1) {
                return oneBased - 1;
            }
        } catch (NumberFormatException ignored) {
            // Parse as column letters (e.g. "A", "AA").
        }
        int col = CellReference.convertColStringToIndex(trimmed.toUpperCase(Locale.ROOT));
        if (col < 0) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", colText));
        }
        return col;
    }

    private static int parseColumnElement(JsonElement el) {
        if ((el != null) && el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isNumber()) {
                int oneBased = prim.getAsInt();
                if (oneBased >= 1) {
                    return oneBased - 1;
                }
            } else if (prim.isString()) {
                return parseColumnIdentifier(prim.getAsString());
            }
        }
        throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidRef", String.valueOf(el)));
    }

    private static int estimateMaxCols(JsonArray rows, JsonObject opts) {
        List<String> headers = OfficeJson.optStringList(opts, "headers");
        if (headers != null) {
            return headers.size();
        }
        int max = 0;
        for (JsonElement el : rows) {
            if ((el != null) && el.isJsonArray()) {
                max = Math.max(max, el.getAsJsonArray().size());
            } else if ((el != null) && el.isJsonObject()) {
                max = Math.max(max, el.getAsJsonObject().size());
            }
        }
        return max;
    }

    private static void autoSizeSheetColumns(XSSFSheet sheet, int startCol, int colCount) {
        for (int c = startCol; c < (startCol + colCount); c++) {
            autoSizeColumnSafe(sheet, c);
        }
    }

    private static int autoSizeAllColumnsCount(XSSFSheet sheet) {
        if (sheet.getPhysicalNumberOfRows() == 0) {
            return 0;
        }
        int maxCol = -1;
        for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
            XSSFRow row = sheet.getRow(r);
            if ((row != null) && (row.getLastCellNum() > 0)) {
                maxCol = Math.max(maxCol, row.getLastCellNum() - 1);
            }
        }
        for (int c = 0; c <= maxCol; c++) {
            autoSizeColumnSafe(sheet, c);
        }
        return Math.max(0, maxCol + 1);
    }

    private static void autoSizeAllColumns(XSSFSheet sheet) {
        autoSizeAllColumnsCount(sheet);
    }

    private static void autoSizeColumnSafe(XSSFSheet sheet, int col) {
        try {
            sheet.autoSizeColumn(col);
        } catch (RuntimeException ignored) {
            // Headless environments missing system fonts can fallback safely.
        }
    }

    private static void clearSheetRows(XSSFSheet sheet) {
        for (int i = sheet.getNumMergedRegions() - 1; i >= 0; i--) {
            sheet.removeMergedRegion(i);
        }
        for (int r = sheet.getLastRowNum(); r >= sheet.getFirstRowNum(); r--) {
            XSSFRow row = sheet.getRow(r);
            if (row != null) {
                sheet.removeRow(row);
            }
        }
    }

    private static List<String> readHeaderNames(
            Row hdrRow, int startCol, int endCol, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<String> names = new ArrayList<>(Math.max(1, endCol - startCol + 1));
        Map<String, Integer> seen = new HashMap<>();
        for (int c = startCol; c <= endCol; c++) {
            Cell cell = (hdrRow != null) ? hdrRow.getCell(c) : null;
            String raw = (cell != null) ? formatCellText(cell, formatter, evaluator).trim() : "";
            String base = raw.isEmpty() ? ("col_" + (c - startCol + 1)) : raw;
            Integer count = seen.get(base);
            if (count == null) {
                seen.put(base, 1);
                names.add(base);
            } else {
                int next = count + 1;
                seen.put(base, next);
                names.add(base + " (" + next + ")");
            }
        }
        return names;
    }

    private static List<String> readExistingHeadersRaw(XSSFRow hdrRow) {
        List<String> headers = new ArrayList<>();
        short last = hdrRow.getLastCellNum();
        if (last <= 0) {
            return headers;
        }
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        for (int c = 0; c < last; c++) {
            XSSFCell cell = hdrRow.getCell(c);
            String val = (cell != null) ? formatter.formatCellValue(cell).trim() : "";
            headers.add(val.isEmpty() ? ("col_" + (c + 1)) : val);
        }
        return headers;
    }

    private static JsonObject buildCellInfoObject(
            Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ref", new CellAddress(cell).formatAsString());
        obj.addProperty("row", cell.getRowIndex() + 1);
        obj.addProperty("col", cell.getColumnIndex() + 1);
        obj.addProperty("type", cell.getCellType().name());
        obj.add("value", readCellValueJson(cell, evaluator));
        obj.addProperty("formatted", formatCellText(cell, formatter, evaluator));
        if (cell.getCellType() == CellType.FORMULA) {
            obj.addProperty("formula", cell.getCellFormula());
        }
        if (cell.getHyperlink() != null) {
            obj.add("hyperlink", hyperlinkToJson(cell.getHyperlink()));
        }
        return obj;
    }

    private static JsonObject readStyleSummary(XSSFCellStyle style) {
        JsonObject obj = new JsonObject();
        if (style == null) {
            return obj;
        }
        XSSFFont font = style.getFont();
        if (font != null) {
            obj.addProperty("fontName", font.getFontName());
            obj.addProperty("fontSize", font.getFontHeightInPoints());
            obj.addProperty("bold", font.getBold());
            obj.addProperty("italic", font.getItalic());
            obj.addProperty("strikeout", font.getStrikeout());
            if (font.getXSSFColor() != null) {
                String hex = colorToHex(font.getXSSFColor());
                if (hex != null) {
                    obj.addProperty("fontColor", hex);
                }
            }
        }
        if (style.getFillPattern() == FillPatternType.SOLID_FOREGROUND) {
            XSSFColor bg = style.getFillForegroundXSSFColor();
            String hex = colorToHex(bg);
            if (hex != null) {
                obj.addProperty("fillColor", hex);
            }
        }
        obj.addProperty("align", style.getAlignment().name().toLowerCase(Locale.ROOT));
        obj.addProperty("verticalAlign", style.getVerticalAlignment().name().toLowerCase(Locale.ROOT));
        obj.addProperty("wrapText", style.getWrapText());
        String df = style.getDataFormatString();
        if (df != null) {
            obj.addProperty("numberFormat", df);
        }
        return obj;
    }

    private static String colorToHex(XSSFColor color) {
        if (color == null) {
            return null;
        }
        byte[] rgb = color.getRGB();
        if ((rgb != null) && (rgb.length >= 3)) {
            return String.format(Locale.ROOT, "#%02X%02X%02X", rgb[0] & 0xFF, rgb[1] & 0xFF, rgb[2] & 0xFF);
        }
        return null;
    }

    private static JsonArray sheetSummaryArray(Workbook wb) {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < wb.getNumberOfSheets(); i++) {
            Sheet sheet = wb.getSheetAt(i);
            JsonObject sObj = new JsonObject();
            sObj.addProperty("index", i);
            sObj.addProperty("name", sheet.getSheetName());
            int physical = sheet.getPhysicalNumberOfRows();
            sObj.addProperty("rowCount", (physical == 0) ? 0 : (sheet.getLastRowNum() + 1));
            sObj.addProperty("physicalRowCount", physical);
            sObj.addProperty("firstRow", (physical == 0) ? 0 : (sheet.getFirstRowNum() + 1));
            sObj.addProperty("lastRow", (physical == 0) ? 0 : (sheet.getLastRowNum() + 1));
            int maxCols = 0;
            if (physical > 0) {
                for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
                    Row row = sheet.getRow(r);
                    if ((row != null) && (row.getLastCellNum() > 0)) {
                        maxCols = Math.max(maxCols, row.getLastCellNum());
                    }
                }
            }
            sObj.addProperty("maxColumns", maxCols);
            sObj.addProperty("mergedRegionCount", sheet.getNumMergedRegions());
            sObj.addProperty("hidden", wb.isSheetHidden(i));
            sObj.addProperty("visibility", wb.getSheetVisibility(i).name().toLowerCase(Locale.ROOT));
            arr.add(sObj);
        }
        return arr;
    }

    private static JsonArray mergedRegionsJson(Sheet sheet) {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < sheet.getNumMergedRegions(); i++) {
            arr.add(sheet.getMergedRegion(i).formatAsString());
        }
        return arr;
    }

    private static void applyWorkbookProperties(XSSFWorkbook wb, JsonObject props) {
        if (props == null) {
            return;
        }
        POIXMLProperties.CoreProperties core = wb.getProperties().getCoreProperties();
        String title = OfficeJson.optString(props, "title");
        if (title != null) {
            core.setTitle(title);
        }
        String subject = OfficeJson.optString(props, "subject");
        if (subject != null) {
            core.setSubjectProperty(subject);
        }
        String creator = OfficeJson.optString(props, "creator", OfficeJson.optString(props, "author"));
        if (creator != null) {
            core.setCreator(creator);
        }
        String keywords = OfficeJson.optString(props, "keywords");
        if (keywords != null) {
            core.setKeywords(keywords);
        }
        String description = OfficeJson.optString(props, "description");
        if (description != null) {
            core.setDescription(description);
        }
        String category = OfficeJson.optString(props, "category");
        if (category != null) {
            core.setCategory(category);
        }
    }

    private static JsonObject readWorkbookProperties(Workbook wb) {
        JsonObject out = new JsonObject();
        if (wb instanceof XSSFWorkbook xwb) {
            POIXMLProperties.CoreProperties core = xwb.getProperties().getCoreProperties();
            out.addProperty("title", nonNull(core.getTitle()));
            out.addProperty("subject", nonNull(core.getSubject()));
            out.addProperty("creator", nonNull(core.getCreator()));
            out.addProperty("keywords", nonNull(core.getKeywords()));
            out.addProperty("description", nonNull(core.getDescription()));
            out.addProperty("category", nonNull(core.getCategory()));
        } else if (wb instanceof HSSFWorkbook hwb) {
            SummaryInformation si = hwb.getSummaryInformation();
            DocumentSummaryInformation dsi = hwb.getDocumentSummaryInformation();
            out.addProperty("title", (si != null) ? nonNull(si.getTitle()) : "");
            out.addProperty("subject", (si != null) ? nonNull(si.getSubject()) : "");
            out.addProperty("creator", (si != null) ? nonNull(si.getAuthor()) : "");
            out.addProperty("keywords", (si != null) ? nonNull(si.getKeywords()) : "");
            out.addProperty("description", (si != null) ? nonNull(si.getComments()) : "");
            out.addProperty("category", (dsi != null) ? nonNull(dsi.getCategory()) : "");
        }
        return out;
    }

    private static String nonNull(String s) {
        return (s != null) ? s : "";
    }

    // ---- CSV Helpers ----

    private static Charset resolveCharset(String name) {
        String target = ((name == null) || name.trim().isEmpty()) ? "UTF-8" : name.trim();
        try {
            return Charset.forName(target);
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidCharset", target), ex);
        }
    }

    private static String escapeCsvField(String value, char delimiter) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = (value.indexOf(delimiter) >= 0)
                || (value.indexOf('"') >= 0)
                || (value.indexOf('\n') >= 0)
                || (value.indexOf('\r') >= 0);
        if (!needsQuotes) {
            return value;
        }
        StringBuilder sb = new StringBuilder(value.length() + 4);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"') {
                sb.append("\"\"");
            } else {
                sb.append(ch);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static List<List<String>> parseCsvFile(Path csvFile, Charset charset, char delimiter) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(csvFile), charset))) {
            List<String> currentRow = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            boolean inQuotes = false;
            boolean atFieldStart = true;
            boolean sawAnyCharInRow = false;
            boolean firstChar = true;

            int chInt;
            while ((chInt = reader.read()) != -1) {
                char ch = (char) chInt;
                if (firstChar) {
                    firstChar = false;
                    if (ch == '\uFEFF') {
                        continue;
                    }
                }
                if (inQuotes) {
                    if (ch == '"') {
                        reader.mark(1);
                        int next = reader.read();
                        if (next == '"') {
                            field.append('"');
                        } else {
                            inQuotes = false;
                            if (next != -1) {
                                reader.reset();
                            }
                        }
                    } else {
                        field.append(ch);
                    }
                    sawAnyCharInRow = true;
                } else {
                    if (atFieldStart && (ch == '"')) {
                        inQuotes = true;
                        atFieldStart = false;
                        sawAnyCharInRow = true;
                    } else if (ch == delimiter) {
                        currentRow.add(field.toString());
                        field.setLength(0);
                        atFieldStart = true;
                        sawAnyCharInRow = true;
                    } else if ((ch == '\r') || (ch == '\n')) {
                        if (ch == '\r') {
                            reader.mark(1);
                            int next = reader.read();
                            if ((next != '\n') && (next != -1)) {
                                reader.reset();
                            }
                        }
                        currentRow.add(field.toString());
                        field.setLength(0);
                        rows.add(currentRow);
                        if (rows.size() > MAX_CSV_ROWS) {
                            throw new IOException(OfficeI18n.get("office.excel.csvLimitExceeded", MAX_CSV_ROWS));
                        }
                        currentRow = new ArrayList<>();
                        atFieldStart = true;
                        sawAnyCharInRow = false;
                    } else {
                        field.append(ch);
                        atFieldStart = false;
                        sawAnyCharInRow = true;
                    }
                }
            }
            if (sawAnyCharInRow || !currentRow.isEmpty()) {
                currentRow.add(field.toString());
                rows.add(currentRow);
                if (rows.size() > MAX_CSV_ROWS) {
                    throw new IOException(OfficeI18n.get("office.excel.csvLimitExceeded", MAX_CSV_ROWS));
                }
            }
        }
        return rows;
    }

    private static void setCsvCellValue(XSSFCell cell, String text, boolean parseNumbers) {
        if ((text == null) || text.isEmpty()) {
            cell.setBlank();
            return;
        }
        if (parseNumbers) {
            if ("true".equalsIgnoreCase(text)) {
                cell.setCellValue(true);
                return;
            }
            if ("false".equalsIgnoreCase(text)) {
                cell.setCellValue(false);
                return;
            }
            if (text.matches("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?")) {
                try {
                    double num = Double.parseDouble(text);
                    if (Double.isFinite(num)) {
                        cell.setCellValue(num);
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // Keep as string value.
                }
            }
        }
        cell.setCellValue(text);
    }

    // ---- Style Deduplication Cache ----

    private static final class StyleCache {

        private final XSSFWorkbook wb_;
        private final DataFormat dataFormat_;
        private final Map<String, XSSFCellStyle> styleMap_ = new LinkedHashMap<>();
        private final Map<String, XSSFFont> fontMap_ = new LinkedHashMap<>();

        private StyleCache(XSSFWorkbook wb) {
            wb_ = wb;
            dataFormat_ = wb.createDataFormat();
        }

        private XSSFCellStyle getOrCreate(CellStyle base, JsonObject spec) {
            short baseIdx = (base != null) ? base.getIndex() : 0;
            String key = baseIdx + "|" + canonicalKey(spec);
            XSSFCellStyle cached = styleMap_.get(key);
            if (cached != null) {
                return cached;
            }

            XSSFCellStyle style = wb_.createCellStyle();
            if (base != null) {
                style.cloneStyleFrom(base);
            }
            applyFont(style, base, spec);
            applyFill(style, spec);
            applyAlignment(style, spec);
            applyFormat(style, spec);
            applyBorders(style, spec);

            styleMap_.put(key, style);
            return style;
        }

        private void applyFont(XSSFCellStyle style, CellStyle base, JsonObject spec) {
            boolean hasFontProp = spec.has("fontName") || spec.has("fontSize") || spec.has("bold")
                    || spec.has("italic") || spec.has("underline") || spec.has("strikeout")
                    || spec.has("strike") || spec.has("fontColor") || spec.has("color");
            if (!hasFontProp) {
                return;
            }
            Font baseFont = (base != null) ? wb_.getFontAt(base.getFontIndex()) : null;
            String fontName = OfficeJson.optString(spec, "fontName",
                    (baseFont != null) ? baseFont.getFontName() : XSSFFont.DEFAULT_FONT_NAME);
            double fontSize = OfficeJson.optDouble(spec, "fontSize",
                    (baseFont != null) ? baseFont.getFontHeightInPoints() : XSSFFont.DEFAULT_FONT_SIZE);
            boolean bold = OfficeJson.optBoolean(spec, "bold", (baseFont != null) && baseFont.getBold());
            boolean italic = OfficeJson.optBoolean(spec, "italic", (baseFont != null) && baseFont.getItalic());
            boolean strike = spec.has("strikeout")
                    ? OfficeJson.optBoolean(spec, "strikeout", false)
                    : (spec.has("strike")
                            ? OfficeJson.optBoolean(spec, "strike", false)
                            : ((baseFont != null) && baseFont.getStrikeout()));

            FontUnderline underline = (baseFont != null)
                    ? FontUnderline.valueOf(baseFont.getUnderline())
                    : FontUnderline.NONE;
            if (spec.has("underline")) {
                JsonElement uEl = spec.get("underline");
                if (uEl.isJsonPrimitive() && uEl.getAsJsonPrimitive().isBoolean()) {
                    underline = uEl.getAsBoolean() ? FontUnderline.SINGLE : FontUnderline.NONE;
                } else if (uEl.isJsonPrimitive() && uEl.getAsJsonPrimitive().isString()) {
                    underline = switch (uEl.getAsString().trim().toLowerCase(Locale.ROOT)) {
                        case "single" -> FontUnderline.SINGLE;
                        case "double" -> FontUnderline.DOUBLE;
                        default -> FontUnderline.NONE;
                    };
                }
            }

            String colorHex = OfficeJson.optString(spec, "fontColor", OfficeJson.optString(spec, "color"));
            if ((colorHex == null) && (baseFont instanceof XSSFFont xf) && (xf.getXSSFColor() != null)) {
                colorHex = colorToHex(xf.getXSSFColor());
            }

            String fontKey = fontName + "|" + fontSize + "|" + bold + "|" + italic + "|"
                    + strike + "|" + underline + "|" + colorHex;
            XSSFFont font = fontMap_.get(fontKey);
            if (font == null) {
                font = wb_.createFont();
                font.setFontName(fontName);
                font.setFontHeight(fontSize);
                font.setBold(bold);
                font.setItalic(italic);
                font.setStrikeout(strike);
                font.setUnderline(underline);
                if (colorHex != null) {
                    font.setColor(toXssfColor(colorHex));
                }
                fontMap_.put(fontKey, font);
            }
            style.setFont(font);
        }

        private void applyFill(XSSFCellStyle style, JsonObject spec) {
            String fillHex = OfficeJson.optString(spec, "fillColor", OfficeJson.optString(spec, "backgroundColor"));
            if ((fillHex != null) && !fillHex.trim().isEmpty()) {
                style.setFillForegroundColor(toXssfColor(fillHex));
                style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
        }

        private static void applyAlignment(XSSFCellStyle style, JsonObject spec) {
            String align = OfficeJson.optString(spec, "align");
            if (align != null) {
                style.setAlignment(switch (align.trim().toLowerCase(Locale.ROOT)) {
                    case "left" -> HorizontalAlignment.LEFT;
                    case "center" -> HorizontalAlignment.CENTER;
                    case "right" -> HorizontalAlignment.RIGHT;
                    case "justify" -> HorizontalAlignment.JUSTIFY;
                    case "fill" -> HorizontalAlignment.FILL;
                    default -> HorizontalAlignment.GENERAL;
                });
            }
            String vAlign = OfficeJson.optString(spec, "verticalAlign", OfficeJson.optString(spec, "valign"));
            if (vAlign != null) {
                style.setVerticalAlignment(switch (vAlign.trim().toLowerCase(Locale.ROOT)) {
                    case "top" -> VerticalAlignment.TOP;
                    case "center", "middle" -> VerticalAlignment.CENTER;
                    case "justify" -> VerticalAlignment.JUSTIFY;
                    default -> VerticalAlignment.BOTTOM;
                });
            }
            Boolean wrap = OfficeJson.optBoolean(spec, "wrapText");
            if (wrap != null) {
                style.setWrapText(wrap.booleanValue());
            }
        }

        private void applyFormat(XSSFCellStyle style, JsonObject spec) {
            String nf = OfficeJson.optString(spec, "numberFormat", OfficeJson.optString(spec, "format"));
            if ((nf != null) && !nf.isEmpty()) {
                style.setDataFormat(dataFormat_.getFormat(nf));
            }
        }

        private void applyBorders(XSSFCellStyle style, JsonObject spec) {
            if (!spec.has("border")) {
                return;
            }
            JsonElement borderEl = spec.get("border");
            if (borderEl.isJsonPrimitive()) {
                if (borderEl.getAsJsonPrimitive().isBoolean()) {
                    BorderStyle bs = borderEl.getAsBoolean() ? BorderStyle.THIN : BorderStyle.NONE;
                    setAllBorders(style, bs, null);
                } else if (borderEl.getAsJsonPrimitive().isString()) {
                    setAllBorders(style, parseBorderStyle(borderEl.getAsString()), null);
                }
            } else if (borderEl.isJsonObject()) {
                JsonObject bObj = borderEl.getAsJsonObject();
                String globalColor = OfficeJson.optString(bObj, "color");
                BorderStyle globalStyle = bObj.has("style")
                        ? parseBorderStyle(OfficeJson.optString(bObj, "style"))
                        : null;
                if (globalStyle != null) {
                    setAllBorders(style, globalStyle, globalColor);
                }
                if (bObj.has("top")) {
                    BorderStyle bs = parseBorderSide(bObj.get("top"));
                    style.setBorderTop(bs);
                    if (globalColor != null) {
                        style.setTopBorderColor(toXssfColor(globalColor));
                    }
                }
                if (bObj.has("bottom")) {
                    BorderStyle bs = parseBorderSide(bObj.get("bottom"));
                    style.setBorderBottom(bs);
                    if (globalColor != null) {
                        style.setBottomBorderColor(toXssfColor(globalColor));
                    }
                }
                if (bObj.has("left")) {
                    BorderStyle bs = parseBorderSide(bObj.get("left"));
                    style.setBorderLeft(bs);
                    if (globalColor != null) {
                        style.setLeftBorderColor(toXssfColor(globalColor));
                    }
                }
                if (bObj.has("right")) {
                    BorderStyle bs = parseBorderSide(bObj.get("right"));
                    style.setBorderRight(bs);
                    if (globalColor != null) {
                        style.setRightBorderColor(toXssfColor(globalColor));
                    }
                }
            }
        }

        private void setAllBorders(XSSFCellStyle style, BorderStyle bs, String colorHex) {
            style.setBorderTop(bs);
            style.setBorderBottom(bs);
            style.setBorderLeft(bs);
            style.setBorderRight(bs);
            if ((colorHex != null) && !colorHex.trim().isEmpty()) {
                XSSFColor col = toXssfColor(colorHex);
                style.setTopBorderColor(col);
                style.setBottomBorderColor(col);
                style.setLeftBorderColor(col);
                style.setRightBorderColor(col);
            }
        }

        private static BorderStyle parseBorderSide(JsonElement el) {
            if ((el == null) || el.isJsonNull()) {
                return BorderStyle.NONE;
            }
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
                return el.getAsBoolean() ? BorderStyle.THIN : BorderStyle.NONE;
            }
            return parseBorderStyle(el.getAsString());
        }

        private static BorderStyle parseBorderStyle(String name) {
            if (name == null) {
                return BorderStyle.THIN;
            }
            return switch (name.trim().toLowerCase(Locale.ROOT)) {
                case "none" -> BorderStyle.NONE;
                case "medium" -> BorderStyle.MEDIUM;
                case "thick" -> BorderStyle.THICK;
                case "dashed" -> BorderStyle.DASHED;
                case "dotted" -> BorderStyle.DOTTED;
                case "double" -> BorderStyle.DOUBLE;
                default -> BorderStyle.THIN;
            };
        }

        private XSSFColor toXssfColor(String hex) {
            String clean = hex.trim();
            if (clean.startsWith("#")) {
                clean = clean.substring(1);
            }
            if (clean.length() != 6) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex));
            }
            try {
                int rgb = Integer.parseInt(clean, 16);
                byte[] bytes = new byte[] {
                    (byte) ((rgb >> 16) & 0xFF),
                    (byte) ((rgb >> 8) & 0xFF),
                    (byte) (rgb & 0xFF)
                };
                return new XSSFColor(bytes, wb_.getStylesSource().getIndexedColors());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex), ex);
            }
        }

        private static String canonicalKey(JsonObject spec) {
            List<String> keys = new ArrayList<>(spec.keySet());
            keys.sort(String::compareTo);
            JsonObject sorted = new JsonObject();
            for (String k : keys) {
                sorted.add(k, spec.get(k));
            }
            return OfficeJson.toCompactJson(sorted);
        }
    }
}
