package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.XWPFComment;
import org.apache.poi.xwpf.usermodel.XWPFComments;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFFootnote;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WordEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void createReadAppendImageAndApply() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/banner.png"), 120, 60);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            WordApi word = office.word();
            String spec = """
                    {
                      "properties": {"title": "Project Spec", "creator": "QA"},
                      "header": {"text": "Confidential Header", "align": "right"},
                      "footer": {"text": "Footer Notice", "align": "center"},
                      "blocks": [
                        {"type": "heading", "level": 1, "text": "System Overview"},
                        {"type": "paragraph", "runs": [
                          {"text": "Hello ", "bold": true, "color": "#2B579A"},
                          {"text": "World", "italic": true}
                        ]},
                        {"type": "list", "ordered": true, "items": ["Step One", "Step Two"]},
                        {"type": "table", "headers": ["Key", "Value"], "rows": [["Mode", "Auto"], ["Status", "OK"]]},
                        {"type": "image", "path": "assets/banner.png", "widthPt": 100, "caption": "Fig 1"},
                        {"type": "pageBreak"}
                      ]
                    }
                    """;
            JsonObject created = OfficeTestSupport.parse(word.create("docs/spec.docx", spec));
            assertTrue(created.get("ok").getAsBoolean());
            assertEquals(1, created.get("tableCount").getAsInt());
            assertEquals(1, created.get("imageCount").getAsInt());

            assertTrue(OfficeTestSupport.parse(
                    word.appendParagraph("docs/spec.docx", "{\"text\":\"Appended summary\"}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(
                    word.appendTable("docs/spec.docx", "{\"headers\":[\"A\",\"B\"],\"rows\":[[\"1\",\"2\"]]}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(
                    word.insertImage("docs/spec.docx", "assets/banner.png", "{\"widthPt\":80}")).get("ok").getAsBoolean());

            JsonObject readRes = OfficeTestSupport.parse(word.read("docs/spec.docx", "{\"includeRuns\":true}"));
            assertTrue(readRes.get("ok").getAsBoolean());
            assertEquals("Project Spec", readRes.getAsJsonObject("properties").get("title").getAsString());
            assertTrue(readRes.get("text").getAsString().contains("System Overview"));
            assertTrue(readRes.get("text").getAsString().contains("Appended summary"));
            assertEquals(2, readRes.getAsJsonArray("tables").size());
            assertEquals(2, readRes.getAsJsonArray("images").size());

            JsonObject textOnly = OfficeTestSupport.parse(word.extractText("docs/spec.docx"));
            assertTrue(textOnly.get("ok").getAsBoolean());
            assertTrue(textOnly.get("text").getAsString().contains("Confidential Header"));

            String ops = """
                    [
                      {"op": "updateTableCell", "tableIndex": 0, "row": 1, "col": 1, "text": "Manual", "bold": true},
                      {"op": "setHeader", "value": "Updated Header"},
                      {"op": "addParagraph", "text": "Batch End"}
                    ]
                    """;
            JsonObject applied = OfficeTestSupport.parse(word.apply("docs/spec.docx", ops, "docs/spec_v2.docx"));
            assertTrue(applied.get("ok").getAsBoolean());
            assertEquals(3, applied.get("operationsApplied").getAsInt());

            JsonObject readV2 = OfficeTestSupport.parse(word.read("docs/spec_v2.docx", null));
            JsonArray tbl0Rows = readV2.getAsJsonArray("tables").get(0).getAsJsonObject().getAsJsonArray("rows");
            assertEquals("Manual", tbl0Rows.get(1).getAsJsonArray().get(1).getAsString());
            assertEquals("Updated Header", readV2.getAsJsonArray("headers").get(0).getAsString());
            assertTrue(readV2.get("text").getAsString().contains("Batch End"));
        } finally {
            office.close();
        }
    }

    @Test
    void replacesPlaceholdersSplitAcrossMultipleRunsPreservingFormatting() throws Exception {
        Path docPath = tempDir.resolve("docs/split_runs.docx");
        Files.createDirectories(docPath.getParent());

        try (XWPFDocument doc = new XWPFDocument()) {
            // Body paragraph split across 3 runs with distinct formatting on first run
            XWPFParagraph bodyP = doc.createParagraph();
            XWPFRun r0 = bodyP.createRun();
            r0.setText("Dear {{cus");
            r0.setBold(true);
            r0.setColor("CC0000");
            XWPFRun r1 = bodyP.createRun();
            r1.setText("tomer");
            XWPFRun r2 = bodyP.createRun();
            r2.setText("Name}}, welcome!");

            // Table cell split across 3 runs
            XWPFTable table = doc.createTable(1, 1);
            XWPFParagraph cellP = table.getRow(0).getCell(0).getParagraphs().get(0);
            cellP.createRun().setText("Order: {{or");
            cellP.createRun().setText("der");
            cellP.createRun().setText("Id}}");

            // Header & Footer split across runs
            XWPFHeader header = doc.createHeader(HeaderFooterType.DEFAULT);
            XWPFParagraph hp = header.createParagraph();
            hp.createRun().setText("Hdr {{co");
            hp.createRun().setText("de}}");

            XWPFFooter footer = doc.createFooter(HeaderFooterType.DEFAULT);
            XWPFParagraph fp = footer.createParagraph();
            fp.createRun().setText("Ftr {{ye");
            fp.createRun().setText("ar}}");

            try (OutputStream out = Files.newOutputStream(docPath)) {
                doc.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            String replacements = """
                    {
                      "{{customerName}}": "Alice",
                      "{{orderId}}": "ORD-99",
                      "{{code}}": "ACME",
                      "{{year}}": "2026"
                    }
                    """;
            JsonObject res = OfficeTestSupport.parse(
                    office.word().replaceText("docs/split_runs.docx", replacements, "docs/split_runs_out.docx"));
            assertTrue(res.get("ok").getAsBoolean());
            assertEquals(4, res.get("replacementCount").getAsInt());

            try (InputStream in = Files.newInputStream(tempDir.resolve("docs/split_runs_out.docx"));
                    XWPFDocument reloaded = new XWPFDocument(in)) {
                XWPFParagraph p = reloaded.getParagraphs().get(0);
                assertEquals("Dear Alice, welcome!", p.getText());
                assertTrue(p.getRuns().get(0).isBold());
                assertEquals("CC0000", p.getRuns().get(0).getColor());
                assertEquals("ORD-99", reloaded.getTables().get(0).getRow(0).getCell(0).getText().replace("Order: ", ""));
                assertTrue(reloaded.getHeaderList().get(0).getText().contains("Hdr ACME"));
                assertTrue(reloaded.getFooterList().get(0).getText().contains("Ftr 2026"));
            }
        } finally {
            office.close();
        }
    }

    @Test
    void docmHyperlinksHeaderFooterTablesMergeFootnotesCommentsAndExtractImages() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/word_pic.png"), 80, 40);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            WordApi word = office.word();
            String spec = """
                    {
                      "pageSetup": {"paperSize": "LETTER", "orientation": "landscape", "marginTop": 54},
                      "header": {"text": "Top - Page {{PAGE}} of {{NUMPAGES}}", "align": "right"},
                      "footer": {"text": "Confidential", "pageNumbers": true, "align": "center"},
                      "blocks": [
                        {"type": "paragraph", "runs": [{"text": "Visit Portal", "url": "https://example.com"}]},
                        {"type": "table", "headers": ["ColA", "ColB"], "rows": [["R1A", "R1B"], ["R2A", "R2B"]]},
                        {"type": "image", "path": "assets/word_pic.png", "widthPt": 60}
                      ]
                    }
                    """;
            assertTrue(OfficeTestSupport.parse(word.create("docs/macro_doc.docm", spec)).get("ok").getAsBoolean());
            JsonObject inspected = OfficeTestSupport.parse(office.inspect("docs/macro_doc.docm"));
            assertEquals("docm", inspected.get("format").getAsString());
            assertTrue(inspected.get("macroEnabled").getAsBoolean());
            assertFalse(inspected.get("hasMacros").getAsBoolean());

            // Unsafe hyperlink scheme rejected
            assertFalse(OfficeTestSupport.parse(word.create("docs/bad_link.docx",
                    "{\"blocks\":[{\"type\":\"paragraph\",\"runs\":[{\"text\":\"Bad\",\"url\":\"javascript:alert(1)\"}]}]}"))
                    .get("ok").getAsBoolean());

            // Search, table row mutations, header/footer & page setup updates
            assertEquals(1, OfficeTestSupport.parse(word.find("docs/macro_doc.docm", "Portal", null)).get("matchCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(word.setHeader("docs/macro_doc.docm",
                    "{\"text\":\"Hdr {{PAGE}}/{{NUMPAGES}}\"}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(word.setFooter("docs/macro_doc.docm",
                    "{\"text\":\"Ftr\",\"pageNumbers\":true}")).get("ok").getAsBoolean());
            assertEquals(4, OfficeTestSupport.parse(word.addTableRow("docs/macro_doc.docm", 0, "[\"R3A\",\"R3B\"]", null))
                    .get("rowCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(word.updateTableCell("docs/macro_doc.docm", 0, 1, 1, "\"UpdatedCell\""))
                    .get("ok").getAsBoolean());
            assertEquals(3, OfficeTestSupport.parse(word.deleteTableRow("docs/macro_doc.docm", 0, 2))
                    .get("rowCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(word.setPageSetup("docs/macro_doc.docm",
                    "{\"paperSize\":\"A4\",\"orientation\":\"portrait\"}")).get("ok").getAsBoolean());

            JsonObject imgs = OfficeTestSupport.parse(word.extractImages("docs/macro_doc.docm", "docs/out_imgs", null));
            assertEquals(1, imgs.get("imageCount").getAsInt());

            // Merge two documents (including .docm)
            assertTrue(OfficeTestSupport.parse(word.create("docs/part2.docx",
                    "{\"blocks\":[{\"type\":\"paragraph\",\"text\":\"Appended Section\"}]}")).get("ok").getAsBoolean());
            JsonObject merged = OfficeTestSupport.parse(word.merge(
                    "[\"docs/macro_doc.docm\",\"docs/part2.docx\"]", "docs/merged.docm", "{\"pageBreak\":true}"));
            assertTrue(merged.get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(word.read("docs/merged.docm", null))
                    .get("text").getAsString().contains("Appended Section"));

            // Footnotes and comments created via POI are exposed by inspect and word.read
            Path annotatedPath = tempDir.resolve("docs/annotated.docx");
            try (XWPFDocument doc = new XWPFDocument()) {
                XWPFParagraph p = doc.createParagraph();
                p.createRun().setText("Body with annotations");
                XWPFFootnote fn = doc.createFootnote();
                fn.createParagraph().createRun().setText("Clarifying footnote");
                p.addFootnoteReference(fn);
                XWPFComments comments = doc.createComments();
                XWPFComment cmt = comments.createComment(BigInteger.ZERO);
                cmt.setAuthor("Alice");
                cmt.createParagraph().createRun().setText("Review note");
                try (OutputStream out = Files.newOutputStream(annotatedPath)) {
                    doc.write(out);
                }
            }
            JsonObject annInspect = OfficeTestSupport.parse(office.inspect("docs/annotated.docx"));
            assertTrue(annInspect.get("footnoteCount").getAsInt() >= 1);
            assertEquals(1, annInspect.get("commentCount").getAsInt());

            JsonObject annRead = OfficeTestSupport.parse(word.read("docs/annotated.docx", null));
            assertEquals("Clarifying footnote",
                    annRead.getAsJsonArray("footnotes").get(0).getAsJsonObject().get("text").getAsString());
            assertEquals("Review note",
                    annRead.getAsJsonArray("comments").get(0).getAsJsonObject().get("text").getAsString());
        } finally {
            office.close();
        }
    }
}
