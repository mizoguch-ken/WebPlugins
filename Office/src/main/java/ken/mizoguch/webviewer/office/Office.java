package ken.mizoguch.webviewer.office;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import javafx.concurrent.Worker.State;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.LicenseDialog;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;

/**
 * WebViewer plug-in entry facade exposed to trusted page JavaScript under {@code window.office}.
 *
 * <p>Provides sandboxed Microsoft Office ({@code .xlsx}, {@code .docx}, {@code .pptx}), RFC 4180
 * CSV, template rendering, and OpenAI/Anthropic-compatible {@code office_*} tools backed by
 * shaded Apache POI.
 */
public final class Office extends PluginSupport {

    public static final String VERSION = "2026.10.11";
    private static final String FUNCTION_NAME = "office";

    private final ExcelEngine excelEngine_ = new ExcelEngine(this);
    private final WordEngine wordEngine_ = new WordEngine(this);
    private final PptxEngine pptxEngine_ = new PptxEngine(this);
    private final TemplateEngine templateEngine_ = new TemplateEngine(this);
    private final MacroEngine macroEngine_;

    private final ExcelApi excelApi_ = new ExcelApi(this, excelEngine_);
    private final WordApi wordApi_ = new WordApi(this, wordEngine_);
    private final PptxApi pptxApi_ = new PptxApi(this, pptxEngine_);
    private final TemplateApi templateApi_ = new TemplateApi(this, templateEngine_);
    private final MacroApi macroApi_;
    private final ToolsApi toolsApi_;

    private final JsApi jsApi_ = new JsApi();
    private volatile String lastError_;

    /**
     * Public no-argument constructor required by the WebViewer plug-in loader.
     */
    public Office() {
        this(null);
    }

    Office(MacroComBridge comBridge) {
        macroEngine_ = new MacroEngine(this, comBridge);
        macroApi_ = new MacroApi(this, macroEngine_);
        toolsApi_ = new ToolsApi(this, excelEngine_, wordEngine_, pptxEngine_, templateEngine_, macroEngine_);
    }

    /**
     * Restricted JavaScript bridge bound to {@code window.office}.
     */
    public final class JsApi {

        private JsApi() {
        }

        public void licenses() {
            Office.this.licenses();
        }

        public String version() {
            return Office.this.version();
        }

        public String lastError() {
            return Office.this.lastError();
        }

        public String status() {
            return Office.this.status();
        }

        public String inspect(String path) {
            return Office.this.inspect(path);
        }

        public String extractText(String path) {
            return Office.this.extractText(path);
        }

        public ExcelApi excel() {
            return Office.this.excel();
        }

        public WordApi word() {
            return Office.this.word();
        }

        public PptxApi pptx() {
            return Office.this.pptx();
        }

        public TemplateApi template() {
            return Office.this.template();
        }

        public String extractImages(String path, String outputDir, String optionsJson) {
            return Office.this.extractImages(path, outputDir, optionsJson);
        }

        public String encrypt(String path, String password, String outputPath) {
            return Office.this.encrypt(path, password, outputPath);
        }

        public String decrypt(String path, String password, String outputPath) {
            return Office.this.decrypt(path, password, outputPath);
        }

        public MacroApi macro() {
            return Office.this.macro();
        }

        public ToolsApi tools() {
            return Office.this.tools();
        }
    }

    /**
     * Opens the localized, theme-aware third-party license dialog.
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * Returns the plug-in version string ({@code "2026.10.11"}).
     */
    public String version() {
        return VERSION;
    }

    /**
     * Returns the most recent error message recorded by this instance, or {@code null}.
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a compact JSON status snapshot for diagnostics.
     */
    public String status() {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.addProperty("initialized", webPath() != null);
        root.addProperty("webPath", (webPath() != null) ? webPath().toString() : null);
        root.addProperty("localOrigin", isLocalOrigin());
        root.addProperty("macroAllowed", MacroEngine.isMacroExecutionAllowed());
        root.addProperty("remoteMacroAllowed", MacroEngine.isRemoteMacroAllowed());
        root.addProperty("lastError", lastError_);
        return OfficeJson.toJson(root);
    }

