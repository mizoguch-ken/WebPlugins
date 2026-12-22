package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser and format detector for Fanuc CNC backup files:
 * {@code MACRO.TXT} (G10 L85 IEEE-754 hex / decimal / SETVN),
 * {@code PITCH.TXT} (pitch error compensation N10000+ Q P),
 * {@code TOOLOFST.TXT} (G10 L10-L13 milling and lathe tool offsets),
 * and {@code CNC-PARA.TXT} (fallback).
 */
public final class FanucBackupParser {

    public enum BackupKind {
        CNC_PARAMETERS,
        MACRO_VARIABLES,
        PITCH_ERROR,
        TOOL_OFFSETS
    }

    public record MacroBackupResult(
            Map<Integer, Double> values,
            Set<Integer> vacantVariables,
            Map<Integer, String> names,
            int totalEntries) {
    }

    public record PitchKey(int point, int direction) implements Comparable<PitchKey> {
        @Override
        public int compareTo(PitchKey other) {
            int cmp = Integer.compare(this.point, other.point);
            return (cmp != 0) ? cmp : Integer.compare(this.direction, other.direction);
        }

        public int fanucNumber() {
            return 10000 + point;
        }
    }

    public record PitchBackupResult(Map<PitchKey, Integer> entries, int nonZeroCount) {
    }

    public record ToolOffsetEntry(
            int number,
            Double lengthGeom,
            Double lengthWear,
            Double radiusGeom,
            Double radiusWear,
            Double latheXGeom,
            Double latheXWear,
            Integer latheTipDir) {

        public boolean hasAnyNonZero() {
            return isNonZero(lengthGeom)
                    || isNonZero(lengthWear)
                    || isNonZero(radiusGeom)
                    || isNonZero(radiusWear)
                    || isNonZero(latheXGeom)
                    || isNonZero(latheXWear)
                    || ((latheTipDir != null) && (latheTipDir != 0));
        }

        private static boolean isNonZero(Double v) {
            return (v != null) && (Math.abs(v) > 1e-9d);
        }
    }

    public record ToolOffsetBackupResult(
            Map<Integer, ToolOffsetEntry> entries,
            int commandCount,
            int nonZeroOffsetCount) {
    }

