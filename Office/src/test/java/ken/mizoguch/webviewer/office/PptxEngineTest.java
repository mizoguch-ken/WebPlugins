package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.geom.Rectangle2D;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PptxEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void createReadSlideLifecycleImageAndApply() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/chart.png"), 100, 50);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            PptxApi pptx = office.pptx();
            String spec = """
                    {
                      "properties": {"title": "Quarterly Deck", "creator": "QA"},
                      "slideSize": "16:9",
                      "slides": [
                        {
                          "backgroundColor": "#F5F7FA",
                          "title": "Q4 Review",
                          "subtitle": "Executive Summary",
                          "bullets": ["Revenue up 20%", "Zero incidents"],
                          "notes": "Speak slowly on slide 1"
                        },
                        {
                          "title": "Metrics",
                          "elements": [
                            {"type": "shape", "shape": "roundRect", "x": 48, "y": 130, "w": 240, "h": 80, "fillColor": "#2B579A", "color": "#FFFFFF", "text": "KPI Box"},
                            {"type": "table", "x": 320, "y": 130, "w": 560, "h": 140, "headers": ["Metric", "Score"], "rows": [["Uptime", "99.9%"]]},
                            {"type": "image", "path": "assets/chart.png", "x": 48, "y": 240, "w": 200}
                          ]
                        }
                      ]
                    }
                    """;
            JsonObject created = OfficeTestSupport.parse(pptx.create("decks/review.pptx", spec));
            assertTrue(created.get("ok").getAsBoolean());
            assertEquals(2, created.get("slideCount").getAsInt());
            assertEquals(960, created.get("slideWidthPt").getAsInt());
            assertEquals(540, created.get("slideHeightPt").getAsInt());

            assertTrue(OfficeTestSupport.parse(
                    pptx.addSlide("decks/review.pptx", "{\"title\":\"Closing\"}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(
                    pptx.reorderSlide("decks/review.pptx", 3, 2)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(
                    pptx.insertImage("decks/review.pptx", 2, "assets/chart.png", "{\"x\":100,\"y\":150,\"w\":150}")).get("ok").getAsBoolean());

            JsonObject readRes = OfficeTestSupport.parse(pptx.read("decks/review.pptx", null));
            assertTrue(readRes.get("ok").getAsBoolean());
            assertEquals(3, readRes.get("slideCount").getAsInt());
            JsonArray slides = readRes.getAsJsonArray("slides");
            assertEquals("Q4 Review", slides.get(0).getAsJsonObject().get("title").getAsString());
            assertEquals("Speak slowly on slide 1", slides.get(0).getAsJsonObject().get("notes").getAsString());
            assertEquals("Closing", slides.get(1).getAsJsonObject().get("title").getAsString());

            assertTrue(OfficeTestSupport.parse(pptx.deleteSlide("decks/review.pptx", 2)).get("ok").getAsBoolean());

            String batchOps = """
                    [
                      {"op": "setNotes", "slideIndex": 2, "notes": "Updated notes"},
                      {"op": "addText", "slideIndex": 2, "x": 48, "y": 360, "w": 300, "h": 50, "text": "Footer Tag"},
                      {"op": "setBackground", "slideIndex": 2, "color": "#FFFFFF"}
                    ]
                    """;
            JsonObject applied = OfficeTestSupport.parse(
                    pptx.apply("decks/review.pptx", batchOps, "decks/review_v2.pptx"));
            assertTrue(applied.get("ok").getAsBoolean());
            assertEquals(3, applied.get("operationsApplied").getAsInt());

            JsonObject textOut = OfficeTestSupport.parse(pptx.extractText("decks/review_v2.pptx"));
            assertTrue(textOut.get("text").getAsString().contains("Footer Tag"));
            assertTrue(textOut.get("text").getAsString().contains("Updated notes"));
        } finally {
            office.close();
        }
    }

    @Test
    void replacesSplitRunPlaceholdersAcrossShapesGroupsTablesAndNotes() throws Exception {
        Path deckPath = tempDir.resolve("decks/split.pptx");
        Files.createDirectories(deckPath.getParent());

        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFSlide slide = ppt.createSlide();

            // 1. Text box split across 3 runs
            XSLFTextBox box = slide.createTextBox();
            box.setAnchor(new Rectangle2D.Double(40, 40, 400, 60));
            XSLFTextParagraph p = PptxEngine.resetAndFirstParagraph(box);
            XSLFTextRun r0 = p.addNewTextRun();
            r0.setText("Hello {{pre");
            r0.setBold(true);
            XSLFTextRun r1 = p.addNewTextRun();
            r1.setText("sen");
            XSLFTextRun r2 = p.addNewTextRun();
            r2.setText("ter}}!");

            // 2. Group shape containing a text box
            XSLFGroupShape group = slide.createGroup();
            group.setAnchor(new Rectangle2D.Double(40, 120, 300, 80));
            group.setInteriorAnchor(new Rectangle2D.Double(40, 120, 300, 80));
            XSLFTextBox gBox = group.createTextBox();
            gBox.setAnchor(new Rectangle2D.Double(40, 120, 280, 60));
            XSLFTextParagraph gp = PptxEngine.resetAndFirstParagraph(gBox);
            gp.addNewTextRun().setText("Team: {{te");
            gp.addNewTextRun().setText("am}}");

            // 3. Table cell split across runs
            XSLFTable table = slide.createTable(1, 1);
            table.setAnchor(new Rectangle2D.Double(40, 220, 300, 40));
            XSLFTextParagraph tp = PptxEngine.resetAndFirstParagraph(table.getCell(0, 0));
            tp.addNewTextRun().setText("Quarter {{q");
            tp.addNewTextRun().setText("tr}}");

            // 4. Speaker notes split across runs
            XSLFNotes notes = ppt.getNotesSlide(slide);
            XSLFTextBox notesBox = notes.createTextBox();
            XSLFTextParagraph np = PptxEngine.resetAndFirstParagraph(notesBox);
            np.addNewTextRun().setText("Note for {{pre");
            np.addNewTextRun().setText("senter}}");

            try (OutputStream out = Files.newOutputStream(deckPath)) {
                ppt.write(out);
            }
        }

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            String replacements = """
                    {
                      "{{presenter}}": "Ken",
                      "{{team}}": "Platform",
                      "{{qtr}}": "Q4"
                    }
                    """;
            JsonObject res = OfficeTestSupport.parse(
                    office.pptx().replaceText("decks/split.pptx", replacements, "decks/split_out.pptx"));
            assertTrue(res.get("ok").getAsBoolean());
            assertEquals(4, res.get("replacementCount").getAsInt());

            try (InputStream in = Files.newInputStream(tempDir.resolve("decks/split_out.pptx"));
                    XMLSlideShow reloaded = new XMLSlideShow(in)) {
                String extracted = new PptxEngine(office).extractPlainText(
                        tempDir.resolve("decks/split_out.pptx"), 10_000);
                assertTrue(extracted.contains("Hello Ken!"));
                assertTrue(extracted.contains("Team: Platform"));
                assertTrue(extracted.contains("Quarter Q4"));
                assertTrue(extracted.contains("Note for Ken"));

                XSLFTextBox firstBox = (XSLFTextBox) reloaded.getSlides().get(0).getShapes().get(0);
                assertTrue(firstBox.getTextParagraphs().get(0).getTextRuns().get(0).isBold());
            }
        } finally {
            office.close();
        }
    }

    @Test
    void pptmHyperlinksFindDuplicateRenderSlideChartAndExtractImages() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/slide_pic.png"), 64, 32);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            PptxApi pptx = office.pptx();
            String spec = """
                    {
                      "slides": [{
                        "title": "Revenue Overview",
                        "elements": [
                          {"type": "text", "x": 60, "y": 110, "w": 400, "h": 50,
                           "runs": [{"text": "Open Portal", "url": "https://example.com"}]},
                          {"type": "image", "path": "assets/slide_pic.png", "x": 60, "y": 170, "w": 120}
                        ]
                      }]
                    }
                    """;
            assertTrue(OfficeTestSupport.parse(pptx.create("decks/macro_deck.pptm", spec)).get("ok").getAsBoolean());
            JsonObject inspected = OfficeTestSupport.parse(office.inspect("decks/macro_deck.pptm"));
            assertEquals("pptm", inspected.get("format").getAsString());
            assertTrue(inspected.get("macroEnabled").getAsBoolean());
            assertFalse(inspected.get("hasMacros").getAsBoolean());

            // Unsafe hyperlink scheme rejected
            assertFalse(OfficeTestSupport.parse(pptx.apply("decks/macro_deck.pptm",
                    "[{\"op\":\"addText\",\"slideIndex\":1,\"runs\":[{\"text\":\"XSS\",\"url\":\"javascript:alert(1)\"}]}]",
                    null)).get("ok").getAsBoolean());

            assertEquals(1, OfficeTestSupport.parse(pptx.find("decks/macro_deck.pptm", "Revenue", null)).get("matchCount").getAsInt());

            JsonObject dup = OfficeTestSupport.parse(pptx.duplicateSlide("decks/macro_deck.pptm", 1, 2));
            assertTrue(dup.get("ok").getAsBoolean());
            assertEquals(2, dup.get("slideCount").getAsInt());

            assertTrue(OfficeTestSupport.parse(pptx.addChart("decks/macro_deck.pptm", 2,
                    "{\"type\":\"bar\",\"title\":\"Q1-Q2\",\"categories\":[\"Q1\",\"Q2\"],\"series\":[{\"name\":\"Sales\",\"values\":[10,20]}],\"x\":80,\"y\":120,\"w\":400,\"h\":240}"))
                    .get("ok").getAsBoolean());

            // Render slide to Base64 PNG & file PNG; invalid scale fails cleanly
            assertFalse(OfficeTestSupport.parse(pptx.renderSlide("decks/macro_deck.pptm", 1, "{\"scale\":0.1}")).get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(pptx.renderSlide("decks/macro_deck.pptm", 1, "{\"scale\":5.0}")).get("ok").getAsBoolean());

            JsonObject rendered = OfficeTestSupport.parse(pptx.renderSlide("decks/macro_deck.pptm", 1, "{\"scale\":0.5}"));
            assertTrue(rendered.get("ok").getAsBoolean());
            assertTrue(rendered.get("dataUrl").getAsString().startsWith("data:image/png;base64,"));
            byte[] decoded = Base64.getDecoder().decode(rendered.get("base64").getAsString());
            assertEquals((byte) 0x89, decoded[0]);
            assertEquals((byte) 0x50, decoded[1]);

            assertTrue(OfficeTestSupport.parse(pptx.renderSlideToFile("decks/macro_deck.pptm", 1, "decks/slide1.png", "{\"scale\":0.5}"))
                    .get("ok").getAsBoolean());
            assertTrue(Files.size(tempDir.resolve("decks/slide1.png")) > 100);

            JsonObject imgs = OfficeTestSupport.parse(pptx.extractImages("decks/macro_deck.pptm", "decks/out_imgs", null));
            assertTrue(imgs.get("ok").getAsBoolean());
            assertTrue(imgs.get("imageCount").getAsInt() >= 1);
        } finally {
            office.close();
        }
    }
}
