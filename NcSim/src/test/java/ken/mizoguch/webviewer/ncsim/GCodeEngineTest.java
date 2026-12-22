package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GCodeEngineTest {

    @Test
    void isoMillArcsOffsetsCannedCyclesAndSeeking() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("iso-mill"));
            engine.load("""
                    G21 G90 G17 G54
                    T1 M6
                    G43 H1
                    G0 X0 Y0 Z5
                    G1 Z0 F300
                    G1 X10 Y0 F600
                    G3 X10 Y10 I0 J5
                    G2 X0 Y10 R5
                    G0 Z5
                    G81 X20 Y20 Z-10 R2 F200
                    G80
                    G49
                    M30
                    """);

            JsonObject summary = engine.analyze();
            assertEquals(0, summary.get("errorCount").getAsInt());
            assertTrue(summary.get("segmentCount").getAsInt() >= 8);
            assertTrue(summary.get("estimatedDurationSec").getAsDouble() > 1.0d);

            // Step through first blocks
            MachineState s1 = engine.step(5);
            assertEquals(0.0d, s1.wx(), 1e-6);
            assertEquals(0.0d, s1.wy(), 1e-6);

            // Seek to 50% and 100%
            double totalDur = engine.totalDurationSec();
            MachineState mid = engine.seekTime(totalDur * 0.5d);
            assertEquals(totalDur * 0.5d, mid.elapsedTimeSec(), 1e-6);

            MachineState end = engine.seekProgress(1.0d);
            assertEquals(MachineState.ControllerStatus.END, end.status());
            assertEquals(20.0d, end.wx(), 1e-6);
            assertEquals(20.0d, end.wy(), 1e-6);
            assertEquals(5.0d, end.wz(), 1e-6);
        } finally {
            engine.close();
        }
    }

    @Test
    void fanucMacrosSubprogramsAndLoopGuard() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("fanuc-mill"));
            engine.load("""
                    O1000
                    #100 = 0
                    #101 = [10 + SQRT[16]]
                    G90 G0 X0 Y0
                    WHILE [#100 LT 3] DO1
                    M98 P2000
                    #100 = [#100 + 1]
                    END1
                    M30
                    O2000
                    G91 G1 X[#101] F500
                    M99
                    """);

            JsonObject summary = engine.analyze();
            assertEquals(0, summary.get("errorCount").getAsInt());
            MachineState end = engine.seekProgress(1.0d);
            // 3 iterations * 14mm = 42mm
            assertEquals(42.0d, end.wx(), 1e-6);

            // Infinite loop guard
            engine.load("""
                    #1 = 1
                    WHILE [#1 EQ 1] DO1
                    G0 X1
                    END1
                    """);
            JsonObject loopSummary = engine.analyze();
            assertTrue(loopSummary.get("errorCount").getAsInt() > 0);
        } finally {
            engine.close();
        }
    }

    @Test
    void latheDiameterModeAndZxArcs() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("iso-lathe"));
            engine.load("""
                    G21 G90 G18
                    G0 X40 Z5
                    G1 Z0 F200
                    G1 X60 Z-10
                    G8
                    G0 X50 Z0
                    M30
                    """);

            JsonObject summary = engine.analyze();
            assertEquals(0, summary.get("errorCount").getAsInt());
            JsonArray segs = engine.getSegmentsJson(0, -1, false);
            // First G0 X40 in diameter mode moves machine/work radius X to 20
            JsonObject firstEnd = segs.get(0).getAsJsonObject().getAsJsonObject("end");
            assertEquals(20.0d, firstEnd.get("x").getAsDouble(), 1e-6);
            // After G8 (radius mode), X50 moves to 50
            JsonObject lastEnd = segs.get(segs.size() - 1).getAsJsonObject().getAsJsonObject("end");
            assertEquals(50.0d, lastEnd.get("x").getAsDouble(), 1e-6);
        } finally {
            engine.close();
        }
    }

    @Test
    void marlin3dPrinterExtrusionAndThermal() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("marlin-fdm"));
            engine.load("""
                    M104 S205
                    M140 S60
                    M109 S205
                    G28
                    G92 E0
                    M82
                    G1 X10 Y10 Z0.2 F1800
                    G1 X50 Y10 E4.5 F1200
                    M106 S200
                    M83
                    G1 X50 Y50 E3.0 F1200
                    M107
                    M84
                    """);

            JsonObject summary = engine.analyze();
            assertEquals(0, summary.get("errorCount").getAsInt());
            assertEquals(7.5d, summary.get("totalFilamentMm").getAsDouble(), 1e-6);

            JsonArray segs = engine.getSegmentsJson(0, -1, false);
            boolean hasExtrude = false;
            for (int i = 0; i < segs.size(); i++) {
                if ("EXTRUDE".equals(segs.get(i).getAsJsonObject().get("type").getAsString())) {
                    hasExtrude = true;
                }
            }
            assertTrue(hasExtrude);

            MachineState end = engine.seekProgress(1.0d);
            assertEquals(205.0d, end.hotendTargetC(), 1e-6);
            assertEquals(60.0d, end.bedTargetC(), 1e-6);
            assertEquals(0, end.fanSpeed());
        } finally {
            engine.close();
        }
    }

    @Test
    void grblLaserModeAndSoftLimitAlarm() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("grbl-laser"));
            engine.load("""
                    G21 G90
                    M3 S500
                    G0 X10 Y10
                    G1 X50 Y10 F1000
                    M5
                    """);

            JsonArray segs = engine.getSegmentsJson(0, -1, false);
            assertEquals("RAPID", segs.get(0).getAsJsonObject().get("type").getAsString());
            assertEquals(0.0d, segs.get(0).getAsJsonObject().get("laserPower").getAsDouble(), 1e-6);
            assertEquals("LASER_CUT", segs.get(1).getAsJsonObject().get("type").getAsString());
            assertEquals(0.5d, segs.get(1).getAsJsonObject().get("laserPower").getAsDouble(), 1e-6);

            // Soft limit violation
            engine.load("G0 X999 Y10");
            JsonObject bad = engine.analyze();
            assertTrue(bad.get("errorCount").getAsInt() > 0);
        } finally {
            engine.close();
        }
    }
}
