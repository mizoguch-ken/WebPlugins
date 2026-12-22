package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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

class GCodeCuttingTest {

    @Test
    void boxMillingToolProfilesAndCollisions(@TempDir Path webDir) {
        NcSim gcode = new NcSim();
        gcode.initialize(new MockHost(webDir));
        try {
            assertTrue(gcode.useTemplate("iso-mill"));
            assertTrue(gcode.setTool(1, """
                    { "diameter": 10.0, "type": "FLAT", "lengthOffset": 0.0 }
                    """));
            assertTrue(gcode.setTool(2, """
                    { "diameter": 8.0, "type": "BALL", "lengthOffset": 0.0 }
                    """));
            assertTrue(gcode.setTool(3, """
                    { "diameter": 6.0, "type": "DRILL", "tipAngleDeg": 118.0, "lengthOffset": 0.0 }
                    """));
            assertTrue(gcode.setStock("""
                    { "shape": "BOX", "width": 100, "depth": 80, "height": 20, "origin": "TOP_CENTER", "resolution": 80 }
                    """));
            assertTrue(gcode.addModel("""
                    {
                      "name": "clamp-1",
                      "role": "FIXTURE",
                      "shape": "BOX",
                      "width": 20,
                      "depth": 20,
                      "height": 15,
                      "position": [35, 0, 7.5]
                    }
                    """));

            assertTrue(gcode.load("""
                    G21 G90 G17
                    T1 M6
                    M3 S10000
                    G0 X-20 Y0 Z10
                    G1 Z-4 F300
                    G1 X0 Y0 F800
                    T2 M6
                    G0 X0 Y20 Z10
                    G1 Z-3 F300
                    G1 X15 Y20 F600
                    T3 M6
                    G0 X-30 Y-20 Z5
                    G1 Z-8 F200
                    G0 X35 Y0 Z2
                    M5
                    G1 X-10 Y-10 Z-2 F400
                    M30
                    """));

            JsonObject summary = JsonParser.parseString(gcode.simulateCutting()).getAsJsonObject();
            assertTrue(summary.get("configured").getAsBoolean());
            assertTrue(summary.get("removedVolumeMm3").getAsDouble() > 500.0d);
            assertTrue(summary.get("removedPercent").getAsDouble() > 0.1d);
            // Rapid into fixture + spindle-off cut both detected
            assertTrue(summary.get("fixtureCollisionCount").getAsInt() >= 1);
            assertTrue(summary.get("spindleOffCutCount").getAsInt() >= 1);

            // Heightmap export
            JsonObject hm = JsonParser.parseString(gcode.getWorkpieceHeightmap(32)).getAsJsonObject();
            assertEquals("HEIGHTFIELD", hm.get("mode").getAsString());
            assertTrue(hm.get("heights").getAsJsonArray().size() > 0);

            // Rapid collision check
            assertTrue(gcode.load("""
                    G21 G90
                    M3 S5000
                    G0 X0 Y0 Z-5
                    M30
                    """));
            JsonObject rapidSummary = JsonParser.parseString(gcode.simulateCutting()).getAsJsonObject();
            assertTrue(rapidSummary.get("rapidCollisionCount").getAsInt() >= 1);

            // Seek backward resets and re-cuts accurately
            gcode.resetStock();
            assertEquals(0.0d,
                    JsonParser.parseString(gcode.getWorkpieceSummary()).getAsJsonObject()
                            .get("removedVolumeMm3").getAsDouble(), 1e-6);
            gcode.seekProgress(1.0d);
            assertTrue(JsonParser.parseString(gcode.getWorkpieceSummary()).getAsJsonObject()
                    .get("removedVolumeMm3").getAsDouble() > 0.0d);
        } finally {
            gcode.close();
        }
    }

