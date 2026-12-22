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

class GCodeFanucParameterTest {

    @Test
    void multiModelDpiParameters() {
        NcSim gcode = new NcSim();
        try {
            // Fanuc 0-M: DPI is No.0015 #7 (NOT No.3401 #0)
            assertTrue(gcode.useTemplate("fanuc-0m"));
            assertTrue(gcode.getParameterBit(15, 7));
            assertTrue(gcode.setParameterBit(15, 7, false));
            assertTrue(gcode.load("G21 G90 G0 X1000\nM30"));
            JsonObject s0m = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("workPosition");
            assertEquals(1.0d, s0m.get("x").getAsDouble(), 1e-6);

            // Setting No.3401 #0 on 0-M should NOT affect DPI
            assertTrue(gcode.resetParameters());
            assertTrue(gcode.setParameterBit(3401, 0, false));
            assertTrue(gcode.load("G21 G90 G0 X100\nM30"));
            JsonObject s0mIgn = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("workPosition");
            assertEquals(100.0d, s0mIgn.get("x").getAsDouble(), 1e-6);

            // Fanuc 15i-M: DPI is No.2400 #0
            assertTrue(gcode.useTemplate("fanuc-15i-mill"));
            assertTrue(gcode.setParameterBit(2400, 0, false));
            assertTrue(gcode.load("G21 G90 G0 X2500\nM30"));
            JsonObject s15i = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("workPosition");
            assertEquals(2.5d, s15i.get("x").getAsDouble(), 1e-6);

            // Fanuc 31i-B / 0i-MF: DPI is No.3401 #0
            assertTrue(gcode.useTemplate("fanuc-31ib-mill"));
            assertTrue(gcode.setParameterBit(3401, 0, false));
            assertTrue(gcode.load("G21 G90 G0 X5000\nM30"));
            JsonObject s31 = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("workPosition");
            assertEquals(5.0d, s31.get("x").getAsDouble(), 1e-6);
        } finally {
            gcode.close();
        }
    }

    @Test
    void multiModelCustomGMCodeMacroCalls() {
        NcSim gcode = new NcSim();
        try {
            // Fanuc 0-M: No.0220 -> G macro O9010, No.0230 -> M macro O9020
            assertTrue(gcode.useTemplate("fanuc-0m"));
            assertTrue(gcode.setParameter(220, 123));
            assertTrue(gcode.setParameter(230, 200));
            assertTrue(gcode.load("""
                    O1000
                    G123 X15
                    M200
                    M30
                    O9010
                    #100 = #24
                    M99
                    O9020
                    #101 = 88
                    M99
                    """));
            JsonObject r0m = JsonParser.parseString(gcode.executeProgram("O1000")).getAsJsonObject();
            assertEquals(0, r0m.get("errorCount").getAsInt());
            JsonObject c0m = r0m.getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(15.0d, c0m.get("100").getAsDouble(), 1e-6);
            assertEquals(88.0d, c0m.get("101").getAsDouble(), 1e-6);

            // Fanuc 15i-M: No.7050 -> G macro O9010, No.7071 -> M sub O9001
            assertTrue(gcode.useTemplate("fanuc-15i-mill"));
            assertTrue(gcode.setParameter(7050, 124));
            assertTrue(gcode.setParameter(7071, 201));
            assertTrue(gcode.load("""
                    O1000
                    G124 X25
                    M201
                    M30
                    O9010
                    #100 = #24
                    M99
                    O9001
                    #101 = 77
                    M99
                    """));
            JsonObject r15 = JsonParser.parseString(gcode.executeProgram("O1000")).getAsJsonObject();
            assertEquals(0, r15.get("errorCount").getAsInt());
            JsonObject c15 = r15.getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(25.0d, c15.get("100").getAsDouble(), 1e-6);
            assertEquals(77.0d, c15.get("101").getAsDouble(), 1e-6);

            // Fanuc 31i-B: No.6050 -> G macro O9010, No.6080 -> M macro O9020
            assertTrue(gcode.useTemplate("fanuc-31ib-mill"));
            assertTrue(gcode.setParameter(6050, 125));
            assertTrue(gcode.setParameter(6080, 202));
            assertTrue(gcode.load("""
                    O1000
                    G125 X35
                    M202
                    M30
                    O9010
                    #100 = #24
                    M99
                    O9020
                    #101 = 66
                    M99
                    """));
            JsonObject r31 = JsonParser.parseString(gcode.executeProgram("O1000")).getAsJsonObject();
            assertEquals(0, r31.get("errorCount").getAsInt());
            JsonObject c31 = r31.getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(35.0d, c31.get("100").getAsDouble(), 1e-6);
            assertEquals(66.0d, c31.get("101").getAsDouble(), 1e-6);
        } finally {
            gcode.close();
        }
    }

