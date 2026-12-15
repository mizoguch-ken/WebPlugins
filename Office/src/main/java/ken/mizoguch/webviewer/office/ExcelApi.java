package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Public JavaScript sub-facade ({@code office.excel()}) for sandboxed Excel ({@code .xlsx}) and
 * RFC 4180 CSV operations.
 */
public final class ExcelApi {

    private final Office owner_;
    private final ExcelEngine engine_;

    ExcelApi(Office owner, ExcelEngine engine) {
        owner_ = owner;
        engine_ = engine;
    }

    /**
     * Creates a new {@code .xlsx} workbook from {@code specJson}.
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
     * Returns metadata and sheet summaries for an existing {@code .xlsx} workbook.
     */
    public String info(String path) {
        try {
            return OfficeJson.toJson(engine_.info(path));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Reads cell values and optional headers/records/formulas from a worksheet.
     */
    public String readSheet(String path, String sheetName, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.readSheet(path, sheetName, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Reads a single cell value, formatted text, formula, and style summary.
     */
    public String readCell(String path, String sheetName, String cellRef) {
        try {
            return OfficeJson.toJson(engine_.readCell(path, sheetName, cellRef));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Writes a primitive value or {@code {value, formula, style, comment}} object to a cell.
     */
    public String writeCell(String path, String sheetName, String cellRef, String valueJson) {
        try {
            return OfficeJson.toJson(engine_.writeCell(path, sheetName, cellRef, valueJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Writes a 2D array or array of objects starting at {@code startRef}.
     */
    public String writeRange(String path, String sheetName, String startRef, String rowsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.writeRange(path, sheetName, startRef, rowsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Appends rows after the last populated row of a sheet.
     */
    public String appendRows(String path, String sheetName, String rowsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.appendRows(path, sheetName, rowsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Applies font, fill, alignment, number format, and border styles to a cell or range.
     */
    public String setStyle(String path, String sheetName, String rangeRef, String styleJson) {
        try {
            return OfficeJson.toJson(engine_.setStyle(path, sheetName, rangeRef, styleJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Merges a rectangular cell range.
     */
    public String mergeCells(String path, String sheetName, String rangeRef) {
        try {
            return OfficeJson.toJson(engine_.mergeCells(path, sheetName, rangeRef));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Removes merged regions matching or intersecting {@code rangeRef}.
     */
    public String unmergeCells(String path, String sheetName, String rangeRef) {
        try {
            return OfficeJson.toJson(engine_.unmergeCells(path, sheetName, rangeRef));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Adds a new worksheet to the workbook.
     */
    public String addSheet(String path, String sheetName) {
        try {
            return OfficeJson.toJson(engine_.addSheet(path, sheetName));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Renames an existing worksheet.
     */
    public String renameSheet(String path, String oldName, String newName) {
        try {
            return OfficeJson.toJson(engine_.renameSheet(path, oldName, newName));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Deletes a worksheet (cannot delete the last remaining sheet).
     */
    public String deleteSheet(String path, String sheetName) {
        try {
            return OfficeJson.toJson(engine_.deleteSheet(path, sheetName));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Copies an existing worksheet to a new sheet name.
     */
    public String copySheet(String path, String sourceName, String targetName) {
        try {
            return OfficeJson.toJson(engine_.copySheet(path, sourceName, targetName));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Inserts a sandboxed image into a worksheet.
     */
    public String insertImage(String path, String sheetName, String imagePath, String anchorJson) {
        try {
            return OfficeJson.toJson(engine_.insertImage(path, sheetName, imagePath, anchorJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Evaluates all formulas in the workbook and saves cached results.
     */
    public String evaluateFormulas(String path) {
        try {
            return OfficeJson.toJson(engine_.evaluateFormulas(path));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Executes a batch array of workbook operations in a single open/save pass.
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
     * Exports a worksheet to an RFC 4180 CSV file.
     */
    public String toCsv(String path, String sheetName, String csvPath, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.toCsv(path, sheetName, csvPath, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Imports an RFC 4180 CSV file into a worksheet.
     */
    public String fromCsv(String csvPath, String xlsxPath, String sheetName, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.fromCsv(csvPath, xlsxPath, sheetName, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Searches cells matching {@code query} in one sheet or across the entire workbook.
     */
    public String find(String path, String sheetName, String query, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.find(path, sheetName, query, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Replaces text across string cells in one sheet or the whole workbook.
     */
    public String replace(String path, String sheetName, String replacementsJson, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.replace(path, sheetName, replacementsJson, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Inserts {@code count} blank rows at 1-based {@code startRow}, shifting existing rows down.
     */
    public String insertRows(String path, String sheetName, int startRow, int count) {
        try {
            return OfficeJson.toJson(engine_.insertRows(path, sheetName, startRow, count));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Deletes {@code count} rows starting at 1-based {@code startRow}, shifting remaining rows up.
     */
    public String deleteRows(String path, String sheetName, int startRow, int count) {
        try {
            return OfficeJson.toJson(engine_.deleteRows(path, sheetName, startRow, count));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Sets column widths (in character units) for one or more columns (e.g. {@code "A"}, {@code "A,C"}, {@code "A:D"}).
     */
    public String setColumnWidth(String path, String sheetName, String columnsSpec, double widthChars) {
        try {
            return OfficeJson.toJson(engine_.setColumnWidth(path, sheetName, columnsSpec, widthChars));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Auto-sizes specified columns or all populated columns when {@code columnsSpec} is blank.
     */
    public String autoSizeColumns(String path, String sheetName, String columnsSpec) {
        try {
            return OfficeJson.toJson(engine_.autoSizeColumns(path, sheetName, columnsSpec));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Sets the height (in points) of a 1-based row.
     */
    public String setRowHeight(String path, String sheetName, int rowNum, double heightPoints) {
        try {
            return OfficeJson.toJson(engine_.setRowHeight(path, sheetName, rowNum, heightPoints));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Freezes {@code cols} columns and {@code rows} rows (or unfreezes with {@code 0, 0}).
     */
    public String freezePane(String path, String sheetName, int cols, int rows) {
        try {
            return OfficeJson.toJson(engine_.freezePane(path, sheetName, cols, rows));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Enables an auto-filter on {@code rangeRef}, or clears it when {@code rangeRef} is null/empty.
     */
    public String autoFilter(String path, String sheetName, String rangeRef) {
        try {
            return OfficeJson.toJson(engine_.autoFilter(path, sheetName, rangeRef));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Sets sheet visibility ({@code "visible"}, {@code "hidden"}, or {@code "veryHidden"}).
     */
    public String setSheetVisibility(String path, String sheetName, String visibility) {
        try {
            return OfficeJson.toJson(engine_.setSheetVisibility(path, sheetName, visibility));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Adds a hyperlink to a cell (URL, document cell/sheet reference, email, or file).
     */
    public String setHyperlink(String path, String sheetName, String cellRef, String target, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.setHyperlink(path, sheetName, cellRef, target, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Adds a data validation rule (list, integer, decimal, textLength, date, or custom formula) to {@code rangeRef}.
     */
    public String setValidation(String path, String sheetName, String rangeRef, String validationJson) {
        try {
            return OfficeJson.toJson(engine_.setValidation(path, sheetName, rangeRef, validationJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Adds a conditional formatting rule to {@code rangeRef}.
     */
    public String addConditionalFormat(String path, String sheetName, String rangeRef, String ruleJson) {
        try {
            return OfficeJson.toJson(engine_.addConditionalFormat(path, sheetName, rangeRef, ruleJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Creates a chart ({@code column}, {@code bar}, {@code line}, {@code pie}, {@code area}, {@code scatter}).
     */
    public String addChart(String path, String sheetName, String chartJson) {
        try {
            return OfficeJson.toJson(engine_.addChart(path, sheetName, chartJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Lists defined names (named ranges and formulas) in a workbook.
     */
    public String listNames(String path) {
        try {
            return OfficeJson.toJson(engine_.listNames(path));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Creates or updates a defined name (named range or formula).
     */
    public String setName(String path, String name, String formula, String scopeSheet) {
        try {
            return OfficeJson.toJson(engine_.setName(path, name, formula, scopeSheet));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Deletes a defined name from a workbook.
     */
    public String deleteName(String path, String name) {
        try {
            return OfficeJson.toJson(engine_.deleteName(path, name));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Configures print page setup (orientation, paper size, fit-to-page, margins, repeat rows/cols).
     */
    public String setPageSetup(String path, String sheetName, String setupJson) {
        try {
            return OfficeJson.toJson(engine_.setPageSetup(path, sheetName, setupJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Enables sheet protection with {@code password}, or unprotects the sheet when blank.
     */
    public String protectSheet(String path, String sheetName, String password) {
        try {
            return OfficeJson.toJson(engine_.protectSheet(path, sheetName, password));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Sorts rows within {@code rangeRef} by a key column while keeping row styles and comments aligned.
     */
    public String sortRange(String path, String sheetName, String rangeRef, String optionsJson) {
        try {
            return OfficeJson.toJson(engine_.sortRange(path, sheetName, rangeRef, optionsJson));
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return OfficeJson.errorJson(ex);
        }
    }

    /**
     * Extracts all embedded pictures from a workbook into a sandboxed output directory.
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
