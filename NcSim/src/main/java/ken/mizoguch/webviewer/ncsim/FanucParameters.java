package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.Plane;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.SystemVariableProfile;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.Units;

/**
 * Multi-model Fanuc CNC parameter catalog, semantic readers, and JSON / Fanuc backup text I/O.
 *
 * <p>Supports classic 0-M (3-digit numbering), 15/15i, 16i/18i/21i, 0i-MF, 30i/31i-B,
 * 0i-TF (Lathe), and 31i-TB (Lathe) parameter numbering and capabilities.
 */
public final class FanucParameters {

    public enum ValueKind {
        BIT,
        INTEGER,
        REAL,
        AXIS_INTEGER,
        AXIS_REAL
    }

    public enum Series {
        STANDARD,
        SERIES_0M,
        SERIES_0I_MF,
        SERIES_16I_18I_21I,
        SERIES_30I_31I_B,
        SERIES_15I,
        SERIES_0I_TF,
        SERIES_31I_TB;

        public static Series fromProfile(SystemVariableProfile profile) {
            if (profile == null) {
                return STANDARD;
            }
            return switch (profile) {
                case STANDARD -> STANDARD;
                case FANUC_0M -> SERIES_0M;
                case FANUC_0I_MF -> SERIES_0I_MF;
                case FANUC_16I_18I_21I_M -> SERIES_16I_18I_21I;
                case FANUC_30I_31I_B -> SERIES_30I_31I_B;
                case FANUC_15I_M -> SERIES_15I;
                case FANUC_0I_TF -> SERIES_0I_TF;
                case FANUC_31I_TB -> SERIES_31I_TB;
            };
        }
    }

    public record ParamKey(int number, int axis) implements Comparable<ParamKey> {
        @Override
        public int compareTo(ParamKey other) {
            int cmp = Integer.compare(this.number, other.number);
            return (cmp != 0) ? cmp : Integer.compare(this.axis, other.axis);
        }

        public String toStorageKey() {
            return (axis > 0) ? (number + ":" + axis) : String.valueOf(number);
        }

        public static ParamKey parseStorageKey(String key) {
            String trimmed = key.trim();
            if (trimmed.startsWith("N") || trimmed.startsWith("n")) {
                trimmed = trimmed.substring(1);
            }
            int colon = trimmed.indexOf(':');
            if (colon >= 0) {
                int num = Integer.parseInt(trimmed.substring(0, colon).trim());
                int ax = Integer.parseInt(trimmed.substring(colon + 1).trim());
                return new ParamKey(num, Math.max(0, ax));
            }
            return new ParamKey(Integer.parseInt(trimmed), 0);
        }
    }

    public record ParamDef(int number, String name, String category, ValueKind kind,
            List<String> bitNames, String description) {
        public boolean isAxis() {
            return (kind == ValueKind.AXIS_INTEGER) || (kind == ValueKind.AXIS_REAL);
        }

        public boolean isBit() {
            return kind == ValueKind.BIT;
        }
    }

    public record ParseResult(Map<ParamKey, Double> values, Set<Integer> bitNumbers) {
    }

