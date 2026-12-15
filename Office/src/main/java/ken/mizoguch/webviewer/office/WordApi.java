package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.word()}) for sandboxed Word ({@code .docx}) operations.
 */
public final class WordApi {

    private final Office owner_;
    private final WordEngine engine_;

    WordApi(Office owner, WordEngine engine) {
        owner_ = owner;
        engine_ = engine;
    }

    /**
     * Creates a new {@code .docx} document from {@code specJson}.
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
     * Reads structured paragraphs, tables, headers, footers, images, and text from a {@code .docx}.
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
     * Extracts plain text from a {@code .docx} document.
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
     * Appends a styled paragraph (or plain text) to a {@code .docx} document.
     */
    public String appendParagraph(String path, String paragraphJson) {
        try {
            return OfficeJson.toJson(engine_.appendParagraph(path, paragraphJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Appends a table with optional headers and styling to a {@code .docx} document.
     */
    public String appendTable(String path, String tableJson) {
        try {
            return OfficeJson.toJson(engine_.appendTable(path, tableJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Inserts a sandboxed image paragraph into a {@code .docx} document.
     */
    public String insertImage(String path, String imagePath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.insertImage(path, imagePath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Performs cross-run text replacements across body paragraphs, tables, headers, and footers.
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
     * Executes a batch array of document operations in a single open/save pass.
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
     * Searches body paragraphs, tables, headers, and footers for text matching {@code query}.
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
     * Sets or replaces the default document header (supports styled runs, hyperlinks, and page numbers).
     */
    public String setHeader(String path, String specJson) {
        try {
            return OfficeJson.toJson(engine_.setHeader(path, specJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Sets or replaces the default document footer (supports styled runs, hyperlinks, and page numbers).
     */
    public String setFooter(String path, String specJson) {
        try {
            return OfficeJson.toJson(engine_.setFooter(path, specJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Appends or inserts a row into an existing 0-based table.
     */
    public String addTableRow(String path, int tableIndex, String cellsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.addTableRow(path, tableIndex, cellsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Removes a 0-based row from an existing 0-based table.
     */
    public String deleteTableRow(String path, int tableIndex, int rowIndex) {
        try {
            return OfficeJson.toJson(engine_.deleteTableRow(path, tableIndex, rowIndex));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Updates a specific 0-based table cell with plain text, fill color, runs, or alignment.
     */
    public String updateTableCell(String path, int tableIndex, int rowIndex, int colIndex, String cellJson) {
        try {
            return OfficeJson.toJson(engine_.updateTableCell(path, tableIndex, rowIndex, colIndex, cellJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Configures section page size, orientation (portrait/landscape), and margins in points.
     */
    public String setPageSetup(String path, String setupJson) {
        try {
            return OfficeJson.toJson(engine_.setPageSetup(path, setupJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Merges multiple {@code .docx}/{@code .docm} documents sequentially into {@code outputPath}.
     */
    public String merge(String pathsJson, String outputPath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.merge(pathsJson, outputPath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts all embedded pictures from a Word document into a sandboxed output directory.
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
