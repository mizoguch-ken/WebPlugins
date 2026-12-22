package ken.mizoguch.webviewer.ncsim;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java converter from HOMAG woodWOP {@code .mpr} / {@code .mprx} panel programs
 * into executable ISO G-code with panel stock dimensions.
 */
public final class HomagMprConverter {

    public record ConversionResult(
            String gcode,
            double stockLengthX,
            double stockWidthY,
            double stockThicknessZ,
            int operationCount) {
    }

    public record DetailedConversionResult(
            String gcode,
            int[] lineMap,
            Map<String, Double> resolvedVars,
            double stockLengthX,
            double stockWidthY,
            double stockThicknessZ,
            int operationCount) {
    }

    private static final class LineEmitter {
        private final StringBuilder sb = new StringBuilder();
        private final List<Integer> lineNums = new ArrayList<>();

        void emit(int nativeLine, String text) {
            String[] parts = text.split("\\r?\\n", -1);
            for (int i = 0; i < parts.length; i++) {
                if ((i == parts.length - 1) && parts[i].isEmpty()) {
                    continue;
                }
                sb.append(parts[i]).append('\n');
                lineNums.add(Math.max(1, nativeLine));
            }
        }

        String text() {
            return sb.toString();
        }

        int[] lineMap() {
            int[] arr = new int[lineNums.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = lineNums.get(i);
            }
            return arr;
        }
    }

    private static final class ContourElement {
        String kind = "KP";
        double x;
        double y;
        double z;
        double r;
        double i;
        double j;
        int dir = 0; // 0 = CW, 1 = CCW
    }

