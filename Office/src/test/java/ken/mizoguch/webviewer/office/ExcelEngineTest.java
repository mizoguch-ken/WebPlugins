package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExcelEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void createReadWriteAppendStyleAndFormulas() throws Exception {
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            ExcelApi excel = office.excel();

            String spec = """
                    {
                      "properties": {"title": "Sales Q4", "creator": "QA"},
                      "sheets": [{
                        "name": "Orders",
                        "headers": ["Item", "Qty", "Price", "Total"],
                        "headerStyle": {"bold": true, "fillColor": "#2B579A", "fontColor": "#FFFFFF", "fontSize": 12},
                        "rows": [
                          ["Apple", 2, 150, {"formula": "B2*C2"}],
                          ["Banana", 5, 80, {"formula": "B3*C3"}]
                        ],
                        "merges": ["A5:C5"],
                        "freezePane": {"rows": 1, "cols": 0}
                      }]
                    }
                    """;
            JsonObject created = OfficeTestSupport.parse(excel.create("work/sales.xlsx", spec));
            assertTrue(created.get("ok").getAsBoolean());
            assertEquals(1, created.get("sheetCount").getAsInt());

            JsonObject info = OfficeTestSupport.parse(excel.info("work/sales.xlsx"));
            assertTrue(info.get("ok").getAsBoolean());
            assertEquals("Sales Q4", info.getAsJsonObject("properties").get("title").getAsString());

            JsonObject readHeaders = OfficeTestSupport.parse(
                    excel.readSheet("work/sales.xlsx", "Orders", "{\"headerRow\":true,\"includeFormulas\":true}"));
            assertTrue(readHeaders.get("ok").getAsBoolean());
            JsonArray records = readHeaders.getAsJsonArray("records");
            assertEquals(2, records.size());
            assertEquals(300, records.get(0).getAsJsonObject().get("Total").getAsInt());
            assertEquals("B2*C2", readHeaders.getAsJsonObject("formulas").get("D2").getAsString());

            // writeCell & readCell with style & comment
            JsonObject writeCell = OfficeTestSupport.parse(excel.writeCell(
                    "work/sales.xlsx", "Orders", "D4",
                    "{\"formula\":\"SUM(D2:D3)\",\"comment\":\"Grand total\",\"style\":{\"bold\":true,\"fontSize\":14,\"numberFormat\":\"#,##0\"}}"));
            assertTrue(writeCell.get("ok").getAsBoolean());
            assertEquals(700, writeCell.get("value").getAsInt());

            JsonObject readCell = OfficeTestSupport.parse(excel.readCell("work/sales.xlsx", "Orders", "D4"));
            assertTrue(readCell.get("ok").getAsBoolean());
            assertEquals(700, readCell.get("value").getAsInt());
            assertEquals("Grand total", readCell.get("comment").getAsString());
            assertEquals(14, readCell.getAsJsonObject("style").get("fontSize").getAsInt());
            assertTrue(readCell.getAsJsonObject("style").get("bold").getAsBoolean());

            // appendRows using object mapping
            JsonObject appended = OfficeTestSupport.parse(excel.appendRows(
                    "work/sales.xlsx", "Orders",
                    "[{\"Item\":\"Cherry\",\"Qty\":4,\"Price\":250,\"Total\":1000}]", null));
            assertTrue(appended.get("ok").getAsBoolean());
            assertEquals(1, appended.get("rowsAppended").getAsInt());

            // Pagination readSheet
            JsonObject paged = OfficeTestSupport.parse(excel.readSheet(
                    "work/sales.xlsx", "Orders", "{\"range\":\"A2:D5\",\"offsetRow\":1,\"maxRows\":2}"));
            assertTrue(paged.get("ok").getAsBoolean());
            assertEquals(2, paged.get("rowCount").getAsInt());
            assertTrue(paged.get("truncated").getAsBoolean());
            assertEquals("Banana", paged.getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsString());
        } finally {
            office.close();
        }
    }

    @Test
    void styleDeduplicationSheetManagementMergeImageApplyAndCsv() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/logo.png"), 64, 32);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            ExcelApi excel = office.excel();

            // Verify style deduplication when styling 500 cells identically
            JsonArray rows = new JsonArray();
            for (int r = 0; r < 100; r++) {
                JsonArray row = new JsonArray();
                for (int c = 0; c < 5; c++) {
                    row.add(r * 5 + c);
                }
                rows.add(row);
            }
            assertTrue(OfficeTestSupport.parse(
                    excel.writeRange("style/dedup.xlsx", "Data", "A1", rows.toString(), null))
                    .get("ok").getAsBoolean());

            JsonObject styled = OfficeTestSupport.parse(excel.setStyle(
                    "style/dedup.xlsx", "Data", "A1:E100",
                    "{\"fontName\":\"Arial\",\"fontSize\":11,\"bold\":true,\"fillColor\":\"#EFEFEF\",\"border\":\"thin\"}"));
            assertTrue(styled.get("ok").getAsBoolean());
            assertEquals(500, styled.get("styledCells").getAsInt());

            try (InputStream in = Files.newInputStream(tempDir.resolve("style/dedup.xlsx"));
                    XSSFWorkbook wb = new XSSFWorkbook(in)) {
                assertTrue(wb.getNumCellStyles() < 10, "Expected deduplicated cell styles, got " + wb.getNumCellStyles());
            }

            // Sheet management + merge/unmerge + image + batch apply
            assertTrue(OfficeTestSupport.parse(excel.addSheet("style/dedup.xlsx", "Summary")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.copySheet("style/dedup.xlsx", "Summary", "CopySummary")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.renameSheet("style/dedup.xlsx", "CopySummary", "FinalSummary")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.deleteSheet("style/dedup.xlsx", "Summary")).get("ok").getAsBoolean());

            assertTrue(OfficeTestSupport.parse(excel.mergeCells("style/dedup.xlsx", "FinalSummary", "A1:C1")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.unmergeCells("style/dedup.xlsx", "FinalSummary", "A1:C1")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.insertImage("style/dedup.xlsx", "FinalSummary", "assets/logo.png", "{\"ref\":\"B2\"}")).get("ok").getAsBoolean());

            String batchOps = """
                    [
                      {"op":"setCell","sheet":"FinalSummary","ref":"A1","value":"Title"},
                      {"op":"setCell","sheet":"FinalSummary","ref":"A2","value":10},
                      {"op":"setCell","sheet":"FinalSummary","ref":"A3","value":20},
                      {"op":"setFormula","sheet":"FinalSummary","ref":"A4","formula":"SUM(A2:A3)"},
                      {"op":"setColumnWidth","sheet":"FinalSummary","col":"A","width":18},
                      {"op":"setRowHeight","sheet":"FinalSummary","row":1,"height":26},
                      {"op":"autoFilter","sheet":"FinalSummary","range":"A1:A4"}
                    ]
                    """;
            JsonObject applied = OfficeTestSupport.parse(
                    excel.apply("style/dedup.xlsx", batchOps, "style/dedup_out.xlsx"));
            assertTrue(applied.get("ok").getAsBoolean());
            assertEquals(7, applied.get("operationsApplied").getAsInt());

            JsonObject evalRes = OfficeTestSupport.parse(excel.evaluateFormulas("style/dedup_out.xlsx"));
            assertTrue(evalRes.get("ok").getAsBoolean());
            assertEquals(0, evalRes.get("errorCount").getAsInt());

            // CSV round-trip with quotes, commas, newlines, UTF-8 BOM
            assertTrue(OfficeTestSupport.parse(excel.create("csv/src.xlsx", """
                    {"sheets":[{"name":"T","rows":[["Name","Note"],["Alice","Hello, \\"World\\""],["Bob","Line1\\nLine2"],["00123",42]]}]}
                    """)).get("ok").getAsBoolean());

            JsonObject csvOut = OfficeTestSupport.parse(
                    excel.toCsv("csv/src.xlsx", "T", "csv/out.csv", "{\"bom\":true}"));
            assertTrue(csvOut.get("ok").getAsBoolean());
            byte[] csvBytes = Files.readAllBytes(tempDir.resolve("csv/out.csv"));
            assertEquals((byte) 0xEF, csvBytes[0]);
            assertEquals((byte) 0xBB, csvBytes[1]);
            assertEquals((byte) 0xBF, csvBytes[2]);

            JsonObject csvIn = OfficeTestSupport.parse(
                    excel.fromCsv("csv/out.csv", "csv/reimported.xlsx", "Imported", "{\"parseNumbers\":true}"));
            assertTrue(csvIn.get("ok").getAsBoolean());

            JsonObject readBack = OfficeTestSupport.parse(
                    excel.readSheet("csv/reimported.xlsx", "Imported", null));
            JsonArray rRows = readBack.getAsJsonArray("rows");
            assertEquals("Hello, \"World\"", rRows.get(1).getAsJsonArray().get(1).getAsString());
            assertEquals("Line1\nLine2", rRows.get(2).getAsJsonArray().get(1).getAsString());
            assertEquals("00123", rRows.get(3).getAsJsonArray().get(0).getAsString());
            assertEquals(42, rRows.get(3).getAsJsonArray().get(1).getAsInt());

            // Cannot delete last sheet
            assertFalse(OfficeTestSupport.parse(excel.deleteSheet("csv/reimported.xlsx", "Imported")).get("ok").getAsBoolean());

            // Formula neutralization is opt-in via sanitizeFormulas
            Path formulaFile = tempDir.resolve("csv/formula.xlsx");
            Files.createDirectories(formulaFile.getParent());
            try (XSSFWorkbook wb = new XSSFWorkbook()) {
                var sheet = wb.createSheet("F");
                String[] vals = { "Cmd", "=SUM(1,2)", "+cmd", "-1+2", "@foo", "normal" };
                for (int r = 0; r < vals.length; r++) {
                    sheet.createRow(r).createCell(0).setCellValue(vals[r]);
                }
                try (var out = Files.newOutputStream(formulaFile)) {
                    wb.write(out);
                }
            }
            assertTrue(OfficeTestSupport.parse(
                    excel.toCsv("csv/formula.xlsx", "F", "csv/formula_raw.csv", "{\"evaluateFormulas\":false}")).get("ok").getAsBoolean());
            String rawCsv = Files.readString(tempDir.resolve("csv/formula_raw.csv"));
            assertTrue(rawCsv.contains("=SUM(1,2)"));
            assertTrue(rawCsv.contains("+cmd"));
            assertTrue(rawCsv.contains("-1+2"));
            assertTrue(rawCsv.contains("@foo"));

            assertTrue(OfficeTestSupport.parse(
                    excel.toCsv("csv/formula.xlsx", "F", "csv/formula_safe.csv",
                            "{\"evaluateFormulas\":false,\"sanitizeFormulas\":true}")).get("ok").getAsBoolean());
            String safeCsv = Files.readString(tempDir.resolve("csv/formula_safe.csv"));
            assertTrue(safeCsv.contains("'=SUM(1,2)"));
            assertTrue(safeCsv.contains("'+cmd"));
            assertTrue(safeCsv.contains("'-1+2"));
            assertTrue(safeCsv.contains("'@foo"));
            assertTrue(safeCsv.contains("normal"));
        } finally {
            office.close();
        }
    }

    @Test
    void xlsmLegacyXlsReadOnlyAndV11Features() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/badge.png"), 40, 20);
        Path xlsPath = tempDir.resolve("legacy/old.xls");
        Files.createDirectories(xlsPath.getParent());
        try (HSSFWorkbook hssf = new HSSFWorkbook()) {
            Sheet s = hssf.createSheet("LegacySheet");
            Row r0 = s.createRow(0);
            r0.createCell(0).setCellValue("Code");
            r0.createCell(1).setCellValue("Amount");
            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue("X-100");
            r1.createCell(1).setCellValue(350);
            try (OutputStream out = Files.newOutputStream(xlsPath)) {
                hssf.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            ExcelApi excel = office.excel();

            // 1. Legacy .xls read support + write protection
            JsonObject xlsInspect = OfficeTestSupport.parse(office.inspect("legacy/old.xls"));
            assertTrue(xlsInspect.get("ok").getAsBoolean());
            assertEquals("xls", xlsInspect.get("format").getAsString());
            assertTrue(OfficeTestSupport.parse(office.extractText("legacy/old.xls")).get("text").getAsString().contains("X-100"));
            assertTrue(OfficeTestSupport.parse(excel.info("legacy/old.xls")).get("ok").getAsBoolean());
            JsonObject xlsRead = OfficeTestSupport.parse(excel.readSheet("legacy/old.xls", "LegacySheet", "{\"headerRow\":true}"));
            assertEquals(350, xlsRead.getAsJsonArray("records").get(0).getAsJsonObject().get("Amount").getAsInt());
            assertEquals("X-100", OfficeTestSupport.parse(excel.readCell("legacy/old.xls", "LegacySheet", "A2")).get("value").getAsString());
            assertEquals(1, OfficeTestSupport.parse(excel.find("legacy/old.xls", "LegacySheet", "X-100", null)).get("matchCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(excel.toCsv("legacy/old.xls", "LegacySheet", "legacy/old.csv", null)).get("ok").getAsBoolean());

            JsonObject writeBlocked = OfficeTestSupport.parse(excel.writeCell("legacy/old.xls", "LegacySheet", "A2", "\"Edit\""));
            assertFalse(writeBlocked.get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(excel.writeRange("legacy/old.xls", "LegacySheet", "A3", "[[\"Y\"]]", null)).get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(excel.appendRows("legacy/old.xls", "LegacySheet", "[[\"Z\"]]", null)).get("ok").getAsBoolean());

            // 2. Macro-enabled .xlsm create/inspect/edit/read (no VBA yet)
            assertTrue(OfficeTestSupport.parse(excel.create("xlsm/book.xlsm",
                    "{\"sheets\":[{\"name\":\"S1\",\"headers\":[\"Item\",\"Score\"],\"rows\":[[\"Beta\",20],[\"Alpha\",90],[\"Gamma\",50]]}]}")).get("ok").getAsBoolean());
            JsonObject xlsmInspect = OfficeTestSupport.parse(office.inspect("xlsm/book.xlsm"));
            assertEquals("xlsm", xlsmInspect.get("format").getAsString());
            assertTrue(xlsmInspect.get("macroEnabled").getAsBoolean());
            assertFalse(xlsmInspect.get("hasMacros").getAsBoolean());

            // 3. find / replace / insertRows / deleteRows / sizing / freezePane / autoFilter / sheetVisibility
            assertEquals(1, OfficeTestSupport.parse(excel.find("xlsm/book.xlsm", "S1", "^Al.*$", "{\"regex\":true}")).get("matchCount").getAsInt());
            assertEquals(1, OfficeTestSupport.parse(excel.replace("xlsm/book.xlsm", "S1", "{\"Alpha\":\"AlphaPlus\"}", null)).get("replacementCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(excel.insertRows("xlsm/book.xlsm", "S1", 2, 1)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.deleteRows("xlsm/book.xlsm", "S1", 2, 1)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.setColumnWidth("xlsm/book.xlsm", "S1", "A:B", 22)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.autoSizeColumns("xlsm/book.xlsm", "S1", "A")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.setRowHeight("xlsm/book.xlsm", "S1", 1, 24)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.freezePane("xlsm/book.xlsm", "S1", 1, 1)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.autoFilter("xlsm/book.xlsm", "S1", "A1:B4")).get("ok").getAsBoolean());

            assertTrue(OfficeTestSupport.parse(excel.addSheet("xlsm/book.xlsm", "HiddenTab")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.setSheetVisibility("xlsm/book.xlsm", "HiddenTab", "hidden")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.setSheetVisibility("xlsm/book.xlsm", "HiddenTab", "visible")).get("ok").getAsBoolean());

            // 4. Hyperlink + blocked dangerous scheme
            assertTrue(OfficeTestSupport.parse(excel.setHyperlink("xlsm/book.xlsm", "S1", "C1", "https://example.com", "{\"label\":\"Docs\"}")).get("ok").getAsBoolean());
            JsonObject c1 = OfficeTestSupport.parse(excel.readCell("xlsm/book.xlsm", "S1", "C1"));
            assertEquals("https://example.com", c1.getAsJsonObject("hyperlink").get("address").getAsString());
            assertFalse(OfficeTestSupport.parse(excel.setHyperlink("xlsm/book.xlsm", "S1", "C2", "javascript:alert(1)", null)).get("ok").getAsBoolean());

            // 5. Validation, conditional formatting, chart, defined names, page setup, protectSheet, sortRange, extractImages
            assertTrue(OfficeTestSupport.parse(excel.setValidation("xlsm/book.xlsm", "S1", "C2:C4", "{\"type\":\"list\",\"values\":[\"OK\",\"HOLD\"]}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.addConditionalFormat("xlsm/book.xlsm", "S1", "B2:B4", "{\"operator\":\"gt\",\"formula1\":\"50\",\"fillColor\":\"#E2EFDA\",\"bold\":true}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(excel.addChart("xlsm/book.xlsm", "S1", "{\"type\":\"column\",\"title\":\"Scores\",\"categoriesRange\":\"A2:A4\",\"valuesRange\":\"B2:B4\",\"anchor\":{\"ref\":\"E2\",\"endRef\":\"K14\"}}")).get("ok").getAsBoolean());

            int beforeNames = OfficeTestSupport.parse(excel.listNames("xlsm/book.xlsm")).getAsJsonArray("names").size();
            assertTrue(OfficeTestSupport.parse(excel.setName("xlsm/book.xlsm", "TopScores", "S1!$B$2:$B$4", null)).get("ok").getAsBoolean());
            JsonArray afterSetNames = OfficeTestSupport.parse(excel.listNames("xlsm/book.xlsm")).getAsJsonArray("names");
            assertEquals(beforeNames + 1, afterSetNames.size());
            assertTrue(afterSetNames.toString().contains("TopScores"));
            assertTrue(OfficeTestSupport.parse(excel.deleteName("xlsm/book.xlsm", "TopScores")).get("ok").getAsBoolean());
            JsonArray afterDelNames = OfficeTestSupport.parse(excel.listNames("xlsm/book.xlsm")).getAsJsonArray("names");
            assertEquals(beforeNames, afterDelNames.size());
            assertFalse(afterDelNames.toString().contains("TopScores"));

            JsonObject ps = OfficeTestSupport.parse(excel.setPageSetup("xlsm/book.xlsm", "S1", "{\"orientation\":\"landscape\",\"paperSize\":\"A4\",\"fitWidth\":1,\"marginTop\":0.5}"));
            assertTrue(ps.get("landscape").getAsBoolean());

            JsonObject sorted = OfficeTestSupport.parse(excel.sortRange("xlsm/book.xlsm", "S1", "A1:B4", "{\"column\":\"B\",\"order\":\"desc\",\"hasHeader\":true}"));
            assertTrue(sorted.get("ok").getAsBoolean());
            assertEquals("AlphaPlus", OfficeTestSupport.parse(excel.readCell("xlsm/book.xlsm", "S1", "A2")).get("value").getAsString());

            assertTrue(OfficeTestSupport.parse(excel.protectSheet("xlsm/book.xlsm", "S1", "pw123")).get("protected").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(excel.protectSheet("xlsm/book.xlsm", "S1", "")).get("protected").getAsBoolean());

            assertTrue(OfficeTestSupport.parse(excel.insertImage("xlsm/book.xlsm", "S1", "assets/badge.png", "{\"ref\":\"D2\"}")).get("ok").getAsBoolean());
            JsonObject imgs = OfficeTestSupport.parse(excel.extractImages("xlsm/book.xlsm", "xlsm/extracted_imgs", null));
            assertTrue(imgs.get("ok").getAsBoolean());
            assertEquals(1, imgs.get("imageCount").getAsInt());
            Path firstImg = tempDir.resolve(imgs.getAsJsonArray("images").get(0).getAsJsonObject().get("path").getAsString());
            byte[] pngBytes = Files.readAllBytes(firstImg);
            assertEquals((byte) 0x89, pngBytes[0]);
            assertEquals((byte) 0x50, pngBytes[1]);
        } finally {
            office.close();
        }
    }
}
