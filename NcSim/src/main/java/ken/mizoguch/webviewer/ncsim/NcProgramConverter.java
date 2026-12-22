package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java universal NC program format detector, importer (normalization to ISO G-code),
 * and mutual converter across metalworking CNC and woodworking panel formats.
 *
 * <p>Supported formats: Fanuc ISO/Macro B, ISO/RS-274-D, Siemens Sinumerik 840D,
 * Heidenhain Klartext, Okuma OSP, Mitsubishi M80/M800, Haas NGC, HOMAG ISO,
 * HOMAG woodWOP ({@code .mpr}), Biesse bSolid ({@code .cix}), and SCM Xilog ({@code .xxl}).
 */
public final class NcProgramConverter {

    public enum NcFormat {
        FANUC("fanuc", "Fanuc (ISO / Macro B)", ".nc"),
        ISO("iso", "ISO / RS-274-D", ".gcode"),
        SIEMENS_840D("siemens-840d", "Siemens Sinumerik 840D", ".mpf"),
        HEIDENHAIN("heidenhain", "Heidenhain Klartext", ".h"),
        OKUMA_OSP("okuma-osp", "Okuma OSP", ".min"),
        MITSUBISHI("mitsubishi", "Mitsubishi M80/M800", ".nc"),
        HAAS("haas", "Haas NGC", ".nc"),
        HOMAG_ISO("homag-iso", "HOMAG PowerControl / Homatic (ISO)", ".nc"),
        HOMAG_MPR("homag-mpr", "HOMAG woodWOP (MPR)", ".mpr"),
        BIESSE_CIX("biesse-cix", "Biesse bSolid / BiesseWorks (CIX)", ".cix"),
        SCM_XXL("scm-xxl", "SCM Xilog Plus / Maestro (XXL)", ".xxl");

        private final String id_;
        private final String displayName_;
        private final String extension_;

        NcFormat(String id, String displayName, String extension) {
            id_ = id;
            displayName_ = displayName;
            extension_ = extension;
        }

        public String id() {
            return id_;
        }

        public String displayName() {
            return displayName_;
        }

        public String extension() {
            return extension_;
        }

        public static NcFormat fromId(String raw) {
            if ((raw == null) || raw.isBlank()) {
                return null;
            }
            String key = raw.trim().toLowerCase(Locale.ROOT);
            if (key.startsWith(".")) {
                key = key.substring(1);
            }
            for (NcFormat fmt : values()) {
                if (fmt.id_.equals(key) || fmt.name().toLowerCase(Locale.ROOT).equals(key)) {
                    return fmt;
                }
            }
            return switch (key) {
                case "nc", "tap", "fanuc-mill" -> FANUC;
                case "gcode", "rs274" -> ISO;
                case "mpf", "spf", "siemens", "840d", "sinumerik" -> SIEMENS_840D;
                case "h", "tnc", "klartext" -> HEIDENHAIN;
                case "min", "okuma", "osp" -> OKUMA_OSP;
                case "m80", "m800" -> MITSUBISHI;
                case "homag", "powercontrol", "homatic" -> HOMAG_ISO;
                case "mpr", "mprx", "woodwop" -> HOMAG_MPR;
                case "cix", "biesse", "bsolid", "biesseworks" -> BIESSE_CIX;
                case "xxl", "scm", "xilog", "maestro" -> SCM_XXL;
                default -> null;
            };
        }

        public static JsonArray listJson() {
            JsonArray arr = new JsonArray();
            for (NcFormat fmt : values()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", fmt.id_);
                obj.addProperty("name", fmt.displayName_);
                obj.addProperty("extension", fmt.extension_);
                arr.add(obj);
            }
            return arr;
        }
    }

    public record StockBounds(
            double minX,
            double maxX,
            double minY,
            double maxY,
            double minZ,
            double maxZ) {

        public double lengthX() {
            return Math.max(0.0d, maxX - minX);
        }

        public double widthY() {
            return Math.max(0.0d, maxY - minY);
        }

        public double thicknessZ() {
            return Math.max(0.0d, maxZ - minZ);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("minX", minX);
            o.addProperty("maxX", maxX);
            o.addProperty("minY", minY);
            o.addProperty("maxY", maxY);
            o.addProperty("minZ", minZ);
            o.addProperty("maxZ", maxZ);
            o.addProperty("lengthX", lengthX());
            o.addProperty("widthY", widthY());
            o.addProperty("thicknessZ", thicknessZ());
            return o;
        }
    }

    public record NormalizedProgram(
            NcFormat sourceFormat,
            String isoGcode,
            StockBounds stockBounds,
            int operationCount,
            int[] isoLineToNativeLine,
            Map<String, Double> nativeVariables,
            Map<Integer, String> nativeVarNames) {

        public NormalizedProgram(
                NcFormat sourceFormat,
                String isoGcode,
                StockBounds stockBounds,
                int operationCount) {
            this(sourceFormat, isoGcode, stockBounds, operationCount, null, Map.of(), Map.of());
        }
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

    public record ConversionResult(
            NcFormat sourceFormat,
            NcFormat targetFormat,
            String output,
            StockBounds stockBounds,
            int operationCount,
            List<String> warnings) {

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("sourceFormat", sourceFormat.id());
            o.addProperty("targetFormat", targetFormat.id());
            o.addProperty("extension", targetFormat.extension());
            o.addProperty("output", output);
            o.addProperty("operationCount", operationCount);
            if (stockBounds != null) {
                o.add("stockBounds", stockBounds.toJson());
            }
            JsonArray w = new JsonArray();
            for (String msg : warnings) {
                w.add(msg);
            }
            o.add("warnings", w);
            return o;
        }
    }

    private static final double SAFE_Z_MM = 20.0d;
    private static final double DEFAULT_SPINDLE_RPM = 18000.0d;
    private static final double DEFAULT_PLUNGE_FEED = 2000.0d;
    private static final double DEFAULT_ROUTE_FEED = 6000.0d;

