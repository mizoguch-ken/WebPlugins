package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Immutable machine and G-code dialect template defining kinematics, limits, defaults, and protocol behavior.
 *
 * @author mizoguch-ken
 */
public final class GCodeTemplate {

    public enum MachineType {
        MILL,
        LATHE,
        PRINTER_3D,
        LASER,
        ROUTER,
        PLASMA,
        WIRE_EDM,
        PLOTTER,
        CUSTOM
    }

    public enum Dialect {
        ISO,
        FANUC,
        GRBL,
        MARLIN,
        MITSUBISHI,
        OKUMA,
        MAZAK,
        HAAS,
        SIEMENS,
        HEIDENHAIN,
        LINUXCNC,
        MACH3,
        KLIPPER,
        REPRAP,
        SMOOTHIEWARE,
        HOMAG,
        BIESSE,
        SCM,
        CUSTOM
    }

    public enum SystemVariableProfile {
        STANDARD,
        FANUC_0M,
        FANUC_0I_MF,
        FANUC_16I_18I_21I_M,
        FANUC_30I_31I_B,
        FANUC_15I_M,
        FANUC_0I_TF,
        FANUC_31I_TB
    }

    public enum ToolOffsetMemory {
        MEMORY_A(0),
        MEMORY_B(1),
        MEMORY_C(2);

        private final int code_;

        ToolOffsetMemory(int code) {
            code_ = code;
        }

        public int code() {
            return code_;
        }
    }

    public enum ResponseProtocol {
        ISO,
        GRBL,
        MARLIN
    }

    public enum Units {
        MM,
        INCH
    }

    public enum Plane {
        XY,
        ZX,
        YZ
    }

    public enum ToolType {
        FLAT,
        BALL,
        BULLNOSE,
        DRILL,
        V_BIT,
        CHAMFER,
        FACE_MILL,
        TAP,
        REAMER,
        LASER,
        NOZZLE,
        TURNING
    }

    public record AxisLimit(double min, double max) {

        public AxisLimit {
            if (!Double.isFinite(min) || !Double.isFinite(max) || (min > max)) {
                throw new IllegalArgumentException("Invalid axis limit [" + min + ", " + max + "]");
            }
        }