    @Test
    void g10L50L52AndPrmFunctionCapabilitiesByModel() {
        NcSim gcode = new NcSim();
        try {
            // 31i-B supports G10 L52, bit R00000000, non-scaled R12345 even after DPI=0, and PRM[]
            assertTrue(gcode.useTemplate("fanuc-31ib-mill"));
            assertTrue(gcode.load("""
                    G10 L52
                    N3401 R00000000
                    N1422 R12345
                    G11
                    G21 G90 G0 X3000
                    #100 = PRM[1422]
                    #101 = PRM[1320, 1]
                    #102 = #5041
                    M30
                    """));
            JsonObject r31 = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject();
            assertEquals(0, r31.get("errorCount").getAsInt(), () -> gcode.getDiagnostics(0, 20));
            JsonObject c31 = r31.getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(12345.0d, c31.get("100").getAsDouble(), 1e-6);
            assertEquals(500.0d, c31.get("101").getAsDouble(), 1e-6);
            assertEquals(3.0d, c31.get("102").getAsDouble(), 1e-6); // X3000 with DPI=0 -> 3.0mm

            // 0-M: G10 L50 supported, G10 L52 & PRM[] NOT supported
            assertTrue(gcode.useTemplate("fanuc-0m"));
            assertTrue(gcode.load("G10 L50\nN0527 R9000\nG11\nM30"));
            assertEquals(0, JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject().get("errorCount").getAsInt());

            assertTrue(gcode.load("G10 L52\nG11\nM30"));
            assertTrue(JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject().get("errorCount").getAsInt() > 0);

            assertTrue(gcode.load("#100 = PRM[527]\nM30"));
            assertTrue(JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject().get("errorCount").getAsInt() > 0);

            // 16i/18i/21i-M: G10 L52 supported, PRM[] NOT supported
            assertTrue(gcode.useTemplate("fanuc-16i18i-mill"));
            assertTrue(gcode.load("G10 L52\nN1422 R18000\nG11\nM30"));
            assertEquals(0, JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject().get("errorCount").getAsInt());
            assertTrue(gcode.load("#100 = PRM[1422]\nM30"));
            assertTrue(JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject().get("errorCount").getAsInt() > 0);
        } finally {
            gcode.close();
        }
    }

    @Test
    void latheDiaParameterAndBackupTextJsonSandboxIo(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            // Lathe 31i-TB: No.1006 #3 (DIA) controls diameter vs radius programming
            assertTrue(plugin.useTemplate("fanuc-31itb-lathe"));
            assertTrue(plugin.getParameterBit(1006, 3)); // default diameter mode = ON
            assertTrue(plugin.setParameterBit(1006, 3, false)); // switch to radius mode
            assertTrue(plugin.load("G21 G90 G0 X20\n#100 = #5041\nM30"));
            JsonObject cRad = JsonParser.parseString(plugin.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(20.0d, cRad.get("100").getAsDouble(), 1e-6);

            // Save & load Fanuc backup text format and JSON format inside sandbox
            assertTrue(plugin.setParameterAxis(1320, 1, 420.0d));
            assertTrue(plugin.setParameterAxis(1320, 2, 120.0d));
            assertTrue(plugin.setParameterBit(3401, 0, false));
            assertTrue(plugin.saveParameterFile("params/fanuc_backup.txt", "FANUC"));
            assertTrue(plugin.saveParameterFile("params/fanuc_backup.json", "JSON"));
            assertTrue(Files.isRegularFile(webDir.resolve("params/fanuc_backup.txt")));
            assertTrue(Files.isRegularFile(webDir.resolve("params/fanuc_backup.json")));

            String txt = Files.readString(webDir.resolve("params/fanuc_backup.txt"));
            assertTrue(txt.contains("N01320 A1 P 420 A2 P 120"));
            assertTrue(txt.contains("N03401 P 00000000"));

            assertTrue(plugin.resetParameters());
            assertTrue(plugin.getParameterBit(3401, 0));

            assertTrue(plugin.loadParameterFile("params/fanuc_backup.txt", true));
            assertFalse(plugin.getParameterBit(3401, 0));
            assertEquals(420.0d, plugin.getParameterAxis(1320, 1), 1e-6);
            assertEquals(120.0d, plugin.getParameterAxis(1320, 2), 1e-6);

            assertTrue(plugin.resetParameters());
            assertTrue(plugin.loadParameterFile("params/fanuc_backup.json", true));
            assertEquals(420.0d, plugin.getParameterAxis(1320, 1), 1e-6);

            // Sandbox traversal rejection
            assertFalse(plugin.saveParameterFile("../escape.txt", "FANUC"));
            assertFalse(plugin.loadParameterFile("../escape.txt", true));

            JsonArray models = JsonParser.parseString(plugin.listParameterModels()).getAsJsonArray();
            assertEquals(FanucParameters.Series.values().length, models.size());
        } finally {
            plugin.close();
        }
    }

