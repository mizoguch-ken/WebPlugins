package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

class NcCoordinateAndNativeModeTest {

    private static final String SAMPLE_MPR = String.join("\n",
            "[H",
            "VERSION=\"4.0\"",
            "[001",
            "L=\"800\"",
            "B=\"400\"",
            "D=\"19\"",
            "]1",
            "$E0",
            "KP",
            "X=100",
            "Y=80",
            "Z=0",
            "$E1",
            "KL",
            "X=600",
            "Y=80",
            "<100 \\WerkStck\\",
            "LA=\"L\"",
            "BR=\"B\"",
            "DI=\"D\"",
            "<102 \\BohrVert\\",
            "XA=\"200\"",
            "YA=\"200\"",
            "TI=\"12\"",
            "AN=\"1\"",
            "T_=\"102\"",
            "<105 \\Konturfraesen\\",
            "EA=\"1:0\"",
            "EE=\"1:1\"",
            "ZA=\"@-6\"",
            "T_=\"101\"",
            "F_=\"8\"",
            "ANZZST=\"1\"",
            "!");

    private static final String SAMPLE_HEIDENHAIN = String.join("\n",
            "0 BEGIN PGM NATIVE_HH MM",
            "1 BLK FORM 0.1 ZX X+0 Y+0 Z-20",
            "2 BLK FORM 0.2 X+400 Y+300 Z+0",
            "3 TOOL CALL 1 Z S10000",
            "4 Q1 = 100",
            "5 L X+50 Y+50 Z+20 R0 FMAX M3",
            "6 L Z-5 F1000",
            "7 L X+200 Y+50 F2500",
            "8 L Z+20 R0 FMAX M5",
            "9 END PGM NATIVE_HH MM");

    private static final String SAMPLE_SIEMENS = String.join("\n",
            "; Siemens native mode test",
            "G71 G90 G17 G500",
            "T=\"MILL10\" D1 M6",
            "R1=50",
            "R2=180",
            "G0 XR1 Y50 Z20",
            "G1 Z-5 F1000",
            "G1 XR2 Y50 F2500",
            "G0 Z20",
            "M30");

    private static final String SAMPLE_BIESSE_CIX = String.join("\n",
            "BEGIN ID CID3",
            "\tREL=5.0",
            "END ID",
            "BEGIN MAINDATA",
            "\tLPX=900",
            "\tLPY=450",
            "\tLPZ=18",
            "END MAINDATA",
            "BEGIN MACRO",
            "\tNAME=BG",
            "\tPARAM,NAME=X,VALUE=120",
            "\tPARAM,NAME=Y,VALUE=220",
            "\tPARAM,NAME=DP,VALUE=12",
            "\tPARAM,NAME=TNM,VALUE=\"T102\"",
            "END MACRO");

    private static final String SAMPLE_SCM_XXL = String.join("\n",
            "H DX=850 DY=420 DZ=20 -A C=0 T=0 R=1",
            "XB X=150 Y=200 Z=12 D=8 T=102",
            "G0 X=200 Y=80 Z=6 T=101 S=18000",
            "G1 X=650 Y=80 V=8");