    private static final Pattern BIESSE_PARAM_PAIR = Pattern.compile("(?i)\\bPARAM\\s*,\\s*NAME\\s*=\\s*([^,\\s]+)\\s*,\\s*VALUE\\s*=\\s*(\"[^\"]*\"|[^,\\s)]+)");
    private static final Pattern BIESSE_PARAM = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(\"[^\"]*\"|[^,\\s)]+)");
    private static final Pattern SCM_PARAM = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(\"[^\"]*\"|[^\\s,;]+)");
    private static final Pattern HEIDENHAIN_LINE_NUM = Pattern.compile("^\\s*\\d+\\s+");
    private static final Pattern HEIDENHAIN_AXIS = Pattern.compile("([XYZABC])\\s*([+-]?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_R = Pattern.compile("\\bR\\s*([+-]?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_F = Pattern.compile("\\bF\\s*(\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_TOOL = Pattern.compile("^TOOL\\s+CALL\\s+(\\d+)(?:\\s+[XYZ])?(?:\\s+S\\s*(\\d+(?:\\.\\d+)?))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_LBL_DEF = Pattern.compile("^LBL\\s+(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_CALL_LBL = Pattern.compile("^CALL\\s+LBL\\s+(\\d+)(?:\\s+REP\\s+(\\d+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_Q_ASSIGN = Pattern.compile("^(?:FN\\s*0\\s*:\\s*)?Q(\\d+)\\s*=\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_Q_REF = Pattern.compile("\\bQ(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIDENHAIN_CYCL_PARAM = Pattern.compile("Q(\\d+)\\s*=\\s*([+-]?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_CYCLE = Pattern.compile("\\b(CYCLE8[123])\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_R_ASSIGN = Pattern.compile("^R(\\d+)\\s*=\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_R_REF = Pattern.compile("(?<![A-Za-z0-9_])([XYZABCIJK]=?)?R(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_T_NAMED = Pattern.compile("\\bT\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_D_WORD = Pattern.compile("\\bD\\s*(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIEMENS_MSG = Pattern.compile("\\bMSG\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_G15 = Pattern.compile("\\bG15\\s+H(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_G56 = Pattern.compile("\\bG56\\s+H(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_CALL = Pattern.compile("\\bCALL\\s+O([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_VC_REF = Pattern.compile("\\bVC(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_V_REF = Pattern.compile("\\bV(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OKUMA_NAT = Pattern.compile("^\\s*NAT(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIGITS_IN_TEXT = Pattern.compile("(\\d+)");

    private static final Pattern DETECT_BIESSE = Pattern.compile("(?im)(BEGIN\\s+ID\\s+CID3|BEGIN\\s+MAINDATA|BEGIN\\s+MACRO)");
    private static final Pattern DETECT_SCM = Pattern.compile("(?im)^\\s*H\\s+DX\\s*=");
    private static final Pattern DETECT_HEIDENHAIN = Pattern.compile("(?im)^\\s*(?:\\d+\\s+)?(BEGIN\\s+PGM|BLK\\s+FORM|TOOL\\s+CALL\\s+\\d+|L\\s+[XYZ][+-]?\\d)");
    private static final Pattern DETECT_SIEMENS = Pattern.compile("(?im)(\\bPROC\\s+|\\bCYCLE8[1-9]\\s*\\(|\\bG500\\b|\\bT\\s*=\\s*\"|\\bDEF\\s+REAL\\b|^\\s*RET\\s*$|^\\s*R\\d+\\s*=)");
    private static final Pattern DETECT_OKUMA = Pattern.compile("(?im)(\\bG15\\s+H\\d+\\b|\\bG56\\s+H\\d+\\b|\\bCALL\\s+O\\w+\\b|\\bVC\\d+\\s*=|^\\s*RTS\\s*$)");
    private static final Pattern DETECT_HOMAG_ISO = Pattern.compile("(?im)^%[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern DETECT_HOMAG_EQ = Pattern.compile("(?im)(\\b[XYZ]\\s*=\\s*[+-]?\\d|//)");
    private static final Pattern DETECT_FANUC_MACRO = Pattern.compile("(?im)(\\bG65\\s+P\\d+|#\\d+\\s*=|^\\s*O\\d{4,5}\\b)");

    private NcProgramConverter() {
    }

    public static NcFormat detectFormat(String content) {
        if ((content == null) || content.isBlank()) {
            return NcFormat.ISO;
        }
        String text = stripBomAndNul(content);
        if (HomagMprConverter.isMprContent(text)) {
            return NcFormat.HOMAG_MPR;
        }
        String head = (text.length() > 8192) ? text.substring(0, 8192) : text;
        if (DETECT_BIESSE.matcher(head).find()) {
            return NcFormat.BIESSE_CIX;
        }
        if (DETECT_SCM.matcher(head).find()) {
            return NcFormat.SCM_XXL;
        }
        if (DETECT_HEIDENHAIN.matcher(head).find()) {
            return NcFormat.HEIDENHAIN;
        }
        if (DETECT_SIEMENS.matcher(head).find()) {
            return NcFormat.SIEMENS_840D;
        }
        if (DETECT_OKUMA.matcher(head).find()) {
            return NcFormat.OKUMA_OSP;
        }
        if (DETECT_HOMAG_ISO.matcher(head).find() && DETECT_HOMAG_EQ.matcher(head).find()) {
            return NcFormat.HOMAG_ISO;
        }
        if (DETECT_FANUC_MACRO.matcher(head).find()) {
            return NcFormat.FANUC;
        }
        return NcFormat.ISO;
    }

    public static NormalizedProgram normalizeToIso(String content) {
        String text = (content != null) ? stripBomAndNul(content) : "";
        NcFormat fmt = detectFormat(text);
        return switch (fmt) {
            case HOMAG_MPR -> {
                HomagMprConverter.DetailedConversionResult conv = HomagMprConverter.convertDetailed(text);
                StockBounds bounds = new StockBounds(
                        0.0d, conv.stockLengthX(),
                        0.0d, conv.stockWidthY(),
                        -conv.stockThicknessZ(), 0.0d);
                yield new NormalizedProgram(fmt, conv.gcode(), bounds, conv.operationCount(),
                        conv.lineMap(), conv.resolvedVars(), Map.of());
            }
            case HEIDENHAIN -> normalizeHeidenhain(text);
            case BIESSE_CIX -> normalizeBiesseCix(text);
            case SCM_XXL -> normalizeScmXxl(text);
            case SIEMENS_840D -> normalizeSiemens840D(text);
            case OKUMA_OSP -> normalizeOkumaOsp(text);
            case FANUC, ISO, MITSUBISHI, HAAS, HOMAG_ISO -> new NormalizedProgram(fmt, text, null, 0);
        };
    }

    public static ConversionResult convert(String source, NcFormat targetFormat, GCodeTemplate template) {
        if (targetFormat == null) {
            throw new IllegalArgumentException("Target NC format is required");
        }
        String text = (source != null) ? stripBomAndNul(source) : "";
        NormalizedProgram norm = normalizeToIso(text);
        List<String> warnings = new ArrayList<>();

        GCodeTemplate dryTpl = selectDryRunTemplate(norm.sourceFormat(), template);
        GCodeEngine dryEngine = new GCodeEngine(new TemplateRegistry(), null);
        dryEngine.useTemplateDirect(dryTpl);
        dryEngine.loadNormalizedIso(norm.isoGcode(), norm.stockBounds());
        List<ToolpathSegment> segments = dryEngine.analyzedSegmentsList();
        dryEngine.close();

        StockBounds bounds = (norm.stockBounds() != null)
                ? norm.stockBounds()
                : inferStockBounds(segments);

        String output;
        int opCount;
        switch (targetFormat) {
            case HEIDENHAIN -> {
                output = emitHeidenhain(segments, bounds, norm.sourceFormat());
                opCount = countMotionSegments(segments);
            }
            case HOMAG_MPR -> {
                PanelExport exp = emitHomagMpr(segments, bounds);
                output = exp.text;
                opCount = exp.opCount;
                warnings.addAll(exp.warnings);
            }
            case BIESSE_CIX -> {
                PanelExport exp = emitBiesseCix(segments, bounds);
                output = exp.text;
                opCount = exp.opCount;
                warnings.addAll(exp.warnings);
            }
            case SCM_XXL -> {
                PanelExport exp = emitScmXxl(segments, bounds);
                output = exp.text;
                opCount = exp.opCount;
                warnings.addAll(exp.warnings);
            }
            case SIEMENS_840D -> {
                output = emitIsoFamily(segments, targetFormat, norm.sourceFormat());
                opCount = countMotionSegments(segments);
            }
            case OKUMA_OSP -> {
                output = emitIsoFamily(segments, targetFormat, norm.sourceFormat());
                opCount = countMotionSegments(segments);
            }
            case HOMAG_ISO -> {
                output = emitIsoFamily(segments, targetFormat, norm.sourceFormat());
                opCount = countMotionSegments(segments);
            }
            case FANUC, ISO, MITSUBISHI, HAAS -> {
                output = emitIsoFamily(segments, targetFormat, norm.sourceFormat());
                opCount = countMotionSegments(segments);
            }
            default -> throw new IllegalArgumentException("Unsupported target format: " + targetFormat);
        }

        return new ConversionResult(norm.sourceFormat(), targetFormat, output, bounds, opCount, warnings);
    }

    private static GCodeTemplate selectDryRunTemplate(NcFormat sourceFormat, GCodeTemplate requested) {
        TemplateRegistry reg = new TemplateRegistry();
        GCodeTemplate base = (requested != null) ? requested : reg.get("fanuc-mill");
        if (sourceFormat == NcFormat.HOMAG_MPR
                || sourceFormat == NcFormat.BIESSE_CIX
                || sourceFormat == NcFormat.SCM_XXL
                || sourceFormat == NcFormat.HOMAG_ISO) {
            GCodeTemplate router = reg.get("homag-powercontrol");
            if (router != null) {
                return router;
            }
        }
        return (base != null) ? base : reg.get("iso-mill");
    }

    // -------------------------------------------------------------------------
    // Importers: Heidenhain Klartext, Biesse CIX, SCM XXL, Siemens 840D, Okuma
    // -------------------------------------------------------------------------

    private static NormalizedProgram normalizeHeidenhain(String text) {
        String[] lines = text.split("\\r?\\n|\\r");
        LineEmitter out = new LineEmitter();
        Map<Integer, String> varNames = new LinkedHashMap<>();
        out.emit(1, "G21 G90 G17 G54");

        double minX = Double.NaN, maxX = Double.NaN;
        double minY = Double.NaN, maxY = Double.NaN;
        double minZ = Double.NaN, maxZ = Double.NaN;
        double ccX = 0.0d, ccY = 0.0d;
        boolean hasCc = false;
        double curX = 0.0d, curY = 0.0d;
        double cyclSafeDist = 2.0d;
        double cyclDepth = -10.0d;
        double cyclPeck = 0.0d;
        double cyclFeed = 300.0d;
        boolean inCycle200 = false;
        boolean hasCycle200 = false;
        int opCount = 0;
        boolean sawProgramEnd = false;
        boolean inSubLabel = false;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int nativeLine = lineIdx + 1;
            String line = lines[lineIdx].trim();
            if (line.isEmpty()) {
                continue;
            }
            // Strip leading line numbers like "0 ", "10 "
            line = HEIDENHAIN_LINE_NUM.matcher(line).replaceFirst("").trim();
            if (line.isEmpty()) {
                continue;
            }
            // Strip trailing comments
            int semi = line.indexOf(';');
            if (semi >= 0) {
                line = line.substring(0, semi).trim();
                if (line.isEmpty()) {
                    continue;
                }
            }
            String upper = line.toUpperCase(Locale.ROOT);

            if (upper.startsWith("BEGIN PGM")) {
                if (upper.contains("INCH")) {
                    out.emit(nativeLine, "G20");
                }
                continue;
            }
            if (upper.startsWith("END PGM")) {
                if (!sawProgramEnd && !inSubLabel) {
                    out.emit(nativeLine, "M5\nM30");
                    sawProgramEnd = true;
                }
                continue;
            }
            if (upper.startsWith("BLK FORM")) {
                Matcher am = HEIDENHAIN_AXIS.matcher(upper);
                while (am.find()) {
                    String axis = am.group(1).toUpperCase(Locale.ROOT);
                    double v = Double.parseDouble(am.group(2));
                    if (upper.contains("0.1")) {
                        switch (axis) {
                            case "X" -> minX = v;
                            case "Y" -> minY = v;
                            case "Z" -> minZ = v;
                            default -> {
                            }
                        }
                    } else if (upper.contains("0.2")) {
                        switch (axis) {
                            case "X" -> maxX = v;
                            case "Y" -> maxY = v;
                            case "Z" -> maxZ = v;
                            default -> {
                            }
                        }
                    }
                }
                continue;
            }
            Matcher tm = HEIDENHAIN_TOOL.matcher(line);
            if (tm.find()) {
                int toolNum = Integer.parseInt(tm.group(1));
                out.emit(nativeLine, "T" + toolNum + " M6");
                if (tm.group(2) != null) {
                    out.emit(nativeLine, "M3 S" + tm.group(2));
                }
                opCount++;
                continue;
            }
            if (upper.startsWith("CYCL DEF 200")) {
                inCycle200 = true;
                hasCycle200 = true;
                continue;
            }
            if (upper.startsWith("CYCL DEF ")) {
                inCycle200 = false;
                continue;
            }
            if (inCycle200 && upper.startsWith("Q")) {
                Matcher qm = HEIDENHAIN_CYCL_PARAM.matcher(line);
                if (qm.find()) {
                    int qn = Integer.parseInt(qm.group(1));
                    double qv = Double.parseDouble(qm.group(2));
                    switch (qn) {
                        case 200 -> cyclSafeDist = Math.abs(qv);
                        case 201 -> cyclDepth = (qv <= 0.0d) ? qv : -qv;
                        case 202 -> cyclPeck = Math.abs(qv);
                        case 206 -> cyclFeed = Math.max(10.0d, qv);
                        default -> {
                        }
                    }
                    continue;
                }
            }
            if (upper.startsWith("CYCL CALL")) {
                inCycle200 = false;
                if (hasCycle200) {
                    String gCycle = (cyclPeck > 0.01d && cyclPeck < Math.abs(cyclDepth)) ? "G83" : "G81";
                    out.emit(nativeLine, String.format(Locale.ROOT, "%s Z%.3f R%.3f%s F%.0f",
                            gCycle, cyclDepth, cyclSafeDist,
                            "G83".equals(gCycle) ? String.format(Locale.ROOT, " Q%.3f", cyclPeck) : "",
                            cyclFeed));
                    out.emit(nativeLine, "G80");
                    opCount++;
                }
                continue;
            }
            Matcher lDef = HEIDENHAIN_LBL_DEF.matcher(line);
            if (lDef.find()) {
                int lbl = Integer.parseInt(lDef.group(1));
                if (lbl == 0) {
                    out.emit(nativeLine, "M99");
                    inSubLabel = false;
                } else {
                    if (!sawProgramEnd) {
                        out.emit(nativeLine, "M5\nM30");
                        sawProgramEnd = true;
                    }
                    out.emit(nativeLine, "O" + lbl);
                    inSubLabel = true;
                }
                continue;
            }
            Matcher lCall = HEIDENHAIN_CALL_LBL.matcher(line);
            if (lCall.find()) {
                int lbl = Integer.parseInt(lCall.group(1));
                int rep = (lCall.group(2) != null) ? Math.max(1, Integer.parseInt(lCall.group(2))) : 1;
                if (rep > 1) {
                    out.emit(nativeLine, "M98 P" + lbl + " L" + rep);
                } else {
                    out.emit(nativeLine, "M98 P" + lbl);
                }
                opCount++;
                continue;
            }
            Matcher qAssign = HEIDENHAIN_Q_ASSIGN.matcher(line);
            if (qAssign.find()) {
                int qn = Integer.parseInt(qAssign.group(1));
                varNames.put(500 + qn, "Q" + qn);
                String rhs = translateHeidenhainQRefs(qAssign.group(2).trim(), varNames);
                out.emit(nativeLine, "#" + (500 + qn) + "=" + rhs);
                continue;
            }
            if (upper.startsWith("CC ")) {
                Matcher am = HEIDENHAIN_AXIS.matcher(upper);
                while (am.find()) {
                    String axis = am.group(1).toUpperCase(Locale.ROOT);
                    double v = Double.parseDouble(am.group(2));
                    if ("X".equals(axis)) ccX = v;
                    else if ("Y".equals(axis)) ccY = v;
                }
                hasCc = true;
                continue;
            }
            if (upper.startsWith("C ") || upper.startsWith("CR ")) {
                boolean ccw = !upper.contains("DR-");
                String gArc = ccw ? "G3" : "G2";
                StringBuilder sb = new StringBuilder(gArc);
                Double endX = null, endY = null, rad = null, feed = null;
                Matcher am = HEIDENHAIN_AXIS.matcher(upper);
                while (am.find()) {
                    String axis = am.group(1).toUpperCase(Locale.ROOT);
                    double v = Double.parseDouble(am.group(2));
                    if ("X".equals(axis)) {
                        endX = v;
                        sb.append(String.format(Locale.ROOT, " X%.3f", v));
                    } else if ("Y".equals(axis)) {
                        endY = v;
                        sb.append(String.format(Locale.ROOT, " Y%.3f", v));
                    } else if ("Z".equals(axis)) {
                        sb.append(String.format(Locale.ROOT, " Z%.3f", v));
                    }
                }
                Matcher rm = HEIDENHAIN_R.matcher(upper);
                if (rm.find()) {
                    rad = Double.parseDouble(rm.group(1));
                    sb.append(String.format(Locale.ROOT, " R%.3f", Math.abs(rad)));
                } else if (hasCc) {
                    sb.append(String.format(Locale.ROOT, " I%.3f J%.3f", ccX - curX, ccY - curY));
                }
                Matcher fm = HEIDENHAIN_F.matcher(upper);
                if (fm.find()) {
                    feed = Double.parseDouble(fm.group(1));
                    sb.append(String.format(Locale.ROOT, " F%.0f", feed));
                }
                appendTrailingMCodes(upper, sb);
                out.emit(nativeLine, sb.toString());
                if (endX != null) curX = endX;
                if (endY != null) curY = endY;
                opCount++;
                continue;
            }
            if (upper.startsWith("L ") || "L".equals(upper)) {
                boolean rapid = upper.contains("FMAX");
                StringBuilder sb = new StringBuilder(rapid ? "G0" : "G1");
                Matcher am = HEIDENHAIN_AXIS.matcher(upper);
                while (am.find()) {
                    String axis = am.group(1).toUpperCase(Locale.ROOT);
                    double v = Double.parseDouble(am.group(2));
                    sb.append(String.format(Locale.ROOT, " %s%.3f", axis, v));
                    if ("X".equals(axis)) curX = v;
                    else if ("Y".equals(axis)) curY = v;
                }
                if (!rapid) {
                    Matcher fm = HEIDENHAIN_F.matcher(upper);
                    if (fm.find()) {
                        sb.append(String.format(Locale.ROOT, " F%.0f", Double.parseDouble(fm.group(1))));
                    }
                }
                appendTrailingMCodes(upper, sb);
                out.emit(nativeLine, sb.toString());
                opCount++;
                continue;
            }
            if (upper.matches("^M\\d+(\\s+M\\d+)*$")) {
                out.emit(nativeLine, upper);
                if (upper.contains("M30") || upper.contains("M2")) {
                    sawProgramEnd = true;
                }
            }
        }

        if (!sawProgramEnd && !inSubLabel) {
            out.emit(Math.max(1, lines.length), "M5\nM30");
        }
        StockBounds bounds = (Double.isFinite(minX) && Double.isFinite(maxX)
                && Double.isFinite(minY) && Double.isFinite(maxY)
                && Double.isFinite(minZ) && Double.isFinite(maxZ))
                ? new StockBounds(minX, maxX, minY, maxY, minZ, maxZ)
                : null;
        return new NormalizedProgram(NcFormat.HEIDENHAIN, out.text(), bounds, opCount,
                out.lineMap(), Map.of(), varNames);
    }

    private static String translateHeidenhainQRefs(String expr, Map<Integer, String> varNames) {
        Matcher m = HEIDENHAIN_Q_REF.matcher(expr);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int qn = Integer.parseInt(m.group(1));
            varNames.put(500 + qn, "Q" + qn);
            m.appendReplacement(sb, "#" + (500 + qn));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void appendTrailingMCodes(String upper, StringBuilder sb) {
        if (upper.contains("M3") && !upper.contains("M30")) {
            sb.append(" M3");
        } else if (upper.contains("M4")) {
            sb.append(" M4");
        } else if (upper.contains("M5")) {
            sb.append(" M5");
        }
        if (upper.contains("M30")) {
            sb.append(" M30");
        }
    }

    private static NormalizedProgram normalizeBiesseCix(String text) {
        String[] lines = text.split("\\r?\\n|\\r");
        double lpx = 800.0d, lpy = 400.0d, lpz = 19.0d;
        int mainDataLine = 1;
        LineEmitter body = new LineEmitter();
        body.emit(1, "%BIESSE_CIX");
        body.emit(1, "G21 G90 G17 G54");
        body.emit(1, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
        body.emit(1, String.format(Locale.ROOT, "M3 S%.0f", DEFAULT_SPINDLE_RPM));

        boolean inMain = false;
        boolean inMacro = false;
        int macroStartLine = 1;
        String macroName = "";
        Map<String, String> params = new LinkedHashMap<>();
        int opCount = 0;
        double curZ = -5.0d;
        double curFeed = DEFAULT_ROUTE_FEED;
        double lastTool = -1.0d;
        double curX = 0.0d, curY = 0.0d;
        boolean routOpen = false;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int nativeLine = lineIdx + 1;
            String line = lines[lineIdx].trim();
            if (line.isEmpty() || line.startsWith(";")) {
                continue;
            }
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.startsWith("BEGIN MAINDATA")) {
                inMain = true;
                mainDataLine = nativeLine;
                continue;
            }
            if (upper.startsWith("END MAINDATA")) {
                inMain = false;
                continue;
            }
            if (upper.startsWith("BEGIN MACRO")) {
                inMacro = true;
                macroStartLine = nativeLine;
                macroName = "";
                params.clear();
                continue;
            }
            if (upper.startsWith("END MACRO")) {
                if (inMacro) {
                    String mn = macroName.toUpperCase(Locale.ROOT);
                    if ("BG".equals(mn) || "BV".equals(mn)) {
                        double x = parseDoubleOr(params.get("X"), 0.0d);
                        double y = parseDoubleOr(params.get("Y"), 0.0d);
                        double dp = Math.abs(parseDoubleOr(params.get("DP"), 10.0d));
                        int tool = extractToolNumber(params.get("TNM"), 102);
                        if (tool != (int) lastTool) {
                            body.emit(macroStartLine, "T" + tool + " M6");
                            lastTool = tool;
                        }
                        body.emit(macroStartLine, String.format(Locale.ROOT, "(BIESSE BG: X=%.3f Y=%.3f DP=%.3f)", x, y, dp));
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", x, y, SAFE_Z_MM));
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", -dp, DEFAULT_PLUNGE_FEED));
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                        opCount++;
                    } else if ("ROUT".equals(mn) || "ROUTG".equals(mn)) {
                        curZ = -Math.abs(parseDoubleOr(params.get("DP"), 6.0d));
                        double wsp = parseDoubleOr(params.get("WSP"), DEFAULT_ROUTE_FEED);
                        curFeed = (wsp > 0.0d && wsp < 200.0d) ? wsp * 1000.0d : Math.max(100.0d, wsp);
                        int tool = extractToolNumber(params.get("TNM"), 101);
                        if (tool != (int) lastTool) {
                            body.emit(macroStartLine, "T" + tool + " M6");
                            lastTool = tool;
                        }
                        routOpen = true;
                        opCount++;
                    } else if ("START_POINT".equals(mn)) {
                        double x = parseDoubleOr(params.get("X"), curX);
                        double y = parseDoubleOr(params.get("Y"), curY);
                        double z = params.containsKey("Z") ? -Math.abs(parseDoubleOr(params.get("Z"), -curZ)) : curZ;
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", x, y, SAFE_Z_MM));
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", z, DEFAULT_PLUNGE_FEED));
                        curX = x;
                        curY = y;
                        curZ = z;
                    } else if ("LINE_EP".equals(mn)) {
                        double x = parseDoubleOr(params.get("XE"), parseDoubleOr(params.get("X"), curX));
                        double y = parseDoubleOr(params.get("YE"), parseDoubleOr(params.get("Y"), curY));
                        body.emit(macroStartLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f", x, y, curFeed));
                        curX = x;
                        curY = y;
                    } else if ("ARC_EPCE".equals(mn) || "ARC_IPEP".equals(mn)) {
                        double xe = parseDoubleOr(params.get("XE"), curX);
                        double ye = parseDoubleOr(params.get("YE"), curY);
                        double dir = parseDoubleOr(params.get("DIR"), 1.0d);
                        String gArc = (dir < 0.0d || (int) Math.rint(dir) == 2) ? "G2" : "G3";
                        if (params.containsKey("XC") && params.containsKey("YC")) {
                            double xc = parseDoubleOr(params.get("XC"), curX);
                            double yc = parseDoubleOr(params.get("YC"), curY);
                            body.emit(macroStartLine, String.format(Locale.ROOT, "%s X%.3f Y%.3f I%.3f J%.3f F%.0f",
                                    gArc, xe, ye, xc - curX, yc - curY, curFeed));
                        } else if (params.containsKey("R")) {
                            double r = Math.abs(parseDoubleOr(params.get("R"), 10.0d));
                            body.emit(macroStartLine, String.format(Locale.ROOT, "%s X%.3f Y%.3f R%.3f F%.0f",
                                    gArc, xe, ye, r, curFeed));
                        } else {
                            body.emit(macroStartLine, String.format(Locale.ROOT, "G1 X%.3f Y%.3f F%.0f", xe, ye, curFeed));
                        }
                        curX = xe;
                        curY = ye;
                    } else if ("ENDPATH".equals(mn)) {
                        if (routOpen) {
                            body.emit(macroStartLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                            routOpen = false;
                        }
                    }
                }
                inMacro = false;
                continue;
            }
            if (inMain) {
                Matcher pm = BIESSE_PARAM.matcher(line);
                while (pm.find()) {
                    String k = pm.group(1).toUpperCase(Locale.ROOT);
                    String v = unquote(pm.group(2));
                    switch (k) {
                        case "LPX" -> lpx = parseDoubleOr(v, lpx);
                        case "LPY" -> lpy = parseDoubleOr(v, lpy);
                        case "LPZ" -> lpz = parseDoubleOr(v, lpz);
                        default -> {
                        }
                    }
                }
                continue;
            }
            if (inMacro) {
                if (upper.startsWith("NAME=")) {
                    macroName = unquote(line.substring(5).trim());
                    macroStartLine = nativeLine;
                    continue;
                }
                Matcher pairM = BIESSE_PARAM_PAIR.matcher(line);
                if (pairM.find()) {
                    params.put(unquote(pairM.group(1)).toUpperCase(Locale.ROOT), unquote(pairM.group(2)));
                    continue;
                }
                Matcher pm = BIESSE_PARAM.matcher(line);
                while (pm.find()) {
                    params.put(pm.group(1).toUpperCase(Locale.ROOT), unquote(pm.group(2)));
                }
            }
        }
        int endLine = Math.max(1, lines.length);
        if (routOpen) {
            body.emit(endLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
        }
        body.emit(endLine, "M5\nM30");

        Map<String, Double> nativeVars = new LinkedHashMap<>();
        nativeVars.put("LPX", lpx);
        nativeVars.put("LPY", lpy);
        nativeVars.put("LPZ", lpz);
        if (mainDataLine > 1 && !body.lineNums.isEmpty()) {
            body.lineNums.set(0, mainDataLine);
        }
        return new NormalizedProgram(
                NcFormat.BIESSE_CIX,
                body.text(),
                new StockBounds(0.0d, lpx, 0.0d, lpy, -lpz, 0.0d),
                opCount,
                body.lineMap(),
                nativeVars,
                Map.of());
    }

    private static NormalizedProgram normalizeScmXxl(String text) {
        String[] lines = text.split("\\r?\\n|\\r");
        double dx = 800.0d, dy = 400.0d, dz = 19.0d;
        LineEmitter body = new LineEmitter();
        body.emit(1, "%SCM_XXL");
        body.emit(1, "G21 G90 G17 G54");
        body.emit(1, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
        body.emit(1, String.format(Locale.ROOT, "M3 S%.0f", DEFAULT_SPINDLE_RPM));

        int opCount = 0;
        int lastTool = -1;
        boolean inCut = false;
        double curFeed = DEFAULT_ROUTE_FEED;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int nativeLine = lineIdx + 1;
            String line = lines[lineIdx].trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("C ") || line.startsWith("N ")) {
                continue;
            }
            String[] tokens = line.split("\\s+", 2);
            String cmd = tokens[0].toUpperCase(Locale.ROOT);
            String rest = (tokens.length > 1) ? tokens[1] : "";
            Map<String, String> p = new LinkedHashMap<>();
            Matcher pm = SCM_PARAM.matcher(rest);
            while (pm.find()) {
                p.put(pm.group(1).toUpperCase(Locale.ROOT), unquote(pm.group(2)));
            }

            if ("H".equals(cmd)) {
                dx = parseDoubleOr(p.get("DX"), dx);
                dy = parseDoubleOr(p.get("DY"), dy);
                dz = parseDoubleOr(p.get("DZ"), dz);
                continue;
            }
            if ("XB".equals(cmd) || "BO".equals(cmd) || "B".equals(cmd)) {
                if (inCut) {
                    body.emit(nativeLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                    inCut = false;
                }
                double x = parseDoubleOr(p.get("X"), 0.0d);
                double y = parseDoubleOr(p.get("Y"), 0.0d);
                double z = -Math.abs(parseDoubleOr(p.get("Z"), 10.0d));
                int tool = extractToolNumber(p.get("T"), 102);
                if (tool != lastTool) {
                    body.emit(nativeLine, "T" + tool + " M6");
                    lastTool = tool;
                }
                body.emit(nativeLine, String.format(Locale.ROOT, "(SCM %s: X=%.3f Y=%.3f Z=%.3f)", cmd, x, y, z));
                body.emit(nativeLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", x, y, SAFE_Z_MM));
                body.emit(nativeLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", z, DEFAULT_PLUNGE_FEED));
                body.emit(nativeLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                opCount++;
                continue;
            }
            if ("G0".equals(cmd) || "XGO".equals(cmd)) {
                if (inCut) {
                    body.emit(nativeLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
                    inCut = false;
                }
                if (p.containsKey("T")) {
                    int tool = extractToolNumber(p.get("T"), 101);
                    if (tool != lastTool) {
                        body.emit(nativeLine, "T" + tool + " M6");
                        lastTool = tool;
                    }
                }
                if (p.containsKey("S")) {
                    body.emit(nativeLine, String.format(Locale.ROOT, "M3 S%.0f", parseDoubleOr(p.get("S"), DEFAULT_SPINDLE_RPM)));
                }
                double x = parseDoubleOr(p.get("X"), 0.0d);
                double y = parseDoubleOr(p.get("Y"), 0.0d);
                body.emit(nativeLine, String.format(Locale.ROOT, "G0 X%.3f Y%.3f Z%.3f", x, y, SAFE_Z_MM));
                if (p.containsKey("Z")) {
                    double z = -Math.abs(parseDoubleOr(p.get("Z"), 6.0d));
                    body.emit(nativeLine, String.format(Locale.ROOT, "G1 Z%.3f F%.0f", z, DEFAULT_PLUNGE_FEED));
                    inCut = true;
                }
                opCount++;
                continue;
            }
            if ("G1".equals(cmd) || "XL2P".equals(cmd)) {
                if (p.containsKey("V")) {
                    double v = parseDoubleOr(p.get("V"), DEFAULT_ROUTE_FEED / 1000.0d);
                    curFeed = (v > 0.0d && v < 200.0d) ? v * 1000.0d : Math.max(100.0d, v);
                }
                StringBuilder sb = new StringBuilder("G1");
                if (p.containsKey("X")) sb.append(String.format(Locale.ROOT, " X%.3f", parseDoubleOr(p.get("X"), 0.0d)));
                if (p.containsKey("Y")) sb.append(String.format(Locale.ROOT, " Y%.3f", parseDoubleOr(p.get("Y"), 0.0d)));
                if (p.containsKey("Z")) {
                    double zv = parseDoubleOr(p.get("Z"), 0.0d);
                    sb.append(String.format(Locale.ROOT, " Z%.3f", zv > 0.0d ? -zv : zv));
                }
                sb.append(String.format(Locale.ROOT, " F%.0f", curFeed));
                body.emit(nativeLine, sb.toString());
                inCut = true;
                opCount++;
                continue;
            }
            if ("G2".equals(cmd) || "G3".equals(cmd) || "XA2P".equals(cmd)) {
                String gArc = "G3".equals(cmd) ? "G3" : "G2";
                if (p.containsKey("V")) {
                    double v = parseDoubleOr(p.get("V"), DEFAULT_ROUTE_FEED / 1000.0d);
                    curFeed = (v > 0.0d && v < 200.0d) ? v * 1000.0d : Math.max(100.0d, v);
                }
                StringBuilder sb = new StringBuilder(gArc);
                if (p.containsKey("X")) sb.append(String.format(Locale.ROOT, " X%.3f", parseDoubleOr(p.get("X"), 0.0d)));
                if (p.containsKey("Y")) sb.append(String.format(Locale.ROOT, " Y%.3f", parseDoubleOr(p.get("Y"), 0.0d)));
                if (p.containsKey("R")) {
                    sb.append(String.format(Locale.ROOT, " R%.3f", Math.abs(parseDoubleOr(p.get("R"), 10.0d))));
                } else {
                    if (p.containsKey("I")) sb.append(String.format(Locale.ROOT, " I%.3f", parseDoubleOr(p.get("I"), 0.0d)));
                    if (p.containsKey("J")) sb.append(String.format(Locale.ROOT, " J%.3f", parseDoubleOr(p.get("J"), 0.0d)));
                }
                sb.append(String.format(Locale.ROOT, " F%.0f", curFeed));
                body.emit(nativeLine, sb.toString());
                inCut = true;
                opCount++;
            }
        }
        int endLine = Math.max(1, lines.length);
        if (inCut) {
            body.emit(endLine, String.format(Locale.ROOT, "G0 Z%.3f", SAFE_Z_MM));
        }
        body.emit(endLine, "M5\nM30");

        Map<String, Double> nativeVars = new LinkedHashMap<>();
        nativeVars.put("DX", dx);
        nativeVars.put("DY", dy);
        nativeVars.put("DZ", dz);
        return new NormalizedProgram(
                NcFormat.SCM_XXL,
                body.text(),
                new StockBounds(0.0d, dx, 0.0d, dy, -dz, 0.0d),
                opCount,
                body.lineMap(),
                nativeVars,
                Map.of());
    }

    private static NormalizedProgram normalizeSiemens840D(String text) {
        String[] lines = text.split("\\r?\\n|\\r");
        LineEmitter out = new LineEmitter();
        Map<Integer, String> varNames = new LinkedHashMap<>();
        int opCount = 0;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int nativeLine = lineIdx + 1;
            String line = lines[lineIdx].trim();
            if (line.isEmpty()) {
                continue;
            }
            int semi = line.indexOf(';');
            String comment = null;
            if (semi >= 0) {
                comment = line.substring(semi + 1).trim();
                line = line.substring(0, semi).trim();
                if (line.isEmpty()) {
                    if (!comment.isEmpty()) {
                        out.emit(nativeLine, "(" + comment + ")");
                    }
                    continue;
                }
            }
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.startsWith("PROC ") || upper.startsWith("ENDPROC") || upper.startsWith("DEF ")) {
                out.emit(nativeLine, "(" + line + ")");
                continue;
            }
            if (upper.startsWith("MCALL")) {
                line = line.substring(5).trim();
                if (line.isEmpty()) {
                    out.emit(nativeLine, "G80");
                    continue;
                }
                upper = line.toUpperCase(Locale.ROOT);
            }
            Matcher msgM = SIEMENS_MSG.matcher(line);
            if (msgM.find()) {
                out.emit(nativeLine, "(" + unquote(msgM.group(1).trim()) + ")");
                continue;
            }
            Matcher cycM = SIEMENS_CYCLE.matcher(line);
            if (cycM.find()) {
                String cName = cycM.group(1).toUpperCase(Locale.ROOT);
                String[] args = cycM.group(2).split(",");
                double rtp = (args.length > 0) ? parseDoubleOr(args[0].trim(), 10.0d) : 10.0d;
                double rfp = (args.length > 1) ? parseDoubleOr(args[1].trim(), 0.0d) : 0.0d;
                double sdis = (args.length > 2) ? parseDoubleOr(args[2].trim(), 2.0d) : 2.0d;
                double dp = (args.length > 3) ? parseDoubleOr(args[3].trim(), -10.0d) : -10.0d;
                double rPlane = rfp + sdis;
                if ("CYCLE83".equals(cName)) {
                    double peck = (args.length > 5) ? Math.abs(parseDoubleOr(args[5].trim(), 3.0d)) : 3.0d;
                    out.emit(nativeLine, String.format(Locale.ROOT, "G83 Z%.3f R%.3f Q%.3f F300", dp, rPlane, Math.max(0.5d, peck)));
                } else if ("CYCLE82".equals(cName)) {
                    out.emit(nativeLine, String.format(Locale.ROOT, "G82 Z%.3f R%.3f P0.2 F300", dp, rPlane));
                } else {
                    out.emit(nativeLine, String.format(Locale.ROOT, "G81 Z%.3f R%.3f F300", dp, rPlane));
                }
                out.emit(nativeLine, String.format(Locale.ROOT, "G80%nG0 Z%.3f", Math.max(rtp, SAFE_Z_MM)));
                opCount++;
                continue;
            }
            if ("M17".equals(upper) || "RET".equals(upper)) {
                out.emit(nativeLine, "M99");
                continue;
            }
            if (upper.startsWith("TRANS ")) {
                out.emit(nativeLine, "(" + line + ")");
                continue;
            }
            Matcher rAssign = SIEMENS_R_ASSIGN.matcher(line);
            if (rAssign.find()) {
                int rn = Integer.parseInt(rAssign.group(1));
                varNames.put(100 + rn, "R" + rn);
                String rhs = translateSiemensRRefs(rAssign.group(2).trim(), varNames);
                out.emit(nativeLine, "#" + (100 + rn) + "=" + rhs);
                continue;
            }

            // Convert words
            String converted = line;
            converted = converted.replaceAll("(?i)\\bG71\\b", "G21");
            converted = converted.replaceAll("(?i)\\bG70\\b", "G20");
            converted = converted.replaceAll("(?i)\\bG500\\b", "G54");
            Matcher tNamed = SIEMENS_T_NAMED.matcher(converted);
            if (tNamed.find()) {
                int tNum = extractToolNumber(tNamed.group(1), 1);
                converted = tNamed.replaceAll("T" + tNum);
            }
            Matcher dWord = SIEMENS_D_WORD.matcher(converted);
            if (dWord.find()) {
                int dNum = Integer.parseInt(dWord.group(1));
                converted = dWord.replaceAll("H" + dNum);
            }
            converted = translateSiemensRRefs(converted, varNames);
            if (comment != null && !comment.isEmpty()) {
                converted = converted + " (" + comment + ")";
            }
            out.emit(nativeLine, converted);
            opCount++;
        }
        return new NormalizedProgram(NcFormat.SIEMENS_840D, out.text(), null, opCount,
                out.lineMap(), Map.of(), varNames);
    }

    private static String translateSiemensRRefs(String expr, Map<Integer, String> varNames) {
        Matcher m = SIEMENS_R_REF.matcher(expr);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String prefix = (m.group(1) != null) ? m.group(1).replace("=", "") : "";
            int rn = Integer.parseInt(m.group(2));
            varNames.put(100 + rn, "R" + rn);
            m.appendReplacement(sb, Matcher.quoteReplacement(prefix + "#" + (100 + rn)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static NormalizedProgram normalizeOkumaOsp(String text) {
        String[] lines = text.split("\\r?\\n|\\r");
        LineEmitter out = new LineEmitter();
        Map<Integer, String> varNames = new LinkedHashMap<>();
        int opCount = 0;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int nativeLine = lineIdx + 1;
            String line = lines[lineIdx].trim();
            if (line.isEmpty()) {
                continue;
            }
            String upper = line.toUpperCase(Locale.ROOT);
            if ("RTS".equals(upper)) {
                out.emit(nativeLine, "M99");
                continue;
            }
            String converted = line;
            converted = OKUMA_NAT.matcher(converted).replaceFirst("N$1");
            Matcher g15 = OKUMA_G15.matcher(converted);
            if (g15.find()) {
                int h = Integer.parseInt(g15.group(1));
                String wcs = (h >= 1 && h <= 6) ? ("G" + (53 + h)) : "G54";
                converted = g15.replaceAll(wcs);
            }
            Matcher g56 = OKUMA_G56.matcher(converted);
            if (g56.find()) {
                converted = g56.replaceAll("G43 H$1");
            }
            Matcher callM = OKUMA_CALL.matcher(converted);
            if (callM.find()) {
                String target = callM.group(1);
                String num = extractDigitsOrDefault(target, "1000");
                converted = callM.replaceAll("M98 P" + num);
            }
            converted = converted.replaceAll("(?i)\\bG71\\b", "G21");
            converted = converted.replaceAll("(?i)\\bG70\\b", "G20");

            // VC -> #500+n, V -> #100+n (avoid matching inside comments)
            converted = translateOkumaVars(converted, varNames);
            out.emit(nativeLine, converted);
            opCount++;
        }
        return new NormalizedProgram(NcFormat.OKUMA_OSP, out.text(), null, opCount,
                out.lineMap(), Map.of(), varNames);
    }

    private static String translateOkumaVars(String line, Map<Integer, String> varNames) {
        if (line.startsWith("(") && line.endsWith(")")) {
            return line;
        }
        Matcher vc = OKUMA_VC_REF.matcher(line);
        StringBuilder sb = new StringBuilder();
        while (vc.find()) {
            int idx = Integer.parseInt(vc.group(1));
            varNames.put(500 + idx, "VC" + idx);
            vc.appendReplacement(sb, "#" + (500 + idx));
        }
        vc.appendTail(sb);
        Matcher v = OKUMA_V_REF.matcher(sb.toString());
        StringBuilder sb2 = new StringBuilder();
        while (v.find()) {
            int idx = Integer.parseInt(v.group(1));
            varNames.put(100 + idx, "V" + idx);
            v.appendReplacement(sb2, "#" + (100 + idx));
        }
        v.appendTail(sb2);
        return sb2.toString();
    }

    // -------------------------------------------------------------------------
    // Exporters: ISO Family, Heidenhain Klartext, HOMAG MPR, Biesse CIX, SCM XXL
    // -------------------------------------------------------------------------

    private static String emitIsoFamily(List<ToolpathSegment> segments, NcFormat target, NcFormat source) {
        StringBuilder out = new StringBuilder();
        String note = "Converted by NcSim (" + source.id() + " -> " + target.id() + ")";
        switch (target) {
            case FANUC, MITSUBISHI, HAAS -> out.append("%\nO0001 (").append(note).append(")\nG21 G90 G17 G54\n");
            case SIEMENS_840D -> out.append("; ").append(note).append("\nG71 G90 G17 G500\n");
            case OKUMA_OSP -> out.append("(").append(note).append(")\nG21 G90 G17 G15 H1\n");
            case HOMAG_ISO -> out.append("%NCSIM_OUT\n// ").append(note).append("\nG21 G90 G17 G54\n");
            default -> out.append("(").append(note).append(")\nG21 G90 G17 G54\n");
        }

        int lastTool = -1;
        double lastFeed = -1.0d;
        boolean spindleOn = false;
        boolean homagEq = (target == NcFormat.HOMAG_ISO);

        for (ToolpathSegment seg : segments) {
            ToolpathSegment.SegmentType type = seg.type();
            if (type == ToolpathSegment.SegmentType.TOOL_CHANGE) {
                if (seg.toolNumber() != lastTool && seg.toolNumber() > 0) {
                    if (target == NcFormat.SIEMENS_840D) {
                        out.append(String.format(Locale.ROOT, "T%d D1 M6%n", seg.toolNumber()));
                    } else if (target == NcFormat.OKUMA_OSP) {
                        out.append(String.format(Locale.ROOT, "T%d M6%nG56 H%d%n", seg.toolNumber(), seg.toolNumber()));
                    } else {
                        out.append(String.format(Locale.ROOT, "T%d M6%n", seg.toolNumber()));
                    }
                    lastTool = seg.toolNumber();
                }
                continue;
            }
            if (type == ToolpathSegment.SegmentType.SPINDLE) {
                if (seg.spindleOn() && !spindleOn) {
                    double rpm = (seg.spindleRpm() > 0.0d) ? seg.spindleRpm() : DEFAULT_SPINDLE_RPM;
                    out.append(String.format(Locale.ROOT, "M3 S%.0f%n", rpm));
                    spindleOn = true;
                } else if (!seg.spindleOn() && spindleOn) {
                    out.append("M5\n");
                    spindleOn = false;
                }
                continue;
            }
            if (type == ToolpathSegment.SegmentType.RAPID) {
                out.append(formatIsoMotion("G0", seg.x1(), seg.y1(), seg.z1(), -1.0d, homagEq)).append('\n');
            } else if (type == ToolpathSegment.SegmentType.LINEAR) {
                double f = (seg.feedMmPerMin() > 0.0d && Math.abs(seg.feedMmPerMin() - lastFeed) > 0.5d)
                        ? seg.feedMmPerMin() : -1.0d;
                if (f > 0.0d) {
                    lastFeed = f;
                }
                out.append(formatIsoMotion("G1", seg.x1(), seg.y1(), seg.z1(), f, homagEq)).append('\n');
            } else if (type == ToolpathSegment.SegmentType.ARC_CW || type == ToolpathSegment.SegmentType.ARC_CCW) {
                String g = (type == ToolpathSegment.SegmentType.ARC_CW) ? "G2" : "G3";
                double i = seg.cx() - seg.x0();
                double j = seg.cy() - seg.y0();
                StringBuilder sb = new StringBuilder(g);
                if (homagEq) {
                    sb.append(String.format(Locale.ROOT, " X=%.3f Y=%.3f Z=%.3f I=%.3f J=%.3f",
                            seg.x1(), seg.y1(), seg.z1(), i, j));
                } else {
                    sb.append(String.format(Locale.ROOT, " X%.3f Y%.3f Z%.3f I%.3f J%.3f",
                            seg.x1(), seg.y1(), seg.z1(), i, j));
                }
                if (seg.feedMmPerMin() > 0.0d && Math.abs(seg.feedMmPerMin() - lastFeed) > 0.5d) {
                    sb.append(String.format(Locale.ROOT, " F%.0f", seg.feedMmPerMin()));
                    lastFeed = seg.feedMmPerMin();
                }
                out.append(sb).append('\n');
            }
        }
        if (spindleOn) {
            out.append("M5\n");
        }
        out.append("M30\n");
        if (target == NcFormat.FANUC || target == NcFormat.MITSUBISHI || target == NcFormat.HAAS) {
            out.append("%\n");
        }
        return out.toString();
    }

    private static String formatIsoMotion(String g, double x, double y, double z, double feed, boolean eq) {
        StringBuilder sb = new StringBuilder(g);
        if (eq) {
            sb.append(String.format(Locale.ROOT, " X=%.3f Y=%.3f Z=%.3f", x, y, z));
        } else {
            sb.append(String.format(Locale.ROOT, " X%.3f Y%.3f Z%.3f", x, y, z));
        }
        if (feed > 0.0d) {
            sb.append(String.format(Locale.ROOT, " F%.0f", feed));
        }
        return sb.toString();
    }

    private static String emitHeidenhain(List<ToolpathSegment> segments, StockBounds bounds, NcFormat source) {
        StringBuilder out = new StringBuilder();
        int ln = 0;
        out.append(ln++).append(" BEGIN PGM NCSIM MM\n");
        out.append(String.format(Locale.ROOT, "%d BLK FORM 0.1 ZX X%+.3f Y%+.3f Z%+.3f%n",
                ln++, bounds.minX(), bounds.minY(), bounds.minZ()));
        out.append(String.format(Locale.ROOT, "%d BLK FORM 0.2 X%+.3f Y%+.3f Z%+.3f%n",
                ln++, bounds.maxX(), bounds.maxY(), bounds.maxZ()));
        out.append(ln++).append(" ; Converted by NcSim from ").append(source.id()).append('\n');

        int lastTool = -1;
        boolean startedSpindle = false;
        for (ToolpathSegment seg : segments) {
            ToolpathSegment.SegmentType type = seg.type();
            if (type == ToolpathSegment.SegmentType.TOOL_CHANGE && seg.toolNumber() != lastTool && seg.toolNumber() > 0) {
                double rpm = (seg.spindleRpm() > 0.0d) ? seg.spindleRpm() : DEFAULT_SPINDLE_RPM;
                out.append(String.format(Locale.ROOT, "%d TOOL CALL %d Z S%.0f%n", ln++, seg.toolNumber(), rpm));
                lastTool = seg.toolNumber();
                startedSpindle = false;
                continue;
            }
            if (type == ToolpathSegment.SegmentType.RAPID) {
                String m = startedSpindle ? "" : " M3";
                out.append(String.format(Locale.ROOT, "%d L X%+.3f Y%+.3f Z%+.3f R0 FMAX%s%n",
                        ln++, seg.x1(), seg.y1(), seg.z1(), m));
                startedSpindle = true;
            } else if (type == ToolpathSegment.SegmentType.LINEAR) {
                double f = Math.max(10.0d, seg.feedMmPerMin() > 0.0d ? seg.feedMmPerMin() : 500.0d);
                out.append(String.format(Locale.ROOT, "%d L X%+.3f Y%+.3f Z%+.3f F%.0f%n",
                        ln++, seg.x1(), seg.y1(), seg.z1(), f));
            } else if (type == ToolpathSegment.SegmentType.ARC_CW || type == ToolpathSegment.SegmentType.ARC_CCW) {
                String dr = (type == ToolpathSegment.SegmentType.ARC_CCW) ? "DR+" : "DR-";
                double f = Math.max(10.0d, seg.feedMmPerMin() > 0.0d ? seg.feedMmPerMin() : 500.0d);
                out.append(String.format(Locale.ROOT, "%d CC X%+.3f Y%+.3f%n", ln++, seg.cx(), seg.cy()));
                out.append(String.format(Locale.ROOT, "%d C X%+.3f Y%+.3f %s F%.0f%n",
                        ln++, seg.x1(), seg.y1(), dr, f));
            }
        }
        out.append(String.format(Locale.ROOT, "%d L Z%+.3f R0 FMAX M5%n", ln++, Math.max(SAFE_Z_MM, bounds.maxZ() + SAFE_Z_MM)));
        out.append(ln).append(" END PGM NCSIM MM\n");
        return out.toString();
    }

    // -------------------------------------------------------------------------
    // Panel operation extractor for HOMAG MPR / Biesse CIX / SCM XXL exports
    // -------------------------------------------------------------------------

    private record DrillOp(double x, double y, double depth, int tool) {
    }

    private record ContourStep(boolean arc, boolean ccw, double x, double y, double cx, double cy, double r, double feed) {
    }

    private record ContourOp(double startX, double startY, double depth, int tool, double feed, List<ContourStep> steps) {
    }

    private record PanelOps(List<DrillOp> drills, List<ContourOp> contours, List<String> warnings) {
    }

    private record PanelExport(String text, int opCount, List<String> warnings) {
    }

    private static PanelOps extractPanelOps(List<ToolpathSegment> segments) {
        List<DrillOp> drills = new ArrayList<>();
        List<ContourOp> contours = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        List<ToolpathSegment> currentChain = new ArrayList<>();
        boolean inCut = false;
        double startX = 0.0d, startY = 0.0d;
        double minZ = 0.0d;
        int curTool = 101;
        double curFeed = DEFAULT_ROUTE_FEED;

        for (ToolpathSegment seg : segments) {
            ToolpathSegment.SegmentType type = seg.type();
            if (type == ToolpathSegment.SegmentType.TOOL_CHANGE && seg.toolNumber() > 0) {
                curTool = seg.toolNumber();
                continue;
            }
            boolean isCut = (type == ToolpathSegment.SegmentType.LINEAR
                    || type == ToolpathSegment.SegmentType.ARC_CW
                    || type == ToolpathSegment.SegmentType.ARC_CCW);
            if (isCut) {
                boolean belowTop = (seg.z1() < -1e-4d) || (seg.z0() < -1e-4d);
                if (belowTop) {
                    if (!inCut) {
                        inCut = true;
                        startX = seg.x0();
                        startY = seg.y0();
                        minZ = Math.min(seg.z0(), seg.z1());
                        curFeed = (seg.feedMmPerMin() > 0.0d) ? seg.feedMmPerMin() : DEFAULT_ROUTE_FEED;
                        currentChain.clear();
                    }
                    minZ = Math.min(minZ, seg.z1());
                    currentChain.add(seg);
                    continue;
                }
            }
            if (inCut) {
                flushChain(currentChain, startX, startY, minZ, curTool, curFeed, drills, contours);
                currentChain.clear();
                inCut = false;
            }
        }
        if (inCut) {
            flushChain(currentChain, startX, startY, minZ, curTool, curFeed, drills, contours);
        }
        if (drills.isEmpty() && contours.isEmpty()) {
            warnings.add("No Z<0 drilling or routing operations detected for panel export.");
        }
        return new PanelOps(drills, contours, warnings);
    }

    private static void flushChain(
            List<ToolpathSegment> chain,
            double startX,
            double startY,
            double minZ,
            int tool,
            double feed,
            List<DrillOp> drills,
            List<ContourOp> contours) {
        if (chain.isEmpty()) {
            return;
        }
        boolean anyXY = false;
        double lastX = startX, lastY = startY;
        List<ContourStep> steps = new ArrayList<>();
        for (ToolpathSegment seg : chain) {
            double dxy = Math.hypot(seg.x1() - lastX, seg.y1() - lastY);
            if (dxy > 1e-3d) {
                anyXY = true;
                boolean arc = (seg.type() == ToolpathSegment.SegmentType.ARC_CW
                        || seg.type() == ToolpathSegment.SegmentType.ARC_CCW);
                steps.add(new ContourStep(
                        arc,
                        seg.type() == ToolpathSegment.SegmentType.ARC_CCW,
                        seg.x1(), seg.y1(), seg.cx(), seg.cy(), seg.radius(),
                        seg.feedMmPerMin() > 0.0d ? seg.feedMmPerMin() : feed));
                lastX = seg.x1();
                lastY = seg.y1();
            }
        }
        double depth = Math.max(0.5d, Math.abs(minZ));
        if (!anyXY) {
            drills.add(new DrillOp(startX, startY, depth, tool));
        } else {
            contours.add(new ContourOp(startX, startY, depth, tool, feed, steps));
        }
    }

    private static PanelExport emitHomagMpr(List<ToolpathSegment> segments, StockBounds bounds) {
        PanelOps ops = extractPanelOps(segments);
        double lx = Math.max(10.0d, bounds.lengthX());
        double wy = Math.max(10.0d, bounds.widthY());
        double tz = Math.max(3.0d, bounds.thicknessZ());

        StringBuilder out = new StringBuilder();
        out.append("[H\nVERSION=\"4.0\"\nOP=\"1\"\n");
        out.append("[001\n");
        out.append(String.format(Locale.ROOT, "LA=\"%.3f\"%nBR=\"%.3f\"%nDI=\"%.3f\"%n", lx, wy, tz));

        // Contour geometry definitions
        int cId = 1;
        for (ContourOp c : ops.contours) {
            out.append(']').append(cId++).append('\n');
            out.append("$E0\nKP\n");
            out.append(String.format(Locale.ROOT, "X=%.3f%nY=%.3f%nZ=0%n", c.startX, c.startY));
            int ei = 1;
            double prevX = c.startX, prevY = c.startY;
            for (ContourStep st : c.steps) {
                out.append("$E").append(ei++).append('\n');
                if (st.arc) {
                    out.append("KA\n");
                    out.append(String.format(Locale.ROOT, "X=%.3f%nY=%.3f%nI=%.3f%nJ=%.3f%nDS=%d%n",
                            st.x, st.y, st.cx - prevX, st.cy - prevY, st.ccw ? 1 : 0));
                } else {
                    out.append("KL\n");
                    out.append(String.format(Locale.ROOT, "X=%.3f%nY=%.3f%n", st.x, st.y));
                }
                prevX = st.x;
                prevY = st.y;
            }
        }

        out.append("<100 \\WerkStck\\\n");
        out.append(String.format(Locale.ROOT, "LA=\"%.3f\"%nBR=\"%.3f\"%nDI=\"%.3f\"%n", lx, wy, tz));
        out.append("FNX=\"0\"\nFNY=\"0\"\nAX=\"0\"\nAY=\"0\"\n");

        int opCount = 0;
        for (DrillOp d : ops.drills) {
            out.append("<102 \\BohrVert\\\n");
            out.append(String.format(Locale.ROOT, "XA=\"%.3f\"%nYA=\"%.3f\"%nTI=\"%.3f\"%nBM=\"LS\"%nDU=\"8\"%nAN=\"1\"%nT_=\"%d\"%n",
                    d.x, d.y, d.depth, d.tool));
            opCount++;
        }
        cId = 1;
        for (ContourOp c : ops.contours) {
            int endIdx = c.steps.size();
            double feedMMin = Math.max(0.5d, c.feed / 1000.0d);
            out.append("<105 \\Konturfraesen\\\n");
            out.append(String.format(Locale.ROOT, "EA=\"%d:0\"%nEE=\"%d:%d\"%nZA=\"@%.3f\"%nT_=\"%d\"%nF_=\"%.2f\"%nANZZST=\"1\"%n",
                    cId, cId, endIdx, -c.depth, c.tool, feedMMin));
            cId++;
            opCount++;
        }
        out.append("!\n");
        return new PanelExport(out.toString(), opCount, ops.warnings);
    }

    private static PanelExport emitBiesseCix(List<ToolpathSegment> segments, StockBounds bounds) {
        PanelOps ops = extractPanelOps(segments);
        double lx = Math.max(10.0d, bounds.lengthX());
        double wy = Math.max(10.0d, bounds.widthY());
        double tz = Math.max(3.0d, bounds.thicknessZ());

        StringBuilder out = new StringBuilder();
        out.append("BEGIN ID CID3\n\tREL=5.0\nEND ID\n\n");
        out.append("BEGIN MAINDATA\n");
        out.append(String.format(Locale.ROOT, "\tLPX=%.3f%n\tLPY=%.3f%n\tLPZ=%.3f%n", lx, wy, tz));
        out.append("\tORLST=\"1\"\n\tSIMMETRY=1\nEND MAINDATA\n\n");

        int opCount = 0;
        for (DrillOp d : ops.drills) {
            out.append("BEGIN MACRO\n\tNAME=BG\n");
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=X,VALUE=%.3f%n", d.x));
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=Y,VALUE=%.3f%n", d.y));
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=DP,VALUE=%.3f%n", d.depth));
            out.append("\tPARAM,NAME=DIA,VALUE=8\n");
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=TNM,VALUE=\"T%d\"%n", d.tool));
            out.append("END MACRO\n\n");
            opCount++;
        }
        for (ContourOp c : ops.contours) {
            out.append("BEGIN MACRO\n\tNAME=ROUT\n");
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=DP,VALUE=%.3f%n", c.depth));
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=WSP,VALUE=%.0f%n", c.feed));
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=TNM,VALUE=\"T%d\"%n", c.tool));
            out.append("END MACRO\n");
            out.append("BEGIN MACRO\n\tNAME=START_POINT\n");
            out.append(String.format(Locale.ROOT, "\tPARAM,NAME=X,VALUE=%.3f%n\tPARAM,NAME=Y,VALUE=%.3f%n\tPARAM,NAME=Z,VALUE=%.3f%n",
                    c.startX, c.startY, c.depth));
            out.append("END MACRO\n");
            for (ContourStep st : c.steps) {
                if (st.arc) {
                    out.append("BEGIN MACRO\n\tNAME=ARC_EPCE\n");
                    out.append(String.format(Locale.ROOT,
                            "\tPARAM,NAME=XE,VALUE=%.3f%n\tPARAM,NAME=YE,VALUE=%.3f%n\tPARAM,NAME=XC,VALUE=%.3f%n\tPARAM,NAME=YC,VALUE=%.3f%n\tPARAM,NAME=DIR,VALUE=%d%n",
                            st.x, st.y, st.cx, st.cy, st.ccw ? 1 : 2));
                    out.append("END MACRO\n");
                } else {
                    out.append("BEGIN MACRO\n\tNAME=LINE_EP\n");
                    out.append(String.format(Locale.ROOT, "\tPARAM,NAME=XE,VALUE=%.3f%n\tPARAM,NAME=YE,VALUE=%.3f%n",
                            st.x, st.y));
                    out.append("END MACRO\n");
                }
            }
            out.append("BEGIN MACRO\n\tNAME=ENDPATH\nEND MACRO\n\n");
            opCount++;
        }
        return new PanelExport(out.toString(), opCount, ops.warnings);
    }

    private static PanelExport emitScmXxl(List<ToolpathSegment> segments, StockBounds bounds) {
        PanelOps ops = extractPanelOps(segments);
        double lx = Math.max(10.0d, bounds.lengthX());
        double wy = Math.max(10.0d, bounds.widthY());
        double tz = Math.max(3.0d, bounds.thicknessZ());

        StringBuilder out = new StringBuilder();
        out.append(String.format(Locale.ROOT, "H DX=%.3f DY=%.3f DZ=%.3f -A C=0 T=0 R=1%n", lx, wy, tz));
        out.append("; Converted by NcSim\n");

        int opCount = 0;
        for (DrillOp d : ops.drills) {
            out.append(String.format(Locale.ROOT, "XB X=%.3f Y=%.3f Z=%.3f D=8 T=%d%n",
                    d.x, d.y, d.depth, d.tool));
            opCount++;
        }
        for (ContourOp c : ops.contours) {
            double vMMin = Math.max(0.5d, c.feed / 1000.0d);
            out.append(String.format(Locale.ROOT, "G0 X=%.3f Y=%.3f Z=%.3f T=%d S=%.0f%n",
                    c.startX, c.startY, c.depth, c.tool, DEFAULT_SPINDLE_RPM));
            double prevX = c.startX, prevY = c.startY;
            for (ContourStep st : c.steps) {
                if (st.arc) {
                    String g = st.ccw ? "G3" : "G2";
                    out.append(String.format(Locale.ROOT, "%s X=%.3f Y=%.3f I=%.3f J=%.3f V=%.2f%n",
                            g, st.x, st.y, st.cx - prevX, st.cy - prevY, vMMin));
                } else {
                    out.append(String.format(Locale.ROOT, "G1 X=%.3f Y=%.3f V=%.2f%n", st.x, st.y, vMMin));
                }
                prevX = st.x;
                prevY = st.y;
            }
            opCount++;
        }
        return new PanelExport(out.toString(), opCount, ops.warnings);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static StockBounds inferStockBounds(List<ToolpathSegment> segments) {
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (ToolpathSegment seg : segments) {
            ToolpathSegment.SegmentType t = seg.type();
            if (t == ToolpathSegment.SegmentType.LINEAR
                    || t == ToolpathSegment.SegmentType.ARC_CW
                    || t == ToolpathSegment.SegmentType.ARC_CCW) {
                minX = Math.min(minX, Math.min(seg.x0(), seg.x1()));
                maxX = Math.max(maxX, Math.max(seg.x0(), seg.x1()));
                minY = Math.min(minY, Math.min(seg.y0(), seg.y1()));
                maxY = Math.max(maxY, Math.max(seg.y0(), seg.y1()));
                minZ = Math.min(minZ, Math.min(seg.z0(), seg.z1()));
                maxZ = Math.max(maxZ, Math.max(seg.z0(), seg.z1()));
            }
        }
        if (!Double.isFinite(minX)) {
            return new StockBounds(0.0d, 400.0d, 0.0d, 300.0d, -19.0d, 0.0d);
        }
        return new StockBounds(
                Math.min(0.0d, minX),
                Math.max(maxX, minX + 50.0d),
                Math.min(0.0d, minY),
                Math.max(maxY, minY + 50.0d),
                Math.min(minZ, -10.0d),
                Math.max(0.0d, maxZ));
    }

    private static int countMotionSegments(List<ToolpathSegment> segments) {
        int count = 0;
        for (ToolpathSegment seg : segments) {
            ToolpathSegment.SegmentType t = seg.type();
            if (t == ToolpathSegment.SegmentType.RAPID
                    || t == ToolpathSegment.SegmentType.LINEAR
                    || t == ToolpathSegment.SegmentType.ARC_CW
                    || t == ToolpathSegment.SegmentType.ARC_CCW) {
                count++;
            }
        }
        return count;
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
        if ((s != null) && (s.length() >= 2) && (s.charAt(0) == '"') && (s.charAt(s.length() - 1) == '"')) {
            return s.substring(1, s.length() - 1);
        }
        return (s != null) ? s : "";
    }

    private static double parseDoubleOr(String raw, double fallback) {
        if ((raw == null) || raw.isBlank()) {
            return fallback;
        }
        try {
            double v = Double.parseDouble(raw.trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int extractToolNumber(String raw, int fallback) {
        if ((raw == null) || raw.isBlank()) {
            return fallback;
        }
        Matcher m = DIGITS_IN_TEXT.matcher(raw);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                if (v > 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static String extractDigitsOrDefault(String raw, String fallback) {
        if ((raw == null) || raw.isBlank()) {
            return fallback;
        }
        Matcher m = DIGITS_IN_TEXT.matcher(raw);
        return m.find() ? m.group(1) : fallback;
    }
}
