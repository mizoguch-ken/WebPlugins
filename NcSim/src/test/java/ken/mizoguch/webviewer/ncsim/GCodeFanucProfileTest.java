package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GCodeFanucProfileTest {

    @Test
    void fanuc0mMemoryADifferencesAndCommonRanges() {
        NcSim gcode = new NcSim();
        try {
            assertTrue(gcode.useTemplate("fanuc-0m"));
            JsonObject res = JsonParser.parseString(gcode.load("""
                    G21 G90 G17
                    #100 = 12.0
                    #2001 = 50.0
                    #101 = #2001
                    #102 = #3980
                    #103 = #4203
                    #104 = #10001
                    G43 H1
                    G0 Z0
                    #105 = #5023
                    M30
                    """) ? gcode.executeProgram(null) : "{}").getAsJsonObject();

            assertEquals(0, res.get("errorCount").getAsInt());
            JsonObject common = res.getAsJsonObject("state")
                    .getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(50.0d, common.get("101").getAsDouble(), 1e-6);
            assertEquals(0.0d, common.get("102").getAsDouble(), 1e-6); // no #3980 on 0-M
            assertEquals(0.0d, common.get("103").getAsDouble(), 1e-6); // no #4203 on 0-M
            assertEquals(0.0d, common.get("104").getAsDouble(), 1e-6); // no 5-digit #10001 on 0-M
            assertEquals(50.0d, common.get("105").getAsDouble(), 1e-6); // Z MPos = 0 + H1(50)

            // Verify #150 is NOT a common variable on Fanuc 0-M (max #100-#149, #500-#531)
            assertFalse(FanucVariableMap.isCommonVariable(GCodeTemplate.SystemVariableProfile.FANUC_0M, 150));
            assertFalse(FanucVariableMap.isCommonVariable(GCodeTemplate.SystemVariableProfile.FANUC_0M, 550));
            assertTrue(FanucVariableMap.isCommonVariable(GCodeTemplate.SystemVariableProfile.FANUC_0M, 149));
            assertTrue(FanucVariableMap.isCommonVariable(GCodeTemplate.SystemVariableProfile.FANUC_0M, 531));
        } finally {
            gcode.close();
        }
    }

    @Test
    void fanuc0iMfMemoryCIndirectMacrosAndG54Dot1() {
        NcSim gcode = new NcSim();
        try {
            assertTrue(gcode.useTemplate("fanuc-mill"));
            assertTrue(gcode.load("""
                    G21 G90 G17
                    #1 = 1
                    #100 = #3980
                    #[2200 + #1] = 100.0
                    #[2000 + #1] = 0.25
                    #101 = #[11000 + #1]
                    #102 = #[10000 + #1]
                    #2601 = 5.0
                    #103 = #13001
                    #7001 = 25.0
                    G54.1 P1
                    #104 = #4014
                    #105 = #4130
                    #106 = #4203
                    G43 H1
                    G0 X#[7001 - 6900] Z0
                    #107 = #5021
                    #108 = #5023
                    M30
                    """));
            JsonObject res = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject();
            assertEquals(0, res.get("errorCount").getAsInt());
            JsonObject common = res.getAsJsonObject("state")
                    .getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(2.0d, common.get("100").getAsDouble(), 1e-6);    // #3980 == 2 (MEMORY_C)
            assertEquals(100.0d, common.get("101").getAsDouble(), 1e-6);  // #11001 mirrors H1 geom
            assertEquals(0.25d, common.get("102").getAsDouble(), 1e-6);   // #10001 mirrors H1 wear
            assertEquals(5.0d, common.get("103").getAsDouble(), 1e-6);    // #13001 mirrors D1 radius geom
            assertEquals(54.1d, common.get("104").getAsDouble(), 1e-6);   // #4014 == 54.1
            assertEquals(1.0d, common.get("105").getAsDouble(), 1e-6);    // #4130 == P1
            assertEquals(90.0d, common.get("106").getAsDouble(), 1e-6);   // #4203 == G90 executing modal
            assertEquals(125.0d, common.get("107").getAsDouble(), 1e-6);  // G54.1 P1 X(25) + target X(100)
            assertEquals(100.25d, common.get("108").getAsDouble(), 1e-6); // H1 geom(100) + wear(0.25)
        } finally {
            gcode.close();
        }
    }

    @Test
    void fanuc16i31ibAndLatheProfilesAndMemoryBOverride() {
        NcSim gcode = new NcSim();
        try {
            // 16i/18i/21i-M: #7001 works, #4203 NOT executing modal
            assertTrue(gcode.useTemplate("fanuc-16i18i-mill"));
            gcode.load("""
                    G90
                    #7001 = 10.0
                    #100 = #7001
                    #101 = #4203
                    M30
                    """);
            JsonObject c16 = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(10.0d, c16.get("100").getAsDouble(), 1e-6);
            assertEquals(0.0d, c16.get("101").getAsDouble(), 1e-6);

            // 30i/31i-B: #14001+ (G54.1 P1-P300), #98000+ extended common, #3980=2
            assertTrue(gcode.useTemplate("fanuc-31ib-mill"));
            gcode.load("""
                    #14021 = 77.5
                    #98000 = 123.4
                    #100 = #14021
                    #101 = #98000
                    #102 = #3980
                    M30
                    """);
            JsonObject c31 = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(77.5d, c31.get("100").getAsDouble(), 1e-6);
            assertEquals(123.4d, c31.get("101").getAsDouble(), 1e-6);
            assertEquals(2.0d, c31.get("102").getAsDouble(), 1e-6);

            // 31i-TB Lathe: T-series X/Z wear/geom (#2001, #2101, #2701, #2801, #15001, #16001) & axis indexing
            assertTrue(gcode.useTemplate("fanuc-31itb-lathe"));
            gcode.load("""
                    #2001 = 0.05
                    #2101 = -0.02
                    #2701 = 12.0
                    #2801 = -35.0
                    #100 = #15001
                    #101 = #16001
                    #102 = #10001
                    #103 = #11001
                    G0 X40 Z10
                    #104 = #5041
                    #105 = #5042
                    M30
                    """);
            JsonObject cLathe = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(12.0d, cLathe.get("100").getAsDouble(), 1e-6);
            assertEquals(-35.0d, cLathe.get("101").getAsDouble(), 1e-6);
            assertEquals(0.05d, cLathe.get("102").getAsDouble(), 1e-6);
            assertEquals(-0.02d, cLathe.get("103").getAsDouble(), 1e-6);
            assertEquals(20.0d, cLathe.get("104").getAsDouble(), 1e-6); // X radius = 40/2
            assertEquals(10.0d, cLathe.get("105").getAsDouble(), 1e-6); // Axis 2 on lathe = Z!

            // Custom template overriding ToolOffsetMemory to MEMORY_B
            assertTrue(gcode.registerTemplate("""
                    {
                      "id": "custom-fanuc-mem-b",
                      "extends": "fanuc-mill",
                      "toolOffsetMemory": "MEMORY_B"
                    }
                    """));
            assertTrue(gcode.useTemplate("custom-fanuc-mem-b"));
            gcode.load("""
                    #100 = #3980
                    #2001 = 0.1
                    #2201 = 40.0
                    #101 = #2601
                    M30
                    """);
            JsonObject cMemB = JsonParser.parseString(gcode.executeProgram(null)).getAsJsonObject()
                    .getAsJsonObject("state").getAsJsonObject("variables").getAsJsonObject("common");
            assertEquals(1.0d, cMemB.get("100").getAsDouble(), 1e-6); // #3980 == 1 (MEMORY_B)
            assertEquals(0.0d, cMemB.get("101").getAsDouble(), 1e-6); // D-code #2601 absent in MEMORY_B

            JsonArray profiles = JsonParser.parseString(gcode.listSystemVariableProfiles()).getAsJsonArray();
            assertEquals(GCodeTemplate.SystemVariableProfile.values().length, profiles.size());
        } finally {
            gcode.close();
        }
    }
}
