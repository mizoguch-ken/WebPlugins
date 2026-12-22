package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GCodePluginTest {

    @Test
    void jsApiFacadeEncapsulationAndPopupIsolation() throws Exception {
        NcSim root = new NcSim();
        try {
            assertEquals("ncsim", root.functionName());
            assertEquals(WebViewerPlugin.PopupPolicy.ISOLATED, root.popupPolicy());

            Object api = root.jsApi();
            assertInstanceOf(NcSim.JsApi.class, api);

            Set<String> declared = new HashSet<>();
            for (Method m : api.getClass().getMethods()) {
                if (m.getDeclaringClass() != Object.class) {
                    declared.add(m.getName());
                }
            }
            assertFalse(declared.contains("initialize"));
            assertFalse(declared.contains("state"));
            assertFalse(declared.contains("createPopupInstance"));
            assertTrue(declared.contains("load"));
            assertTrue(declared.contains("sendCommand"));
            assertTrue(declared.contains("show"));
            assertTrue(declared.contains("create"));

            WebViewerPlugin popup = root.createPopupInstance();
            assertNotNull(popup);
            assertNotSame(root, popup);
            popup.close();
        } finally {
            root.close();
        }
    }

    @Test
    void multiInstanceLifecycle(@TempDir Path webDir) {
        NcSim root = new NcSim();
        root.initialize(new MockHost(webDir));
        try {
            NcSim.JsApi api = (NcSim.JsApi) root.jsApi();
            NcSim.InstanceJsApi m1 = api.create("mill-1");
            NcSim.InstanceJsApi m2 = api.create();
            assertNotNull(m1);
            assertNotNull(m2);
            assertEquals("mill-1", m1.id());
            assertTrue(m2.id().startsWith("ncsim-"));
            assertTrue(api.has("mill-1"));

            m1.useTemplate("grbl-mill");
            m2.useTemplate("marlin-fdm");
            assertEquals("grbl-mill", JsonParser.parseString(m1.status()).getAsJsonObject().get("templateId").getAsString());
            assertEquals("marlin-fdm", JsonParser.parseString(m2.status()).getAsJsonObject().get("templateId").getAsString());

            JsonArray ids = JsonParser.parseString(api.list()).getAsJsonArray();
            assertEquals(2, ids.size());

            assertTrue(api.remove("mill-1"));
            assertFalse(api.has("mill-1"));
            api.closeAll();
            assertEquals("[]", api.list());
        } finally {
            root.close();
        }
    }

    @Test
    void sandboxFileLoadExportAndCallbackValidation(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            Path ncFile = webDir.resolve("jobs/part.gcode");
            Files.createDirectories(ncFile.getParent());
            Files.writeString(ncFile, "G21 G90\nG0 X0 Y0\nG1 X25 Y15 F500\nM30\n");

            assertTrue(plugin.loadFile("jobs/part.gcode"));
            JsonObject info = JsonParser.parseString(plugin.getProgramInfo()).getAsJsonObject();
            assertTrue(info.get("loaded").getAsBoolean());

            assertTrue(plugin.exportTraceJson("out/trace.json"));
            assertTrue(Files.isRegularFile(webDir.resolve("out/trace.json")));
            assertTrue(plugin.exportCsv("out/segments.csv"));
            assertTrue(Files.isRegularFile(webDir.resolve("out/segments.csv")));

            // Path traversal rejection
            assertFalse(plugin.loadFile("../outside.gcode"));
            assertNotNull(plugin.lastError());
            assertFalse(plugin.exportCsv("../outside.csv"));

            // Invalid callback name rejection does not throw
            plugin.setNotifyState("alert('xss')");
            plugin.setNotifyResponse("app.onResponse");

            // Headless viewer safety
            assertFalse(plugin.isShowing());
        } finally {
            plugin.close();
        }
    }

    @Test
    void programTextSamplesAndAutoStockForAllTemplates(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertEquals("", plugin.getProgramText());
            assertTrue(plugin.load("G21 G90\nG0 X10 Y10\nM30"));
            assertTrue(plugin.getProgramText().contains("G0 X10 Y10"));
            plugin.clear();
            assertEquals("", plugin.getProgramText());

            GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
            try {
                long prevRev = engine.programRevision();
                for (GCodeTemplate tpl : engine.listTemplates()) {
                    assertTrue(engine.useTemplate(tpl.id()));
                    String sample = GCodeEngine.sampleProgramFor(tpl);
                    assertNotNull(sample);
                    assertFalse(sample.isBlank());
                    engine.load(sample);
                    assertTrue(engine.programRevision() > prevRev);
                    prevRev = engine.programRevision();

                    JsonObject summary = engine.analyze();
                    assertEquals(0, summary.get("errorCount").getAsInt(),
                            "Sample program for " + tpl.id() + " should have 0 errors");
                    assertTrue(summary.get("segmentCount").getAsInt() > 0,
                            "Sample program for " + tpl.id() + " should generate segments");

                    if (tpl.machineType() != GCodeTemplate.MachineType.PRINTER_3D) {
                        engine.setStock(engine.buildAutoStockConfig());
                        JsonObject cut = engine.simulateCuttingJson();
                        assertTrue(cut.get("configured").getAsBoolean());
                        assertTrue(cut.get("removedVolumeMm3").getAsDouble() > 0.0d,
                                "Auto-stock cutting should remove material for " + tpl.id());
                    }
                }
            } finally {
                engine.close();
            }
        } finally {
            plugin.close();
        }
    }

    private record MockHost(Path webRoot) implements WebViewerPlugin {
        @Override public void initialize(WebViewerPlugin webViewer) {}
        @Override public String functionName() { return "ncsim"; }
        @Override public void state(Worker.State state) {}
        @Override public void close() {}
        @Override public Stage stage() { return null; }
        @Override public List<Image> icons() { return List.of(); }
        @Override public WebEngine webEngine() { return null; }
        @Override public Path webPath() { return webRoot; }
        @Override public void writeStackTrace(String name, Throwable throwable) {}
        @Override public void write(String name, String msg, boolean err) {}
    }
}
