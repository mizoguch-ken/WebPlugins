package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolSpec;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolType;

/**
 * Immutable catalog of standard built-in cutting/process tool presets.
 */
public final class ToolPresets {

    public record ToolPreset(String id, String category, ToolSpec spec) {

        public JsonObject toJsonObject() {
            JsonObject obj = spec.toJsonObject();
            obj.addProperty("id", id);
            obj.addProperty("category", category);
            return obj;
        }
    }

    private static final Map<String, ToolPreset> PRESETS;
    private static final List<ToolPreset> PRESET_LIST;

    static {
        Map<String, ToolPreset> map = new LinkedHashMap<>();
        register(map, "flat-2mm", "endmill",
                new ToolSpec(0.0d, 2.0d, "2mm 2-Flute Flat Endmill", ToolType.FLAT, 180.0d, 8.0d,
                        0.0d, 2, 4.0d, 45.0d, "#3B82F6"));
        register(map, "flat-3mm", "endmill",
                new ToolSpec(0.0d, 3.0d, "3mm 2-Flute Flat Endmill", ToolType.FLAT, 180.0d, 12.0d,
                        0.0d, 2, 6.0d, 50.0d, "#2563EB"));
        register(map, "flat-6mm", "endmill",
                new ToolSpec(0.0d, 6.0d, "6mm 4-Flute Flat Endmill", ToolType.FLAT, 180.0d, 18.0d,
                        0.0d, 4, 6.0d, 57.0d, "#0EA5E9"));
        register(map, "flat-10mm", "endmill",
                new ToolSpec(0.0d, 10.0d, "10mm 4-Flute Flat Endmill", ToolType.FLAT, 180.0d, 25.0d,
                        0.0d, 4, 10.0d, 72.0d, "#0284C7"));
        register(map, "flat-12mm", "endmill",
                new ToolSpec(0.0d, 12.0d, "12mm 4-Flute Flat Endmill", ToolType.FLAT, 180.0d, 32.0d,
                        0.0d, 4, 12.0d, 83.0d, "#0369A1"));

        register(map, "ball-3mm", "ballnose",
                new ToolSpec(0.0d, 3.0d, "3mm 2-Flute Ball Endmill", ToolType.BALL, 180.0d, 10.0d,
                        1.5d, 2, 6.0d, 50.0d, "#10B981"));
        register(map, "ball-6mm", "ballnose",
                new ToolSpec(0.0d, 6.0d, "6mm 2-Flute Ball Endmill", ToolType.BALL, 180.0d, 15.0d,
                        3.0d, 2, 6.0d, 57.0d, "#059669"));

        register(map, "bullnose-6mm-r1", "bullnose",
                new ToolSpec(0.0d, 6.0d, "6mm R1.0 Bullnose Endmill", ToolType.BULLNOSE, 180.0d, 18.0d,
                        1.0d, 4, 6.0d, 57.0d, "#14B8A6"));
        register(map, "bullnose-10mm-r1.5", "bullnose",
                new ToolSpec(0.0d, 10.0d, "10mm R1.5 Bullnose Endmill", ToolType.BULLNOSE, 180.0d, 25.0d,
                        1.5d, 4, 10.0d, 72.0d, "#0D9488"));

        register(map, "facemill-50mm", "facemill",
                new ToolSpec(0.0d, 50.0d, "50mm 5-Insert Face Mill", ToolType.FACE_MILL, 180.0d, 10.0d,
                        0.8d, 5, 22.0d, 60.0d, "#6366F1"));

        register(map, "drill-3mm", "drill",
                new ToolSpec(0.0d, 3.0d, "3mm HSS Twist Drill (118deg)", ToolType.DRILL, 118.0d, 33.0d,
                        0.0d, 2, 3.0d, 61.0d, "#F59E0B"));
        register(map, "drill-6mm", "drill",
                new ToolSpec(0.0d, 6.0d, "6mm Carbide Drill (118deg)", ToolType.DRILL, 118.0d, 44.0d,
                        0.0d, 2, 6.0d, 82.0d, "#D97706"));
        register(map, "drill-10mm", "drill",
                new ToolSpec(0.0d, 10.0d, "10mm Carbide Drill (140deg)", ToolType.DRILL, 140.0d, 55.0d,
                        0.0d, 2, 10.0d, 103.0d, "#B45309"));

        register(map, "vbit-60deg-6mm", "engraving",
                new ToolSpec(0.0d, 6.0d, "6mm 60deg V-Bit Engraver", ToolType.V_BIT, 60.0d, 10.0d,
                        0.0d, 2, 6.0d, 50.0d, "#EC4899"));
        register(map, "vbit-90deg-6mm", "engraving",
                new ToolSpec(0.0d, 6.0d, "6mm 90deg V-Bit Engraver", ToolType.V_BIT, 90.0d, 8.0d,
                        0.0d, 2, 6.0d, 50.0d, "#DB2777"));
        register(map, "chamfer-90deg-10mm", "chamfer",
                new ToolSpec(0.0d, 10.0d, "10mm 90deg Chamfer Mill", ToolType.CHAMFER, 90.0d, 12.0d,
                        0.0d, 4, 10.0d, 65.0d, "#A855F7"));

        register(map, "tap-m6", "threading",
                new ToolSpec(0.0d, 6.0d, "M6x1.0 Spiral Flute Tap", ToolType.TAP, 180.0d, 20.0d,
                        0.0d, 3, 6.0d, 66.0d, "#8B5CF6"));
        register(map, "reamer-6mm", "finishing",
                new ToolSpec(0.0d, 6.0d, "6mm H7 Machine Reamer", ToolType.REAMER, 180.0d, 28.0d,
                        0.0d, 6, 6.0d, 93.0d, "#06B6D4"));

        register(map, "turning-cnmg", "lathe",
                new ToolSpec(0.0d, 0.8d, "CNMG120408 Turning Insert", ToolType.TURNING, 80.0d, 12.0d,
                        0.4d, 0, 20.0d, 125.0d, "#F97316"));
        register(map, "laser-0.15mm", "laser",
                new ToolSpec(0.0d, 0.15d, "0.15mm Focused Laser Beam", ToolType.LASER, 180.0d, 1.0d,
                        0.0d, 0, 0.0d, 15.0d, "#EF4444"));
        register(map, "nozzle-0.4mm", "printer",
                new ToolSpec(0.0d, 0.4d, "0.4mm Brass FDM Nozzle", ToolType.NOZZLE, 90.0d, 2.0d,
                        0.0d, 0, 6.0d, 12.5d, "#EAB308"));

        PRESETS = Collections.unmodifiableMap(map);
        PRESET_LIST = List.copyOf(map.values());
    }

    private ToolPresets() {
    }

    private static void register(Map<String, ToolPreset> map, String id, String category, ToolSpec spec) {
        map.put(id.toLowerCase(Locale.ROOT), new ToolPreset(id, category, spec));
    }

    public static Optional<ToolPreset> get(String id) {
        if (id == null) {
            return Optional.empty();
        }
        String key = id.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(PRESETS.get(key));
    }

    public static List<ToolPreset> listAll() {
        return PRESET_LIST;
    }

    public static JsonArray toJsonArray() {
        JsonArray arr = new JsonArray();
        for (ToolPreset preset : PRESET_LIST) {
            arr.add(preset.toJsonObject());
        }
        return arr;
    }
}
