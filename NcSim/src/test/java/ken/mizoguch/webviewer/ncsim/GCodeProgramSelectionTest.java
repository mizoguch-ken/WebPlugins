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

class GCodeProgramSelectionTest {

    @Test
    void selectAndExecuteProgramsWithinMultiProgramBuffer() {
        NcSim gcode = new NcSim();
        try {
            assertTrue(gcode.useTemplate("fanuc-mill"));
            String multi = """
                    O1000 (PART A)
                    G21 G90 G17 G54
                    #100 = #4115
                    G65 P9000 X10 Y10
                    M30
                    O2000 (PART B)
                    G21 G90 G17 G54
                    #100 = #4115
                    G65 P9000 X40 Y20
                    M30
                    O9000 (SHARED SUB)
                    #101 = #24
                    #102 = #25
                    G0 X#24 Y#25
                    M99
                    """;
            assertTrue(gcode.loadProgram(multi, "O2000"));
            assertEquals("O2000", gcode.getSelectedProgram());

            JsonArray progs = JsonParser.parseString(gcode.listPrograms()).getAsJsonArray();
            assertEquals(3, progs.size());
            assertEquals("PART B", progs.get(1).getAsJsonObject().get("description").getAsString());
            assertTrue(progs.get(1).getAsJsonObject().get("selected").getAsBoolean());

            JsonObject res2000 = JsonParser.parseString(gcode.executeProgram("O2000")).getAsJsonObject();
            assertEquals(0, res2000.get("errorCount").getAsInt());
            JsonObject common2 = res2000.getAsJsonObject("state")
                    .getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(2000.0d, common2.get("100").getAsDouble(), 1e-6);
            assertEquals(40.0d, common2.get("101").getAsDouble(), 1e-6);
            assertEquals(20.0d, common2.get("102").getAsDouble(), 1e-6);

            // Switch to O1000 and verify step / stepBack / reset respect entry program
            assertTrue(gcode.selectProgram("O1000"));
            assertEquals("O1000", gcode.getSelectedProgram());
            gcode.step(3); // O1000, G21, #100=#4115
            JsonObject stepVars = JsonParser.parseString(gcode.getVariableState()).getAsJsonObject();
            assertEquals(1000.0d, stepVars.getAsJsonObject("common").get("100").getAsDouble(), 1e-6);
            gcode.stepBack();
            gcode.reset();
            // Like a real CNC, common variables persist across selectProgram/reset until explicitly cleared
            // (stepBack() undid step 3 [G65 P9000], leaving #100=1000 from O1000 step 2 and #101/#102 from O2000)
            JsonObject afterResetCommon = JsonParser.parseString(gcode.getVariableState())
                    .getAsJsonObject().getAsJsonObject("common");
            assertEquals(1000.0d, afterResetCommon.get("100").getAsDouble(), 1e-6);
            assertEquals(40.0d, afterResetCommon.get("101").getAsDouble(), 1e-6);
            assertEquals(20.0d, afterResetCommon.get("102").getAsDouble(), 1e-6);
            gcode.clearVariables();
            assertEquals(0, JsonParser.parseString(gcode.getVariableState())
                    .getAsJsonObject().getAsJsonObject("common").size());

            // Unknown program rejected
            assertFalse(gcode.selectProgram("O9999"));
        } finally {
            gcode.close();
        }
    }

    @Test
    void programMemorySubprogramCallsAndSandboxFileRegistration(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.useTemplate("fanuc-mill"));

            // Register a subprogram separately in memory
            assertEquals("O9050", plugin.registerProgram(null, """
                    O9050 (MEM SUB)
                    N10 #105 = #1 * 2
                    IF [#105 GT 10] GOTO 20
                    #106 = 1
                    N20 G1 X#105 F500
                    M99
                    """));

            // Register main program via sandboxed file
            Path mainFile = webDir.resolve("programs/main.nc");
            Files.createDirectories(mainFile.getParent());
            Files.writeString(mainFile, """
                    O3000 (MAIN FROM FILE)
                    G21 G90 G17
                    G65 P9050 A8
                    M30
                    """);
            assertEquals("O3000", plugin.registerProgramFile(null, "programs/main.nc"));
            assertNull(plugin.registerProgramFile("escape", "../escape.nc"));

            JsonObject result = JsonParser.parseString(plugin.executeProgram("O3000")).getAsJsonObject();
            assertEquals(0, result.get("errorCount").getAsInt(), () -> plugin.getDiagnostics(0, 20));
            JsonObject common = result.getAsJsonObject("state")
                    .getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(16.0d, common.get("105").getAsDouble(), 1e-6);
            assertFalse(common.has("106"), "IF GOTO N20 inside memory subprogram should skip #106 = 1");

            // Remove and clear memory
            assertTrue(plugin.removeProgram("O9050"));
            assertFalse(plugin.removeProgram("O9050"));
            assertTrue(plugin.clearPrograms());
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
