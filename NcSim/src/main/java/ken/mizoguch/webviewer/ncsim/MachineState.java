package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Mutable CNC/3D-printer controller state supporting deep snapshot cloning and JSON serialization.
 *
 * @author mizoguch-ken
 */
public final class MachineState {

    public enum ControllerStatus {
        IDLE,
        RUN,
        HOLD,
        PAUSE,
        ALARM,
        HOMING,
        END
    }

    public enum SpindleMode {
        OFF,
        CW,
        CCW
    }

    public enum CoolantMode {
        OFF,
        MIST,
        FLOOD
    }

    private ControllerStatus status = ControllerStatus.IDLE;
    private double mx;
    private double my;
    private double mz;
    private double ma;
    private double mb;
    private double mc;
    private double e;

    private String activeWorkCs = "G54";
    private final Map<String, Map<String, Double>> workOffsets = new LinkedHashMap<>();
    private final Map<String, Double> g92Offset = new LinkedHashMap<>();

    private String motionMode = "G0";
    private GCodeTemplate.Units units = GCodeTemplate.Units.MM;
    private GCodeTemplate.Plane plane = GCodeTemplate.Plane.XY;
    private boolean absoluteMode = true;
    private boolean arcIncrementalMode = true;
    private boolean extruderAbsoluteMode = true;
    private boolean diameterMode = false;
    private boolean feedPerRevMode = false;
    private boolean cannedInitialRetract = true;
    private double cannedR = 0.0d;
    private double cannedQ = 0.0d;
    private double cannedP = 0.0d;
    private double cannedZ = 0.0d;

    private double feedMmPerMin = 500.0d;
    private double feedOverridePercent = 100.0d;
    private double rapidOverridePercent = 100.0d;
    private double spindleOverridePercent = 100.0d;
    private double flowOverridePercent = 100.0d;

    private SpindleMode spindleMode = SpindleMode.OFF;
    private double spindleRpm = 0.0d;
    private double laserPower = 0.0d;
    private CoolantMode coolantMode = CoolantMode.OFF;

    private int activeTool = 0;
    private int pendingTool = 0;
    private boolean toolLengthCompActive = false;
    private int toolLengthH = 0;
    private String cutterCompMode = "G40";
    private int cutterCompD = 0;

    private double hotendTempC = 25.0d;
    private double hotendTargetC = 0.0d;
    private double bedTempC = 25.0d;
    private double bedTargetC = 0.0d;
    private int fanSpeed = 0;
    private double totalFilamentMm = 0.0d;

    private int currentLine = 0;
    private int totalLines = 0;
    private double elapsedTimeSec = 0.0d;
    private double rapidDistanceMm = 0.0d;
    private double cutDistanceMm = 0.0d;
    private double extrudeDistanceMm = 0.0d;
    private int alarmCode = 0;
    private String alarmMessage = "";
    private String pauseReason = "";
    private OptionalSwitches optionalSwitches = OptionalSwitches.DEFAULT;

    private final Deque<Map<Integer, Double>> localScopes = new ArrayDeque<>();
    private final Map<Integer, Double> commonVariables = new TreeMap<>();
    private final Map<Integer, Double> systemOverrides = new TreeMap<>();
    private final Map<Integer, GCodeTemplate.ToolSpec> toolTable = new LinkedHashMap<>();
    private final Map<String, Double> grblSettings = new LinkedHashMap<>();

    private GCodeTemplate.SystemVariableProfile systemVariableProfile = GCodeTemplate.SystemVariableProfile.STANDARD;
    private GCodeTemplate.ToolOffsetMemory toolOffsetMemory = GCodeTemplate.ToolOffsetMemory.MEMORY_C;
    private List<String> configuredAxes = List.of("X", "Y", "Z");
    private int currentProgramNumber = 0;
    private String activeProgramId = "";
    private String sourceFormat = "iso";
    private String activeNativeBlock = "";
    private final List<String> callStack = new ArrayList<>();
    private int currentSequenceNumber = 0;
    private int lastMCode = 0;
    private int activeExtWorkP = 0;
    private int partsMachined = 0;
    private int partsRequired = 0;
    private final Map<Integer, Double> lengthWearOffsets = new LinkedHashMap<>();
    private final Map<Integer, Double> radiusGeomOffsets = new LinkedHashMap<>();
    private final Map<Integer, Double> radiusWearOffsets = new LinkedHashMap<>();
    private final Map<Integer, Double> latheXGeomOffsets = new LinkedHashMap<>();
    private final Map<Integer, Double> latheXWearOffsets = new LinkedHashMap<>();
    private final Map<Integer, Integer> latheTipDirections = new LinkedHashMap<>();
    private final Map<Integer, Map<String, Double>> extWorkOffsets = new LinkedHashMap<>();
    private final Map<FanucParameters.ParamKey, Double> parameters = new TreeMap<>();
    private final Set<Integer> bitParamNumbers = new LinkedHashSet<>();
    private final Map<Integer, String> variableNames = new TreeMap<>();
    private final Map<FanucBackupParser.PitchKey, Integer> pitchErrorTable = new TreeMap<>();

    public MachineState(GCodeTemplate template) {
        reset(template);
    }

