package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class NcSettingsPersistenceTest {

    @Test
    void roundTripsFullSettingsSnapshot(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            // Configure custom template + rich state
            String customTpl = """
                    {
                      "id": "my-shop-mill",
                      "extends": "fanuc-mill",
                      "name": "My Shop Mill"
                    }
                    """;
            assertTrue(plugin.registerTemplate(customTpl));
            assertTrue(plugin.useTemplate("my-shop-mill"));
            assertTrue(plugin.setParameterBit(3401, 0, false));
            assertTrue(plugin.setCoordinateSystem(
                    "{\"originX\":120,\"originY\":340,\"originZ\":5,\"xAxis\":\"X-\",\"yAxis\":\"Y-\",\"zAxis\":\"Z+\",\"preset\":\"REAR_RIGHT\"}"));
            assertTrue(plugin.setSpeedMultiplier(2.5d));
            assertTrue(plugin.setOverrides("{\"feed\":120,\"rapid\":75,\"spindle\":110,\"flow\":95}"));
            assertTrue(plugin.setWorkOffset("G54", "{\"X\":10.5,\"Y\":-20.25,\"Z\":3.0}"));
            assertTrue(plugin.setWorkOffset("G55", "{\"X\":200.0}"));
            assertTrue(plugin.setTool(7, "{\"diameter\":16,\"type\":\"FLAT\",\"description\":\"16mm Rougher\"}"));
            assertTrue(plugin.setActiveTool(7));
            assertTrue(plugin.setStock("{\"shape\":\"BOX\",\"width\":200,\"depth\":120,\"height\":25,\"origin\":\"TOP_CENTER\"}"));

            String exported = plugin.exportSettings();
            JsonObject doc = JsonParser.parseString(exported).getAsJsonObject();
            assertEquals(NcSettingsManager.FORMAT_ID, doc.get("format").getAsString());
            assertEquals(NcSettingsManager.SCHEMA_VERSION, doc.get("version").getAsInt());
            assertEquals("my-shop-mill", doc.get("templateId").getAsString());
            assertTrue(doc.has("customTemplates"));
            assertTrue(doc.has("stock"));
            assertTrue(doc.has("parameters"));

            // Also test loading into a brand new plugin instance (no pre-existing custom template!)
            NcSim fresh = new NcSim();
            fresh.initialize(new MockHost(webDir));
            try {
                assertTrue(fresh.importSettings(exported));
                assertEquals("my-shop-mill",
                        JsonParser.parseString(fresh.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());

                JsonObject cs = JsonParser.parseString(fresh.getCoordinateSystem()).getAsJsonObject();
                assertEquals(120.0d, cs.get("originX").getAsDouble(), 1e-6);
                assertEquals(340.0d, cs.get("originY").getAsDouble(), 1e-6);
                assertEquals(5.0d, cs.get("originZ").getAsDouble(), 1e-6);
                assertEquals(-1, cs.get("xDirection").getAsInt());
                assertEquals(-1, cs.get("yDirection").getAsInt());
                assertEquals("REAR_RIGHT", cs.get("preset").getAsString());

                assertEquals(2.5d, fresh.getSpeedMultiplier(), 1e-6);
                assertFalse(fresh.getParameterBit(3401, 0));

                JsonObject state = JsonParser.parseString(fresh.getState()).getAsJsonObject();
                assertEquals(7, state.getAsJsonObject("modal").get("tool").getAsInt());
                assertEquals(120.0d, state.getAsJsonObject("overrides").get("feed").getAsDouble(), 1e-6);
                assertEquals(75.0d, state.getAsJsonObject("overrides").get("rapid").getAsDouble(), 1e-6);
                JsonObject reExported = JsonParser.parseString(fresh.exportSettings()).getAsJsonObject();
                assertEquals(10.5d, reExported.getAsJsonObject("workOffsets").getAsJsonObject("G54").get("X").getAsDouble(), 1e-6);
                assertEquals(200.0d, reExported.getAsJsonObject("workOffsets").getAsJsonObject("G55").get("X").getAsDouble(), 1e-6);
                assertNotNull(fresh.getTool(7));
                assertEquals(16.0d, JsonParser.parseString(fresh.getTool(7)).getAsJsonObject().get("diameter").getAsDouble(), 1e-6);
                JsonObject wp = JsonParser.parseString(fresh.getWorkpieceSummary()).getAsJsonObject();
                assertTrue(wp.get("configured").getAsBoolean());
            } finally {
                fresh.close();
            }
        } finally {
            plugin.close();
        }
    }

    @Test
    void savesLoadsAutoLoadsAndRestoresSettings(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("homag-powercontrol"));
            assertTrue(plugin.setCoordinateSystem("{\"originX\":50,\"originY\":400,\"yAxis\":\"Y-\"}"));
            assertTrue(plugin.setSpeedMultiplier(4.0d));

            // Named file save + sandbox check
            assertTrue(plugin.saveSettingsFile("cfg/shop-setup.json"));
            assertTrue(Files.exists(webDir.resolve("cfg/shop-setup.json")));
            assertFalse(plugin.saveSettingsFile("../escape.json"));
            assertFalse(plugin.loadSettingsFile("../escape.json"));

            // Default settings file auto-load on new instance initialize()
            assertTrue(plugin.saveDefaultSettings());
            assertTrue(Files.exists(webDir.resolve(NcSettingsManager.DEFAULT_SETTINGS_FILENAME)));

            // Restore factory defaults, then undo with restorePreviousSettings()
            assertTrue(plugin.restoreDefaultSettings());
            assertEquals("iso-mill",
                    JsonParser.parseString(plugin.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());
            assertEquals(1.0d, plugin.getSpeedMultiplier(), 1e-6);
            assertEquals(0.0d,
                    JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject().get("originX").getAsDouble(), 1e-6);

            assertTrue(plugin.restorePreviousSettings());
            assertEquals("homag-powercontrol",
                    JsonParser.parseString(plugin.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());
            assertEquals(4.0d, plugin.getSpeedMultiplier(), 1e-6);
            assertEquals(-1,
                    JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject().get("yDirection").getAsInt());

            // Change state and restoreSavedSettings()
            assertTrue(plugin.useTemplate("grbl-mill"));
            assertTrue(plugin.restoreSavedSettings());
            assertEquals("homag-powercontrol",
                    JsonParser.parseString(plugin.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());
            assertEquals(4.0d, plugin.getSpeedMultiplier(), 1e-6);
        } finally {
            plugin.close();
        }

        // Verify auto-load on a fresh instance pointing at the same webDir
        NcSim restarted = new NcSim();
        restarted.initialize(new MockHost(webDir));
        try {
            assertEquals("homag-powercontrol",
                    JsonParser.parseString(restarted.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());
            assertEquals(4.0d, restarted.getSpeedMultiplier(), 1e-6);
            assertEquals(50.0d,
                    JsonParser.parseString(restarted.getCoordinateSystem()).getAsJsonObject().get("originX").getAsDouble(), 1e-6);
        } finally {
            restarted.close();
        }
    }

    @Test
    void rejectsInvalidSettingsWithoutCorruptingLiveState(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));
            assertTrue(plugin.setSpeedMultiplier(3.0d));

            assertFalse(plugin.importSettings("{not valid json"));
            assertFalse(plugin.importSettings("{\"format\":\"other-tool\",\"version\":1}"));
            assertFalse(plugin.importSettings("{\"format\":\"ncsim-settings\",\"version\":999}"));
            assertFalse(plugin.importSettings("{\"format\":\"ncsim-settings\",\"version\":1,\"templateId\":\"non-existent-id\"}"));
            assertFalse(plugin.importSettings("{\"format\":\"ncsim-settings\",\"version\":1,\"coordinateSystem\":{\"xDirection\":0}}"));
            assertFalse(plugin.importSettings("{\"format\":\"ncsim-settings\",\"version\":1,\"speedMultiplier\":-5}"));

            // Live state untouched
            assertEquals("fanuc-mill",
                    JsonParser.parseString(plugin.getCurrentTemplate()).getAsJsonObject().get("id").getAsString());
            assertEquals(3.0d, plugin.getSpeedMultiplier(), 1e-6);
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