    private static final List<String> EMPTY_BITS = List.of();
    private static final Pattern PARAM_LINE_HEADER = Pattern.compile("^N(\\d+)\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUALIFIER_VALUE_TOKEN = Pattern.compile("([A-Za-z])\\s*([+-]?[0-9.]+)");
    private static final Pattern EIGHT_BIT_PATTERN = Pattern.compile("^[01]{8}$");
    private static final Charset MS932 = Charset.forName("MS932");

    private static final Map<Series, Map<Integer, ParamDef>> CATALOGS = new EnumMap<>(Series.class);

    static {
        for (Series s : Series.values()) {
            CATALOGS.put(s, Collections.unmodifiableMap(buildCatalog(s)));
        }
    }

    private FanucParameters() {
    }

    private static List<String> bits(String b0, String b1, String b2, String b3,
            String b4, String b5, String b6, String b7) {
        return List.of(b0, b1, b2, b3, b4, b5, b6, b7);
    }

    private static void add(Map<Integer, ParamDef> map, int num, String name, String category,
            ValueKind kind, List<String> bitNames, String desc) {
        map.put(num, new ParamDef(num, name, category, kind, bitNames, desc));
    }

    private static Map<Integer, ParamDef> buildCatalog(Series s) {
        Map<Integer, ParamDef> m = new TreeMap<>();
        if (s == Series.SERIES_0M) {
            add(m, 1, "Setting Flags", "Units", ValueKind.BIT,
                    bits("INI", "ISO", "TVON", "SEQ", "B4", "B5", "B6", "B7"),
                    "No.0001: #0 INI (0=mm, 1=inch)");
            add(m, 11, "Macro Control 1", "Macro", ValueKind.BIT,
                    bits("B0", "B1", "B2", "B3", "B4", "SBM", "B6", "B7"),
                    "No.0011: #5 SBM (single block stop on macro statement)");
            add(m, 15, "Decimal Point Input", "Input", ValueKind.BIT,
                    bits("B0", "B1", "B2", "B3", "B4", "B5", "B6", "DPI"),
                    "No.0015: #7 DPI (1=calculator decimal point, 0=least increment)");
            add(m, 40, "Macro Control 2", "Macro", ValueKind.BIT,
                    bits("B0", "B1", "B2", "B3", "B4", "TCS", "CCV", "CLV"),
                    "No.0040: #5 TCS (T->O9000), #6 CCV (clear common on reset), #7 CLV (clear local)");
            for (int i = 0; i < 10; i++) {
                add(m, 220 + i, "Custom G Macro O" + (9010 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "G-code number that calls macro O" + (9010 + i));
            }
            for (int i = 0; i < 10; i++) {
                add(m, 230 + i, "Custom M Macro O" + (9020 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "M-code number that calls macro O" + (9020 + i));
            }
            for (int i = 0; i < 3; i++) {
                add(m, 240 + i, "Custom M Sub O" + (9001 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "M-code number that calls subprogram O" + (9001 + i));
            }
            String[] ax = {"X", "Y", "Z", "A"};
            for (int i = 0; i < 4; i++) {
                add(m, 518 + i, "Rapid Rate " + ax[i], "Feed", ValueKind.INTEGER, EMPTY_BITS,
                        "Rapid traverse rate for " + ax[i] + " (mm/min)");
            }
            add(m, 527, "Max Cutting Feed", "Feed", ValueKind.INTEGER, EMPTY_BITS,
                    "Maximum cutting feedrate (mm/min)");
            for (int i = 0; i < 4; i++) {
                add(m, 700 + i, "Soft Limit + " + ax[i], "Limits", ValueKind.REAL, EMPTY_BITS,
                        "Stored stroke check 1 positive limit for " + ax[i] + " (mm)");
            }
            for (int i = 0; i < 4; i++) {
                add(m, 704 + i, "Soft Limit - " + ax[i], "Limits", ValueKind.REAL, EMPTY_BITS,
                        "Stored stroke check 1 negative limit for " + ax[i] + " (mm)");
            }
            return m;
        }

        // Common axis/feed/limits across 15i and modern 4-digit Fanuc series
        add(m, 0, "Setting Flags", "Units", ValueKind.BIT,
                bits("TVON", "ISO", "INI", "SEQ", "B4", "B5", "B6", "B7"),
                "No.0000: #2 INI (0=mm, 1=inch)");
        add(m, 1001, "Input Units", "Units", ValueKind.BIT,
                bits("INM", "B1", "B2", "B3", "B4", "B5", "B6", "B7"),
                "No.1001: #0 INM (0=mm, 1=inch)");
        if ((s == Series.SERIES_0I_TF) || (s == Series.SERIES_31I_TB)) {
            add(m, 1006, "Axis Properties", "Axes", ValueKind.BIT,
                    bits("B0", "B1", "B2", "DIA", "B4", "B5", "B6", "B7"),
                    "No.1006: #3 DIA (1=diameter programming, 0=radius)");
        }
        add(m, 1240, "1st Reference Point", "Axes", ValueKind.AXIS_REAL, EMPTY_BITS,
                "Coordinate of the 1st reference position per axis (mm)");
        add(m, 1320, "Soft Limit +", "Limits", ValueKind.AXIS_REAL, EMPTY_BITS,
                "Stored stroke check 1 positive limit per axis (mm)");
        add(m, 1321, "Soft Limit -", "Limits", ValueKind.AXIS_REAL, EMPTY_BITS,
                "Stored stroke check 1 negative limit per axis (mm)");
        add(m, 1420, "Rapid Traverse Rate", "Feed", ValueKind.AXIS_INTEGER, EMPTY_BITS,
                "Rapid traverse rate per axis (mm/min)");
        add(m, 1422, "Max Cutting Feed", "Feed", ValueKind.INTEGER, EMPTY_BITS,
                "Maximum cutting feedrate (mm/min)");

        if (s == Series.SERIES_15I) {
            add(m, 2400, "Data Entry Flags", "Input", ValueKind.BIT,
                    bits("DPI", "B1", "B2", "B3", "B4", "B5", "B6", "B7"),
                    "No.2400: #0 DPI (1=calculator decimal point, 0=least increment)");
            add(m, 2401, "Initial Modal G-Codes", "Modal", ValueKind.BIT,
                    bits("G01", "G18", "G19", "G91", "B4", "B5", "CLR", "B7"),
                    "No.2401: #0 G01, #1 G18, #2 G19, #3 G91, #6 CLR");
            add(m, 3741, "Max Spindle Speed", "Spindle", ValueKind.INTEGER, EMPTY_BITS,
                    "Maximum spindle speed (RPM)");
            add(m, 5001, "Tool Offset Flags", "Tool", ValueKind.BIT,
                    bits("TLC", "B1", "EVR", "B3", "B4", "B5", "B6", "B7"),
                    "No.5001: Tool offset behavior");
            add(m, 7000, "Macro Control 1", "Macro", ValueKind.BIT,
                    bits("B0", "B1", "B2", "B3", "B4", "SBM", "B6", "B7"),
                    "No.7000: #5 SBM (single block stop on macro statement)");
            add(m, 7001, "Macro Control 2", "Macro", ValueKind.BIT,
                    bits("B0", "B1", "B2", "B3", "B4", "TCS", "CCV", "CLV"),
                    "No.7001: #5 TCS (T->O9000), #6 CCV, #7 CLV");
            for (int i = 0; i < 10; i++) {
                add(m, 7050 + i, "Custom G Macro O" + (9010 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "G-code number that calls macro O" + (9010 + i));
            }
            for (int i = 0; i < 9; i++) {
                add(m, 7071 + i, "Custom M Sub O" + (9001 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "M-code number that calls subprogram O" + (9001 + i));
            }
            for (int i = 0; i < 10; i++) {
                add(m, 7080 + i, "Custom M Macro O" + (9020 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                        "M-code number that calls macro O" + (9020 + i));
            }
            return m;
        }

        // Modern 4-digit Fanuc (0i-MF, 16i/18i/21i, 30i/31i-B, 0i-TF, 31i-TB, STANDARD)
        add(m, 1020, "Axis Name (ASCII)", "Axes", ValueKind.AXIS_INTEGER, EMPTY_BITS,
                "Program axis name ASCII code per axis (e.g. 88=X, 89=Y, 90=Z)");
        add(m, 1220, "Work Offset EXT", "Work Offset", ValueKind.AXIS_REAL, EMPTY_BITS,
                "External workpiece zero point offset per axis (mm)");
        for (int i = 0; i < 6; i++) {
            add(m, 1221 + i, "Work Offset G" + (54 + i), "Work Offset", ValueKind.AXIS_REAL, EMPTY_BITS,
                    "G" + (54 + i) + " workpiece zero point offset per axis (mm)");
        }
        add(m, 3401, "Data Entry Flags", "Input", ValueKind.BIT,
                bits("DPI", "B1", "B2", "B3", "B4", "B5", "B6", "B7"),
                "No.3401: #0 DPI (1=calculator decimal point, 0=least increment)");
        add(m, 3402, "Initial Modal G-Codes", "Modal", ValueKind.BIT,
                bits("G01", "G18", "G19", "G91", "B4", "B5", "CLR", "B7"),
                "No.3402: #0 G01, #1 G18, #2 G19, #3 G91, #6 CLR");
        add(m, 3741, "Max Spindle Speed", "Spindle", ValueKind.INTEGER, EMPTY_BITS,
                "Maximum spindle speed (RPM)");
        add(m, 5001, "Tool Offset Flags 1", "Tool", ValueKind.BIT,
                bits("TLC", "B1", "EVR", "B3", "B4", "B5", "B6", "B7"),
                "No.5001: Tool offset cancel / behavior");
        add(m, 5002, "Tool Offset Flags 2", "Tool", ValueKind.BIT,
                bits("LGN", "LWT", "B2", "B3", "B4", "B5", "B6", "B7"),
                "No.5002: Offset memory / geometry-wear behavior");
        if ((s == Series.SERIES_0I_MF) || (s == Series.SERIES_30I_31I_B)
                || (s == Series.SERIES_0I_TF) || (s == Series.SERIES_31I_TB)) {
            add(m, 5006, "Tool Offset Flags 3", "Tool", ValueKind.BIT,
                    bits("TOS", "B1", "B2", "B3", "B4", "B5", "B6", "B7"),
                    "No.5006: Extended tool offset options");
        }
        add(m, 6000, "Macro Control 1", "Macro", ValueKind.BIT,
                bits("B0", "B1", "B2", "B3", "B4", "SBM", "B6", "B7"),
                "No.6000: #5 SBM (single block stop on macro statement)");
        add(m, 6001, "Macro Control 2", "Macro", ValueKind.BIT,
                bits("B0", "B1", "B2", "B3", "B4", "TCS", "CCV", "CLV"),
                "No.6001: #5 TCS (T->O9000), #6 CCV, #7 CLV");
        if ((s == Series.SERIES_30I_31I_B) || (s == Series.SERIES_31I_TB)) {
            add(m, 6030, "Special M Sub O9000", "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                    "M-code number that calls subprogram O9000 (30i/31i-B)");
        }
        add(m, 6038, "Ext G Macro Start G", "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                "Starting G-code for extended custom macro call");
        add(m, 6039, "Ext G Macro Start O", "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                "Starting O-program number for extended custom G macro call");
        add(m, 6040, "Ext G Macro Count", "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                "Number of consecutive extended custom G macro calls");
        for (int i = 0; i < 10; i++) {
            add(m, 6050 + i, "Custom G Macro O" + (9010 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                    "G-code number that calls macro O" + (9010 + i));
        }
        for (int i = 0; i < 9; i++) {
            add(m, 6071 + i, "Custom M Sub O" + (9001 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                    "M-code number that calls subprogram O" + (9001 + i));
        }
        for (int i = 0; i < 10; i++) {
            add(m, 6080 + i, "Custom M Macro O" + (9020 + i), "Macro Call", ValueKind.INTEGER, EMPTY_BITS,
                    "M-code number that calls macro O" + (9020 + i));
        }
        return m;
    }

    public static Map<Integer, ParamDef> definitionsFor(Series series) {
        return CATALOGS.getOrDefault((series != null) ? series : Series.STANDARD, CATALOGS.get(Series.STANDARD));
    }

    public static ParamDef findDefinition(Series series, int number) {
        return definitionsFor(series).get(number);
    }

    public static boolean isBitParameter(SystemVariableProfile profile, int number) {
        ParamDef def = findDefinition(Series.fromProfile(profile), number);
        return (def != null) && def.isBit();
    }

    public static boolean supportsG10L50(SystemVariableProfile profile) {
        return (profile != null) && (profile != SystemVariableProfile.STANDARD);
    }

    public static boolean supportsG10L52(SystemVariableProfile profile) {
        if (profile == null) {
            return false;
        }
        return switch (profile) {
            case FANUC_0I_MF, FANUC_16I_18I_21I_M, FANUC_30I_31I_B, FANUC_0I_TF, FANUC_31I_TB -> true;
            case STANDARD, FANUC_0M, FANUC_15I_M -> false;
        };
    }

    public static boolean supportsPrmFunction(SystemVariableProfile profile) {
        if (profile == null) {
            return false;
        }
        return switch (profile) {
            case FANUC_0I_MF, FANUC_30I_31I_B, FANUC_0I_TF, FANUC_31I_TB -> true;
            case STANDARD, FANUC_0M, FANUC_16I_18I_21I_M, FANUC_15I_M -> false;
        };
    }

    public static int dpiParamNumber(Series s) {
        return switch (s) {
            case SERIES_0M -> 15;
            case SERIES_15I -> 2400;
            default -> 3401;
        };
    }

    public static int dpiBitIndex(Series s) {
        return (s == Series.SERIES_0M) ? 7 : 0;
    }

    public static int modalParamNumber(Series s) {
        return switch (s) {
            case SERIES_0M -> -1;
            case SERIES_15I -> 2401;
            default -> 3402;
        };
    }

    public static int macroCtrl2ParamNumber(Series s) {
        return switch (s) {
            case SERIES_0M -> 40;
            case SERIES_15I -> 7001;
            default -> 6001;
        };
    }

    public static int customGStart(Series s) {
        return switch (s) {
            case SERIES_0M -> 220;
            case SERIES_15I -> 7050;
            default -> 6050;
        };
    }

    public static int customMSubStart(Series s) {
        return switch (s) {
            case SERIES_0M -> 240;
            case SERIES_15I -> 7071;
            default -> 6071;
        };
    }

    public static int customMSubCount(Series s) {
        return (s == Series.SERIES_0M) ? 3 : 9;
    }

    public static int customMMacroStart(Series s) {
        return switch (s) {
            case SERIES_0M -> 230;
            case SERIES_15I -> 7080;
            default -> 6080;
        };
    }

    public static JsonObject describeSeries(Series series) {
        Series s = (series != null) ? series : Series.STANDARD;
        SystemVariableProfile profile = switch (s) {
            case STANDARD -> SystemVariableProfile.STANDARD;
            case SERIES_0M -> SystemVariableProfile.FANUC_0M;
            case SERIES_0I_MF -> SystemVariableProfile.FANUC_0I_MF;
            case SERIES_16I_18I_21I -> SystemVariableProfile.FANUC_16I_18I_21I_M;
            case SERIES_30I_31I_B -> SystemVariableProfile.FANUC_30I_31I_B;
            case SERIES_15I -> SystemVariableProfile.FANUC_15I_M;
            case SERIES_0I_TF -> SystemVariableProfile.FANUC_0I_TF;
            case SERIES_31I_TB -> SystemVariableProfile.FANUC_31I_TB;
        };
        JsonObject obj = new JsonObject();
        obj.addProperty("series", s.name());
        obj.addProperty("profile", profile.name());
        obj.addProperty("dpiParam", dpiParamNumber(s));
        obj.addProperty("dpiBit", dpiBitIndex(s));
        obj.addProperty("modalParam", modalParamNumber(s));
        obj.addProperty("macroGStart", customGStart(s));
        obj.addProperty("macroMStart", customMMacroStart(s));
        obj.addProperty("subMStart", customMSubStart(s));
        obj.addProperty("supportsG10L50", supportsG10L50(profile));
        obj.addProperty("supportsG10L52", supportsG10L52(profile));
        obj.addProperty("supportsPrmFunction", supportsPrmFunction(profile));
        return obj;
    }

    public static JsonArray listModelsJson() {
        JsonArray arr = new JsonArray();
        for (Series s : Series.values()) {
            arr.add(describeSeries(s));
        }
        return arr;
    }

    public static boolean getBit(double rawValue, int bit) {
        if ((bit < 0) || (bit > 7)) {
            return false;
        }
        int mask = ((int) Math.rint(rawValue)) & 0xFF;
        return ((mask >>> bit) & 1) != 0;
    }

    public static double setBit(double rawValue, int bit, boolean enabled) {
        if ((bit < 0) || (bit > 7)) {
            return rawValue;
        }
        int mask = ((int) Math.rint(rawValue)) & 0xFF;
        if (enabled) {
            mask |= (1 << bit);
        } else {
            mask &= ~(1 << bit);
        }
        return mask;
    }

    public static String formatBits(double rawValue) {
        int mask = ((int) Math.rint(rawValue)) & 0xFF;
        StringBuilder sb = new StringBuilder(8);
        for (int b = 7; b >= 0; b--) {
            sb.append(((mask >>> b) & 1) != 0 ? '1' : '0');
        }
        return sb.toString();
    }

    public static double parseBitString(String s) {
        String trimmed = s.trim();
        if (!EIGHT_BIT_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Expected 8-bit binary string: " + s);
        }
        return Integer.parseInt(trimmed, 2);
    }

    public static Map<ParamKey, Double> buildDefaults(GCodeTemplate template) {
        Series s = Series.fromProfile(template.systemVariableProfile());
        Map<ParamKey, Double> out = new TreeMap<>();
        boolean isInch = template.defaultUnits() == Units.INCH;

        // DPI defaults to ON (1) so standard programs keep whole-unit parsing unless changed.
        int dpiNum = dpiParamNumber(s);
        out.put(new ParamKey(dpiNum, 0), setBit(0.0d, dpiBitIndex(s), true));

        if (s == Series.SERIES_0M) {
            out.put(new ParamKey(1, 0), setBit(0.0d, 0, isInch));
            out.put(new ParamKey(11, 0), 0.0d);
            out.put(new ParamKey(40, 0), 0.0d);
            out.put(new ParamKey(527, 0), template.maxFeedMmPerMin());
            for (int ax = 1; ax <= 4; ax++) {
                String name = FanucVariableMap.axisAt(template.axes(), ax);
                GCodeTemplate.AxisLimit lim = template.limits().get(name);
                out.put(new ParamKey(518 + ax - 1, 0), template.rapidFeedMmPerMin());
                out.put(new ParamKey(700 + ax - 1, 0), (lim != null) ? lim.max() : 500.0d);
                out.put(new ParamKey(704 + ax - 1, 0), (lim != null) ? lim.min() : -500.0d);
            }
        } else {
            out.put(new ParamKey(0, 0), setBit(0.0d, 2, isInch));
            out.put(new ParamKey(1001, 0), setBit(0.0d, 0, isInch));
            if ((s == Series.SERIES_0I_TF) || (s == Series.SERIES_31I_TB)) {
                out.put(new ParamKey(1006, 0), setBit(0.0d, 3, template.diameterMode()));
            }
            int modalNum = modalParamNumber(s);
            double modalBits = 0.0d;
            if (template.defaultPlane() == Plane.ZX) {
                modalBits = setBit(modalBits, 1, true);
            } else if (template.defaultPlane() == Plane.YZ) {
                modalBits = setBit(modalBits, 2, true);
            }
            if (!template.defaultAbsolute()) {
                modalBits = setBit(modalBits, 3, true);
            }
            out.put(new ParamKey(modalNum, 0), modalBits);
            out.put(new ParamKey(1422, 0), template.maxFeedMmPerMin());
            out.put(new ParamKey(3741, 0), template.maxSpindleRpm());
            out.put(new ParamKey((s == Series.SERIES_15I) ? 7000 : 6000, 0), 0.0d);
            out.put(new ParamKey(macroCtrl2ParamNumber(s), 0), 0.0d);

            int axisCount = Math.min(4, Math.max(1, template.axes().size()));
            for (int ax = 1; ax <= axisCount; ax++) {
                String name = FanucVariableMap.axisAt(template.axes(), ax);
                GCodeTemplate.AxisLimit lim = template.limits().get(name);
                double home = template.homePosition().getOrDefault(name, 0.0d);
                out.put(new ParamKey(1240, ax), home);
                out.put(new ParamKey(1320, ax), (lim != null) ? lim.max() : 500.0d);
                out.put(new ParamKey(1321, ax), (lim != null) ? lim.min() : -500.0d);
                out.put(new ParamKey(1420, ax), template.rapidFeedMmPerMin());
            }
        }

        // Apply template-level explicit Fanuc parameter overrides
        for (Map.Entry<String, Double> e : template.fanucParameters().entrySet()) {
            ParamKey pk = ParamKey.parseStorageKey(e.getKey());
            out.put(pk, e.getValue());
        }
        return out;
    }

    public static boolean isCalculatorDpi(SystemVariableProfile profile, Map<ParamKey, Double> params) {
        Series s = Series.fromProfile(profile);
        double val = params.getOrDefault(new ParamKey(dpiParamNumber(s), 0), setBit(0.0d, dpiBitIndex(s), true));
        return getBit(val, dpiBitIndex(s));
    }

    public static boolean isTCodeSubprogramEnabled(SystemVariableProfile profile, Map<ParamKey, Double> params) {
        Series s = Series.fromProfile(profile);
        double val = params.getOrDefault(new ParamKey(macroCtrl2ParamNumber(s), 0), 0.0d);
        return getBit(val, 5);
    }

    public static boolean clearCommonOnReset(SystemVariableProfile profile, Map<ParamKey, Double> params) {
        Series s = Series.fromProfile(profile);
        double val = params.getOrDefault(new ParamKey(macroCtrl2ParamNumber(s), 0), 0.0d);
        return getBit(val, 6);
    }

    public static boolean clearLocalOnReset(SystemVariableProfile profile, Map<ParamKey, Double> params) {
        Series s = Series.fromProfile(profile);
        double val = params.getOrDefault(new ParamKey(macroCtrl2ParamNumber(s), 0), 0.0d);
        return getBit(val, 7);
    }

    public static int resolveCustomGCodeMacro(SystemVariableProfile profile, Map<ParamKey, Double> params, int gCode) {
        if (gCode <= 0) {
            return -1;
        }
        Series s = Series.fromProfile(profile);
        int start = customGStart(s);
        for (int i = 0; i < 10; i++) {
            double v = params.getOrDefault(new ParamKey(start + i, 0), 0.0d);
            if (Math.abs(v) > 0.5d && (int) Math.rint(Math.abs(v)) == gCode) {
                return 9010 + i;
            }
        }
        return -1;
    }

    public static int resolveCustomMCodeSubprogram(SystemVariableProfile profile, Map<ParamKey, Double> params, int mCode) {
        if (mCode <= 0) {
            return -1;
        }
        Series s = Series.fromProfile(profile);
        if ((s == Series.SERIES_30I_31I_B) || (s == Series.SERIES_31I_TB)) {
            double m6030 = params.getOrDefault(new ParamKey(6030, 0), 0.0d);
            if (m6030 > 0.5d && (int) Math.rint(m6030) == mCode) {
                return 9000;
            }
        }
        int start = customMSubStart(s);
        int count = customMSubCount(s);
        for (int i = 0; i < count; i++) {
            double v = params.getOrDefault(new ParamKey(start + i, 0), 0.0d);
            if (v > 0.5d && (int) Math.rint(v) == mCode) {
                return 9001 + i;
            }
        }
        return -1;
    }

    public static int resolveCustomMCodeMacro(SystemVariableProfile profile, Map<ParamKey, Double> params, int mCode) {
        if (mCode <= 0) {
            return -1;
        }
        Series s = Series.fromProfile(profile);
        int start = customMMacroStart(s);
        for (int i = 0; i < 10; i++) {
            double v = params.getOrDefault(new ParamKey(start + i, 0), 0.0d);
            if (v > 0.5d && (int) Math.rint(v) == mCode) {
                return 9020 + i;
            }
        }
        return -1;
    }

    public static Units initialUnits(SystemVariableProfile profile, Map<ParamKey, Double> params, Units fallback) {
        Series s = Series.fromProfile(profile);
        if (s == Series.SERIES_0M) {
            Double v = params.get(new ParamKey(1, 0));
            return (v != null) ? (getBit(v, 0) ? Units.INCH : Units.MM) : fallback;
        }
        Double v = params.get(new ParamKey(1001, 0));
        if (v != null) {
            return getBit(v, 0) ? Units.INCH : Units.MM;
        }
        Double v0 = params.get(new ParamKey(0, 0));
        return (v0 != null) ? (getBit(v0, 2) ? Units.INCH : Units.MM) : fallback;
    }

    public static Plane initialPlane(SystemVariableProfile profile, Map<ParamKey, Double> params, Plane fallback) {
        Series s = Series.fromProfile(profile);
        int modalNum = modalParamNumber(s);
        if (modalNum < 0) {
            return fallback;
        }
        Double v = params.get(new ParamKey(modalNum, 0));
        if (v == null) {
            return fallback;
        }
        if (getBit(v, 1)) return Plane.ZX;
        if (getBit(v, 2)) return Plane.YZ;
        return Plane.XY;
    }

    public static boolean initialAbsolute(SystemVariableProfile profile, Map<ParamKey, Double> params, boolean fallback) {
        Series s = Series.fromProfile(profile);
        int modalNum = modalParamNumber(s);
        if (modalNum < 0) {
            return fallback;
        }
        Double v = params.get(new ParamKey(modalNum, 0));
        return (v != null) ? !getBit(v, 3) : fallback;
    }

    public static String initialMotion(SystemVariableProfile profile, Map<ParamKey, Double> params, String fallback) {
        Series s = Series.fromProfile(profile);
        int modalNum = modalParamNumber(s);
        if (modalNum < 0) {
            return fallback;
        }
        Double v = params.get(new ParamKey(modalNum, 0));
        return (v != null) ? (getBit(v, 0) ? "G1" : "G0") : fallback;
    }

    public static boolean initialDiameterMode(SystemVariableProfile profile, Map<ParamKey, Double> params, boolean fallback) {
        Series s = Series.fromProfile(profile);
        if ((s == Series.SERIES_0I_TF) || (s == Series.SERIES_31I_TB)) {
            Double v = params.get(new ParamKey(1006, 0));
            return (v != null) ? getBit(v, 3) : fallback;
        }
        return fallback;
    }

    public static double effectiveSoftLimitMax(SystemVariableProfile profile, Map<ParamKey, Double> params,
            int axisIdx, double fallback) {
        Series s = Series.fromProfile(profile);
        int pNum = (s == Series.SERIES_0M) ? (700 + Math.max(0, axisIdx - 1)) : 1320;
        int ax = (s == Series.SERIES_0M) ? 0 : axisIdx;
        Double v = params.get(new ParamKey(pNum, ax));
        return (v != null && Double.isFinite(v)) ? v : fallback;
    }

    public static double effectiveSoftLimitMin(SystemVariableProfile profile, Map<ParamKey, Double> params,
            int axisIdx, double fallback) {
        Series s = Series.fromProfile(profile);
        int pNum = (s == Series.SERIES_0M) ? (704 + Math.max(0, axisIdx - 1)) : 1321;
        int ax = (s == Series.SERIES_0M) ? 0 : axisIdx;
        Double v = params.get(new ParamKey(pNum, ax));
        return (v != null && Double.isFinite(v)) ? v : fallback;
    }

    public static double effectiveRapidFeed(SystemVariableProfile profile, Map<ParamKey, Double> params,
            int axisIdx, double fallback) {
        Series s = Series.fromProfile(profile);
        int pNum = (s == Series.SERIES_0M) ? (518 + Math.max(0, axisIdx - 1)) : 1420;
        int ax = (s == Series.SERIES_0M) ? 0 : axisIdx;
        Double v = params.get(new ParamKey(pNum, ax));
        return (v != null && Double.isFinite(v) && v > 0.0d) ? v : fallback;
    }

    public static double effectiveMaxCuttingFeed(SystemVariableProfile profile, Map<ParamKey, Double> params,
            double fallback) {
        Series s = Series.fromProfile(profile);
        int pNum = (s == Series.SERIES_0M) ? 527 : 1422;
        Double v = params.get(new ParamKey(pNum, 0));
        return (v != null && Double.isFinite(v) && v > 0.0d) ? v : fallback;
    }

    public static double effectiveMaxSpindleRpm(SystemVariableProfile profile, Map<ParamKey, Double> params,
            double fallback) {
        Series s = Series.fromProfile(profile);
        if (s == Series.SERIES_0M) {
            return fallback;
        }
        Double v = params.get(new ParamKey(3741, 0));
        return (v != null && Double.isFinite(v) && v >= 0.0d) ? v : fallback;
    }

    public static String readTextFileWithFallback(Path path) throws IOException {
        String raw;
        try {
            raw = Files.readString(path, StandardCharsets.UTF_8);
        } catch (CharacterCodingException ex) {
            raw = Files.readString(path, MS932);
        }
        if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
            raw = raw.substring(1);
        }
        if (raw.indexOf('\0') >= 0 || raw.indexOf('\u001A') >= 0) {
            raw = raw.replace("\0", "").replace("\u001A", "");
        }
        return raw;
    }

    public static Map<ParamKey, Double> parseFanucText(String text, Series series) {
        return parseFanucTextDetailed(text, series).values();
    }

    public static ParseResult parseFanucTextDetailed(String text, Series series) {
        Map<ParamKey, Double> parsed = new TreeMap<>();
        Set<Integer> bitNumbers = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) {
            return new ParseResult(parsed, bitNumbers);
        }
        String sanitized = text;
        if (!sanitized.isEmpty() && sanitized.charAt(0) == '\uFEFF') {
            sanitized = sanitized.substring(1);
        }
        sanitized = sanitized.replace("\0", "").replace("\u001A", "");
        String[] lines = sanitized.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || "%".equals(line)) {
                continue;
            }
            int paren = line.indexOf('(');
            if (paren >= 0) {
                line = line.substring(0, paren).trim();
            }
            int semi = line.indexOf(';');
            if (semi >= 0) {
                line = line.substring(0, semi).trim();
            }
            if (line.isEmpty()) {
                continue;
            }
            Matcher hm = PARAM_LINE_HEADER.matcher(line);
            if (!hm.matches()) {
                continue;
            }
            int paramNum;
            try {
                paramNum = Integer.parseInt(hm.group(1));
            } catch (NumberFormatException ex) {
                continue;
            }
            String rest = hm.group(2).trim();
            if (rest.isEmpty()) {
                continue;
            }
            ParamDef def = findDefinition(series, paramNum);
            boolean defIsBit = (def != null) && def.isBit();

            Matcher tm = QUALIFIER_VALUE_TOKEN.matcher(rest);
            int currentAxis = 0;
            boolean skipPath = false;
            while (tm.find()) {
                char code = Character.toUpperCase(tm.group(1).charAt(0));
                String rawVal = tm.group(2);
                switch (code) {
                    case 'Q' -> {
                        try {
                            int pathNum = Integer.parseInt(rawVal);
                            if (pathNum > 1) {
                                skipPath = true;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    case 'L' -> currentAxis = 0;
                    case 'A' -> {
                        try {
                            currentAxis = Math.max(0, Integer.parseInt(rawVal));
                        } catch (NumberFormatException ignored) {
                            currentAxis = 0;
                        }
                    }
                    case 'S', 'T' -> {
                        try {
                            int idx = Integer.parseInt(rawVal);
                            currentAxis = (idx <= 1) ? 0 : idx;
                        } catch (NumberFormatException ignored) {
                            currentAxis = 0;
                        }
                    }
                    case 'P', 'M', 'I' -> {
                        if (skipPath) {
                            continue;
                        }
                        boolean treatAsBit = EIGHT_BIT_PATTERN.matcher(rawVal).matches()
                                && (def == null || defIsBit);
                        double val;
                        if (treatAsBit) {
                            val = parseBitString(rawVal);
                            bitNumbers.add(paramNum);
                        } else {
                            try {
                                val = Double.parseDouble(rawVal);
                            } catch (NumberFormatException ex) {
                                continue;
                            }
                        }
                        if (Double.isFinite(val)) {
                            parsed.put(new ParamKey(paramNum, currentAxis), val);
                        }
                    }
                    default -> {
                    }
                }
                if (skipPath) {
                    break;
                }
            }
        }
        return new ParseResult(parsed, bitNumbers);
    }

    public static String exportFanucText(Series series, Map<ParamKey, Double> params) {
        return exportFanucText(series, params, Set.of());
    }

    public static String exportFanucText(Series series, Map<ParamKey, Double> params,
            Set<Integer> extraBitParams) {
        StringBuilder sb = new StringBuilder();
        sb.append("%\n");
        sb.append("(FANUC PARAMETERS - ").append(series.name()).append(")\n");
        Map<Integer, List<ParamKey>> grouped = new TreeMap<>();
        for (ParamKey key : params.keySet()) {
            grouped.computeIfAbsent(key.number(), k -> new ArrayList<>()).add(key);
        }
        for (Map.Entry<Integer, List<ParamKey>> entry : grouped.entrySet()) {
            int num = entry.getKey();
            ParamDef def = findDefinition(series, num);
            boolean isBit = ((def != null) && def.isBit())
                    || ((extraBitParams != null) && extraBitParams.contains(num));
            List<ParamKey> keys = entry.getValue();
            if ((keys.size() == 1) && (keys.get(0).axis() == 0)) {
                double val = params.getOrDefault(keys.get(0), 0.0d);
                sb.append(String.format(Locale.ROOT, "N%05d P %s%n",
                        num, isBit ? formatBits(val) : formatNumeric(val)));
            } else {
                sb.append(String.format(Locale.ROOT, "N%05d", num));
                for (ParamKey k : keys) {
                    double val = params.getOrDefault(k, 0.0d);
                    if (k.axis() > 0) {
                        sb.append(String.format(Locale.ROOT, " A%d P %s",
                                k.axis(), isBit ? formatBits(val) : formatNumeric(val)));
                    } else {
                        sb.append(" P ").append(isBit ? formatBits(val) : formatNumeric(val));
                    }
                }
                sb.append('\n');
            }
        }
        sb.append("%\n");
        return sb.toString();
    }

    private static String formatNumeric(double val) {
        if (Math.abs(val - Math.rint(val)) < 1e-9d) {
            return Long.toString(Math.round(val));
        }
        return String.format(Locale.ROOT, "%.4f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    public static Map<ParamKey, Double> importJson(String json, Series series) {
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException("Invalid parameter JSON: " + ex.getMessage(), ex);
        }
        Map<ParamKey, Double> out = new TreeMap<>();
        if (root.isJsonArray()) {
            for (JsonElement elem : root.getAsJsonArray()) {
                if (!elem.isJsonObject()) {
                    throw new IllegalArgumentException("Parameter entry must be a JSON object");
                }
                JsonObject obj = elem.getAsJsonObject();
                int num = obj.get("number").getAsInt();
                int ax = obj.has("axis") ? obj.get("axis").getAsInt() : 0;
                double val = parseJsonParamValue(obj.get("value"), findDefinition(series, num));
                out.put(new ParamKey(num, Math.max(0, ax)), val);
            }
            return out;
        }
        if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            JsonElement target = obj.has("parameters") ? obj.get("parameters") : obj;
            if (target.isJsonArray()) {
                return importJson(target.toString(), series);
            }
            if (target.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : target.getAsJsonObject().entrySet()) {
                    ParamKey key = ParamKey.parseStorageKey(entry.getKey());
                    double val = parseJsonParamValue(entry.getValue(), findDefinition(series, key.number()));
                    out.put(key, val);
                }
                return out;
            }
        }
        throw new IllegalArgumentException("Expected JSON object or array for parameters");
    }

    static double parseJsonParamValue(JsonElement elem, ParamDef def) {
        if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
            String s = elem.getAsString().trim();
            if (EIGHT_BIT_PATTERN.matcher(s).matches() && (def == null || def.isBit())) {
                return parseBitString(s);
            }
            return Double.parseDouble(s);
        }
        double v = elem.getAsDouble();
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException("Non-finite parameter value");
        }
        return v;
    }

    public static JsonArray toJsonArray(Series series, List<String> axes, Map<ParamKey, Double> params) {
        return toJsonArray(series, axes, params, Set.of());
    }

    public static JsonArray toJsonArray(Series series, List<String> axes, Map<ParamKey, Double> params,
            Set<Integer> extraBitParams) {
        Map<Integer, ParamDef> defs = definitionsFor(series);
        JsonArray arr = new JsonArray();
        Map<ParamKey, Double> merged = new TreeMap<>(params);
        for (ParamDef def : defs.values()) {
            if (def.isAxis()) {
                int axCount = Math.min(4, Math.max(1, axes.size()));
                for (int ax = 1; ax <= axCount; ax++) {
                    merged.putIfAbsent(new ParamKey(def.number(), ax), 0.0d);
                }
            } else {
                merged.putIfAbsent(new ParamKey(def.number(), 0), 0.0d);
            }
        }
        for (Map.Entry<ParamKey, Double> e : merged.entrySet()) {
            ParamKey k = e.getKey();
            double v = e.getValue();
            ParamDef def = defs.get(k.number());
            boolean extraBit = (extraBitParams != null) && extraBitParams.contains(k.number());
            JsonObject obj = new JsonObject();
            obj.addProperty("number", k.number());
            obj.addProperty("axis", k.axis());
            if (k.axis() > 0) {
                obj.addProperty("axisName", FanucVariableMap.axisAt(axes, k.axis()));
            }
            obj.addProperty("value", v);
            if (def != null) {
                obj.addProperty("name", def.name());
                obj.addProperty("category", def.category());
                obj.addProperty("kind", def.kind().name());
                obj.addProperty("description", def.description());
                if (def.isBit()) {
                    obj.addProperty("bits", formatBits(v));
                    JsonArray bitArr = new JsonArray();
                    for (String bn : def.bitNames()) {
                        bitArr.add(bn);
                    }
                    obj.add("bitNames", bitArr);
                }
            } else {
                obj.addProperty("name", "Param #" + k.number());
                obj.addProperty("category", "Custom");
                if (extraBit) {
                    obj.addProperty("kind", ValueKind.BIT.name());
                    obj.addProperty("bits", formatBits(v));
                } else {
                    obj.addProperty("kind", k.axis() > 0 ? ValueKind.AXIS_REAL.name() : ValueKind.REAL.name());
                }
                obj.addProperty("description", "");
            }
            arr.add(obj);
        }
        return arr;
    }

    public static JsonObject exportJsonObject(Series series, List<String> axes, Map<ParamKey, Double> params) {
        return exportJsonObject(series, axes, params, Set.of());
    }

    public static JsonObject exportJsonObject(Series series, List<String> axes, Map<ParamKey, Double> params,
            Set<Integer> extraBitParams) {
        JsonObject root = describeSeries(series);
        root.add("parameters", toJsonArray(series, axes, params, extraBitParams));
        return root;
    }
}
