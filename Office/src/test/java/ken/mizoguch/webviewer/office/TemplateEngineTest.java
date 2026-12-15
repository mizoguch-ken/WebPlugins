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
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemplateEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void excelTemplateExpandsRowsPreservesNativeTypesAndRecalculatesSum() throws Exception {
        Path tplPath = tempDir.resolve("tpl/invoice.xlsx");
        Files.createDirectories(tplPath.getParent());

        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sheet = wb.createSheet("Invoice");
            XSSFRow r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("Customer: {{customer.name}}");
            r0.createCell(1).setCellValue("{{taxable}}");

            XSSFRow r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("Item");
            r1.createCell(1).setCellValue("Qty");
            r1.createCell(2).setCellValue("Price");
            r1.createCell(3).setCellValue("LineTotal");

            // Row 3 (0-based 2): repeating template row
            XSSFRow r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("{{items[].name}}");
            r2.createCell(1).setCellValue("{{items[].qty}}");
            r2.createCell(2).setCellValue("{{items[].price}}");
            r2.createCell(3).setCellFormula("B3*C3");

            // Row 4 (0-based 3): summary footer
            XSSFRow r3 = sheet.createRow(3);
            r3.createCell(0).setCellValue("Grand Total");
            r3.createCell(3).setCellFormula("SUM(D3:D3)");

            try (OutputStream out = Files.newOutputStream(tplPath)) {
                wb.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            JsonObject inspected = OfficeTestSupport.parse(
                    office.template().inspectPlaceholders("tpl/invoice.xlsx"));
            assertTrue(inspected.get("ok").getAsBoolean());
            assertEquals("xlsx", inspected.get("format").getAsString());
            assertTrue(inspected.getAsJsonArray("placeholders").toString().contains("customer.name"));
            assertTrue(inspected.getAsJsonObject("arrays").has("items"));

            String dataJson = """
                    {
                      "customer": {"name": "Acme Corp"},
                      "taxable": true,
                      "items": [
                        {"name": "Pen", "qty": 2, "price": 100},
                        {"name": "Book", "qty": 3, "price": 500},
                        {"name": "Bag", "qty": 1, "price": 1200}
                      ]
                    }
                    """;
            JsonObject rendered = OfficeTestSupport.parse(
                    office.template().render("tpl/invoice.xlsx", "out/invoice_filled.xlsx", dataJson, null));
            assertTrue(rendered.get("ok").getAsBoolean());
            assertEquals(3, rendered.get("expandedRows").getAsInt());

            try (InputStream in = Files.newInputStream(tempDir.resolve("out/invoice_filled.xlsx"));
                    XSSFWorkbook outWb = new XSSFWorkbook(in)) {
                XSSFSheet s = outWb.getSheet("Invoice");
                assertEquals("Customer: Acme Corp", s.getRow(0).getCell(0).getStringCellValue());
                XSSFCell boolCell = s.getRow(0).getCell(1);
                assertEquals(CellType.BOOLEAN, boolCell.getCellType());
                assertTrue(boolCell.getBooleanCellValue());

                assertEquals(CellType.NUMERIC, s.getRow(2).getCell(1).getCellType());
                assertEquals(2.0, s.getRow(2).getCell(1).getNumericCellValue());
                assertEquals(200.0, s.getRow(2).getCell(3).getNumericCellValue());
                assertEquals(1500.0, s.getRow(3).getCell(3).getNumericCellValue());
                assertEquals(1200.0, s.getRow(4).getCell(3).getNumericCellValue());

                XSSFCell totalCell = s.getRow(5).getCell(3);
                assertEquals("SUM(D3:D5)", totalCell.getCellFormula());
                assertEquals(2900.0, totalCell.getNumericCellValue());
            }

            // Empty items removes repeating row cleanly
            JsonObject emptyRendered = OfficeTestSupport.parse(office.template().renderExcel(
                    "tpl/invoice.xlsx", "out/invoice_empty.xlsx",
                    "{\"customer\":{\"name\":\"Empty Co\"},\"taxable\":false,\"items\":[]}", null));
            assertTrue(emptyRendered.get("ok").getAsBoolean());
            assertEquals(0, emptyRendered.get("expandedRows").getAsInt());
            JsonObject readEmpty = OfficeTestSupport.parse(
                    office.excel().readSheet("out/invoice_empty.xlsx", "Invoice", null));
            assertEquals(3, readEmpty.get("rowCount").getAsInt());
            assertEquals("Grand Total",
                    readEmpty.getAsJsonArray("rows").get(2).getAsJsonArray().get(0).getAsString());
        } finally {
            office.close();
        }
    }

    @Test
    void wordTemplateExpandsCtRowsHandlesSplitRunsAndInsertsImage() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/logo.png"), 80, 40);
        Path tplPath = tempDir.resolve("tpl/report.docx");
        Files.createDirectories(tplPath.getParent());

        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph title = doc.createParagraph();
            title.createRun().setText("Report for {{cust");
            title.createRun().setText("omer.name}}");

            XWPFParagraph imgPara = doc.createParagraph();
            imgPara.createRun().setText("Logo: {{@logo}}");

            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("Product");
            table.getRow(0).getCell(1).setText("Amount");

            table.getRow(1).getCell(0).setColor("F9F9F9");
            XWPFParagraph cellP0 = table.getRow(1).getCell(0).getParagraphs().get(0);
            cellP0.createRun().setText("{{items[].na");
            cellP0.createRun().setText("me}}");
            table.getRow(1).getCell(1).setText("{{items[].amount}}");

            try (OutputStream out = Files.newOutputStream(tplPath)) {
                doc.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            JsonObject inspected = OfficeTestSupport.parse(
                    office.template().inspectPlaceholders("tpl/report.docx"));
            assertTrue(inspected.get("ok").getAsBoolean());
            assertTrue(inspected.getAsJsonArray("placeholders").toString().contains("customer.name"));
            assertTrue(inspected.getAsJsonArray("images").toString().contains("logo"));
            assertTrue(inspected.getAsJsonObject("arrays").has("items"));

            String data = """
                    {
                      "customer": {"name": "Beta LLC"},
                      "logo": {"path": "assets/logo.png", "widthPt": 60},
                      "items": [
                        {"name": "Alpha", "amount": 100},
                        {"name": "Beta", "amount": 250}
                      ]
                    }
                    """;
            JsonObject rendered = OfficeTestSupport.parse(
                    office.template().renderWord("tpl/report.docx", "out/report_filled.docx", data, null));
            assertTrue(rendered.get("ok").getAsBoolean());
            assertEquals(2, rendered.get("expandedRows").getAsInt());
            assertEquals(1, rendered.get("imagesInserted").getAsInt());

            // Reload from disk to confirm XML CTRow integrity and image persistence
            try (InputStream in = Files.newInputStream(tempDir.resolve("out/report_filled.docx"));
                    XWPFDocument reloaded = new XWPFDocument(in)) {
                assertEquals("Report for Beta LLC", reloaded.getParagraphs().get(0).getText());
                assertEquals(1, reloaded.getAllPictures().size());
                XWPFTable tbl = reloaded.getTables().get(0);
                assertEquals(3, tbl.getNumberOfRows());
                assertEquals("Alpha", tbl.getRow(1).getCell(0).getText());
                assertEquals("100", tbl.getRow(1).getCell(1).getText());
                assertEquals("Beta", tbl.getRow(2).getCell(0).getText());
                assertEquals("250", tbl.getRow(2).getCell(1).getText());
                assertEquals("F9F9F9", tbl.getRow(2).getCell(0).getColor());
            }
        } finally {
            office.close();
        }
    }

    @Test
    void pptxTemplateRendersTablesAndNotes() throws Exception {
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            String tplSpec = """
                    {
                      "slides": [{
                        "title": "Deck for {{client}}",
                        "notes": "Prepared by {{owner}}",
                        "elements": [{
                          "type": "table",
                          "x": 60, "y": 130, "w": 600, "h": 120,
                          "headers": ["Task", "Status"],
                          "rows": [["{{tasks[].name}}", "{{tasks[].status}}"]]
                        }]
                      }]
                    }
                    """;
            assertTrue(OfficeTestSupport.parse(
                    office.pptx().create("tpl/deck.pptx", tplSpec)).get("ok").getAsBoolean());

            JsonObject inspected = OfficeTestSupport.parse(
                    office.template().inspectPlaceholders("tpl/deck.pptx"));
            assertTrue(inspected.get("ok").getAsBoolean());
            assertTrue(inspected.getAsJsonObject("arrays").has("tasks"));

            String data = """
                    {
                      "client": "Gamma Inc",
                      "owner": "QA Bot",
                      "tasks": [
                        {"name": "Design", "status": "Done"},
                        {"name": "Verify", "status": "Pass"}
                      ]
                    }
                    """;
            JsonObject rendered = OfficeTestSupport.parse(
                    office.template().renderPptx("tpl/deck.pptx", "out/deck_filled.pptx", data, null));
            assertTrue(rendered.get("ok").getAsBoolean());
            assertEquals(2, rendered.get("expandedRows").getAsInt());

            JsonObject read = OfficeTestSupport.parse(office.pptx().read("out/deck_filled.pptx", null));
            JsonObject slide1 = read.getAsJsonArray("slides").get(0).getAsJsonObject();
            assertEquals("Deck for Gamma Inc", slide1.get("title").getAsString());
            assertEquals("Prepared by QA Bot", slide1.get("notes").getAsString());
            JsonArray tableRows = slide1.getAsJsonArray("tables").get(0).getAsJsonObject().getAsJsonArray("rows");
            assertEquals(3, tableRows.size());
            assertEquals("Done", tableRows.get(1).getAsJsonArray().get(1).getAsString());
            assertEquals("Pass", tableRows.get(2).getAsJsonArray().get(1).getAsString());
            assertFalse(tableRows.toString().contains("{{"));
        } finally {
            office.close();
        }
    }

    @Test
    void pipesLoopVarsConditionalsAndMacroTemplatesAcrossAllThreeFormats() throws Exception {
        // 1. Excel .xlsm template with loop vars, pipes, inline & block conditionals
        Path xlsmTpl = tempDir.resolve("tpl/pipe_cond.xlsm");
        Files.createDirectories(xlsmTpl.getParent());
        try (XSSFWorkbook wb = new XSSFWorkbook(XSSFWorkbookType.XLSM)) {
            XSSFSheet s = wb.createSheet("Report");
            XSSFRow hdr = s.createRow(0);
            hdr.createCell(0).setCellValue("{{#if showTitle}}YES{{else}}NO{{/if}} {{code|trim|upper}} {{emptyVal|default:N/A}}");
            hdr.createCell(1).setCellValue("{{#unless archived}}ACTIVE{{/unless}}");

            XSSFRow itemRow = s.createRow(1);
            itemRow.createCell(0).setCellValue("{{$index}}/{{$count}} (#{{$index0}}) {{items[].name|lower}}");
            itemRow.createCell(1).setCellValue("{{items[].price|number:#,##0.00}}");
            itemRow.createCell(2).setCellValue("{{items[].rate|percent:1}}");

            s.createRow(2).createCell(0).setCellValue("{{#if showBlock}}");
            s.createRow(3).createCell(0).setCellValue("Visible Block Row");
            s.createRow(4).createCell(0).setCellValue("{{else}}");
            s.createRow(5).createCell(0).setCellValue("Hidden Else Row");
            s.createRow(6).createCell(0).setCellValue("{{/if}}");

            try (OutputStream out = Files.newOutputStream(xlsmTpl)) {
                wb.write(out);
            }
        }

        // 2. Word .docm template with block conditionals, pipes, and loop vars
        Path docmTpl = tempDir.resolve("tpl/cond.docm");
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("Status: {{#if okFlag}}OK{{else}}FAIL{{/if}} {{tag|trim|upper}}");
            doc.createParagraph().createRun().setText("{{#if showSection}}");
            doc.createParagraph().createRun().setText("Included Paragraph {{score|number:#,##0.00}}");
            doc.createParagraph().createRun().setText("{{else}}");
            doc.createParagraph().createRun().setText("Excluded Paragraph");
            doc.createParagraph().createRun().setText("{{/if}}");

            XWPFTable tbl = doc.createTable(1, 2);
            tbl.getRow(0).getCell(0).setText("{{$index}}/{{$count}}");
            tbl.getRow(0).getCell(1).setText("{{rows[].label|lower}}");
            try (OutputStream out = Files.newOutputStream(docmTpl)) {
                doc.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            // 3. PowerPoint .pptm template with pipes & loop vars
            assertTrue(OfficeTestSupport.parse(office.pptx().create("tpl/cond.pptm", """
                    {
                      "slides": [{
                        "title": "{{heading|trim|upper}} ({{ratio|percent:1}})",
                        "elements": [{
                          "type": "table", "x": 40, "y": 120, "w": 500, "h": 120,
                          "headers": ["Idx", "Item"],
                          "rows": [["{{$index}}/{{$count}}", "{{items[].name|default:Blank}}"]]
                        }]
                      }]
                    }
                    """)).get("ok").getAsBoolean());

            String data = """
                    {
                      "showTitle": true,
                      "archived": false,
                      "code": "  ab12  ",
                      "emptyVal": "",
                      "okFlag": true,
                      "tag": "  live ",
                      "showSection": true,
                      "showBlock": true,
                      "score": 1234.5,
                      "heading": "  q4 deck ",
                      "ratio": 0.256,
                      "items": [
                        {"name": "WIDGET", "price": 1234.5, "rate": 0.125},
                        {"name": "GADGET", "price": 50, "rate": 0.5}
                      ],
                      "rows": [
                        {"label": "ONE"},
                        {"label": "TWO"}
                      ]
                    }
                    """;

            JsonObject xlRes = OfficeTestSupport.parse(office.template().render("tpl/pipe_cond.xlsm", "out/pipe_cond.xlsm", data, null));
            assertTrue(xlRes.get("ok").getAsBoolean());
            assertEquals("xlsm", xlRes.get("format").getAsString());
            String xlText = OfficeTestSupport.parse(office.extractText("out/pipe_cond.xlsm")).get("text").getAsString();
            assertTrue(xlText.contains("YES AB12 N/A"));
            assertTrue(xlText.contains("ACTIVE"));
            assertTrue(xlText.contains("1/2 (#0) widget"));
            assertTrue(xlText.contains("1,234.50"));
            assertTrue(xlText.contains("12.5%"));
            assertTrue(xlText.contains("Visible Block Row"));
            assertFalse(xlText.contains("Hidden Else Row"));

            JsonObject wdRes = OfficeTestSupport.parse(office.template().render("tpl/cond.docm", "out/cond.docm", data, null));
            assertTrue(wdRes.get("ok").getAsBoolean());
            assertEquals("docm", wdRes.get("format").getAsString());
            String wdText = OfficeTestSupport.parse(office.extractText("out/cond.docm")).get("text").getAsString();
            assertTrue(wdText.contains("Status: OK LIVE"));
            assertTrue(wdText.contains("Included Paragraph 1,234.50"));
            assertFalse(wdText.contains("Excluded Paragraph"));
            assertTrue(wdText.contains("1/2"));
            assertTrue(wdText.contains("one"));

            JsonObject pptRes = OfficeTestSupport.parse(office.template().render("tpl/cond.pptm", "out/cond.pptm", data, null));
            assertTrue(pptRes.get("ok").getAsBoolean());
            assertEquals("pptm", pptRes.get("format").getAsString());
            String pptText = OfficeTestSupport.parse(office.extractText("out/cond.pptm")).get("text").getAsString();
            assertTrue(pptText.contains("Q4 DECK (25.6%)"));
            assertTrue(pptText.contains("2/2"));
        } finally {
            office.close();
        }
    }
}
