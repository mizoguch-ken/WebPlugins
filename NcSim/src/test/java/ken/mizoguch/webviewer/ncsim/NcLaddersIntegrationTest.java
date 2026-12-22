package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class NcLaddersIntegrationTest {

    @Test
    void bridgesDirectReadWriteLifecycleAndHandlesUnavailableFallback(@TempDir Path webDir) {
        // When ladders plugin is absent, all calls degrade safely
        NcSim detached = new NcSim();
        detached.initialize(new MockHost(webDir, null));
        try {
            NcSim.JsApi api = (NcSim.JsApi) detached.jsApi();
            assertFalse(api.isLaddersAvailable());
            assertFalse(api.isLaddersRunning());
            assertFalse(api.syncLaddersNow());
            assertFalse(api.writeLaddersValue("NC_START", 1.0d));
            assertNull(api.readLaddersValue("NC_START"));
            assertFalse(api.showLadders());
            assertFalse(api.startLadders());
            assertFalse(api.stopLadders());
            assertEquals("[]", api.getLaddersAddresses());
            assertEquals("{}", api.getLaddersSnapshot(null));
        } finally {
            detached.close();
        }

        // When ladders plugin is present via findPlugin("ladders")
        FakeLaddersPlugin ladders = new FakeLaddersPlugin();
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir, ladders));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.isLaddersAvailable());
            assertFalse(api.isLaddersRunning());
            assertTrue(api.showLadders());
            assertTrue(ladders.showing);
            assertTrue(api.startLadders());
            assertTrue(api.isLaddersRunning());

            assertTrue(api.writeLaddersValue("D10", 42.5d));
            assertEquals(42.5d, api.readLaddersValue("D10"), 1e-6);
            assertFalse(api.writeLaddersValue(".local", 1.0d));
            assertNull(api.readLaddersValue(".local"));

            JsonArray addrs = JsonParser.parseString(api.getLaddersAddresses()).getAsJsonArray();
            assertEquals(1, addrs.size());
            JsonObject snap = JsonParser.parseString(api.getLaddersSnapshot(null)).getAsJsonObject();
            assertTrue(snap.get("running").getAsBoolean());

            assertTrue(api.stopLadders());
            assertFalse(api.isLaddersRunning());
        } finally {
            plugin.close();
        }
    }

    @Test
    void syncsDefaultPresetOutputsAndRisingEdgeInputsWithMacroBranching(@TempDir Path webDir) {
        FakeLaddersPlugin ladders = new FakeLaddersPlugin();
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir, ladders));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.useTemplate("fanuc-mill"));
            assertTrue(api.load("""
                    G21 G90 G0 X0 Y0 Z10
                    T2 M6
                    M3 S8000 M8
                    IF [#1000 EQ 1] GOTO 100
                    G1 X10 Y20 Z-3 F500
                    GOTO 200
                    N100 G1 X50 Y20 Z-3 F500
                    N200 #1100 = 777
                    M30
                    """));

            assertTrue(api.applyDefaultLaddersMappings());
            assertTrue(api.addLaddersMapping("IN", "STEP", "NC_STEP"));
            assertTrue(api.addLaddersMapping("IN", "FEED_OVERRIDE", "NC_FOVR"));
            assertTrue(api.addLaddersMapping("IN", "DRY_RUN_FEED", "NC_DRYF"));
            assertTrue(api.addLaddersMapping("IN", "BLOCK_SKIP_2", "NC_BS2"));
            assertTrue(api.syncLaddersNow());

            // Drive macro input variable #1000 = 1, optional switches, and overrides from ladders
            ladders.set("NC_UI0", 1.0d);
            ladders.set("NC_OPT_STOP", 1.0d);
            ladders.set("NC_BLK_SKIP", 1.0d);
            ladders.set("NC_BS2", 1.0d);
            ladders.set("NC_SBK", 1.0d);
            ladders.set("NC_DRY_RUN", 1.0d);
            ladders.set("NC_MLK", 1.0d);
            ladders.set("NC_MST_LOCK", 0.0d);
            ladders.set("NC_FOVR", 125.0d);
            ladders.set("NC_DRYF", 2200.0d);
            assertTrue(api.syncLaddersNow());

            JsonObject sw = JsonParser.parseString(api.getOptionalSwitches()).getAsJsonObject();
            assertTrue(sw.get("optionalStop").getAsBoolean());
            assertTrue(sw.get("blockSkip").getAsBoolean());
            assertTrue(sw.get("singleBlock").getAsBoolean());
            assertTrue(sw.get("dryRun").getAsBoolean());
            assertEquals(2200.0d, sw.get("dryRunFeedMmPerMin").getAsDouble(), 1e-6);
            assertTrue(sw.get("machineLock").getAsBoolean());
            assertFalse(sw.get("mstLock").getAsBoolean());
            assertEquals(125.0d, JsonParser.parseString(api.getOverrides()).getAsJsonObject()
                    .get("feed").getAsDouble(), 1e-6);

            // Step through program via rising-edge STEP command (keep MST unlocked so T2/M3/M8 execute)
            ladders.set("NC_UI0", 1.0d);
            for (int i = 0; i < 8; i++) {
                ladders.set("NC_STEP", 0.0d);
                assertTrue(api.syncLaddersNow());
                ladders.set("NC_STEP", 1.0d);
                assertTrue(api.syncLaddersNow());
            }

            // Outputs pushed back to ladders reflect macro branch N100 (X=50), #1100=777, T2, spindle/coolant/END
            assertEquals(50.0d, ladders.get("NC_WX"), 1e-6);
            assertEquals(20.0d, ladders.get("NC_WY"), 1e-6);
            assertEquals(-3.0d, ladders.get("NC_WZ"), 1e-6);
            assertEquals(777.0d, ladders.get("NC_UO0"), 1e-6);
            assertEquals(2.0d, ladders.get("NC_TOOL"), 1e-6);
            assertEquals(1.0d, ladders.get("NC_SPINDLE"), 1e-6);
            assertEquals(1.0d, ladders.get("NC_COOLANT"), 1e-6);
            assertEquals(1.0d, ladders.get("NC_END"), 1e-6);

            // Verify rising-edge RESET keeps current position while clearing END status
            ladders.set("NC_RESET", 1.0d);
            assertTrue(api.syncLaddersNow());
            assertEquals(50.0d, ladders.get("NC_WX"), 1e-6);
            assertEquals(20.0d, ladders.get("NC_WY"), 1e-6);
            assertEquals(-3.0d, ladders.get("NC_WZ"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_END"), 1e-6);

            // Rising-edge CLEAR_POS explicitly resets position back to home (0, 0, 0)
            ladders.set("NC_CLEAR_POS", 1.0d);
            assertTrue(api.syncLaddersNow());
            assertEquals(0.0d, ladders.get("NC_WX"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_WY"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_WZ"), 1e-6);

            // Invalid mapping rejected
            assertFalse(api.addLaddersMapping("BAD", "RUN", "NC_RUN"));
            assertFalse(api.addLaddersMapping("IN", "NO_SUCH_SIGNAL", "NC_X"));
            assertFalse(api.addLaddersMapping("IN", "OPT_STOP", ".local"));
            assertFalse(api.setLaddersPollInterval(1));
        } finally {
            plugin.close();
        }
    }

    @Test
    void persistsAndRestoresLaddersLinkSettings(@TempDir Path webDir) {
        FakeLaddersPlugin ladders = new FakeLaddersPlugin();
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir, ladders));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.setLaddersPollInterval(120));
            assertTrue(api.addLaddersMapping("LADDERS_TO_NC", "CYCLE_START", "M100"));
            assertTrue(api.addLaddersMapping("NC_TO_LADDERS", "RUN", "M200"));
            assertTrue(api.setLaddersLinkEnabled(false));

            String saved = api.exportSettings();
            JsonObject savedObj = JsonParser.parseString(saved).getAsJsonObject();
            assertTrue(savedObj.has("laddersLink"));
            assertEquals(120, savedObj.getAsJsonObject("laddersLink").get("pollIntervalMs").getAsInt());

            assertTrue(api.restoreDefaultSettings());
            JsonObject afterReset = JsonParser.parseString(api.getLaddersLinkConfig()).getAsJsonObject();
            assertEquals(NcLaddersLink.DEFAULT_POLL_INTERVAL_MS, afterReset.get("pollIntervalMs").getAsInt());
            assertEquals(0, afterReset.getAsJsonArray("mappings").size());

            assertTrue(api.importSettings(saved));
            JsonObject restored = JsonParser.parseString(api.getLaddersLinkConfig()).getAsJsonObject();
            assertEquals(120, restored.get("pollIntervalMs").getAsInt());
            assertEquals(2, restored.getAsJsonArray("mappings").size());

            // Enable and verify status JSON
            assertTrue(api.setLaddersLinkEnabled(true));
            JsonObject status = JsonParser.parseString(api.getLaddersLinkStatus()).getAsJsonObject();
            assertTrue(status.get("available").getAsBoolean());
            assertTrue(status.get("enabled").getAsBoolean());
            assertTrue(api.setLaddersLinkEnabled(false));
        } finally {
            plugin.close();
        }
    }

    @Test
    void retainsPositionUntilClearedAndAutoRegistersPlcToNcIoOnSync(@TempDir Path webDir) {
        FakeLaddersPlugin ladders = new FakeLaddersPlugin();
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir, ladders));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.useTemplate("iso-mill"));
            assertTrue(api.load("G21 G90 G0 X12 Y34 Z-5\nM30"));
            api.step(2);

            JsonObject moved = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("workPosition");
            assertEquals(12.0d, moved.get("x").getAsDouble(), 1e-6);
            assertEquals(34.0d, moved.get("y").getAsDouble(), 1e-6);
            assertEquals(-5.0d, moved.get("z").getAsDouble(), 1e-6);

            // reset, stop, softReset, load, and clear retain current position
            api.reset();
            JsonObject afterReset = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("workPosition");
            assertEquals(12.0d, afterReset.get("x").getAsDouble(), 1e-6);
            assertEquals(34.0d, afterReset.get("y").getAsDouble(), 1e-6);
            assertEquals(-5.0d, afterReset.get("z").getAsDouble(), 1e-6);

            api.stop();
            api.softReset();
            assertTrue(api.load("G21 G90 G0 X12 Y34 Z-5\nM30"));
            api.clear();
            JsonObject afterClearProg = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("workPosition");
            assertEquals(12.0d, afterClearProg.get("x").getAsDouble(), 1e-6);
            assertEquals(34.0d, afterClearProg.get("y").getAsDouble(), 1e-6);
            assertEquals(-5.0d, afterClearProg.get("z").getAsDouble(), 1e-6);

            // Explicit clearPosition resets coordinates back to home (0, 0, 0)
            api.clearPosition();
            JsonObject afterClearPos = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("workPosition");
            assertEquals(0.0d, afterClearPos.get("x").getAsDouble(), 1e-6);
            assertEquals(0.0d, afterClearPos.get("y").getAsDouble(), 1e-6);
            assertEquals(0.0d, afterClearPos.get("z").getAsDouble(), 1e-6);

            // Pre-populate one PLC->NC address and verify sync registers ALL missing PLC->NC + NC->PLC addresses
            ladders.set("NC_UI0", 77.0d);
            assertTrue(api.applyDefaultLaddersMappings());
            assertTrue(api.syncLaddersNow());

            for (NcLaddersLink.SignalMapping m : NcLaddersLink.defaultMappings()) {
                assertTrue(ladders.io.containsKey(m.address()),
                        "Expected ladders IO address to be registered on sync: " + m.address());
            }
            // Existing PLC->NC value must NOT be overwritten during registration
            assertEquals(77.0d, ladders.get("NC_UI0"), 1e-6);
            // Missing command addresses initialize to 0 without misfiring
            assertEquals(0.0d, ladders.get("NC_START"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_CLEAR_POS"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_CLEAR_VARS"), 1e-6);
            assertEquals(0.0d, ladders.get("NC_CLEAR_STATE"), 1e-6);
        } finally {
            plugin.close();
        }
    }

    @Test
    void retainsVariablesOffsetsToolsAndCountersLikeRealCncUntilCleared(@TempDir Path webDir) {
        FakeLaddersPlugin ladders = new FakeLaddersPlugin();
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir, ladders));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.useTemplate("fanuc-mill"));
            assertTrue(api.setOverrides("{\"feed\":125,\"rapid\":75,\"spindle\":110}"));

            String prog = """
                    O1000
                    G21 G90 G17 G54
                    #1 = 7.5
                    #100 = 42.0
                    #500 = #500 + 1
                    #1000 = 123.0
                    #5221 = 15.0
                    G92 X5.0
                    T2 M6
                    G0 X25.0 Y35.0 Z-4.0
                    M30
                    """;
            assertTrue(api.load(prog));
            JsonObject run1 = JsonParser.parseString(api.executeProgram("")).getAsJsonObject();
            assertEquals(0, run1.get("errorCount").getAsInt());

            // Verify run1 state
            JsonObject vars1 = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(7.5d, vars1.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);
            assertEquals(42.0d, vars1.getAsJsonObject("common").get("100").getAsDouble(), 1e-6);
            assertEquals(1.0d, vars1.getAsJsonObject("common").get("500").getAsDouble(), 1e-6);
            assertEquals(123.0d, vars1.getAsJsonObject("system").get("1000").getAsDouble(), 1e-6);
            assertEquals(2, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("modal").get("tool").getAsInt());

            // reset(), stop(), softReset(), load(), clear(), selectProgram() ALL retain persistent CNC state
            api.reset();
            api.stop();
            api.softReset();
            assertTrue(api.load("O2000\n#500 = #500 + 1\nM30"));
            api.clear();
            assertTrue(api.load("O2000\n#500 = #500 + 1\nM30"));
            assertTrue(api.selectProgram("O2000"));

            JsonObject varsAfterOps = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(7.5d, varsAfterOps.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);
            assertEquals(42.0d, varsAfterOps.getAsJsonObject("common").get("100").getAsDouble(), 1e-6);
            assertEquals(1.0d, varsAfterOps.getAsJsonObject("common").get("500").getAsDouble(), 1e-6);
            assertEquals(123.0d, varsAfterOps.getAsJsonObject("system").get("1000").getAsDouble(), 1e-6);
            assertEquals(2, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("modal").get("tool").getAsInt());
            JsonObject woffAfter = JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject();
            assertEquals(15.0d, woffAfter.getAsJsonObject("G54").get("X").getAsDouble(), 1e-6);
            JsonObject ovrAfter = JsonParser.parseString(api.getOverrides()).getAsJsonObject();
            assertEquals(125.0d, ovrAfter.get("feed").getAsDouble(), 1e-6);
            assertEquals(75.0d, ovrAfter.get("rapid").getAsDouble(), 1e-6);
            assertEquals(110.0d, ovrAfter.get("spindle").getAsDouble(), 1e-6);
            JsonObject posAfter = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("machinePosition");
            assertNotEquals(0.0d, posAfter.get("y").getAsDouble(), 1e-6);
            assertEquals(1.0d, varsAfterOps.getAsJsonObject("system").get("3901").getAsDouble(), 1e-6);

            // Second execution increments #500 from 1 -> 2 and #3901 parts counter from 1 -> 2
            api.executeProgram("");
            JsonObject varsRun2 = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(2.0d, varsRun2.getAsJsonObject("common").get("500").getAsDouble(), 1e-6);
            assertEquals(2.0d, varsRun2.getAsJsonObject("system").get("3901").getAsDouble(), 1e-6);

            // Reset mid-G65 unwinds nested local args (#1=99) back to top-level (#1=7.5)
            assertTrue(api.load("""
                    G65 P9000 A99
                    M30
                    O9000
                    #101 = #1
                    M99
                    """));
            api.step(1);
            assertEquals(99.0d, JsonParser.parseString(api.getVariableState()).getAsJsonObject()
                    .getAsJsonObject("local").get("1").getAsDouble(), 1e-6);
            api.reset();
            JsonObject varsAfterMidReset = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(7.5d, varsAfterMidReset.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);
            assertEquals(42.0d, varsAfterMidReset.getAsJsonObject("common").get("100").getAsDouble(), 1e-6);

            // clearPosition() resets ONLY position, preserving variables/offsets/tool/overrides
            api.clearPosition();
            JsonObject posCleared = JsonParser.parseString(api.getState()).getAsJsonObject().getAsJsonObject("machinePosition");
            assertEquals(0.0d, posCleared.get("x").getAsDouble(), 1e-6);
            assertEquals(0.0d, posCleared.get("y").getAsDouble(), 1e-6);
            assertEquals(0.0d, posCleared.get("z").getAsDouble(), 1e-6);
            assertEquals(42.0d, JsonParser.parseString(api.getVariableState()).getAsJsonObject()
                    .getAsJsonObject("common").get("100").getAsDouble(), 1e-6);
            assertEquals(2, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("modal").get("tool").getAsInt());
            assertEquals(15.0d, JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject()
                    .getAsJsonObject("G54").get("X").getAsDouble(), 1e-6);

            // Move again, then test clearVariables() -> clears ONLY variables, preserving position/offsets/tool
            api.sendCommand("G0 X10 Y20");
            api.clearVariables();
            JsonObject varsCleared = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(0, varsCleared.getAsJsonObject("local").size());
            assertEquals(0, varsCleared.getAsJsonObject("common").size());
            assertFalse(varsCleared.getAsJsonObject("system").has("1000"));
            assertEquals(20.0d, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("machinePosition").get("y").getAsDouble(), 1e-6);
            assertEquals(2, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("modal").get("tool").getAsInt());
            assertEquals(15.0d, JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject()
                    .getAsJsonObject("G54").get("X").getAsDouble(), 1e-6);

            // Ladders CLEAR_VARS & CLEAR_STATE rising-edge signals
            api.setVariable(100, 88.0d);
            assertTrue(api.applyDefaultLaddersMappings());
            assertTrue(api.syncLaddersNow());
            assertEquals(88.0d, JsonParser.parseString(api.getVariableState()).getAsJsonObject()
                    .getAsJsonObject("common").get("100").getAsDouble(), 1e-6);

            ladders.set("NC_CLEAR_VARS", 1.0d);
            assertTrue(api.syncLaddersNow());
            assertEquals(0, JsonParser.parseString(api.getVariableState()).getAsJsonObject()
                    .getAsJsonObject("common").size());
            assertEquals(2, JsonParser.parseString(api.getState()).getAsJsonObject()
                    .getAsJsonObject("modal").get("tool").getAsInt()); // still retained after CLEAR_VARS

            // CLEAR_STATE resets everything (position, variables, work offsets, G92, active tool, overrides, parts)
            api.setVariable(100, 99.0d);
            ladders.set("NC_CLEAR_STATE", 1.0d);
            assertTrue(api.syncLaddersNow());
            JsonObject fullClearedState = JsonParser.parseString(api.getState()).getAsJsonObject();
            JsonObject fullClearedVars = JsonParser.parseString(api.getVariableState()).getAsJsonObject();
            assertEquals(0.0d, fullClearedState.getAsJsonObject("machinePosition").get("y").getAsDouble(), 1e-6);
            assertEquals(0, fullClearedState.getAsJsonObject("modal").get("tool").getAsInt());
            assertEquals(0.0d, fullClearedVars.getAsJsonObject("system").get("3901").getAsDouble(), 1e-6);
            assertEquals(0, JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject().size());
            assertEquals(100.0d, JsonParser.parseString(api.getOverrides()).getAsJsonObject().get("feed").getAsDouble(), 1e-6);
            assertEquals(0, fullClearedVars.getAsJsonObject("common").size());
        } finally {
            plugin.close();
        }
    }

    public static final class FakeLaddersPlugin implements WebViewerPlugin {
        final Map<String, Double> io = new LinkedHashMap<>();
        boolean running = false;
        boolean showing = false;
        private final FakeJsApi api = new FakeJsApi();

        public final class FakeJsApi {
            public Double getValue(String address) {
                return io.get(address);
            }

            public void setValue(String address, double value) {
                io.put(address, value);
            }

            public Boolean isRunning() {
                return running;
            }

            public Boolean connect() {
                return true;
            }

            public Boolean run() {
                running = true;
                return true;
            }

            public void stop() {
                running = false;
            }

            public void show() {
                showing = true;
            }

            public void hide() {
                showing = false;
            }

            public Boolean isShowing() {
                return showing;
            }

            public String addresses() {
                JsonArray arr = new JsonArray();
                for (Map.Entry<String, Double> e : io.entrySet()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("address", e.getKey());
                    o.addProperty("value", e.getValue());
                    arr.add(o);
                }
                return arr.toString();
            }

            public String snapshot() {
                return snapshot(null);
            }

            public String snapshot(String filterJson) {
                JsonObject o = new JsonObject();
                o.addProperty("running", running);
                return o.toString();
            }
        }

        void set(String addr, double val) {
            io.put(addr, val);
        }

        double get(String addr) {
            Double v = io.get(addr);
            return (v != null) ? v : Double.NaN;
        }

        @Override public void initialize(WebViewerPlugin webViewer) {}
        @Override public String functionName() { return "ladders"; }
        @Override public Object jsApi() { return api; }
        @Override public void state(Worker.State state) {}
        @Override public void close() {}
        @Override public Stage stage() { return null; }
        @Override public List<Image> icons() { return List.of(); }
        @Override public WebEngine webEngine() { return null; }
        @Override public Path webPath() { return null; }
        @Override public void writeStackTrace(String name, Throwable throwable) {}
        @Override public void write(String name, String msg, boolean err) {}
    }

    private record MockHost(Path webRoot, WebViewerPlugin ladders) implements WebViewerPlugin {
        @Override public void initialize(WebViewerPlugin webViewer) {}
        @Override public String functionName() { return "ncsim"; }
        @Override public void state(Worker.State state) {}
        @Override public void close() {}
        @Override public Stage stage() { return null; }
        @Override public List<Image> icons() { return List.of(); }
        @Override public WebEngine webEngine() { return null; }
        @Override public Path webPath() { return webRoot; }
        @Override public WebViewerPlugin findPlugin(String name) {
            return "ladders".equals(name) ? ladders : null;
        }
        @Override public void writeStackTrace(String name, Throwable throwable) {}
        @Override public void write(String name, String msg, boolean err) {}
    }
}