    @Test
    void importStlAndObjModelsCutAndExportStl(@TempDir Path webDir) throws Exception {
        NcSim gcode = new NcSim();
        gcode.initialize(new MockHost(webDir));
        try {
            assertTrue(gcode.useTemplate("iso-mill"));
            assertTrue(gcode.setTool(1, """
                    { "diameter": 8.0, "type": "FLAT" }
                    """));

            // 1. ASCII STL stock box exported from Mesh3D
            Mesh3D box = Mesh3D.createBox("ascii-box", Mesh3D.Role.STOCK, 60.0d, 60.0d, 15.0d, null);
            Path stlFile = webDir.resolve("models/stock_ascii.stl");
            Files.createDirectories(stlFile.getParent());
            Files.writeString(stlFile, box.toAsciiStl("ascii-box"));

            assertTrue(gcode.loadStockFile("models/stock_ascii.stl",
                    """
                    { "align": "TOP_AT_Z0", "resolution": 48 }
                    """));

            // 2. Binary STL fixture
            byte[] binStl = buildSingleTriangleBinaryStl();
            Mesh3D parsedBin = Mesh3D.parseStl("bin", Mesh3D.Role.FIXTURE, binStl, null);
            assertEquals(1, parsedBin.triangleCount());

            // 3. OBJ target model placement
            Path objFile = webDir.resolve("models/target.obj");
            Files.writeString(objFile, """
                    v -10 -10 0
                    v  10 -10 0
                    v  10  10 0
                    v -10  10 0
                    v -10 -10 -5
                    v  10 -10 -5
                    v  10  10 -5
                    v -10  10 -5
                    f 1 2 3 4
                    f 5 8 7 6
                    """);
            assertTrue(gcode.loadModelFile("models/target.obj",
                    """
                    { "name": "target-part", "role": "TARGET", "position": [0, 0, 0] }
                    """));
            JsonArray models = JsonParser.parseString(gcode.listModels()).getAsJsonArray();
            assertEquals(1, models.size());

            // Cut pocket into imported STL stock
            assertTrue(gcode.load("""
                    G21 G90
                    T1 M6 M3 S8000
                    G0 X-15 Y0 Z5
                    G1 Z-5 F300
                    G1 X15 Y0 F600
                    G0 Z10
                    M5 M30
                    """));
            JsonObject cut = JsonParser.parseString(gcode.simulateCutting()).getAsJsonObject();
            assertTrue(cut.get("removedVolumeMm3").getAsDouble() > 500.0d);

            // Export cut STL inside sandbox & reject traversal outside sandbox
            assertTrue(gcode.exportCutStl("out/cut_result.stl"));
            String exportedStl = Files.readString(webDir.resolve("out/cut_result.stl"));
            assertTrue(exportedStl.startsWith("solid "));
            assertTrue(exportedStl.contains("facet normal"));
            assertFalse(gcode.exportCutStl("../escape.stl"));
        } finally {
            gcode.close();
        }
    }

    @Test
    void latheTurningMaterialRemoval(@TempDir Path webDir) {
        NcSim gcode = new NcSim();
        gcode.initialize(new MockHost(webDir));
        try {
            assertTrue(gcode.useTemplate("iso-lathe"));
            assertTrue(gcode.setStock("""
                    { "shape": "CYLINDER", "minZ": -80, "maxZ": 0, "diameter": 50, "resolution": 160 }
                    """));
            assertTrue(gcode.load("""
                    G21 G90 G18
                    T1 M3 S1200
                    G0 X52 Z2
                    G0 X30 Z2
                    G1 Z-40 F200
                    G0 X55 Z10
                    M5 M30
                    """));

            JsonObject summary = JsonParser.parseString(gcode.simulateCutting()).getAsJsonObject();
            assertEquals("LATHE_PROFILE", summary.get("mode").getAsString());
            // Turning OD 50 -> OD 30 over Z [-40..0] removes pi*(25^2 - 15^2)*40 = 50265.48 mm^3
            double removed = summary.get("removedVolumeMm3").getAsDouble();
            assertEquals(Math.PI * (25.0d * 25.0d - 15.0d * 15.0d) * 40.0d, removed, 1500.0d);
        } finally {
            gcode.close();
        }
    }

    private static byte[] buildSingleTriangleBinaryStl() {
        ByteBuffer buf = ByteBuffer.allocate(84 + 50).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(80);
        buf.putInt(1);
        buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(1f); // normal
        buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(0f);
        buf.putFloat(10f); buf.putFloat(0f); buf.putFloat(0f);
        buf.putFloat(0f); buf.putFloat(10f); buf.putFloat(0f);
        buf.putShort((short) 0);
        return buf.array();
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
