package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.template()}) for placeholder inspection and
 * template-driven rendering of {@code .xlsx}, {@code .docx}, and {@code .pptx} files.
 */
public final class TemplateApi {

    private final Office owner_;
    private final TemplateEngine engine_;

    TemplateApi(Office owner, TemplateEngine engine) {
        owner_ = owner;
        engine_ = engine;
    }

    /**
     * Scans a template file ({@code .xlsx}, {@code .docx}, or {@code .pptx}) and lists scalar,
     * repeating array, and image placeholders.
     */
    public String inspectPlaceholders(String templatePath) {
        try {
            return OfficeJson.toJson(engine_.inspectPlaceholders(templatePath));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders a template automatically selected by its file extension ({@code .xlsx}, {@code .docx},
     * or {@code .pptx}) using {@code dataJson}.
     */
    public String render(String templatePath, String outputPath, String dataJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.render(templatePath, outputPath, dataJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders an Excel ({@code .xlsx}) template with scalar/nested values, repeating rows, native
     * numeric types, and formula evaluation.
     */
    public String renderExcel(String templatePath, String outputPath, String dataJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.renderExcel(templatePath, outputPath, dataJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders a Word ({@code .docx}) template with repeating table rows, cross-run scalar
     * replacement, and {@code {{@image}}} insertion.
     */
    public String renderWord(String templatePath, String outputPath, String dataJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.renderWord(templatePath, outputPath, dataJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders a PowerPoint ({@code .pptx}) template across slides, shapes, repeating tables, and
     * speaker notes.
     */
    public String renderPptx(String templatePath, String outputPath, String dataJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.renderPptx(templatePath, outputPath, dataJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }
}
