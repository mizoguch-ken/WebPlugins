package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GCodeControllerTest {

    @Test
    void grblInteractiveCommandsAndBuffer() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("grbl-mill"));

            assertEquals("ok", engine.sendCommand("$H"));
            assertEquals("ok", engine.sendCommand("G21 G90"));
            assertEquals("ok", engine.sendCommand("G1 X10 Y20 F600"));

            String status = engine.sendCommand("?");
            assertTrue(status.startsWith("<Idle|"));
            assertTrue(status.contains("WPos:10.000,20.000,0.000"));

            String gc = engine.sendCommand("$G");
            assertTrue(gc.contains("[GC:G1"));
            assertTrue(gc.endsWith("ok"));

            String settings = engine.sendCommand("$$");
            assertTrue(settings.contains("$20=1"));

            // Trigger soft limit alarm (X=500 > 300)
            String alarm = engine.sendCommand("G0 X500");
            assertEquals("ALARM:2", alarm);
            assertEquals(MachineState.ControllerStatus.ALARM, engine.getStateSnapshot().status());

            // G-code locked out during alarm
            assertEquals("error:9", engine.sendCommand("G0 X5"));

            // Unlock with $X
            assertTrue(engine.sendCommand("$X").endsWith("ok"));
            assertEquals(MachineState.ControllerStatus.IDLE, engine.getStateSnapshot().status());

            // Feed hold & cycle start
            engine.sendCommand("!");
            assertEquals(MachineState.ControllerStatus.HOLD, engine.getStateSnapshot().status());
            engine.sendCommand("~");
            assertEquals(MachineState.ControllerStatus.IDLE, engine.getStateSnapshot().status());

            // Buffer checks
            assertTrue(engine.availableResponses() > 0);
            assertNotNull(engine.readResponseLine());
            assertFalse(engine.readAllResponses().isEmpty());
            assertEquals(0, engine.availableResponses());

            // Soft reset
            assertTrue(engine.sendCommand("\u0018").startsWith("Grbl"));
        } finally {
            engine.close();
        }
    }

    @Test
    void marlinAndIsoBatchCommands() {
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), null);
        try {
            assertTrue(engine.useTemplate("marlin-fdm"));
            JsonArray resps = engine.sendBatch("""
                    M104 S210
                    M140 S65
                    G0 X15 Y25 Z0.4
                    M105
                    M114
                    """);
            assertEquals(5, resps.size());
            assertEquals("ok", resps.get(0).getAsString());
            assertTrue(resps.get(3).getAsString().contains("T:210.0 /210.0 B:65.0 /65.0"));
            assertTrue(resps.get(4).getAsString().contains("X:15.000 Y:25.000 Z:0.400"));

            assertTrue(engine.useTemplate("iso-mill"));
            assertEquals("OK", engine.sendCommand("G0 X10 Y10"));
        } finally {
            engine.close();
        }
    }

    @Test
    void realtimePlaybackCompletesAndNotifies() throws InterruptedException {
        CountDownLatch completed = new CountDownLatch(1);
        GCodeEngine engine = new GCodeEngine(new TemplateRegistry(), new GCodeEngine.EngineListener() {
            @Override
            public void onComplete(JsonObject summary) {
                completed.countDown();
            }
        });
        try {
            engine.load("""
                    G21 G90
                    G1 X10 F600
                    G1 Y10 F600
                    """);
            assertTrue(engine.setSpeedMultiplier(100.0d));
            assertTrue(engine.play());
            assertTrue(completed.await(5, TimeUnit.SECONDS), "Playback should complete promptly at 100x");
            assertFalse(engine.isPlaying());
            assertEquals(MachineState.ControllerStatus.END, engine.getStateSnapshot().status());
            assertEquals(10.0d, engine.getStateSnapshot().wx(), 1e-6);
            assertEquals(10.0d, engine.getStateSnapshot().wy(), 1e-6);
        } finally {
            engine.close();
        }
    }
}
