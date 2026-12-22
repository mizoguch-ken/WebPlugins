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

class GCodeTemplateTest {

    @Test
    void builtInTemplatesPresentAndConfigured() {
        TemplateRegistry reg = new TemplateRegistry();
        List<GCodeTemplate> all = reg.listAll();
        assertEquals(TemplateRegistry.BUILT_IN_COUNT, all.size());

        GCodeTemplate isoMill = reg.get("iso-mill");
        assertNotNull(isoMill);
        assertEquals(GCodeTemplate.MachineType.MILL, isoMill.machineType());
        assertEquals(GCodeTemplate.Dialect.ISO, isoMill.dialect());
        assertEquals(List.of("X", "Y", "Z"), isoMill.axes());

        GCodeTemplate fanuc = reg.get("fanuc-mill");
        assertNotNull(fanuc);
        assertTrue(fanuc.enableMacros());
        assertTrue(fanuc.axes().contains("A"));

        GCodeTemplate grbl = reg.get("grbl-mill");
        assertNotNull(grbl);
        assertEquals(GCodeTemplate.ResponseProtocol.GRBL, grbl.responseProtocol());
        assertTrue(grbl.softLimitsEnabled());

        GCodeTemplate lathe = reg.get("iso-lathe");
        assertNotNull(lathe);
        assertEquals(GCodeTemplate.MachineType.LATHE, lathe.machineType());
        assertEquals(GCodeTemplate.Plane.ZX, lathe.defaultPlane());
        assertTrue(lathe.diameterMode());

        GCodeTemplate marlin = reg.get("marlin-fdm");
        assertNotNull(marlin);
        assertEquals(GCodeTemplate.MachineType.PRINTER_3D, marlin.machineType());
        assertEquals(GCodeTemplate.ResponseProtocol.MARLIN, marlin.responseProtocol());
        assertTrue(marlin.axes().contains("E"));

        GCodeTemplate laser = reg.get("grbl-laser");
        assertNotNull(laser);
        assertEquals(GCodeTemplate.MachineType.LASER, laser.machineType());
        assertTrue(laser.laserMode());

        // Verify all 16 newly added templates
        String[] newIds = {
            "mitsubishi-mill", "okuma-mill", "mazak-mill", "haas-vf",
            "siemens-840d", "heidenhain-tnc", "linuxcnc-mill", "mach3-mill",
            "grblhal-mill", "pcb-mill", "cnc-router", "fanuc-lathe",
            "klipper-fdm", "reprap-fdm", "plasma-cnc", "pen-plotter",
            "fanuc-0m", "fanuc-16i18i-mill", "fanuc-31ib-mill", "fanuc-15i-mill", "fanuc-31itb-lathe"
        };
        for (String id : newIds) {
            GCodeTemplate tpl = reg.get(id);
            assertNotNull(tpl, "Missing built-in template: " + id);
            assertTrue(tpl.builtIn(), "Should be built-in: " + id);
            assertFalse(tpl.toolTable().isEmpty(), "Expected default tools for: " + id);
        }
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_0M, reg.get("fanuc-0m").systemVariableProfile());
        assertEquals(GCodeTemplate.ToolOffsetMemory.MEMORY_A, reg.get("fanuc-0m").toolOffsetMemory());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_16I_18I_21I_M,
                reg.get("fanuc-16i18i-mill").systemVariableProfile());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_30I_31I_B,
                reg.get("fanuc-31ib-mill").systemVariableProfile());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_15I_M,
                reg.get("fanuc-15i-mill").systemVariableProfile());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_31I_TB,
                reg.get("fanuc-31itb-lathe").systemVariableProfile());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_0I_MF,
                reg.get("fanuc-mill").systemVariableProfile());
        assertEquals(GCodeTemplate.SystemVariableProfile.FANUC_0I_TF,
                reg.get("fanuc-lathe").systemVariableProfile());
        assertEquals(GCodeTemplate.Dialect.MITSUBISHI, reg.get("mitsubishi-mill").dialect());
        assertEquals(GCodeTemplate.Dialect.OKUMA, reg.get("okuma-mill").dialect());
        assertEquals(GCodeTemplate.Dialect.MAZAK, reg.get("mazak-mill").dialect());
        assertEquals(GCodeTemplate.Dialect.HAAS, reg.get("haas-vf").dialect());
        assertEquals(GCodeTemplate.Dialect.SIEMENS, reg.get("siemens-840d").dialect());
        assertEquals(GCodeTemplate.Dialect.HEIDENHAIN, reg.get("heidenhain-tnc").dialect());
        assertEquals(GCodeTemplate.Dialect.LINUXCNC, reg.get("linuxcnc-mill").dialect());
        assertEquals(GCodeTemplate.Dialect.MACH3, reg.get("mach3-mill").dialect());
        assertEquals(GCodeTemplate.MachineType.ROUTER, reg.get("cnc-router").machineType());
        assertEquals(GCodeTemplate.MachineType.LATHE, reg.get("fanuc-lathe").machineType());
        assertTrue(reg.get("fanuc-lathe").diameterMode());
        assertEquals(GCodeTemplate.Dialect.KLIPPER, reg.get("klipper-fdm").dialect());
        assertEquals(GCodeTemplate.Dialect.REPRAP, reg.get("reprap-fdm").dialect());
        assertEquals(GCodeTemplate.MachineType.PLASMA, reg.get("plasma-cnc").machineType());
        assertEquals(GCodeTemplate.MachineType.PLOTTER, reg.get("pen-plotter").machineType());
    }

    @Test
    void customTemplateInheritanceAliasesAndProtection() {
        TemplateRegistry reg = new TemplateRegistry();
        JsonObject custom = JsonParser.parseString("""
                {
                  "id": "custom-mill-1",
                  "extends": "fanuc-mill",
                  "name": "My Custom Mill",
                  "rapidFeedMmPerMin": 9000,
                  "limits": {
                    "X": { "min": -100, "max": 100 }
                  },
                  "codeAliases": {
                    "G100": "G0"
                  },
                  "customMCodes": {
                    "M200": { "pause": false, "dwellSec": 0.25, "message": "Air blast" }
                  }
                }
                """).getAsJsonObject();

        GCodeTemplate registered = reg.registerCustom(custom);
        assertFalse(registered.builtIn());
        assertEquals("fanuc-mill", registered.extendsId());
        assertEquals(9000.0d, registered.rapidFeedMmPerMin(), 1e-6);
        assertEquals(-100.0d, registered.limits().get("X").min(), 1e-6);
        assertEquals("G0", registered.codeAliases().get("G100"));
        assertEquals(0.25d, registered.customMCodes().get(200).dwellSec(), 1e-6);
        assertTrue(registered.enableMacros());

        assertThrows(IllegalArgumentException.class, () -> reg.removeCustom("iso-mill"));
        assertThrows(IllegalArgumentException.class, () -> {
            JsonObject bad = JsonParser.parseString("""
                    { "id": "bad id!", "limits": { "X": { "min": 10, "max": 5 } } }
                    """).getAsJsonObject();
            reg.registerCustom(bad);
        });
        assertThrows(IllegalArgumentException.class, () -> {
            JsonObject badLim = JsonParser.parseString("""
                    { "id": "bad-limit", "limits": { "X": { "min": 50, "max": 10 } } }
                    """).getAsJsonObject();
            reg.registerCustom(badLim);
        });

        assertTrue(reg.removeCustom("custom-mill-1"));
        assertNull(reg.get("custom-mill-1"));
    }

    @Test
    void saveAndLoadCustomTemplateFileInSandbox(@TempDir Path webDir) throws Exception {
        NcSim plugin = new NcSim();
        plugin.initialize(new MockHost(webDir));
        try {
            assertTrue(plugin.registerTemplate("""
                    {
                      "id": "saved-tpl",
                      "extends": "iso-mill",
                      "name": "Saved Template",
                      "defaultFeedMmPerMin": 777
                    }
                    """));
            assertTrue(plugin.saveTemplateFile("templates/saved-tpl.json", "saved-tpl"));
            assertTrue(Files.isRegularFile(webDir.resolve("templates/saved-tpl.json")));

            assertTrue(plugin.removeTemplate("saved-tpl"));
            assertNull(plugin.getTemplate("saved-tpl"));

            assertTrue(plugin.loadTemplateFile("templates/saved-tpl.json"));
            JsonObject loaded = JsonParser.parseString(plugin.getTemplate("saved-tpl")).getAsJsonObject();
            assertEquals("Saved Template", loaded.get("name").getAsString());
            assertEquals(777.0d, loaded.get("defaultFeedMmPerMin").getAsDouble(), 1e-6);

            JsonArray list = JsonParser.parseString(plugin.listTemplates()).getAsJsonArray();
            assertEquals(TemplateRegistry.BUILT_IN_COUNT + 1, list.size());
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