    private MachineState(MachineState other) {
        status = other.status;
        mx = other.mx;
        my = other.my;
        mz = other.mz;
        ma = other.ma;
        mb = other.mb;
        mc = other.mc;
        e = other.e;
        activeWorkCs = other.activeWorkCs;
        for (Map.Entry<String, Map<String, Double>> entry : other.workOffsets.entrySet()) {
            workOffsets.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }
        g92Offset.putAll(other.g92Offset);
        motionMode = other.motionMode;
        units = other.units;
        plane = other.plane;
        absoluteMode = other.absoluteMode;
        arcIncrementalMode = other.arcIncrementalMode;
        extruderAbsoluteMode = other.extruderAbsoluteMode;
        diameterMode = other.diameterMode;
        feedPerRevMode = other.feedPerRevMode;
        cannedInitialRetract = other.cannedInitialRetract;
        cannedR = other.cannedR;
        cannedQ = other.cannedQ;
        cannedP = other.cannedP;
        cannedZ = other.cannedZ;
        feedMmPerMin = other.feedMmPerMin;
        feedOverridePercent = other.feedOverridePercent;
        rapidOverridePercent = other.rapidOverridePercent;
        spindleOverridePercent = other.spindleOverridePercent;
        flowOverridePercent = other.flowOverridePercent;
        spindleMode = other.spindleMode;
        spindleRpm = other.spindleRpm;
        laserPower = other.laserPower;
        coolantMode = other.coolantMode;
        activeTool = other.activeTool;
        pendingTool = other.pendingTool;
        toolLengthCompActive = other.toolLengthCompActive;
        toolLengthH = other.toolLengthH;
        cutterCompMode = other.cutterCompMode;
        cutterCompD = other.cutterCompD;
        hotendTempC = other.hotendTempC;
        hotendTargetC = other.hotendTargetC;
        bedTempC = other.bedTempC;
        bedTargetC = other.bedTargetC;
        fanSpeed = other.fanSpeed;
        totalFilamentMm = other.totalFilamentMm;
        currentLine = other.currentLine;
        totalLines = other.totalLines;
        elapsedTimeSec = other.elapsedTimeSec;
        rapidDistanceMm = other.rapidDistanceMm;
        cutDistanceMm = other.cutDistanceMm;
        extrudeDistanceMm = other.extrudeDistanceMm;
        alarmCode = other.alarmCode;
        alarmMessage = other.alarmMessage;
        pauseReason = other.pauseReason;
        optionalSwitches = other.optionalSwitches;
        for (Map<Integer, Double> scope : other.localScopes) {
            localScopes.addLast(new TreeMap<>(scope));
        }
        if (localScopes.isEmpty()) {
            localScopes.push(new TreeMap<>());
        }
        commonVariables.putAll(other.commonVariables);
        systemOverrides.putAll(other.systemOverrides);
        toolTable.putAll(other.toolTable);
        grblSettings.putAll(other.grblSettings);
        systemVariableProfile = other.systemVariableProfile;
        toolOffsetMemory = other.toolOffsetMemory;
        configuredAxes = other.configuredAxes;
        currentProgramNumber = other.currentProgramNumber;
        activeProgramId = other.activeProgramId;
        sourceFormat = other.sourceFormat;
        activeNativeBlock = other.activeNativeBlock;
        callStack.addAll(other.callStack);
        currentSequenceNumber = other.currentSequenceNumber;
        lastMCode = other.lastMCode;
        activeExtWorkP = other.activeExtWorkP;
        partsMachined = other.partsMachined;
        partsRequired = other.partsRequired;
        lengthWearOffsets.putAll(other.lengthWearOffsets);
        radiusGeomOffsets.putAll(other.radiusGeomOffsets);
        radiusWearOffsets.putAll(other.radiusWearOffsets);
        latheXGeomOffsets.putAll(other.latheXGeomOffsets);
        latheXWearOffsets.putAll(other.latheXWearOffsets);
        latheTipDirections.putAll(other.latheTipDirections);
        for (Map.Entry<Integer, Map<String, Double>> entry : other.extWorkOffsets.entrySet()) {
            extWorkOffsets.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }
        parameters.putAll(other.parameters);
        bitParamNumbers.addAll(other.bitParamNumbers);
        variableNames.putAll(other.variableNames);
        pitchErrorTable.putAll(other.pitchErrorTable);
    }

    public MachineState copy() {
        return new MachineState(this);
    }