    @Test
    void coordinateSystemConfigTransformsOriginDirectionsAndPresets() {
        CoordinateSystemConfig def = CoordinateSystemConfig.DEFAULT;
        assertArrayEquals(new double[]{10.0d, 20.0d, -5.0d}, def.toDisplay(10.0d, 20.0d, -5.0d), 1e-9);
        assertEquals("X+", def.xAxisLabel());
        assertEquals("Y+", def.yAxisLabel());
        assertEquals("Z+", def.zAxisLabel());

        CoordinateSystemConfig shifted = def
                .withOrigin(100.0d, 50.0d, 10.0d, CoordinateSystemConfig.PRESET_CUSTOM)
                .withDirections(-1, -1, 1, CoordinateSystemConfig.PRESET_REAR_RIGHT);
        double[] d = shifted.toDisplay(120.0d, 30.0d, 5.0d);
        assertEquals(-20.0d, d[0], 1e-9);
        assertEquals(20.0d, d[1], 1e-9);
        assertEquals(-5.0d, d[2], 1e-9);
        assertEquals("X-", shifted.xAxisLabel());
        assertEquals("Y-", shifted.yAxisLabel());

        JsonObject json = shifted.toJsonObject();
        CoordinateSystemConfig roundTrip = CoordinateSystemConfig.fromJson(json, CoordinateSystemConfig.DEFAULT);
        assertEquals(shifted, roundTrip);

        JsonObject strDirs = JsonParser.parseString(
                "{\"origin\":[10,20,0],\"xAxis\":\"X-\",\"yAxis\":\"Y+\",\"zAxis\":\"Z-\"}").getAsJsonObject();
        CoordinateSystemConfig parsed = CoordinateSystemConfig.fromJson(strDirs, CoordinateSystemConfig.DEFAULT);
        assertEquals(-1, parsed.xDirection());
        assertEquals(1, parsed.yDirection());
        assertEquals(-1, parsed.zDirection());
        assertEquals(10.0d, parsed.originX(), 1e-9);
        assertEquals(20.0d, parsed.originY(), 1e-9);

        assertThrows(IllegalArgumentException.class, () -> CoordinateSystemConfig.fromJson(
                JsonParser.parseString("{\"xAxis\":\"BAD\"}").getAsJsonObject(), def));
        assertThrows(IllegalArgumentException.class, () -> CoordinateSystemConfig.fromJson(
                JsonParser.parseString("{\"originX\":\"not-a-number\"}").getAsJsonObject(), def));
        assertThrows(IllegalArgumentException.class, () -> CoordinateSystemConfig.fromJson(
                JsonParser.parseString("{\"preset\":\"INVALID_CORNER\"}").getAsJsonObject(), def));
    }

