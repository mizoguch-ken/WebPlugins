package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Locale;

/**
 * Immutable simulator coordinate system configuration defining origin offset
 * and X/Y/Z axis directions ({@code +1} or {@code -1}) for display projection,
 * grid rendering, and origin triad visualization.
 */
public record CoordinateSystemConfig(
        double originX,
        double originY,
        double originZ,
        int xDirection,
        int yDirection,
        int zDirection,
        String preset) {

    public static final String PRESET_FRONT_LEFT = "FRONT_LEFT";
    public static final String PRESET_REAR_LEFT = "REAR_LEFT";
    public static final String PRESET_FRONT_RIGHT = "FRONT_RIGHT";
    public static final String PRESET_REAR_RIGHT = "REAR_RIGHT";
    public static final String PRESET_CENTER = "CENTER";
    public static final String PRESET_CUSTOM = "CUSTOM";

    public static final CoordinateSystemConfig DEFAULT = new CoordinateSystemConfig(
            0.0d, 0.0d, 0.0d, 1, 1, 1, PRESET_FRONT_LEFT);

    public CoordinateSystemConfig {
        if (!Double.isFinite(originX) || !Double.isFinite(originY) || !Double.isFinite(originZ)) {
            throw new IllegalArgumentException(
                    "Coordinate system origin must be finite: (" + originX + ", " + originY + ", " + originZ + ")");
        }
        if ((xDirection != 1) && (xDirection != -1)) {
            throw new IllegalArgumentException("Invalid xDirection (expected +1 or -1): " + xDirection);
        }
        if ((yDirection != 1) && (yDirection != -1)) {
            throw new IllegalArgumentException("Invalid yDirection (expected +1 or -1): " + yDirection);
        }
        if ((zDirection != 1) && (zDirection != -1)) {
            throw new IllegalArgumentException("Invalid zDirection (expected +1 or -1): " + zDirection);
        }
        preset = ((preset != null) && !preset.isBlank())
                ? preset.trim().toUpperCase(Locale.ROOT)
                : PRESET_CUSTOM;
    }

    public double[] toDisplay(double x, double y, double z) {
        return new double[]{
            (x - originX) * xDirection,
            (y - originY) * yDirection,
            (z - originZ) * zDirection
        };
    }

    public CoordinateSystemConfig withOrigin(double ox, double oy, double oz, String nextPreset) {
        return new CoordinateSystemConfig(ox, oy, oz, xDirection, yDirection, zDirection, nextPreset);
    }

    public CoordinateSystemConfig withDirections(int xd, int yd, int zd, String nextPreset) {
        return new CoordinateSystemConfig(originX, originY, originZ, xd, yd, zd, nextPreset);
    }

    public String xAxisLabel() {
        return (xDirection >= 0) ? "X+" : "X-";
    }

    public String yAxisLabel() {
        return (yDirection >= 0) ? "Y+" : "Y-";
    }

    public String zAxisLabel() {
        return (zDirection >= 0) ? "Z+" : "Z-";
    }

    public String summary() {
        return String.format(Locale.ROOT, "Origin (%.1f, %.1f, %.1f) | %s %s %s",
                originX, originY, originZ, xAxisLabel(), yAxisLabel(), zAxisLabel());
    }

    public JsonObject toJsonObject() {
        JsonObject o = new JsonObject();
        o.addProperty("originX", originX);
        o.addProperty("originY", originY);
        o.addProperty("originZ", originZ);
        o.addProperty("xDirection", xDirection);
        o.addProperty("yDirection", yDirection);
        o.addProperty("zDirection", zDirection);
        o.addProperty("xAxis", xAxisLabel());
        o.addProperty("yAxis", yAxisLabel());
        o.addProperty("zAxis", zAxisLabel());
        o.addProperty("preset", preset);
        return o;
    }

    public static CoordinateSystemConfig fromJson(JsonObject obj, CoordinateSystemConfig base) {
        if (obj == null) {
            throw new IllegalArgumentException("Coordinate system JSON object is required");
        }
        CoordinateSystemConfig ref = (base != null) ? base : DEFAULT;
        double ox = ref.originX;
        double oy = ref.originY;
        double oz = ref.originZ;
        int xd = ref.xDirection;
        int yd = ref.yDirection;
        int zd = ref.zDirection;
        String nextPreset = ref.preset;

        boolean hasExplicitDirs = false;
        boolean hasExplicitOrigin = false;

        if (obj.has("preset") && !obj.get("preset").isJsonNull()) {
            String p = obj.get("preset").getAsString().trim().toUpperCase(Locale.ROOT);
            nextPreset = switch (p) {
                case PRESET_FRONT_LEFT -> {
                    xd = 1;
                    yd = 1;
                    yield PRESET_FRONT_LEFT;
                }
                case PRESET_REAR_LEFT -> {
                    xd = 1;
                    yd = -1;
                    yield PRESET_REAR_LEFT;
                }
                case PRESET_FRONT_RIGHT -> {
                    xd = -1;
                    yd = 1;
                    yield PRESET_FRONT_RIGHT;
                }
                case PRESET_REAR_RIGHT -> {
                    xd = -1;
                    yd = -1;
                    yield PRESET_REAR_RIGHT;
                }
                case PRESET_CENTER -> PRESET_CENTER;
                case PRESET_CUSTOM -> PRESET_CUSTOM;
                default -> throw new IllegalArgumentException("Unknown coordinate system preset: " + p);
            };
        }

        if (obj.has("origin") && obj.get("origin").isJsonArray()) {
            JsonArray arr = obj.getAsJsonArray("origin");
            if (arr.size() >= 1) {
                ox = requireFinite(arr.get(0), "origin[0]");
            }
            if (arr.size() >= 2) {
                oy = requireFinite(arr.get(1), "origin[1]");
            }
            if (arr.size() >= 3) {
                oz = requireFinite(arr.get(2), "origin[2]");
            }
            hasExplicitOrigin = true;
        }
        if (obj.has("originX") && !obj.get("originX").isJsonNull()) {
            ox = requireFinite(obj.get("originX"), "originX");
            hasExplicitOrigin = true;
        }
        if (obj.has("originY") && !obj.get("originY").isJsonNull()) {
            oy = requireFinite(obj.get("originY"), "originY");
            hasExplicitOrigin = true;
        }
        if (obj.has("originZ") && !obj.get("originZ").isJsonNull()) {
            oz = requireFinite(obj.get("originZ"), "originZ");
            hasExplicitOrigin = true;
        }

        if (obj.has("xDirection") && !obj.get("xDirection").isJsonNull()) {
            xd = parseDirection(obj.get("xDirection"), "X");
            hasExplicitDirs = true;
        } else if (obj.has("xAxis") && !obj.get("xAxis").isJsonNull()) {
            xd = parseDirection(obj.get("xAxis"), "X");
            hasExplicitDirs = true;
        }

        if (obj.has("yDirection") && !obj.get("yDirection").isJsonNull()) {
            yd = parseDirection(obj.get("yDirection"), "Y");
            hasExplicitDirs = true;
        } else if (obj.has("yAxis") && !obj.get("yAxis").isJsonNull()) {
            yd = parseDirection(obj.get("yAxis"), "Y");
            hasExplicitDirs = true;
        }

        if (obj.has("zDirection") && !obj.get("zDirection").isJsonNull()) {
            zd = parseDirection(obj.get("zDirection"), "Z");
            hasExplicitDirs = true;
        } else if (obj.has("zAxis") && !obj.get("zAxis").isJsonNull()) {
            zd = parseDirection(obj.get("zAxis"), "Z");
            hasExplicitDirs = true;
        }

        if ((hasExplicitDirs || hasExplicitOrigin) && !obj.has("preset")) {
            nextPreset = PRESET_CUSTOM;
        }
        return new CoordinateSystemConfig(ox, oy, oz, xd, yd, zd, nextPreset);
    }

    private static double requireFinite(JsonElement elem, String name) {
        try {
            double v = elem.getAsDouble();
            if (!Double.isFinite(v)) {
                throw new IllegalArgumentException("Non-finite value for " + name);
            }
            return v;
        } catch (RuntimeException ex) {
            if (ex instanceof IllegalArgumentException iae) {
                throw iae;
            }
            throw new IllegalArgumentException("Invalid numeric value for " + name + ": " + elem);
        }
    }

    private static int parseDirection(JsonElement elem, String axis) {
        if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isNumber()) {
            double d = elem.getAsDouble();
            if (!Double.isFinite(d) || (d == 0.0d)) {
                throw new IllegalArgumentException("Invalid direction for " + axis + ": " + elem);
            }
            return (d > 0.0d) ? 1 : -1;
        }
        String raw = elem.getAsString().trim().toUpperCase(Locale.ROOT);
        String posAxis = axis + "+";
        String negAxis = axis + "-";
        if ("+".equals(raw) || "+1".equals(raw) || "1".equals(raw) || posAxis.equals(raw) || "POS".equals(raw)) {
            return 1;
        }
        if ("-".equals(raw) || "-1".equals(raw) || negAxis.equals(raw) || "NEG".equals(raw)) {
            return -1;
        }
        throw new IllegalArgumentException("Invalid direction for " + axis + ": " + raw);
    }
}