    public void reset(GCodeTemplate template) {
        status = ControllerStatus.IDLE;
        mx = template.homePosition().getOrDefault("X", 0.0d);
        my = template.homePosition().getOrDefault("Y", 0.0d);
        mz = template.homePosition().getOrDefault("Z", 0.0d);
        ma = template.homePosition().getOrDefault("A", 0.0d);
        mb = template.homePosition().getOrDefault("B", 0.0d);
        mc = template.homePosition().getOrDefault("C", 0.0d);
        e = template.homePosition().getOrDefault("E", 0.0d);

        activeWorkCs = "G54";
        workOffsets.clear();
        for (String cs : new String[]{"G54", "G55", "G56", "G57", "G58", "G59"}) {
            Map<String, Double> src = template.workOffsets().get(cs);
            workOffsets.put(cs, (src != null) ? new LinkedHashMap<>(src) : new LinkedHashMap<>());
        }
        g92Offset.clear();

        motionMode = "G0";
        units = template.defaultUnits();
        plane = template.defaultPlane();
        absoluteMode = template.defaultAbsolute();
        arcIncrementalMode = template.defaultArcIncremental();
        extruderAbsoluteMode = template.defaultExtruderAbsolute();
        diameterMode = template.diameterMode();
        feedPerRevMode = false;
        cannedInitialRetract = true;
        cannedR = 0.0d;
        cannedQ = 0.0d;
        cannedP = 0.0d;
        cannedZ = 0.0d;

        feedMmPerMin = template.defaultFeedMmPerMin();
        feedOverridePercent = 100.0d;
        rapidOverridePercent = 100.0d;
        spindleOverridePercent = 100.0d;
        flowOverridePercent = 100.0d;

        spindleMode = SpindleMode.OFF;
        spindleRpm = 0.0d;
        laserPower = 0.0d;
        coolantMode = CoolantMode.OFF;

        activeTool = 0;
        pendingTool = 0;
        toolLengthCompActive = false;
        toolLengthH = 0;
        cutterCompMode = "G40";
        cutterCompD = 0;

        hotendTempC = 25.0d;
        hotendTargetC = 0.0d;
        bedTempC = 25.0d;
        bedTargetC = 0.0d;
        fanSpeed = 0;
        totalFilamentMm = 0.0d;

        currentLine = 0;
        elapsedTimeSec = 0.0d;
        rapidDistanceMm = 0.0d;
        cutDistanceMm = 0.0d;
        extrudeDistanceMm = 0.0d;
        alarmCode = 0;
        alarmMessage = "";
        pauseReason = "";

        localScopes.clear();
        localScopes.push(new TreeMap<>());
        commonVariables.clear();
        systemOverrides.clear();
        toolTable.clear();
        toolTable.putAll(template.toolTable());
        grblSettings.clear();
        grblSettings.putAll(template.grblSettings());
        systemVariableProfile = template.systemVariableProfile();
        toolOffsetMemory = template.toolOffsetMemory();
        configuredAxes = template.axes();
        currentProgramNumber = 0;
        activeProgramId = "";
        sourceFormat = "iso";
        activeNativeBlock = "";
        callStack.clear();
        currentSequenceNumber = 0;
        lastMCode = 0;
        activeExtWorkP = 0;
        partsMachined = 0;
        partsRequired = 0;
        lengthWearOffsets.clear();
        radiusGeomOffsets.clear();
        radiusWearOffsets.clear();
        latheXGeomOffsets.clear();
        latheXWearOffsets.clear();
        latheTipDirections.clear();
        extWorkOffsets.clear();
        parameters.clear();
        parameters.putAll(FanucParameters.buildDefaults(template));
        bitParamNumbers.clear();
        variableNames.clear();
        pitchErrorTable.clear();
        applyModalDefaultsFromParameters(template);
    }

    public void applyModalDefaultsFromParameters(GCodeTemplate template) {
        if (!template.fanucParameters().isEmpty()) {
            units = FanucParameters.initialUnits(systemVariableProfile, parameters, template.defaultUnits());
            plane = FanucParameters.initialPlane(systemVariableProfile, parameters, template.defaultPlane());
            absoluteMode = FanucParameters.initialAbsolute(systemVariableProfile, parameters, template.defaultAbsolute());
            motionMode = FanucParameters.initialMotion(systemVariableProfile, parameters, "G0");
            diameterMode = FanucParameters.initialDiameterMode(systemVariableProfile, parameters, template.diameterMode());
        }
    }

    public Map<FanucParameters.ParamKey, Double> parameters() {
        return parameters;
    }

    public Set<Integer> bitParamNumbers() {
        return bitParamNumbers;
    }

    public void markBitParameter(int number) {
        bitParamNumbers.add(number);
    }

    public double getParameter(int number) {
        return getParameter(number, 0);
    }

    public double getParameter(int number, int axis) {
        return parameters.getOrDefault(new FanucParameters.ParamKey(number, Math.max(0, axis)), 0.0d);
    }

    public void setParameter(int number, int axis, double value) {
        if (!Double.isFinite(value)) {
            return;
        }
        int ax = Math.max(0, axis);
        parameters.put(new FanucParameters.ParamKey(number, ax), value);
        FanucParameters.Series s = FanucParameters.Series.fromProfile(systemVariableProfile);
        if ((ax == 0) && ((s == FanucParameters.Series.SERIES_0I_TF) || (s == FanucParameters.Series.SERIES_31I_TB))
                && (number == 1006)) {
            diameterMode = FanucParameters.getBit(value, 3);
        }
    }

    public boolean getParameterBit(int number, int bit) {
        return FanucParameters.getBit(getParameter(number, 0), bit);
    }

    public void setParameterBit(int number, int bit, boolean enabled) {
        double next = FanucParameters.setBit(getParameter(number, 0), bit, enabled);
        setParameter(number, 0, next);
    }

    public boolean isCalculatorDpi() {
        return FanucParameters.isCalculatorDpi(systemVariableProfile, parameters);
    }

    public double activeToolLengthOffset() {
        if (!toolLengthCompActive) {
            return 0.0d;
        }
        GCodeTemplate.ToolSpec spec = toolTable.get(toolLengthH);
        double geom = (spec != null) ? spec.lengthOffset() : 0.0d;
        double wear = (toolOffsetMemory != GCodeTemplate.ToolOffsetMemory.MEMORY_A)
                ? lengthWearOffsets.getOrDefault(toolLengthH, 0.0d)
                : 0.0d;
        return geom + wear;
    }

