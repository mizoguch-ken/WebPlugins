package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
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
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Footer;
import org.apache.poi.ss.usermodel.Header;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFShapeContainer;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;
import org.apache.poi.xwpf.usermodel.IBody;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;

/**
 * Sandboxed template inspection and rendering engine supporting {@code .xlsx}, {@code .xlsm},
 * {@code .docx}, {@code .docm}, {@code .pptx}, and {@code .pptm} templates with scalar/nested
 * ({@code {{customer.name}}}), repeating row ({@code {{items[].name}}}), loop variables
 * ({@code $index}, {@code $index0}, {@code $count}), formatting pipes ({@code | number:#,##0.00},
 * {@code | percent:1}, {@code | upper}, {@code | lower}, {@code | trim}, {@code | default:N/A}),
 * conditionals ({@code {{#if}}}/{@code {{#unless}}}), and Word image ({@code {{@logo}}}) placeholders.
 */
final class TemplateEngine {

    static final int MAX_TEMPLATE_ROWS = 50_000;

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*}}");
    private static final Pattern SINGLE_PLACEHOLDER_PATTERN = Pattern.compile("^\\{\\{\\s*([^{}]+?)\\s*}}$");
    private static final Pattern INDEX_SEGMENT_PATTERN = Pattern.compile("^([^\\[\\]]+)\\[(\\d+)]$");
    private static final Pattern INLINE_COND_PATTERN = Pattern.compile(
            "\\{\\{\\s*#(if|unless)\\s+([^{}]+?)\\s*}}((?:(?!\\{\\{\\s*#(?:if|unless)\\b).)*?)\\{\\{\\s*/\\1\\s*}}",
            Pattern.DOTALL);
    private static final Pattern BLOCK_COND_START = Pattern.compile("^\\s*\\{\\{\\s*#(if|unless)\\s+([^{}]+?)\\s*}}\\s*$");
    private static final Pattern BLOCK_COND_ELSE = Pattern.compile("^\\s*\\{\\{\\s*else\\s*}}\\s*$");
    private static final Pattern BLOCK_COND_END = Pattern.compile("^\\s*\\{\\{\\s*/(if|unless)\\s*}}\\s*$");
    private static final Pattern RANGE_FORMULA_PATTERN =
            Pattern.compile("(\\$?[A-Z]{1,3})(\\$?)(\\d+):(\\$?[A-Z]{1,3})(\\$?)(\\d+)(?![A-Za-z0-9_(])");
    private static final Pattern CELL_REF_FORMULA_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_])(\\$?[A-Z]{1,3})(\\$?)(\\d+)(?![A-Za-z0-9_(])");

    private final Office owner_;

    TemplateEngine(Office owner) {
        owner_ = owner;
    }

    JsonObject inspectPlaceholders(String templatePath) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, templatePath, "xlsx", "xlsm", "docx", "docm", "pptx", "pptm");
        String ext = OfficeSandbox.extensionOf(file);

        return OfficeClassLoader.runIO(() -> {
            Set<String> scalarKeys = new LinkedHashSet<>();
            Map<String, Set<String>> arrayFields = new LinkedHashMap<>();
            Set<String> imageKeys = new LinkedHashSet<>();

            switch (ext) {
                case "xlsx", "xlsm" -> inspectExcelPlaceholders(file, scalarKeys, arrayFields, imageKeys);
                case "docx", "docm" -> inspectWordPlaceholders(file, scalarKeys, arrayFields, imageKeys);
                case "pptx", "pptm" -> inspectPptxPlaceholders(file, scalarKeys, arrayFields, imageKeys);
                default -> throw new IllegalArgumentException(
                        OfficeI18n.get("office.template.unsupportedFormat", templatePath));
            }

            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("format", ext);

            JsonArray placeholdersArr = new JsonArray();
            scalarKeys.forEach(placeholdersArr::add);
            out.add("placeholders", placeholdersArr);

            JsonObject arraysObj = new JsonObject();
            for (Map.Entry<String, Set<String>> entry : arrayFields.entrySet()) {
                JsonArray fieldsArr = new JsonArray();
                entry.getValue().forEach(fieldsArr::add);
                arraysObj.add(entry.getKey(), fieldsArr);
            }
            out.add("arrays", arraysObj);

            JsonArray imagesArr = new JsonArray();
            imageKeys.forEach(imagesArr::add);
            out.add("images", imagesArr);
            return out;
        });
    }

    JsonObject render(String templatePath, String outputPath, String dataJson, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, templatePath, "xlsx", "xlsm", "docx", "docm", "pptx", "pptm");
        String ext = OfficeSandbox.extensionOf(file);
        return switch (ext) {
            case "xlsx", "xlsm" -> renderExcel(templatePath, outputPath, dataJson, optionsJson);
            case "docx", "docm" -> renderWord(templatePath, outputPath, dataJson, optionsJson);
            case "pptx", "pptm" -> renderPptx(templatePath, outputPath, dataJson, optionsJson);
            default -> throw new IllegalArgumentException(
                    OfficeI18n.get("office.template.unsupportedFormat", templatePath));
        };
    }

    JsonObject renderExcel(String templatePath, String outputPath, String dataJson, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path templateFile = OfficeSandbox.resolveReadFile(webPath, templatePath, "xlsx", "xlsm");
        Path outFile = OfficeSandbox.resolveWriteFile(webPath, outputPath, "xlsx", "xlsm");
        String outExt = OfficeSandbox.extensionOf(outFile);
        JsonObject data = OfficeJson.parseOptionalObject(dataJson, OfficeI18n.get("office.ctx.templateData"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        boolean removeEmptyRepeat = OfficeJson.optBoolean(opts, "removeEmptyRepeatRow", true);
        boolean evaluateFormulas = OfficeJson.optBoolean(opts, "evaluateFormulas", true);
        Map<String, Map<Integer, String>> explicitTables = parseExplicitExcelTables(opts);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(templateFile);
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                if ("xlsm".equals(outExt) && (wb.getWorkbookType() != XSSFWorkbookType.XLSM)) {
                    wb.setWorkbookType(XSSFWorkbookType.XLSM);
                } else if ("xlsx".equals(outExt) && (wb.getWorkbookType() == XSSFWorkbookType.XLSM)) {
                    wb.setWorkbookType(XSSFWorkbookType.XLSX);
                }
                int[] stats = { 0, 0 }; // [replacements, expandedRows]

                for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                    XSSFSheet sheet = wb.getSheetAt(s);
                    Map<Integer, String> sheetExplicit = explicitTables.getOrDefault(
                            sheet.getSheetName(), explicitTables.get("*"));
                    expandExcelSheetRepeats(sheet, data, sheetExplicit, removeEmptyRepeat, stats);
                    processExcelBlockConditionals(sheet, data);
                    replaceExcelSheetScalars(sheet, data, stats);
                    replaceExcelHeaderFooter(sheet, data, stats);
                }

                if (evaluateFormulas) {
                    ExcelEngine.evaluateAllSafe(wb);
                }
                OfficeSandbox.atomicWrite(outFile, wb::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("format", outExt);
                out.addProperty("templatePath", OfficeSandbox.relativeDisplayPath(webPath, templateFile));
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, outFile));
                out.addProperty("replacementCount", stats[0]);
                out.addProperty("expandedRows", stats[1]);
                return out;
            }
        });
    }

    JsonObject renderWord(String templatePath, String outputPath, String dataJson, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path templateFile = OfficeSandbox.resolveReadFile(webPath, templatePath, "docx", "docm");
        Path outFile = OfficeSandbox.resolveWriteFile(webPath, outputPath, "docx", "docm");
        String outExt = OfficeSandbox.extensionOf(outFile);
        JsonObject data = OfficeJson.parseOptionalObject(dataJson, OfficeI18n.get("office.ctx.templateData"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        boolean removeEmptyRepeat = OfficeJson.optBoolean(opts, "removeEmptyRepeatRow", true);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(templateFile);
                    XWPFDocument doc = new XWPFDocument(in)) {
                int[] stats = { 0, 0, 0 }; // [replacements, expandedRows, imagesInserted]

                // 1. Expand repeating table rows in body, headers, and footers.
                for (XWPFTable table : doc.getTables()) {
                    expandWordTableRepeats(table, data, removeEmptyRepeat, webPath, stats);
                }
                for (XWPFHeader header : doc.getHeaderList()) {
                    for (XWPFTable table : header.getTables()) {
                        expandWordTableRepeats(table, data, removeEmptyRepeat, webPath, stats);
                    }
                }
                for (XWPFFooter footer : doc.getFooterList()) {
                    for (XWPFTable table : footer.getTables()) {
                        expandWordTableRepeats(table, data, removeEmptyRepeat, webPath, stats);
                    }
                }

                // 2. Process block conditionals (#if/#unless) across Word paragraphs.
                processWordBlockConditionals(doc, data);
                for (XWPFHeader header : doc.getHeaderList()) {
                    processWordParagraphConditionals(header, data);
                }
                for (XWPFFooter footer : doc.getFooterList()) {
                    processWordParagraphConditionals(footer, data);
                }

                // 3. Replace image and scalar/nested placeholders across entire document.
                renderWordBody(doc, data, null, webPath, stats);
                for (XWPFHeader header : doc.getHeaderList()) {
                    renderWordBody(header, data, null, webPath, stats);
                }
                for (XWPFFooter footer : doc.getFooterList()) {
                    renderWordBody(footer, data, null, webPath, stats);
                }

                OfficeSandbox.atomicWrite(outFile, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("format", outExt);
                out.addProperty("templatePath", OfficeSandbox.relativeDisplayPath(webPath, templateFile));
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, outFile));
                out.addProperty("replacementCount", stats[0]);
                out.addProperty("expandedRows", stats[1]);
                out.addProperty("imagesInserted", stats[2]);
                return out;
            }
        });
    }

    JsonObject renderPptx(String templatePath, String outputPath, String dataJson, String optionsJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path templateFile = OfficeSandbox.resolveReadFile(webPath, templatePath, "pptx", "pptm");
        Path outFile = OfficeSandbox.resolveWriteFile(webPath, outputPath, "pptx", "pptm");
        String outExt = OfficeSandbox.extensionOf(outFile);
        JsonObject data = OfficeJson.parseOptionalObject(dataJson, OfficeI18n.get("office.ctx.templateData"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        boolean removeEmptyRepeat = OfficeJson.optBoolean(opts, "removeEmptyRepeatRow", true);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(templateFile);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int[] stats = { 0, 0 }; // [replacements, expandedRows]

                for (XSLFSlide slide : ppt.getSlides()) {
                    renderPptxContainer(slide, data, removeEmptyRepeat, stats);
                    XSLFNotes notes = slide.getNotes();
                    if (notes != null) {
                        renderPptxContainer(notes, data, removeEmptyRepeat, stats);
                    }
                }

                OfficeSandbox.atomicWrite(outFile, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("format", outExt);
                out.addProperty("templatePath", OfficeSandbox.relativeDisplayPath(webPath, templateFile));
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, outFile));
                out.addProperty("replacementCount", stats[0]);
                out.addProperty("expandedRows", stats[1]);
                return out;
            }
        });
    }

    // ---- Placeholder Inspection ----

    private static void inspectExcelPlaceholders(
            Path file, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) throws IOException {
        try (InputStream in = Files.newInputStream(file);
                XSSFWorkbook wb = new XSSFWorkbook(in)) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                XSSFSheet sheet = wb.getSheetAt(s);
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            scanTextPlaceholders(cell.getStringCellValue(), scalars, arrays, images);
                        }
                    }
                }
                Header h = sheet.getHeader();
                if (h != null) {
                    scanTextPlaceholders(h.getLeft(), scalars, arrays, images);
                    scanTextPlaceholders(h.getCenter(), scalars, arrays, images);
                    scanTextPlaceholders(h.getRight(), scalars, arrays, images);
                }
                Footer f = sheet.getFooter();
                if (f != null) {
                    scanTextPlaceholders(f.getLeft(), scalars, arrays, images);
                    scanTextPlaceholders(f.getCenter(), scalars, arrays, images);
                    scanTextPlaceholders(f.getRight(), scalars, arrays, images);
                }
            }
        }
    }

    private static void inspectWordPlaceholders(
            Path file, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) throws IOException {
        try (InputStream in = Files.newInputStream(file);
                XWPFDocument doc = new XWPFDocument(in)) {
            inspectWordBodyPlaceholders(doc, scalars, arrays, images);
            for (XWPFHeader hdr : doc.getHeaderList()) {
                inspectWordBodyPlaceholders(hdr, scalars, arrays, images);
            }
            for (XWPFFooter ftr : doc.getFooterList()) {
                inspectWordBodyPlaceholders(ftr, scalars, arrays, images);
            }
        }
    }

    private static void inspectWordBodyPlaceholders(
            IBody body, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) {
        for (XWPFParagraph p : body.getParagraphs()) {
            scanTextPlaceholders(p.getText(), scalars, arrays, images);
        }
        for (XWPFTable table : body.getTables()) {
            for (XWPFTableRow row : table.getRows()) {
                for (XWPFTableCell cell : row.getTableCells()) {
                    inspectWordBodyPlaceholders(cell, scalars, arrays, images);
                }
            }
        }
    }

    private static void inspectPptxPlaceholders(
            Path file, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) throws IOException {
        try (InputStream in = Files.newInputStream(file);
                XMLSlideShow ppt = new XMLSlideShow(in)) {
            for (XSLFSlide slide : ppt.getSlides()) {
                inspectPptxContainerPlaceholders(slide, scalars, arrays, images);
                XSLFNotes notes = slide.getNotes();
                if (notes != null) {
                    inspectPptxContainerPlaceholders(notes, scalars, arrays, images);
                }
            }
        }
    }

    private static void inspectPptxContainerPlaceholders(
            XSLFShapeContainer container,
            Set<String> scalars,
            Map<String, Set<String>> arrays,
            Set<String> images) {
        for (XSLFShape shape : container.getShapes()) {
            if (shape instanceof XSLFTextShape ts) {
                for (XSLFTextParagraph p : ts.getTextParagraphs()) {
                    scanTextPlaceholders(p.getText(), scalars, arrays, images);
                }
            } else if (shape instanceof XSLFGroupShape group) {
                inspectPptxContainerPlaceholders(group, scalars, arrays, images);
            } else if (shape instanceof XSLFTable table) {
                for (XSLFTableRow row : table.getRows()) {
                    for (XSLFTableCell cell : row.getCells()) {
                        for (XSLFTextParagraph p : cell.getTextParagraphs()) {
                            scanTextPlaceholders(p.getText(), scalars, arrays, images);
                        }
                    }
                }
            }
        }
    }

    private static void scanTextPlaceholders(
            String text, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) {
        if ((text == null) || text.isEmpty()) {
            return;
        }
        Matcher m = PLACEHOLDER_PATTERN.matcher(text);
        while (m.find()) {
            String raw = m.group(1).trim();
            if (raw.equals("else") || raw.equals("/if") || raw.equals("/unless")) {
                continue;
            }
            if (raw.startsWith("#if ") || raw.startsWith("#unless ")) {
                String cond = raw.startsWith("#if ") ? raw.substring(4).trim() : raw.substring(8).trim();
                String lhs = extractConditionKey(cond);
                if (!lhs.isEmpty()) {
                    recordPlaceholderKey(lhs, scalars, arrays, images);
                }
                continue;
            }
            if (raw.startsWith("@")) {
                String imgKey = splitPipeExpr(raw.substring(1).trim()).baseExpr();
                if (!imgKey.isEmpty()) {
                    images.add(imgKey);
                }
            } else {
                String expr = splitPipeExpr(raw).baseExpr();
                recordPlaceholderKey(expr, scalars, arrays, images);
            }
        }
    }

    private static String extractConditionKey(String cond) {
        String trimmed = cond.trim();
        for (String op : List.of("==", "!=", ">=", "<=", ">", "<")) {
            int pos = trimmed.indexOf(op);
            if (pos > 0) {
                return splitPipeExpr(trimmed.substring(0, pos).trim()).baseExpr();
            }
        }
        return splitPipeExpr(trimmed).baseExpr();
    }

    private static void recordPlaceholderKey(
            String expr, Set<String> scalars, Map<String, Set<String>> arrays, Set<String> images) {
        if (expr.isEmpty() || "$index".equals(expr) || "$index0".equals(expr) || "$count".equals(expr)) {
            return;
        }
        if (expr.startsWith("@")) {
            String imgKey = expr.substring(1).trim();
            if (!imgKey.isEmpty()) {
                images.add(imgKey);
            }
            return;
        }
        int arrPos = expr.indexOf("[]");
        if (arrPos > 0) {
            String arrayKey = expr.substring(0, arrPos).trim();
            String tail = expr.substring(arrPos + 2).trim();
            if (tail.startsWith(".")) {
                tail = tail.substring(1).trim();
            }
            Set<String> fields = arrays.computeIfAbsent(arrayKey, k -> new LinkedHashSet<>());
            if (!tail.isEmpty() && !"$index".equals(tail) && !"$index0".equals(tail) && !"$count".equals(tail)) {
                fields.add(tail);
            }
        } else {
            scalars.add(expr);
        }
    }

    // ---- Excel Rendering ----

    private static Map<String, Map<Integer, String>> parseExplicitExcelTables(JsonObject opts) {
        Map<String, Map<Integer, String>> result = new HashMap<>();
        JsonArray tables = OfficeJson.optArray(opts, "tables");
        if (tables == null) {
            return result;
        }
        for (int i = 0; i < tables.size(); i++) {
            JsonElement el = tables.get(i);
            if ((el == null) || !el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String sheet = OfficeJson.optString(obj, "sheet", "*");
            int templateRow = OfficeJson.optInt(obj, "templateRow", -1);
            String key = OfficeJson.requireString(obj, "key");
            if (templateRow >= 1) {
                result.computeIfAbsent(sheet, k -> new HashMap<>()).put(templateRow - 1, key);
            }
        }
        return result;
    }

    private static void expandExcelSheetRepeats(
            XSSFSheet sheet,
            JsonObject data,
            Map<Integer, String> sheetExplicit,
            boolean removeEmptyRepeat,
            int[] stats) throws IOException {
        if (sheet.getPhysicalNumberOfRows() == 0) {
            return;
        }
        Map<Integer, String> repeatRows = new LinkedHashMap<>();
        if (sheetExplicit != null) {
            repeatRows.putAll(sheetExplicit);
        }
        for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
            XSSFRow row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            String detected = detectArrayKeyInExcelRow(row);
            if (detected != null) {
                repeatRows.putIfAbsent(r, detected);
            }
        }
        if (repeatRows.isEmpty()) {
            return;
        }

        // Expand bottom-to-top so earlier template row indices remain invariant.
        List<Integer> rowIndices = new ArrayList<>(repeatRows.keySet());
        rowIndices.sort(Comparator.reverseOrder());

        for (int templateRowIdx : rowIndices) {
            XSSFRow templateRow = sheet.getRow(templateRowIdx);
            if (templateRow == null) {
                continue;
            }
            String arrayKey = repeatRows.get(templateRowIdx);
            JsonArray items = resolveArray(data, arrayKey);
            int itemCount = (items != null) ? items.size() : 0;
            if ((stats[1] + itemCount) > MAX_TEMPLATE_ROWS) {
                throw new IOException(
                        OfficeI18n.get("office.template.rowLimitExceeded", stats[1] + itemCount, MAX_TEMPLATE_ROWS));
            }

            int templateRowOneBased = templateRowIdx + 1;
            int lastRow = sheet.getLastRowNum();

            if (itemCount == 0) {
                if (removeEmptyRepeat) {
                    sheet.removeRow(templateRow);
                    if (lastRow > templateRowIdx) {
                        sheet.shiftRows(templateRowIdx + 1, lastRow, -1, true, false);
                    }
                } else {
                    renderExcelRow(templateRow, data, new LoopContext(arrayKey, null, 0, 0), stats);
                }
                continue;
            }

            int extraRows = itemCount - 1;
            if (extraRows > 0) {
                if (lastRow > templateRowIdx) {
                    sheet.shiftRows(templateRowIdx + 1, lastRow, extraRows, true, false);
                }
                expandSummaryFormulasForRow(sheet, templateRowIdx, templateRowOneBased, extraRows);

                // Find horizontal merged regions strictly on templateRowIdx to replicate on clones.
                List<CellRangeAddress> templateRowMerges = new ArrayList<>();
                for (int m = 0; m < sheet.getNumMergedRegions(); m++) {
                    CellRangeAddress mr = sheet.getMergedRegion(m);
                    if ((mr.getFirstRow() == templateRowIdx) && (mr.getLastRow() == templateRowIdx)) {
                        templateRowMerges.add(mr);
                    }
                }

                for (int i = 1; i < itemCount; i++) {
                    int targetIdx = templateRowIdx + i;
                    XSSFRow clonedRow = sheet.getRow(targetIdx);
                    if (clonedRow == null) {
                        clonedRow = sheet.createRow(targetIdx);
                    }
                    copyExcelRow(templateRow, clonedRow, templateRowOneBased, targetIdx + 1);
                    for (CellRangeAddress mr : templateRowMerges) {
                        sheet.addMergedRegion(new CellRangeAddress(
                                targetIdx, targetIdx, mr.getFirstColumn(), mr.getLastColumn()));
                    }
                }
            }

            for (int i = 0; i < itemCount; i++) {
                XSSFRow row = sheet.getRow(templateRowIdx + i);
                if (row != null) {
                    renderExcelRow(row, data, new LoopContext(arrayKey, items.get(i), i, itemCount), stats);
                    stats[1]++;
                }
            }
        }
    }

    private record BlockFrame(boolean condMet, boolean inElse) {
    }

    private static void processExcelBlockConditionals(XSSFSheet sheet, JsonObject data) {
        if (sheet.getPhysicalNumberOfRows() == 0) {
            return;
        }
        List<Integer> rowsToRemove = new ArrayList<>();
        List<BlockFrame> stack = new ArrayList<>();

        for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
            XSSFRow row = sheet.getRow(r);
            String markerText = extractSingleExcelMarkerText(row);
            if (markerText != null) {
                Matcher startM = BLOCK_COND_START.matcher(markerText);
                if (startM.matches()) {
                    rowsToRemove.add(r);
                    boolean parentVisible = isAllFramesVisible(stack);
                    boolean cond = parentVisible && evaluateCondition(startM.group(2), data, null);
                    if ("unless".equals(startM.group(1))) {
                        cond = parentVisible && !cond;
                    }
                    stack.add(new BlockFrame(cond, false));
                    continue;
                }
                if (BLOCK_COND_ELSE.matcher(markerText).matches() && !stack.isEmpty()) {
                    rowsToRemove.add(r);
                    BlockFrame top = stack.remove(stack.size() - 1);
                    stack.add(new BlockFrame(!top.condMet(), true));
                    continue;
                }
                if (BLOCK_COND_END.matcher(markerText).matches() && !stack.isEmpty()) {
                    rowsToRemove.add(r);
                    stack.remove(stack.size() - 1);
                    continue;
                }
            }
            if (!isAllFramesVisible(stack)) {
                rowsToRemove.add(r);
            }
        }

        rowsToRemove.sort(Comparator.reverseOrder());
        for (int r : rowsToRemove) {
            int lastRow = sheet.getLastRowNum();
            XSSFRow row = sheet.getRow(r);
            if (row != null) {
                sheet.removeRow(row);
            }
            if (r < lastRow) {
                sheet.shiftRows(r + 1, lastRow, -1, true, false);
            }
        }
    }

    private static String extractSingleExcelMarkerText(XSSFRow row) {
        if (row == null) {
            return null;
        }
        short first = row.getFirstCellNum();
        short last = row.getLastCellNum();
        if ((first < 0) || (last <= 0)) {
            return null;
        }
        for (int c = first; c < last; c++) {
            XSSFCell cell = row.getCell(c);
            if ((cell != null) && (cell.getCellType() == CellType.STRING)) {
                String txt = cell.getStringCellValue();
                if ((txt != null) && (BLOCK_COND_START.matcher(txt).matches()
                        || BLOCK_COND_ELSE.matcher(txt).matches()
                        || BLOCK_COND_END.matcher(txt).matches())) {
                    return txt;
                }
            }
        }
        return null;
    }

    private static boolean isAllFramesVisible(List<BlockFrame> stack) {
        for (BlockFrame f : stack) {
            if (!f.condMet()) {
                return false;
            }
        }
        return true;
    }

    private static String detectArrayKeyInExcelRow(XSSFRow row) {
        short first = row.getFirstCellNum();
        short last = row.getLastCellNum();
        if ((first < 0) || (last <= 0)) {
            return null;
        }
        for (int c = first; c < last; c++) {
            XSSFCell cell = row.getCell(c);
            if ((cell != null) && (cell.getCellType() == CellType.STRING)) {
                String key = findFirstArrayKey(cell.getStringCellValue());
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private static void copyExcelRow(
            XSSFRow src, XSSFRow dst, int srcRowOneBased, int dstRowOneBased) {
        dst.setHeight(src.getHeight());
        if (src.getRowStyle() != null) {
            dst.setRowStyle(src.getRowStyle());
        }
        short first = src.getFirstCellNum();
        short last = src.getLastCellNum();
        if ((first < 0) || (last <= 0)) {
            return;
        }
        for (int c = first; c < last; c++) {
            XSSFCell srcCell = src.getCell(c);
            if (srcCell == null) {
                continue;
            }
            XSSFCell dstCell = dst.createCell(c);
            dstCell.setCellStyle(srcCell.getCellStyle());
            switch (srcCell.getCellType()) {
                case STRING -> dstCell.setCellValue(srcCell.getStringCellValue());
                case NUMERIC -> dstCell.setCellValue(srcCell.getNumericCellValue());
                case BOOLEAN -> dstCell.setCellValue(srcCell.getBooleanCellValue());
                case FORMULA -> dstCell.setCellFormula(
                        shiftRowRefsInClonedFormula(srcCell.getCellFormula(), srcRowOneBased, dstRowOneBased));
                case ERROR -> dstCell.setCellErrorValue(srcCell.getErrorCellValue());
                default -> dstCell.setBlank();
            }
        }
    }

    private static String shiftRowRefsInClonedFormula(
            String formula, int templateRowOneBased, int targetRowOneBased) {
        if ((formula == null) || formula.isEmpty() || (templateRowOneBased == targetRowOneBased)) {
            return formula;
        }
        StringBuilder out = new StringBuilder(formula.length());
        int idx = 0;
        while (idx < formula.length()) {
            char ch = formula.charAt(idx);
            if (ch == '"') {
                int endQuote = findClosingQuote(formula, idx);
                out.append(formula, idx, endQuote);
                idx = endQuote;
                continue;
            }
            int nextQuote = formula.indexOf('"', idx);
            String segment = (nextQuote < 0) ? formula.substring(idx) : formula.substring(idx, nextQuote);
            Matcher m = CELL_REF_FORMULA_PATTERN.matcher(segment);
            StringBuilder segOut = new StringBuilder();
            while (m.find()) {
                String colPart = m.group(1);
                String rowDollar = m.group(2);
                int rowNum = Integer.parseInt(m.group(3));
                String replacement;
                if (rowDollar.isEmpty() && (rowNum == templateRowOneBased)) {
                    replacement = colPart + targetRowOneBased;
                } else {
                    replacement = m.group(0);
                }
                m.appendReplacement(segOut, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(segOut);
            out.append(segOut);
            idx = (nextQuote < 0) ? formula.length() : nextQuote;
        }
        return out.toString();
    }

    private static void expandSummaryFormulasForRow(
            XSSFSheet sheet, int templateRowIdx, int templateRowOneBased, int extraRows) {
        int expandedStart = templateRowIdx;
        int expandedEnd = templateRowIdx + extraRows;
        for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
            if ((r >= expandedStart) && (r <= expandedEnd)) {
                continue;
            }
            XSSFRow row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            for (Cell cell : row) {
                if (cell.getCellType() == CellType.FORMULA) {
                    String f = cell.getCellFormula();
                    String updated = expandRangeEndRowInFormula(f, templateRowOneBased, extraRows);
                    if (!updated.equals(f)) {
                        cell.setCellFormula(updated);
                    }
                }
            }
        }
    }

    private static String expandRangeEndRowInFormula(String formula, int templateRowOneBased, int extraRows) {
        if ((formula == null) || formula.isEmpty()) {
            return formula;
        }
        StringBuilder out = new StringBuilder(formula.length());
        int idx = 0;
        while (idx < formula.length()) {
            char ch = formula.charAt(idx);
            if (ch == '"') {
                int endQuote = findClosingQuote(formula, idx);
                out.append(formula, idx, endQuote);
                idx = endQuote;
                continue;
            }
            int nextQuote = formula.indexOf('"', idx);
            String segment = (nextQuote < 0) ? formula.substring(idx) : formula.substring(idx, nextQuote);
            Matcher m = RANGE_FORMULA_PATTERN.matcher(segment);
            StringBuilder segOut = new StringBuilder();
            while (m.find()) {
                int r1 = Integer.parseInt(m.group(3));
                int r2 = Integer.parseInt(m.group(6));
                String replacement;
                if ((r1 <= templateRowOneBased) && (r2 == templateRowOneBased)) {
                    replacement = m.group(1) + m.group(2) + r1 + ":" + m.group(4) + m.group(5)
                            + (templateRowOneBased + extraRows);
                } else {
                    replacement = m.group(0);
                }
                m.appendReplacement(segOut, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(segOut);
            out.append(segOut);
            idx = (nextQuote < 0) ? formula.length() : nextQuote;
        }
        return out.toString();
    }

    private static int findClosingQuote(String formula, int startQuoteIdx) {
        int i = startQuoteIdx + 1;
        while (i < formula.length()) {
            if (formula.charAt(i) == '"') {
                if (((i + 1) < formula.length()) && (formula.charAt(i + 1) == '"')) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return formula.length();
    }

    private static void replaceExcelSheetScalars(XSSFSheet sheet, JsonObject data, int[] stats) {
        for (int r = sheet.getFirstRowNum(); r <= sheet.getLastRowNum(); r++) {
            XSSFRow row = sheet.getRow(r);
            if (row != null) {
                renderExcelRow(row, data, null, stats);
            }
        }
    }

    private static void renderExcelRow(
            XSSFRow row, JsonObject rootData, LoopContext loop, int[] stats) {
        short first = row.getFirstCellNum();
        short last = row.getLastCellNum();
        if ((first < 0) || (last <= 0)) {
            return;
        }
        for (int c = first; c < last; c++) {
            XSSFCell cell = row.getCell(c);
            if ((cell == null) || (cell.getCellType() != CellType.STRING)) {
                continue;
            }
            String text = cell.getStringCellValue();
            if ((text == null) || !text.contains("{{")) {
                continue;
            }

            String condEvaluated = evaluateInlineConditionals(text, rootData, loop);
            Matcher single = SINGLE_PLACEHOLDER_PATTERN.matcher(condEvaluated.trim());
            if (single.matches()) {
                String rawExpr = single.group(1).trim();
                if (!rawExpr.startsWith("@") && !rawExpr.startsWith("#") && !rawExpr.startsWith("/")) {
                    ParsedPipeExpr parsed = splitPipeExpr(rawExpr);
                    if (parsed.pipes().isEmpty()) {
                        JsonElement resolved = resolveExpression(parsed.baseExpr(), rootData, loop);
                        stats[0]++;
                        setExcelCellFromResolved(cell, resolved);
                        continue;
                    }
                    String formatted = resolveAndFormatPlaceholder(rawExpr, rootData, loop);
                    stats[0]++;
                    cell.setCellValue(formatted);
                    continue;
                }
            }

            int[] replacedInCell = { 0 };
            if (!condEvaluated.equals(text)) {
                replacedInCell[0]++;
            }
            String updated = replacePlaceholdersInText(condEvaluated, rootData, loop, replacedInCell);
            if (replacedInCell[0] > 0) {
                cell.setCellValue(updated);
                stats[0] += replacedInCell[0];
            }
        }
    }

    private static void setExcelCellFromResolved(XSSFCell cell, JsonElement resolved) {
        if ((resolved == null) || resolved.isJsonNull()) {
            cell.setBlank();
            return;
        }
        if (resolved.isJsonPrimitive()) {
            JsonPrimitive prim = resolved.getAsJsonPrimitive();
            if (prim.isNumber()) {
                cell.setCellValue(prim.getAsDouble());
            } else if (prim.isBoolean()) {
                cell.setCellValue(prim.getAsBoolean());
            } else {
                cell.setCellValue(prim.getAsString());
            }
            return;
        }
        cell.setCellValue(OfficeJson.toCompactJson(resolved));
    }

    private static void replaceExcelHeaderFooter(XSSFSheet sheet, JsonObject data, int[] stats) {
        Header h = sheet.getHeader();
        if (h != null) {
            if ((h.getLeft() != null) && h.getLeft().contains("{{")) {
                h.setLeft(replacePlaceholdersInText(h.getLeft(), data, null, stats));
            }
            if ((h.getCenter() != null) && h.getCenter().contains("{{")) {
                h.setCenter(replacePlaceholdersInText(h.getCenter(), data, null, stats));
            }
            if ((h.getRight() != null) && h.getRight().contains("{{")) {
                h.setRight(replacePlaceholdersInText(h.getRight(), data, null, stats));
            }
        }
        Footer f = sheet.getFooter();
        if (f != null) {
            if ((f.getLeft() != null) && f.getLeft().contains("{{")) {
                f.setLeft(replacePlaceholdersInText(f.getLeft(), data, null, stats));
            }
            if ((f.getCenter() != null) && f.getCenter().contains("{{")) {
                f.setCenter(replacePlaceholdersInText(f.getCenter(), data, null, stats));
            }
            if ((f.getRight() != null) && f.getRight().contains("{{")) {
                f.setRight(replacePlaceholdersInText(f.getRight(), data, null, stats));
            }
        }
    }

    // ---- Word Rendering ----

    private static void processWordBlockConditionals(XWPFDocument doc, JsonObject data) {
        List<IBodyElement> elements = doc.getBodyElements();
        List<Integer> positionsToRemove = new ArrayList<>();
        List<BlockFrame> stack = new ArrayList<>();

        for (int pos = 0; pos < elements.size(); pos++) {
            IBodyElement el = elements.get(pos);
            if (el instanceof XWPFParagraph p) {
                String txt = p.getText();
                if (txt != null) {
                    Matcher startM = BLOCK_COND_START.matcher(txt);
                    if (startM.matches()) {
                        positionsToRemove.add(pos);
                        boolean parentVisible = isAllFramesVisible(stack);
                        boolean cond = parentVisible && evaluateCondition(startM.group(2), data, null);
                        if ("unless".equals(startM.group(1))) {
                            cond = parentVisible && !cond;
                        }
                        stack.add(new BlockFrame(cond, false));
                        continue;
                    }
                    if (BLOCK_COND_ELSE.matcher(txt).matches() && !stack.isEmpty()) {
                        positionsToRemove.add(pos);
                        BlockFrame top = stack.remove(stack.size() - 1);
                        stack.add(new BlockFrame(!top.condMet(), true));
                        continue;
                    }
                    if (BLOCK_COND_END.matcher(txt).matches() && !stack.isEmpty()) {
                        positionsToRemove.add(pos);
                        stack.remove(stack.size() - 1);
                        continue;
                    }
                }
            }
            if (!isAllFramesVisible(stack)) {
                positionsToRemove.add(pos);
            }
        }

        for (int i = positionsToRemove.size() - 1; i >= 0; i--) {
            doc.removeBodyElement(positionsToRemove.get(i));
        }

        for (XWPFTable table : doc.getTables()) {
            for (XWPFTableRow row : table.getRows()) {
                for (XWPFTableCell cell : row.getTableCells()) {
                    processWordParagraphConditionals(cell, data);
                }
            }
        }
    }

    private static void processWordParagraphConditionals(IBody body, JsonObject data) {
        List<XWPFParagraph> paras = new ArrayList<>(body.getParagraphs());
        List<Integer> removeIndices = new ArrayList<>();
        List<BlockFrame> stack = new ArrayList<>();

        for (int i = 0; i < paras.size(); i++) {
            String txt = paras.get(i).getText();
            if (txt != null) {
                Matcher startM = BLOCK_COND_START.matcher(txt);
                if (startM.matches()) {
                    removeIndices.add(i);
                    boolean parentVisible = isAllFramesVisible(stack);
                    boolean cond = parentVisible && evaluateCondition(startM.group(2), data, null);
                    if ("unless".equals(startM.group(1))) {
                        cond = parentVisible && !cond;
                    }
                    stack.add(new BlockFrame(cond, false));
                    continue;
                }
                if (BLOCK_COND_ELSE.matcher(txt).matches() && !stack.isEmpty()) {
                    removeIndices.add(i);
                    BlockFrame top = stack.remove(stack.size() - 1);
                    stack.add(new BlockFrame(!top.condMet(), true));
                    continue;
                }
                if (BLOCK_COND_END.matcher(txt).matches() && !stack.isEmpty()) {
                    removeIndices.add(i);
                    stack.remove(stack.size() - 1);
                    continue;
                }
            }
            if (!isAllFramesVisible(stack)) {
                removeIndices.add(i);
            }
        }

        for (int i = removeIndices.size() - 1; i >= 0; i--) {
            int idx = removeIndices.get(i);
            XWPFParagraph p = paras.get(idx);
            if (body instanceof XWPFTableCell cell) {
                if (cell.getParagraphs().size() > 1) {
                    cell.removeParagraph(idx);
                } else {
                    while (!p.getRuns().isEmpty()) {
                        p.removeRun(0);
                    }
                }
            } else if (body instanceof XWPFHeaderFooter hf) {
                hf.removeParagraph(p);
            }
        }
    }

    private static void expandWordTableRepeats(
            XWPFTable table, JsonObject rootData, boolean removeEmptyRepeat, Path webPath, int[] stats)
            throws IOException {
        // Recurse into existing cells for nested tables first or while iterating.
        for (int r = table.getNumberOfRows() - 1; r >= 0; r--) {
            XWPFTableRow row = table.getRow(r);
            if (row == null) {
                continue;
            }
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFTable nested : cell.getTables()) {
                    expandWordTableRepeats(nested, rootData, removeEmptyRepeat, webPath, stats);
                }
            }
            String arrayKey = detectArrayKeyInWordRow(row);
            if (arrayKey == null) {
                continue;
            }
            JsonArray items = resolveArray(rootData, arrayKey);
            int itemCount = (items != null) ? items.size() : 0;
            if ((stats[1] + itemCount) > MAX_TEMPLATE_ROWS) {
                throw new IOException(
                        OfficeI18n.get("office.template.rowLimitExceeded", stats[1] + itemCount, MAX_TEMPLATE_ROWS));
            }

            if (itemCount == 0) {
                if (removeEmptyRepeat) {
                    table.removeRow(r);
                } else {
                    renderWordRow(row, rootData, new LoopContext(arrayKey, null, 0, 0), webPath, stats);
                }
                continue;
            }

            for (int i = 1; i < itemCount; i++) {
                CTRow clonedCtRow = (CTRow) row.getCtRow().copy();
                XWPFTableRow clonedRow = new XWPFTableRow(clonedCtRow, table);
                table.addRow(clonedRow, r + i);
            }
            for (int i = 0; i < itemCount; i++) {
                XWPFTableRow targetRow = table.getRow(r + i);
                if (targetRow != null) {
                    renderWordRow(targetRow, rootData, new LoopContext(arrayKey, items.get(i), i, itemCount),
                            webPath, stats);
                    stats[1]++;
                }
            }
        }
    }

    private static String detectArrayKeyInWordRow(XWPFTableRow row) {
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                String key = findFirstArrayKey(p.getText());
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private static void renderWordRow(
            XWPFTableRow row,
            JsonObject rootData,
            LoopContext loop,
            Path webPath,
            int[] stats) throws IOException {
        for (XWPFTableCell cell : row.getTableCells()) {
            renderWordBody(cell, rootData, loop, webPath, stats);
        }
    }

    private static void renderWordBody(
            IBody body,
            JsonObject rootData,
            LoopContext loop,
            Path webPath,
            int[] stats) throws IOException {
        for (XWPFParagraph p : body.getParagraphs()) {
            renderWordParagraph(p, rootData, loop, webPath, stats);
        }
        for (XWPFTable table : body.getTables()) {
            for (XWPFTableRow row : table.getRows()) {
                renderWordRow(row, rootData, loop, webPath, stats);
            }
        }
    }

    private static void renderWordParagraph(
            XWPFParagraph p,
            JsonObject rootData,
            LoopContext loop,
            Path webPath,
            int[] stats) throws IOException {
        String text = p.getText();
        if ((text == null) || !text.contains("{{")) {
            return;
        }
        Map<String, String> replacements = new LinkedHashMap<>();
        List<ImageInsertion> pendingImages = new ArrayList<>();

        Matcher condM = INLINE_COND_PATTERN.matcher(text);
        if (condM.find()) {
            condM.reset();
            while (condM.find()) {
                String fullCond = condM.group(0);
                String eval = evaluateInlineConditionals(fullCond, rootData, loop);
                String resolvedBody = replacePlaceholdersInText(eval, rootData, loop, new int[1]);
                replacements.put(fullCond, resolvedBody);
            }
            if (!replacements.isEmpty()) {
                Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
                stats[0] += WordEngine.replaceInParagraph(p, pattern, replacements);
            }
            replacements.clear();
            text = p.getText();
            if ((text == null) || !text.contains("{{")) {
                return;
            }
        }

        Matcher m = PLACEHOLDER_PATTERN.matcher(text);
        while (m.find()) {
            String fullMatch = m.group(0);
            String expr = m.group(1).trim();
            if (expr.startsWith("@")) {
                String imgExpr = splitPipeExpr(expr.substring(1).trim()).baseExpr();
                replacements.put(fullMatch, "");
                JsonElement imgVal = resolveExpression(imgExpr, rootData, loop);
                if ((imgVal != null) && !imgVal.isJsonNull()) {
                    pendingImages.add(resolveImageInsertion(webPath, imgVal));
                }
            } else {
                replacements.put(fullMatch, resolveAndFormatPlaceholder(expr, rootData, loop));
            }
        }

        if (!replacements.isEmpty()) {
            Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
            int count = WordEngine.replaceInParagraph(p, pattern, replacements);
            stats[0] += count;
        }

        for (ImageInsertion ins : pendingImages) {
            WordEngine.addImageToParagraph(p, ins.imageData(), ins.options());
            stats[2]++;
        }
    }

    private static ImageInsertion resolveImageInsertion(Path webPath, JsonElement imgVal) throws IOException {
        if (imgVal.isJsonPrimitive() && imgVal.getAsJsonPrimitive().isString()) {
            OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imgVal.getAsString());
            return new ImageInsertion(img, null);
        }
        if (imgVal.isJsonObject()) {
            JsonObject obj = imgVal.getAsJsonObject();
            String path = OfficeJson.requireString(obj, "path");
            OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, path);
            return new ImageInsertion(img, obj);
        }
        throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldString", "@image"));
    }

    // ---- PowerPoint Rendering ----

    private static void renderPptxContainer(
            XSLFShapeContainer container, JsonObject rootData, boolean removeEmptyRepeat, int[] stats)
            throws IOException {
        for (XSLFShape shape : container.getShapes()) {
            if (shape instanceof XSLFTextShape ts) {
                for (XSLFTextParagraph p : ts.getTextParagraphs()) {
                    renderPptxParagraph(p, rootData, null, stats);
                }
            } else if (shape instanceof XSLFGroupShape group) {
                renderPptxContainer(group, rootData, removeEmptyRepeat, stats);
            } else if (shape instanceof XSLFTable table) {
                expandAndRenderPptxTable(table, rootData, removeEmptyRepeat, stats);
            }
        }
    }

    private static void expandAndRenderPptxTable(
            XSLFTable table, JsonObject rootData, boolean removeEmptyRepeat, int[] stats) throws IOException {
        for (int r = table.getNumberOfRows() - 1; r >= 0; r--) {
            XSLFTableRow row = table.getRows().get(r);
            String arrayKey = detectArrayKeyInPptxRow(row);
            if (arrayKey == null) {
                continue;
            }
            JsonArray items = resolveArray(rootData, arrayKey);
            int itemCount = (items != null) ? items.size() : 0;
            if ((stats[1] + itemCount) > MAX_TEMPLATE_ROWS) {
                throw new IOException(
                        OfficeI18n.get("office.template.rowLimitExceeded", stats[1] + itemCount, MAX_TEMPLATE_ROWS));
            }
            if (itemCount == 0) {
                if (removeEmptyRepeat) {
                    table.removeRow(r);
                } else {
                    renderPptxRow(row, rootData, new LoopContext(arrayKey, null, 0, 0), stats);
                }
                continue;
            }

            for (int i = 1; i < itemCount; i++) {
                XSLFTableRow inserted = table.insertRow(r + i);
                copyPptxRowStyleAndText(row, inserted);
            }
            for (int i = 0; i < itemCount; i++) {
                XSLFTableRow targetRow = table.getRows().get(r + i);
                renderPptxRow(targetRow, rootData, new LoopContext(arrayKey, items.get(i), i, itemCount), stats);
                stats[1]++;
            }
        }

        for (XSLFTableRow row : table.getRows()) {
            renderPptxRow(row, rootData, null, stats);
        }
    }

    private static String detectArrayKeyInPptxRow(XSLFTableRow row) {
        for (XSLFTableCell cell : row.getCells()) {
            for (XSLFTextParagraph p : cell.getTextParagraphs()) {
                String key = findFirstArrayKey(p.getText());
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private static void copyPptxRowStyleAndText(XSLFTableRow src, XSLFTableRow dst) {
        dst.setHeight(src.getHeight());
        List<XSLFTableCell> srcCells = src.getCells();
        List<XSLFTableCell> dstCells = dst.getCells();
        int count = Math.min(srcCells.size(), dstCells.size());
        for (int c = 0; c < count; c++) {
            XSLFTableCell sCell = srcCells.get(c);
            XSLFTableCell dCell = dstCells.get(c);
            if (sCell.getFillColor() != null) {
                dCell.setFillColor(sCell.getFillColor());
            }
            if (sCell.getVerticalAlignment() != null) {
                dCell.setVerticalAlignment(sCell.getVerticalAlignment());
            }
            XSLFTextParagraph firstPara = PptxEngine.resetAndFirstParagraph(dCell);
            boolean usedFirst = false;
            for (XSLFTextParagraph sp : sCell.getTextParagraphs()) {
                XSLFTextParagraph dp = usedFirst ? dCell.addNewTextParagraph() : firstPara;
                usedFirst = true;
                if (sp.getTextAlign() != null) {
                    dp.setTextAlign(sp.getTextAlign());
                }
                for (XSLFTextRun sr : sp.getTextRuns()) {
                    XSLFTextRun dr = dp.addNewTextRun();
                    dr.setText((sr.getRawText() != null) ? sr.getRawText() : "");
                    if (sr.getFontSize() != null) {
                        dr.setFontSize(sr.getFontSize());
                    }
                    if (sr.getFontFamily() != null) {
                        dr.setFontFamily(sr.getFontFamily());
                    }
                    dr.setBold(sr.isBold());
                    dr.setItalic(sr.isItalic());
                    dr.setUnderlined(sr.isUnderlined());
                    if (sr.getFontColor() != null) {
                        dr.setFontColor(sr.getFontColor());
                    }
                }
            }
        }
    }

    private static void renderPptxRow(
            XSLFTableRow row, JsonObject rootData, LoopContext loop, int[] stats) {
        for (XSLFTableCell cell : row.getCells()) {
            for (XSLFTextParagraph p : cell.getTextParagraphs()) {
                renderPptxParagraph(p, rootData, loop, stats);
            }
        }
    }

    private static void renderPptxParagraph(
            XSLFTextParagraph p, JsonObject rootData, LoopContext loop, int[] stats) {
        String text = p.getText();
        if ((text == null) || !text.contains("{{")) {
            return;
        }
        Map<String, String> replacements = new LinkedHashMap<>();

        Matcher condM = INLINE_COND_PATTERN.matcher(text);
        if (condM.find()) {
            condM.reset();
            while (condM.find()) {
                String fullCond = condM.group(0);
                String eval = evaluateInlineConditionals(fullCond, rootData, loop);
                String resolvedBody = replacePlaceholdersInText(eval, rootData, loop, new int[1]);
                replacements.put(fullCond, resolvedBody);
            }
            if (!replacements.isEmpty()) {
                Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
                stats[0] += PptxEngine.replaceInTextParagraph(p, pattern, replacements);
            }
            replacements.clear();
            text = p.getText();
            if ((text == null) || !text.contains("{{")) {
                return;
            }
        }

        Matcher m = PLACEHOLDER_PATTERN.matcher(text);
        while (m.find()) {
            String fullMatch = m.group(0);
            String expr = m.group(1).trim();
            if (!expr.startsWith("@")) {
                replacements.put(fullMatch, resolveAndFormatPlaceholder(expr, rootData, loop));
            }
        }
        if (!replacements.isEmpty()) {
            Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
            stats[0] += PptxEngine.replaceInTextParagraph(p, pattern, replacements);
        }
    }

    // ---- Shared Placeholder, Conditionals, Formatting Pipes & Dot-Path Resolution ----

    private record LoopContext(String arrayKey, JsonElement item, int index0, int count) {
    }

    private record ParsedPipeExpr(String baseExpr, List<String> pipes) {
    }

    private static ParsedPipeExpr splitPipeExpr(String expr) {
        if ((expr == null) || expr.isEmpty()) {
            return new ParsedPipeExpr("", List.of());
        }
        String[] parts = expr.split("\\|", -1);
        String base = parts[0].trim();
        if (parts.length == 1) {
            return new ParsedPipeExpr(base, List.of());
        }
        List<String> pipes = new ArrayList<>(parts.length - 1);
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].trim();
            if (!p.isEmpty()) {
                pipes.add(p);
            }
        }
        return new ParsedPipeExpr(base, pipes);
    }

    private static String findFirstArrayKey(String text) {
        if ((text == null) || !text.contains("{{")) {
            return null;
        }
        Matcher m = PLACEHOLDER_PATTERN.matcher(text);
        while (m.find()) {
            String expr = m.group(1).trim();
            if (expr.startsWith("@") || expr.equals("else") || expr.equals("/if") || expr.equals("/unless")) {
                continue;
            }
            if (expr.startsWith("#if ")) {
                expr = extractConditionKey(expr.substring(4));
            } else if (expr.startsWith("#unless ")) {
                expr = extractConditionKey(expr.substring(8));
            } else {
                expr = splitPipeExpr(expr).baseExpr();
            }
            int pos = expr.indexOf("[]");
            if (pos > 0) {
                return expr.substring(0, pos).trim();
            }
        }
        return null;
    }

    private static String evaluateInlineConditionals(String text, JsonObject rootData, LoopContext loop) {
        if ((text == null) || (!text.contains("{{#if ") && !text.contains("{{#unless "))) {
            return text;
        }
        String current = text;
        for (int pass = 0; pass < 30; pass++) {
            Matcher m = INLINE_COND_PATTERN.matcher(current);
            if (!m.find()) {
                break;
            }
            m.reset();
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String kind = m.group(1);
                String condExpr = m.group(2);
                String body = m.group(3);
                String truePart = body;
                String falsePart = "";
                Matcher elseM = Pattern.compile("\\{\\{\\s*else\\s*}}").matcher(body);
                if (elseM.find()) {
                    truePart = body.substring(0, elseM.start());
                    falsePart = body.substring(elseM.end());
                }
                boolean cond = evaluateCondition(condExpr, rootData, loop);
                if ("unless".equals(kind)) {
                    cond = !cond;
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(cond ? truePart : falsePart));
            }
            m.appendTail(sb);
            current = sb.toString();
        }
        return current;
    }

    private static boolean evaluateCondition(String condExpr, JsonObject rootData, LoopContext loop) {
        if ((condExpr == null) || condExpr.trim().isEmpty()) {
            return false;
        }
        String trimmed = condExpr.trim();
        for (String op : List.of("==", "!=", ">=", "<=", ">", "<")) {
            int pos = trimmed.indexOf(op);
            if (pos > 0) {
                String lhsExpr = trimmed.substring(0, pos).trim();
                String rhsRaw = trimmed.substring(pos + op.length()).trim();
                JsonElement lhsVal = resolveExpression(lhsExpr, rootData, loop);
                return compareValues(lhsVal, rhsRaw, op);
            }
        }
        return isTruthy(resolveExpression(trimmed, rootData, loop));
    }

    private static boolean compareValues(JsonElement lhs, String rhsRaw, String op) {
        String cleanRhs = rhsRaw;
        if (((cleanRhs.startsWith("\"") && cleanRhs.endsWith("\""))
                || (cleanRhs.startsWith("'") && cleanRhs.endsWith("'")))
                && (cleanRhs.length() >= 2)) {
            cleanRhs = cleanRhs.substring(1, cleanRhs.length() - 1);
            String lStr = formatElementAsText(lhs);
            return switch (op) {
                case "==" -> lStr.equals(cleanRhs);
                case "!=" -> !lStr.equals(cleanRhs);
                default -> {
                    int cmp = lStr.compareTo(cleanRhs);
                    yield switch (op) {
                        case ">" -> cmp > 0;
                        case "<" -> cmp < 0;
                        case ">=" -> cmp >= 0;
                        case "<=" -> cmp <= 0;
                        default -> false;
                    };
                }
            };
        }
        Double lhsNum = parseDoubleNullable(lhs);
        Double rhsNum = parseDoubleNullableString(cleanRhs);
        if ((lhsNum != null) && (rhsNum != null)) {
            int cmp = Double.compare(lhsNum.doubleValue(), rhsNum.doubleValue());
            return switch (op) {
                case "==" -> cmp == 0;
                case "!=" -> cmp != 0;
                case ">" -> cmp > 0;
                case "<" -> cmp < 0;
                case ">=" -> cmp >= 0;
                case "<=" -> cmp <= 0;
                default -> false;
            };
        }
        String lStr = formatElementAsText(lhs);
        return switch (op) {
            case "==" -> lStr.equalsIgnoreCase(cleanRhs);
            case "!=" -> !lStr.equalsIgnoreCase(cleanRhs);
            default -> false;
        };
    }

    private static boolean isTruthy(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return false;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isBoolean()) {
                return prim.getAsBoolean();
            }
            if (prim.isNumber()) {
                double d = prim.getAsDouble();
                return Double.isFinite(d) && (d != 0.0);
            }
            String s = prim.getAsString();
            return !s.isEmpty();
        }
        if (el.isJsonArray()) {
            return !el.getAsJsonArray().isEmpty();
        }
        if (el.isJsonObject()) {
            return !el.getAsJsonObject().isEmpty();
        }
        return true;
    }

    private static String replacePlaceholdersInText(
            String text, JsonObject rootData, LoopContext loop, int[] countOut) {
        String condEvaluated = evaluateInlineConditionals(text, rootData, loop);
        if (!condEvaluated.equals(text)) {
            countOut[0]++;
        }
        Matcher m = PLACEHOLDER_PATTERN.matcher(condEvaluated);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String expr = m.group(1).trim();
            if (expr.startsWith("@")) {
                m.appendReplacement(sb, "");
                countOut[0]++;
                continue;
            }
            String str = resolveAndFormatPlaceholder(expr, rootData, loop);
            m.appendReplacement(sb, Matcher.quoteReplacement(str));
            countOut[0]++;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String resolveAndFormatPlaceholder(String rawExpr, JsonObject rootData, LoopContext loop) {
        ParsedPipeExpr parsed = splitPipeExpr(rawExpr);
        JsonElement resolved = resolveExpression(parsed.baseExpr(), rootData, loop);
        if (parsed.pipes().isEmpty()) {
            return formatElementAsText(resolved);
        }
        JsonElement currentEl = resolved;
        String currentText = formatElementAsText(resolved);
        for (String pipe : parsed.pipes()) {
            int colon = pipe.indexOf(':');
            String op = ((colon >= 0) ? pipe.substring(0, colon) : pipe).trim().toLowerCase(Locale.ROOT);
            String arg = (colon >= 0) ? pipe.substring(colon + 1) : "";
            switch (op) {
                case "default" -> {
                    if ((currentEl == null) || currentEl.isJsonNull() || currentText.isEmpty()) {
                        currentText = arg;
                        currentEl = new JsonPrimitive(arg);
                    }
                }
                case "upper", "uppercase" -> currentText = currentText.toUpperCase(Locale.ROOT);
                case "lower", "lowercase" -> currentText = currentText.toLowerCase(Locale.ROOT);
                case "trim" -> currentText = currentText.trim();
                case "number" -> {
                    Double num = parseDoubleNullable(currentEl);
                    if (num == null) {
                        num = parseDoubleNullableString(currentText);
                    }
                    if (num != null) {
                        String pat = arg.trim().isEmpty() ? "#,##0.##" : arg.trim();
                        DecimalFormat df = new DecimalFormat(pat, DecimalFormatSymbols.getInstance(Locale.US));
                        currentText = df.format(num.doubleValue());
                    }
                }
                case "percent" -> {
                    Double num = parseDoubleNullable(currentEl);
                    if (num == null) {
                        num = parseDoubleNullableString(currentText);
                    }
                    if (num != null) {
                        String a = arg.trim();
                        if (a.contains("#") || a.contains("0")) {
                            DecimalFormat df = new DecimalFormat(a, DecimalFormatSymbols.getInstance(Locale.US));
                            currentText = df.format(num.doubleValue());
                        } else {
                            int decimals = a.isEmpty() ? 0 : Math.clamp(Integer.parseInt(a), 0, 6);
                            double pct = num.doubleValue() * 100.0;
                            String pat = (decimals == 0) ? "0" : ("0." + "0".repeat(decimals));
                            DecimalFormat df = new DecimalFormat(pat, DecimalFormatSymbols.getInstance(Locale.US));
                            currentText = df.format(pct) + "%";
                        }
                    }
                }
                default -> {
                    // Unknown pipe left unchanged.
                }
            }
        }
        return currentText;
    }

    private static Double parseDoubleNullable(JsonElement el) {
        if ((el == null) || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = el.getAsJsonPrimitive();
        if (prim.isNumber()) {
            return Double.valueOf(prim.getAsDouble());
        }
        if (prim.isString()) {
            return parseDoubleNullableString(prim.getAsString());
        }
        return null;
    }

    private static Double parseDoubleNullableString(String s) {
        if ((s == null) || s.trim().isEmpty()) {
            return null;
        }
        try {
            double d = Double.parseDouble(s.trim());
            return Double.isFinite(d) ? Double.valueOf(d) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static JsonElement resolveExpression(
            String expr, JsonObject rootData, LoopContext loop) {
        if ((expr == null) || expr.isEmpty()) {
            return null;
        }
        if (loop != null) {
            if ("$index".equals(expr) || (loop.arrayKey() + "[].$index").equals(expr)) {
                return new JsonPrimitive(loop.index0() + 1);
            }
            if ("$index0".equals(expr) || (loop.arrayKey() + "[].$index0").equals(expr)) {
                return new JsonPrimitive(loop.index0());
            }
            if ("$count".equals(expr) || (loop.arrayKey() + "[].$count").equals(expr)) {
                return new JsonPrimitive(loop.count());
            }
            if (loop.item() != null) {
                String prefixExact = loop.arrayKey() + "[]";
                if (expr.equals(prefixExact)) {
                    return loop.item();
                }
                String prefixDot = prefixExact + ".";
                if (expr.startsWith(prefixDot)) {
                    String tail = expr.substring(prefixDot.length());
                    return resolvePath(loop.item(), tail);
                }
            }
        }
        return resolvePath(rootData, expr);
    }

    private static JsonArray resolveArray(JsonObject rootData, String arrayKey) {
        JsonElement el = resolvePath(rootData, arrayKey);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonArray()) {
            return el.getAsJsonArray();
        }
        return null;
    }

    static JsonElement resolvePath(JsonElement root, String expr) {
        if ((root == null) || (expr == null) || expr.isEmpty()) {
            return null;
        }
        JsonElement current = root;
        String[] parts = expr.split("\\.");
        for (String rawPart : parts) {
            if ((current == null) || current.isJsonNull()) {
                return null;
            }
            String part = rawPart.trim();
            Matcher idxMatcher = INDEX_SEGMENT_PATTERN.matcher(part);
            if (idxMatcher.matches()) {
                String fieldName = idxMatcher.group(1).trim();
                int idx = Integer.parseInt(idxMatcher.group(2));
                if (!current.isJsonObject()) {
                    return null;
                }
                JsonElement arrEl = current.getAsJsonObject().get(fieldName);
                if ((arrEl == null) || !arrEl.isJsonArray()) {
                    return null;
                }
                JsonArray arr = arrEl.getAsJsonArray();
                if ((idx < 0) || (idx >= arr.size())) {
                    return null;
                }
                current = arr.get(idx);
            } else {
                if (!current.isJsonObject()) {
                    return null;
                }
                current = current.getAsJsonObject().get(part);
            }
        }
        return current;
    }

    private static String formatElementAsText(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return "";
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isNumber()) {
                double d = prim.getAsDouble();
                if (Double.isFinite(d) && (d == Math.rint(d)) && (Math.abs(d) <= 9_007_199_254_740_991.0d)) {
                    return String.valueOf((long) d);
                }
            }
            return prim.getAsString();
        }
        return OfficeJson.toCompactJson(el);
    }

    private record ImageInsertion(OfficeSandbox.ImageData imageData, JsonObject options) {
    }
}
