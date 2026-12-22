package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class NcOptionalSwitchesTest {

    @Test
    void blockSkipSupportsPlainSlashAndLevelsOneToNine() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.load("""
                    G21 G90 G0 X0 Y0 Z10
                    / G1 X10 F500
                    /2 G1 X20 F500
                    /9 #100 = 99
                    /N100 G1 X30 F500
                    M30
                    """);

            // All skips OFF -> executes every line (including /N100)
            MachineState allOn = engine.seekProgress(1.0d);
            assertEquals(30.0d, allOn.wx(), 1e-6);
            assertEquals(99.0d, allOn.commonVariables().get(100), 1e-6);

            // Enable level 1 (/ and /1) -> skips `/ G1 X10` and `/N100 G1 X30`
            engine.setBlockSkip(true);
            MachineState skip1 = engine.seekProgress(1.0d);
            assertEquals(20.0d, skip1.wx(), 1e-6);
            assertEquals(99.0d, skip1.commonVariables().get(100), 1e-6);

            // Enable level 2 and level 9 as well -> skips /2 and /9 macro assignment
            engine.setBlockSkipLevel(2, true);
            engine.setBlockSkipLevel(9, true);
            MachineState skip129 = engine.seekProgress(1.0d);
            assertEquals(0.0d, skip129.wx(), 1e-6);
            assertNull(skip129.commonVariables().get(100));

            // MDI sendCommand respects active block skip mask
            engine.sendCommand("/2 G0 X77");
            assertEquals(0.0d, engine.getStateSnapshot().wx(), 1e-6);
            engine.sendCommand("/3 G0 X77");
            assertEquals(77.0d, engine.getStateSnapshot().wx(), 1e-6);
        } finally {
            engine.close();
        }
    }

    @Test
    void optionalStopAndProgramStopPauseSteppingPlaybackAndMdi() throws Exception {
        CountDownLatch pauseLatch = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean(false);
        AtomicReference<MachineState> pausedState = new AtomicReference<>();
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), new GCodeEngine.EngineListener() {
            @Override
            public void onStateChanged(MachineState state) {
                if (armed.get()
                        && (state.status() == MachineState.ControllerStatus.PAUSE)
                        && "M01".equals(state.pauseReason())) {
                    pausedState.set(state);
                    pauseLatch.countDown();
                }
            }
        });
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            engine.load("""
                    G21 G90 G0 X0 Y0 Z10
                    G1 X10 F6000
                    M01
                    G1 X20 F6000
                    M00
                    G1 X30 F6000
                    M30
                    """);

            // Stepping with M01 OFF skips right over M01 and pauses only on M00
            engine.step(3);
            assertNotEquals("M01", engine.getStateSnapshot().pauseReason());
            assertEquals(10.0d, engine.getStateSnapshot().wx(), 1e-6);

            engine.step(2);
            assertEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            assertEquals("M00", engine.getStateSnapshot().pauseReason());
            assertEquals(20.0d, engine.getStateSnapshot().wx(), 1e-6);

            // Stepping with M01 ON pauses at M01
            engine.reset();
            engine.setOptionalStop(true);
            engine.step(3);
            assertEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            assertEquals("M01", engine.getStateSnapshot().pauseReason());
            assertEquals(10.0d, engine.getStateSnapshot().wx(), 1e-6);

            // Continuous playback pauses at M01 when optionalStop is ON
            engine.reset();
            engine.setSpeedMultiplier(50.0d);
            armed.set(true);
            assertTrue(engine.play());
            assertTrue(pauseLatch.await(3, TimeUnit.SECONDS), "Playback should pause on M01");
            assertEquals(10.0d, pausedState.get().wx(), 1e-6);
            assertFalse(engine.isPlaying());

            // Resume continues past M01 toward M00
            assertTrue(engine.resume());
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                MachineState st = engine.getStateSnapshot();
                if ((st.status() == MachineState.ControllerStatus.PAUSE) && "M00".equals(st.pauseReason())) {
                    break;
                }
                Thread.sleep(20L);
            }
            assertEquals("M00", engine.getStateSnapshot().pauseReason());
            assertEquals(20.0d, engine.getStateSnapshot().wx(), 1e-6);

            // MDI M01 behavior
            engine.reset();
            engine.setOptionalStop(false);
            engine.sendCommand("M01");
            assertNotEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            engine.setOptionalStop(true);
            engine.sendCommand("M01");
            assertEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            assertEquals("M01", engine.getStateSnapshot().pauseReason());
        } finally {
            engine.close();
        }
    }

    @Test
    void singleBlockExecutesOneBlockPerPlayCall() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            engine.load("""
                    G21 G90 G0 X0 Y0 Z10
                    G0 X15
                    G0 X35
                    M30
                    """);
            engine.setSingleBlock(true);

            assertTrue(engine.play());
            assertFalse(engine.isPlaying());
            assertEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            assertEquals("SBK", engine.getStateSnapshot().pauseReason());
            assertEquals(1, engine.getStateSnapshot().currentLine());

            assertTrue(engine.resume());
            assertEquals(MachineState.ControllerStatus.PAUSE, engine.getStateSnapshot().status());
            assertEquals("SBK", engine.getStateSnapshot().pauseReason());
            assertEquals(15.0d, engine.getStateSnapshot().wx(), 1e-6);

            assertTrue(engine.play());
            assertEquals(35.0d, engine.getStateSnapshot().wx(), 1e-6);
        } finally {
            engine.close();
        }
    }

    @Test
    void dryRunOverridesFeedAndSuppressesNoFeedAndSpindleCollision() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            engine.setTool(1, new GCodeTemplate.ToolSpec(0.0d, 6.0d, "Flat 6",
                    GCodeTemplate.ToolType.FLAT, 180.0d, 18.0d, 0.0d, 2, 6.0d, 50.0d, "#38bdf8"));
            engine.setActiveTool(1);
            JsonObject stock = new JsonObject();
            stock.addProperty("shape", "BOX");
            stock.addProperty("width", 100.0d);
            stock.addProperty("depth", 100.0d);
            stock.addProperty("height", 20.0d);
            stock.addProperty("origin", "TOP_CENTER");
            engine.setStock(stock);
            engine.load("""
                    G21 G90 G0 X0 Y0 Z10
                    G1 Z-5 F0
                    G1 X50
                    M30
                    """);

            // Normal mode emits NO_FEED warning and spindle-off collision
            JsonObject normalDiag = engine.getDiagnosticsJson(0, 50).get(0).getAsJsonObject();
            assertEquals("NO_FEED", normalDiag.get("code").getAsString());
            double normalDur = engine.totalDurationSec();
            JsonObject normalCut = engine.simulateCuttingJson();
            assertTrue(normalCut.get("spindleOffCutCount").getAsInt() > 0);

            // Enable DRY RUN at 3000 mm/min
            engine.setDryRun(true);
            engine.setDryRunFeed(3000.0d);
            assertEquals(0, engine.getDiagnosticsJson(0, 50).size());
            assertTrue(engine.totalDurationSec() < normalDur);
            JsonObject dryCut = engine.simulateCuttingJson();
            assertEquals(0, dryCut.get("spindleOffCutCount").getAsInt());
        } finally {
            engine.close();
        }
    }

    @Test
    void machineLockPreventsCuttingAndMstLockSuppressesMstWhileKeepingFlow() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            engine.setTool(1, new GCodeTemplate.ToolSpec(0.0d, 6.0d, "Flat 6",
                    GCodeTemplate.ToolType.FLAT, 180.0d, 18.0d, 0.0d, 2, 6.0d, 50.0d, "#38bdf8"));
            JsonObject stock = new JsonObject();
            stock.addProperty("shape", "BOX");
            stock.addProperty("width", 100.0d);
            stock.addProperty("depth", 100.0d);
            stock.addProperty("height", 20.0d);
            stock.addProperty("origin", "TOP_CENTER");
            engine.setStock(stock);
            engine.load("""
                    G21 G90 G0 X0 Y0 Z10
                    T1 M6
                    M3 S12000 M8
                    G1 Z-5 F600
                    G1 X40
                    M5 M9
                    M30
                    """);

            // Machine Lock ON: coordinates move but zero material removed
            engine.setMachineLock(true);
            JsonObject lockedCut = engine.simulateCuttingJson();
            assertTrue(lockedCut.get("machineLock").getAsBoolean());
            assertEquals(0.0d, lockedCut.get("removedVolumeMm3").getAsDouble(), 1e-6);
            assertEquals(40.0d, engine.seekProgress(1.0d).wx(), 1e-6);

            // Turn Machine Lock OFF -> material is removed
            engine.setMachineLock(false);
            JsonObject realCut = engine.simulateCuttingJson();
            assertTrue(realCut.get("removedVolumeMm3").getAsDouble() > 0.0d);

            // MST Lock ON: T/M6/M3/S/M8 suppressed, but motion & M30 still execute
            engine.setMstLock(true);
            MachineState end = engine.seekProgress(1.0d);
            assertEquals(40.0d, end.wx(), 1e-6);
            assertEquals(MachineState.ControllerStatus.END, end.status());
            assertEquals(0, end.activeTool());
            assertEquals(MachineState.SpindleMode.OFF, end.spindleMode());
            assertEquals(0.0d, end.spindleRpm(), 1e-6);
            assertEquals(MachineState.CoolantMode.OFF, end.coolantMode());

            // Also verify subprogram flow M98/M99 still executes under MST lock
            engine.load("""
                    O1000
                    T1 M6 M3 S5000
                    M98 P2000
                    M30
                    O2000
                    G90 G0 X25
                    M99
                    """);
            MachineState subEnd = engine.seekProgress(1.0d);
            assertEquals(25.0d, subEnd.wx(), 1e-6);
            assertEquals(0, subEnd.activeTool());
            assertEquals(MachineState.SpindleMode.OFF, subEnd.spindleMode());
        } finally {
            engine.close();
        }
    }

    @Test
    void settingsPersistenceAndJsApiExposeOptionalSwitches(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();

            assertTrue(api.setOptionalStop(true));
            assertTrue(api.setBlockSkip(true));
            assertTrue(api.setBlockSkipLevel(4, true));
            assertTrue(api.setSingleBlock(true));
            assertTrue(api.setDryRun(true));
            assertTrue(api.setDryRunFeed(2400.0d));
            assertTrue(api.setMachineLock(true));
            assertTrue(api.setMstLock(true));

            // Invalid inputs rejected cleanly
            assertFalse(api.setBlockSkipLevel(0, true));
            assertFalse(api.setBlockSkipLevel(10, true));
            assertFalse(api.setDryRunFeed(0.0d));
            assertFalse(api.setDryRunFeed(-100.0d));

            JsonObject sw = JsonParser.parseString(api.getOptionalSwitches()).getAsJsonObject();
            assertTrue(sw.get("optionalStop").getAsBoolean());
            assertTrue(sw.get("blockSkip").getAsBoolean());
            JsonArray levels = sw.getAsJsonArray("blockSkipLevels");
            assertEquals(2, levels.size());
            assertEquals(1, levels.get(0).getAsInt());
            assertEquals(4, levels.get(1).getAsInt());
            assertTrue(sw.get("singleBlock").getAsBoolean());
            assertTrue(sw.get("dryRun").getAsBoolean());
            assertEquals(2400.0d, sw.get("dryRunFeedMmPerMin").getAsDouble(), 1e-6);
            assertTrue(sw.get("machineLock").getAsBoolean());
            assertTrue(sw.get("mstLock").getAsBoolean());

            // Export & restore settings round-trip
            String saved = api.exportSettings();
            assertTrue(api.restoreDefaultSettings());
            JsonObject afterReset = JsonParser.parseString(api.getOptionalSwitches()).getAsJsonObject();
            assertFalse(afterReset.get("optionalStop").getAsBoolean());
            assertEquals(0, afterReset.get("blockSkipMask").getAsInt());
            assertFalse(afterReset.get("dryRun").getAsBoolean());

            assertTrue(api.importSettings(saved));
            JsonObject restored = JsonParser.parseString(api.getOptionalSwitches()).getAsJsonObject();
            assertTrue(restored.get("optionalStop").getAsBoolean());
            assertEquals(2400.0d, restored.get("dryRunFeedMmPerMin").getAsDouble(), 1e-6);
            assertTrue(restored.get("mstLock").getAsBoolean());

            // State JSON also exposes optionalSwitches
            JsonObject state = JsonParser.parseString(api.getState()).getAsJsonObject();
            assertTrue(state.getAsJsonObject("optionalSwitches").get("machineLock").getAsBoolean());

            // Restore previous toggles cleanly back to defaults
            assertTrue(api.restorePreviousSettings());
            assertFalse(JsonParser.parseString(api.getOptionalSwitches()).getAsJsonObject()
                    .get("machineLock").getAsBoolean());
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