    public double workOffset(String axis) {
        Map<String, Double> csMap = (activeExtWorkP > 0)
                ? extWorkOffsets.get(activeExtWorkP)
                : workOffsets.get(activeWorkCs);
        double wcs = (csMap != null) ? csMap.getOrDefault(axis, 0.0d) : 0.0d;
        double g92 = g92Offset.getOrDefault(axis, 0.0d);
        double toolZ = "Z".equals(axis) ? activeToolLengthOffset() : 0.0d;
        return wcs + g92 + toolZ;
    }

    public double wx() {
        return mx - workOffset("X");
    }

    public double wy() {
        return my - workOffset("Y");
    }

    public double wz() {
        return mz - workOffset("Z");
    }

    public double wa() {
        return ma - workOffset("A");
    }

    public double wb() {
        return mb - workOffset("B");
    }

    public double wc() {
        return mc - workOffset("C");
    }

    public double displayWx() {
        return diameterMode ? (wx() * 2.0d) : wx();
    }

    public void setMachinePosition(double mx, double my, double mz, double ma, double e) {
        this.mx = mx;
        this.my = my;
        this.mz = mz;
        this.ma = ma;
        this.e = e;
    }

    public void setWorkOffset(String cs, String axis, double value) {
        workOffsets.computeIfAbsent(cs, k -> new LinkedHashMap<>()).put(axis, value);
    }

    public Map<String, Double> getWorkOffsetMap(String cs) {
        return workOffsets.computeIfAbsent(cs, k -> new LinkedHashMap<>());
    }

    public double getG92Offset(String axis) {
        return g92Offset.getOrDefault(axis, 0.0d);
    }

    public void setG92Offset(String axis, double value) {
        g92Offset.put(axis, value);
    }

    public void clearG92Offsets() {
        g92Offset.clear();
    }

    public Map<String, Double> g92Offsets() {
        return g92Offset;
    }

    public ControllerStatus status() {
        return status;
    }

    public void setStatus(ControllerStatus status) {
        this.status = status;
        if (status != ControllerStatus.PAUSE) {
            this.pauseReason = "";
        }
    }

    public String pauseReason() {
        return pauseReason;
    }

    public void setPauseReason(String reason) {
        this.pauseReason = (reason != null) ? reason : "";
    }

    public OptionalSwitches optionalSwitches() {
        return optionalSwitches;
    }

    public void setOptionalSwitches(OptionalSwitches switches) {
        this.optionalSwitches = (switches != null) ? switches : OptionalSwitches.DEFAULT;
    }

    public double mx() {
        return mx;
    }

    public void setMx(double mx) {
        this.mx = mx;
    }

    public double my() {
        return my;
    }

    public void setMy(double my) {
        this.my = my;
    }

    public double mz() {
        return mz;
    }

    public void setMz(double mz) {
        this.mz = mz;
    }

    public double ma() {
        return ma;
    }

    public void setMa(double ma) {
        this.ma = ma;
    }

    public double mb() {
        return mb;
    }

    public void setMb(double mb) {
        this.mb = mb;
    }

    public double mc() {
        return mc;
    }

    public void setMc(double mc) {
        this.mc = mc;
    }

    public double e() {
        return e;
    }

    public void setE(double e) {
        this.e = e;
    }

    public String activeWorkCs() {
        return activeWorkCs;
    }

    public void setActiveWorkCs(String activeWorkCs) {
        this.activeWorkCs = activeWorkCs;
    }

    public String motionMode() {
        return motionMode;
    }

    public void setMotionMode(String motionMode) {
        this.motionMode = motionMode;
    }

    public GCodeTemplate.Units units() {
        return units;
    }

    public void setUnits(GCodeTemplate.Units units) {
        this.units = units;
    }

    public GCodeTemplate.Plane plane() {
        return plane;
    }

    public void setPlane(GCodeTemplate.Plane plane) {
        this.plane = plane;
    }

    public boolean absoluteMode() {
        return absoluteMode;
    }

    public void setAbsoluteMode(boolean absoluteMode) {
        this.absoluteMode = absoluteMode;
    }

    public boolean arcIncrementalMode() {
        return arcIncrementalMode;
    }

    public void setArcIncrementalMode(boolean arcIncrementalMode) {
        this.arcIncrementalMode = arcIncrementalMode;
    }

    public boolean extruderAbsoluteMode() {
        return extruderAbsoluteMode;
    }

    public void setExtruderAbsoluteMode(boolean extruderAbsoluteMode) {
        this.extruderAbsoluteMode = extruderAbsoluteMode;
    }

    public boolean diameterMode() {
        return diameterMode;
    }

    public void setDiameterMode(boolean diameterMode) {
        this.diameterMode = diameterMode;
    }

    public boolean feedPerRevMode() {
        return feedPerRevMode;
    }

    public void setFeedPerRevMode(boolean feedPerRevMode) {
        this.feedPerRevMode = feedPerRevMode;
    }

    public boolean cannedInitialRetract() {
        return cannedInitialRetract;
    }

    public void setCannedInitialRetract(boolean cannedInitialRetract) {
        this.cannedInitialRetract = cannedInitialRetract;
    }

