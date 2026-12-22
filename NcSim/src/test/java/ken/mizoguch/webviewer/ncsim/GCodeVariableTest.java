package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GCodeVariableTest {

    @Test
    void g65NestedLocalScopesCommonAndSystemVariables() {
        NcSim gcode = new NcSim();
        try {
            assertTrue(gcode.useTemplate("fanuc-mill"));
            assertTrue(gcode.load("""
                    G21 G90 G17 G54
                    #100 = 5.0
                    #5221 = 100.0
                    T2 M6
                    G65 P9000 A10 X20 Y30
                    #102 = #1
                    M30
                    O9000
                    #101 = #1
                    G0 X#24 Y#25 F450
                    G65 P9001 A99
                    #103 = #1
                    M99
                    O9001
                    #104 = #1
                    #105 = #4001
                    #106 = #4003
                    #107 = #4014
                    #108 = #4120
                    #109 = #5041
                    #110 = #5021
                    M99
                    """));

            // Step through until inside O9000
            gcode.step(5); // G21, #100, #5221, T2 M6, G65 P9000
            JsonObject varsDepth1 = JsonParser.parseString(gcode.getVariableState()).getAsJsonObject();
            assertEquals(1, varsDepth1.get("localScopeDepth").getAsInt());
            assertEquals(10.0d, varsDepth1.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);
            assertEquals(20.0d, varsDepth1.getAsJsonObject("local").get("24").getAsDouble(), 1e-6);
            assertEquals(30.0d, varsDepth1.getAsJsonObject("local").get("25").getAsDouble(), 1e-6);

            // Step into O9001 (depth 2): #1=99, #103 not yet set
            gcode.step(3); // #101=#1, G0 X#24 Y#25 F450, G65 P9001
            JsonObject varsDepth2 = JsonParser.parseString(gcode.getVariableState()).getAsJsonObject();
            assertEquals(2, varsDepth2.get("localScopeDepth").getAsInt());
            assertEquals(99.0d, varsDepth2.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);

            // stepBack returns to depth 1 (#1 restored to 10.0!)
            gcode.stepBack();
            JsonObject backVars = JsonParser.parseString(gcode.getVariableState()).getAsJsonObject();
            assertEquals(1, backVars.get("localScopeDepth").getAsInt());
            assertEquals(10.0d, backVars.getAsJsonObject("local").get("1").getAsDouble(), 1e-6);

            // Run to completion via seekProgress(1.0)
            gcode.seekProgress(1.0d);
            JsonObject endVars = JsonParser.parseString(gcode.getVariableState()).getAsJsonObject();
            JsonObject common = endVars.getAsJsonObject("common");
            assertEquals(10.0d, common.get("101").getAsDouble(), 1e-6);
            assertFalse(common.has("102")); // outer scope #1 was vacant (#0)
            assertEquals(10.0d, common.get("103").getAsDouble(), 1e-6); // O9000 #1 preserved after O9001 M99
            assertEquals(99.0d, common.get("104").getAsDouble(), 1e-6); // O9001 received A99
            assertEquals(0.0d, common.get("105").getAsDouble(), 1e-6);  // #4001 -> G0
            assertEquals(90.0d, common.get("106").getAsDouble(), 1e-6); // #4003 -> G90
            assertEquals(54.0d, common.get("107").getAsDouble(), 1e-6); // #4014 -> G54
            assertEquals(2.0d, common.get("108").getAsDouble(), 1e-6);  // #4120 -> T2
            assertEquals(20.0d, common.get("109").getAsDouble(), 1e-6); // #5041 -> WPos X = 20
            assertEquals(120.0d, common.get("110").getAsDouble(), 1e-6);// #5021 -> MPos X = 100 + 20 = 120

            // Inspect per-step trace & diffs
            JsonArray trace = JsonParser.parseString(gcode.getStepTrace(0, 50)).getAsJsonArray();
            assertTrue(trace.size() >= 10);
            JsonObject assignStep = JsonParser.parseString(gcode.getStepState(1)).getAsJsonObject();
            assertEquals(5.0d, assignStep.getAsJsonObject("changed").getAsJsonObject("100").get("after").getAsDouble(), 1e-6);
        } finally {
            gcode.close();
        }
    }

    @Test
    void macroAlarm3000AndSeekRestoresVariables() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.load("""
                    #100 = 12.5
                    G1 X10 F500
                    #100 = 25.0
                    G1 X20 F500
                    M30
                    """);

            double dur = engine.totalDurationSec();
            engine.seekTime(dur * 0.25d);
            assertEquals(12.5d, engine.getVariables().get(100), 1e-6);

            engine.seekTime(dur * 0.85d);
            assertEquals(25.0d, engine.getVariables().get(100), 1e-6);

            engine.load("#3000 = 101");
            engine.step();
            assertEquals(MachineState.ControllerStatus.ALARM, engine.getStateSnapshot().status());
        } finally {
            engine.close();
        }
    }

    @Test
    void undefinedVariablesDefaultToVacantHashZero() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            MachineState initial = engine.getStateSnapshot();
            assertTrue(initial.isVariableVacant(0));
            assertTrue(initial.isVariableVacant(1));
            assertTrue(initial.isVariableVacant(100));

            engine.load("""
                    G21 G90 G17 G54
                    #0 = 99
                    IF [#100 EQ #0] GOTO 10
                    #110 = 1
                    N10 IF [#100 EQ 0] GOTO 20
                    #111 = 1
                    N20 IF [#100 NE #0] GOTO 30
                    #112 = 1
                    N30 IF [#100 NE 0] GOTO 40
                    #113 = 1
                    N40 #100 = 0
                    IF [#100 EQ 0] GOTO 50
                    #114 = 1
                    N50 IF [#100 EQ #0] GOTO 60
                    #115 = 1
                    N60 IF [#100 NE #0] GOTO 70
                    #116 = 1
                    N70 IF [#0 LT 5] GOTO 80
                    #117 = 1
                    N80 IF [#0 GE 0] GOTO 90
                    #118 = 1
                    N90 #105 = #0 + 7.5
                    #100 = #0
                    #106 = #100 * 3
                    G0 X10 Y20 Z30
                    G65 P9000 X50
                    M30
                    O9000
                    G0 X#24 Y#25 Z#26
                    M99
                    """);

            engine.seekProgress(1.0d);
            MachineState end = engine.getStateSnapshot();

            // #0 remains read-only vacant
            assertTrue(end.isVariableVacant(0));

            // Conditional branch assertions
            assertFalse(end.commonVariables().containsKey(110)); // #100 EQ #0 was true
            assertEquals(1.0d, end.commonVariables().get(111), 1e-6); // #100 EQ 0 was false
            assertEquals(1.0d, end.commonVariables().get(112), 1e-6); // #100 NE #0 was false
            assertFalse(end.commonVariables().containsKey(113)); // #100 NE 0 was true
            assertFalse(end.commonVariables().containsKey(114)); // after #100=0: EQ 0 was true
            assertEquals(1.0d, end.commonVariables().get(115), 1e-6); // after #100=0: EQ #0 was false
            assertFalse(end.commonVariables().containsKey(116)); // after #100=0: NE #0 was true
            assertFalse(end.commonVariables().containsKey(117)); // #0 LT 5 was true
            assertFalse(end.commonVariables().containsKey(118)); // #0 GE 0 was true

            // #100 = #0 clears back to vacant
            assertTrue(end.isVariableVacant(100));
            assertFalse(end.commonVariables().containsKey(100));

            // Arithmetic coerces #0 to 0.0 (result is defined numeric)
            assertEquals(7.5d, end.commonVariables().get(105), 1e-6);
            assertTrue(end.commonVariables().containsKey(106));
            assertEquals(0.0d, end.commonVariables().get(106), 1e-6);

            // Vacant word addresses Y#25 Z#26 are omitted (do not command Y0 Z0)
            assertEquals(50.0d, end.wx(), 1e-6);
            assertEquals(20.0d, end.wy(), 1e-6);
            assertEquals(30.0d, end.wz(), 1e-6);
        } finally {
            engine.close();
        }
    }
}