        public boolean contains(double value) {
            return (value >= (min - 1e-6)) && (value <= (max + 1e-6));
        }

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("min", min);
            obj.addProperty("max", max);
            return obj;
        }
    }

    public record ToolSpec(
            double lengthOffset,
            double diameter,
            String description,
            ToolType type,
            double tipAngleDeg,
            double fluteLength,
            double cornerRadius,
            int flutes,
            double shankDiameter,
            double overallLength,
            String color) {

        public ToolSpec(double lengthOffset, double diameter, String description) {
            this(lengthOffset, diameter, description, ToolType.FLAT, 180.0d, 30.0d);
        }

        public ToolSpec(double lengthOffset, double diameter, String description,
                ToolType type, double tipAngleDeg, double fluteLength) {
            this(lengthOffset, diameter, description, type, tipAngleDeg, fluteLength,
                    0.0d, defaultFlutes(type), (diameter > 0.0d) ? diameter : 0.0d,
                    Math.max(fluteLength + 25.0d, 50.0d), "");
        }

        public ToolSpec {
            description = (description != null) ? description : "";
            type = (type != null) ? type : ToolType.FLAT;
            color = (color != null) ? color.trim() : "";
            if (!Double.isFinite(lengthOffset) || !Double.isFinite(diameter) || (diameter < 0.0d)
                    || !Double.isFinite(tipAngleDeg) || (tipAngleDeg <= 0.0d) || (tipAngleDeg > 180.0d)
                    || !Double.isFinite(fluteLength) || (fluteLength < 0.0d)
                    || !Double.isFinite(cornerRadius) || (cornerRadius < 0.0d)
                    || ((diameter > 0.0d) && (cornerRadius > diameter * 0.5d + 1e-6d))
                    || ((diameter == 0.0d) && (cornerRadius > 0.0d))
                    || (flutes < 0) || (flutes > 64)
                    || !Double.isFinite(shankDiameter) || (shankDiameter < 0.0d)
                    || !Double.isFinite(overallLength) || (overallLength < 0.0d)) {
                throw new IllegalArgumentException("Invalid tool spec");
            }
            if (!color.isEmpty() && !color.matches("^#[0-9A-Fa-f]{6}$")) {
                throw new IllegalArgumentException("Invalid tool color: " + color);
            }
        }

        private static int defaultFlutes(ToolType toolType) {
            if (toolType == null) {
                return 2;
            }
            return switch (toolType) {
                case LASER, NOZZLE, TURNING -> 0;
                default -> 2;
            };
        }

        public ToolSpec withLengthOffset(double newLengthOffset) {
            return new ToolSpec(newLengthOffset, diameter, description, type, tipAngleDeg, fluteLength,
                    cornerRadius, flutes, shankDiameter, overallLength, color);
        }

        public ToolSpec withDiameter(double newDiameter) {
            double clampedCorner = (newDiameter > 0.0d) ? Math.min(cornerRadius, newDiameter * 0.5d) : 0.0d;
            return new ToolSpec(lengthOffset, newDiameter, description, type, tipAngleDeg, fluteLength,
                    clampedCorner, flutes, shankDiameter, overallLength, color);
        }

        public static ToolSpec fromJson(JsonObject specObj) {
            double len = specObj.has("lengthOffset") ? specObj.get("lengthOffset").getAsDouble() : 0.0d;
            double dia = specObj.has("diameter") ? specObj.get("diameter").getAsDouble() : 0.0d;
            String desc = specObj.has("description") ? specObj.get("description").getAsString() : "";
            ToolType toolType = specObj.has("type")
                    ? parseEnum(ToolType.class, specObj.get("type").getAsString(), "tool.type")
                    : ToolType.FLAT;
            double defaultTip = switch (toolType) {
                case DRILL -> 118.0d;
                case V_BIT -> 60.0d;
                case CHAMFER -> 90.0d;
                default -> 180.0d;
            };
            double tipAngle = specObj.has("tipAngleDeg")
                    ? specObj.get("tipAngleDeg").getAsDouble()
                    : defaultTip;
            double flute = specObj.has("fluteLength") ? specObj.get("fluteLength").getAsDouble() : 30.0d;
            double defaultCorner = (toolType == ToolType.BULLNOSE && dia > 0.0d)
                    ? Math.min(dia * 0.15d, dia * 0.45d)
                    : 0.0d;
            double corner = specObj.has("cornerRadius")
                    ? specObj.get("cornerRadius").getAsDouble()
                    : defaultCorner;
            int fluteCount = specObj.has("flutes")
                    ? specObj.get("flutes").getAsInt()
                    : defaultFlutes(toolType);
            double shank = specObj.has("shankDiameter")
                    ? specObj.get("shankDiameter").getAsDouble()
                    : ((dia > 0.0d) ? dia : 0.0d);
            double overall = specObj.has("overallLength")
                    ? specObj.get("overallLength").getAsDouble()
                    : Math.max(flute + 25.0d, 50.0d);
            String col = specObj.has("color") && !specObj.get("color").isJsonNull()
                    ? specObj.get("color").getAsString()
                    : "";
            return new ToolSpec(len, dia, desc, toolType, tipAngle, flute,
                    corner, fluteCount, shank, overall, col);
        }

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("lengthOffset", lengthOffset);
            obj.addProperty("diameter", diameter);
            obj.addProperty("description", description);
            obj.addProperty("type", type.name());
            obj.addProperty("tipAngleDeg", tipAngleDeg);
            obj.addProperty("fluteLength", fluteLength);
            obj.addProperty("cornerRadius", cornerRadius);
            obj.addProperty("flutes", flutes);
            obj.addProperty("shankDiameter", shankDiameter);
            obj.addProperty("overallLength", overallLength);
            obj.addProperty("color", color);
            return obj;
        }
    }

    public record CustomMCode(boolean pause, double dwellSec, String message, String response) {

        public CustomMCode {
            if (!Double.isFinite(dwellSec) || (dwellSec < 0.0d)) {
                throw new IllegalArgumentException("Invalid dwell seconds: " + dwellSec);
            }
            message = (message != null) ? message : "";
            response = (response != null) ? response : "";
        }

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("pause", pause);
            obj.addProperty("dwellSec", dwellSec);
            obj.addProperty("message", message);
            obj.addProperty("response", response);
            return obj;
        }
    }

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Set<String> SUPPORTED_AXES = Set.of("X", "Y", "Z", "A", "B", "C", "E");
    private static final Set<String> WORK_SYSTEMS = Set.of("G54", "G55", "G56", "G57", "G58", "G59");

    private final String id_;
    private final String name_;
    private final String description_;
    private final boolean builtIn_;
    private final String extendsId_;
    private final MachineType machineType_;
    private final Dialect dialect_;
    private final ResponseProtocol responseProtocol_;
    private final List<String> axes_;
    private final Units defaultUnits_;
    private final Plane defaultPlane_;
    private final boolean defaultAbsolute_;
    private final boolean defaultArcIncremental_;
    private final boolean defaultExtruderAbsolute_;
    private final boolean diameterMode_;
    private final boolean laserMode_;
    private final double rapidFeedMmPerMin_;
    private final double defaultFeedMmPerMin_;
    private final double maxFeedMmPerMin_;
    private final double maxSpindleRpm_;
    private final double arcSegmentToleranceMm_;
    private final double accelerationMmPerSec2_;
    private final double heaterRampDegPerSec_;
    private final boolean softLimitsEnabled_;
    private final Map<String, AxisLimit> limits_;
    private final Map<String, Double> homePosition_;
    private final Map<String, Map<String, Double>> workOffsets_;
    private final Map<Integer, ToolSpec> toolTable_;
    private final Map<String, String> codeAliases_;
    private final Set<String> ignoredCodes_;
    private final Map<Integer, CustomMCode> customMCodes_;
    private final Map<String, Double> grblSettings_;
    private final Map<String, Double> fanucParameters_;
    private final boolean strictUnknownCodes_;
    private final boolean enableMacros_;
    private final boolean enableSubprograms_;
    private final boolean blockDeleteEnabled_;
    private final SystemVariableProfile systemVariableProfile_;
    private final ToolOffsetMemory toolOffsetMemory_;

    private GCodeTemplate(Builder b) {
        id_ = validateId(b.id);
        name_ = ((b.name != null) && !b.name.isBlank()) ? b.name.trim() : id_;
        description_ = (b.description != null) ? b.description.trim() : "";
        builtIn_ = b.builtIn;
        extendsId_ = b.extendsId;
        machineType_ = (b.machineType != null) ? b.machineType : MachineType.MILL;
        dialect_ = (b.dialect != null) ? b.dialect : Dialect.ISO;
        responseProtocol_ = (b.responseProtocol != null) ? b.responseProtocol : ResponseProtocol.ISO;
        axes_ = Collections.unmodifiableList(new ArrayList<>(b.axes));
        if (axes_.isEmpty()) {
            throw new IllegalArgumentException("Template axes must not be empty");
        }
        defaultUnits_ = (b.defaultUnits != null) ? b.defaultUnits : Units.MM;
        defaultPlane_ = (b.defaultPlane != null) ? b.defaultPlane : Plane.XY;
        defaultAbsolute_ = b.defaultAbsolute;
        defaultArcIncremental_ = b.defaultArcIncremental;
        defaultExtruderAbsolute_ = b.defaultExtruderAbsolute;
        diameterMode_ = b.diameterMode;
        laserMode_ = b.laserMode;
        rapidFeedMmPerMin_ = requirePositive(b.rapidFeedMmPerMin, "rapidFeedMmPerMin");
        defaultFeedMmPerMin_ = requirePositive(b.defaultFeedMmPerMin, "defaultFeedMmPerMin");
        maxFeedMmPerMin_ = requirePositive(b.maxFeedMmPerMin, "maxFeedMmPerMin");
        maxSpindleRpm_ = requireNonNegative(b.maxSpindleRpm, "maxSpindleRpm");
        arcSegmentToleranceMm_ = requirePositive(b.arcSegmentToleranceMm, "arcSegmentToleranceMm");
        accelerationMmPerSec2_ = requirePositive(b.accelerationMmPerSec2, "accelerationMmPerSec2");
        heaterRampDegPerSec_ = requirePositive(b.heaterRampDegPerSec, "heaterRampDegPerSec");
        softLimitsEnabled_ = b.softLimitsEnabled;
        limits_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.limits));
        homePosition_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.homePosition));
        Map<String, Map<String, Double>> offsetsCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Double>> entry : b.workOffsets.entrySet()) {
            offsetsCopy.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
        }
        workOffsets_ = Collections.unmodifiableMap(offsetsCopy);
        toolTable_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.toolTable));
        codeAliases_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.codeAliases));
        ignoredCodes_ = Collections.unmodifiableSet(new LinkedHashSet<>(b.ignoredCodes));
        customMCodes_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.customMCodes));
        grblSettings_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.grblSettings));
        fanucParameters_ = Collections.unmodifiableMap(new LinkedHashMap<>(b.fanucParameters));
        strictUnknownCodes_ = b.strictUnknownCodes;
        enableMacros_ = b.enableMacros;
        enableSubprograms_ = b.enableSubprograms;
        blockDeleteEnabled_ = b.blockDeleteEnabled;
        if (b.systemVariableProfile != null) {
            systemVariableProfile_ = b.systemVariableProfile;
        } else if (dialect_ == Dialect.FANUC) {
            systemVariableProfile_ = (machineType_ == MachineType.LATHE)
                    ? SystemVariableProfile.FANUC_0I_TF
                    : SystemVariableProfile.FANUC_0I_MF;
        } else {
            systemVariableProfile_ = SystemVariableProfile.STANDARD;
        }
        toolOffsetMemory_ = (b.toolOffsetMemory != null)
                ? b.toolOffsetMemory
                : FanucVariableMap.defaultMemoryFor(systemVariableProfile_);
    }

    public String id() {
        return id_;
    }

    public String name() {
        return name_;
    }

    public String description() {
        return description_;
    }

    public boolean builtIn() {
        return builtIn_;
    }

    public String extendsId() {
        return extendsId_;
    }

    public MachineType machineType() {
        return machineType_;
    }

    public Dialect dialect() {
        return dialect_;
    }

    public ResponseProtocol responseProtocol() {
        return responseProtocol_;
    }

    public List<String> axes() {
        return axes_;
    }

    public Units defaultUnits() {
        return defaultUnits_;
    }

    public Plane defaultPlane() {
        return defaultPlane_;
    }

    public boolean defaultAbsolute() {
        return defaultAbsolute_;
    }

    public boolean defaultArcIncremental() {
        return defaultArcIncremental_;
    }

    public boolean defaultExtruderAbsolute() {
        return defaultExtruderAbsolute_;
    }

    public boolean diameterMode() {
        return diameterMode_;
    }

    public boolean laserMode() {
        return laserMode_;
    }

    public double rapidFeedMmPerMin() {
        return rapidFeedMmPerMin_;
    }

    public double defaultFeedMmPerMin() {
        return defaultFeedMmPerMin_;
    }

    public double maxFeedMmPerMin() {
        return maxFeedMmPerMin_;
    }

    public double maxSpindleRpm() {
        return maxSpindleRpm_;
    }

    public double arcSegmentToleranceMm() {
        return arcSegmentToleranceMm_;
    }

    public double accelerationMmPerSec2() {
        return accelerationMmPerSec2_;
    }

    public double heaterRampDegPerSec() {
        return heaterRampDegPerSec_;
    }

    public boolean softLimitsEnabled() {
        return softLimitsEnabled_;
    }

    public Map<String, AxisLimit> limits() {
        return limits_;
    }

    public Map<String, Double> homePosition() {
        return homePosition_;
    }

    public Map<String, Map<String, Double>> workOffsets() {
        return workOffsets_;
    }

    public Map<Integer, ToolSpec> toolTable() {
        return toolTable_;
    }

    public Map<String, String> codeAliases() {
        return codeAliases_;
    }

    public Set<String> ignoredCodes() {
        return ignoredCodes_;
    }

    public Map<Integer, CustomMCode> customMCodes() {
        return customMCodes_;
    }

    public Map<String, Double> grblSettings() {
        return grblSettings_;
    }

    public Map<String, Double> fanucParameters() {
        return fanucParameters_;
    }

    public boolean strictUnknownCodes() {
        return strictUnknownCodes_;
    }

    public boolean enableMacros() {
        return enableMacros_;
    }

    public boolean enableSubprograms() {
        return enableSubprograms_;
    }

    public boolean blockDeleteEnabled() {
        return blockDeleteEnabled_;
    }

    public SystemVariableProfile systemVariableProfile() {
        return systemVariableProfile_;
    }

    public ToolOffsetMemory toolOffsetMemory() {
        return toolOffsetMemory_;
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public JsonObject toSummaryJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id_);
        obj.addProperty("name", name_);
        obj.addProperty("description", description_);
        obj.addProperty("builtIn", builtIn_);
        if (extendsId_ != null) {
            obj.addProperty("extends", extendsId_);
        }
        obj.addProperty("machineType", machineType_.name());
        obj.addProperty("dialect", dialect_.name());
        obj.addProperty("responseProtocol", responseProtocol_.name());
        obj.addProperty("systemVariableProfile", systemVariableProfile_.name());
        obj.addProperty("toolOffsetMemory", toolOffsetMemory_.name());
        JsonArray axesArr = new JsonArray();
        for (String axis : axes_) {
            axesArr.add(axis);
        }
        obj.add("axes", axesArr);
        return obj;
    }

    public JsonObject toJsonObject() {
        JsonObject obj = toSummaryJsonObject();
        obj.addProperty("defaultUnits", defaultUnits_.name());
        obj.addProperty("defaultPlane", defaultPlane_.name());
        obj.addProperty("defaultAbsolute", defaultAbsolute_);
        obj.addProperty("defaultArcIncremental", defaultArcIncremental_);
        obj.addProperty("defaultExtruderAbsolute", defaultExtruderAbsolute_);
        obj.addProperty("diameterMode", diameterMode_);
        obj.addProperty("laserMode", laserMode_);
        obj.addProperty("rapidFeedMmPerMin", rapidFeedMmPerMin_);
        obj.addProperty("defaultFeedMmPerMin", defaultFeedMmPerMin_);
        obj.addProperty("maxFeedMmPerMin", maxFeedMmPerMin_);
        obj.addProperty("maxSpindleRpm", maxSpindleRpm_);
        obj.addProperty("arcSegmentToleranceMm", arcSegmentToleranceMm_);
        obj.addProperty("accelerationMmPerSec2", accelerationMmPerSec2_);
        obj.addProperty("heaterRampDegPerSec", heaterRampDegPerSec_);
        obj.addProperty("softLimitsEnabled", softLimitsEnabled_);
        obj.addProperty("strictUnknownCodes", strictUnknownCodes_);
        obj.addProperty("enableMacros", enableMacros_);
        obj.addProperty("enableSubprograms", enableSubprograms_);
        obj.addProperty("blockDeleteEnabled", blockDeleteEnabled_);

        JsonObject limitsObj = new JsonObject();
        for (Map.Entry<String, AxisLimit> entry : limits_.entrySet()) {
            limitsObj.add(entry.getKey(), entry.getValue().toJsonObject());
        }
        obj.add("limits", limitsObj);

        JsonObject homeObj = new JsonObject();
        for (Map.Entry<String, Double> entry : homePosition_.entrySet()) {
            homeObj.addProperty(entry.getKey(), entry.getValue());
        }
        obj.add("homePosition", homeObj);

        JsonObject offsetsObj = new JsonObject();
        for (Map.Entry<String, Map<String, Double>> csEntry : workOffsets_.entrySet()) {
            JsonObject csObj = new JsonObject();
            for (Map.Entry<String, Double> axisEntry : csEntry.getValue().entrySet()) {
                csObj.addProperty(axisEntry.getKey(), axisEntry.getValue());
            }
            offsetsObj.add(csEntry.getKey(), csObj);
        }
        obj.add("workOffsets", offsetsObj);

        JsonObject toolsObj = new JsonObject();
        for (Map.Entry<Integer, ToolSpec> entry : toolTable_.entrySet()) {
            toolsObj.add(String.valueOf(entry.getKey()), entry.getValue().toJsonObject());
        }
        obj.add("toolTable", toolsObj);

        JsonObject aliasesObj = new JsonObject();
        for (Map.Entry<String, String> entry : codeAliases_.entrySet()) {
            aliasesObj.addProperty(entry.getKey(), entry.getValue());
        }
        obj.add("codeAliases", aliasesObj);

        JsonArray ignoredArr = new JsonArray();
        for (String code : ignoredCodes_) {
            ignoredArr.add(code);
        }
        obj.add("ignoredCodes", ignoredArr);

        JsonObject mCodesObj = new JsonObject();
        for (Map.Entry<Integer, CustomMCode> entry : customMCodes_.entrySet()) {
            mCodesObj.add(String.valueOf(entry.getKey()), entry.getValue().toJsonObject());
        }
        obj.add("customMCodes", mCodesObj);

        JsonObject grblObj = new JsonObject();
        for (Map.Entry<String, Double> entry : grblSettings_.entrySet()) {
            grblObj.addProperty(entry.getKey(), entry.getValue());
        }
        obj.add("grblSettings", grblObj);

        JsonObject fanucParamsObj = new JsonObject();
        for (Map.Entry<String, Double> entry : fanucParameters_.entrySet()) {
            fanucParamsObj.addProperty(entry.getKey(), entry.getValue());
        }
        obj.add("fanucParameters", fanucParamsObj);

        return obj;
    }

    public static GCodeTemplate fromJson(JsonObject json,
            Function<String, GCodeTemplate> parentLookup,
            boolean builtIn) {
        if (json == null) {
            throw new IllegalArgumentException("JSON object is null");
        }
        String id = getString(json, "id");
        if (id == null) {
            throw new IllegalArgumentException("Missing template 'id'");
        }
        Builder builder;
        String extendsId = getString(json, "extends");
        if (extendsId != null) {
            GCodeTemplate parent = (parentLookup != null) ? parentLookup.apply(extendsId) : null;
            if (parent == null) {
                throw new IllegalArgumentException("Parent template not found: " + extendsId);
            }
            builder = parent.toBuilder();
            builder.extendsId(extendsId);
        } else {
            builder = new Builder();
        }

        builder.id(id).builtIn(builtIn);
        String name = getString(json, "name");
        if (name != null) {
            builder.name(name);
        } else if (extendsId != null) {
            builder.name(id);
        }
        String description = getString(json, "description");
        if (description != null) {
            builder.description(description);
        }
        String machineType = getString(json, "machineType");
        if (machineType != null) {
            builder.machineType(parseEnum(MachineType.class, machineType, "machineType"));
        }
        String dialect = getString(json, "dialect");
        if (dialect != null) {
            builder.dialect(parseEnum(Dialect.class, dialect, "dialect"));
        }
        String protocol = getString(json, "responseProtocol");
        if (protocol != null) {
            builder.responseProtocol(parseEnum(ResponseProtocol.class, protocol, "responseProtocol"));
        }
        String sysVarProfile = getString(json, "systemVariableProfile");
        if (sysVarProfile != null) {
            builder.systemVariableProfile(parseEnum(SystemVariableProfile.class, sysVarProfile, "systemVariableProfile"));
        }
        String toolOffsetMem = getString(json, "toolOffsetMemory");
        if (toolOffsetMem != null) {
            builder.toolOffsetMemory(parseEnum(ToolOffsetMemory.class, toolOffsetMem, "toolOffsetMemory"));
        }
        if (json.has("axes")) {
            JsonArray arr = requireArray(json.get("axes"), "axes");
            List<String> axes = new ArrayList<>();
            for (JsonElement elem : arr) {
                String axis = elem.getAsString().trim().toUpperCase(Locale.ROOT);
                if (!SUPPORTED_AXES.contains(axis)) {
                    throw new IllegalArgumentException("Unsupported axis: " + axis);
                }
                if (!axes.contains(axis)) {
                    axes.add(axis);
                }
            }
            builder.axes(axes);
        }
        String units = getString(json, "defaultUnits");
        if (units != null) {
            builder.defaultUnits(parseEnum(Units.class, units, "defaultUnits"));
        }
        String plane = getString(json, "defaultPlane");
        if (plane != null) {
            builder.defaultPlane(parseEnum(Plane.class, plane, "defaultPlane"));
        }
        if (json.has("defaultAbsolute")) {
            builder.defaultAbsolute(json.get("defaultAbsolute").getAsBoolean());
        }
        if (json.has("defaultArcIncremental")) {
            builder.defaultArcIncremental(json.get("defaultArcIncremental").getAsBoolean());
        }
        if (json.has("defaultExtruderAbsolute")) {
            builder.defaultExtruderAbsolute(json.get("defaultExtruderAbsolute").getAsBoolean());
        }
        if (json.has("diameterMode")) {
            builder.diameterMode(json.get("diameterMode").getAsBoolean());
        }
        if (json.has("laserMode")) {
            builder.laserMode(json.get("laserMode").getAsBoolean());
        }
        if (json.has("rapidFeedMmPerMin")) {
            builder.rapidFeedMmPerMin(json.get("rapidFeedMmPerMin").getAsDouble());
        }
        if (json.has("defaultFeedMmPerMin")) {
            builder.defaultFeedMmPerMin(json.get("defaultFeedMmPerMin").getAsDouble());
        }
        if (json.has("maxFeedMmPerMin")) {
            builder.maxFeedMmPerMin(json.get("maxFeedMmPerMin").getAsDouble());
        }
        if (json.has("maxSpindleRpm")) {
            builder.maxSpindleRpm(json.get("maxSpindleRpm").getAsDouble());
        }
        if (json.has("arcSegmentToleranceMm")) {
            builder.arcSegmentToleranceMm(json.get("arcSegmentToleranceMm").getAsDouble());
        }
        if (json.has("accelerationMmPerSec2")) {
            builder.accelerationMmPerSec2(json.get("accelerationMmPerSec2").getAsDouble());
        }
        if (json.has("heaterRampDegPerSec")) {
            builder.heaterRampDegPerSec(json.get("heaterRampDegPerSec").getAsDouble());
        }
        if (json.has("softLimitsEnabled")) {
            builder.softLimitsEnabled(json.get("softLimitsEnabled").getAsBoolean());
        }
        if (json.has("strictUnknownCodes")) {
            builder.strictUnknownCodes(json.get("strictUnknownCodes").getAsBoolean());
        }
        if (json.has("enableMacros")) {
            builder.enableMacros(json.get("enableMacros").getAsBoolean());
        }
        if (json.has("enableSubprograms")) {
            builder.enableSubprograms(json.get("enableSubprograms").getAsBoolean());
        }
        if (json.has("blockDeleteEnabled")) {
            builder.blockDeleteEnabled(json.get("blockDeleteEnabled").getAsBoolean());
        }
        if (json.has("limits")) {
            JsonObject limitsObj = requireObject(json.get("limits"), "limits");
            for (Map.Entry<String, JsonElement> entry : limitsObj.entrySet()) {
                String axis = normalizeAxis(entry.getKey());
                JsonObject limObj = requireObject(entry.getValue(), "limits." + axis);
                if (!limObj.has("min") || !limObj.has("max")) {
                    throw new IllegalArgumentException("Axis limit requires 'min' and 'max': " + axis);
                }
                builder.limit(axis, limObj.get("min").getAsDouble(), limObj.get("max").getAsDouble());
            }
        }
        if (json.has("homePosition")) {
            JsonObject homeObj = requireObject(json.get("homePosition"), "homePosition");
            for (Map.Entry<String, JsonElement> entry : homeObj.entrySet()) {
                builder.home(normalizeAxis(entry.getKey()), entry.getValue().getAsDouble());
            }
        }
        if (json.has("workOffsets")) {
            JsonObject offsetsObj = requireObject(json.get("workOffsets"), "workOffsets");
            for (Map.Entry<String, JsonElement> csEntry : offsetsObj.entrySet()) {
                String cs = csEntry.getKey().trim().toUpperCase(Locale.ROOT);
                if (!WORK_SYSTEMS.contains(cs)) {
                    throw new IllegalArgumentException("Unsupported work coordinate system: " + cs);
                }
                JsonObject axesObj = requireObject(csEntry.getValue(), "workOffsets." + cs);
                Map<String, Double> axisVals = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> axisEntry : axesObj.entrySet()) {
                    double v = axisEntry.getValue().getAsDouble();
                    if (!Double.isFinite(v)) {
                        throw new IllegalArgumentException("Non-finite work offset value");
                    }
                    axisVals.put(normalizeAxis(axisEntry.getKey()), v);
                }
                builder.workOffset(cs, axisVals);
            }
        }
        if (json.has("toolTable")) {
            JsonObject toolsObj = requireObject(json.get("toolTable"), "toolTable");
            for (Map.Entry<String, JsonElement> entry : toolsObj.entrySet()) {
                int toolNum = parseToolNumber(entry.getKey());
                JsonObject specObj = requireObject(entry.getValue(), "toolTable." + toolNum);
                builder.tool(toolNum, ToolSpec.fromJson(specObj));
            }
        }
        if (json.has("codeAliases")) {
            JsonObject aliasObj = requireObject(json.get("codeAliases"), "codeAliases");
            for (Map.Entry<String, JsonElement> entry : aliasObj.entrySet()) {
                String src = normalizeCodeKey(entry.getKey());
                String dst = normalizeCodeKey(entry.getValue().getAsString());
                builder.codeAlias(src, dst);
            }
        }
        if (json.has("ignoredCodes")) {
            JsonArray arr = requireArray(json.get("ignoredCodes"), "ignoredCodes");
            for (JsonElement elem : arr) {
                builder.ignoredCode(normalizeCodeKey(elem.getAsString()));
            }
        }
        if (json.has("customMCodes")) {
            JsonObject mObj = requireObject(json.get("customMCodes"), "customMCodes");
            for (Map.Entry<String, JsonElement> entry : mObj.entrySet()) {
                int code = parseMCodeNumber(entry.getKey());
                JsonObject spec = requireObject(entry.getValue(), "customMCodes." + code);
                boolean pause = spec.has("pause") && spec.get("pause").getAsBoolean();
                double dwell = spec.has("dwellSec") ? spec.get("dwellSec").getAsDouble() : 0.0d;
                String msg = spec.has("message") ? spec.get("message").getAsString() : "";
                String resp = spec.has("response") ? spec.get("response").getAsString() : "";
                builder.customMCode(code, pause, dwell, msg, resp);
            }
        }
        if (json.has("grblSettings")) {
            JsonObject grblObj = requireObject(json.get("grblSettings"), "grblSettings");
            for (Map.Entry<String, JsonElement> entry : grblObj.entrySet()) {
                String key = entry.getKey().trim();
                double val = entry.getValue().getAsDouble();
                if (!Double.isFinite(val)) {
                    throw new IllegalArgumentException("Non-finite GRBL setting value for " + key);
                }
                builder.grblSetting(key, val);
            }
        }
        if (json.has("fanucParameters")) {
            JsonObject fpObj = requireObject(json.get("fanucParameters"), "fanucParameters");
            for (Map.Entry<String, JsonElement> entry : fpObj.entrySet()) {
                String key = entry.getKey().trim();
                FanucParameters.ParamKey pk = FanucParameters.ParamKey.parseStorageKey(key);
                double val = FanucParameters.parseJsonParamValue(entry.getValue(), null);
                builder.fanucParameter(pk.number(), pk.axis(), val);
            }
        }
        return builder.build();
    }

    public static String validateId(String id) {
        if ((id == null) || !ID_PATTERN.matcher(id.trim()).matches()) {
            throw new IllegalArgumentException("Invalid template id: " + id);
        }
        return id.trim();
    }

    public static String normalizeCodeKey(String code) {
        if (code == null) {
            throw new IllegalArgumentException("Code key is null");
        }
        String trimmed = code.trim().toUpperCase(Locale.ROOT);
        if (trimmed.length() < 2) {
            throw new IllegalArgumentException("Invalid G/M code key: " + code);
        }
        char letter = trimmed.charAt(0);
        if ((letter != 'G') && (letter != 'M')) {
            return trimmed;
        }
        String numPart = trimmed.substring(1);
        try {
            double val = Double.parseDouble(numPart);
            if (!Double.isFinite(val) || (val < 0.0d)) {
                throw new IllegalArgumentException("Invalid G/M code key: " + code);
            }
            if (Math.abs(val - Math.rint(val)) < 1e-9d) {
                return letter + Integer.toString((int) Math.rint(val));
            }
            String formatted = String.format(Locale.ROOT, "%.3f", val)
                    .replaceAll("0+$", "")
                    .replaceAll("\\.$", "");
            return letter + formatted;
        } catch (NumberFormatException ex) {
            return trimmed;
        }
    }

    private static String normalizeAxis(String axis) {
        String norm = (axis != null) ? axis.trim().toUpperCase(Locale.ROOT) : "";
        if (!SUPPORTED_AXES.contains(norm)) {
            throw new IllegalArgumentException("Unsupported axis: " + axis);
        }
        return norm;
    }

    private static int parseToolNumber(String key) {
        String s = key.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("T")) {
            s = s.substring(1);
        }
        int num = Integer.parseInt(s);
        if (num < 0) {
            throw new IllegalArgumentException("Negative tool number: " + key);
        }
        return num;
    }

    private static int parseMCodeNumber(String key) {
        String s = key.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("M")) {
            s = s.substring(1);
        }
        int num = Integer.parseInt(s);
        if (num < 0) {
            throw new IllegalArgumentException("Negative M-code number: " + key);
        }
        return num;
    }

    private static String getString(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        String s = obj.get(key).getAsString().trim();
        return s.isEmpty() ? null : s;
    }

    private static JsonObject requireObject(JsonElement elem, String name) {
        if ((elem == null) || !elem.isJsonObject()) {
            throw new IllegalArgumentException("Expected JSON object for '" + name + "'");
        }
        return elem.getAsJsonObject();
    }

    private static JsonArray requireArray(JsonElement elem, String name) {
        if ((elem == null) || !elem.isJsonArray()) {
            throw new IllegalArgumentException("Expected JSON array for '" + name + "'");
        }
        return elem.getAsJsonArray();
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid value for '" + field + "': " + value, ex);
        }
    }

    private static double requirePositive(double value, String name) {
        if (!Double.isFinite(value) || (value <= 0.0d)) {
            throw new IllegalArgumentException(name + " must be positive and finite: " + value);
        }
        return value;
    }

    private static double requireNonNegative(double value, String name) {
        if (!Double.isFinite(value) || (value < 0.0d)) {
            throw new IllegalArgumentException(name + " must be non-negative and finite: " + value);
        }
        return value;
    }

    public static final class Builder {

        private String id;
        private String name;
        private String description = "";
        private boolean builtIn;
        private String extendsId;
        private MachineType machineType = MachineType.MILL;
        private Dialect dialect = Dialect.ISO;
        private ResponseProtocol responseProtocol = ResponseProtocol.ISO;
        private final List<String> axes = new ArrayList<>(List.of("X", "Y", "Z"));
        private Units defaultUnits = Units.MM;
        private Plane defaultPlane = Plane.XY;
        private boolean defaultAbsolute = true;
        private boolean defaultArcIncremental = true;
        private boolean defaultExtruderAbsolute = true;
        private boolean diameterMode = false;
        private boolean laserMode = false;
        private double rapidFeedMmPerMin = 6000.0d;
        private double defaultFeedMmPerMin = 500.0d;
        private double maxFeedMmPerMin = 20000.0d;
        private double maxSpindleRpm = 24000.0d;
        private double arcSegmentToleranceMm = 0.05d;
        private double accelerationMmPerSec2 = 500.0d;
        private double heaterRampDegPerSec = 40.0d;
        private boolean softLimitsEnabled = false;
        private final Map<String, AxisLimit> limits = new LinkedHashMap<>();
        private final Map<String, Double> homePosition = new LinkedHashMap<>();
        private final Map<String, Map<String, Double>> workOffsets = new LinkedHashMap<>();
        private final Map<Integer, ToolSpec> toolTable = new LinkedHashMap<>();
        private final Map<String, String> codeAliases = new LinkedHashMap<>();
        private final Set<String> ignoredCodes = new LinkedHashSet<>();
        private final Map<Integer, CustomMCode> customMCodes = new LinkedHashMap<>();
        private final Map<String, Double> grblSettings = new LinkedHashMap<>();
        private final Map<String, Double> fanucParameters = new LinkedHashMap<>();
        private boolean strictUnknownCodes = false;
        private boolean enableMacros = false;
        private boolean enableSubprograms = true;
        private boolean blockDeleteEnabled = false;
        private SystemVariableProfile systemVariableProfile;
        private ToolOffsetMemory toolOffsetMemory;

        public Builder() {
        }

        private Builder(GCodeTemplate source) {
            id = source.id_;
            name = source.name_;
            description = source.description_;
            builtIn = source.builtIn_;
            extendsId = source.extendsId_;
            machineType = source.machineType_;
            dialect = source.dialect_;
            responseProtocol = source.responseProtocol_;
            axes.clear();
            axes.addAll(source.axes_);
            defaultUnits = source.defaultUnits_;
            defaultPlane = source.defaultPlane_;
            defaultAbsolute = source.defaultAbsolute_;
            defaultArcIncremental = source.defaultArcIncremental_;
            defaultExtruderAbsolute = source.defaultExtruderAbsolute_;
            diameterMode = source.diameterMode_;
            laserMode = source.laserMode_;
            rapidFeedMmPerMin = source.rapidFeedMmPerMin_;
            defaultFeedMmPerMin = source.defaultFeedMmPerMin_;
            maxFeedMmPerMin = source.maxFeedMmPerMin_;
            maxSpindleRpm = source.maxSpindleRpm_;
            arcSegmentToleranceMm = source.arcSegmentToleranceMm_;
            accelerationMmPerSec2 = source.accelerationMmPerSec2_;
            heaterRampDegPerSec = source.heaterRampDegPerSec_;
            softLimitsEnabled = source.softLimitsEnabled_;
            limits.putAll(source.limits_);
            homePosition.putAll(source.homePosition_);
            for (Map.Entry<String, Map<String, Double>> entry : source.workOffsets_.entrySet()) {
                workOffsets.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
            }
            toolTable.putAll(source.toolTable_);
            codeAliases.putAll(source.codeAliases_);
            ignoredCodes.addAll(source.ignoredCodes_);
            customMCodes.putAll(source.customMCodes_);
            grblSettings.putAll(source.grblSettings_);
            fanucParameters.putAll(source.fanucParameters_);
            strictUnknownCodes = source.strictUnknownCodes_;
            enableMacros = source.enableMacros_;
            enableSubprograms = source.enableSubprograms_;
            blockDeleteEnabled = source.blockDeleteEnabled_;
            systemVariableProfile = source.systemVariableProfile_;
            toolOffsetMemory = source.toolOffsetMemory_;
        }

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder builtIn(boolean builtIn) {
            this.builtIn = builtIn;
            return this;
        }

        public Builder extendsId(String extendsId) {
            this.extendsId = extendsId;
            return this;
        }

        public Builder machineType(MachineType machineType) {
            this.machineType = machineType;
            return this;
        }

        public Builder dialect(Dialect dialect) {
            this.dialect = dialect;
            return this;
        }

        public Builder responseProtocol(ResponseProtocol responseProtocol) {
            this.responseProtocol = responseProtocol;
            return this;
        }

        public Builder axes(List<String> axes) {
            this.axes.clear();
            this.axes.addAll(axes);
            return this;
        }

        public Builder defaultUnits(Units defaultUnits) {
            this.defaultUnits = defaultUnits;
            return this;
        }

        public Builder defaultPlane(Plane defaultPlane) {
            this.defaultPlane = defaultPlane;
            return this;
        }

        public Builder defaultAbsolute(boolean defaultAbsolute) {
            this.defaultAbsolute = defaultAbsolute;
            return this;
        }

        public Builder defaultArcIncremental(boolean defaultArcIncremental) {
            this.defaultArcIncremental = defaultArcIncremental;
            return this;
        }

        public Builder defaultExtruderAbsolute(boolean defaultExtruderAbsolute) {
            this.defaultExtruderAbsolute = defaultExtruderAbsolute;
            return this;
        }

        public Builder diameterMode(boolean diameterMode) {
            this.diameterMode = diameterMode;
            return this;
        }

        public Builder laserMode(boolean laserMode) {
            this.laserMode = laserMode;
            return this;
        }

        public Builder rapidFeedMmPerMin(double rapidFeedMmPerMin) {
            this.rapidFeedMmPerMin = rapidFeedMmPerMin;
            return this;
        }

        public Builder defaultFeedMmPerMin(double defaultFeedMmPerMin) {
            this.defaultFeedMmPerMin = defaultFeedMmPerMin;
            return this;
        }

        public Builder maxFeedMmPerMin(double maxFeedMmPerMin) {
            this.maxFeedMmPerMin = maxFeedMmPerMin;
            return this;
        }

        public Builder maxSpindleRpm(double maxSpindleRpm) {
            this.maxSpindleRpm = maxSpindleRpm;
            return this;
        }

        public Builder arcSegmentToleranceMm(double arcSegmentToleranceMm) {
            this.arcSegmentToleranceMm = arcSegmentToleranceMm;
            return this;
        }

        public Builder accelerationMmPerSec2(double accelerationMmPerSec2) {
            this.accelerationMmPerSec2 = accelerationMmPerSec2;
            return this;
        }

        public Builder heaterRampDegPerSec(double heaterRampDegPerSec) {
            this.heaterRampDegPerSec = heaterRampDegPerSec;
            return this;
        }

        public Builder softLimitsEnabled(boolean softLimitsEnabled) {
            this.softLimitsEnabled = softLimitsEnabled;
            return this;
        }

        public Builder limit(String axis, double min, double max) {
            this.limits.put(axis, new AxisLimit(min, max));
            return this;
        }

        public Builder home(String axis, double value) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("Non-finite home value for " + axis);
            }
            this.homePosition.put(axis, value);
            return this;
        }

        public Builder workOffset(String cs, Map<String, Double> values) {
            this.workOffsets.put(cs, new LinkedHashMap<>(values));
            return this;
        }

        public Builder tool(int number, double lengthOffset, double diameter, String description) {
            this.toolTable.put(number, new ToolSpec(lengthOffset, diameter, description));
            return this;
        }

        public Builder tool(int number, ToolSpec spec) {
            this.toolTable.put(number, spec);
            return this;
        }

        public Builder codeAlias(String from, String to) {
            this.codeAliases.put(from, to);
            return this;
        }

        public Builder ignoredCode(String code) {
            this.ignoredCodes.add(code);
            return this;
        }

        public Builder customMCode(int code, boolean pause, double dwellSec, String message, String response) {
            this.customMCodes.put(code, new CustomMCode(pause, dwellSec, message, response));
            return this;
        }

        public Builder grblSetting(String key, double value) {
            this.grblSettings.put(key, value);
            return this;
        }

        public Builder fanucParameter(int number, double value) {
            this.fanucParameters.put(String.valueOf(number), value);
            return this;
        }

        public Builder fanucParameter(int number, int axis, double value) {
            String key = (axis > 0) ? (number + ":" + axis) : String.valueOf(number);
            this.fanucParameters.put(key, value);
            return this;
        }

        public Builder strictUnknownCodes(boolean strictUnknownCodes) {
            this.strictUnknownCodes = strictUnknownCodes;
            return this;
        }

        public Builder enableMacros(boolean enableMacros) {
            this.enableMacros = enableMacros;
            return this;
        }

        public Builder enableSubprograms(boolean enableSubprograms) {
            this.enableSubprograms = enableSubprograms;
            return this;
        }

        public Builder blockDeleteEnabled(boolean blockDeleteEnabled) {
            this.blockDeleteEnabled = blockDeleteEnabled;
            return this;
        }

        public Builder systemVariableProfile(SystemVariableProfile systemVariableProfile) {
            this.systemVariableProfile = systemVariableProfile;
            return this;
        }

        public Builder toolOffsetMemory(ToolOffsetMemory toolOffsetMemory) {
            this.toolOffsetMemory = toolOffsetMemory;
            return this;
        }

        public GCodeTemplate build() {
            return new GCodeTemplate(this);
        }
    }
}