    public double cannedR() {
        return cannedR;
    }

    public void setCannedR(double cannedR) {
        this.cannedR = cannedR;
    }

    public double cannedQ() {
        return cannedQ;
    }

    public void setCannedQ(double cannedQ) {
        this.cannedQ = cannedQ;
    }

    public double cannedP() {
        return cannedP;
    }

    public void setCannedP(double cannedP) {
        this.cannedP = cannedP;
    }

    public double cannedZ() {
        return cannedZ;
    }

    public void setCannedZ(double cannedZ) {
        this.cannedZ = cannedZ;
    }

    public double feedMmPerMin() {
        return feedMmPerMin;
    }

    public void setFeedMmPerMin(double feedMmPerMin) {
        this.feedMmPerMin = feedMmPerMin;
    }

    public double feedOverridePercent() {
        return feedOverridePercent;
    }

    public void setFeedOverridePercent(double feedOverridePercent) {
        this.feedOverridePercent = feedOverridePercent;
    }

    public double rapidOverridePercent() {
        return rapidOverridePercent;
    }

    public void setRapidOverridePercent(double rapidOverridePercent) {
        this.rapidOverridePercent = rapidOverridePercent;
    }

    public double spindleOverridePercent() {
        return spindleOverridePercent;
    }

    public void setSpindleOverridePercent(double spindleOverridePercent) {
        this.spindleOverridePercent = spindleOverridePercent;
    }

    public double flowOverridePercent() {
        return flowOverridePercent;
    }

    public void setFlowOverridePercent(double flowOverridePercent) {
        this.flowOverridePercent = flowOverridePercent;
    }

    public SpindleMode spindleMode() {
        return spindleMode;
    }

    public void setSpindleMode(SpindleMode spindleMode) {
        this.spindleMode = spindleMode;
    }

    public double spindleRpm() {
        return spindleRpm;
    }

    public void setSpindleRpm(double spindleRpm) {
        this.spindleRpm = spindleRpm;
    }

    public double laserPower() {
        return laserPower;
    }

    public void setLaserPower(double laserPower) {
        this.laserPower = laserPower;
    }

    public CoolantMode coolantMode() {
        return coolantMode;
    }

    public void setCoolantMode(CoolantMode coolantMode) {
        this.coolantMode = coolantMode;
    }

    public int activeTool() {
        return activeTool;
    }

    public void setActiveTool(int activeTool) {
        this.activeTool = activeTool;
    }

    public int pendingTool() {
        return pendingTool;
    }

    public void setPendingTool(int pendingTool) {
        this.pendingTool = pendingTool;
    }

    public boolean toolLengthCompActive() {
        return toolLengthCompActive;
    }

    public void setToolLengthCompActive(boolean toolLengthCompActive) {
        this.toolLengthCompActive = toolLengthCompActive;
    }

    public int toolLengthH() {
        return toolLengthH;
    }

    public void setToolLengthH(int toolLengthH) {
        this.toolLengthH = toolLengthH;
    }

    public String cutterCompMode() {
        return cutterCompMode;
    }

    public void setCutterCompMode(String cutterCompMode) {
        this.cutterCompMode = cutterCompMode;
    }

    public int cutterCompD() {
        return cutterCompD;
    }

    public void setCutterCompD(int cutterCompD) {
        this.cutterCompD = cutterCompD;
    }

    public double hotendTempC() {
        return hotendTempC;
    }

    public void setHotendTempC(double hotendTempC) {
        this.hotendTempC = hotendTempC;
    }

    public double hotendTargetC() {
        return hotendTargetC;
    }

    public void setHotendTargetC(double hotendTargetC) {
        this.hotendTargetC = hotendTargetC;
    }

    public double bedTempC() {
        return bedTempC;
    }

    public void setBedTempC(double bedTempC) {
        this.bedTempC = bedTempC;
    }

    public double bedTargetC() {
        return bedTargetC;
    }

    public void setBedTargetC(double bedTargetC) {
        this.bedTargetC = bedTargetC;
    }

    public int fanSpeed() {
        return fanSpeed;
    }

    public void setFanSpeed(int fanSpeed) {
        this.fanSpeed = fanSpeed;
    }

    public double totalFilamentMm() {
        return totalFilamentMm;
    }

    public void addFilamentMm(double delta) {
        totalFilamentMm += delta;
    }

    public int currentLine() {
        return currentLine;
    }

    public void setCurrentLine(int currentLine) {
        this.currentLine = currentLine;
    }

    public int totalLines() {
        return totalLines;
    }

    public void setTotalLines(int totalLines) {
        this.totalLines = totalLines;
    }

    public double elapsedTimeSec() {
        return elapsedTimeSec;
    }

    public void setElapsedTimeSec(double elapsedTimeSec) {
        this.elapsedTimeSec = elapsedTimeSec;
    }

    public void addElapsedTimeSec(double dt) {
        elapsedTimeSec += dt;
    }

    public double rapidDistanceMm() {
        return rapidDistanceMm;
    }

    public void addRapidDistanceMm(double d) {
        rapidDistanceMm += d;
    }

    public double cutDistanceMm() {
        return cutDistanceMm;
    }

    public void addCutDistanceMm(double d) {
        cutDistanceMm += d;
    }

