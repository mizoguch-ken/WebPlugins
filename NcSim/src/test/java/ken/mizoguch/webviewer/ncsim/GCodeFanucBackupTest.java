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
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GCodeFanucBackupTest {

    @Test
    void detectsAllFanucBackupKinds() {
        assertEquals(FanucBackupParser.BackupKind.CNC_PARAMETERS,
                FanucBackupParser.detectKind("%\nN00000Q1L1P00001010\nN03741Q1S1P10000\n%"));
        assertEquals(FanucBackupParser.BackupKind.CNC_PARAMETERS,
                FanucBackupParser.detectKind("{\"parameters\":[]}"));
        assertEquals(FanucBackupParser.BackupKind.MACRO_VARIABLES,
                FanucBackupParser.detectKind("%\nG10L85P500(404B000000000000)\nSETVN500[DIAM]\nM02\n%"));
        assertEquals(FanucBackupParser.BackupKind.PITCH_ERROR,
                FanucBackupParser.detectKind("%\nN10000Q0P0\nN10002Q0P6\nN10020Q0P-1\n%"));
        assertEquals(FanucBackupParser.BackupKind.TOOL_OFFSETS,
                FanucBackupParser.detectKind("%\nG10G90L10P1R1290.250\nG10G90L11P1R65.500\n%"));
    }

    @Test
    void parsesAndPersistsMacroVariablesAndNames() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            String macroText = String.join("\r\n",
                    "%",
                    "G10L85P500(404B000000000000)", // 54.0
                    "G10L85P501(4023333333000000)", // ~9.6
                    "G10L85P506(0000000000000000)", // 0.0
                    "G10L85P509(FFFFFFFFFFFFFFFF)", // vacant
                    "G10L85P524(BFF0000000000000)", // -1.0
                    "G10L85P550R12.5",
                    "#551 = 7.25 (INLINE)",
                    "#552 = #0",
                    "SETVN500[DIAM,,DEPTH]",
                    "M02",
                    "%");

            GCodeEngine.BackupImportSummary sum = engine.importFanucBackupText(macroText, true);
            assertEquals(FanucBackupParser.BackupKind.MACRO_VARIABLES, sum.kind());
            assertEquals(8, sum.importedCount()); // 6 numeric + 2 vacant
            assertEquals(6, sum.detailCount());

            MachineState s = engine.getStateSnapshot();
            assertEquals(54.0d, s.commonVariables().get(500), 1e-6);
            assertEquals(9.6d, s.commonVariables().get(501), 1e-5);
            assertEquals(0.0d, s.commonVariables().get(506), 1e-9);
            assertFalse(s.commonVariables().containsKey(509));
            assertEquals(-1.0d, s.commonVariables().get(524), 1e-6);
            assertEquals(12.5d, s.commonVariables().get(550), 1e-6);
            assertEquals(7.25d, s.commonVariables().get(551), 1e-6);
            assertFalse(s.commonVariables().containsKey(552));
            assertEquals("DIAM", s.variableNames().get(500));
            assertEquals("DEPTH", s.variableNames().get(502));

            // Persists across load() and reset()
            engine.load("""
                    #100 = #500
                    #101 = #524
                    M30
                    """);
            engine.seekProgress(1.0d);
            MachineState end = engine.getStateSnapshot();
            assertEquals(54.0d, end.commonVariables().get(100), 1e-6);
            assertEquals(-1.0d, end.commonVariables().get(101), 1e-6);

            engine.reset();
            assertEquals(54.0d, engine.getStateSnapshot().commonVariables().get(500), 1e-6);
            JsonObject varsJson = engine.getVariableStateJson();
            assertEquals("DIAM", varsJson.getAsJsonObject("names").get("500").getAsString());
        } finally {
            engine.close();
        }
    }

    @Test
    void parsesPitchErrorAndCoexistsWithCncParameters() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.importParametersText("%\nN03741Q1S1P12000\n%", false);
            String pitchText = String.join("\n",
                    "%",
                    "N10000Q0P0",
                    "N10002Q0P6",
                    "N10020Q0P-1",
                    "N10002Q1P-3",
                    "%");

            GCodeEngine.BackupImportSummary sum = engine.importFanucBackupText(pitchText, false);
            assertEquals(FanucBackupParser.BackupKind.PITCH_ERROR, sum.kind());
            assertEquals(4, sum.importedCount());
            assertEquals(3, sum.detailCount());

            // CNC parameter preserved
            assertEquals(12000.0d, engine.getParameter(3741, 0), 1e-6);
            assertEquals(4, engine.pitchErrorCount());
            assertEquals(3, engine.pitchErrorNonZeroCount());

            JsonObject tbl = engine.getPitchErrorTableJson();
            assertEquals(4, tbl.get("count").getAsInt());
            assertEquals(3, tbl.get("nonZeroCount").getAsInt());

            JsonArray allParams = engine.listParametersJson();
            boolean foundPitch = false;
            for (int i = 0; i < allParams.size(); i++) {
                JsonObject o = allParams.get(i).getAsJsonObject();
                if ((o.get("number").getAsInt() == 10002) && (o.get("axis").getAsInt() == 0)) {
                    assertEquals(6.0d, o.get("value").getAsDouble(), 1e-6);
                    assertEquals("Pitch Error", o.get("category").getAsString());
                    foundPitch = true;
                }
            }
            assertTrue(foundPitch);

            // Round-trip export
            String exported = FanucBackupParser.exportPitchErrorFanucText(engine.getStateSnapshot().pitchErrorTable());
            assertTrue(exported.contains("N10002Q0P6"));
            assertTrue(exported.contains("N10020Q0P-1"));
        } finally {
            engine.close();
        }
    }

    @Test
    void parsesToolOffsetsSafelyAndSupportsLiveG10() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            // Pre-populate tool 1 with cornerRadius to verify safe clamping on diameter update
            engine.setTool(1, new GCodeTemplate.ToolSpec(10.0d, 10.0d, "Ball", GCodeTemplate.ToolType.BALL,
                    180.0d, 20.0d, 5.0d, 2, 10.0d, 60.0d, "#38BDF8"));

            String offsetText = String.join("\r\n",
                    "%",
                    "G10G90L10P1R1290.250",
                    "G10G90L11P1R65.500",
                    "G10G90L12P1R500.585",
                    "G10G90L13P1R0.000",
                    "G10G90L10P21R0.000",
                    "G10G90L11P21R0.000",
                    "G10G90L12P21R0.000",
                    "G10G90L13P21R0.000",
                    "G10G90L12P2R-1.250",
                    "G10G90L13P400R6.500",
                    "%");

            GCodeEngine.BackupImportSummary sum = engine.importFanucBackupText(offsetText, true);
            assertEquals(FanucBackupParser.BackupKind.TOOL_OFFSETS, sum.kind());
            assertEquals(4, sum.importedCount());
            assertEquals(3, sum.detailCount()); // P1, P2, P400 (P21 all-zero)

            MachineState s = engine.getStateSnapshot();
            // P21 should not create a dummy tool entry
            assertFalse(s.toolTable().containsKey(21));
            // Exact system variables for Memory C (5-digit)
            assertEquals(1290.25d, s.readVariable(11001), 1e-6);
            assertEquals(65.5d, s.readVariable(10001), 1e-6);
            assertEquals(500.585d, s.readVariable(13001), 1e-6);
            assertEquals(-1.25d, s.readVariable(13002), 1e-6);
            assertEquals(6.5d, s.readVariable(12400), 1e-6);

            // G43 H1 applies geometry + wear = 1355.75; live G10 updates L10/L11/L12/L13
            engine.load("""
                    G21 G90 G17 G54
                    G43 H1
                    #100 = #5083
                    G10 G90 L10 P5 R200.0
                    G10 G90 L11 P5 R0.15
                    G10 G90 L12 P5 R6.0
                    G10 G90 L13 P5 R-0.02
                    #101 = #11005
                    #102 = #10005
                    #103 = #13005
                    #104 = #12005
                    M30
                    """);
            engine.seekProgress(1.0d);
            MachineState end = engine.getStateSnapshot();
            assertEquals(1355.75d, end.commonVariables().get(100), 1e-6);
            assertEquals(200.0d, end.commonVariables().get(101), 1e-6);
            assertEquals(0.15d, end.commonVariables().get(102), 1e-6);
            assertEquals(6.0d, end.commonVariables().get(103), 1e-6);
            assertEquals(-0.02d, end.commonVariables().get(104), 1e-6);

            // Lathe G10 format check
            FanucBackupParser.ToolOffsetBackupResult latheRes = FanucBackupParser.parseToolOffsets(
                    "%\nG10 P10001 X20.5 Z-12.3 R0.4 Q3\nG10 P1 X0.02 Z-0.01\n%");
            FanucBackupParser.ToolOffsetEntry t1 = latheRes.entries().get(1);
            assertNotNull(t1);
            assertEquals(20.5d, t1.latheXGeom(), 1e-6);
            assertEquals(0.02d, t1.latheXWear(), 1e-6);
            assertEquals(-12.3d, t1.lengthGeom(), 1e-6);
            assertEquals(-0.01d, t1.lengthWear(), 1e-6);
            assertEquals(0.4d, t1.radiusGeom(), 1e-6);
            assertEquals(3, t1.latheTipDir());
        } finally {
            engine.close();
        }
    }

    @Test
    void jsApiLoadsAllBackupFilesSafely(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));
            Path dir = webDir.resolve("backup");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("MACRO.TXT"), "%\nG10L85P500(404B000000000000)\nM02\n%");
            Files.writeString(dir.resolve("PITCH.TXT"), "%\nN10000Q0P0\nN10002Q0P6\n%");
            Files.writeString(dir.resolve("TOOLOFST.TXT"), "%\nG10G90L10P1R1290.250\nG10G90L11P1R65.500\n%");

            JsonObject mSum = JsonParser.parseString(plugin.loadBackupFile("backup/MACRO.TXT", false)).getAsJsonObject();
            assertEquals("MACRO_VARIABLES", mSum.get("kind").getAsString());
            assertTrue(plugin.loadPitchErrorFile("backup/PITCH.TXT", false));
            assertTrue(plugin.loadToolOffsetFile("backup/TOOLOFST.TXT", false));

            assertEquals(2, JsonParser.parseString(plugin.getPitchErrorTable()).getAsJsonObject().get("count").getAsInt());
            assertEquals(1, JsonParser.parseString(plugin.getToolOffsets()).getAsJsonObject().get("count").getAsInt());

            // Also verify existing loadParameterFile auto-detects MACRO.TXT
            assertTrue(plugin.loadParameterFile("backup/MACRO.TXT", false));

            // Sandbox traversal rejection
            assertEquals("", plugin.loadBackupFile("../escape.txt", false));
            assertFalse(plugin.loadMacroFile("../escape.txt", false));
            assertFalse(plugin.loadPitchErrorFile("../escape.txt", false));
            assertFalse(plugin.loadToolOffsetFile("../escape.txt", false));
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
