package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolSpec;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolType;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GCodeToolTest {

    @Test
    void toolPresetsCatalogAndJsonSerialization() {
        List<ToolPresets.ToolPreset> presets = ToolPresets.listAll();
        assertTrue(presets.size() >= 19, "Expected at least 19 built-in tool presets");

        assertTrue(ToolPresets.get("flat-6mm").isPresent());
        assertTrue(ToolPresets.get("BULLNOSE-10MM-R1.5").isPresent());
        assertTrue(ToolPresets.get("chamfer-90deg-10mm").isPresent());
        assertTrue(ToolPresets.get("nonexistent-tool").isEmpty());

        JsonArray arr = ToolPresets.toJsonArray();
        assertEquals(presets.size(), arr.size());
        JsonObject first = arr.get(0).getAsJsonObject();
        assertTrue(first.has("id"));
        assertTrue(first.has("category"));
        assertTrue(first.has("cornerRadius"));
        assertTrue(first.has("flutes"));
        assertTrue(first.has("color"));
    }

    @Test
    void toolSpecRoundTripAndValidation() {
        // Backward-compatible 3-arg and 6-arg constructors
        ToolSpec t3 = new ToolSpec(-5.0d, 6.0d, "Legacy 3-arg");
        assertEquals(ToolType.FLAT, t3.type());
        assertEquals(0.0d, t3.cornerRadius(), 1e-6);
        assertEquals(6.0d, t3.shankDiameter(), 1e-6);

        ToolSpec t6 = new ToolSpec(-1.0d, 8.0d, "Legacy 6-arg", ToolType.DRILL, 118.0d, 40.0d);
        assertEquals(ToolType.DRILL, t6.type());
        assertEquals(118.0d, t6.tipAngleDeg(), 1e-6);
        assertEquals(40.0d, t6.fluteLength(), 1e-6);

        // Full spec JSON round-trip
        ToolSpec full = new ToolSpec(1.5d, 10.0d, "Bullnose R1.5",
                ToolType.BULLNOSE, 180.0d, 25.0d, 1.5d, 4, 10.0d, 72.0d, "#14B8A6");
        JsonObject json = full.toJsonObject();
        ToolSpec restored = ToolSpec.fromJson(json);
        assertEquals(full, restored);

        // Invalid specs
        assertThrows(IllegalArgumentException.class, () -> new ToolSpec(
                0.0d, 6.0d, "Bad corner", ToolType.BULLNOSE, 180.0d, 18.0d, 4.0d, 4, 6.0d, 50.0d, "#112233"));
        assertThrows(IllegalArgumentException.class, () -> new ToolSpec(
                0.0d, 6.0d, "Bad color", ToolType.FLAT, 180.0d, 18.0d, 0.0d, 2, 6.0d, 50.0d, "red"));
        assertThrows(IllegalArgumentException.class, () -> new ToolSpec(
                0.0d, 6.0d, "Bad flutes", ToolType.FLAT, 180.0d, 18.0d, 0.0d, -1, 6.0d, 50.0d, ""));
    }

    @Test
    void engineToolCrudPresetsAndImportExport() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), new GCodeEngine.EngineListener() {});
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            assertNotNull(engine.getTool(1));

            assertTrue(engine.applyToolPreset(10, "bullnose-10mm-r1.5"));
            assertEquals(ToolType.BULLNOSE, engine.getTool(10).type());
            assertFalse(engine.applyToolPreset(11, "does-not-exist"));

            assertTrue(engine.setActiveTool(10));
            assertEquals(10, engine.getActiveTool());

            String exported = engine.exportToolTableJson();
            JsonObject exportedObj = JsonParser.parseString(exported).getAsJsonObject();
            assertEquals(10, exportedObj.get("activeTool").getAsInt());

            assertTrue(engine.removeTool(10));
            assertNull(engine.getTool(10));
            assertNotEquals(10, engine.getActiveTool());

            int importedReplace = engine.importToolTableJson(exported, true);
            assertTrue(importedReplace >= 1);
            assertNotNull(engine.getTool(10));
            assertEquals(10, engine.getActiveTool());

            // Merge object-map format
            int importedMerge = engine.importToolTableJson("""
                    {
                      "T20": { "diameter": 4.0, "type": "BALL", "description": "Merged Ball", "color": "#10B981" }
                    }
                    """, false);
            assertEquals(1, importedMerge);
            assertNotNull(engine.getTool(10));
            assertEquals(ToolType.BALL, engine.getTool(20).type());

            // Clear all
            engine.clearTools();
            assertEquals(0, engine.getToolTableSnapshot().size());
            assertEquals(0, engine.getActiveTool());
        } finally {
            engine.close();
        }
    }

    @Test
    void bullnoseAndChamferCuttingProfilesAndLastToolTracking() {
        ToolSpec flat = new ToolSpec(0.0d, 10.0d, "Flat 10", ToolType.FLAT, 180.0d, 25.0d,
                0.0d, 4, 10.0d, 60.0d, "#3B82F6");
        ToolSpec bullnose = new ToolSpec(0.0d, 10.0d, "Bull 10 R3", ToolType.BULLNOSE, 180.0d, 25.0d,
                3.0d, 4, 10.0d, 60.0d, "#14B8A6");
        ToolSpec chamfer = new ToolSpec(0.0d, 10.0d, "Chamfer 90", ToolType.CHAMFER, 90.0d, 15.0d,
                0.0d, 4, 10.0d, 60.0d, "#A855F7");

        ToolpathSegment plunge = new ToolpathSegment.Builder()
                .index(0)
                .lineNumber(1)
                .type(ToolpathSegment.SegmentType.LINEAR)
                .startWork(0.0d, 0.0d, 2.0d, 0.0d, 0.0d)
                .endWork(0.0d, 0.0d, -5.0d, 0.0d, 0.0d)
                .startMachine(0.0d, 0.0d, 2.0d)
                .endMachine(0.0d, 0.0d, -5.0d)
                .toolNumber(1)
                .feedMmPerMin(200.0d)
                .spindleRpm(10000.0d)
                .spindleOn(true)
                .lengthMm(7.0d)
                .durationSec(1.0d)
                .startTimeSec(0.0d)
                .endTimeSec(1.0d)
                .build();

        WorkpieceModel wpFlat = WorkpieceModel.createBox(-10, 10, -10, 10, -10, 0, 80, 80);
        wpFlat.applySegment(plunge, flat, true, true, List.of(), 0.0d, 1.0d);

        WorkpieceModel wpBull = WorkpieceModel.createBox(-10, 10, -10, 10, -10, 0, 80, 80);
        ToolpathSegment plungeT2 = new ToolpathSegment.Builder()
                .index(0)
                .lineNumber(1)
                .type(ToolpathSegment.SegmentType.LINEAR)
                .startWork(0.0d, 0.0d, 2.0d, 0.0d, 0.0d)
                .endWork(0.0d, 0.0d, -5.0d, 0.0d, 0.0d)
                .startMachine(0.0d, 0.0d, 2.0d)
                .endMachine(0.0d, 0.0d, -5.0d)
                .toolNumber(2)
                .feedMmPerMin(200.0d)
                .spindleRpm(10000.0d)
                .spindleOn(true)
                .lengthMm(7.0d)
                .durationSec(1.0d)
                .startTimeSec(0.0d)
                .endTimeSec(1.0d)
                .build();
        wpBull.applySegment(plungeT2, bullnose, true, true, List.of(), 0.0d, 1.0d);

        WorkpieceModel wpChamfer = WorkpieceModel.createBox(-10, 10, -10, 10, -10, 0, 80, 80);
        wpChamfer.applySegment(plunge, chamfer, true, true, List.of(), 0.0d, 1.0d);

        assertTrue(wpFlat.removedVolumeMm3() > wpBull.removedVolumeMm3(),
                "Bullnose corner radius should remove less volume than flat endmill");
        assertTrue(wpBull.removedVolumeMm3() > wpChamfer.removedVolumeMm3(),
                "90deg chamfer should remove less volume than bullnose endmill");
        assertTrue(wpChamfer.removedVolumeMm3() > 0.0d);

        int centerIdx = (wpBull.ny() / 2) * wpBull.nx() + (wpBull.nx() / 2);
        assertEquals(2, wpBull.lastToolAt(centerIdx));
    }

    @Test
    void pluginSaveAndLoadToolTableFileInSandbox(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.applyToolPreset(5, "chamfer-90deg-10mm"));
            assertTrue(plugin.setActiveTool(5));
            assertTrue(plugin.saveToolTableFile("tools/my-tools.json"));
            assertTrue(Files.isRegularFile(webDir.resolve("tools/my-tools.json")));

            assertTrue(plugin.clearTools());
            assertEquals("null", plugin.getTool(5));

            assertTrue(plugin.loadToolTableFile("tools/my-tools.json", true));
            JsonObject t5 = JsonParser.parseString(plugin.getTool(5)).getAsJsonObject();
            assertEquals("CHAMFER", t5.get("type").getAsString());

            // Sandbox traversal rejection
            assertFalse(plugin.saveToolTableFile("../escape.json"));
            assertFalse(plugin.loadToolTableFile("../escape.json", true));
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