    public double extrudeDistanceMm() {
        return extrudeDistanceMm;
    }

    public void addExtrudeDistanceMm(double d) {
        extrudeDistanceMm += d;
    }

    public int alarmCode() {
        return alarmCode;
    }

    public String alarmMessage() {
        return alarmMessage;
    }

    public void setAlarm(int code, String message) {
        status = ControllerStatus.ALARM;
        alarmCode = code;
        alarmMessage = (message != null) ? message : "";
    }

    public void clearAlarm() {
        alarmCode = 0;
        alarmMessage = "";
        pauseReason = "";
        if (status == ControllerStatus.ALARM) {
            status = ControllerStatus.IDLE;
        }
    }

    public Map<Integer, Double> variables() {
        Map<Integer, Double> merged = new TreeMap<>();
        merged.putAll(currentLocalVariables());
        merged.putAll(commonVariables);
        return merged;
    }

    public int localScopeDepth() {
        return Math.max(0, localScopes.size() - 1);
    }

    public void pushLocalScope(Map<Integer, Double> args) {
        Map<Integer, Double> scope = new TreeMap<>();
        if (args != null) {
            for (Map.Entry<Integer, Double> entry : args.entrySet()) {
                int id = entry.getKey();
                if ((id >= 1) && (id <= 33) && Double.isFinite(entry.getValue())) {
                    scope.put(id, entry.getValue());
                }
            }
        }
        localScopes.push(scope);
    }

    public void popLocalScope() {
        if (localScopes.size() > 1) {
            localScopes.pop();
        }
    }

    public Map<Integer, Double> currentLocalVariables() {
        if (localScopes.isEmpty()) {
            localScopes.push(new TreeMap<>());
        }
        return localScopes.peek();
    }

    public Map<Integer, Double> topLevelLocalVariables() {
        if (localScopes.isEmpty()) {
            localScopes.push(new TreeMap<>());
        }
        return localScopes.peekLast();
    }

    public List<Map<Integer, Double>> allLocalScopes() {
        List<Map<Integer, Double>> list = new ArrayList<>(localScopes.size());
        for (Map<Integer, Double> scope : localScopes) {
            list.add(new TreeMap<>(scope));
        }
        return list;
    }

    public Map<Integer, Double> commonVariables() {
        return commonVariables;
    }

    public Map<Integer, Double> systemOverrides() {
        return systemOverrides;
    }

    public GCodeTemplate.SystemVariableProfile systemVariableProfile() {
        return systemVariableProfile;
    }

    public GCodeTemplate.ToolOffsetMemory toolOffsetMemory() {
        return toolOffsetMemory;
    }

    public List<String> configuredAxes() {
        return configuredAxes;
    }

    public int currentProgramNumber() {
        return currentProgramNumber;
    }

    public void setCurrentProgramNumber(int currentProgramNumber) {
        this.currentProgramNumber = currentProgramNumber;
    }

    public String activeProgramId() {
        return activeProgramId;
    }

    public void setActiveProgramId(String activeProgramId) {
        this.activeProgramId = (activeProgramId != null) ? activeProgramId : "";
    }

    public String sourceFormat() {
        return sourceFormat;
    }

    public void setSourceFormat(String sourceFormat) {
        this.sourceFormat = ((sourceFormat != null) && !sourceFormat.isBlank()) ? sourceFormat : "iso";
    }

    public String activeNativeBlock() {
        return activeNativeBlock;
    }

    public void setActiveNativeBlock(String activeNativeBlock) {
        this.activeNativeBlock = (activeNativeBlock != null) ? activeNativeBlock : "";
    }

    public List<String> callStack() {
        return Collections.unmodifiableList(callStack);
    }

    public void setCallStack(List<String> frames) {
        callStack.clear();
        if (frames != null) {
            callStack.addAll(frames);
        }
    }

    public void pushCallFrame(String frame) {
        if ((frame != null) && !frame.isEmpty()) {
            callStack.add(frame);
        }
    }

    public void popCallFrame() {
        if (!callStack.isEmpty()) {
            callStack.remove(callStack.size() - 1);
        }
    }

    public int currentSequenceNumber() {
        return currentSequenceNumber;
    }

    public void setCurrentSequenceNumber(int currentSequenceNumber) {
        this.currentSequenceNumber = currentSequenceNumber;
    }

    public int lastMCode() {
        return lastMCode;
    }

    public void setLastMCode(int lastMCode) {
        this.lastMCode = lastMCode;
    }

    public int activeExtWorkP() {
        return activeExtWorkP;
    }

    public void setActiveExtWorkP(int activeExtWorkP) {
        this.activeExtWorkP = activeExtWorkP;
    }

    public int partsMachined() {
        return partsMachined;
    }

    public void setPartsMachined(int partsMachined) {
        this.partsMachined = partsMachined;
    }

    public void incrementPartsMachined() {
        this.partsMachined++;
    }

    public int partsRequired() {
        return partsRequired;
    }

    public void setPartsRequired(int partsRequired) {
        this.partsRequired = partsRequired;
    }

    public Map<Integer, Double> lengthWearOffsets() {
        return lengthWearOffsets;
    }

    public Map<Integer, Double> radiusGeomOffsets() {
        return radiusGeomOffsets;
    }

    public Map<Integer, Double> radiusWearOffsets() {
        return radiusWearOffsets;
    }