    @Test
    void exposesCoordinateSystemJsApiAndResolvesCenterPreset(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            plugin.load(SAMPLE_MPR);
            JsonObject initial = JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject();
            assertEquals("FRONT_LEFT", initial.get("preset").getAsString());
            assertEquals(1, initial.get("xDirection").getAsInt());
            assertEquals(1, initial.get("yDirection").getAsInt());

            assertTrue(plugin.setCoordinateSystem("{\"preset\":\"REAR_LEFT\",\"originX\":50,\"originY\":400}"));
            JsonObject updated = JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject();
            assertEquals("REAR_LEFT", updated.get("preset").getAsString());
            assertEquals(1, updated.get("xDirection").getAsInt());
            assertEquals(-1, updated.get("yDirection").getAsInt());
            assertEquals(50.0d, updated.get("originX").getAsDouble(), 1e-9);
            assertEquals(400.0d, updated.get("originY").getAsDouble(), 1e-9);

            // CENTER preset resolves stock midpoint automatically (800x400x19 -> 400, 200, 0)
            assertTrue(plugin.setCoordinateSystem("{\"preset\":\"CENTER\"}"));
            JsonObject centered = JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject();
            assertEquals("CENTER", centered.get("preset").getAsString());
            assertEquals(400.0d, centered.get("originX").getAsDouble(), 1e-6);
            assertEquals(200.0d, centered.get("originY").getAsDouble(), 1e-6);
            assertEquals(0.0d, centered.get("originZ").getAsDouble(), 1e-6);

            assertFalse(plugin.setCoordinateSystem("{\"xDirection\":0}"));
            plugin.resetCoordinateSystem();
            JsonObject reset = JsonParser.parseString(plugin.getCoordinateSystem()).getAsJsonObject();
            assertEquals(0.0d, reset.get("originX").getAsDouble(), 1e-9);
            assertEquals(1, reset.get("yDirection").getAsInt());
        } finally {
            plugin.close();
        }
    }

    @Test
    void executesNativeProgramsWithoutOverwritingEditorTextOrLineMapping(@TempDir Path webDir) {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            // 1. HOMAG MPR stays native
            assertTrue(plugin.useTemplate("homag-powercontrol"));
            assertTrue(plugin.load(SAMPLE_MPR));
            assertEquals(SAMPLE_MPR, plugin.getProgramText(), "MPR must remain native in program text");
            JsonObject info = JsonParser.parseString(plugin.getProgramInfo()).getAsJsonObject();
            assertEquals("homag-mpr", info.get("format").getAsString());
            assertTrue(info.get("nativeExecution").getAsBoolean());
            assertEquals(SAMPLE_MPR.split("\\n").length, info.get("lineCount").getAsInt());

            // Native variables LA/BR/DI/L/B/D are exposed
            JsonObject varState = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            assertEquals("homag-mpr", varState.get("sourceFormat").getAsString());
            JsonObject nativeVars = varState.getAsJsonObject("native");
            assertNotNull(nativeVars);
            assertEquals(800.0d, nativeVars.get("LA").getAsDouble(), 1e-6);
            assertEquals(400.0d, nativeVars.get("BR").getAsDouble(), 1e-6);
            assertEquals(19.0d, nativeVars.get("DI").getAsDouble(), 1e-6);

            // Stepping traces native lines (<102, <105) rather than synthetic G-code
            JsonArray trace = JsonParser.parseString(plugin.getStepTrace(0, 50)).getAsJsonArray();
            assertTrue(trace.size() >= 2);
            boolean sawBohrVert = false;
            boolean sawKontur = false;
            for (int i = 0; i < trace.size(); i++) {
                JsonObject step = trace.get(i).getAsJsonObject();
                String raw = step.get("raw").getAsString();
                if (raw.contains("<102 \\BohrVert\\")) {
                    sawBohrVert = true;
                }
                if (raw.contains("<105 \\Konturfraesen\\")) {
                    sawKontur = true;
                }
            }
            assertTrue(sawBohrVert, "Expected native <102 \\BohrVert\\ step in trace: " + trace);
            assertTrue(sawKontur, "Expected native <105 \\Konturfraesen\\ step in trace: " + trace);

            // Explicit on-demand conversion does NOT mutate the loaded native program
            JsonObject conv = JsonParser.parseString(plugin.convertCurrentProgram("fanuc")).getAsJsonObject();
            assertEquals("homag-mpr", conv.get("sourceFormat").getAsString());
            assertEquals("fanuc", conv.get("targetFormat").getAsString());
            assertTrue(conv.get("output").getAsString().contains("G1"));
            assertEquals(SAMPLE_MPR, plugin.getProgramText(), "Conversion must not replace loaded native program");

            // 2. Heidenhain keeps native text, lines, and Q1 variable name
            assertTrue(plugin.useTemplate("heidenhain-tnc"));
            assertTrue(plugin.load(SAMPLE_HEIDENHAIN));
            assertEquals(SAMPLE_HEIDENHAIN, plugin.getProgramText());
            JsonObject hhInfo = JsonParser.parseString(plugin.getProgramInfo()).getAsJsonObject();
            assertEquals("heidenhain", hhInfo.get("format").getAsString());
            JsonObject hhVars = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            assertEquals("Q1", hhVars.getAsJsonObject("names").get("501").getAsString());

            // 3. Siemens keeps native text and R1/R2 names
            assertTrue(plugin.useTemplate("siemens-840d"));
            assertTrue(plugin.load(SAMPLE_SIEMENS));
            assertEquals(SAMPLE_SIEMENS, plugin.getProgramText());
            JsonObject sVars = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            assertEquals("R1", sVars.getAsJsonObject("names").get("101").getAsString());
            assertEquals("R2", sVars.getAsJsonObject("names").get("102").getAsString());

            // 4. Biesse CIX & SCM XXL expose LPX/LPY/LPZ and DX/DY/DZ
            assertTrue(plugin.useTemplate("biesse-bsolid"));
            assertTrue(plugin.load(SAMPLE_BIESSE_CIX));
            assertEquals(SAMPLE_BIESSE_CIX, plugin.getProgramText());
            JsonObject bVars = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            assertEquals(900.0d, bVars.getAsJsonObject("native").get("LPX").getAsDouble(), 1e-6);

            assertTrue(plugin.useTemplate("scm-xilog"));
            assertTrue(plugin.load(SAMPLE_SCM_XXL));
            assertEquals(SAMPLE_SCM_XXL, plugin.getProgramText());
            JsonObject xVars = JsonParser.parseString(plugin.getVariableState()).getAsJsonObject();
            assertEquals(850.0d, xVars.getAsJsonObject("native").get("DX").getAsDouble(), 1e-6);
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