    @Test
    void loadsCompactRealFanuc0iCncParaFormat(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));

            String paraText = String.join("\r\n",
                    "%",
                    "N00000Q1L1P00001010",
                    "N00100Q1P00001010",
                    "N01221Q1A1M198.66A2M414.884A3M-682.83",
                    "N01320Q1A1P4365.0A2P625.0A3P1.0",
                    "N01321Q1A1P-1.0A2P-1.0A3P-530.0",
                    "N01320Q2A1P9999.0",
                    "N01420Q1A1P25000.0A2P24000.0A3P10000.0 ",
                    "N01945Q1T1P0 ",
                    "N03401Q1L1P00000001",
                    "N03741Q1S1P10000 ",
                    "N06050Q1L1P68",
                    "N06071Q1L1P999",
                    "%");
            Path paraFile = webDir.resolve("params/CNC-PARA.TXT");
            Files.createDirectories(paraFile.getParent());
            Files.writeString(paraFile, "\uFEFF" + paraText + "\0");

            assertTrue(plugin.loadParameterFile("params/CNC-PARA.TXT", true));
            assertEquals(10.0d, plugin.getParameter(0), 1e-6);       // 00001010
            assertEquals(10.0d, plugin.getParameter(100), 1e-6);     // unknown 8-bit -> binary 10
            assertEquals(198.66d, plugin.getParameterAxis(1221, 1), 1e-6);
            assertEquals(414.884d, plugin.getParameterAxis(1221, 2), 1e-6);
            assertEquals(-682.83d, plugin.getParameterAxis(1221, 3), 1e-6);
            assertEquals(4365.0d, plugin.getParameterAxis(1320, 1), 1e-6); // Q2 did NOT overwrite Q1!
            assertEquals(-530.0d, plugin.getParameterAxis(1321, 3), 1e-6);
            assertEquals(25000.0d, plugin.getParameterAxis(1420, 1), 1e-6);
            assertEquals(0.0d, plugin.getParameter(1945), 1e-6);
            assertTrue(plugin.getParameterBit(3401, 0));
            assertEquals(10000.0d, plugin.getParameter(3741), 1e-6); // S1 -> axis 0
            assertEquals(68.0d, plugin.getParameter(6050), 1e-6);
            assertEquals(999.0d, plugin.getParameter(6071), 1e-6);

            // Unknown 8-bit parameter #100 preserved as BIT in listParameters JSON
            JsonArray list = JsonParser.parseString(plugin.listParameters()).getAsJsonArray();
            boolean found100Bit = false;
            for (int i = 0; i < list.size(); i++) {
                JsonObject obj = list.get(i).getAsJsonObject();
                if (obj.get("number").getAsInt() == 100) {
                    assertEquals("BIT", obj.get("kind").getAsString());
                    assertEquals("00001010", obj.get("bits").getAsString());
                    found100Bit = true;
                    break;
                }
            }
            assertTrue(found100Bit);

            // Verify loaded custom G68 macro & M999 subprogram execute immediately
            assertTrue(plugin.load("""
                    O1000
                    G68 X12
                    M999
                    M30
                    O9010
                    #100 = #24
                    M99
                    O9001
                    #101 = 55
                    M99
                    """));
            JsonObject res = JsonParser.parseString(plugin.executeProgram("O1000")).getAsJsonObject();
            assertEquals(0, res.get("errorCount").getAsInt());
            JsonObject common = res.getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(12.0d, common.get("100").getAsDouble(), 1e-6);
            assertEquals(55.0d, common.get("101").getAsDouble(), 1e-6);

            // Shift-JIS (MS932) comment fallback
            Path sjisFile = webDir.resolve("params/sjis.txt");
            byte[] sjisBytes = ("%\r\n(パラメータコメント)\r\nN03741Q1S1P8000\r\n%\r\n")
                    .getBytes(java.nio.charset.Charset.forName("MS932"));
            Files.write(sjisFile, sjisBytes);
            assertTrue(plugin.loadParameterFile("params/sjis.txt", false));
            assertEquals(8000.0d, plugin.getParameter(3741), 1e-6);

            // Empty / garbage file rejected
            Path badFile = webDir.resolve("params/garbage.txt");
            Files.writeString(badFile, "hello world\nno params here\n");
            assertFalse(plugin.loadParameterFile("params/garbage.txt", false));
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
