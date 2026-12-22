package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class NcFullApiAndAuditTest {

    private static final Set<String> HOST_ONLY_METHODS = Set.of(
            "functionName",
            "jsApi",
            "popupPolicy",
            "initialize",
            "state",
            "onLanguageChanged",
            "onThemeChanged");

    private static final Set<String> ROOT_ONLY_METHODS = Set.of(
            "create",
            "get",
            "has",
            "list",
            "remove",
            "closeAll");

    @Test
    void everyScriptableNcSimMethodIsExposedOnJsApi() {
        Set<String> instanceFacadeSigs = Arrays.stream(NcSim.InstanceJsApi.class.getMethods())
                .filter(m -> m.getDeclaringClass() == NcSim.InstanceJsApi.class)
                .map(NcFullApiAndAuditTest::signature)
                .collect(Collectors.toSet());
        Set<String> rootFacadeSigs = Arrays.stream(NcSim.JsApi.class.getMethods())
                .filter(m -> m.getDeclaringClass() == NcSim.JsApi.class
                        || m.getDeclaringClass() == NcSim.InstanceJsApi.class)
                .map(NcFullApiAndAuditTest::signature)
                .collect(Collectors.toSet());

        List<String> missing = Arrays.stream(NcSim.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()))
                .filter(m -> !HOST_ONLY_METHODS.contains(m.getName()))
                .filter(m -> {
                    String sig = signature(m);
                    if (ROOT_ONLY_METHODS.contains(m.getName())) {
                        return !rootFacadeSigs.contains(sig);
                    }
                    return !instanceFacadeSigs.contains(sig);
                })
                .map(NcFullApiAndAuditTest::signature)
                .sorted()
                .toList();

        assertTrue(missing.isEmpty(), "Methods on NcSim missing from JsApi/InstanceJsApi: " + missing);
    }

    @Test
    void exercisesNewAndNewlyExposedJsApiMethods(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();

            // Sample programs & native format info
            assertTrue(api.useTemplate("homag-powercontrol"));
            assertTrue(api.loadSampleProgram());
            String sampleMpr = api.getSampleProgram("biesse-bsolid");
            assertNotNull(sampleMpr);
            assertTrue(sampleMpr.contains("BEGIN MAINDATA"));
            assertNull(api.getSampleProgram("no-such-template"));

            JsonObject fmt = JsonParser.parseString(api.getProgramFormat()).getAsJsonObject();
            assertEquals("homag-iso", fmt.get("id").getAsString());

            // Native variables from MPR
            String mpr = "[H\nVERSION=\"4.0\"\n[001\nL=\"600\"\nB=\"300\"\nDI=\"18\"\n<100 \\WerkStck\\\nLA=\"L\"\nBR=\"B\"\nDI=\"D\"\n!";
            assertTrue(api.load(mpr));
            JsonObject nv = JsonParser.parseString(api.getNativeVariables()).getAsJsonObject();
            assertEquals(600.0d, nv.get("LA").getAsDouble(), 1e-6);

            // Export program & SVG (with sandbox check)
            assertTrue(api.exportProgramFile("out/program.mpr"));
            assertEquals(mpr, Files.readString(webDir.resolve("out/program.mpr")));
            assertFalse(api.exportProgramFile("../escape.mpr"));

            assertTrue(api.load("G21 G90 G0 X0 Y0 Z10\nG1 Z-2 F300\nG1 X50 Y0\nG1 X50 Y30\nM30"));
            assertTrue(api.exportSvg("out/path_xy.svg", "XY"));
            String svg = Files.readString(webDir.resolve("out/path_xy.svg"));
            assertTrue(svg.contains("<svg"));
            assertTrue(svg.contains("<path"));
            assertFalse(api.exportSvg("../escape.svg", "XY"));

            // Work offsets & overrides getters/resets
            assertTrue(api.setWorkOffset("G54", "{\"X\":15,\"Y\":25}"));
            assertEquals(15.0d, JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject()
                    .getAsJsonObject("G54").get("X").getAsDouble(), 1e-6);
            api.resetWorkOffsets();
            assertTrue(JsonParser.parseString(api.getWorkOffsets()).getAsJsonObject().isEmpty());

            assertTrue(api.setOverrides("{\"feed\":150,\"rapid\":50}"));
            assertEquals(150.0d, JsonParser.parseString(api.getOverrides()).getAsJsonObject()
                    .get("feed").getAsDouble(), 1e-6);
            api.resetOverrides();
            assertEquals(100.0d, JsonParser.parseString(api.getOverrides()).getAsJsonObject()
                    .get("feed").getAsDouble(), 1e-6);

            // Diagnostics export & save via JsApi
            assertTrue(api.load("O1000\nG999\nM30"));
            assertTrue(api.exportDiagnostics("TXT").contains("O1000"));
            assertTrue(api.saveDiagnosticsFile("out/diag.json", "JSON"));
            assertTrue(Files.exists(webDir.resolve("out/diag.json")));

            // Viewer headless state & theme validation via JsApi
            JsonObject vs = JsonParser.parseString(api.getViewerState()).getAsJsonObject();
            assertFalse(vs.get("showing").getAsBoolean());
            assertTrue(vs.get("showHud").getAsBoolean());
            assertTrue(api.setTheme("dark"));
            assertTrue(api.setTheme("light"));
            assertFalse(api.setTheme("neon-invalid"));

            // Fanuc backup facade methods callable
            assertNotNull(api.getPitchErrorTable());
            assertNotNull(api.getToolOffsets());
            assertEquals("", api.loadBackupFile("../escape.txt", false));
            assertFalse(api.loadMacroFile("../escape.txt", false));
            assertFalse(api.loadPitchErrorFile("../escape.txt", false));
            assertFalse(api.loadToolOffsetFile("../escape.txt", false));
        } finally {
            plugin.close();
        }
    }

    @Test
    void supportsMultiViewModesAndMultiViewSvgExport(@TempDir Path webDir) throws Exception {
        assertEquals(GCodeViewerStage.ViewMode.MULTI_ORTHO, GCodeViewerStage.ViewMode.parse("MULTI"));
        assertEquals(GCodeViewerStage.ViewMode.MULTI_ORTHO, GCodeViewerStage.ViewMode.parse("MULTI_ORTHO"));
        assertEquals(GCodeViewerStage.ViewMode.MULTI_ORTHO, GCodeViewerStage.ViewMode.parse("3VIEW"));
        assertEquals(GCodeViewerStage.ViewMode.MULTI_ORTHO, GCodeViewerStage.ViewMode.parse("XY_XZ_YZ"));
        assertEquals(GCodeViewerStage.ViewMode.QUAD, GCodeViewerStage.ViewMode.parse("QUAD"));
        assertEquals(GCodeViewerStage.ViewMode.QUAD, GCodeViewerStage.ViewMode.parse("4VIEW"));
        assertEquals(GCodeViewerStage.ViewMode.QUAD, GCodeViewerStage.ViewMode.parse("2X2"));

        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            NcSim.JsApi api = (NcSim.JsApi) plugin.jsApi();
            assertTrue(api.useTemplate("iso-mill"));
            assertTrue(api.load("G21 G90 G0 X0 Y0 Z10\nG1 Z-5 F300\nG1 X60 Y0\nG1 X60 Y40\nG1 X0 Y40\nG0 Z10\nM30"));

            assertTrue(api.exportSvg("out/tri_view.svg", "MULTI"));
            String svg = Files.readString(webDir.resolve("out/tri_view.svg"));
            assertTrue(svg.contains("width=\"1200\""));
            assertTrue(svg.contains("XY (Top)"));
            assertTrue(svg.contains("XZ (Front)"));
            assertTrue(svg.contains("YZ (Side)"));
            assertTrue(svg.contains("<path"));

            // Settings persistence preserves MULTI_ORTHO and QUAD view modes
            String multiSettings = "{\"format\":\"ncsim-settings\",\"version\":1,\"viewer\":{\"viewMode\":\"MULTI_ORTHO\"}}";
            assertTrue(api.importSettings(multiSettings));
            assertEquals("MULTI_ORTHO", JsonParser.parseString(api.exportSettings())
                    .getAsJsonObject().getAsJsonObject("viewer").get("viewMode").getAsString());

            String quadSettings = "{\"format\":\"ncsim-settings\",\"version\":1,\"viewer\":{\"viewMode\":\"QUAD\"}}";
            assertTrue(api.importSettings(quadSettings));
            assertEquals("QUAD", JsonParser.parseString(api.exportSettings())
                    .getAsJsonObject().getAsJsonObject("viewer").get("viewMode").getAsString());
        } finally {
            plugin.close();
        }
    }

    private static String signature(Method m) {
        String params = Arrays.stream(m.getParameterTypes())
                .map(Class::getSimpleName)
                .collect(Collectors.joining(","));
        return m.getName() + "(" + params + ")";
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
