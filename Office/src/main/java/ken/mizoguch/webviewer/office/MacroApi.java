package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.macro()}) for Pure Java VBA macro inspection,
 * copying, stripping, and local-origin-gated desktop Microsoft Office COM execution/conversion/printing.
 */
public final class MacroApi {

    private final Office owner_;
    private final MacroEngine engine_;

    MacroApi(Office owner, MacroEngine engine) {
        owner_ = owner;
        engine_ = engine;
    }

    /**
     * Returns macro security policy state and desktop Office COM / LibreOffice availability.
     */
    public String status() {
        try {
            return OfficeJson.toJson(engine_.status());
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Detects locally registered Microsoft Office COM ProgIDs and LibreOffice executable.
     */
    public String detect() {
        try {
            return OfficeJson.toJson(engine_.detect());
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Inspects VBA modules and parsed {@code Sub}/{@code Function} procedures in Pure Java.
     */
    public String list(String path) {
        try {
            return OfficeJson.toJson(engine_.list(path));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts VBA source code for {@code moduleName} (or all modules when {@code null}) in Pure Java.
     */
    public String readSource(String path, String moduleName) {
        try {
            return OfficeJson.toJson(engine_.readSource(path, moduleName));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Copies the binary VBA project from a {@code .xlsm} template into another workbook as {@code .xlsm}.
     */
    public String copyVbaProject(String sourcePath, String targetPath, String outputPath) {
        try {
            return OfficeJson.toJson(engine_.copyVbaProject(sourcePath, targetPath, outputPath));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Strips VBA macros from {@code .xlsm}/{@code .docm}/{@code .pptm} in Pure Java, producing a macro-free file.
     */
    public String strip(String path, String outputPath) {
        try {
            return OfficeJson.toJson(engine_.strip(path, outputPath));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a macro in an Excel, Word, or PowerPoint file via local Windows Office COM.
     */
    public String run(String path, String macroName, String argsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.run(path, macroName, argsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes an Excel VBA macro via local Windows {@code Excel.Application} COM.
     */
    public String runExcel(String path, String macroName, String argsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.runExcel(path, macroName, argsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a Word VBA macro via local Windows {@code Word.Application} COM.
     */
    public String runWord(String path, String macroName, String argsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.runWord(path, macroName, argsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a PowerPoint VBA macro via local Windows {@code PowerPoint.Application} COM.
     */
    public String runPptx(String path, String macroName, String argsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.runPptx(path, macroName, argsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Injects or replaces a standard VBA module via local Windows Office COM.
     */
    public String injectModule(String path, String moduleName, String vbaCode, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.injectModule(path, moduleName, vbaCode, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Removes a VBA module via local Windows Office COM.
     */
    public String removeModule(String path, String moduleName, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.removeModule(path, moduleName, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Exports an Office document to PDF using local Windows Office COM with LibreOffice fallback.
     */
    public String exportPdf(String path, String outputPdfPath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.exportPdf(path, outputPdfPath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Converts between Office formats (Pure Java strip for macro-enabled to macro-free, otherwise COM/LibreOffice).
     */
    public String convert(String inputPath, String outputPath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.convert(inputPath, outputPath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Prints an Office file via local Windows Office COM.
     */
    public String print(String path, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.print(path, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }
}
