package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ooxml.POIXMLProperties;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
import org.apache.poi.xwpf.usermodel.BreakType;
import org.apache.poi.xwpf.usermodel.IBody;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.UnderlinePatterns;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFComment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFFootnote;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSimpleField;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation;

/**
 * Sandboxed Word ({@code .docx}, {@code .docm}) engine backed by Apache POI {@link XWPFDocument}.
 */
final class WordEngine {

    static final int MAX_OPERATIONS = 500;
    private static final double DEFAULT_IMAGE_MAX_WIDTH_PT = 432.0;

    private final Office owner_;

    WordEngine(Office owner) {
        owner_ = owner;
    }

    JsonObject create(String path, String specJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveWriteFile(webPath, path, "docx", "docm");
        JsonObject spec = OfficeJson.parseOptionalObject(specJson, OfficeI18n.get("office.ctx.wordSpec"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = new XWPFDocument()) {
                applyDocumentProperties(doc, OfficeJson.optObject(spec, "properties"));

                JsonObject pageSetup = OfficeJson.optObject(spec, "pageSetup");
                if (pageSetup != null) {
                    applyWordPageSetup(doc, pageSetup);
                }
                if (spec.has("header")) {
                    applyHeaderFooter(doc, true, spec.get("header"));
                }
                if (spec.has("footer")) {
                    applyHeaderFooter(doc, false, spec.get("footer"));
                }

                JsonArray blocks = OfficeJson.optArray(spec, "blocks");
                if (blocks != null) {
                    for (int i = 0; i < blocks.size(); i++) {
                        JsonElement el = blocks.get(i);
                        if ((el == null) || !el.isJsonObject()) {
                            throw new IllegalArgumentException(
                                    OfficeI18n.get("office.json.mustBeObject", "blocks[" + i + "]"));
                        }
                        addBlock(doc, el.getAsJsonObject(), webPath);
                    }
                }

                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("paragraphCount", doc.getParagraphs().size());
                out.addProperty("tableCount", doc.getTables().size());
                out.addProperty("imageCount", collectEmbeddedPictures(doc).size());
                return out;
            }
        });
    }

    JsonObject read(String path, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        boolean includeRuns = OfficeJson.optBoolean(opts, "includeRuns", false);
        String password = OfficeJson.optString(opts, "password");
        String ext = OfficeSandbox.extensionOf(file);
        boolean hasMacros = MacroEngine.hasVbaProject(file);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                    XWPFDocument doc = new XWPFDocument(in)) {
                JsonObject out = OfficeJson.ok();
                out.addProperty("format", ext);
                out.addProperty("macroEnabled", MacroEngine.isMacroEnabledExtension(ext));
                out.addProperty("hasMacros", hasMacros);
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.add("properties", readDocumentProperties(doc));

                JsonArray headersArr = new JsonArray();
                for (XWPFHeader hdr : doc.getHeaderList()) {
                    String txt = hdr.getText();
                    if ((txt != null) && !txt.isEmpty()) {
                        headersArr.add(txt.trim());
                    }
                }
                out.add("headers", headersArr);

                JsonArray footersArr = new JsonArray();
                for (XWPFFooter ftr : doc.getFooterList()) {
                    String txt = ftr.getText();
                    if ((txt != null) && !txt.isEmpty()) {
                        footersArr.add(txt.trim());
                    }
                }
                out.add("footers", footersArr);

                JsonArray paragraphsArr = new JsonArray();
                List<XWPFParagraph> paragraphs = doc.getParagraphs();
                for (int i = 0; i < paragraphs.size(); i++) {
                    paragraphsArr.add(paragraphToJson(paragraphs.get(i), i, includeRuns));
                }
                out.add("paragraphs", paragraphsArr);

                JsonArray tablesArr = new JsonArray();
                List<XWPFTable> tables = doc.getTables();
                for (int i = 0; i < tables.size(); i++) {
                    tablesArr.add(tableToJson(tables.get(i), i));
                }
                out.add("tables", tablesArr);

                JsonArray blocksArr = new JsonArray();
                int pIdx = 0;
                int tIdx = 0;
                for (IBodyElement bodyEl : doc.getBodyElements()) {
                    if (bodyEl instanceof XWPFParagraph p) {
                        JsonObject b = paragraphToJson(p, pIdx++, includeRuns);
                        b.addProperty("type", "paragraph");
                        blocksArr.add(b);
                    } else if (bodyEl instanceof XWPFTable t) {
                        JsonObject b = tableToJson(t, tIdx++);
                        b.addProperty("type", "table");
                        blocksArr.add(b);
                    }
                }
                out.add("blocks", blocksArr);

                JsonArray imagesArr = new JsonArray();
                for (XWPFPicture embedded : collectEmbeddedPictures(doc)) {
                    XWPFPictureData pic = embedded.getPictureData();
                    JsonObject imgObj = new JsonObject();
                    imgObj.addProperty("fileName", (pic != null) ? nonNull(pic.getFileName()) : "");
                    imgObj.addProperty("pictureType",
                            (pic != null) ? String.valueOf(pic.getPictureTypeEnum()) : "UNKNOWN");
                    imgObj.addProperty("sizeBytes",
                            ((pic != null) && (pic.getData() != null)) ? pic.getData().length : 0);
                    imagesArr.add(imgObj);
                }
                out.add("images", imagesArr);
                out.add("footnotes", footnotesJson(doc));
                out.add("comments", commentsJson(doc));
                out.addProperty("text", extractFullText(doc, OfficeSandbox.MAX_TEXT_CHARS));
                return out;
            }
        });
    }

    JsonObject inspect(Path webPath, Path file) throws IOException {
        String ext = OfficeSandbox.extensionOf(file);
        boolean hasMacros = MacroEngine.hasVbaProject(file);
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, null);
                XWPFDocument doc = new XWPFDocument(in)) {
            JsonObject out = OfficeJson.ok();
            out.addProperty("format", ext);
            out.addProperty("macroEnabled", MacroEngine.isMacroEnabledExtension(ext));
            out.addProperty("hasMacros", hasMacros);
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("sizeBytes", Files.size(file));
            out.add("properties", readDocumentProperties(doc));
            out.addProperty("paragraphCount", doc.getParagraphs().size());
            out.addProperty("tableCount", doc.getTables().size());
            out.addProperty("headerCount", doc.getHeaderList().size());
            out.addProperty("footerCount", doc.getFooterList().size());
            out.addProperty("imageCount", collectEmbeddedPictures(doc).size());
            out.addProperty("footnoteCount", doc.getFootnotes().size());
            XWPFComment[] cmts = doc.getComments();
            out.addProperty("commentCount", (cmts != null) ? cmts.length : 0);
            return out;
        }
    }

    String extractPlainText(Path file, int maxChars) throws IOException {
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, null);
                XWPFDocument doc = new XWPFDocument(in)) {
            return extractFullText(doc, maxChars);
        }
    }

    JsonObject extractText(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");

        return OfficeClassLoader.runIO(() -> {
            String text = extractPlainText(file, OfficeSandbox.MAX_TEXT_CHARS);
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("text", text);
            out.addProperty("length", text.length());
            return out;
        });
    }

    JsonObject appendParagraph(String path, String paragraphJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        JsonElement pEl = OfficeJson.parseCellValueInput(paragraphJson, OfficeI18n.get("office.ctx.wordParagraph"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(target)) {
                XWPFParagraph p = doc.createParagraph();
                if (pEl.isJsonObject()) {
                    applyParagraphSpec(p, pEl.getAsJsonObject());
                } else if (!pEl.isJsonNull()) {
                    p.createRun().setText(pEl.getAsString());
                }
                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("paragraphCount", doc.getParagraphs().size());
                out.addProperty("text", nonNull(p.getText()));
                return out;
            }
        });
    }

    JsonObject appendTable(String path, String tableJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        JsonObject tableSpec = OfficeJson.parseObject(tableJson, OfficeI18n.get("office.ctx.wordTable"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(target)) {
                XWPFTable table = createTableFromSpec(doc, tableSpec);
                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("tableCount", doc.getTables().size());
                out.addProperty("rowCount", table.getNumberOfRows());
                return out;
            }
        });
    }

    JsonObject insertImage(String path, String imagePath, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imagePath);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(target)) {
                addImageParagraph(doc, img, opts);
                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("imagePath", OfficeSandbox.relativeDisplayPath(webPath, img.path()));
                out.addProperty("imageCount", collectEmbeddedPictures(doc).size());
                return out;
            }
        });
    }

    JsonObject replaceText(String path, String replacementsJson, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path source = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        Path destination = hasOutput
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "docx", "docm")
                : source;
        JsonObject repObj = OfficeJson.parseObject(replacementsJson, OfficeI18n.get("office.ctx.wordReplacements"));
        Map<String, String> replacements = toReplacementMap(repObj);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(source);
                    XWPFDocument doc = new XWPFDocument(in)) {
                int count = replaceAllInDocument(doc, replacements);
                OfficeSandbox.atomicWrite(destination, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("replacementCount", count);
                return out;
            }
        });
    }

    JsonObject apply(String path, String operationsJson, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path source = hasOutput
                ? OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm")
                : OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        Path destination = hasOutput
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "docx", "docm")
                : source;

        JsonArray ops = OfficeJson.parseArray(operationsJson, OfficeI18n.get("office.ctx.wordOperations"));
        if (ops.size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.word.tooManyOperations", ops.size(), MAX_OPERATIONS));
        }

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(source)) {
                int applied = 0;
                for (int i = 0; i < ops.size(); i++) {
                    JsonElement el = ops.get(i);
                    if ((el == null) || !el.isJsonObject()) {
                        throw new IllegalArgumentException(
                                OfficeI18n.get("office.json.mustBeObject", "operations[" + i + "]"));
                    }
                    executeBatchOperation(doc, el.getAsJsonObject(), webPath);
                    applied++;
                }
                OfficeSandbox.atomicWrite(destination, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("operationsApplied", applied);
                out.addProperty("paragraphCount", doc.getParagraphs().size());
                out.addProperty("tableCount", doc.getTables().size());
                return out;
            }
        });
    }

    JsonObject find(String path, String query, String optionsJson) throws IOException {
        if ((query == null) || query.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "query"));
        }
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        boolean regex = OfficeJson.optBoolean(opts, "regex", false);
        boolean matchCase = OfficeJson.optBoolean(opts, "matchCase", OfficeJson.optBoolean(opts, "caseSensitive", false));
        int limit = Math.clamp(OfficeJson.optInt(opts, "limit", 500), 1, 5000);
        Pattern pattern = regex
                ? Pattern.compile(query, matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                : null;

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                    XWPFDocument doc = new XWPFDocument(in)) {
                JsonArray matches = new JsonArray();
                boolean truncated = collectDocumentMatches(doc, query, pattern, matchCase, limit, matches);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("matchCount", matches.size());
                out.addProperty("truncated", truncated);
                out.add("matches", matches);
                return out;
            }
        });
    }

    JsonObject setHeader(String path, String specJson) throws IOException {
        return updateHeaderFooterDoc(path, true, specJson);
    }

    JsonObject setFooter(String path, String specJson) throws IOException {
        return updateHeaderFooterDoc(path, false, specJson);
    }

    private JsonObject updateHeaderFooterDoc(String path, boolean isHeader, String specJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        JsonElement specEl = OfficeJson.parseCellValueInput(specJson, OfficeI18n.get("office.ctx.wordParagraph"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(target)) {
                applyHeaderFooter(doc, isHeader, specEl);
                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty(isHeader ? "headerCount" : "footerCount",
                        isHeader ? doc.getHeaderList().size() : doc.getFooterList().size());
                return out;
            }
        });
    }

    JsonObject addTableRow(String path, int tableIndex, String cellsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        JsonArray cellsArr = OfficeJson.parseArray(cellsJson, OfficeI18n.get("office.ctx.wordTable"));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XWPFDocument doc = new XWPFDocument(in)) {
                XWPFTable tbl = resolveTable(doc, tableIndex);
                Integer insertAt = OfficeJson.optInt(opts, "insertAt");
                int rowIndex = insertTableRowAt(tbl, cellsArr, insertAt);
                OfficeSandbox.atomicWrite(file, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("tableIndex", tableIndex);
                out.addProperty("rowIndex", rowIndex);
                out.addProperty("rowCount", tbl.getNumberOfRows());
                return out;
            }
        });
    }

    JsonObject deleteTableRow(String path, int tableIndex, int rowIndex) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XWPFDocument doc = new XWPFDocument(in)) {
                XWPFTable tbl = resolveTable(doc, tableIndex);
                if ((rowIndex < 0) || (rowIndex >= tbl.getNumberOfRows())) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", rowIndex));
                }
                tbl.removeRow(rowIndex);
                OfficeSandbox.atomicWrite(file, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("tableIndex", tableIndex);
                out.addProperty("deletedRowIndex", rowIndex);
                out.addProperty("rowCount", tbl.getNumberOfRows());
                return out;
            }
        });
    }

    JsonObject updateTableCell(String path, int tableIndex, int rowIndex, int colIndex, String cellJson)
            throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        JsonElement cellEl = OfficeJson.parseCellValueInput(cellJson, OfficeI18n.get("office.ctx.wordParagraph"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XWPFDocument doc = new XWPFDocument(in)) {
                XWPFTable tbl = resolveTable(doc, tableIndex);
                applyTableCellUpdate(tbl, rowIndex, colIndex, cellEl);
                OfficeSandbox.atomicWrite(file, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("tableIndex", tableIndex);
                out.addProperty("rowIndex", rowIndex);
                out.addProperty("colIndex", colIndex);
                out.addProperty("text", nonNull(tbl.getRow(rowIndex).getCell(colIndex).getTextRecursively()));
                return out;
            }
        });
    }

    JsonObject setPageSetup(String path, String setupJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "docx", "docm");
        JsonObject spec = OfficeJson.parseObject(setupJson, OfficeI18n.get("office.ctx.wordPageSetup"));

        return OfficeClassLoader.runIO(() -> {
            try (XWPFDocument doc = openOrCreateDocument(target)) {
                applyWordPageSetup(doc, spec);
                OfficeSandbox.atomicWrite(target, doc::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("orientation", OfficeJson.optString(spec, "orientation", "portrait"));
                return out;
            }
        });
    }

    JsonObject merge(String pathsJson, String outputPath, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        JsonArray pathArr = OfficeJson.parseArray(pathsJson, OfficeI18n.get("office.ctx.wordMergePaths"));
        if (pathArr.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.word.emptyMerge"));
        }
        List<Path> inputs = new ArrayList<>(pathArr.size());
        for (int i = 0; i < pathArr.size(); i++) {
            JsonElement el = pathArr.get(i);
            if ((el == null) || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldString", "paths[" + i + "]"));
            }
            inputs.add(OfficeSandbox.resolveReadFile(webPath, el.getAsString(), "docx", "docm"));
        }
        Path destination = OfficeSandbox.resolveWriteFile(webPath, outputPath, "docx", "docm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        boolean pageBreakBetween = OfficeJson.optBoolean(opts, "pageBreak", true);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream firstIn = OfficeCrypto.openStreamMaybeDecrypt(inputs.get(0), null);
                    XWPFDocument merged = new XWPFDocument(firstIn)) {
                for (int i = 1; i < inputs.size(); i++) {
                    if (pageBreakBetween) {
                        merged.createParagraph().setPageBreak(true);
                    }
                    try (InputStream nextIn = OfficeCrypto.openStreamMaybeDecrypt(inputs.get(i), null);
                            XWPFDocument src = new XWPFDocument(nextIn)) {
                        appendWordDocumentContent(merged, src);
                    }
                }
                OfficeSandbox.atomicWrite(destination, merged::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("mergedDocuments", inputs.size());
                out.addProperty("paragraphCount", merged.getParagraphs().size());
                out.addProperty("tableCount", merged.getTables().size());
                return out;
            }
        });
    }

    JsonObject extractImages(String path, String outputDir, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        return OfficeClassLoader.runIO(() -> extractImages(webPath, file, outputDir, password));
    }

    JsonObject extractImages(Path webPath, Path file, String outputDir, String password) throws IOException {
        Path outDir = OfficeSandbox.resolveOutputDirectory(webPath, outputDir);
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                XWPFDocument doc = new XWPFDocument(in)) {
            JsonArray saved = new JsonArray();
            int index = 1;
            for (XWPFPictureData pic : doc.getAllPictures()) {
                if ((pic == null) || (pic.getData() == null)) {
                    continue;
                }
                String mime = (pic.getPackagePart() != null) ? pic.getPackagePart().getContentType() : "";
                saved.add(Office.saveExtractedImage(
                        webPath, outDir, index++, pic.suggestFileExtension(), mime, pic.getData()));
            }
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("outputDir", OfficeSandbox.relativeDisplayPath(webPath, outDir));
            out.addProperty("imageCount", saved.size());
            out.add("images", saved);
            return out;
        }
    }

    // ---- Shared Cross-Run Replacement Helpers (also used by TemplateEngine) ----

    static int replaceAllInDocument(XWPFDocument doc, Map<String, String> replacements) {
        if (replacements.isEmpty()) {
            return 0;
        }
        Pattern pattern = buildAlternationPattern(replacements.keySet());
        int count = 0;
        for (XWPFParagraph p : doc.getParagraphs()) {
            count += replaceInParagraph(p, pattern, replacements);
        }
        for (XWPFTable table : doc.getTables()) {
            count += replaceInTable(table, pattern, replacements);
        }
        for (XWPFHeader header : doc.getHeaderList()) {
            count += replaceInBody(header, pattern, replacements);
        }
        for (XWPFFooter footer : doc.getFooterList()) {
            count += replaceInBody(footer, pattern, replacements);
        }
        return count;
    }

    static int replaceInBody(IBody body, Pattern pattern, Map<String, String> replacements) {
        int count = 0;
        for (XWPFParagraph p : body.getParagraphs()) {
            count += replaceInParagraph(p, pattern, replacements);
        }
        for (XWPFTable table : body.getTables()) {
            count += replaceInTable(table, pattern, replacements);
        }
        return count;
    }

    static int replaceInTable(XWPFTable table, Pattern pattern, Map<String, String> replacements) {
        int count = 0;
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                count += replaceInBody(cell, pattern, replacements);
            }
        }
        return count;
    }

    static Pattern buildAlternationPattern(Iterable<String> keys) {
        List<String> sorted = new ArrayList<>();
        for (String key : keys) {
            if ((key != null) && !key.isEmpty()) {
                sorted.add(key);
            }
        }
        sorted.sort(Comparator.comparingInt(String::length).reversed());
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                regex.append('|');
            }
            regex.append(Pattern.quote(sorted.get(i)));
        }
        return Pattern.compile(regex.toString());
    }

    static int replaceInParagraph(XWPFParagraph paragraph, Pattern pattern, Map<String, String> replacements) {
        if ((paragraph == null) || (pattern == null) || replacements.isEmpty()) {
            return 0;
        }
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs.isEmpty()) {
            return 0;
        }

        List<RunSpan> spans = new ArrayList<>(runs.size());
        StringBuilder fullText = new StringBuilder();
        for (int i = 0; i < runs.size(); i++) {
            XWPFRun run = runs.get(i);
            String txt = nonNull(run.text());
            int start = fullText.length();
            fullText.append(txt);
            spans.add(new RunSpan(i, start, fullText.length(), txt));
        }

        String textStr = fullText.toString();
        if (textStr.isEmpty()) {
            return 0;
        }

        Matcher matcher = pattern.matcher(textStr);
        List<MatchSpan> matches = new ArrayList<>();
        while (matcher.find()) {
            String key = matcher.group();
            if (replacements.containsKey(key)) {
                matches.add(new MatchSpan(matcher.start(), matcher.end(), nonNull(replacements.get(key))));
            }
        }
        if (matches.isEmpty()) {
            return 0;
        }

        // Apply matches right-to-left so earlier run offsets remain unchanged.
        for (int m = matches.size() - 1; m >= 0; m--) {
            MatchSpan match = matches.get(m);
            int firstIdx = -1;
            int lastIdx = -1;
            for (int i = 0; i < spans.size(); i++) {
                RunSpan span = spans.get(i);
                if (span.start() == span.end()) {
                    continue;
                }
                if ((firstIdx < 0) && (match.start() < span.end()) && (match.end() > span.start())) {
                    firstIdx = i;
                }
                if ((match.start() < span.end()) && (match.end() > span.start())) {
                    lastIdx = i;
                }
            }
            if ((firstIdx < 0) || (lastIdx < 0)) {
                continue;
            }

            RunSpan firstSpan = spans.get(firstIdx);
            RunSpan lastSpan = spans.get(lastIdx);
            int localStart = match.start() - firstSpan.start();
            int localEnd = match.end() - lastSpan.start();
            String prefix = firstSpan.text().substring(0, localStart);
            String suffix = lastSpan.text().substring(localEnd);

            if (firstIdx == lastIdx) {
                String updated = prefix + match.replacement() + suffix;
                setRunText(runs.get(firstIdx), updated);
                spans.set(firstIdx, new RunSpan(firstIdx, firstSpan.start(),
                        firstSpan.start() + updated.length(), updated));
            } else {
                String updatedFirst = prefix + match.replacement();
                setRunText(runs.get(firstIdx), updatedFirst);
                spans.set(firstIdx, new RunSpan(firstIdx, firstSpan.start(),
                        firstSpan.start() + updatedFirst.length(), updatedFirst));

                for (int k = firstIdx + 1; k < lastIdx; k++) {
                    setRunText(runs.get(k), "");
                    RunSpan mid = spans.get(k);
                    spans.set(k, new RunSpan(k, mid.start(), mid.start(), ""));
                }
                setRunText(runs.get(lastIdx), suffix);
                spans.set(lastIdx, new RunSpan(lastIdx, lastSpan.start(),
                        lastSpan.start() + suffix.length(), suffix));
            }
        }
        return matches.size();
    }

    static void setRunText(XWPFRun run, String text) {
        CTR ctr = run.getCTR();
        while (ctr.sizeOfTArray() > 1) {
            ctr.removeT(ctr.sizeOfTArray() - 1);
        }
        String safe = (text != null) ? text : "";
        if (!safe.contains("\n")) {
            run.setText(safe, 0);
            return;
        }
        String[] lines = safe.split("\r?\n", -1);
        run.setText(lines[0], 0);
        for (int i = 1; i < lines.length; i++) {
            run.addBreak();
            run.setText(lines[i]);
        }
    }

    // ---- Internal Building & Parsing Helpers ----

    private static XWPFDocument openOrCreateDocument(Path target) throws IOException {
        if (Files.exists(target)) {
            try (InputStream in = Files.newInputStream(target)) {
                return new XWPFDocument(in);
            }
        }
        return new XWPFDocument();
    }

    private static void addBlock(XWPFDocument doc, JsonObject block, Path webPath) throws IOException {
        String type = OfficeJson.optString(block, "type", "paragraph").trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "heading" -> addHeading(doc, block);
            case "paragraph" -> applyParagraphSpec(doc.createParagraph(), block);
            case "list" -> addList(doc, block);
            case "table" -> createTableFromSpec(doc, block);
            case "image" -> {
                String imgPath = OfficeJson.requireString(block, "path");
                OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imgPath);
                addImageParagraph(doc, img, block);
            }
            case "pagebreak" -> {
                XWPFParagraph p = doc.createParagraph();
                p.setPageBreak(true);
            }
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.word.unknownBlockType", type));
        }
    }

    private static void addHeading(XWPFDocument doc, JsonObject spec) {
        int level = Math.clamp(OfficeJson.optInt(spec, "level", 1), 1, 6);
        String text = OfficeJson.optString(spec, "text", "");
        XWPFParagraph p = doc.createParagraph();
        applyParagraphAlignmentAndSpacing(p, spec);
        String styleId = "Heading" + level;
        if ((doc.getStyles() != null) && (doc.getStyles().getStyle(styleId) != null)) {
            p.setStyle(styleId);
        }
        if (spec.has("runs")) {
            applyRuns(p, OfficeJson.optArray(spec, "runs"));
        } else {
            XWPFRun run = p.createRun();
            run.setText(text);
            run.setBold(OfficeJson.optBoolean(spec, "bold", true));
            double defaultSize = switch (level) {
                case 1 -> 22.0;
                case 2 -> 18.0;
                case 3 -> 15.0;
                case 4 -> 13.0;
                case 5 -> 12.0;
                default -> 11.0;
            };
            run.setFontSize(OfficeJson.optDouble(spec, "fontSize", defaultSize));
            String color = OfficeJson.optString(spec, "color");
            if (color != null) {
                run.setColor(normalizeHexColor(color));
            }
            String fontName = OfficeJson.optString(spec, "fontName");
            if (fontName != null) {
                run.setFontFamily(fontName);
            }
        }
    }

    private static void applyParagraphSpec(XWPFParagraph p, JsonObject spec) {
        applyParagraphAlignmentAndSpacing(p, spec);
        if (OfficeJson.optBoolean(spec, "pageBreakBefore", false)) {
            p.setPageBreak(true);
        }
        String style = OfficeJson.optString(spec, "style");
        if ((style != null) && !style.trim().isEmpty()) {
            p.setStyle(style.trim());
        }
        JsonArray runs = OfficeJson.optArray(spec, "runs");
        if (runs != null) {
            applyRuns(p, runs);
        } else {
            populateSingleRunSpec(p, spec);
        }
    }

    private static void applyParagraphAlignmentAndSpacing(XWPFParagraph p, JsonObject spec) {
        String align = OfficeJson.optString(spec, "align");
        if (align != null) {
            p.setAlignment(parseAlignment(align));
        }
        Integer beforePt = OfficeJson.optInt(spec, "spacingBefore");
        if (beforePt != null) {
            p.setSpacingBefore(beforePt.intValue() * 20);
        }
        Integer afterPt = OfficeJson.optInt(spec, "spacingAfter");
        if (afterPt != null) {
            p.setSpacingAfter(afterPt.intValue() * 20);
        }
    }

    private static void applyRuns(XWPFParagraph p, JsonArray runs) {
        if (runs == null) {
            return;
        }
        for (int i = 0; i < runs.size(); i++) {
            JsonElement el = runs.get(i);
            if ((el == null) || el.isJsonNull()) {
                continue;
            }
            if (el.isJsonPrimitive()) {
                setRunText(p.createRun(), el.getAsString());
            } else if (el.isJsonObject()) {
                populateSingleRunSpec(p, el.getAsJsonObject());
            } else {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.json.mustBeObject", "runs[" + i + "]"));
            }
        }
    }

    private static void populateSingleRunSpec(XWPFParagraph p, JsonObject spec) {
        String field = OfficeJson.optString(spec, "field");
        if ((field != null) && !field.trim().isEmpty()) {
            appendSimpleField(p, field.trim().toUpperCase(Locale.ROOT));
            return;
        }
        String url = OfficeJson.optString(spec, "url", OfficeJson.optString(spec, "href"));
        if ((url != null) && !url.trim().isEmpty()) {
            String safeUrl = validateSafeHyperlink(url);
            XWPFHyperlinkRun linkRun = p.createHyperlinkRun(safeUrl);
            String text = OfficeJson.optString(spec, "text", safeUrl);
            setRunText(linkRun, text);
            if (!spec.has("color")) {
                linkRun.setColor("0563C1");
            }
            if (!spec.has("underline")) {
                linkRun.setUnderline(UnderlinePatterns.SINGLE);
            }
            applyRunStyle(linkRun, spec);
            return;
        }
        XWPFRun run = p.createRun();
        setRunText(run, OfficeJson.optString(spec, "text", ""));
        applyRunStyle(run, spec);
    }

    private static void appendSimpleField(XWPFParagraph p, String instr) {
        CTSimpleField fld = p.getCTP().addNewFldSimple();
        fld.setInstr(instr);
    }

    private static String validateSafeHyperlink(String rawUrl) {
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || (trimmed.indexOf('\r') >= 0) || (trimmed.indexOf('\n') >= 0)) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawUrl));
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawUrl));
        }
        return trimmed;
    }

    private static void applyRunStyle(XWPFRun run, JsonObject spec) {
        Boolean bold = OfficeJson.optBoolean(spec, "bold");
        if (bold != null) {
            run.setBold(bold.booleanValue());
        }
        Boolean italic = OfficeJson.optBoolean(spec, "italic");
        if (italic != null) {
            run.setItalic(italic.booleanValue());
        }
        Boolean strike = OfficeJson.optBoolean(spec, "strike");
        if (strike != null) {
            run.setStrikeThrough(strike.booleanValue());
        }
        if (spec.has("underline")) {
            JsonElement uEl = spec.get("underline");
            if (uEl.isJsonPrimitive() && uEl.getAsJsonPrimitive().isBoolean()) {
                run.setUnderline(uEl.getAsBoolean() ? UnderlinePatterns.SINGLE : UnderlinePatterns.NONE);
            } else if (uEl.isJsonPrimitive() && uEl.getAsJsonPrimitive().isString()) {
                run.setUnderline(switch (uEl.getAsString().trim().toLowerCase(Locale.ROOT)) {
                    case "single" -> UnderlinePatterns.SINGLE;
                    case "double" -> UnderlinePatterns.DOUBLE;
                    default -> UnderlinePatterns.NONE;
                });
            }
        }
        String fontName = OfficeJson.optString(spec, "fontName");
        if (fontName != null) {
            run.setFontFamily(fontName);
        }
        Double fontSize = OfficeJson.optDouble(spec, "fontSize");
        if (fontSize != null) {
            run.setFontSize(fontSize.doubleValue());
        }
        String color = OfficeJson.optString(spec, "color");
        if (color != null) {
            run.setColor(normalizeHexColor(color));
        }
    }

    private static void addList(XWPFDocument doc, JsonObject spec) {
        boolean ordered = OfficeJson.optBoolean(spec, "ordered", false);
        JsonArray items = OfficeJson.optArray(spec, "items");
        if ((items == null) || items.isEmpty()) {
            return;
        }
        BigInteger numId = createListNumId(doc, ordered);
        for (int i = 0; i < items.size(); i++) {
            JsonElement itemEl = items.get(i);
            XWPFParagraph p = doc.createParagraph();
            p.setNumID(numId);
            p.setNumILvl(BigInteger.ZERO);
            if ((itemEl != null) && itemEl.isJsonObject()) {
                applyParagraphSpec(p, itemEl.getAsJsonObject());
            } else if ((itemEl != null) && !itemEl.isJsonNull()) {
                XWPFRun run = p.createRun();
                setRunText(run, itemEl.getAsString());
                applyRunStyle(run, spec);
            }
        }
    }

    private static BigInteger createListNumId(XWPFDocument doc, boolean ordered) {
        XWPFNumbering numbering = doc.getNumbering();
        if (numbering == null) {
            numbering = doc.createNumbering();
        }
        BigInteger abstractId = BigInteger.valueOf(numbering.getAbstractNums().size() + 1L);
        while (numbering.getAbstractNum(abstractId) != null) {
            abstractId = abstractId.add(BigInteger.ONE);
        }
        CTAbstractNum ctAbstractNum = CTAbstractNum.Factory.newInstance();
        ctAbstractNum.setAbstractNumId(abstractId);
        CTLvl lvl = ctAbstractNum.addNewLvl();
        lvl.setIlvl(BigInteger.ZERO);
        if (ordered) {
            lvl.addNewNumFmt().setVal(STNumberFormat.DECIMAL);
            lvl.addNewLvlText().setVal("%1.");
            lvl.addNewStart().setVal(BigInteger.ONE);
        } else {
            lvl.addNewNumFmt().setVal(STNumberFormat.BULLET);
            lvl.addNewLvlText().setVal("\u2022");
        }
        var pPr = lvl.addNewPPr();
        var ind = pPr.addNewInd();
        ind.setLeft(BigInteger.valueOf(720));
        ind.setHanging(BigInteger.valueOf(360));

        XWPFAbstractNum abstractNum = new XWPFAbstractNum(ctAbstractNum, numbering);
        BigInteger registeredAbstractId = numbering.addAbstractNum(abstractNum);
        return numbering.addNum(registeredAbstractId);
    }

    private static XWPFTable createTableFromSpec(XWPFDocument doc, JsonObject spec) {
        List<String> headers = OfficeJson.optStringList(spec, "headers");
        JsonArray rows = OfficeJson.optArray(spec, "rows");
        JsonObject style = OfficeJson.optObject(spec, "style");

        int numCols = (headers != null) ? headers.size() : 0;
        if (rows != null) {
            for (JsonElement rowEl : rows) {
                if ((rowEl != null) && rowEl.isJsonArray()) {
                    numCols = Math.max(numCols, rowEl.getAsJsonArray().size());
                }
            }
        }
        if (numCols <= 0) {
            numCols = 1;
        }

        int totalRows = ((headers != null) ? 1 : 0) + ((rows != null) ? rows.size() : 0);
        if (totalRows <= 0) {
            totalRows = 1;
        }

        XWPFTable table = doc.createTable(totalRows, numCols);
        String borderColor = (style != null) ? OfficeJson.optString(style, "borderColor", "CCCCCC") : "CCCCCC";
        String cleanBorder = normalizeHexColor(borderColor);
        table.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);
        table.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);
        table.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);
        table.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);
        table.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);
        table.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, cleanBorder);

        String headerFill = (style != null) ? OfficeJson.optString(style, "headerFill", "E8EEF5") : "E8EEF5";
        boolean headerBold = (style == null) || OfficeJson.optBoolean(style, "headerBold", true);
        String headerColor = (style != null) ? OfficeJson.optString(style, "headerColor") : null;
        JsonArray colWidths = (style != null) ? OfficeJson.optArray(style, "colWidths") : null;

        int rowCursor = 0;
        if (headers != null) {
            XWPFTableRow hdrRow = table.getRow(rowCursor++);
            for (int c = 0; c < numCols; c++) {
                XWPFTableCell cell = hdrRow.getCell(c);
                String text = (c < headers.size()) ? nonNull(headers.get(c)) : "";
                if (headerFill != null) {
                    cell.setColor(normalizeHexColor(headerFill));
                }
                XWPFParagraph p = cell.getParagraphs().get(0);
                XWPFRun run = p.createRun();
                setRunText(run, text);
                run.setBold(headerBold);
                if (headerColor != null) {
                    run.setColor(normalizeHexColor(headerColor));
                }
                applyColWidthIfPresent(cell, colWidths, c);
            }
        }

        if (rows != null) {
            for (int r = 0; r < rows.size(); r++) {
                JsonElement rowEl = rows.get(r);
                XWPFTableRow tblRow = table.getRow(rowCursor++);
                if ((rowEl == null) || !rowEl.isJsonArray()) {
                    continue;
                }
                JsonArray rowArr = rowEl.getAsJsonArray();
                for (int c = 0; c < numCols; c++) {
                    XWPFTableCell cell = tblRow.getCell(c);
                    applyColWidthIfPresent(cell, colWidths, c);
                    if (c >= rowArr.size()) {
                        continue;
                    }
                    JsonElement cellEl = rowArr.get(c);
                    if ((cellEl == null) || cellEl.isJsonNull()) {
                        continue;
                    }
                    XWPFParagraph p = cell.getParagraphs().get(0);
                    if (cellEl.isJsonObject()) {
                        JsonObject cObj = cellEl.getAsJsonObject();
                        String fill = OfficeJson.optString(cObj, "fill");
                        if (fill != null) {
                            cell.setColor(normalizeHexColor(fill));
                        }
                        applyParagraphSpec(p, cObj);
                    } else {
                        XWPFRun run = p.createRun();
                        setRunText(run, cellEl.getAsString());
                    }
                }
            }
        }
        return table;
    }

    private static void applyColWidthIfPresent(XWPFTableCell cell, JsonArray colWidths, int colIdx) {
        if ((colWidths != null) && (colIdx < colWidths.size())) {
            JsonElement wEl = colWidths.get(colIdx);
            if ((wEl != null) && wEl.isJsonPrimitive() && wEl.getAsJsonPrimitive().isNumber()) {
                double pt = wEl.getAsDouble();
                cell.setWidth(String.valueOf(Math.max(100, Math.round(pt * 20.0))));
            }
        }
    }

    static void addImageToParagraph(XWPFParagraph p, OfficeSandbox.ImageData img, JsonObject opts) throws IOException {
        double widthPt;
        double heightPt;
        Double reqW = (opts != null) ? OfficeJson.optDouble(opts, "widthPt") : null;
        Double reqH = (opts != null) ? OfficeJson.optDouble(opts, "heightPt") : null;
        double naturalWidthPt = img.widthPx() * 72.0 / 96.0;
        double naturalHeightPt = img.heightPx() * 72.0 / 96.0;
        double aspect = (naturalHeightPt > 0) ? (naturalWidthPt / naturalHeightPt) : 1.0;

        if ((reqW != null) && (reqH != null)) {
            widthPt = reqW.doubleValue();
            heightPt = reqH.doubleValue();
        } else if (reqW != null) {
            widthPt = reqW.doubleValue();
            heightPt = widthPt / aspect;
        } else if (reqH != null) {
            heightPt = reqH.doubleValue();
            widthPt = heightPt * aspect;
        } else {
            widthPt = Math.min(naturalWidthPt, DEFAULT_IMAGE_MAX_WIDTH_PT);
            heightPt = widthPt / aspect;
        }

        if (opts != null) {
            String align = OfficeJson.optString(opts, "align");
            if (align != null) {
                p.setAlignment(parseAlignment(align));
            }
        }

        String fileName = (img.path().getFileName() != null)
                ? img.path().getFileName().toString()
                : ("image." + img.extension());
        XWPFRun run = p.createRun();
        try (ByteArrayInputStream bin = new ByteArrayInputStream(img.bytes())) {
            run.addPicture(bin, img.pictureType(), fileName, Units.toEMU(widthPt), Units.toEMU(heightPt));
        } catch (InvalidFormatException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
    }

    private static void addImageParagraph(XWPFDocument doc, OfficeSandbox.ImageData img, JsonObject opts)
            throws IOException {
        XWPFParagraph p = doc.createParagraph();
        addImageToParagraph(p, img, opts);
        String caption = (opts != null) ? OfficeJson.optString(opts, "caption") : null;
        if ((caption != null) && !caption.isEmpty()) {
            XWPFParagraph capPara = doc.createParagraph();
            if (opts != null) {
                String align = OfficeJson.optString(opts, "align");
                if (align != null) {
                    capPara.setAlignment(parseAlignment(align));
                }
            }
            XWPFRun capRun = capPara.createRun();
            capRun.setText(caption);
            capRun.setItalic(true);
            capRun.setFontSize(9.5);
        }
    }

    private static void executeBatchOperation(XWPFDocument doc, JsonObject opObj, Path webPath) throws IOException {
        String op = OfficeJson.optString(opObj, "op");
        if ((op == null) || op.trim().isEmpty()) {
            op = OfficeJson.requireString(opObj, "type");
        }
        String normalizedOp = op.trim().toLowerCase(Locale.ROOT);

        switch (normalizedOp) {
            case "addheading" -> addHeading(doc, opObj);
            case "addparagraph" -> applyParagraphSpec(doc.createParagraph(), opObj);
            case "addlist" -> addList(doc, opObj);
            case "addtable" -> createTableFromSpec(doc, opObj);
            case "addtablerow" -> {
                int tableIdx = OfficeJson.optInt(opObj, "tableIndex", 0);
                XWPFTable tbl = resolveTable(doc, tableIdx);
                JsonArray cells = OfficeJson.optArray(opObj, "cells");
                if (cells == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldArray", "cells"));
                }
                insertTableRowAt(tbl, cells, OfficeJson.optInt(opObj, "insertAt"));
            }
            case "deletetablerow" -> {
                int tableIdx = OfficeJson.optInt(opObj, "tableIndex", 0);
                int rowIdx = OfficeJson.optInt(opObj, "row", OfficeJson.optInt(opObj, "rowIndex", 0));
                XWPFTable tbl = resolveTable(doc, tableIdx);
                if ((rowIdx < 0) || (rowIdx >= tbl.getNumberOfRows())) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", rowIdx));
                }
                tbl.removeRow(rowIdx);
            }
            case "updatetablecell" -> {
                int tableIdx = OfficeJson.optInt(opObj, "tableIndex", 0);
                int rowIdx = OfficeJson.optInt(opObj, "row", 0);
                int colIdx = OfficeJson.optInt(opObj, "col", 0);
                XWPFTable tbl = resolveTable(doc, tableIdx);
                applyTableCellUpdate(tbl, rowIdx, colIdx, opObj);
            }
            case "insertimage" -> {
                String imgPath = OfficeJson.optString(opObj, "imagePath", OfficeJson.optString(opObj, "path"));
                if ((imgPath == null) || imgPath.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "imagePath"));
                }
                OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imgPath);
                addImageParagraph(doc, img, opObj);
            }
            case "addpagebreak" -> doc.createParagraph().setPageBreak(true);
            case "replacetext" -> {
                JsonObject repObj = OfficeJson.optObject(opObj, "replacements");
                if (repObj == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldObject", "replacements"));
                }
                replaceAllInDocument(doc, toReplacementMap(repObj));
            }
            case "setheader" -> applyHeaderFooter(doc, true, opObj.has("value") ? opObj.get("value") : opObj);
            case "setfooter" -> applyHeaderFooter(doc, false, opObj.has("value") ? opObj.get("value") : opObj);
            case "setpagesetup" -> {
                JsonObject setup = OfficeJson.optObject(opObj, "pageSetup");
                applyWordPageSetup(doc, (setup != null) ? setup : opObj);
            }
            case "deleteparagraph" -> {
                int idx = OfficeJson.optInt(opObj, "index", -1);
                List<XWPFParagraph> paras = doc.getParagraphs();
                if ((idx < 0) || (idx >= paras.size())) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", idx));
                }
                int pos = doc.getPosOfParagraph(paras.get(idx));
                if (pos >= 0) {
                    doc.removeBodyElement(pos);
                }
            }
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.word.unknownOperation", op));
        }
    }

    private static void applyHeaderFooter(XWPFDocument doc, boolean isHeader, JsonElement specEl) {
        if ((specEl == null) || specEl.isJsonNull()) {
            return;
        }
        XWPFHeaderFooterPolicy policy = doc.getHeaderFooterPolicy();
        if (policy == null) {
            policy = doc.createHeaderFooterPolicy();
        }
        XWPFHeaderFooter target = isHeader
                ? policy.getDefaultHeader()
                : policy.getDefaultFooter();
        if (target == null) {
            target = isHeader
                    ? doc.createHeader(HeaderFooterType.DEFAULT)
                    : doc.createFooter(HeaderFooterType.DEFAULT);
        } else {
            target.clearHeaderFooter();
        }
        XWPFParagraph p = target.createParagraph();
        if (specEl.isJsonObject()) {
            JsonObject obj = specEl.getAsJsonObject();
            applyParagraphAlignmentAndSpacing(p, obj);
            if (obj.has("runs")) {
                applyRuns(p, OfficeJson.optArray(obj, "runs"));
            } else {
                String text = OfficeJson.optString(obj, "text");
                if ((text != null) && (text.contains("{{PAGE}}") || text.contains("{{NUMPAGES}}"))) {
                    writeTextWithPageTokens(p, text, obj);
                } else if (text != null) {
                    populateSingleRunSpec(p, obj);
                }
                if (OfficeJson.optBoolean(obj, "pageNumbers", false)) {
                    appendPageXOfY(p, obj);
                }
            }
        } else {
            String raw = specEl.getAsString();
            if (raw.contains("{{PAGE}}") || raw.contains("{{NUMPAGES}}")) {
                writeTextWithPageTokens(p, raw, null);
            } else {
                setRunText(p.createRun(), raw);
            }
        }
    }

    private static void writeTextWithPageTokens(XWPFParagraph p, String text, JsonObject styleSpec) {
        Pattern tokenPat = Pattern.compile("\\{\\{(PAGE|NUMPAGES)}}");
        Matcher m = tokenPat.matcher(text);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) {
                XWPFRun run = p.createRun();
                setRunText(run, text.substring(last, m.start()));
                if (styleSpec != null) {
                    applyRunStyle(run, styleSpec);
                }
            }
            appendSimpleField(p, m.group(1));
            last = m.end();
        }
        if (last < text.length()) {
            XWPFRun run = p.createRun();
            setRunText(run, text.substring(last));
            if (styleSpec != null) {
                applyRunStyle(run, styleSpec);
            }
        }
    }

    private static void appendPageXOfY(XWPFParagraph p, JsonObject styleSpec) {
        if (!p.getRuns().isEmpty() || !nonNull(p.getText()).isEmpty()) {
            XWPFRun sep = p.createRun();
            setRunText(sep, "  ");
        }
        XWPFRun prefix = p.createRun();
        setRunText(prefix, "Page ");
        if (styleSpec != null) {
            applyRunStyle(prefix, styleSpec);
        }
        appendSimpleField(p, "PAGE");
        XWPFRun mid = p.createRun();
        setRunText(mid, " / ");
        if (styleSpec != null) {
            applyRunStyle(mid, styleSpec);
        }
        appendSimpleField(p, "NUMPAGES");
    }

    private static XWPFTable resolveTable(XWPFDocument doc, int tableIndex) {
        List<XWPFTable> tables = doc.getTables();
        if ((tableIndex < 0) || (tableIndex >= tables.size())) {
            throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", tableIndex));
        }
        return tables.get(tableIndex);
    }

    private static int insertTableRowAt(XWPFTable tbl, JsonArray cellsArr, Integer insertAt) {
        int rowCount = tbl.getNumberOfRows();
        int targetIdx = (insertAt != null) ? Math.clamp(insertAt.intValue(), 0, rowCount) : rowCount;
        XWPFTableRow row = (targetIdx < rowCount) ? tbl.insertNewTableRow(targetIdx) : tbl.createRow();
        int colCount = Math.max(cellsArr.size(), (rowCount > 0) ? tbl.getRow(0).getTableCells().size() : cellsArr.size());
        while (row.getTableCells().size() < colCount) {
            row.addNewTableCell();
        }
        for (int c = 0; c < cellsArr.size(); c++) {
            XWPFTableCell cell = row.getCell(c);
            populateTableCellElement(cell, cellsArr.get(c));
        }
        return targetIdx;
    }

    private static void applyTableCellUpdate(XWPFTable tbl, int rowIdx, int colIdx, JsonElement cellEl) {
        if ((rowIdx < 0) || (rowIdx >= tbl.getNumberOfRows())) {
            throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", rowIdx));
        }
        XWPFTableRow row = tbl.getRow(rowIdx);
        if ((colIdx < 0) || (colIdx >= row.getTableCells().size())) {
            throw new IllegalArgumentException(OfficeI18n.get("office.word.invalidIndex", colIdx));
        }
        populateTableCellElement(row.getCell(colIdx), cellEl);
    }

    private static void populateTableCellElement(XWPFTableCell cell, JsonElement cellEl) {
        for (int p = cell.getParagraphs().size() - 1; p > 0; p--) {
            cell.removeParagraph(p);
        }
        XWPFParagraph p = cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().get(0);
        while (!p.getRuns().isEmpty()) {
            p.removeRun(0);
        }
        if ((cellEl == null) || cellEl.isJsonNull()) {
            return;
        }
        if (cellEl.isJsonObject()) {
            JsonObject cObj = cellEl.getAsJsonObject();
            String fill = OfficeJson.optString(cObj, "fill");
            if (fill != null) {
                cell.setColor(normalizeHexColor(fill));
            }
            applyParagraphSpec(p, cObj);
        } else {
            setRunText(p.createRun(), cellEl.getAsString());
        }
    }

    private static void applyWordPageSetup(XWPFDocument doc, JsonObject spec) {
        CTSectPr sectPr = doc.getDocument().getBody().isSetSectPr()
                ? doc.getDocument().getBody().getSectPr()
                : doc.getDocument().getBody().addNewSectPr();
        CTPageSz pgSz = sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();

        String paper = OfficeJson.optString(spec, "paperSize");
        long wTwips = 11906L; // A4 width
        long hTwips = 16838L; // A4 height
        if ((paper != null) && !paper.trim().isEmpty()) {
            switch (paper.trim().toUpperCase(Locale.ROOT)) {
                case "LETTER" -> {
                    wTwips = 12240L;
                    hTwips = 15840L;
                }
                case "LEGAL" -> {
                    wTwips = 12240L;
                    hTwips = 20160L;
                }
                case "A3" -> {
                    wTwips = 16838L;
                    hTwips = 23811L;
                }
                case "A5" -> {
                    wTwips = 8391L;
                    hTwips = 11906L;
                }
                default -> {
                    wTwips = 11906L;
                    hTwips = 16838L;
                }
            }
        }
        Double customW = OfficeJson.optDouble(spec, "widthPt");
        Double customH = OfficeJson.optDouble(spec, "heightPt");
        if (customW != null) {
            wTwips = Math.max(1440L, Math.round(customW.doubleValue() * 20.0));
        }
        if (customH != null) {
            hTwips = Math.max(1440L, Math.round(customH.doubleValue() * 20.0));
        }

        String orientation = OfficeJson.optString(spec, "orientation");
        if ("landscape".equalsIgnoreCase((orientation != null) ? orientation.trim() : "")) {
            if (wTwips < hTwips) {
                long tmp = wTwips;
                wTwips = hTwips;
                hTwips = tmp;
            }
            pgSz.setOrient(STPageOrientation.LANDSCAPE);
        } else if ("portrait".equalsIgnoreCase((orientation != null) ? orientation.trim() : "")) {
            if (wTwips > hTwips) {
                long tmp = wTwips;
                wTwips = hTwips;
                hTwips = tmp;
            }
            pgSz.setOrient(STPageOrientation.PORTRAIT);
        }
        pgSz.setW(BigInteger.valueOf(wTwips));
        pgSz.setH(BigInteger.valueOf(hTwips));

        CTPageMar pgMar = sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
        setMarginIfPresent(spec, "marginTop", pgMar::setTop);
        setMarginIfPresent(spec, "marginBottom", pgMar::setBottom);
        setMarginIfPresent(spec, "marginLeft", pgMar::setLeft);
        setMarginIfPresent(spec, "marginRight", pgMar::setRight);
        setMarginIfPresent(spec, "marginHeader", pgMar::setHeader);
        setMarginIfPresent(spec, "marginFooter", pgMar::setFooter);
    }

    private static void setMarginIfPresent(JsonObject spec, String key, java.util.function.Consumer<BigInteger> setter) {
        Double pt = OfficeJson.optDouble(spec, key);
        if (pt != null) {
            setter.accept(BigInteger.valueOf(Math.max(0L, Math.round(pt.doubleValue() * 20.0))));
        }
    }

    private static void appendWordDocumentContent(XWPFDocument target, XWPFDocument src) throws IOException {
        for (IBodyElement el : src.getBodyElements()) {
            if (el instanceof XWPFParagraph srcPara) {
                XWPFParagraph dstPara = target.createParagraph();
                dstPara.setAlignment(srcPara.getAlignment());
                dstPara.setSpacingBefore(srcPara.getSpacingBefore());
                dstPara.setSpacingAfter(srcPara.getSpacingAfter());
                if ((srcPara.getStyle() != null) && (target.getStyles() != null)
                        && (target.getStyles().getStyle(srcPara.getStyle()) != null)) {
                    dstPara.setStyle(srcPara.getStyle());
                }
                if (srcPara.isPageBreak()) {
                    dstPara.setPageBreak(true);
                }
                for (XWPFRun srcRun : srcPara.getRuns()) {
                    List<XWPFPicture> embedded = srcRun.getEmbeddedPictures();
                    if (!embedded.isEmpty()) {
                        for (XWPFPicture pic : embedded) {
                            XWPFPictureData pData = pic.getPictureData();
                            if ((pData != null) && (pData.getData() != null)) {
                                XWPFRun dstRun = dstPara.createRun();
                                int widthEmu = Units.toEMU(240.0);
                                int heightEmu = Units.toEMU(180.0);
                                try (ByteArrayInputStream bin = new ByteArrayInputStream(pData.getData())) {
                                    dstRun.addPicture(bin, pData.getPictureTypeEnum(),
                                            nonNull(pData.getFileName()), widthEmu, heightEmu);
                                } catch (InvalidFormatException ex) {
                                    throw new IOException(ex.getMessage(), ex);
                                }
                            }
                        }
                    } else {
                        XWPFRun dstRun;
                        if (srcRun instanceof XWPFHyperlinkRun hRun) {
                            var hl = hRun.getHyperlink(src);
                            String url = (hl != null) ? hl.getURL() : null;
                            dstRun = ((url != null) && !url.isEmpty())
                                    ? dstPara.createHyperlinkRun(url)
                                    : dstPara.createRun();
                        } else {
                            dstRun = dstPara.createRun();
                        }
                        setRunText(dstRun, nonNull(srcRun.text()));
                        dstRun.setBold(srcRun.isBold());
                        dstRun.setItalic(srcRun.isItalic());
                        dstRun.setStrikeThrough(srcRun.isStrikeThrough());
                        if (srcRun.getUnderline() != null) {
                            dstRun.setUnderline(srcRun.getUnderline());
                        }
                        if (srcRun.getColor() != null) {
                            dstRun.setColor(srcRun.getColor());
                        }
                        Double fs = srcRun.getFontSizeAsDouble();
                        if (fs != null) {
                            dstRun.setFontSize(fs.doubleValue());
                        }
                        if (srcRun.getFontFamily() != null) {
                            dstRun.setFontFamily(srcRun.getFontFamily());
                        }
                    }
                }
            } else if (el instanceof XWPFTable srcTbl) {
                XWPFTable dstTbl = target.createTable();
                for (int r = dstTbl.getNumberOfRows() - 1; r >= 0; r--) {
                    dstTbl.removeRow(r);
                }
                for (XWPFTableRow srcRow : srcTbl.getRows()) {
                    XWPFTableRow dstRow = dstTbl.createRow();
                    List<XWPFTableCell> srcCells = srcRow.getTableCells();
                    while (dstRow.getTableCells().size() < srcCells.size()) {
                        dstRow.addNewTableCell();
                    }
                    for (int c = 0; c < srcCells.size(); c++) {
                        XWPFTableCell sc = srcCells.get(c);
                        XWPFTableCell dc = dstRow.getCell(c);
                        if (sc.getColor() != null) {
                            dc.setColor(sc.getColor());
                        }
                        XWPFParagraph dp = dc.getParagraphs().isEmpty() ? dc.addParagraph() : dc.getParagraphs().get(0);
                        setRunText(dp.createRun(), nonNull(sc.getTextRecursively()));
                    }
                }
            }
        }
    }

    private static boolean collectDocumentMatches(
            XWPFDocument doc, String query, Pattern pattern, boolean matchCase, int limit, JsonArray out) {
        int pIdx = 0;
        for (XWPFParagraph p : doc.getParagraphs()) {
            String txt = nonNull(p.getText());
            if (matchesWordText(txt, pattern, query, matchCase)) {
                JsonObject m = new JsonObject();
                m.addProperty("location", "body");
                m.addProperty("paragraphIndex", pIdx);
                m.addProperty("text", txt);
                out.add(m);
                if (out.size() >= limit) {
                    return true;
                }
            }
            pIdx++;
        }
        List<XWPFTable> tables = doc.getTables();
        for (int t = 0; t < tables.size(); t++) {
            List<XWPFTableRow> rows = tables.get(t).getRows();
            for (int r = 0; r < rows.size(); r++) {
                List<XWPFTableCell> cells = rows.get(r).getTableCells();
                for (int c = 0; c < cells.size(); c++) {
                    String txt = nonNull(cells.get(c).getTextRecursively());
                    if (matchesWordText(txt, pattern, query, matchCase)) {
                        JsonObject m = new JsonObject();
                        m.addProperty("location", "table");
                        m.addProperty("tableIndex", t);
                        m.addProperty("row", r);
                        m.addProperty("col", c);
                        m.addProperty("text", txt);
                        out.add(m);
                        if (out.size() >= limit) {
                            return true;
                        }
                    }
                }
            }
        }
        for (XWPFHeader hdr : doc.getHeaderList()) {
            String txt = nonNull(hdr.getText()).trim();
            if (matchesWordText(txt, pattern, query, matchCase)) {
                JsonObject m = new JsonObject();
                m.addProperty("location", "header");
                m.addProperty("text", txt);
                out.add(m);
                if (out.size() >= limit) {
                    return true;
                }
            }
        }
        for (XWPFFooter ftr : doc.getFooterList()) {
            String txt = nonNull(ftr.getText()).trim();
            if (matchesWordText(txt, pattern, query, matchCase)) {
                JsonObject m = new JsonObject();
                m.addProperty("location", "footer");
                m.addProperty("text", txt);
                out.add(m);
                if (out.size() >= limit) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesWordText(String candidate, Pattern pattern, String query, boolean matchCase) {
        if ((candidate == null) || candidate.isEmpty()) {
            return false;
        }
        if (pattern != null) {
            return pattern.matcher(candidate).find();
        }
        return matchCase
                ? candidate.contains(query)
                : candidate.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    private static JsonArray footnotesJson(XWPFDocument doc) {
        JsonArray arr = new JsonArray();
        for (XWPFFootnote fn : doc.getFootnotes()) {
            if (fn == null) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : fn.getParagraphs()) {
                String t = nonNull(p.getText()).trim();
                if (!t.isEmpty()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(t);
                }
            }
            String txt = sb.toString();
            if ((fn.getId() != null) && (fn.getId().intValue() > 0) && !txt.isEmpty()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", fn.getId().longValue());
                obj.addProperty("text", txt);
                arr.add(obj);
            }
        }
        return arr;
    }

    private static JsonArray commentsJson(XWPFDocument doc) {
        JsonArray arr = new JsonArray();
        XWPFComment[] comments = doc.getComments();
        if (comments == null) {
            return arr;
        }
        for (XWPFComment c : comments) {
            if (c == null) {
                continue;
            }
            JsonObject obj = new JsonObject();
            obj.addProperty("id", nonNull(c.getId()));
            obj.addProperty("author", nonNull(c.getAuthor()));
            Calendar date = c.getDate();
            if (date != null) {
                obj.addProperty("date", Instant.ofEpochMilli(date.getTimeInMillis()).toString());
            }
            obj.addProperty("text", nonNull(c.getText()));
            arr.add(obj);
        }
        return arr;
    }

    private static JsonObject paragraphToJson(XWPFParagraph p, int index, boolean includeRuns) {
        JsonObject obj = new JsonObject();
        obj.addProperty("index", index);
        obj.addProperty("text", nonNull(p.getText()));
        obj.addProperty("align", p.getAlignment().name().toLowerCase(Locale.ROOT));
        if (p.getStyle() != null) {
            obj.addProperty("style", p.getStyle());
        }
        obj.addProperty("isListItem", p.getNumID() != null);
        if (includeRuns) {
            JsonArray runsArr = new JsonArray();
            for (XWPFRun run : p.getRuns()) {
                JsonObject rObj = new JsonObject();
                rObj.addProperty("text", nonNull(run.text()));
                rObj.addProperty("bold", run.isBold());
                rObj.addProperty("italic", run.isItalic());
                rObj.addProperty("strike", run.isStrikeThrough());
                Double fs = run.getFontSizeAsDouble();
                if (fs != null) {
                    rObj.addProperty("fontSize", fs.doubleValue());
                }
                if (run.getFontFamily() != null) {
                    rObj.addProperty("fontName", run.getFontFamily());
                }
                if (run.getColor() != null) {
                    rObj.addProperty("color", run.getColor());
                }
                runsArr.add(rObj);
            }
            obj.add("runs", runsArr);
        }
        return obj;
    }

    private static JsonObject tableToJson(XWPFTable table, int index) {
        JsonObject obj = new JsonObject();
        obj.addProperty("index", index);
        List<XWPFTableRow> rows = table.getRows();
        obj.addProperty("rowCount", rows.size());
        int maxCols = 0;
        JsonArray rowsArr = new JsonArray();
        for (XWPFTableRow row : rows) {
            List<XWPFTableCell> cells = row.getTableCells();
            maxCols = Math.max(maxCols, cells.size());
            JsonArray rArr = new JsonArray();
            for (XWPFTableCell cell : cells) {
                rArr.add(nonNull(cell.getTextRecursively()));
            }
            rowsArr.add(rArr);
        }
        obj.addProperty("colCount", maxCols);
        obj.add("rows", rowsArr);
        return obj;
    }

    private static String extractFullText(XWPFDocument doc, int maxChars) {
        StringBuilder sb = new StringBuilder();
        for (XWPFHeader header : doc.getHeaderList()) {
            String ht = nonNull(header.getText()).trim();
            if (!ht.isEmpty()) {
                appendLine(sb, ht);
            }
        }
        for (IBodyElement el : doc.getBodyElements()) {
            if (el instanceof XWPFParagraph p) {
                String pt = nonNull(p.getText());
                if (!pt.isEmpty()) {
                    appendLine(sb, pt);
                }
            } else if (el instanceof XWPFTable tbl) {
                for (XWPFTableRow row : tbl.getRows()) {
                    List<XWPFTableCell> cells = row.getTableCells();
                    StringBuilder line = new StringBuilder();
                    for (int c = 0; c < cells.size(); c++) {
                        if (c > 0) {
                            line.append('\t');
                        }
                        line.append(nonNull(cells.get(c).getTextRecursively()).trim());
                    }
                    if (!line.isEmpty()) {
                        appendLine(sb, line.toString());
                    }
                }
            }
            if (sb.length() >= maxChars) {
                return OfficeJson.truncate(sb.toString(), maxChars);
            }
        }
        for (XWPFFooter footer : doc.getFooterList()) {
            String ft = nonNull(footer.getText()).trim();
            if (!ft.isEmpty()) {
                appendLine(sb, ft);
            }
        }
        return OfficeJson.truncate(sb.toString(), maxChars);
    }

    private static void appendLine(StringBuilder sb, String text) {
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(text);
    }

    private static Map<String, String> toReplacementMap(JsonObject repObj) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : repObj.entrySet()) {
            JsonElement val = entry.getValue();
            String strVal;
            if ((val == null) || val.isJsonNull()) {
                strVal = "";
            } else if (val.isJsonPrimitive()) {
                strVal = val.getAsString();
            } else {
                strVal = OfficeJson.toCompactJson(val);
            }
            map.put(entry.getKey(), strVal);
        }
        return map;
    }

    private static ParagraphAlignment parseAlignment(String align) {
        return switch (align.trim().toLowerCase(Locale.ROOT)) {
            case "center" -> ParagraphAlignment.CENTER;
            case "right" -> ParagraphAlignment.RIGHT;
            case "both", "justify" -> ParagraphAlignment.BOTH;
            default -> ParagraphAlignment.LEFT;
        };
    }

    private static String normalizeHexColor(String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (!clean.matches("[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex));
        }
        return clean.toUpperCase(Locale.ROOT);
    }

    private static void applyDocumentProperties(XWPFDocument doc, JsonObject props) {
        if (props == null) {
            return;
        }
        POIXMLProperties.CoreProperties core = doc.getProperties().getCoreProperties();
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
    }

    private static JsonObject readDocumentProperties(XWPFDocument doc) {
        JsonObject out = new JsonObject();
        POIXMLProperties.CoreProperties core = doc.getProperties().getCoreProperties();
        out.addProperty("title", nonNull(core.getTitle()));
        out.addProperty("subject", nonNull(core.getSubject()));
        out.addProperty("creator", nonNull(core.getCreator()));
        out.addProperty("keywords", nonNull(core.getKeywords()));
        out.addProperty("description", nonNull(core.getDescription()));
        return out;
    }

    private static List<XWPFPicture> collectEmbeddedPictures(XWPFDocument doc) {
        List<XWPFPicture> pictures = new ArrayList<>();
        collectPicturesInBody(doc, pictures);
        for (XWPFHeader h : doc.getHeaderList()) {
            collectPicturesInBody(h, pictures);
        }
        for (XWPFFooter f : doc.getFooterList()) {
            collectPicturesInBody(f, pictures);
        }
        return pictures;
    }

    private static void collectPicturesInBody(IBody body, List<XWPFPicture> out) {
        for (XWPFParagraph p : body.getParagraphs()) {
            for (XWPFRun run : p.getRuns()) {
                out.addAll(run.getEmbeddedPictures());
            }
        }
        for (XWPFTable table : body.getTables()) {
            for (XWPFTableRow row : table.getRows()) {
                for (XWPFTableCell cell : row.getTableCells()) {
                    collectPicturesInBody(cell, out);
                }
            }
        }
    }

    private static String nonNull(String s) {
        return (s != null) ? s : "";
    }

    private record RunSpan(int index, int start, int end, String text) {
    }

    private record MatchSpan(int start, int end, String replacement) {
    }
}
