package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfficeToolsTest {

    @TempDir
    Path tempDir;

    @Test
    void schemaMatchesOpenAiFunctionCallingFormat() {
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            JsonArray tools = JsonParser.parseString(office.tools().schema()).getAsJsonArray();
            assertEquals(41, tools.size());

            Set<String> names = new HashSet<>();
            for (int i = 0; i < tools.size(); i++) {
                JsonObject wrapper = tools.get(i).getAsJsonObject();
                assertEquals("function", wrapper.get("type").getAsString());
                JsonObject fn = wrapper.getAsJsonObject("function");
                String name = fn.get("name").getAsString();
                assertTrue(name.startsWith("office_"));
                assertFalse(fn.get("description").getAsString().isBlank());
                JsonObject params = fn.getAsJsonObject("parameters");
                assertEquals("object", params.get("type").getAsString());
                assertNotNull(params.getAsJsonObject("properties"));
                names.add(name);
            }
            assertEquals(41, names.size());
            assertTrue(names.contains("office_inspect"));
            assertTrue(names.contains("office_extract_images"));
            assertTrue(names.contains("office_encrypt"));
            assertTrue(names.contains("office_decrypt"));
            assertTrue(names.contains("office_macro_status"));
            assertTrue(names.contains("office_macro_list"));
            assertTrue(names.contains("office_macro_read"));
            assertTrue(names.contains("office_macro_strip"));
            assertTrue(names.contains("office_macro_run"));
            assertTrue(names.contains("office_export_pdf"));
            assertTrue(names.contains("office_convert"));
            assertTrue(names.contains("office_excel_create"));
            assertTrue(names.contains("office_excel_find"));
            assertTrue(names.contains("office_excel_chart"));
            assertTrue(names.contains("office_word_create"));
            assertTrue(names.contains("office_word_merge"));
            assertTrue(names.contains("office_pptx_create"));
            assertTrue(names.contains("office_pptx_render_slide"));
            assertTrue(names.contains("office_template_render"));
        } finally {
            office.close();
        }
    }

    @Test
    void executeRunBatchAndTopLevelInspectExtract() {
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            ToolsApi tools = office.tools();

            String batch = """
                    {
                      "stopOnError": true,
                      "steps": [
                        {
                          "id": "make_xlsx",
                          "tool": "office_excel_create",
                          "args": {
                            "path": "pipe/data.xlsx",
                            "spec": {"sheets": [{"name": "Items", "headers": ["Name", "Qty"], "rows": [["Bolt", 10]]}]}
                          }
                        },
                        {
                          "id": "append_xlsx",
                          "tool": "office_excel_append_rows",
                          "args": {
                            "path": "pipe/data.xlsx",
                            "sheet": "Items",
                            "rows": [{"Name": "Nut", "Qty": 25}]
                          }
                        },
                        {
                          "id": "export_csv",
                          "tool": "office_excel_to_csv",
                          "args": {"path": "pipe/data.xlsx", "sheet": "Items", "csvPath": "pipe/data.csv"}
                        },
                        {
                          "id": "make_doc",
                          "tool": "office_word_create",
                          "args": {
                            "path": "pipe/summary.docx",
                            "spec": {"blocks": [{"type": "heading", "level": 1, "text": "Summary Report"}]}
                          }
                        },
                        {
                          "id": "make_deck",
                          "tool": "office_pptx_create",
                          "args": {
                            "path": "pipe/slides.pptx",
                            "spec": {"slides": [{"title": "Overview", "bullets": ["Point 1"]}]}
                          }
                        }
                      ]
                    }
                    """;
            JsonObject batchRes = OfficeTestSupport.parse(tools.runBatch(batch));
            assertTrue(batchRes.get("ok").getAsBoolean());
            assertEquals(5, batchRes.get("totalSteps").getAsInt());
            assertEquals(5, batchRes.get("completedSteps").getAsInt());

            // Top-level inspect & extractText across all 3 formats
            JsonObject xlInspect = OfficeTestSupport.parse(office.inspect("pipe/data.xlsx"));
            assertEquals("xlsx", xlInspect.get("format").getAsString());
            JsonObject xlText = OfficeTestSupport.parse(office.extractText("pipe/data.xlsx"));
            assertTrue(xlText.get("text").getAsString().contains("Nut"));

            JsonObject docInspect = OfficeTestSupport.parse(office.inspect("pipe/summary.docx"));
            assertEquals("docx", docInspect.get("format").getAsString());
            JsonObject docText = OfficeTestSupport.parse(office.extractText("pipe/summary.docx"));
            assertTrue(docText.get("text").getAsString().contains("Summary Report"));

            JsonObject pptInspect = OfficeTestSupport.parse(office.inspect("pipe/slides.pptx"));
            assertEquals("pptx", pptInspect.get("format").getAsString());
            JsonObject pptText = OfficeTestSupport.parse(office.extractText("pipe/slides.pptx"));
            assertTrue(pptText.get("text").getAsString().contains("Point 1"));

            // Direct tool execute
            JsonObject readTool = OfficeTestSupport.parse(tools.execute(
                    "office_excel_read", "{\"path\":\"pipe/data.xlsx\",\"sheet\":\"Items\",\"headerRow\":true}"));
            assertTrue(readTool.get("ok").getAsBoolean());
            assertEquals(2, readTool.getAsJsonArray("records").size());

            // stopOnError behavior on bad batch
            String failingBatch = """
                    {
                      "stopOnError": true,
                      "steps": [
                        {"id": "s1", "tool": "office_inspect", "args": {"path": "pipe/data.xlsx"}},
                        {"id": "s2", "tool": "office_unknown_tool", "args": {}},
                        {"id": "s3", "tool": "office_inspect", "args": {"path": "pipe/summary.docx"}}
                      ]
                    }
                    """;
            JsonObject failRes = OfficeTestSupport.parse(tools.runBatch(failingBatch));
            assertFalse(failRes.get("ok").getAsBoolean());
            assertEquals(1, failRes.get("completedSteps").getAsInt());
            assertEquals(1, failRes.get("failedStepIndex").getAsInt());
            assertEquals(2, failRes.getAsJsonArray("results").size());
            assertNotNull(office.lastError());
        } finally {
            office.close();
        }
    }

    @Test
    void encryptDecryptPasswordReadsExtractImagesAndV11ToolExecution() throws Exception {
        OfficeTestSupport.writeSamplePng(tempDir.resolve("assets/tool_pic.png"), 48, 24);
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            ToolsApi tools = office.tools();

            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_create",
                    "{\"path\":\"sec/data.xlsx\",\"spec\":{\"sheets\":[{\"name\":\"S1\",\"headers\":[\"Item\",\"Score\"],\"rows\":[[\"B\",10],[\"A\",90]]}]}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(office.excel().insertImage(
                    "sec/data.xlsx", "S1", "assets/tool_pic.png", "{\"ref\":\"D2\"}")).get("ok").getAsBoolean());

            assertTrue(OfficeTestSupport.parse(tools.execute("office_word_create",
                    "{\"path\":\"sec/doc.docx\",\"spec\":{\"blocks\":[{\"type\":\"paragraph\",\"text\":\"Secret Word Body\"}]}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_word_create",
                    "{\"path\":\"sec/doc2.docx\",\"spec\":{\"blocks\":[{\"type\":\"paragraph\",\"text\":\"Second Doc Body\"}]}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_pptx_create",
                    "{\"path\":\"sec/deck.pptx\",\"spec\":{\"slides\":[{\"title\":\"Tool Slide\"}]}}"))
                    .get("ok").getAsBoolean());

            // 1. Agile password encryption & encrypted read checks (.xlsx & .docx)
            assertTrue(OfficeTestSupport.parse(tools.execute("office_encrypt",
                    "{\"path\":\"sec/data.xlsx\",\"password\":\"topSecret!\",\"outputPath\":\"sec/data_enc.xlsx\"}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_encrypt",
                    "{\"path\":\"sec/doc.docx\",\"password\":\"wordSecret!\",\"outputPath\":\"sec/doc_enc.docx\"}"))
                    .get("ok").getAsBoolean());

            // Missing or wrong password fails cleanly
            assertFalse(OfficeTestSupport.parse(office.excel().readSheet("sec/data_enc.xlsx", "S1", null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(office.excel().readSheet("sec/data_enc.xlsx", "S1", "{\"password\":\"wrong\"}"))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(office.decrypt("sec/doc_enc.docx", "wrong", "sec/fail.docx"))
                    .get("ok").getAsBoolean());

            // Correct password succeeds via read/find/extractImages/decrypt tools
            JsonObject encReadXl = OfficeTestSupport.parse(tools.execute("office_excel_read",
                    "{\"path\":\"sec/data_enc.xlsx\",\"sheet\":\"S1\",\"password\":\"topSecret!\",\"headerRow\":true}"));
            assertTrue(encReadXl.get("ok").getAsBoolean());
            assertEquals(2, encReadXl.getAsJsonArray("records").size());

            JsonObject encReadWd = OfficeTestSupport.parse(tools.execute("office_word_read",
                    "{\"path\":\"sec/doc_enc.docx\",\"password\":\"wordSecret!\"}"));
            assertTrue(encReadWd.get("ok").getAsBoolean());
            assertTrue(encReadWd.get("text").getAsString().contains("Secret Word Body"));

            JsonObject encImgs = OfficeTestSupport.parse(tools.execute("office_extract_images",
                    "{\"path\":\"sec/data_enc.xlsx\",\"outputDir\":\"sec/imgs\",\"options\":{\"password\":\"topSecret!\"}}"));
            assertTrue(encImgs.get("ok").getAsBoolean());
            assertEquals(1, encImgs.get("imageCount").getAsInt());

            assertTrue(OfficeTestSupport.parse(tools.execute("office_decrypt",
                    "{\"path\":\"sec/data_enc.xlsx\",\"password\":\"topSecret!\",\"outputPath\":\"sec/data_dec.xlsx\"}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(office.inspect("sec/data_dec.xlsx")).get("ok").getAsBoolean());

            // 2. Execute v1.1.0 macro/excel/word/pptx tools
            assertTrue(OfficeTestSupport.parse(tools.execute("office_macro_status", "{}")).get("ok").getAsBoolean());
            assertEquals(1, OfficeTestSupport.parse(tools.execute("office_excel_find",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"query\":\"B\"}"))
                    .get("matchCount").getAsInt());
            assertEquals(1, OfficeTestSupport.parse(tools.execute("office_excel_replace",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"replacements\":{\"B\":\"Bravo\"}}"))
                    .get("replacementCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_validation",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"range\":\"C2:C3\",\"validation\":{\"type\":\"integer\",\"operator\":\"between\",\"min\":\"1\",\"max\":\"100\"}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_conditional_format",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"range\":\"B2:B3\",\"rule\":{\"operator\":\"gt\",\"formula1\":\"50\",\"fillColor\":\"#D9E1F2\"}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_chart",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"chart\":{\"type\":\"line\",\"title\":\"Trend\",\"categoriesRange\":\"A2:A3\",\"valuesRange\":\"B2:B3\"}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_page_setup",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"setup\":{\"orientation\":\"landscape\"}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_excel_sort",
                    "{\"path\":\"sec/data.xlsx\",\"sheet\":\"S1\",\"range\":\"A1:B3\",\"options\":{\"column\":\"B\",\"order\":\"desc\"}}"))
                    .get("ok").getAsBoolean());

            assertEquals(1, OfficeTestSupport.parse(tools.execute("office_word_find",
                    "{\"path\":\"sec/doc.docx\",\"query\":\"Secret\"}"))
                    .get("matchCount").getAsInt());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_word_header_footer",
                    "{\"path\":\"sec/doc.docx\",\"header\":{\"text\":\"TopHdr\"},\"footer\":{\"text\":\"Page \",\"pageNumbers\":true}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_word_page_setup",
                    "{\"path\":\"sec/doc.docx\",\"setup\":{\"paperSize\":\"LETTER\",\"orientation\":\"landscape\"}}"))
                    .get("ok").getAsBoolean());
            assertEquals(2, OfficeTestSupport.parse(tools.execute("office_word_merge",
                    "{\"paths\":[\"sec/doc.docx\",\"sec/doc2.docx\"],\"outputPath\":\"sec/merged.docx\"}"))
                    .get("mergedDocuments").getAsInt());

            assertTrue(OfficeTestSupport.parse(tools.execute("office_pptx_chart",
                    "{\"path\":\"sec/deck.pptx\",\"slideIndex\":1,\"chart\":{\"type\":\"pie\",\"title\":\"Mix\",\"categories\":[\"A\",\"B\"],\"series\":[{\"name\":\"S\",\"values\":[30,70]}],\"x\":80,\"y\":120,\"w\":320,\"h\":220}}"))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(tools.execute("office_pptx_render_slide",
                    "{\"path\":\"sec/deck.pptx\",\"slideIndex\":1,\"options\":{\"scale\":0.5}}"))
                    .get("dataUrl").getAsString().startsWith("data:image/png;base64,"));
        } finally {
            office.close();
        }
    }
}