    public Map<Integer, String> variableNames() {
        return variableNames;
    }

    public Map<FanucBackupParser.PitchKey, Integer> pitchErrorTable() {
        return pitchErrorTable;
    }

    public Map<Integer, Double> latheXGeomOffsets() {
        return latheXGeomOffsets;
    }

    public Map<Integer, Double> latheXWearOffsets() {
        return latheXWearOffsets;
    }

    public Map<Integer, Integer> latheTipDirections() {
        return latheTipDirections;
    }

    public Map<Integer, Map<String, Double>> extWorkOffsets() {
        return extWorkOffsets;
    }

    public double getExtWorkOffset(int p, String axis) {
        Map<String, Double> map = extWorkOffsets.get(p);
        return (map != null) ? map.getOrDefault(axis, 0.0d) : 0.0d;
    }

    public void setExtWorkOffset(int p, String axis, double value) {
        extWorkOffsets.computeIfAbsent(p, k -> new LinkedHashMap<>()).put(axis, value);
    }

    public double workPosByAxis(String axis) {
        return switch (axis) {
            case "X" -> wx();
            case "Y" -> wy();
            case "Z" -> wz();
            case "A" -> wa();
            case "B" -> wb();
            case "C" -> wc();
            case "E" -> e;
            default -> 0.0d;
        };
    }

    public double machinePosByAxis(String axis) {
        return switch (axis) {
            case "X" -> mx;
            case "Y" -> my;
            case "Z" -> mz;
            case "A" -> ma;
            case "B" -> mb;
            case "C" -> mc;
            case "E" -> e;
            default -> 0.0d;
        };
    }

    public String axisNameByIndex(int idx) {
        return FanucVariableMap.axisAt(configuredAxes, idx);
    }

    public Double readVariableOrNull(int id) {
        if (id == 0) {
            return null;
        }
        if ((id >= 1) && (id <= 33)) {
            return currentLocalVariables().get(id);
        }
        if (FanucVariableMap.isCommonVariable(systemVariableProfile, id)) {
            return commonVariables.get(id);
        }
        return FanucVariableMap.readSystem(this, id);
    }

    public boolean isVariableVacant(int id) {
        return readVariableOrNull(id) == null;
    }

    public void clearVariable(int id) {
        if (id == 0) {
            return;
        }
        if ((id >= 1) && (id <= 33)) {
            currentLocalVariables().remove(id);
            return;
        }
        if (FanucVariableMap.isCommonVariable(systemVariableProfile, id)) {
            commonVariables.remove(id);
            return;
        }
        if (id >= 1000) {
            systemOverrides.remove(id);
        }
    }

    public void writeVariableNullable(int id, Double value) {
        if (value == null) {
            clearVariable(id);
        } else {
            writeVariable(id, value);
        }
    }

    public double readVariable(int id) {
        Double val = readVariableOrNull(id);
        return (val != null) ? val : 0.0d;
    }

    public void writeVariable(int id, double value) {
        if (id == 0) {
            return;
        }
        if (!Double.isFinite(value)) {
            clearVariable(id);
            return;
        }
        if ((id >= 1) && (id <= 33)) {
            currentLocalVariables().put(id, value);
            return;
        }
        if (FanucVariableMap.isCommonVariable(systemVariableProfile, id)) {
            commonVariables.put(id, value);
            return;
        }
        if (FanucVariableMap.writeSystem(this, id, value)) {
            return;
        }
        if (id >= 1000) {
            systemOverrides.put(id, value);
        }
    }

    public Map<Integer, Double> getSystemVariables() {
        return FanucVariableMap.collectSystemVariables(this);
    }

    public String variableName(int id) {
        return FanucVariableMap.variableName(systemVariableProfile, toolOffsetMemory, configuredAxes, id);
    }

    public static String systemVariableName(int id) {
        return FanucVariableMap.variableName(
                GCodeTemplate.SystemVariableProfile.STANDARD,
                GCodeTemplate.ToolOffsetMemory.MEMORY_C,
                List.of("X", "Y", "Z", "A"), id);
    }

