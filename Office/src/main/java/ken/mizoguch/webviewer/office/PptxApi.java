package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.pptx()}) for sandboxed PowerPoint ({@code .pptx})
 * presentation operations.
 */
public final class PptxApi {

    private final Office owner_;
    private final PptxEngine engine_;

    PptxApi(Office owner, PptxEngine engine) {
        owner_ = owner;
        engine_ = engine;
    }

    /**
     * Creates a new {@code .pptx} presentation from {@code specJson}.
     */
    public String create(String path, String specJson) {
        try {
            return OfficeJson.toJson(engine_.create(path, specJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Reads slide structure, text, shapes, tables, and notes from a {@code .pptx} file.
     */
    public String read(String path, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.read(path, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts plain text and speaker notes from a {@code .pptx} presentation.
     */
    public String extractText(String path) {
        try {
            return OfficeJson.toJson(engine_.extractText(path));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Appends (or inserts) a slide described by {@code slideSpecJson}.
     */
    public String addSlide(String path, String slideSpecJson) {
        try {
            return OfficeJson.toJson(engine_.addSlide(path, slideSpecJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Deletes a 1-based slide from the presentation.
     */
    public String deleteSlide(String path, int slideIndex) {
        try {
            return OfficeJson.toJson(engine_.deleteSlide(path, slideIndex));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Moves a slide from 1-based {@code fromIndex} to 1-based {@code toIndex}.
     */
    public String reorderSlide(String path, int fromIndex, int toIndex) {
        try {
            return OfficeJson.toJson(engine_.reorderSlide(path, fromIndex, toIndex));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Performs cross-run text replacements on a single 1-based slide.
     */
    public String updateSlideText(String path, int slideIndex, String replacementsJson) {
        try {
            return OfficeJson.toJson(engine_.updateSlideText(path, slideIndex, replacementsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Performs cross-run text replacements across all slides and speaker notes.
     */
    public String replaceText(String path, String replacementsJson, String outputPath) {
        try {
            return OfficeJson.toJson(engine_.replaceText(path, replacementsJson, outputPath));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Inserts a sandboxed image onto a 1-based slide.
     */
    public String insertImage(String path, int slideIndex, String imagePath, String anchorJson) {
        try {
            return OfficeJson.toJson(engine_.insertImage(path, slideIndex, imagePath, anchorJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a batch array of presentation operations in a single open/save pass.
     */
    public String apply(String path, String operationsJson, String outputPath) {
        try {
            return OfficeJson.toJson(engine_.apply(path, operationsJson, outputPath));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Searches slide text boxes, tables, groups, and speaker notes for {@code query}.
     */
    public String find(String path, String query, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.find(path, query, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Duplicates a 1-based slide and optionally places it at 1-based {@code insertAtIndex}.
     */
    public String duplicateSlide(String path, int slideIndex, int insertAtIndex) {
        try {
            return OfficeJson.toJson(engine_.duplicateSlide(path, slideIndex, insertAtIndex));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders a 1-based slide to a PNG image returned as Base64 and {@code data:image/png;base64,...} URL.
     */
    public String renderSlide(String path, int slideIndex, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.renderSlide(path, slideIndex, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renders a 1-based slide and writes the resulting PNG image to sandboxed {@code outputPath}.
     */
    public String renderSlideToFile(String path, int slideIndex, String outputPath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.renderSlideToFile(path, slideIndex, outputPath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Adds a chart ({@code column}, {@code bar}, {@code line}, {@code pie}, {@code area}, {@code scatter}) to a slide.
     */
    public String addChart(String path, int slideIndex, String chartJson) {
        try {
            return OfficeJson.toJson(engine_.addChart(path, slideIndex, chartJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts all embedded pictures from a presentation into a sandboxed output directory.
     */
    public String extractImages(String path, String outputDir, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.extractImages(path, outputDir, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }
}
