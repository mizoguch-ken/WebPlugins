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
import ken.mizoguch.webviewer.ncsim.NcProgramConverter.ConversionResult;
import ken.mizoguch.webviewer.ncsim.NcProgramConverter.NcFormat;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class NcMutualConversionTest {

    private static final String SAMPLE_FANUC = """
            %
            O1000
            G21 G90 G17 G54
            T101 M6
            M3 S12000
            G0 X50 Y50 Z20
            G1 Z-6 F1000
            G1 X250 Y50 F3000
            G1 X250 Y150
            G1 X50 Y150
            G1 X50 Y50
            G0 Z20
            T102 M6
            G0 X150 Y100 Z20
            G1 Z-12 F800
            G0 Z20
            M5
            M30
            %
            """;

    private static final String SAMPLE_HEIDENHAIN = """
            0 BEGIN PGM TEST MM
            1 BLK FORM 0.1 ZX X+0 Y+0 Z-20
            2 BLK FORM 0.2 X+400 Y+300 Z+0
            3 TOOL CALL 1 Z S10000
            4 L Z+25 R0 FMAX M3
            5 Q1 = 100
            6 L X+50 Y+50 R0 FMAX
            7 L Z-5 F1000
            8 L X+200 Y+50 F2500
            9 CC X+200 Y+100
            10 C X+250 Y+100 DR+ F2500
            11 L Z+25 R0 FMAX
            12 CYCL DEF 200 DRILLING ~
              Q200=+2 ;SET-UP CLEARANCE ~
              Q201=-12 ;DEPTH ~
              Q202=+4 ;PLUNGING DEPTH ~
              Q206=+300 ;FEED RATE
            13 L X+100 Y+150 R0 FMAX
            14 CYCL CALL
            15 L Z+25 R0 FMAX M5
            16 END PGM TEST MM
            """;

    private static final String SAMPLE_SIEMENS = """
            ; Siemens 840D test program
            G71 G90 G17 G500
            T="MILL10" D1 M6
            M3 S12000
            R1=50
            R2=200
            G0 XR1 Y50 Z20
            G1 Z-5 F1000
            G1 XR2 Y50 F2500
            G0 Z20
            CYCLE81(20, 0, 2, -10)
            M5
            M30
            """;

    private static final String SAMPLE_OKUMA = """
            O1000
            G21 G90 G17 G15 H1
            T1 M6
            G56 H1
            M3 S10000
            VC1=100
            V1=50
            G0 X=VC1 Y=V1 Z20
            CALL O2000
            M5
            M30
            O2000
            G1 Z-8 F600
            G1 X180 F2000
            G0 Z20
            RTS
            """;

    private static final String SAMPLE_MPR = """
            [H
            VERSION="4.0"
            OP="1"
            [001
            LA="800"
            BR="400"
            DI="19"
            ]1
            $E0
            KP
            X=100
            Y=80
            Z=0
            $E1
            KL
            X=600
            Y=80
            $E2
            KL
            X=600
            Y=300
            <100 \\WerkStck\\
            LA="800"
            BR="400"
            DI="19"
            <102 \\BohrVert\\
            XA="200"
            YA="200"
            TI="12"
            AN="1"
            T_="102"
            <105 \\Konturfraesen\\
            EA="1:0"
            EE="1:2"
            ZA="@-6"
            T_="101"
            F_="8"
            ANZZST="1"
            !
            """;

    private static final String SAMPLE_BIESSE_CIX = """
            BEGIN ID CID3
                REL=5.0
            END ID
            BEGIN MAINDATA
                LPX=900
                LPY=450
                LPZ=18
            END MAINDATA
            BEGIN MACRO
                NAME=BG
                PARAM,NAME=X,VALUE=120
                PARAM,NAME=Y,VALUE=220
                PARAM,NAME=DP,VALUE=12
                PARAM,NAME=TNM,VALUE="T102"
            END MACRO
            BEGIN MACRO
                NAME=ROUT
                PARAM,NAME=DP,VALUE=6
                PARAM,NAME=WSP,VALUE=8000
                PARAM,NAME=TNM,VALUE="T101"
            END MACRO
            BEGIN MACRO
                NAME=START_POINT
                PARAM,NAME=X,VALUE=200
                PARAM,NAME=Y,VALUE=100
            END MACRO
            BEGIN MACRO
                NAME=LINE_EP
                PARAM,NAME=XE,VALUE=700
                PARAM,NAME=YE,VALUE=100
            END MACRO
            BEGIN MACRO
                NAME=ARC_EPCE
                PARAM,NAME=XE,VALUE=750
                PARAM,NAME=YE,VALUE=150
                PARAM,NAME=XC,VALUE=700
                PARAM,NAME=YC,VALUE=150
                PARAM,NAME=DIR,VALUE=1
            END MACRO
            BEGIN MACRO
                NAME=ENDPATH
            END MACRO
            """;

    private static final String SAMPLE_SCM_XXL = """
            H DX=850 DY=420 DZ=20 -A C=0 T=0 R=1
            ; SCM Xilog Plus panel
            XB X=150 Y=200 Z=12 D=8 T=102
            G0 X=200 Y=80 Z=6 T=101 S=18000
            G1 X=650 Y=80 V=8
            G1 X=650 Y=320 V=8
            G2 X=600 Y=370 R=50 V=8
            """;

    @Test
    void detectsAllSupportedFormats() {
        assertEquals(NcFormat.FANUC, NcProgramConverter.detectFormat(SAMPLE_FANUC));
        assertEquals(NcFormat.HEIDENHAIN, NcProgramConverter.detectFormat(SAMPLE_HEIDENHAIN));
        assertEquals(NcFormat.SIEMENS_840D, NcProgramConverter.detectFormat(SAMPLE_SIEMENS));
        assertEquals(NcFormat.OKUMA_OSP, NcProgramConverter.detectFormat(SAMPLE_OKUMA));
        assertEquals(NcFormat.HOMAG_MPR, NcProgramConverter.detectFormat(SAMPLE_MPR));
        assertEquals(NcFormat.BIESSE_CIX, NcProgramConverter.detectFormat(SAMPLE_BIESSE_CIX));
        assertEquals(NcFormat.SCM_XXL, NcProgramConverter.detectFormat(SAMPLE_SCM_XXL));
        assertEquals(NcFormat.HOMAG_ISO, NcProgramConverter.detectFormat("%PANEL01\n// comment\nG0 X=10 Y=20\nM30"));
        assertEquals(NcFormat.ISO, NcProgramConverter.detectFormat("G21 G90 G0 X10 Y20\nG1 Z-5 F300\nM30"));
        assertEquals(NcFormat.MITSUBISHI, NcFormat.fromId("mitsubishi"));
        assertEquals(NcFormat.HAAS, NcFormat.fromId("haas"));
    }

    @Test
    void loadsNativeHeidenhainSiemensOkumaBiesseAndScm() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            // Heidenhain
            assertTrue(engine.useTemplate("heidenhain-tnc"));
            engine.load(SAMPLE_HEIDENHAIN);
            JsonArray hhDiag = engine.getDiagnosticsJson(0, 50);
            assertEquals(0, countErrors(hhDiag), "Heidenhain errors: " + hhDiag);
            JsonObject hhStock = engine.buildAutoStockConfig();
            assertEquals(400.0d, hhStock.get("maxX").getAsDouble(), 1e-3);
            assertEquals(-20.0d, hhStock.get("minZ").getAsDouble(), 1e-3);

            // Siemens 840D
            assertTrue(engine.useTemplate("siemens-840d"));
            engine.load(SAMPLE_SIEMENS);
            JsonArray sDiag = engine.getDiagnosticsJson(0, 50);
            assertEquals(0, countErrors(sDiag), "Siemens errors: " + sDiag);

            // Okuma OSP
            assertTrue(engine.useTemplate("okuma-mill"));
            engine.load(SAMPLE_OKUMA);
            JsonArray oDiag = engine.getDiagnosticsJson(0, 50);
            assertEquals(0, countErrors(oDiag), "Okuma errors: " + oDiag);

            // Biesse CIX
            assertTrue(engine.useTemplate("biesse-bsolid"));
            engine.load(SAMPLE_BIESSE_CIX);
            JsonArray bDiag = engine.getDiagnosticsJson(0, 50);
            assertEquals(0, countErrors(bDiag), "Biesse errors: " + bDiag);
            JsonObject bStock = engine.buildAutoStockConfig();
            assertEquals(900.0d, bStock.get("maxX").getAsDouble(), 1e-3);
            assertEquals(450.0d, bStock.get("maxY").getAsDouble(), 1e-3);
            assertEquals(-18.0d, bStock.get("minZ").getAsDouble(), 1e-3);

            // SCM XXL
            assertTrue(engine.useTemplate("scm-xilog"));
            engine.load(SAMPLE_SCM_XXL);
            JsonArray xDiag = engine.getDiagnosticsJson(0, 50);
            assertEquals(0, countErrors(xDiag), "SCM errors: " + xDiag);
            JsonObject xStock = engine.buildAutoStockConfig();
            assertEquals(850.0d, xStock.get("maxX").getAsDouble(), 1e-3);
            assertEquals(420.0d, xStock.get("maxY").getAsDouble(), 1e-3);
            assertEquals(-20.0d, xStock.get("minZ").getAsDouble(), 1e-3);
        } finally {
            engine.close();
        }
    }

    @Test
    void performsMutualAndRoundTripConversions() {
        TemplateRegistry reg = new TemplateRegistry();
        GCodeTemplate fanuc = reg.get("fanuc-mill");

        // Fanuc -> Heidenhain -> Fanuc
        ConversionResult f2h = NcProgramConverter.convert(SAMPLE_FANUC, NcFormat.HEIDENHAIN, fanuc);
        assertEquals(NcFormat.HEIDENHAIN, NcProgramConverter.detectFormat(f2h.output()));
        assertTrue(f2h.output().contains("BEGIN PGM"));
        ConversionResult h2f = NcProgramConverter.convert(f2h.output(), NcFormat.FANUC, fanuc);
        assertTrue(h2f.operationCount() >= 4, "Expected motion ops in round-trip");

        // Fanuc -> Siemens 840D -> Okuma OSP -> Fanuc
        ConversionResult f2s = NcProgramConverter.convert(SAMPLE_FANUC, NcFormat.SIEMENS_840D, fanuc);
        assertTrue(f2s.output().contains("G71"));
        assertTrue(f2s.output().contains("G500"));
        ConversionResult s2o = NcProgramConverter.convert(f2s.output(), NcFormat.OKUMA_OSP, fanuc);
        assertTrue(s2o.output().contains("G15 H1"));
        assertTrue(s2o.output().contains("G56 H"));
        ConversionResult o2f = NcProgramConverter.convert(s2o.output(), NcFormat.FANUC, fanuc);
        assertTrue(o2f.output().contains("M30"));
        assertTrue(o2f.operationCount() >= 4);

        // HOMAG MPR -> Biesse CIX -> SCM XXL -> HOMAG MPR
        ConversionResult m2b = NcProgramConverter.convert(SAMPLE_MPR, NcFormat.BIESSE_CIX, reg.get("homag-powercontrol"));
        assertEquals(NcFormat.BIESSE_CIX, NcProgramConverter.detectFormat(m2b.output()));
        assertTrue(m2b.operationCount() >= 2, "Expected drill + contour ops in CIX");
        ConversionResult b2x = NcProgramConverter.convert(m2b.output(), NcFormat.SCM_XXL, reg.get("biesse-bsolid"));
        assertEquals(NcFormat.SCM_XXL, NcProgramConverter.detectFormat(b2x.output()));
        assertTrue(b2x.output().contains("XB "));
        ConversionResult x2m = NcProgramConverter.convert(b2x.output(), NcFormat.HOMAG_MPR, reg.get("scm-xilog"));
        assertEquals(NcFormat.HOMAG_MPR, NcProgramConverter.detectFormat(x2m.output()));
        assertTrue(x2m.output().contains("<102"));
        assertTrue(x2m.output().contains("<105"));

        // Cross-domain: HOMAG MPR -> Fanuc, and Heidenhain -> HOMAG MPR
        ConversionResult m2f = NcProgramConverter.convert(SAMPLE_MPR, NcFormat.FANUC, fanuc);
        assertTrue(m2f.output().contains("G1"));
        assertTrue(m2f.output().contains("M30"));
        ConversionResult h2m = NcProgramConverter.convert(SAMPLE_HEIDENHAIN, NcFormat.HOMAG_MPR, fanuc);
        assertEquals(NcFormat.HOMAG_MPR, NcProgramConverter.detectFormat(h2m.output()));
        assertTrue(h2m.operationCount() >= 1);
    }

    @Test
    void registersNewTemplatesAndExposesNcSimConversionApi(@TempDir Path webDir) throws Exception {
        TemplateRegistry reg = new TemplateRegistry();
        assertEquals(32, TemplateRegistry.BUILT_IN_COUNT);
        assertEquals(32, reg.listAll().size());
        assertNotNull(reg.get("biesse-bsolid"));
        assertNotNull(reg.get("scm-xilog"));
        assertNotNull(reg.get("brother-speedio"));

        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertEquals("ncsim", plugin.functionName());
            JsonArray formats = JsonParser.parseString(plugin.listFormats()).getAsJsonArray();
            assertEquals(11, formats.size());
            assertEquals("homag-mpr", plugin.detectFormat(SAMPLE_MPR));
            assertEquals("biesse-cix", plugin.detectFormat(SAMPLE_BIESSE_CIX));
            assertEquals("scm-xxl", plugin.detectFormat(SAMPLE_SCM_XXL));

            String convJson = plugin.convertProgram(SAMPLE_MPR, "biesse-cix");
            assertNotNull(convJson);
            JsonObject conv = JsonParser.parseString(convJson).getAsJsonObject();
            assertEquals("homag-mpr", conv.get("sourceFormat").getAsString());
            assertEquals("biesse-cix", conv.get("targetFormat").getAsString());
            assertEquals(".cix", conv.get("extension").getAsString());

            assertTrue(plugin.exportConvertedFile("out/panel.xxl", SAMPLE_MPR, "scm-xxl"));
            Path outFile = webDir.resolve("out/panel.xxl");
            assertTrue(Files.exists(outFile));
            assertTrue(Files.readString(outFile).contains("H DX="));

            // Path traversal blocked
            assertFalse(plugin.exportConvertedFile("../escape.mpr", SAMPLE_MPR, "homag-mpr"));
            // Invalid format rejected
            assertNull(plugin.convertProgram(SAMPLE_FANUC, "unknown-format-xyz"));
        } finally {
            plugin.close();
        }
    }

    private static int countErrors(JsonArray diags) {
        int errors = 0;
        for (int i = 0; i < diags.size(); i++) {
            JsonObject o = diags.get(i).getAsJsonObject();
            if ("ERROR".equals(o.get("severity").getAsString())) {
                errors++;
            }
        }
        return errors;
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