    private static final Pattern DETECT_MACRO_L85 =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?(?:G9[01]\\s*)?G10\\s*(?:G9[01]\\s*)?L85(?![0-9])");
    private static final Pattern DETECT_SETVN =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?SETVN\\d+\\s*\\[");
    private static final Pattern DETECT_HASH_ASSIGN =
            Pattern.compile("^#\\d+\\s*=");
    private static final Pattern DETECT_TOOL_L =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?(?:G9[01]\\s*)?G10\\s*(?:G9[01]\\s*)?L1[0-3](?![0-9])");
    private static final Pattern DETECT_TOOL_P =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?(?:G9[01]\\s*)?G10\\s*(?:G9[01]\\s*)?P\\d+\\s*[XZUWRQ]");
    private static final Pattern PITCH_LINE =
            Pattern.compile("(?i)^N(\\d+)\\s*(?:Q(\\d+)\\s*)?P([+-]?\\d+)\\s*$");
    private static final Pattern EIGHT_BIT = Pattern.compile("^[01]{8}$");

    private static final Pattern MACRO_HEX =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?(?:G9[01]\\s*)?G10\\s*(?:G9[01]\\s*)?L85\\s*P(\\d+)\\s*\\(([0-9A-Fa-f]{16})\\)\\s*$");
    private static final Pattern MACRO_DEC =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?(?:G9[01]\\s*)?G10\\s*(?:G9[01]\\s*)?L85\\s*P(\\d+)\\s*R([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[Ee][+-]?\\d+)?)\\s*$");
    private static final Pattern MACRO_SETVN =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?SETVN(\\d+)\\s*\\[(.*)\\]\\s*$");
    private static final Pattern MACRO_ASSIGN =
            Pattern.compile("(?i)^(?:N\\d+\\s*)?#(\\d+)\\s*=\\s*(.+)$");
    private static final Pattern WORD_TOKEN =
            Pattern.compile("([A-Za-z])\\s*([+-]?[0-9.]+)");

    private FanucBackupParser() {
    }

    public static BackupKind detectKind(String content) {
        if (content == null) {
            return BackupKind.CNC_PARAMETERS;
        }
        String cleaned = stripBomAndNul(content).trim();
        if (cleaned.isEmpty() || cleaned.startsWith("{") || cleaned.startsWith("[")) {
            return BackupKind.CNC_PARAMETERS;
        }
        int scanned = 0;
        int nLineCount = 0;
        int pitchLineCount = 0;
        String[] lines = cleaned.split("\\r?\\n|\\r");
        for (String raw : lines) {
            String line = raw.trim();
            if (isIgnorableLine(line)) {
                continue;
            }
            if (DETECT_MACRO_L85.matcher(line).find()
                    || DETECT_SETVN.matcher(line).find()
                    || DETECT_HASH_ASSIGN.matcher(line).find()) {
                return BackupKind.MACRO_VARIABLES;
            }
            String noComment = stripComments(line).trim();
            if (noComment.isEmpty()) {
                continue;
            }
            if (DETECT_TOOL_L.matcher(noComment).find() || DETECT_TOOL_P.matcher(noComment).find()) {
                return BackupKind.TOOL_OFFSETS;
            }
            if ((noComment.charAt(0) == 'N') || (noComment.charAt(0) == 'n')) {
                nLineCount++;
                Matcher pm = PITCH_LINE.matcher(noComment);
                if (pm.matches()) {
                    String nStr = pm.group(1);
                    String qStr = pm.group(2);
                    String pStr = pm.group(3);
                    try {
                        int nNum = Integer.parseInt(nStr);
                        boolean validQ = (qStr == null) || "0".equals(qStr) || "1".equals(qStr);
                        boolean looksBit = (pStr.length() == 8) && EIGHT_BIT.matcher(pStr).matches();
                        if ((nNum >= 10000) && (nNum <= 19999) && validQ && !looksBit) {
                            pitchLineCount++;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            scanned++;
            if (scanned >= 60) {
                break;
            }
        }
        if ((nLineCount > 0) && (pitchLineCount == nLineCount)) {
            return BackupKind.PITCH_ERROR;
        }
        return BackupKind.CNC_PARAMETERS;
    }

    public static MacroBackupResult parseMacroVariables(String content) {
        Map<Integer, Double> values = new TreeMap<>();
        Set<Integer> vacant = new LinkedHashSet<>();
        Map<Integer, String> names = new TreeMap<>();
        if (content == null) {
            return new MacroBackupResult(values, vacant, names, 0);
        }
        String cleaned = stripBomAndNul(content);
        String trimmedAll = cleaned.trim();
        if (trimmedAll.startsWith("{")) {
            try {
                JsonElement rootEl = JsonParser.parseString(trimmedAll);
                if (rootEl.isJsonObject()) {
                    JsonObject obj = rootEl.getAsJsonObject();
                    JsonObject target = (obj.has("common") && obj.get("common").isJsonObject())
                            ? obj.getAsJsonObject("common") : obj;
                    for (Map.Entry<String, JsonElement> e : target.entrySet()) {
                        String key = e.getKey().trim();
                        if (key.startsWith("#")) {
                            key = key.substring(1).trim();
                        }
                        int varNum;
                        try {
                            varNum = Integer.parseInt(key);
                        } catch (NumberFormatException ex) {
                            continue;
                        }
                        JsonElement valEl = e.getValue();
                        if ((valEl == null) || valEl.isJsonNull()) {
                            values.remove(varNum);
                            vacant.add(varNum);
                        } else if (valEl.isJsonPrimitive()) {
                            try {
                                double v = valEl.getAsDouble();
                                if (Double.isFinite(v)) {
                                    vacant.remove(varNum);
                                    values.put(varNum, (v == 0.0d) ? 0.0d : v);
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    if (obj.has("names") && obj.get("names").isJsonObject()) {
                        for (Map.Entry<String, JsonElement> ne : obj.getAsJsonObject("names").entrySet()) {
                            try {
                                int varNum = Integer.parseInt(ne.getKey().trim());
                                if (ne.getValue().isJsonPrimitive()) {
                                    String name = ne.getValue().getAsString().trim();
                                    if (!name.isEmpty()) {
                                        names.put(varNum, name);
                                    }
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    return new MacroBackupResult(
                            Collections.unmodifiableMap(values),
                            Collections.unmodifiableSet(vacant),
                            Collections.unmodifiableMap(names),
                            values.size() + vacant.size());
                }
            } catch (JsonSyntaxException ignored) {
            }
        }
        String[] lines = cleaned.split("\\r?\\n|\\r");
        for (String raw : lines) {
            String line = raw.trim();
            if (isIgnorableLine(line)) {
                continue;
            }
            Matcher hexM = MACRO_HEX.matcher(line);
            if (hexM.matches()) {
                int varNum = Integer.parseInt(hexM.group(1));
                long bits = Long.parseUnsignedLong(hexM.group(2), 16);
                double val = Double.longBitsToDouble(bits);
                if ((bits == -1L) || !Double.isFinite(val)) {
                    values.remove(varNum);
                    vacant.add(varNum);
                } else {
                    if (val == 0.0d) {
                        val = 0.0d;
                    }
                    vacant.remove(varNum);
                    values.put(varNum, val);
                }
                continue;
            }
            String noComment = stripComments(line).trim();
            if (noComment.isEmpty()) {
                continue;
            }
            Matcher decM = MACRO_DEC.matcher(noComment);
            if (decM.matches()) {
                int varNum = Integer.parseInt(decM.group(1));
                double val;
                try {
                    val = Double.parseDouble(decM.group(2));
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (Double.isFinite(val)) {
                    if (val == 0.0d) {
                        val = 0.0d;
                    }
                    vacant.remove(varNum);
                    values.put(varNum, val);
                }
                continue;
            }
            Matcher vnM = MACRO_SETVN.matcher(noComment);
            if (vnM.matches()) {
                int startVar = Integer.parseInt(vnM.group(1));
                String[] parts = vnM.group(2).split(",", -1);
                for (int i = 0; i < parts.length; i++) {
                    String name = parts[i].trim();
                    if (!name.isEmpty()) {
                        names.put(startVar + i, name);
                    }
                }
                continue;
            }
            Matcher asM = MACRO_ASSIGN.matcher(noComment);
            if (asM.matches()) {
                int varNum = Integer.parseInt(asM.group(1));
                String rhs = asM.group(2).trim().toUpperCase(Locale.ROOT);
                if ("#0".equals(rhs) || "VACANT".equals(rhs) || "NULL".equals(rhs) || "EMPTY".equals(rhs)) {
                    values.remove(varNum);
                    vacant.add(varNum);
                } else {
                    try {
                        double val = Double.parseDouble(rhs);
                        if (Double.isFinite(val)) {
                            if (val == 0.0d) {
                                val = 0.0d;
                            }
                            vacant.remove(varNum);
                            values.put(varNum, val);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        int totalEntries = values.size() + vacant.size();
        return new MacroBackupResult(
                Collections.unmodifiableMap(values),
                Collections.unmodifiableSet(vacant),
                Collections.unmodifiableMap(names),
                totalEntries);
    }

    public static PitchBackupResult parsePitchError(String content) {
        Map<PitchKey, Integer> entries = new TreeMap<>();
        if (content == null) {
            return new PitchBackupResult(entries, 0);
        }
        String cleaned = stripBomAndNul(content);
        String[] lines = cleaned.split("\\r?\\n|\\r");
        for (String raw : lines) {
            String noComment = stripComments(raw).trim();
            if (isIgnorableLine(noComment)) {
                continue;
            }
            Matcher m = PITCH_LINE.matcher(noComment);
            if (!m.matches()) {
                continue;
            }
            try {
                int nNum = Integer.parseInt(m.group(1));
                int point = (nNum >= 10000) ? (nNum - 10000) : nNum;
                int dir = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 0;
                int comp = Integer.parseInt(m.group(3));
                entries.put(new PitchKey(point, dir), comp);
            } catch (NumberFormatException ignored) {
            }
        }
        int nonZero = 0;
        for (int v : entries.values()) {
            if (v != 0) {
                nonZero++;
            }
        }
        return new PitchBackupResult(Collections.unmodifiableMap(entries), nonZero);
    }

    public static String exportPitchErrorFanucText(Map<PitchKey, Integer> entries) {
        StringBuilder sb = new StringBuilder();
        sb.append("%\n");
        if (entries != null) {
            Map<PitchKey, Integer> sorted = new TreeMap<>(entries);
            for (Map.Entry<PitchKey, Integer> e : sorted.entrySet()) {
                PitchKey k = e.getKey();
                sb.append(String.format(Locale.ROOT, "N%05dQ%dP%d%n",
                        k.fanucNumber(), k.direction(), e.getValue()));
            }
        }
        sb.append("%\n");
        return sb.toString();
    }

    private static final class MutableOffset {
        Double lengthGeom;
        Double lengthWear;
        Double radiusGeom;
        Double radiusWear;
        Double latheXGeom;
        Double latheXWear;
        Integer latheTipDir;

        ToolOffsetEntry toImmutable(int num) {
            return new ToolOffsetEntry(num, lengthGeom, lengthWear, radiusGeom, radiusWear,
                    latheXGeom, latheXWear, latheTipDir);
        }
    }

    public static ToolOffsetBackupResult parseToolOffsets(String content) {
        Map<Integer, MutableOffset> accMap = new TreeMap<>();
        int commandCount = 0;
        if (content == null) {
            return new ToolOffsetBackupResult(Map.of(), 0, 0);
        }
        boolean absolute = true;
        String cleaned = stripBomAndNul(content);
        String[] lines = cleaned.split("\\r?\\n|\\r");
        for (String raw : lines) {
            String noComment = stripComments(raw).trim();
            if (isIgnorableLine(noComment)) {
                continue;
            }
            boolean hasG10 = false;
            boolean skipL = false;
            Integer lVal = null;
            Integer pVal = null;
            Double rVal = null;
            Double xVal = null;
            Double zVal = null;
            Double uVal = null;
            Double wVal = null;
            Double qVal = null;

            Matcher tm = WORD_TOKEN.matcher(noComment);
            while (tm.find()) {
                char code = Character.toUpperCase(tm.group(1).charAt(0));
                double v;
                try {
                    v = Double.parseDouble(tm.group(2));
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (!Double.isFinite(v)) {
                    continue;
                }
                switch (code) {
                    case 'G' -> {
                        int g = (int) Math.rint(v);
                        if (g == 10) {
                            hasG10 = true;
                        } else if (g == 90) {
                            absolute = true;
                        } else if (g == 91) {
                            absolute = false;
                        }
                    }
                    case 'L' -> {
                        int l = (int) Math.rint(v);
                        lVal = l;
                        if ((l == 2) || (l == 20) || (l == 50) || (l == 52) || (l == 85)) {
                            skipL = true;
                        }
                    }
                    case 'P' -> pVal = (int) Math.rint(v);
                    case 'R' -> rVal = v;
                    case 'X' -> xVal = v;
                    case 'Z' -> zVal = v;
                    case 'U' -> uVal = v;
                    case 'W' -> wVal = v;
                    case 'Q' -> qVal = v;
                    default -> {
                    }
                }
            }
            if (!hasG10 || skipL || (pVal == null) || (pVal <= 0)) {
                continue;
            }
            int lNum = (lVal != null) ? lVal : -1;
            if ((lNum >= 10) && (lNum <= 13)) {
                if (rVal == null) {
                    continue;
                }
                MutableOffset acc = accMap.computeIfAbsent(pVal, k -> new MutableOffset());
                switch (lNum) {
                    case 10 -> acc.lengthGeom = applyVal(acc.lengthGeom, rVal, absolute);
                    case 11 -> acc.lengthWear = applyVal(acc.lengthWear, rVal, absolute);
                    case 12 -> acc.radiusGeom = applyVal(acc.radiusGeom, rVal, absolute);
                    case 13 -> acc.radiusWear = applyVal(acc.radiusWear, rVal, absolute);
                    default -> {
                    }
                }
                commandCount++;
            } else if ((xVal != null) || (zVal != null) || (uVal != null) || (wVal != null) || (qVal != null)) {
                boolean geom = pVal >= 10001;
                int num = geom ? (pVal - 10000) : pVal;
                if (num <= 0) {
                    continue;
                }
                MutableOffset acc = accMap.computeIfAbsent(num, k -> new MutableOffset());
                if (xVal != null) {
                    if (geom) {
                        acc.latheXGeom = applyVal(acc.latheXGeom, xVal, absolute);
                    } else {
                        acc.latheXWear = applyVal(acc.latheXWear, xVal, absolute);
                    }
                }
                if (uVal != null) {
                    if (geom) {
                        acc.latheXGeom = applyVal(acc.latheXGeom, uVal, false);
                    } else {
                        acc.latheXWear = applyVal(acc.latheXWear, uVal, false);
                    }
                }
                if (zVal != null) {
                    if (geom) {
                        acc.lengthGeom = applyVal(acc.lengthGeom, zVal, absolute);
                    } else {
                        acc.lengthWear = applyVal(acc.lengthWear, zVal, absolute);
                    }
                }
                if (wVal != null) {
                    if (geom) {
                        acc.lengthGeom = applyVal(acc.lengthGeom, wVal, false);
                    } else {
                        acc.lengthWear = applyVal(acc.lengthWear, wVal, false);
                    }
                }
                if (rVal != null) {
                    if (geom) {
                        acc.radiusGeom = applyVal(acc.radiusGeom, rVal, absolute);
                    } else {
                        acc.radiusWear = applyVal(acc.radiusWear, rVal, absolute);
                    }
                }
                if (qVal != null) {
                    acc.latheTipDir = (int) Math.rint(qVal);
                }
                commandCount++;
            } else if (rVal != null) {
                MutableOffset acc = accMap.computeIfAbsent(pVal, k -> new MutableOffset());
                acc.lengthGeom = applyVal(acc.lengthGeom, rVal, absolute);
                commandCount++;
            }
        }
        Map<Integer, ToolOffsetEntry> result = new TreeMap<>();
        int nonZero = 0;
        for (Map.Entry<Integer, MutableOffset> e : accMap.entrySet()) {
            ToolOffsetEntry entry = e.getValue().toImmutable(e.getKey());
            result.put(e.getKey(), entry);
            if (entry.hasAnyNonZero()) {
                nonZero++;
            }
        }
        return new ToolOffsetBackupResult(Collections.unmodifiableMap(result), commandCount, nonZero);
    }

    private static double applyVal(Double current, double value, boolean absolute) {
        return absolute ? value : (((current != null) ? current : 0.0d) + value);
    }

    private static String stripBomAndNul(String content) {
        String s = content;
        if (!s.isEmpty() && (s.charAt(0) == '\uFEFF')) {
            s = s.substring(1);
        }
        if (s.indexOf('\0') >= 0) {
            s = s.replace("\0", "");
        }
        return s;
    }

    private static boolean isIgnorableLine(String trimmed) {
        if (trimmed.isEmpty() || "%".equals(trimmed) || trimmed.startsWith(";") || trimmed.startsWith("(")) {
            return true;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return "M02".equals(upper) || "M2".equals(upper) || "M30".equals(upper) || "M99".equals(upper);
    }

    private static String stripComments(String line) {
        StringBuilder sb = new StringBuilder(line.length());
        int depth = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
            } else if ((c == ';') && (depth == 0)) {
                break;
            } else if (depth == 0) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
