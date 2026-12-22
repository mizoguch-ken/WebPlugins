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

class GCodeHomagAndExportTest {

    @Test
    void exportsDiagnosticsAsTextCsvAndJson(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));
            plugin.load("""
                    O1000
                    G999
                    G1 X10 F-5
                    M30
                    """);

            String txt = plugin.exportDiagnostics("TXT");
            assertTrue(txt.contains("[O1000]"));
            assertTrue(txt.contains("L2"));
            assertTrue(txt.contains("L3"));
            assertTrue(txt.contains("WARNING"));
            assertTrue(txt.contains("ERROR"));

            String csv = plugin.exportDiagnostics("CSV");
            assertTrue(csv.startsWith("line,severity,code,source,programId,message,raw\n"));
            assertTrue(csv.contains(",BUFFER,O1000,"));

            JsonArray json = JsonParser.parseString(plugin.exportDiagnostics("JSON")).getAsJsonArray();
            assertTrue(json.size() >= 2);

            assertTrue(plugin.saveDiagnosticsFile("out/diag.csv", "CSV"));
            assertTrue(Files.readString(webDir.resolve("out/diag.csv")).contains("O1000"));
            assertFalse(plugin.saveDiagnosticsFile("../escape.txt", "TXT"));
        } finally {
            plugin.close();
        }
    }

    @Test
    void buildLineNumbersHandlesEmptyLfCrlfAndPadding() {
        assertEquals("   1", GCodeViewerStage.buildLineNumbers(""));
        assertEquals("   1", GCodeViewerStage.buildLineNumbers(null));
        assertEquals("   1\n   2\n   3", GCodeViewerStage.buildLineNumbers("a\nb\nc"));
        assertEquals("   1\n   2\n   3", GCodeViewerStage.buildLineNumbers("a\r\nb\r\nc"));

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 1005; i++) {
            if (i > 0) many.append('\n');
            many.append('x');
        }
        String nums = GCodeViewerStage.buildLineNumbers(many.toString());
        assertTrue(nums.endsWith("1005"));
        assertTrue(nums.startsWith("   1\n"));
    }

    @Test
    void loadsMacroVariablesFromArbitraryFilenamesAndFormats(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));
            Path dir = webDir.resolve("macros");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("vars.dat"), String.join("\n",
                    "%",
                    "#500 = 1.25E-2",
                    "G10 L85 P501 R.5",
                    "G10L85P502(404B000000000000)",
                    "SETVN500[STEP,HALF,WIDTH]",
                    "%"));
            Files.writeString(dir.resolve("my_macros.json"),
                    "{\"common\":{\"510\":12.34,\"511\":null},\"names\":{\"510\":\"FEED\"}}");

            assertTrue(plugin.loadMacroFile("macros/vars.dat", true));
            assertTrue(plugin.loadMacroFile("macros/my_macros.json", false));

            JsonObject state = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            JsonObject common = state.getAsJsonObject("common");
            assertEquals(0.0125d, common.get("500").getAsDouble(), 1e-9);
            assertEquals(0.5d, common.get("501").getAsDouble(), 1e-9);
            assertEquals(54.0d, common.get("502").getAsDouble(), 1e-6);
            assertEquals(12.34d, common.get("510").getAsDouble(), 1e-6);
            assertFalse(common.has("511"));
            JsonObject names = state.getAsJsonObject("names");
            assertEquals("STEP", names.get("500").getAsString());
            assertEquals("FEED", names.get("510").getAsString());
        } finally {
            plugin.close();
        }
    }

    @Test
    void supportsHomagIsoTemplatesEqualsSyntaxAndSlashComments() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("homag-powercontrol"));
            assertEquals(GCodeTemplate.Dialect.HOMAG, engine.currentTemplate().dialect());
            assertNotNull(new TemplateRegistry().get("homag-homatic"));

            engine.load("""
                    %HOMAG_PANEL_01
                    // HOMAG ISG ISO style program
                    G21 G90 G17 G54
                    T101 M6
                    M3 S18000
                    G0 X=100.5 Y=50.0 Z=20
                    G1 Z=-6 F3000
                    G1 X=300 Y=50 F8000
                    M98 P2000
                    M5
                    M30
                    O2000
                    G1 Y=150
                    M17
                    """);

            JsonObject sum = engine.analyze();
            assertEquals(0, sum.get("errorCount").getAsInt());
            engine.seekProgress(1.0d);
            MachineState end = engine.getStateSnapshot();
            assertEquals(300.0d, end.wx(), 1e-6);
            assertEquals(150.0d, end.wy(), 1e-6);
            assertEquals(-6.0d, end.wz(), 1e-6);
        } finally {
            engine.close();
        }
    }

    @Test
    void convertsAndExecutesHomagWoodWopMprPanel() {
        String mpr = String.join("\r\n",
                "[H",
                "VERSION=\"4.0 Alpha\"",
                "[001",
                "L=\"800\"",
                "B=\"400\"",
                "D=\"19\"",
                "X1=\"L-50\"",
                "]1",
                "$E0",
                "KP",
                "X=50",
                "Y=50",
                "Z=0",
                "$E1",
                "KL",
                "X=X1",
                "Y=50",
                "$E2",
                "KL",
                "X=X1",
                "Y=350",
                "$E3",
                "KL",
                "X=50",
                "Y=350",
                "$E4",
                "KL",
                "X=50",
                "Y=50",
                "<100 \\WerkStck\\",
                "LA=\"L\"",
                "BR=\"B\"",
                "DI=\"D\"",
                "<101 \\Kommentar\\",
                "KM=\"Panel test\"",
                "<102 \\BohrVert\\",
                "XA=\"100\"",
                "YA=\"100\"",
                "TI=\"12\"",
                "DU=\"8\"",
                "AN=\"3\"",
                "AB=\"32\"",
                "WI=\"0\"",
                "<103 \\BohrHoriz\\",
                "XA=\"0\"",
                "YA=\"200\"",
                "ZA=\"9.5\"",
                "TI=\"25\"",
                "BM=\"XP\"",
                "<105 \\Konturfraesen\\",
                "EA=\"1:0\"",
                "EE=\"1:4\"",
                "T_=\"101\"",
                "ZA=\"@-6\"",
                "F_=\"8\"",
                "ANZZST=\"2\"",
                "<109 \\Nuten\\",
                "XA=\"50\"",
                "YA=\"200\"",
                "XE=\"700\"",
                "YE=\"200\"",
                "TI=\"4\"",
                "<112 \\Tasche\\",
                "XA=\"400\"",
                "YA=\"200\"",
                "LA=\"120\"",
                "BR=\"80\"",
                "TI=\"5\"",
                "!");

        assertTrue(HomagMprConverter.isMprContent(mpr));
        assertFalse(HomagMprConverter.isMprContent("G21 G90\nG0 X10\nM30"));

        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("homag-powercontrol"));
            engine.load(mpr);
            JsonObject sum = engine.analyze();
            assertEquals(0, sum.get("errorCount").getAsInt());
            assertTrue(sum.get("segmentCount").getAsInt() > 15);

            JsonObject stock = engine.buildAutoStockConfig();
            assertEquals("BOX", stock.get("shape").getAsString());
            assertEquals(800.0d, stock.get("maxX").getAsDouble(), 1e-6);
            assertEquals(400.0d, stock.get("maxY").getAsDouble(), 1e-6);
            assertEquals(-19.0d, stock.get("minZ").getAsDouble(), 1e-6);
        } finally {
            engine.close();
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