    private static final Pattern CONTOUR_HEADER = Pattern.compile("^\\](\\d+)");
    private static final Pattern ELEMENT_HEADER = Pattern.compile("^\\$E(\\d+)");
    private static final Pattern REF_PAIR = Pattern.compile("(\\d+):(\\d+)");
    private static final Pattern KV_LINE = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.*)$");

    private static final double SAFE_Z_MM = 20.0d;
    private static final double DEFAULT_SPINDLE_RPM = 18000.0d;
    private static final double DEFAULT_PLUNGE_FEED = 3000.0d;
    private static final double DEFAULT_ROUTE_FEED = 8000.0d;

    private HomagMprConverter() {
    }

    public static boolean isMprContent(String content) {
        if ((content == null) || content.isBlank()) {
            return false;
        }
        String cleaned = stripBomAndNul(content);
        boolean hasHeader = false;
        boolean hasSection = false;
        String[] lines = cleaned.split("\\r?\\n|\\r");
        int limit = Math.min(lines.length, 200);
        for (int i = 0; i < limit; i++) {
            String t = lines[i].trim();
            if (t.startsWith("[H")) {
                hasHeader = true;
            } else if (t.startsWith("<100") || t.startsWith("<101") || t.startsWith("<102")
                    || t.startsWith("<103") || t.startsWith("<105") || t.startsWith("<109")
                    || t.startsWith("<112") || t.startsWith("[001") || CONTOUR_HEADER.matcher(t).find()) {
                hasSection = true;
            }
            if (hasHeader && hasSection) {
                return true;
            }
        }
        return false;
    }

    public static ConversionResult convert(String mprContent) {
        DetailedConversionResult d = convertDetailed(mprContent);
        return new ConversionResult(d.gcode(), d.stockLengthX(), d.stockWidthY(), d.stockThicknessZ(), d.operationCount());
    }

    public static DetailedConversionResult convertDetailed(String mprContent) {
        if (mprContent == null) {
            throw new IllegalArgumentException("Empty MPR content");
        }
        String cleaned = stripBomAndNul(mprContent);
        String[] lines = cleaned.split("\\r?\\n|\\r");

        Map<String, String> rawVars = new LinkedHashMap<>();
        Map<String, Double> vars = new LinkedHashMap<>();
        Map<Integer, Map<Integer, ContourElement>> contours = new LinkedHashMap<>();
        List<Map.Entry<String, Map<String, String>>> ops = new ArrayList<>();
        List<Integer> opLines = new ArrayList<>();

        double stockX = 800.0d;
        double stockY = 400.0d;
        double stockZ = 19.0d;

        String sectionKind = "";
        Map<String, String> currentMap = null;
        int currentContourId = -1;
        ContourElement currentElem = null;
        String currentElemKind = "KP";

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            String line = lines[lineIdx].trim();
            if (line.isEmpty() || "!".equals(line)) {
                continue;
            }
            if (line.startsWith("[")) {
                if (line.startsWith("[001") || line.startsWith("[V")) {
                    sectionKind = "VARS";
                    currentMap = rawVars;
                } else {
                    sectionKind = "";
                    currentMap = null;
                }
                currentContourId = -1;
                currentElem = null;
                continue;
            }
            Matcher cm = CONTOUR_HEADER.matcher(line);
            if (cm.find()) {
                sectionKind = "CONTOUR";
                currentContourId = Integer.parseInt(cm.group(1));
                contours.computeIfAbsent(currentContourId, k -> new LinkedHashMap<>());
                currentElem = null;
                currentMap = null;
                continue;
            }
            if (line.startsWith("<")) {
                sectionKind = "OP";
                currentContourId = -1;
                currentElem = null;
                currentMap = new LinkedHashMap<>();
                ops.add(Map.entry(line, currentMap));
                opLines.add(lineIdx + 1);
                continue;
            }
            if ("CONTOUR".equals(sectionKind)) {
                Matcher em = ELEMENT_HEADER.matcher(line);
                if (em.find()) {
                    int elemId = Integer.parseInt(em.group(1));
                    currentElem = new ContourElement();
                    contours.get(currentContourId).put(elemId, currentElem);
                    currentElemKind = "KP";
                    continue;
                }
                if ((currentElem != null) && ("KP".equals(line) || "KL".equals(line) || "KA".equals(line))) {
                    currentElem.kind = line;
                    currentElemKind = line;
                    continue;
                }
                if (currentElem != null) {
                    Matcher km = KV_LINE.matcher(line);
                    if (km.matches()) {
                        String k = km.group(1).toUpperCase(Locale.ROOT);
                        String vStr = unquote(km.group(2).trim());
                        double v = evalExpr(vStr, vars, 0.0d);
                        switch (k) {
                            case "X" -> currentElem.x = v;
                            case "Y" -> currentElem.y = v;
                            case "Z" -> currentElem.z = v;
                            case "R" -> currentElem.r = v;
                            case "I" -> currentElem.i = v;
                            case "J" -> currentElem.j = v;
                            case "DS", "DIR" -> currentElem.dir = (int) Math.rint(v);
                            default -> {
                            }
                        }
                        if (currentElemKind != null) {
                            currentElem.kind = currentElemKind;
                        }
                    }
                }
                continue;
            }
            if (currentMap != null) {
                Matcher km = KV_LINE.matcher(line);
                if (km.matches()) {
                    String key = km.group(1).toUpperCase(Locale.ROOT);
                    String val = unquote(km.group(2).trim());
                    currentMap.put(key, val);
                }
            }
        }

        // First pass: extract panel dimensions from <100 \WerkStck\
        for (Map.Entry<String, Map<String, String>> op : ops) {
            if (op.getKey().startsWith("<100")) {
                Map<String, String> m = op.getValue();
                stockX = evalExpr(m.get("LA"), vars, stockX);
                stockY = evalExpr(m.get("BR"), vars, stockY);
                stockZ = evalExpr(m.get("DI"), vars, stockZ);
                break;
            }
        }
        vars.put("_BSX", stockX);
        vars.put("_BSY", stockY);
        vars.put("_BSZ", stockZ);

        // Resolve user variables (two passes allow simple forward references)
        for (int pass = 0; pass < 3; pass++) {
            for (Map.Entry<String, String> e : rawVars.entrySet()) {
                double val = evalExpr(e.getValue(), vars, vars.getOrDefault(e.getKey(), 0.0d));
                vars.put(e.getKey(), val);
            }
        }

        // Re-evaluate stock dims in case LA/BR/DI referenced variables
        for (Map.Entry<String, Map<String, String>> op : ops) {
            if (op.getKey().startsWith("<100")) {
                Map<String, String> m = op.getValue();
                stockX = evalExpr(m.get("LA"), vars, stockX);
                stockY = evalExpr(m.get("BR"), vars, stockY);
                stockZ = evalExpr(m.get("DI"), vars, stockZ);
                vars.put("_BSX", stockX);
                vars.put("_BSY", stockY);
                vars.put("_BSZ", stockZ);
                break;
            }
        }

        int stockLine = 1;
        for (int oi = 0; oi < ops.size(); oi++) {
            if (ops.get(oi).getKey().startsWith("<100")) {
                stockLine = opLines.get(oi);
                break;
            }
        }
        Map<String, Double> displayVars = new LinkedHashMap<>();
        displayVars.put("LA", stockX);
        displayVars.put("BR", stockY);
        displayVars.put("DI", stockZ);
        displayVars.putAll(vars);

        LineEmitter out = new LineEmitter();
        out.emit(stockLine, "%HOMAG_MPR");
        out.emit(stockLine, String.format(Locale.ROOT, "(STOCK: LA=%.3f BR=%.3f DI=%.3f)", stockX, stockY, stockZ));
        out.emit(stockLine, "G21 G90 G17 G54");
        out.emit(stockLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
        out.emit(stockLine, String.format(Locale.ROOT, "M3 S%.0f", DEFAULT_SPINDLE_RPM));

        int opCount = 0;
        double currentTool = -1.0d;
        for (int oi = 0; oi < ops.size(); oi++) {
            Map.Entry<String, Map<String, String>> op = ops.get(oi);
            int opLine = opLines.get(oi);
            String header = op.getKey();
            Map<String, String> m = op.getValue();

            if (header.startsWith("<100")) {
                continue;
            }
            if (header.startsWith("<101")) {
                String comment = m.getOrDefault("KM", m.getOrDefault("TEXT", ""));
                if (!comment.isEmpty()) {
                    out.emit(opLine, "(KOMMENTAR: " + comment + ")");
                }
                continue;
            }
            if (header.startsWith("<102")) {
                // Vertical drilling (BohrVert)
                double xa = evalExpr(m.get("XA"), vars, 0.0d);
                double ya = evalExpr(m.get("YA"), vars, 0.0d);
                double ti = evalExpr(m.get("TI"), vars, 10.0d);
                int count = Math.max(1, (int) Math.rint(evalExpr(m.get("AN"), vars, 1.0d)));
                double ab = evalExpr(m.get("AB"), vars, 0.0d);
                double wiDeg = evalExpr(m.get("WI"), vars, 0.0d);
                double wiRad = Math.toRadians(wiDeg);
                double tool = evalExpr(m.get("T_"), vars, -1.0d);
                if ((tool > 0.0d) && (Math.abs(tool - currentTool) > 1e-6d)) {
                    out.emit(opLine, String.format(Locale.ROOT, "T%d M6", (int) Math.rint(tool)));
                    currentTool = tool;
                }
                out.emit(opLine, String.format(Locale.ROOT, "(BOHRVERT: X=%.3f Y=%.3f TI=%.3f AN=%d)",
                        xa, ya, ti, count));
                for (int i = 0; i < count; i++) {
                    double hx = xa + i * ab * Math.cos(wiRad);
                    double hy = ya + i * ab * Math.sin(wiRad);
                    out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", hx, hy, SAFE_Z_MM));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", -Math.abs(ti), DEFAULT_PLUNGE_FEED));
                    out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                }
                opCount++;
                continue;
            }
            if (header.startsWith("<103")) {
                // Horizontal edge drilling (BohrHoriz)
                double xa = evalExpr(m.get("XA"), vars, 0.0d);
                double ya = evalExpr(m.get("YA"), vars, 0.0d);
                double za = evalExpr(m.get("ZA"), vars, stockZ * 0.5d);
                double ti = Math.abs(evalExpr(m.get("TI"), vars, 20.0d));
                String bm = m.getOrDefault("BM", "XP").toUpperCase(Locale.ROOT);
                double zCoord = -Math.max(0.0d, stockZ - za);
                double dx = 0.0d;
                double dy = 0.0d;
                double approach = 10.0d;
                switch (bm) {
                    case "XP" -> dx = 1.0d;
                    case "XM" -> dx = -1.0d;
                    case "YP" -> dy = 1.0d;
                    case "YM" -> dy = -1.0d;
                    default -> dx = 1.0d;
                }
                out.emit(opLine, String.format(Locale.ROOT, "(BOHRHORIZ: %s X=%.3f Y=%.3f Z=%.3f TI=%.3f)",
                        bm, xa, ya, zCoord, ti));
                out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f",
                        xa - dx * approach, ya - dy * approach, SAFE_Z_MM));
                out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", zCoord));
                out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f",
                        xa + dx * ti, ya + dy * ti, DEFAULT_PLUNGE_FEED));
                out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f",
                        xa - dx * approach, ya - dy * approach));
                out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                opCount++;
                continue;
            }
            if (header.startsWith("<105")) {
                // Contour routing (Konturfraesen)
                String ea = m.get("EA");
                String ee = m.get("EE");
                if ((ea == null) || (ee == null)) {
                    continue;
                }
                Matcher ma = REF_PAIR.matcher(ea);
                Matcher me = REF_PAIR.matcher(ee);
                if (!ma.find() || !me.find()) {
                    continue;
                }
                int cId = Integer.parseInt(ma.group(1));
                int eStart = Integer.parseInt(ma.group(2));
                int eEnd = Integer.parseInt(me.group(2));
                Map<Integer, ContourElement> cMap = contours.get(cId);
                if ((cMap == null) || cMap.isEmpty()) {
                    continue;
                }
                double tool = evalExpr(m.get("T_"), vars, 101.0d);
                if ((tool > 0.0d) && (Math.abs(tool - currentTool) > 1e-6d)) {
                    out.emit(opLine, String.format(Locale.ROOT, "T%d M6", (int) Math.rint(tool)));
                    currentTool = tool;
                }
                double finalZ = resolveZaDepth(m.get("ZA"), vars, stockZ);
                double rawFeed = evalExpr(m.get("F_"), vars, DEFAULT_ROUTE_FEED / 1000.0d);
                double feedMmMin = (rawFeed > 0.0d && rawFeed < 200.0d) ? (rawFeed * 1000.0d) : Math.max(100.0d, rawFeed);
                int passes = Math.max(1, (int) Math.rint(evalExpr(m.get("ANZZST"), vars, 1.0d)));
                out.emit(opLine, String.format(Locale.ROOT, "(KONTURFRAESEN: C%d E%d..E%d Z=%.3f PASSES=%d)",
                        cId, eStart, eEnd, finalZ, passes));
                for (int pass = 1; pass <= passes; pass++) {
                    double pz = finalZ * ((double) pass / (double) passes);
                    ContourElement startEl = cMap.get(eStart);
                    if (startEl == null) {
                        continue;
                    }
                    out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", startEl.x, startEl.y, SAFE_Z_MM));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", pz, DEFAULT_PLUNGE_FEED));
                    for (int ei = eStart + 1; ei <= eEnd; ei++) {
                        ContourElement el = cMap.get(ei);
                        if (el == null) {
                            continue;
                        }
                        if ("KA".equals(el.kind)) {
                            String gArc = (el.dir == 1) ? "G3" : "G2";
                            if (Math.abs(el.r) > 1e-6d) {
                                out.emit(opLine, String.format(Locale.ROOT, "%s X%.3f Y%.3f R%.3f F%.0f",
                                        gArc, el.x, el.y, Math.abs(el.r), feedMmMin));
                            } else {
                                out.emit(opLine, String.format(Locale.ROOT, "%s X%.3f Y%.3f I%.3f J%.3f F%.0f",
                                        gArc, el.x, el.y, el.i, el.j, feedMmMin));
                            }
                        } else {
                            out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f", el.x, el.y, feedMmMin));
                        }
                    }
                    out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                }
                opCount++;
                continue;
            }
            if (header.startsWith("<109")) {
                // Groove / Saw cut (Nuten)
                double xa = evalExpr(m.get("XA"), vars, 0.0d);
                double ya = evalExpr(m.get("YA"), vars, 0.0d);
                double xe = evalExpr(m.get("XE"), vars, xa);
                double ye = evalExpr(m.get("YE"), vars, ya);
                double ti = Math.abs(evalExpr(m.get("TI"), vars, 5.0d));
                double tool = evalExpr(m.get("T_"), vars, -1.0d);
                double rawFeed = evalExpr(m.get("F_"), vars, DEFAULT_ROUTE_FEED / 1000.0d);
                double feedMmMin = (rawFeed > 0.0d && rawFeed < 200.0d) ? (rawFeed * 1000.0d) : Math.max(100.0d, rawFeed);
                if ((tool > 0.0d) && (Math.abs(tool - currentTool) > 1e-6d)) {
                    out.emit(opLine, String.format(Locale.ROOT, "T%d M6", (int) Math.rint(tool)));
                    currentTool = tool;
                }
                out.emit(opLine, String.format(Locale.ROOT, "(NUTEN: (%.3f,%.3f)->(%.3f,%.3f) TI=%.3f)",
                        xa, ya, xe, ye, ti));
                out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", xa, ya, SAFE_Z_MM));
                out.emit(opLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", -ti, DEFAULT_PLUNGE_FEED));
                out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f", xe, ye, feedMmMin));
                out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                opCount++;
                continue;
            }
            if (header.startsWith("<112")) {
                // Rectangular pocket (Tasche)
                double cx = evalExpr(m.get("XA"), vars, 0.0d);
                double cy = evalExpr(m.get("YA"), vars, 0.0d);
                double la = Math.max(1.0d, evalExpr(m.get("LA"), vars, 50.0d));
                double br = Math.max(1.0d, evalExpr(m.get("BR"), vars, 50.0d));
                double ti = Math.abs(evalExpr(m.get("TI"), vars, 5.0d));
                double stepRatio = Math.max(0.1d, Math.min(0.95d, evalExpr(m.get("XY"), vars, 0.5d)));
                double tool = evalExpr(m.get("T_"), vars, -1.0d);
                if ((tool > 0.0d) && (Math.abs(tool - currentTool) > 1e-6d)) {
                    out.emit(opLine, String.format(Locale.ROOT, "T%d M6", (int) Math.rint(tool)));
                    currentTool = tool;
                }
                double halfX = la * 0.5d;
                double halfY = br * 0.5d;
                double step = Math.max(2.0d, Math.min(la, br) * stepRatio * 0.25d);
                out.emit(opLine, String.format(Locale.ROOT, "(TASCHE: C=(%.3f,%.3f) %.3fx%.3f TI=%.3f)",
                        cx, cy, la, br, ti));
                out.emit(opLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", cx, cy, SAFE_Z_MM));
                out.emit(opLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", -ti, DEFAULT_PLUNGE_FEED));
                int rings = Math.max(1, (int) Math.ceil(Math.max(halfX, halfY) / step));
                for (int r = 1; r <= rings; r++) {
                    double frac = (double) r / (double) rings;
                    double rx = halfX * frac;
                    double ry = halfY * frac;
                    out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f", cx - rx, cy - ry, DEFAULT_ROUTE_FEED));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f", cx + rx, cy - ry));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f", cx + rx, cy + ry));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f", cx - rx, cy + ry));
                    out.emit(opLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f", cx - rx, cy - ry));
                }
                out.emit(opLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                opCount++;
            }
        }

        int endLine = Math.max(1, lines.length);
        out.emit(endLine, "M5");
        out.emit(endLine, "M30");
        return new DetailedConversionResult(out.text(), out.lineMap(), displayVars, stockX, stockY, stockZ, opCount);
    }

    private static double resolveZaDepth(String raw, Map<String, Double> vars, double stockZ) {
        if ((raw == null) || raw.isBlank()) {
            return -5.0d;
        }
        String t = raw.trim();
        if (t.startsWith("@")) {
            return evalExpr(t.substring(1), vars, -5.0d);
        }
        double val = evalExpr(t, vars, 0.0d);
        return (val > 0.0d) ? (val - stockZ) : val;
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

    private static String unquote(String s) {
        if ((s.length() >= 2) && (s.charAt(0) == '"') && (s.charAt(s.length() - 1) == '"')) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static double evalExpr(String raw, Map<String, Double> vars, double fallback) {
        if ((raw == null) || raw.isBlank()) {
            return fallback;
        }
        try {
            ExprEval ev = new ExprEval(raw.trim(), vars);
            double v = ev.parseExpr();
            return Double.isFinite(v) ? v : fallback;
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static final class ExprEval {
        private final String s;
        private final Map<String, Double> vars;
        private int pos;

        ExprEval(String s, Map<String, Double> vars) {
            this.s = s;
            this.vars = vars;
        }

        private void skip() {
            while ((pos < s.length()) && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        double parseExpr() {
            double left = parseTerm();
            while (true) {
                skip();
                if (pos >= s.length()) return left;
                char c = s.charAt(pos);
                if (c == '+') {
                    pos++;
                    left += parseTerm();
                } else if (c == '-') {
                    pos++;
                    left -= parseTerm();
                } else {
                    return left;
                }
            }
        }

        private double parseTerm() {
            double left = parseFactor();
            while (true) {
                skip();
                if (pos >= s.length()) return left;
                char c = s.charAt(pos);
                if (c == '*') {
                    pos++;
                    left *= parseFactor();
                } else if (c == '/') {
                    pos++;
                    double r = parseFactor();
                    if (Math.abs(r) < 1e-12d) return 0.0d;
                    left /= r;
                } else {
                    return left;
                }
            }
        }

        private double parseFactor() {
            skip();
            if (pos >= s.length()) return 0.0d;
            char c = s.charAt(pos);
            if (c == '+') {
                pos++;
                return parseFactor();
            }
            if (c == '-') {
                pos++;
                return -parseFactor();
            }
            if (c == '(') {
                pos++;
                double v = parseExpr();
                skip();
                if ((pos < s.length()) && (s.charAt(pos) == ')')) pos++;
                return v;
            }
            if (Character.isDigit(c) || (c == '.')) {
                int start = pos;
                while ((pos < s.length()) && (Character.isDigit(s.charAt(pos)) || (s.charAt(pos) == '.'))) {
                    pos++;
                }
                if ((pos < s.length()) && ((s.charAt(pos) == 'E') || (s.charAt(pos) == 'e'))) {
                    pos++;
                    if ((pos < s.length()) && ((s.charAt(pos) == '+') || (s.charAt(pos) == '-'))) pos++;
                    while ((pos < s.length()) && Character.isDigit(s.charAt(pos))) pos++;
                }
                return Double.parseDouble(s.substring(start, pos));
            }
            if (Character.isLetter(c) || (c == '_')) {
                int start = pos;
                while ((pos < s.length()) && (Character.isLetterOrDigit(s.charAt(pos)) || (s.charAt(pos) == '_'))) {
                    pos++;
                }
                String ident = s.substring(start, pos).toUpperCase(Locale.ROOT);
                skip();
                if ((pos < s.length()) && (s.charAt(pos) == '(')) {
                    pos++;
                    double a = parseExpr();
                    skip();
                    double b = 0.0d;
                    if ((pos < s.length()) && (s.charAt(pos) == ',')) {
                        pos++;
                        b = parseExpr();
                        skip();
                    }
                    if ((pos < s.length()) && (s.charAt(pos) == ')')) pos++;
                    return switch (ident) {
                        case "SIN" -> Math.sin(Math.toRadians(a));
                        case "COS" -> Math.cos(Math.toRadians(a));
                        case "TAN" -> Math.tan(Math.toRadians(a));
                        case "SQRT" -> Math.sqrt(Math.max(0.0d, a));
                        case "ABS" -> Math.abs(a);
                        case "MOD" -> (Math.abs(b) > 1e-12d) ? (a % b) : 0.0d;
                        default -> 0.0d;
                    };
                }
                return vars.getOrDefault(ident, 0.0d);
            }
            pos++;
            return 0.0d;
        }
    }
}