    /**
     * Inspects metadata and structure of a sandboxed {@code .xlsx}, {@code .docx}, or {@code .pptx}
     * file.
     */
    public String inspect(String path) {
        try {
            return OfficeJson.toJson(inspectObject(path));
        } catch (IOException | RuntimeException ex) {
            logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts plain text from a sandboxed {@code .xlsx}, {@code .docx}, or {@code .pptx} file.
     */
    public String extractText(String path) {
        try {
            return OfficeJson.toJson(extractTextObject(path, OfficeSandbox.MAX_TEXT_CHARS));
        } catch (IOException | RuntimeException ex) {
            logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    public ExcelApi excel() {
        return excelApi_;
    }

    public WordApi word() {
        return wordApi_;
    }

    public PptxApi pptx() {
        return pptxApi_;
    }

    public TemplateApi template() {
        return templateApi_;
    }

    public ToolsApi tools() {
        return toolsApi_;
    }

    /**
     * Extracts all embedded images from an Office file into a sandboxed output directory.
     */
    public String extractImages(String path, String outputDir, String optionsJson) {
        try {
            return OfficeJson.toJson(extractImagesObject(path, outputDir, optionsJson));
        } catch (IOException | RuntimeException ex) {
            logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Encrypts an OOXML document ({@code .xlsx}, {@code .xlsm}, {@code .docx}, {@code .docm},
     * {@code .pptx}, {@code .pptm}) using Agile password encryption.
     */
    public String encrypt(String path, String password, String outputPath) {
        try {
            return OfficeJson.toJson(encryptObject(path, password, outputPath));
        } catch (IOException | RuntimeException ex) {
            logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Decrypts a password-protected OOXML document into plaintext OOXML.
     */
    public String decrypt(String path, String password, String outputPath) {
        try {
            return OfficeJson.toJson(decryptObject(path, password, outputPath));
        } catch (IOException | RuntimeException ex) {
            logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Returns the VBA macro / COM automation facade ({@code office.macro()}).
     */
    public MacroApi macro() {
        return macroApi_;
    }

    JsonObject inspectObject(String path) throws IOException {
        Path wp = webPath();
        Path file = OfficeSandbox.resolveReadFile(
                wp, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String ext = OfficeSandbox.extensionOf(file);
        return OfficeClassLoader.runIO(() -> switch (ext) {
            case "xlsx", "xlsm", "xls" -> excelEngine_.inspect(wp, file);
            case "docx", "docm" -> wordEngine_.inspect(wp, file);
            case "pptx", "pptm" -> pptxEngine_.inspect(wp, file);
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.format.unsupported", path));
        });
    }

    JsonObject extractTextObject(String path, int maxChars) throws IOException {
        Path wp = webPath();
        Path file = OfficeSandbox.resolveReadFile(
                wp, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        String ext = OfficeSandbox.extensionOf(file);
        return OfficeClassLoader.runIO(() -> {
            String text = switch (ext) {
                case "xlsx", "xlsm", "xls" -> excelEngine_.extractPlainText(file, maxChars);
                case "docx", "docm" -> wordEngine_.extractPlainText(file, maxChars);
                case "pptx", "pptm" -> pptxEngine_.extractPlainText(file, maxChars);
                default -> throw new IllegalArgumentException(OfficeI18n.get("office.format.unsupported", path));
            };
            JsonObject out = OfficeJson.ok();
            out.addProperty("format", ext);
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(wp, file));
            out.addProperty("text", text);
            out.addProperty("length", text.length());
            return out;
        });
    }

    JsonObject extractImagesObject(String path, String outputDir, String optionsJson) throws IOException {
        Path wp = webPath();
        Path file = OfficeSandbox.resolveReadFile(
                wp, path, "xlsx", "xlsm", "xls", "docx", "docm", "pptx", "pptm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        String ext = OfficeSandbox.extensionOf(file);
        return OfficeClassLoader.runIO(() -> switch (ext) {
            case "xlsx", "xlsm", "xls" -> excelEngine_.extractImages(wp, file, outputDir, password);
            case "docx", "docm" -> wordEngine_.extractImages(wp, file, outputDir, password);
            case "pptx", "pptm" -> pptxEngine_.extractImages(wp, file, outputDir, password);
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.format.unsupported", path));
        });
    }

    JsonObject encryptObject(String path, String password, String outputPath) throws IOException {
        return OfficeCrypto.encrypt(webPath(), path, password, outputPath);
    }

    JsonObject decryptObject(String path, String password, String outputPath) throws IOException {
        return OfficeCrypto.decrypt(webPath(), path, password, outputPath);
    }

    static JsonObject saveExtractedImage(
            Path webPath, Path outDir, int index, String extHint, String mimeType, byte[] data) throws IOException {
        String cleanExt = ((extHint != null) ? extHint.trim().replaceAll("[^a-zA-Z0-9]", "") : "")
                .toLowerCase(java.util.Locale.ROOT);
        if (cleanExt.isEmpty()) {
            cleanExt = "bin";
        }
        String fileName = String.format(java.util.Locale.ROOT, "image-%03d.%s", index, cleanExt);
        Path target = outDir.resolve(fileName);
        OfficeSandbox.atomicWrite(target, out -> out.write(data));

        JsonObject item = new JsonObject();
        item.addProperty("index", index);
        item.addProperty("fileName", fileName);
        item.addProperty("extension", cleanExt);
        item.addProperty("mimeType", (mimeType != null) ? mimeType : "");
        item.addProperty("sizeBytes", data.length);
        item.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
        return item;
    }

    void logException(Throwable ex) {
        String msg = ((ex != null) && (ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ((ex != null) ? ex.getClass().getSimpleName() : OfficeI18n.get("office.error.unknown"));
        lastError_ = msg;
        if (ex != null) {
            writeStackTrace(FUNCTION_NAME, ex);
        } else {
            write(FUNCTION_NAME, msg, true);
        }
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.ISOLATED;
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
    }

    @Override
    public void state(State state) {
        super.state(state);
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        super.onLanguageChanged(locale);
        LicenseDialog.refreshOpenDialogsLocale();
    }

    @Override
    public void onThemeChanged(String theme) {
        super.onThemeChanged(theme);
        LicenseDialog.applyThemeToOpenDialogs(theme);
    }

    @Override
    public void close() {
        try {
            LicenseDialog.closeOpenDialogs(this);
            lastError_ = null;
        } finally {
            super.close();
        }
    }
}
