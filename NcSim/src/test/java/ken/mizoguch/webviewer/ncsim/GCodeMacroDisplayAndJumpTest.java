package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GCodeMacroDisplayAndJumpTest {

    @Test
    void memoryCustomMacroAndCustomGCodeShowCalledLinesAndRestoreOnReturn() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.setParameter(6050, 0, 68.0d);

            engine.registerProgram("O9050", """
                    O9050 (MEM MACRO)
                    #101 = #1
                    G1 X#24 F600
                    M99
                    """.stripTrailing());
            engine.registerProgram("O9010", """
                    O9010 (CUSTOM G68)
                    #102 = #24
                    M99
                    """);

            engine.load("""
                    O1000 (MAIN)
                    G21 G90 G17 G54
                    G65 P9050 A5 X25
                    G68 X77
                    M30
                    """);

            // O1000 (header skipped): Step 1 = G21 G90 G17 G54, Step 2 = G65 P9050 -> immediately inside O9050
            MachineState s = engine.step(2);
            assertEquals("O9050", s.activeProgramId());
            assertEquals(9050, s.currentProgramNumber());
            assertEquals(1, s.currentLine());
            assertEquals(4, s.totalLines());
            assertEquals(List.of("O1000:L3"), s.callStack());
            List<String> macroLines = engine.getActiveSourceLines(1, 5);
            assertTrue(macroLines.get(0).startsWith("O9050"));
            assertTrue(macroLines.stream().anyMatch(l -> l.contains("G1 X#24 F600")));

            // Step inside O9050: O9050 header (skipped) + #101=#1
            s = engine.step(1);
            assertEquals("O9050", s.activeProgramId());
            assertEquals(2, s.currentLine());

            // Step through G1 and M99 -> returns to caller O1000
            s = engine.step(2);
            assertEquals("O1000", s.activeProgramId());
            assertTrue(s.callStack().isEmpty());
            assertTrue(engine.getActiveSourceLines(1, 5).get(0).startsWith("O1000"));

            // Step onto G68 X77 (custom G-code macro via No.6050 -> O9010)
            s = engine.step(1);
            assertEquals("O9010", s.activeProgramId());
            assertEquals(9010, s.currentProgramNumber());
            assertEquals(1, s.currentLine());
            assertEquals(List.of("O1000:L4"), s.callStack());
            assertTrue(engine.getActiveSourceLines(1, 5).get(0).startsWith("O9010"));

            // Finish O9010 and return to O1000
            s = engine.step(2);
            assertEquals("O1000", s.activeProgramId());
            assertTrue(s.callStack().isEmpty());
        } finally {
            engine.close();
        }
    }

    @Test
    void sameBufferNestedMacrosTrackCallStackAndLines() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.load("""
                    O1000
                    G21 G90
                    G65 P9000 A10
                    M30
                    O9000
                    #100 = #1
                    G65 P9001 A20
                    M99
                    O9001
                    #101 = #1
                    M99
                    """);

            // O1000 (header skipped): Step 1 = G21 G90, Step 2 = G65 P9000 -> immediately inside O9000
            MachineState s = engine.step(2);
            assertEquals("O9000", s.activeProgramId());
            assertEquals(5, s.currentLine());
            assertEquals(List.of("O1000:L3"), s.callStack());

            // O9000 header (skipped), #100=#1 (step 1), G65 P9001 (step 2) -> immediately inside O9001
            s = engine.step(2);
            assertEquals("O9001", s.activeProgramId());
            assertEquals(9, s.currentLine());
            assertEquals(List.of("O1000:L3", "O9000:L7"), s.callStack());

            // O9001 header (skipped), #101=#1 (step 1), M99 (step 2) -> back to O9000
            s = engine.step(2);
            assertEquals("O9000", s.activeProgramId());
            assertEquals(7, s.currentLine());
            assertEquals(List.of("O1000:L3"), s.callStack());

            // M99 -> back to O1000
            s = engine.step(1);
            assertEquals("O1000", s.activeProgramId());
            assertEquals(3, s.currentLine());
            assertTrue(s.callStack().isEmpty());
        } finally {
            engine.close();
        }
    }

    @Test
    void seekTimeDuringMemoryMacroRestoresMacroLinesAndCallStack() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.registerProgram("O9050", """
                    O9050 (SUB MOVE)
                    G1 X40 Y0 F600
                    M99
                    """);
            engine.load("""
                    O1000
                    G21 G90 G17 G54
                    G65 P9050
                    M30
                    """);

            double dur = engine.totalDurationSec();
            assertTrue(dur > 1.0d);

            MachineState mid = engine.seekTime(dur * 0.5d);
            assertEquals("O9050", mid.activeProgramId());
            assertEquals(9050, mid.currentProgramNumber());
            assertEquals(2, mid.currentLine());
            assertEquals(List.of("O1000:L3"), mid.callStack());
            List<String> lines = engine.getActiveSourceLines(1, 5);
            assertTrue(lines.get(0).startsWith("O9050"));
            assertTrue(lines.get(1).contains("G1 X40 Y0 F600"));
        } finally {
            engine.close();
        }
    }

    @Test
    void diagnosticsCarryProgramContextAndResolveMemoryLines() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.registerProgram("O9060", """
                    O9060 (DIAG SUB)
                    G90
                    G888
                    M99
                    """);
            engine.load("""
                    O1000
                    G999
                    G65 P9060
                    M30
                    """);

            JsonArray diags = engine.getDiagnosticsJson(0, 50);
            assertEquals(2, diags.size());

            JsonObject mainDiag = diags.get(0).getAsJsonObject();
            assertEquals(2, mainDiag.get("line").getAsInt());
            assertEquals("BUFFER", mainDiag.get("source").getAsString());
            assertEquals("O1000", mainDiag.get("programId").getAsString());

            JsonObject memDiag = diags.get(1).getAsJsonObject();
            assertEquals(3, memDiag.get("line").getAsInt());
            assertEquals("MEMORY", memDiag.get("source").getAsString());
            assertEquals("O9060", memDiag.get("programId").getAsString());
            assertEquals(9060, memDiag.get("programNumber").getAsInt());

            List<String> target = engine.getProgramLines("O9060", 9060, "MEMORY", 3, 1);
            assertEquals(1, target.size());
            assertEquals("G888", target.get(0).trim());
        } finally {
            engine.close();
        }
    }

    @Test
    void lineCharRangeHandlesLfCrlfEmptyAndClamping() {
        assertArrayEquals(new int[]{0, 0}, GCodeViewerStage.lineCharRange("", 1));
        assertArrayEquals(new int[]{0, 0}, GCodeViewerStage.lineCharRange(null, 3));

        String lf = "O1000\nG21\nG0 X10";
        assertArrayEquals(new int[]{0, 5}, GCodeViewerStage.lineCharRange(lf, 1));
        assertArrayEquals(new int[]{6, 9}, GCodeViewerStage.lineCharRange(lf, 2));
        assertArrayEquals(new int[]{10, 16}, GCodeViewerStage.lineCharRange(lf, 3));
        assertArrayEquals(new int[]{10, 16}, GCodeViewerStage.lineCharRange(lf, 99));

        String crlf = "a\r\nbb\r\nccc";
        assertArrayEquals(new int[]{0, 1}, GCodeViewerStage.lineCharRange(crlf, 1));
        assertArrayEquals(new int[]{3, 5}, GCodeViewerStage.lineCharRange(crlf, 2));
        assertArrayEquals(new int[]{7, 10}, GCodeViewerStage.lineCharRange(crlf, 3));
    }

    @Test
    void parserRejectsOverflowingMacroIntegersAndDeepNesting() {
        GCodeTemplate tpl = new TemplateRegistry().get("fanuc-mill");
        assertNotNull(GCodeParser.parse(1, "#999999999999999 = 1", tpl, null).parseError);
        assertNotNull(GCodeParser.parse(2, "IF [#1 EQ 1] GOTO 999999999999999", tpl, null).parseError);
        assertNotNull(GCodeParser.parse(3, "WHILE [#1 EQ 1] DO999999999999999", tpl, null).parseError);
        assertNotNull(GCodeParser.parse(4, "END999999999999999", tpl, null).parseError);

        String deep = "[".repeat(80) + "1" + "]".repeat(80);
        assertThrows(IllegalArgumentException.class, () -> GCodeParser.evaluateExpression(deep, null));
        assertThrows(IllegalArgumentException.class, () -> GCodeParser.evaluateExpression("#999999999999999", null));
    }

    @Test
    void liveExecutionGuardsAgainstInfiniteGotoLoop() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.load("""
                    O1000
                    #100 = 1
                    N10 #100 = #100 + 1
                    IF [#100 GT 0] GOTO 10
                    M30
                    """);
            MachineState s = engine.stepToLine(5);
            assertEquals(MachineState.ControllerStatus.ALARM, s.status());
            assertTrue(s.alarmMessage().contains("infinite loop guard"));
        } finally {
            engine.close();
        }
    }

    @Test
    void mesh3DRejectsMalformedAndNonFiniteCoordinates() {
        String badStl = "solid x\nfacet normal 0 0 1\nouter loop\n"
                + "vertex NaN 0 0\nvertex 1 0 0\nvertex 0 1 0\n"
                + "endloop\nendfacet\nendsolid x\n";
        assertThrows(IllegalArgumentException.class,
                () -> Mesh3D.parseStl("bad", Mesh3D.Role.TARGET, badStl.getBytes(java.nio.charset.StandardCharsets.UTF_8), null));

        String badObj = "v abc 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n";
        assertThrows(IllegalArgumentException.class,
                () -> Mesh3D.parseObj("bad", Mesh3D.Role.TARGET, badObj, null));

        String badFaceObj = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 99999999999999 2 3\n";
        assertThrows(IllegalArgumentException.class,
                () -> Mesh3D.parseObj("bad", Mesh3D.Role.TARGET, badFaceObj, null));
    }
}
