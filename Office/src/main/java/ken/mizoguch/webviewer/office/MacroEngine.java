package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.poifs.macros.Module;
import org.apache.poi.poifs.macros.VBAMacroReader;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * VBA macro engine combining cross-platform Pure Java inspection, copying, and stripping
 * with local-origin-gated Windows Microsoft Office COM automation and LibreOffice fallback.
 */
final class MacroEngine {

    static final String PROPERTY_ALLOW_MACRO = "decotofu.office.allowMacro";
    static final String PROPERTY_ALLOW_REMOTE_MACRO = "decotofu.office.allowRemoteMacro";
    static final int MAX_MACRO_ARGS = 30;
    private static final Pattern MODULE_NAME_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,30}$");
    private static final Pattern MACRO_NAME_PATTERN = Pattern.compile(
            "^(?:(?:'[^'\\p{Cntrl};()=\"`$]{1,128}'|[\\p{L}\\p{N}_.-]{1,128})!)?[\\p{L}_][\\p{L}\\p{N}_]{0,63}(?:\\.[\\p{L}_][\\p{L}\\p{N}_]{0,63}){0,2}$");
    private static final Pattern VBA_PROC_PATTERN = Pattern.compile(
            "(?im)^\\s*(?:(Public|Private|Friend)\\s+)?(?:Static\\s+)?(Sub|Function|Property\\s+(?:Get|Let|Set))\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(([^)]*)\\)");

    private final Office owner_;
    private final MacroComBridge comBridge_;

    MacroEngine(Office owner, MacroComBridge comBridge) {
        owner_ = owner;
        comBridge_ = (comBridge != null) ? comBridge : new MacroComBridge();
    }

    static boolean isMacroExecutionAllowed() {
        String prop = System.getProperty(PROPERTY_ALLOW_MACRO);
        return (prop == null) || !"false".equalsIgnoreCase(prop.trim());
    }

    static boolean isRemoteMacroAllowed() {
        String prop = System.getProperty(PROPERTY_ALLOW_REMOTE_MACRO);
        return (prop != null) && "true".equalsIgnoreCase(prop.trim());
    }

    static boolean isMacroEnabledExtension(String ext) {
        return "xlsm".equalsIgnoreCase(ext)
                || "docm".equalsIgnoreCase(ext)
                || "pptm".equalsIgnoreCase(ext)
                || "xls".equalsIgnoreCase(ext);
    }

    static boolean hasVbaProject(Path file) {
        if ((file == null) || !Files.isRegularFile(file)) {
            return false;
        }
        String ext = OfficeSandbox.extensionOf(file);
        try {
            if ("xls".equals(ext)) {
                try (InputStream in = Files.newInputStream(file);
                        POIFSFileSystem fs = new POIFSFileSystem(in)) {
                    DirectoryNode root = fs.getRoot();
                    return root.hasEntryCaseInsensitive("_VBA_PROJECT_CUR")
                            || root.hasEntryCaseInsensitive("VBA");
                }
            }
            if (!OfficeCrypto.isZipFile(file)) {
                return false;
            }
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(file))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName().toLowerCase(Locale.ROOT);
                    if (name.endsWith("/vbaproject.bin") || "vbaproject.bin".equals(name)) {
                        return true;
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
        return false;
    }

    JsonObject status() throws IOException {
        JsonObject out = OfficeJson.ok();
        out.addProperty("localOrigin", owner_.isLocalOrigin());
        out.addProperty("macroAllowed", isMacroExecutionAllowed());
        out.addProperty("remoteMacroAllowed", isRemoteMacroAllowed());
        out.add("com", detectComAvailability());
        return out;
    }

    JsonObject detect() throws IOException {
        JsonObject out = OfficeJson.ok();
        JsonObject detected = detectComAvailability();
        for (Map.Entry<String, JsonElement> e : detected.entrySet()) {
            out.add(e.getKey(), e.getValue());
        }
        return out;
    }

    JsonObject list(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        boolean hasMacros = hasVbaProject(file);

        return OfficeClassLoader.runIO(() -> {
            JsonArray modulesArr = new JsonArray();
            if (hasMacros) {
                try (InputStream in = Files.newInputStream(file);
                        VBAMacroReader reader = new VBAMacroReader(in)) {
                    Map<String, Module> modules = reader.readMacroModules();
                    for (Map.Entry<String, Module> entry : modules.entrySet()) {
                        Module mod = entry.getValue();
                        String source = (mod.getContent() != null) ? mod.getContent() : "";
                        JsonObject mObj = new JsonObject();
                        mObj.addProperty("name", entry.getKey());
                        mObj.addProperty("type", (mod.geModuleType() != null)
                                ? mod.geModuleType().name()
                                : "Unknown");
                        mObj.addProperty("lineCount", source.isEmpty() ? 0 : source.split("\r?\n", -1).length);
                        mObj.add("procedures", parseProcedures(source));
                        modulesArr.add(mObj);
                    }
                }
            }
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("hasMacros", hasMacros);
            out.addProperty("moduleCount", modulesArr.size());
            out.add("modules", modulesArr);
            return out;
        });
    }

    JsonObject readSource(String path, String moduleName) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        if (!hasVbaProject(file)) {
            throw new IOException(OfficeI18n.get("office.macro.noVbaProject", path));
        }
        String targetModule = ((moduleName != null) && !moduleName.trim().isEmpty())
                ? moduleName.trim()
                : null;

        return OfficeClassLoader.runIO(() -> {
            Map<String, String> macros;
            try (InputStream in = Files.newInputStream(file);
                    VBAMacroReader reader = new VBAMacroReader(in)) {
                macros = reader.readMacros();
            }

            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            if (targetModule != null) {
                String code = macros.get(targetModule);
                if (code == null) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.macro.moduleNotFound", targetModule));
                }
                out.addProperty("moduleName", targetModule);
                out.addProperty("source", code);
            } else {
                JsonObject modulesObj = new JsonObject();
                for (Map.Entry<String, String> entry : macros.entrySet()) {
                    modulesObj.addProperty(entry.getKey(), entry.getValue());
                }
                out.add("modules", modulesObj);
            }
            return out;
        });
    }

    JsonObject copyVbaProject(String sourcePath, String targetPath, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        Path srcFile = OfficeSandbox.resolveReadFile(webPath, sourcePath, "xlsm");
        if (!hasVbaProject(srcFile)) {
            throw new IOException(OfficeI18n.get("office.macro.noVbaProject", sourcePath));
        }
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path targetFile = OfficeSandbox.resolveReadOrNewWriteFile(webPath, targetPath, "xlsx", "xlsm");
        Path destFile = hasOutput
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "xlsm")
                : OfficeSandbox.resolveWriteFile(webPath, targetPath, "xlsm");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream srcIn = Files.newInputStream(srcFile);
                    XSSFWorkbook srcWb = new XSSFWorkbook(srcIn);
                    XSSFWorkbook dstWb = ExcelEngine.openOrCreateWorkbook(targetFile, "xlsm")) {
                dstWb.setWorkbookType(XSSFWorkbookType.XLSM);
                try {
                    dstWb.setVBAProject(srcWb);
                } catch (InvalidFormatException ex) {
                    throw new IOException(ex.getMessage(), ex);
                }
                OfficeSandbox.atomicWrite(destFile, dstWb::write);
            }
            JsonObject out = OfficeJson.ok();
            out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, srcFile));
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destFile));
            out.addProperty("hasMacros", true);
            return out;
        });
    }

    JsonObject strip(String path, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        Path source = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "docx", "docm", "pptx", "pptm");
        String srcExt = OfficeSandbox.extensionOf(source);
        String defaultStrippedExt = switch (srcExt) {
            case "xlsm" -> "xlsx";
            case "docm" -> "docx";
            case "pptm" -> "pptx";
            default -> srcExt;
        };
        Path destination = ((outputPath != null) && !outputPath.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "xlsx", "docx", "pptx")
                : OfficeSandbox.resolveWriteFile(webPath, replaceExtension(path, defaultStrippedExt),
                        "xlsx", "docx", "pptx");
        String dstExt = OfficeSandbox.extensionOf(destination);

        byte[] strippedBytes = stripVbaFromZip(source, dstExt);
        OfficeSandbox.atomicWrite(destination, out -> out.write(strippedBytes));

        JsonObject out = OfficeJson.ok();
        out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
        out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
        out.addProperty("hasMacros", false);
        return out;
    }

    JsonObject run(String path, String macroName, String argsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String appKind = inferAppKind(OfficeSandbox.extensionOf(file));
        return runForApp(appKind, file, path, macroName, argsJson, optionsJson);
    }

    JsonObject runExcel(String path, String macroName, String argsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "xlsx", "xlsm", "xls");
        return runForApp("excel", file, path, macroName, argsJson, optionsJson);
    }

    JsonObject runWord(String path, String macroName, String argsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "docx", "docm");
        return runForApp("word", file, path, macroName, argsJson, optionsJson);
    }

    JsonObject runPptx(String path, String macroName, String argsJson, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        return runForApp("pptx", file, path, macroName, argsJson, optionsJson);
    }

    JsonObject injectModule(String path, String moduleName, String vbaCode, String optionsJson) throws IOException {
        requireMacroAllowed("injectModule");
        validateModuleName(moduleName);
        if (vbaCode == null) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "vbaCode"));
        }
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String ext = OfficeSandbox.extensionOf(file);
        String appKind = inferAppKind(ext);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;

        String outputPath = OfficeJson.optString(opts, "outputPath");
        Path resolvedOutput = ((outputPath != null) && !outputPath.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "xlsm", "docm", "pptm")
                : file;

        JsonObject req = new JsonObject();
        req.addProperty("action", "injectModule");
        req.addProperty("app", appKind);
        req.addProperty("filePath", file.toAbsolutePath().toString());
        req.addProperty("moduleName", moduleName.trim());
        req.addProperty("code", vbaCode);
        req.addProperty("outputPath", resolvedOutput.toAbsolutePath().toString());
        req.addProperty("visible", OfficeJson.optBoolean(opts, "visible", false));
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "low"));

        JsonObject res = executeComChecked(req, timeoutMs);
        res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, resolvedOutput));
        return res;
    }

    JsonObject removeModule(String path, String moduleName, String optionsJson) throws IOException {
        requireMacroAllowed("removeModule");
        validateModuleName(moduleName);
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String appKind = inferAppKind(OfficeSandbox.extensionOf(file));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;

        String outputPath = OfficeJson.optString(opts, "outputPath");
        Path resolvedOutput = ((outputPath != null) && !outputPath.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "xlsm", "docm", "pptm")
                : file;

        JsonObject req = new JsonObject();
        req.addProperty("action", "removeModule");
        req.addProperty("app", appKind);
        req.addProperty("filePath", file.toAbsolutePath().toString());
        req.addProperty("moduleName", moduleName.trim());
        req.addProperty("outputPath", resolvedOutput.toAbsolutePath().toString());
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "forceDisable"));

        JsonObject res = executeComChecked(req, timeoutMs);
        res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, resolvedOutput));
        return res;
    }

    JsonObject exportPdf(String path, String outputPdfPath, String optionsJson) throws IOException {
        requireLocalOrigin("exportPdf");
        Path webPath = owner_.webPath();
        Path source = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        Path pdfOut = OfficeSandbox.resolveWriteFile(webPath, outputPdfPath, "pdf");
        Files.createDirectories(pdfOut.toAbsolutePath().getParent());

        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;
        String appKind = inferAppKind(OfficeSandbox.extensionOf(source));
        boolean preferLibreOffice = OfficeJson.optBoolean(opts, "preferLibreOffice", false);

        if (preferLibreOffice && MacroComBridge.convertWithLibreOffice(source, pdfOut, "pdf", timeoutMs)) {
            JsonObject out = OfficeJson.ok();
            out.addProperty("engine", "libreoffice");
            out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, pdfOut));
            return out;
        }

        JsonObject req = new JsonObject();
        req.addProperty("action", "exportPdf");
        req.addProperty("app", appKind);
        req.addProperty("filePath", source.toAbsolutePath().toString());
        req.addProperty("outputPath", pdfOut.toAbsolutePath().toString());
        req.addProperty("readOnly", true);
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "forceDisable"));
        String sheet = OfficeJson.optString(opts, "sheet");
        if (sheet != null) {
            req.addProperty("sheet", sheet);
        }

        try {
            JsonObject res = executeComChecked(req, timeoutMs);
            res.addProperty("engine", "com");
            res.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
            res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, pdfOut));
            return res;
        } catch (IOException ex) {
            if (MacroComBridge.convertWithLibreOffice(source, pdfOut, "pdf", timeoutMs)) {
                JsonObject out = OfficeJson.ok();
                out.addProperty("engine", "libreoffice");
                out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, pdfOut));
                return out;
            }
            throw ex;
        }
    }

    JsonObject convert(String inputPath, String outputPath, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path source = OfficeSandbox.resolveReadFile(
                webPath, inputPath, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        Path destination = OfficeSandbox.resolveWriteFile(
                webPath, outputPath, "xlsx", "xlsm", "xls", "xlsb", "docx", "docm", "doc", "pptx", "pptm", "ppt", "pdf");
        String srcExt = OfficeSandbox.extensionOf(source);
        String dstExt = OfficeSandbox.extensionOf(destination);

        // Pure Java stripping when converting macro-enabled OOXML directly to macro-free OOXML.
        if (("xlsm".equals(srcExt) && "xlsx".equals(dstExt))
                || ("docm".equals(srcExt) && "docx".equals(dstExt))
                || ("pptm".equals(srcExt) && "pptx".equals(dstExt))) {
            return strip(inputPath, outputPath);
        }

        requireLocalOrigin("convert");
        if ("pdf".equals(dstExt)) {
            return exportPdf(inputPath, outputPath, optionsJson);
        }

        String appKind = inferAppKind(srcExt);
        int formatCode = resolveComConvertFormat(appKind, dstExt, srcExt);
        Files.createDirectories(destination.toAbsolutePath().getParent());

        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;

        JsonObject req = new JsonObject();
        req.addProperty("action", "convert");
        req.addProperty("app", appKind);
        req.addProperty("filePath", source.toAbsolutePath().toString());
        req.addProperty("outputPath", destination.toAbsolutePath().toString());
        req.addProperty("formatCode", formatCode);
        req.addProperty("readOnly", true);
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "forceDisable"));

        try {
            JsonObject res = executeComChecked(req, timeoutMs);
            res.addProperty("engine", "com");
            res.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
            res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
            return res;
        } catch (IOException ex) {
            if (MacroComBridge.convertWithLibreOffice(source, destination, dstExt, timeoutMs)) {
                JsonObject out = OfficeJson.ok();
                out.addProperty("engine", "libreoffice");
                out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                return out;
            }
            throw ex;
        }
    }

    JsonObject print(String path, String optionsJson) throws IOException {
        requireLocalOrigin("print");
        Path webPath = owner_.webPath();
        Path source = OfficeSandbox.resolveReadFile(
                webPath, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String appKind = inferAppKind(OfficeSandbox.extensionOf(source));
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;

        JsonObject req = new JsonObject();
        req.addProperty("action", "print");
        req.addProperty("app", appKind);
        req.addProperty("filePath", source.toAbsolutePath().toString());
        req.addProperty("readOnly", true);
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "forceDisable"));
        if (opts.has("printerName")) {
            req.addProperty("printerName", OfficeJson.optString(opts, "printerName", ""));
        }
        if (opts.has("copies")) {
            req.addProperty("copies", Math.max(1, OfficeJson.optInt(opts, "copies", 1)));
        }
        if (opts.has("fromPage")) {
            req.addProperty("fromPage", OfficeJson.optInt(opts, "fromPage", 1));
        }
        if (opts.has("toPage")) {
            req.addProperty("toPage", OfficeJson.optInt(opts, "toPage", 1));
        }
        if (opts.has("sheet")) {
            req.addProperty("sheet", OfficeJson.optString(opts, "sheet", ""));
        }

        JsonObject res = executeComChecked(req, timeoutMs);
        res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, source));
        return res;
    }

    // ---- Internal Helpers ----

    private JsonObject runForApp(
            String appKind, Path file, String rawPath, String macroName, String argsJson, String optionsJson)
            throws IOException {
        requireMacroAllowed("run");
        validateMacroName(macroName);
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        JsonArray args = ((argsJson == null) || argsJson.trim().isEmpty())
                ? new JsonArray()
                : OfficeJson.parseArray(argsJson, OfficeI18n.get("office.ctx.macroArgs"));
        if (args.size() > MAX_MACRO_ARGS) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.macro.tooManyArgs", args.size(), MAX_MACRO_ARGS));
        }

        Path webPath = owner_.webPath();
        long timeoutMs = OfficeJson.optLong(opts, "timeoutMs") != null
                ? OfficeJson.optLong(opts, "timeoutMs").longValue()
                : MacroComBridge.DEFAULT_TIMEOUT_MS;
        String saveAsRaw = OfficeJson.optString(opts, "saveAs");
        Path saveAsPath = ((saveAsRaw != null) && !saveAsRaw.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, saveAsRaw, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm")
                : null;
        if (saveAsPath != null) {
            Files.createDirectories(saveAsPath.toAbsolutePath().getParent());
        }

        String exportPdfRaw = OfficeJson.optString(opts, "exportPdf");
        Path exportPdfPath = ((exportPdfRaw != null) && !exportPdfRaw.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, exportPdfRaw, "pdf")
                : null;
        if (exportPdfPath != null) {
            Files.createDirectories(exportPdfPath.toAbsolutePath().getParent());
        }

        JsonObject req = new JsonObject();
        req.addProperty("action", "run");
        req.addProperty("app", appKind);
        req.addProperty("filePath", file.toAbsolutePath().toString());
        req.addProperty("macroName", macroName.trim());
        req.add("args", args);
        req.addProperty("readOnly", OfficeJson.optBoolean(opts, "readOnly", false));
        req.addProperty("save", OfficeJson.optBoolean(opts, "save", false));
        req.addProperty("visible", OfficeJson.optBoolean(opts, "visible", false));
        req.addProperty("enableEvents", OfficeJson.optBoolean(opts, "enableEvents", false));
        req.addProperty("automationSecurity", OfficeJson.optString(opts, "automationSecurity", "low"));
        if (saveAsPath != null) {
            req.addProperty("saveAs", saveAsPath.toAbsolutePath().toString());
        }
        if (exportPdfPath != null) {
            req.addProperty("exportPdfPath", exportPdfPath.toAbsolutePath().toString());
        }

        JsonObject res = executeComChecked(req, timeoutMs);
        res.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
        res.addProperty("macroName", macroName.trim());
        if (saveAsPath != null) {
            res.addProperty("saveAsPath", OfficeSandbox.relativeDisplayPath(webPath, saveAsPath));
        }
        if (exportPdfPath != null) {
            res.addProperty("exportPdfPath", OfficeSandbox.relativeDisplayPath(webPath, exportPdfPath));
        }
        return res;
    }

    private JsonObject detectComAvailability() throws IOException {
        boolean libreOffice = MacroComBridge.findLibreOfficeExecutable() != null;
        if (!MacroComBridge.isWindows()) {
            JsonObject nonWin = new JsonObject();
            nonWin.addProperty("excel", false);
            nonWin.addProperty("word", false);
            nonWin.addProperty("pptx", false);
            nonWin.addProperty("libreOffice", libreOffice);
            return nonWin;
        }
        JsonObject req = new JsonObject();
        req.addProperty("action", "detect");
        try {
            JsonObject res = comBridge_.execute(req, 15_000L);
            JsonObject out = new JsonObject();
            out.addProperty("excel", OfficeJson.optBoolean(res, "excel", false));
            out.addProperty("word", OfficeJson.optBoolean(res, "word", false));
            out.addProperty("pptx", OfficeJson.optBoolean(res, "pptx", false));
            out.addProperty("libreOffice", libreOffice);
            return out;
        } catch (IOException ex) {
            JsonObject fallback = new JsonObject();
            fallback.addProperty("excel", false);
            fallback.addProperty("word", false);
            fallback.addProperty("pptx", false);
            fallback.addProperty("libreOffice", libreOffice);
            fallback.addProperty("detectError", ex.getMessage());
            return fallback;
        }
    }

    private JsonObject executeComChecked(JsonObject req, long timeoutMs) throws IOException {
        JsonObject res = comBridge_.execute(req, timeoutMs);
        if (!OfficeJson.optBoolean(res, "ok", false)) {
            String errCode = OfficeJson.optString(res, "errorCode", "");
            String errMsg = OfficeJson.optString(res, "error", OfficeI18n.get("office.error.unknown"));
            if ("COM_UNAVAILABLE".equals(errCode)) {
                throw new IOException(OfficeI18n.get("office.macro.comUnavailable", errMsg));
            }
            if ("VBPROJECT_ACCESS_DENIED".equals(errCode)) {
                throw new IOException(OfficeI18n.get("office.macro.vbProjectAccessDenied"));
            }
            if ("MODULE_NOT_FOUND".equals(errCode)) {
                throw new IllegalArgumentException(errMsg);
            }
            throw new IOException(OfficeI18n.get("office.macro.comFailed", errMsg));
        }
        return res;
    }

    private void requireLocalOrigin(String operation) {
        if (!owner_.isLocalOrigin() && !isRemoteMacroAllowed()) {
            throw new SecurityException(OfficeI18n.get("office.macro.localOriginRequired", operation));
        }
    }

    private void requireMacroAllowed(String operation) {
        requireLocalOrigin(operation);
        if (!isMacroExecutionAllowed()) {
            throw new SecurityException(OfficeI18n.get("office.macro.disabled"));
        }
    }

    private static void validateMacroName(String macroName) {
        if (macroName == null) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.macro.invalidMacroName", "null"));
        }
        String trimmed = macroName.trim();
        if (trimmed.isEmpty() || (trimmed.length() > 256) || !MACRO_NAME_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.macro.invalidMacroName", macroName));
        }
    }

    private static void validateModuleName(String moduleName) {
        if ((moduleName == null) || !MODULE_NAME_PATTERN.matcher(moduleName.trim()).matches()) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.macro.invalidModuleName", String.valueOf(moduleName)));
        }
    }

    private static String inferAppKind(String ext) {
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case "xlsx", "xlsm", "xls" -> "excel";
            case "docx", "docm" -> "word";
            case "pptx", "pptm" -> "pptx";
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.format.unsupported", ext));
        };
    }

    private static int resolveComConvertFormat(String appKind, String dstExt, String srcExt) {
        return switch (appKind) {
            case "excel" -> switch (dstExt) {
                case "xlsx" -> 51;
                case "xlsm" -> 52;
                case "xlsb" -> 50;
                case "xls" -> 56;
                default -> throw new IllegalArgumentException(
                        OfficeI18n.get("office.macro.convertUnsupported", srcExt, dstExt));
            };
            case "word" -> switch (dstExt) {
                case "docx" -> 12;
                case "docm" -> 13;
                case "doc" -> 0;
                default -> throw new IllegalArgumentException(
                        OfficeI18n.get("office.macro.convertUnsupported", srcExt, dstExt));
            };
            case "pptx" -> switch (dstExt) {
                case "pptx" -> 24;
                case "pptm" -> 25;
                case "ppt" -> 1;
                default -> throw new IllegalArgumentException(
                        OfficeI18n.get("office.macro.convertUnsupported", srcExt, dstExt));
            };
            default -> throw new IllegalArgumentException(
                    OfficeI18n.get("office.macro.convertUnsupported", srcExt, dstExt));
        };
    }

    private static JsonArray parseProcedures(String source) {
        JsonArray arr = new JsonArray();
        Matcher m = VBA_PROC_PATTERN.matcher(source);
        while (m.find()) {
            JsonObject p = new JsonObject();
            p.addProperty("scope", (m.group(1) != null) ? m.group(1) : "Public");
            p.addProperty("kind", m.group(2).replaceAll("\\s+", " "));
            p.addProperty("name", m.group(3));
            p.addProperty("params", m.group(4).trim());
            arr.add(p);
        }
        return arr;
    }

    private static String replaceExtension(String path, String newExt) {
        int dot = path.lastIndexOf('.');
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        if (dot > slash) {
            return path.substring(0, dot + 1) + newExt;
        }
        return path + "." + newExt;
    }

    static final int MAX_ZIP_ENTRIES = 10_000;
    static final long MAX_ZIP_ENTRY_BYTES = 50L * 1024 * 1024;
    static final long MAX_ZIP_TOTAL_BYTES = 100L * 1024 * 1024;

    static byte[] stripVbaFromZip(Path source, String targetExt) throws IOException {
        return stripVbaFromZip(source, targetExt, MAX_ZIP_ENTRIES, MAX_ZIP_ENTRY_BYTES, MAX_ZIP_TOTAL_BYTES);
    }

    static byte[] stripVbaFromZip(Path source, String targetExt, int maxEntries, long maxEntryBytes,
            long maxTotalBytes) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        int entryCount = 0;
        long totalBytes = 0L;
        byte[] buf = new byte[8192];
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                entryCount++;
                if (entryCount > maxEntries) {
                    throw new IOException("ZIP archive exceeds maximum entry count (" + maxEntries + ")");
                }
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith("/vbaproject.bin")
                        || "vbaproject.bin".equals(lower)
                        || lower.endsWith("/vbadata.xml")
                        || lower.endsWith("/vbaprojectsignature.bin")) {
                    continue;
                }
                if (entries.containsKey(name)) {
                    throw new IOException("Duplicate ZIP entry rejected: " + name);
                }
                ByteArrayOutputStream entryOut = new ByteArrayOutputStream();
                long entryBytes = 0L;
                int n;
                while ((n = zis.read(buf)) != -1) {
                    entryBytes += n;
                    totalBytes += n;
                    if (entryBytes > maxEntryBytes) {
                        throw new IOException("ZIP entry exceeds maximum uncompressed size: " + name);
                    }
                    if (totalBytes > maxTotalBytes) {
                        throw new IOException("ZIP archive exceeds maximum total uncompressed size");
                    }
                    entryOut.write(buf, 0, n);
                }
                byte[] data = entryOut.toByteArray();
                if ("[content_types].xml".equals(lower)) {
                    data = rewriteContentTypes(data, targetExt);
                } else if (lower.endsWith(".rels")) {
                    data = rewriteRels(data);
                }
                entries.put(name, data);
            }
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry outEntry = new ZipEntry(e.getKey());
                zos.putNextEntry(outEntry);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static byte[] rewriteContentTypes(byte[] xmlBytes, String targetExt) throws IOException {
        Document doc = parseXmlHardened(xmlBytes);
        NodeList overrides = doc.getElementsByTagName("Override");
        for (int i = overrides.getLength() - 1; i >= 0; i--) {
            Node n = overrides.item(i);
            if (n instanceof Element el) {
                String partName = el.getAttribute("PartName").toLowerCase(Locale.ROOT);
                if (partName.contains("vbaproject.bin")
                        || partName.contains("vbadata.xml")
                        || partName.contains("vbaprojectsignature.bin")) {
                    el.getParentNode().removeChild(el);
                    continue;
                }
                String contentType = el.getAttribute("ContentType");
                if ("xlsx".equals(targetExt) && contentType.contains("macroEnabled.main+xml")) {
                    el.setAttribute("ContentType",
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml");
                } else if ("docx".equals(targetExt) && contentType.contains("macroEnabled.main+xml")) {
                    el.setAttribute("ContentType",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml");
                } else if ("pptx".equals(targetExt) && contentType.contains("macroEnabled.main+xml")) {
                    el.setAttribute("ContentType",
                            "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml");
                }
            }
        }
        return serializeXml(doc);
    }

    private static byte[] rewriteRels(byte[] xmlBytes) throws IOException {
        Document doc = parseXmlHardened(xmlBytes);
        NodeList rels = doc.getElementsByTagName("Relationship");
        for (int i = rels.getLength() - 1; i >= 0; i--) {
            Node n = rels.item(i);
            if (n instanceof Element el) {
                String type = el.getAttribute("Type").toLowerCase(Locale.ROOT);
                String target = el.getAttribute("Target").toLowerCase(Locale.ROOT);
                if (type.endsWith("/vbaproject") || target.contains("vbaproject.bin")) {
                    el.getParentNode().removeChild(el);
                }
            }
        }
        return serializeXml(doc);
    }

    private static Document parseXmlHardened(byte[] xmlBytes) throws IOException {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
            dbf.setNamespaceAware(true);
            return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
        } catch (ParserConfigurationException | SAXException ex) {
            throw new IOException("Invalid OOXML XML metadata: " + ex.getMessage(), ex);
        }
    }

    private static byte[] serializeXml(Document doc) throws IOException {
        try {
            TransformerFactory tf = TransformerFactory.newInstance();
            tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            Transformer transformer = tf.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, StandardCharsets.UTF_8.name());
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(doc), new StreamResult(bos));
            return bos.toByteArray();
        } catch (TransformerException ex) {
            throw new IOException("Failed to serialize OOXML XML metadata: " + ex.getMessage(), ex);
        }
    }
}