    static double parseCodeNumber(String code, double fallback) {
        if ((code == null) || (code.length() < 2)) {
            return fallback;
        }
        try {
            return Double.parseDouble(code.substring(1));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public JsonObject toVariableStateJson() {
        JsonObject vars = new JsonObject();
        vars.addProperty("profile", systemVariableProfile.name());
        vars.addProperty("toolOffsetMemory", toolOffsetMemory.name());
        vars.add("profileInfo", FanucVariableMap.describeProfile(systemVariableProfile, toolOffsetMemory));
        vars.addProperty("localScopeDepth", localScopeDepth());

        JsonObject localObj = new JsonObject();
        for (Map.Entry<Integer, Double> e : currentLocalVariables().entrySet()) {
            localObj.addProperty(String.valueOf(e.getKey()), e.getValue());
        }
        vars.add("local", localObj);

        JsonArray scopesArr = new JsonArray();
        for (Map<Integer, Double> scope : allLocalScopes()) {
            JsonObject sObj = new JsonObject();
            for (Map.Entry<Integer, Double> e : scope.entrySet()) {
                sObj.addProperty(String.valueOf(e.getKey()), e.getValue());
            }
            scopesArr.add(sObj);
        }
        vars.add("localScopes", scopesArr);

        JsonObject commonObj = new JsonObject();
        for (Map.Entry<Integer, Double> e : commonVariables.entrySet()) {
            commonObj.addProperty(String.valueOf(e.getKey()), e.getValue());
        }
        vars.add("common", commonObj);
        if (!variableNames.isEmpty()) {
            JsonObject namesObj = new JsonObject();
            for (Map.Entry<Integer, String> e : variableNames.entrySet()) {
                namesObj.addProperty(String.valueOf(e.getKey()), e.getValue());
            }
            vars.add("names", namesObj);
        }

        JsonObject sysObj = new JsonObject();
        JsonObject sysMeta = new JsonObject();
        for (Map.Entry<Integer, Double> e : getSystemVariables().entrySet()) {
            String key = String.valueOf(e.getKey());
            sysObj.addProperty(key, e.getValue());
            sysMeta.addProperty(key, variableName(e.getKey()));
        }
        vars.add("system", sysObj);
        vars.add("systemMeta", sysMeta);
        return vars;
    }

    public Map<Integer, GCodeTemplate.ToolSpec> toolTable() {
        return toolTable;
    }

    public Map<String, Double> grblSettings() {
        return grblSettings;
    }

    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("status", status.name());
        obj.addProperty("currentLine", currentLine);
        obj.addProperty("totalLines", totalLines);
        obj.addProperty("currentProgramNumber", currentProgramNumber);
        if (!activeProgramId.isEmpty()) {
            obj.addProperty("activeProgramId", activeProgramId);
        }
        obj.addProperty("sourceFormat", sourceFormat);
        if (!activeNativeBlock.isEmpty()) {
            obj.addProperty("activeNativeBlock", activeNativeBlock);
        }
        JsonArray cs = new JsonArray();
        for (String frame : callStack) {
            cs.add(frame);
        }
        obj.add("callStack", cs);
        obj.addProperty("elapsedTimeSec", elapsedTimeSec);

        JsonObject wpos = new JsonObject();
        wpos.addProperty("x", wx());
        wpos.addProperty("y", wy());
        wpos.addProperty("z", wz());
        wpos.addProperty("a", wa());
        wpos.addProperty("e", e);
        if (diameterMode) {
            wpos.addProperty("xDiameter", displayWx());
        }
        obj.add("workPosition", wpos);

        JsonObject mpos = new JsonObject();
        mpos.addProperty("x", mx);
        mpos.addProperty("y", my);
        mpos.addProperty("z", mz);
        mpos.addProperty("a", ma);
        mpos.addProperty("e", e);
        obj.add("machinePosition", mpos);

        JsonObject modal = new JsonObject();
        modal.addProperty("motion", motionMode);
        modal.addProperty("workCs", activeWorkCs);
        modal.addProperty("units", units.name());
        modal.addProperty("plane", plane.name());
        modal.addProperty("absolute", absoluteMode);
        modal.addProperty("arcIncremental", arcIncrementalMode);
        modal.addProperty("extruderAbsolute", extruderAbsoluteMode);
        modal.addProperty("diameterMode", diameterMode);
        modal.addProperty("feedPerRev", feedPerRevMode);
        modal.addProperty("feed", feedMmPerMin);
        modal.addProperty("spindleMode", spindleMode.name());
        modal.addProperty("spindleRpm", spindleRpm);
        modal.addProperty("laserPower", laserPower);
        modal.addProperty("coolant", coolantMode.name());
        modal.addProperty("tool", activeTool);
        modal.addProperty("toolLengthComp", toolLengthCompActive);
        modal.addProperty("toolLengthH", toolLengthH);
        modal.addProperty("cutterComp", cutterCompMode);
        modal.addProperty("cutterCompD", cutterCompD);
        obj.add("modal", modal);

        JsonObject overrides = new JsonObject();
        overrides.addProperty("feed", feedOverridePercent);
        overrides.addProperty("rapid", rapidOverridePercent);
        overrides.addProperty("spindle", spindleOverridePercent);
        overrides.addProperty("flow", flowOverridePercent);
        obj.add("overrides", overrides);

        JsonObject thermal = new JsonObject();
        thermal.addProperty("hotend", hotendTempC);
        thermal.addProperty("hotendTarget", hotendTargetC);
        thermal.addProperty("bed", bedTempC);
        thermal.addProperty("bedTarget", bedTargetC);
        thermal.addProperty("fan", fanSpeed);
        thermal.addProperty("totalFilamentMm", totalFilamentMm);
        obj.add("thermal", thermal);

        JsonObject dist = new JsonObject();
        dist.addProperty("rapidMm", rapidDistanceMm);
        dist.addProperty("cutMm", cutDistanceMm);
        dist.addProperty("extrudeMm", extrudeDistanceMm);
        obj.add("distances", dist);
        obj.add("variables", toVariableStateJson());
        obj.add("optionalSwitches", optionalSwitches.toJsonObject());
        if ((status == ControllerStatus.PAUSE) && !pauseReason.isEmpty()) {
            obj.addProperty("pauseReason", pauseReason);
        }

        if (status == ControllerStatus.ALARM) {
            obj.addProperty("alarmCode", alarmCode);
            obj.addProperty("alarmMessage", alarmMessage);
        }
        return obj;
    }
}
