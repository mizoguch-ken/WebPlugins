package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Core G-code analysis, simulation, and virtual controller engine.
 *
 * <p>Supports full dry-run toolpath analysis and timeline seeking (Mode A), interactive command
 * handling and real-time playback (Mode B), and live state snapshots for the JavaFX viewer (Mode C).
 *
 * @author mizoguch-ken
 */
public final class GCodeEngine {

    public interface EngineListener {
        default void onStateChanged(MachineState state) {}
        default void onSegmentExecuted(ToolpathSegment segment) {}
        default void onResponse(String response) {}
        default void onComplete(JsonObject summary) {}
        default void onAlarm(int code, String message) {}
    }

    public static final int MAX_PROGRAM_BYTES = 16 * 1024 * 1024;
    public static final int MAX_LINES = 500_000;
    public static final int MAX_SEGMENTS = 1_000_000;
    public static final int MAX_MACRO_STEPS = 200_000;
    public static final int MAX_SUBPROGRAM_DEPTH = 16;
    public static final int MAX_RESPONSE_QUEUE = 4096;
    public static final int MAX_STEP_RECORDS = 50_000;
    public static final int MAX_SCENE_MODELS = 32;
    private static final int CHECKPOINT_INTERVAL = 256;
    private static final long PLAYBACK_TICK_MS = 33L;
    private static final double MM_PER_INCH = 25.4d;
    private static final Pattern RAW_R_TOKEN = Pattern.compile("\\bR\\s*([01]{8})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_R_NUMBER = Pattern.compile("\\bR\\s*([+-]?[0-9.]+)", Pattern.CASE_INSENSITIVE);

    public record ProgramInfo(String id, int oNumber, String description, String source,
            int startLine, int lineCount, boolean selected) {

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("oNumber", oNumber);
            obj.addProperty("description", description);
            obj.addProperty("source", source);
            obj.addProperty("startLine", startLine);
            obj.addProperty("lineCount", lineCount);
            obj.addProperty("selected", selected);
            return obj;
        }
    }

    private record StoredProgram(String id, int oNumber, String description,
            String rawText, List<String> lines, Map<Integer, Integer> nIndex) {
    }

    private record SubFrame(List<String> returnLines, Map<Integer, Integer> returnNIndex,
            int returnPc, int returnProgNum, String returnProgId, boolean returnInMemory,
            int callerLineNumber, int remainingRepeats,
            List<String> subLines, Map<Integer, Integer> subNIndex,
            int startPc, int subProgNum, String subProgId, boolean subInMemory,
            boolean macroCall, Map<Integer, Double> macroArgs) {
    }

    private record ResolvedProgramLines(List<String> lines, Map<Integer, Integer> nIndex, boolean inMemory) {
    }

    private record WhileFrame(int doLevel, int headerPc, String condition) {
    }

    private record StopPoint(double timeSec, int lineNumber, String code, boolean optional) {
    }

    private record Checkpoint(double timeSec, int segmentIndex, MachineState state) {
    }

    private static final class ExecutionCursor {
        final MachineState state;
        final List<ToolpathSegment> segments = new ArrayList<>();
        final List<GCodeDiagnostic> diagnostics = new ArrayList<>();
        final Deque<SubFrame> callStack = new ArrayDeque<>();
        final Deque<WhileFrame> whileStack = new ArrayDeque<>();
        final List<Checkpoint> checkpoints = new ArrayList<>();
        List<String> activeLines = List.of();
        Map<Integer, Integer> activeNIndex = Map.of();
        int pc = 0;
        int macroSteps = 0;
        int stepCount = 0;
        StepRecord lastStepRecord = null;
        boolean ended = false;
        boolean paramEntryMode = false;
        boolean inMemoryProgram = false;
        final List<StopPoint> stopPoints = new ArrayList<>();
        boolean stopRequested = false;
        String stopReason = "";
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        double cutMinX = Double.POSITIVE_INFINITY;
        double cutMinY = Double.POSITIVE_INFINITY;
        double cutMinZ = Double.POSITIVE_INFINITY;
        double cutMaxX = Double.NEGATIVE_INFINITY;
        double cutMaxY = Double.NEGATIVE_INFINITY;
        double cutMaxZ = Double.NEGATIVE_INFINITY;
        final Set<Integer> toolsUsed = new LinkedHashSet<>();

        ExecutionCursor(MachineState state) {
            this.state = state;
        }

        void recordPoint(double x, double y, double z, boolean cutting) {
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
            if (cutting) {
                if (x < cutMinX) cutMinX = x;
                if (y < cutMinY) cutMinY = y;
                if (z < cutMinZ) cutMinZ = z;
                if (x > cutMaxX) cutMaxX = x;
                if (y > cutMaxY) cutMaxY = y;
                if (z > cutMaxZ) cutMaxZ = z;
            }
        }
    }

    private final Object lock_ = new Object();
    private final TemplateRegistry registry_;
    private final EngineListener listener_;
    private final Deque<String> responseQueue_ = new ArrayDeque<>();

    private volatile GCodeTemplate template_;
    private List<String> sourceLines_ = List.of();
    private List<String> nativeLines_ = List.of();
    private NcProgramConverter.NcFormat nativeFormat_ = NcProgramConverter.NcFormat.ISO;
    private int[] execToNativeLine_ = null;
    private Map<String, Double> nativeVariables_ = Map.of();
    private Map<Integer, String> nativeVarNames_ = Map.of();
    private CoordinateSystemConfig coordSystem_ = CoordinateSystemConfig.DEFAULT;
    private RetainedState retainedState_;
    private long retainedRevision_ = 0L;
    private long analyzedRetainedRevision_ = -1L;
    private OptionalSwitches optionalSwitches_ = OptionalSwitches.DEFAULT;
    private List<StopPoint> analyzedStopPoints_ = List.of();
    private int nextStopPointIndex_ = 0;
    private long programRevision_ = 0L;
    private Map<Integer, Integer> programIndex_ = Map.of();
    private Map<Integer, String> programDescriptions_ = Map.of();
    private Map<Integer, Integer> nNumberIndex_ = Map.of();
    private final Map<String, StoredProgram> programMemory_ = new LinkedHashMap<>();
    private final Map<Integer, StoredProgram> programMemoryByO_ = new LinkedHashMap<>();
    private String selectedProgramId_ = null;
    private int entryLineIndex_ = 0;
    public record BackupImportSummary(FanucBackupParser.BackupKind kind, int importedCount, int detailCount) {
        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("kind", kind.name());
            obj.addProperty("importedCount", importedCount);
            obj.addProperty("detailCount", detailCount);
            return obj;
        }
    }

    private final Map<FanucParameters.ParamKey, Double> parameterOverrides_ = new TreeMap<>();
    private final Set<Integer> parameterBitNumbers_ = new LinkedHashSet<>();
    private final Map<Integer, Double> macroVariableOverrides_ = new TreeMap<>();
    private final Set<Integer> macroVacantOverrides_ = new LinkedHashSet<>();
    private final Map<Integer, String> macroVariableNames_ = new TreeMap<>();
    private final Map<FanucBackupParser.PitchKey, Integer> pitchErrorOverrides_ = new TreeMap<>();
    private final Map<Integer, FanucBackupParser.ToolOffsetEntry> toolOffsetOverrides_ = new TreeMap<>();
    private long parameterRevision_ = 0L;

    private List<ToolpathSegment> analyzedSegments_ = List.of();
    private List<GCodeDiagnostic> analyzedDiagnostics_ = List.of();
    private List<Checkpoint> analyzedCheckpoints_ = List.of();
    private List<StepRecord> analyzedSteps_ = List.of();
    private MachineState analyzedEndState_ = null;
    private JsonObject analyzedSummary_ = new JsonObject();
    private double totalAnalyzedDurationSec_ = 0.0d;

    private WorkpieceModel workpiece_ = null;
    private JsonObject lastStockConfig_ = null;
    private NcProgramConverter.StockBounds importedStockBounds_ = null;
    private double lastCutTimeSec_ = 0.0d;
    private final List<Mesh3D> sceneModels_ = new ArrayList<>();

    private ExecutionCursor liveCursor_;
    private int activeSegmentHint_ = -1;
    private volatile boolean playing_ = false;
    private volatile double speedMultiplier_ = 1.0d;
    private long lastTickNanos_ = 0L;
    private final ScheduledExecutorService scheduler_;
    private ScheduledFuture<?> playbackFuture_;
    private boolean closed_ = false;

    public GCodeEngine(TemplateRegistry registry, EngineListener listener) {
        registry_ = (registry != null) ? registry : new TemplateRegistry();
        listener_ = (listener != null) ? listener : new EngineListener() {};
        template_ = registry_.get(TemplateRegistry.DEFAULT_TEMPLATE_ID);
        retainedState_ = RetainedState.fromTemplate(template_);
        liveCursor_ = new ExecutionCursor(new MachineState(template_));
        analyzedSummary_ = buildSummary(liveCursor_, 0);
        scheduler_ = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ncsim-playback");
            t.setDaemon(true);
            return t;
        });
    }

    public GCodeTemplate currentTemplate() {
        return template_;
    }

    public List<GCodeTemplate> listTemplates() {
        return registry_.listAll();
    }

    public long programRevision() {
        synchronized (lock_) {
            return programRevision_;
        }
    }

    public String getProgramText() {
        synchronized (lock_) {
            return String.join("\n", nativeLines_);
        }
    }

    public CoordinateSystemConfig getCoordinateSystem() {
        synchronized (lock_) {
            return coordSystem_;
        }
    }

    public void setCoordinateSystem(CoordinateSystemConfig config) {
        if (config == null) {
            return;
        }
        MachineState snapshot;
        synchronized (lock_) {
            coordSystem_ = config;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void resetCoordinateSystem() {
        setCoordinateSystem(CoordinateSystemConfig.DEFAULT);
    }

    public OptionalSwitches getOptionalSwitches() {
        synchronized (lock_) {
            return optionalSwitches_;
        }
    }

    public void setOptionalSwitches(OptionalSwitches switches) {
        OptionalSwitches next = (switches != null) ? switches : OptionalSwitches.DEFAULT;
        MachineState snapshot;
        synchronized (lock_) {
            OptionalSwitches prev = optionalSwitches_;
            boolean reanalyze = (prev.blockSkipMask() != next.blockSkipMask())
                    || (prev.dryRun() != next.dryRun())
                    || (Double.compare(prev.dryRunFeedMmPerMin(), next.dryRunFeedMmPerMin()) != 0)
                    || (prev.mstLock() != next.mstLock());
            optionalSwitches_ = next;
            if (reanalyze && !sourceLines_.isEmpty()) {
                stopPlaybackLocked();
                liveCursor_ = newEntryCursorLocked(template_);
                activeSegmentHint_ = -1;
                runPreAnalysisLocked();
                resetWorkpieceLocked();
            } else {
                liveCursor_.state.setOptionalSwitches(next);
            }
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void resetOptionalSwitches() {
        setOptionalSwitches(OptionalSwitches.DEFAULT);
    }

    public void setOptionalStop(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withOptionalStop(enabled);
        }
        setOptionalSwitches(next);
    }

    public void setBlockSkip(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withBlockSkip(enabled);
        }
        setOptionalSwitches(next);
    }

    public void setBlockSkipLevel(int level, boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withBlockSkipLevel(level, enabled);
        }
        setOptionalSwitches(next);
    }

    public void setSingleBlock(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withSingleBlock(enabled);
        }
        setOptionalSwitches(next);
    }

    public void setDryRun(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withDryRun(enabled);
        }
        setOptionalSwitches(next);
    }

    public void setDryRunFeed(double feedMmPerMin) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withDryRunFeed(feedMmPerMin);
        }
        setOptionalSwitches(next);
    }

    public void setMachineLock(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withMachineLock(enabled);
        }
        setOptionalSwitches(next);
    }

    public void setMstLock(boolean enabled) {
        OptionalSwitches next;
        synchronized (lock_) {
            next = optionalSwitches_.withMstLock(enabled);
        }
        setOptionalSwitches(next);
    }

    private int effectiveBlockSkipMaskLocked() {
        return optionalSwitches_.blockSkipMask() | (template_.blockDeleteEnabled() ? 1 : 0);
    }

    private void syncStopPointIndexLocked(double timeSec, boolean resetToZero) {
        if (resetToZero) {
            nextStopPointIndex_ = 0;
            return;
        }
        int idx = 0;
        while ((idx < analyzedStopPoints_.size())
                && (analyzedStopPoints_.get(idx).timeSec() <= timeSec + 1e-9d)) {
            idx++;
        }
        nextStopPointIndex_ = idx;
    }

    public NcProgramConverter.NcFormat nativeFormat() {
        synchronized (lock_) {
            return nativeFormat_;
        }
    }

    public Map<String, Double> getNativeVariables() {
        synchronized (lock_) {
            return new LinkedHashMap<>(nativeVariables_);
        }
    }

    public boolean useTemplate(String templateId) {
        GCodeTemplate next = registry_.get(templateId);
        if (next == null) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            template_ = next;
            retainedState_ = RetainedState.fromTemplate(next);
            applyMacroOverridesToRetainedLocked();
            applyToolOffsetOverridesToRetainedLocked();
            retainedRevision_++;
            parameterOverrides_.clear();
            parameterBitNumbers_.clear();
            parameterRevision_++;
            liveCursor_ = newEntryCursorLocked(next);
            activeSegmentHint_ = -1;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            } else {
                analyzedSegments_ = List.of();
                analyzedDiagnostics_ = List.of();
                analyzedCheckpoints_ = List.of();
                analyzedSteps_ = List.of();
                analyzedStopPoints_ = List.of();
                nextStopPointIndex_ = 0;
                analyzedEndState_ = null;
                totalAnalyzedDurationSec_ = 0.0d;
                analyzedSummary_ = buildSummary(liveCursor_, 0);
            }
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    void useTemplateDirect(GCodeTemplate template) {
        if (template == null) {
            return;
        }
        synchronized (lock_) {
            stopPlaybackLocked();
            template_ = template;
            retainedState_ = RetainedState.fromTemplate(template);
            applyMacroOverridesToRetainedLocked();
            applyToolOffsetOverridesToRetainedLocked();
            retainedRevision_++;
            parameterOverrides_.clear();
            parameterBitNumbers_.clear();
            parameterRevision_++;
            liveCursor_ = newEntryCursorLocked(template);
            activeSegmentHint_ = -1;
        }
    }

    List<ToolpathSegment> analyzedSegmentsList() {
        synchronized (lock_) {
            return analyzedSegments_;
        }
    }

    public NcProgramConverter.ConversionResult convertProgram(String source, String targetFormatId) {
        NcProgramConverter.NcFormat target = NcProgramConverter.NcFormat.fromId(targetFormatId);
        if (target == null) {
            throw new IllegalArgumentException("Unknown NC format: " + targetFormatId);
        }
        return NcProgramConverter.convert(source, target, template_);
    }

    public NcProgramConverter.ConversionResult convertCurrentProgram(String targetFormatId) {
        return convertProgram(getProgramText(), targetFormatId);
    }

    public void load(String gcode) {
        String rawText = (gcode != null) ? gcode : "";
        NcProgramConverter.NormalizedProgram norm = NcProgramConverter.normalizeToIso(rawText);
        loadWithNativeMapping(rawText, norm);
    }

    private void loadWithNativeMapping(String rawText, NcProgramConverter.NormalizedProgram norm) {
        String execText = (norm.isoGcode() != null) ? norm.isoGcode() : "";
        if (rawText.length() > MAX_PROGRAM_BYTES || execText.length() > MAX_PROGRAM_BYTES) {
            throw new IllegalArgumentException("Program exceeds max bytes (" + MAX_PROGRAM_BYTES + ")");
        }
        List<String> nativeLines = splitLines(rawText);
        List<String> execLines = splitLines(execText);
        if (nativeLines.size() > MAX_LINES || execLines.size() > MAX_LINES) {
            throw new IllegalArgumentException("Program exceeds max lines (" + MAX_LINES + ")");
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            captureRetainedFromLiveLocked();
            nativeLines_ = Collections.unmodifiableList(nativeLines);
            sourceLines_ = Collections.unmodifiableList(execLines);
            nativeFormat_ = (norm.sourceFormat() != null) ? norm.sourceFormat() : NcProgramConverter.NcFormat.ISO;
            execToNativeLine_ = (norm.isoLineToNativeLine() != null) ? norm.isoLineToNativeLine().clone() : null;
            nativeVariables_ = (norm.nativeVariables() != null && !norm.nativeVariables().isEmpty())
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(norm.nativeVariables()))
                    : Map.of();
            nativeVarNames_ = (norm.nativeVarNames() != null && !norm.nativeVarNames().isEmpty())
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(norm.nativeVarNames()))
                    : Map.of();
            importedStockBounds_ = norm.stockBounds();
            selectedProgramId_ = null;
            entryLineIndex_ = 0;
            programRevision_++;
            indexProgramLocked(execLines);
            runPreAnalysisLocked();
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    void loadNormalizedIso(String isoText, NcProgramConverter.StockBounds stockBounds) {
        String text = (isoText != null) ? isoText : "";
        loadWithNativeMapping(text, new NcProgramConverter.NormalizedProgram(
                NcProgramConverter.NcFormat.ISO, text, stockBounds, 0));
    }

    public boolean loadAndSelect(String gcode, String target) {
        load(gcode);
        if ((target == null) || target.isBlank()) {
            return true;
        }
        return selectProgram(target);
    }

    public void clearProgram() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            captureRetainedFromLiveLocked();
            sourceLines_ = List.of();
            nativeLines_ = List.of();
            nativeFormat_ = NcProgramConverter.NcFormat.ISO;
            execToNativeLine_ = null;
            nativeVariables_ = Map.of();
            nativeVarNames_ = Map.of();
            importedStockBounds_ = null;
            selectedProgramId_ = null;
            entryLineIndex_ = 0;
            programRevision_++;
            programIndex_ = Map.of();
            programDescriptions_ = Map.of();
            nNumberIndex_ = Map.of();
            analyzedSegments_ = List.of();
            analyzedDiagnostics_ = List.of();
            analyzedCheckpoints_ = List.of();
            analyzedSteps_ = List.of();
            analyzedStopPoints_ = List.of();
            nextStopPointIndex_ = 0;
            analyzedEndState_ = null;
            totalAnalyzedDurationSec_ = 0.0d;
            liveCursor_ = newEntryCursorLocked(template_);
            analyzedSummary_ = buildSummary(liveCursor_, 0);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void reset() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            captureRetainedFromLiveLocked();
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            syncStopPointIndexLocked(0.0d, true);
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void clearPosition() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            retainedState_.clearPositionTo(template_);
            retainedRevision_++;
            liveCursor_ = newEntryCursorLocked(template_);
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            activeSegmentHint_ = -1;
            syncStopPointIndexLocked(0.0d, true);
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void clearVariables() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            retainedState_.clearVariables();
            macroVariableOverrides_.clear();
            macroVacantOverrides_.clear();
            macroVariableNames_.clear();
            retainedRevision_++;
            liveCursor_ = newEntryCursorLocked(template_);
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            activeSegmentHint_ = -1;
            syncStopPointIndexLocked(0.0d, true);
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void clearState() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            retainedState_ = RetainedState.fromTemplate(template_);
            macroVariableOverrides_.clear();
            macroVacantOverrides_.clear();
            macroVariableNames_.clear();
            toolOffsetOverrides_.clear();
            retainedRevision_++;
            liveCursor_ = newEntryCursorLocked(template_);
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            activeSegmentHint_ = -1;
            syncStopPointIndexLocked(0.0d, true);
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    private static final class RetainedState {
        double[] pos = new double[7];
        final Map<Integer, Double> topLocalVariables = new TreeMap<>();
        final Map<Integer, Double> commonVariables = new TreeMap<>();
        final Map<Integer, Double> systemOverrides = new TreeMap<>();
        final Map<Integer, String> variableNames = new TreeMap<>();
        String activeWorkCs = "G54";
        int activeExtWorkP = 0;
        final Map<String, Map<String, Double>> workOffsets = new LinkedHashMap<>();
        final Map<Integer, Map<String, Double>> extWorkOffsets = new LinkedHashMap<>();
        final Map<String, Double> g92Offset = new LinkedHashMap<>();
        final Map<Integer, GCodeTemplate.ToolSpec> toolTable = new LinkedHashMap<>();
        final Map<Integer, Double> lengthWearOffsets = new LinkedHashMap<>();
        final Map<Integer, Double> radiusGeomOffsets = new LinkedHashMap<>();
        final Map<Integer, Double> radiusWearOffsets = new LinkedHashMap<>();
        final Map<Integer, Double> latheXGeomOffsets = new LinkedHashMap<>();
        final Map<Integer, Double> latheXWearOffsets = new LinkedHashMap<>();
        final Map<Integer, Integer> latheTipDirections = new LinkedHashMap<>();
        int activeTool = 0;
        int pendingTool = 0;
        double feedOverridePercent = 100.0d;
        double rapidOverridePercent = 100.0d;
        double spindleOverridePercent = 100.0d;
        double flowOverridePercent = 100.0d;
        int partsMachined = 0;
        int partsRequired = 0;
        final Map<String, Double> grblSettings = new LinkedHashMap<>();

        static RetainedState fromTemplate(GCodeTemplate tpl) {
            RetainedState rs = new RetainedState();
            rs.pos = templateHomePos(tpl);
            for (String cs : new String[]{"G54", "G55", "G56", "G57", "G58", "G59"}) {
                Map<String, Double> src = tpl.workOffsets().get(cs);
                rs.workOffsets.put(cs, (src != null) ? new LinkedHashMap<>(src) : new LinkedHashMap<>());
            }
            rs.toolTable.putAll(tpl.toolTable());
            rs.grblSettings.putAll(tpl.grblSettings());
            return rs;
        }

        void captureFrom(MachineState st, Map<Integer, String> nativeVarNames, Map<Integer, String> macroVarNames) {
            pos[0] = st.mx();
            pos[1] = st.my();
            pos[2] = st.mz();
            pos[3] = st.ma();
            pos[4] = st.mb();
            pos[5] = st.mc();
            pos[6] = st.e();

            topLocalVariables.clear();
            topLocalVariables.putAll(st.topLevelLocalVariables());
            commonVariables.clear();
            commonVariables.putAll(st.commonVariables());
            systemOverrides.clear();
            systemOverrides.putAll(st.systemOverrides());
            variableNames.clear();
            for (Map.Entry<Integer, String> entry : st.variableNames().entrySet()) {
                Integer key = entry.getKey();
                String val = entry.getValue();
                String nativeVal = (nativeVarNames != null) ? nativeVarNames.get(key) : null;
                boolean isMacroNamed = (macroVarNames != null) && macroVarNames.containsKey(key);
                if (!isMacroNamed && (nativeVal != null) && nativeVal.equals(val)) {
                    continue;
                }
                variableNames.put(key, val);
            }

            activeWorkCs = st.activeWorkCs();
            activeExtWorkP = st.activeExtWorkP();
            workOffsets.clear();
            for (String cs : new String[]{"G54", "G55", "G56", "G57", "G58", "G59"}) {
                workOffsets.put(cs, new LinkedHashMap<>(st.getWorkOffsetMap(cs)));
            }
            extWorkOffsets.clear();
            for (Map.Entry<Integer, Map<String, Double>> entry : st.extWorkOffsets().entrySet()) {
                extWorkOffsets.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
            }
            g92Offset.clear();
            g92Offset.putAll(st.g92Offsets());

            toolTable.clear();
            toolTable.putAll(st.toolTable());
            lengthWearOffsets.clear();
            lengthWearOffsets.putAll(st.lengthWearOffsets());
            radiusGeomOffsets.clear();
            radiusGeomOffsets.putAll(st.radiusGeomOffsets());
            radiusWearOffsets.clear();
            radiusWearOffsets.putAll(st.radiusWearOffsets());
            latheXGeomOffsets.clear();
            latheXGeomOffsets.putAll(st.latheXGeomOffsets());
            latheXWearOffsets.clear();
            latheXWearOffsets.putAll(st.latheXWearOffsets());
            latheTipDirections.clear();
            latheTipDirections.putAll(st.latheTipDirections());
            activeTool = st.activeTool();
            pendingTool = st.pendingTool();

            feedOverridePercent = st.feedOverridePercent();
            rapidOverridePercent = st.rapidOverridePercent();
            spindleOverridePercent = st.spindleOverridePercent();
            flowOverridePercent = st.flowOverridePercent();
            partsMachined = st.partsMachined();
            partsRequired = st.partsRequired();

            grblSettings.clear();
            grblSettings.putAll(st.grblSettings());
        }

        void applyTo(MachineState st) {
            applyPosToState(st, pos);
            st.topLevelLocalVariables().clear();
            st.topLevelLocalVariables().putAll(topLocalVariables);
            st.commonVariables().clear();
            st.commonVariables().putAll(commonVariables);
            st.systemOverrides().clear();
            st.systemOverrides().putAll(systemOverrides);
            st.variableNames().clear();
            st.variableNames().putAll(variableNames);

            st.setActiveWorkCs(activeWorkCs);
            st.setActiveExtWorkP(activeExtWorkP);
            for (String cs : new String[]{"G54", "G55", "G56", "G57", "G58", "G59"}) {
                Map<String, Double> dst = st.getWorkOffsetMap(cs);
                dst.clear();
                Map<String, Double> src = workOffsets.get(cs);
                if (src != null) {
                    dst.putAll(src);
                }
            }
            st.extWorkOffsets().clear();
            for (Map.Entry<Integer, Map<String, Double>> entry : extWorkOffsets.entrySet()) {
                st.extWorkOffsets().put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
            }
            st.g92Offsets().clear();
            st.g92Offsets().putAll(g92Offset);

            st.toolTable().clear();
            st.toolTable().putAll(toolTable);
            st.lengthWearOffsets().clear();
            st.lengthWearOffsets().putAll(lengthWearOffsets);
            st.radiusGeomOffsets().clear();
            st.radiusGeomOffsets().putAll(radiusGeomOffsets);
            st.radiusWearOffsets().clear();
            st.radiusWearOffsets().putAll(radiusWearOffsets);
            st.latheXGeomOffsets().clear();
            st.latheXGeomOffsets().putAll(latheXGeomOffsets);
            st.latheXWearOffsets().clear();
            st.latheXWearOffsets().putAll(latheXWearOffsets);
            st.latheTipDirections().clear();
            st.latheTipDirections().putAll(latheTipDirections);
            st.setActiveTool(activeTool);
            st.setPendingTool(pendingTool);

            st.setFeedOverridePercent(feedOverridePercent);
            st.setRapidOverridePercent(rapidOverridePercent);
            st.setSpindleOverridePercent(spindleOverridePercent);
            st.setFlowOverridePercent(flowOverridePercent);
            st.setPartsMachined(partsMachined);
            st.setPartsRequired(partsRequired);

            st.grblSettings().clear();
            st.grblSettings().putAll(grblSettings);
        }

        void clearPositionTo(GCodeTemplate tpl) {
            pos = templateHomePos(tpl);
        }

        void clearVariables() {
            topLocalVariables.clear();
            commonVariables.clear();
            systemOverrides.clear();
            variableNames.clear();
        }
    }

    private void captureRetainedFromLiveLocked() {
        if (liveCursor_ == null) {
            return;
        }
        retainedState_.captureFrom(liveCursor_.state, nativeVarNames_, macroVariableNames_);
        retainedRevision_++;
    }

    private void applyMacroOverridesToRetainedLocked() {
        if (!macroVariableOverrides_.isEmpty()) {
            retainedState_.commonVariables.putAll(macroVariableOverrides_);
        }
        for (Integer vacantVar : macroVacantOverrides_) {
            retainedState_.commonVariables.remove(vacantVar);
        }
        if (!macroVariableNames_.isEmpty()) {
            retainedState_.variableNames.putAll(macroVariableNames_);
        }
    }

    private void applyToolOffsetOverridesToRetainedLocked() {
        if (toolOffsetOverrides_.isEmpty()) {
            return;
        }
        MachineState tmp = new MachineState(template_);
        retainedState_.applyTo(tmp);
        applyToolOffsetOverridesLocked(tmp);
        retainedState_.toolTable.clear();
        retainedState_.toolTable.putAll(tmp.toolTable());
        retainedState_.lengthWearOffsets.clear();
        retainedState_.lengthWearOffsets.putAll(tmp.lengthWearOffsets());
        retainedState_.radiusGeomOffsets.clear();
        retainedState_.radiusGeomOffsets.putAll(tmp.radiusGeomOffsets());
        retainedState_.radiusWearOffsets.clear();
        retainedState_.radiusWearOffsets.putAll(tmp.radiusWearOffsets());
        retainedState_.latheXGeomOffsets.clear();
        retainedState_.latheXGeomOffsets.putAll(tmp.latheXGeomOffsets());
        retainedState_.latheXWearOffsets.clear();
        retainedState_.latheXWearOffsets.putAll(tmp.latheXWearOffsets());
        retainedState_.latheTipDirections.clear();
        retainedState_.latheTipDirections.putAll(tmp.latheTipDirections());
    }

    private static double[] templateHomePos(GCodeTemplate tpl) {
        Map<String, Double> hp = tpl.homePosition();
        return new double[]{
            hp.getOrDefault("X", 0.0d),
            hp.getOrDefault("Y", 0.0d),
            hp.getOrDefault("Z", 0.0d),
            hp.getOrDefault("A", 0.0d),
            hp.getOrDefault("B", 0.0d),
            hp.getOrDefault("C", 0.0d),
            hp.getOrDefault("E", 0.0d)
        };
    }

    private static void applyPosToState(MachineState st, double[] pos) {
        if ((pos == null) || (pos.length < 7)) {
            return;
        }
        st.setMx(pos[0]);
        st.setMy(pos[1]);
        st.setMz(pos[2]);
        st.setMa(pos[3]);
        st.setMb(pos[4]);
        st.setMc(pos[5]);
        st.setE(pos[6]);
    }

    private ExecutionCursor newEntryCursorLocked(GCodeTemplate tpl) {
        ExecutionCursor cursor = new ExecutionCursor(new MachineState(tpl));
        retainedState_.applyTo(cursor.state);
        cursor.state.setOptionalSwitches(optionalSwitches_);
        if (!parameterBitNumbers_.isEmpty()) {
            cursor.state.bitParamNumbers().addAll(parameterBitNumbers_);
        }
        if (!parameterOverrides_.isEmpty()) {
            for (Map.Entry<FanucParameters.ParamKey, Double> e : parameterOverrides_.entrySet()) {
                cursor.state.setParameter(e.getKey().number(), e.getKey().axis(), e.getValue());
            }
            if (parameterOverrides_.containsKey(new FanucParameters.ParamKey(
                    FanucParameters.modalParamNumber(FanucParameters.Series.fromProfile(tpl.systemVariableProfile())), 0))
                    || parameterOverrides_.containsKey(new FanucParameters.ParamKey(1001, 0))
                    || parameterOverrides_.containsKey(new FanucParameters.ParamKey(1, 0))
                    || parameterOverrides_.containsKey(new FanucParameters.ParamKey(1006, 0))) {
                cursor.state.setUnits(FanucParameters.initialUnits(
                        tpl.systemVariableProfile(), cursor.state.parameters(), tpl.defaultUnits()));
                cursor.state.setPlane(FanucParameters.initialPlane(
                        tpl.systemVariableProfile(), cursor.state.parameters(), tpl.defaultPlane()));
                cursor.state.setAbsoluteMode(FanucParameters.initialAbsolute(
                        tpl.systemVariableProfile(), cursor.state.parameters(), tpl.defaultAbsolute()));
                cursor.state.setMotionMode(FanucParameters.initialMotion(
                        tpl.systemVariableProfile(), cursor.state.parameters(), "G0"));
                cursor.state.setDiameterMode(FanucParameters.initialDiameterMode(
                        tpl.systemVariableProfile(), cursor.state.parameters(), tpl.diameterMode()));
            }
        }
        if (!pitchErrorOverrides_.isEmpty()) {
            cursor.state.pitchErrorTable().putAll(pitchErrorOverrides_);
        }
        cursor.activeLines = sourceLines_;
        cursor.activeNIndex = nNumberIndex_;
        cursor.inMemoryProgram = false;
        cursor.pc = Math.max(0, Math.min(entryLineIndex_, sourceLines_.size()));
        cursor.state.setTotalLines(nativeLines_.size());
        cursor.state.setSourceFormat(nativeFormat_.id());
        cursor.state.setActiveNativeBlock("");
        if (!nativeVarNames_.isEmpty()) {
            cursor.state.variableNames().putAll(nativeVarNames_);
        }
        cursor.state.setCallStack(List.of());
        String initProgId = "";
        if (cursor.pc < sourceLines_.size()) {
            int entryO = parseLeadingONumber(sourceLines_.get(cursor.pc));
            if (entryO >= 0) {
                cursor.state.setCurrentProgramNumber(entryO);
                initProgId = "O" + entryO;
            }
        }
        if (initProgId.isEmpty() && (selectedProgramId_ != null) && !selectedProgramId_.isBlank()) {
            initProgId = selectedProgramId_;
        }
        cursor.state.setActiveProgramId(initProgId);
        return cursor;
    }

    public long parameterRevision() {
        synchronized (lock_) {
            return parameterRevision_;
        }
    }

    public double getParameter(int number, int axis) {
        synchronized (lock_) {
            return liveCursor_.state.getParameter(number, axis);
        }
    }

    public boolean setParameter(int number, int axis, double value) {
        if ((number < 0) || (axis < 0) || (axis > 32) || !Double.isFinite(value)) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            parameterOverrides_.put(new FanucParameters.ParamKey(number, axis), value);
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public boolean getParameterBit(int number, int bit) {
        synchronized (lock_) {
            return liveCursor_.state.getParameterBit(number, bit);
        }
    }

    public boolean setParameterBit(int number, int bit, boolean enabled) {
        if ((number < 0) || (bit < 0) || (bit > 7)) {
            return false;
        }
        double nextVal;
        synchronized (lock_) {
            double cur = liveCursor_.state.getParameter(number, 0);
            nextVal = FanucParameters.setBit(cur, bit, enabled);
        }
        return setParameter(number, 0, nextVal);
    }

    public void resetParameters() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            parameterOverrides_.clear();
            parameterBitNumbers_.clear();
            pitchErrorOverrides_.clear();
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public JsonArray listParametersJson() {
        synchronized (lock_) {
            FanucParameters.Series s = FanucParameters.Series.fromProfile(template_.systemVariableProfile());
            JsonArray arr = FanucParameters.toJsonArray(s, template_.axes(), liveCursor_.state.parameters(),
                    liveCursor_.state.bitParamNumbers());
            if (!pitchErrorOverrides_.isEmpty()) {
                for (Map.Entry<FanucBackupParser.PitchKey, Integer> e : pitchErrorOverrides_.entrySet()) {
                    FanucBackupParser.PitchKey k = e.getKey();
                    JsonObject obj = new JsonObject();
                    obj.addProperty("number", k.fanucNumber());
                    obj.addProperty("axis", k.direction());
                    obj.addProperty("value", (double) e.getValue());
                    obj.addProperty("name", "Pitch #" + k.point() + (k.direction() > 0 ? " (-)" : " (+)"));
                    obj.addProperty("category", "Pitch Error");
                    obj.addProperty("kind", FanucParameters.ValueKind.INTEGER.name());
                    obj.addProperty("description",
                            "Pitch error compensation point " + k.point() + " (Q" + k.direction() + ")");
                    arr.add(obj);
                }
            }
            return arr;
        }
    }

    public String exportParametersJson() {
        synchronized (lock_) {
            FanucParameters.Series s = FanucParameters.Series.fromProfile(template_.systemVariableProfile());
            return FanucParameters.exportJsonObject(s, template_.axes(), liveCursor_.state.parameters(),
                    liveCursor_.state.bitParamNumbers()).toString();
        }
    }

    public String exportParametersFanucText() {
        synchronized (lock_) {
            FanucParameters.Series s = FanucParameters.Series.fromProfile(template_.systemVariableProfile());
            return FanucParameters.exportFanucText(s, liveCursor_.state.parameters(),
                    liveCursor_.state.bitParamNumbers());
        }
    }

    public int importParametersText(String content, boolean replace) {
        return importFanucBackupText(content, replace).importedCount();
    }

    public BackupImportSummary importFanucBackupText(String content, boolean replace) {
        if ((content == null) || content.isBlank()) {
            throw new IllegalArgumentException("Empty parameter content");
        }
        FanucBackupParser.BackupKind kind = FanucBackupParser.detectKind(content);
        return switch (kind) {
            case MACRO_VARIABLES -> importMacroVariablesDetailed(content, replace);
            case PITCH_ERROR -> importPitchErrorDetailed(content, replace);
            case TOOL_OFFSETS -> importToolOffsetsDetailed(content, replace);
            case CNC_PARAMETERS -> new BackupImportSummary(
                    FanucBackupParser.BackupKind.CNC_PARAMETERS,
                    importCncParametersOnly(content, replace), 0);
        };
    }

    public int importMacroVariablesText(String content, boolean replace) {
        return importMacroVariablesDetailed(content, replace).importedCount();
    }

    public int importPitchErrorText(String content, boolean replace) {
        return importPitchErrorDetailed(content, replace).importedCount();
    }

    public int importToolOffsetsText(String content, boolean replace) {
        return importToolOffsetsDetailed(content, replace).importedCount();
    }

    private BackupImportSummary importMacroVariablesDetailed(String content, boolean replace) {
        if ((content == null) || content.isBlank()) {
            throw new IllegalArgumentException("Empty macro variable content");
        }
        FanucBackupParser.MacroBackupResult res = FanucBackupParser.parseMacroVariables(content);
        if ((res.totalEntries() == 0) && res.names().isEmpty()) {
            throw new IllegalArgumentException("No valid macro variables found");
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (replace) {
                macroVariableOverrides_.clear();
                macroVacantOverrides_.clear();
                macroVariableNames_.clear();
                retainedState_.commonVariables.clear();
                retainedState_.variableNames.clear();
            }
            for (Integer v : res.vacantVariables()) {
                macroVariableOverrides_.remove(v);
                macroVacantOverrides_.add(v);
                retainedState_.commonVariables.remove(v);
            }
            for (Map.Entry<Integer, Double> e : res.values().entrySet()) {
                macroVacantOverrides_.remove(e.getKey());
                macroVariableOverrides_.put(e.getKey(), e.getValue());
                retainedState_.commonVariables.put(e.getKey(), e.getValue());
            }
            macroVariableNames_.putAll(res.names());
            retainedState_.variableNames.putAll(res.names());
            retainedRevision_++;
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return new BackupImportSummary(FanucBackupParser.BackupKind.MACRO_VARIABLES,
                res.totalEntries(), res.values().size());
    }

    private BackupImportSummary importPitchErrorDetailed(String content, boolean replace) {
        if ((content == null) || content.isBlank()) {
            throw new IllegalArgumentException("Empty pitch error content");
        }
        FanucBackupParser.PitchBackupResult res = FanucBackupParser.parsePitchError(content);
        if (res.entries().isEmpty()) {
            throw new IllegalArgumentException("No valid pitch error compensation entries found");
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (replace) {
                pitchErrorOverrides_.clear();
            }
            pitchErrorOverrides_.putAll(res.entries());
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return new BackupImportSummary(FanucBackupParser.BackupKind.PITCH_ERROR,
                res.entries().size(), res.nonZeroCount());
    }

    private BackupImportSummary importToolOffsetsDetailed(String content, boolean replace) {
        if ((content == null) || content.isBlank()) {
            throw new IllegalArgumentException("Empty tool offset content");
        }
        FanucBackupParser.ToolOffsetBackupResult res = FanucBackupParser.parseToolOffsets(content);
        if (res.entries().isEmpty()) {
            throw new IllegalArgumentException("No valid tool offset entries found");
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (replace) {
                toolOffsetOverrides_.clear();
                retainedState_.lengthWearOffsets.clear();
                retainedState_.radiusGeomOffsets.clear();
                retainedState_.radiusWearOffsets.clear();
                retainedState_.latheXGeomOffsets.clear();
                retainedState_.latheXWearOffsets.clear();
                retainedState_.latheTipDirections.clear();
            }
            for (Map.Entry<Integer, FanucBackupParser.ToolOffsetEntry> e : res.entries().entrySet()) {
                FanucBackupParser.ToolOffsetEntry incoming = e.getValue();
                FanucBackupParser.ToolOffsetEntry prev = toolOffsetOverrides_.get(e.getKey());
                if (prev != null) {
                    toolOffsetOverrides_.put(e.getKey(), new FanucBackupParser.ToolOffsetEntry(
                            incoming.number(),
                            (incoming.lengthGeom() != null) ? incoming.lengthGeom() : prev.lengthGeom(),
                            (incoming.lengthWear() != null) ? incoming.lengthWear() : prev.lengthWear(),
                            (incoming.radiusGeom() != null) ? incoming.radiusGeom() : prev.radiusGeom(),
                            (incoming.radiusWear() != null) ? incoming.radiusWear() : prev.radiusWear(),
                            (incoming.latheXGeom() != null) ? incoming.latheXGeom() : prev.latheXGeom(),
                            (incoming.latheXWear() != null) ? incoming.latheXWear() : prev.latheXWear(),
                            (incoming.latheTipDir() != null) ? incoming.latheTipDir() : prev.latheTipDir()));
                } else {
                    toolOffsetOverrides_.put(e.getKey(), incoming);
                }
            }
            applyToolOffsetOverridesToRetainedLocked();
            retainedRevision_++;
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return new BackupImportSummary(FanucBackupParser.BackupKind.TOOL_OFFSETS,
                res.entries().size(), res.nonZeroOffsetCount());
    }

    private int importCncParametersOnly(String content, boolean replace) {
        Map<FanucParameters.ParamKey, Double> imported;
        Set<Integer> importedBits = Set.of();
        FanucParameters.Series s = FanucParameters.Series.fromProfile(template_.systemVariableProfile());
        String trimmed = content.trim();
        if (!trimmed.isEmpty() && trimmed.charAt(0) == '\uFEFF') {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            imported = FanucParameters.importJson(trimmed, s);
        } else {
            FanucParameters.ParseResult res = FanucParameters.parseFanucTextDetailed(trimmed, s);
            imported = res.values();
            importedBits = res.bitNumbers();
        }
        if (imported.isEmpty()) {
            throw new IllegalArgumentException("No valid parameters found");
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (replace) {
                parameterOverrides_.clear();
                parameterBitNumbers_.clear();
            }
            parameterOverrides_.putAll(imported);
            parameterBitNumbers_.addAll(importedBits);
            parameterRevision_++;
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return imported.size();
    }

    private void applyToolOffsetOverridesLocked(MachineState state) {
        for (FanucBackupParser.ToolOffsetEntry e : toolOffsetOverrides_.values()) {
            int num = e.number();
            if (e.lengthWear() != null) {
                if (Math.abs(e.lengthWear()) > 1e-9d) {
                    state.lengthWearOffsets().put(num, e.lengthWear());
                } else {
                    state.lengthWearOffsets().remove(num);
                }
            }
            if (e.radiusWear() != null) {
                if (Math.abs(e.radiusWear()) > 1e-9d) {
                    state.radiusWearOffsets().put(num, e.radiusWear());
                } else {
                    state.radiusWearOffsets().remove(num);
                }
            }
            if (e.latheXGeom() != null) {
                if (Math.abs(e.latheXGeom()) > 1e-9d) {
                    state.latheXGeomOffsets().put(num, e.latheXGeom());
                } else {
                    state.latheXGeomOffsets().remove(num);
                }
            }
            if (e.latheXWear() != null) {
                if (Math.abs(e.latheXWear()) > 1e-9d) {
                    state.latheXWearOffsets().put(num, e.latheXWear());
                } else {
                    state.latheXWearOffsets().remove(num);
                }
            }
            if (e.latheTipDir() != null) {
                if (e.latheTipDir() != 0) {
                    state.latheTipDirections().put(num, e.latheTipDir());
                } else {
                    state.latheTipDirections().remove(num);
                }
            }
            if (e.radiusGeom() != null) {
                if (Math.abs(e.radiusGeom()) > 1e-9d) {
                    state.radiusGeomOffsets().put(num, e.radiusGeom());
                } else {
                    state.radiusGeomOffsets().remove(num);
                }
            }
            GCodeTemplate.ToolSpec existing = state.toolTable().get(num);
            if (e.hasAnyNonZero() || (existing != null)) {
                double lengthOffset = (e.lengthGeom() != null)
                        ? e.lengthGeom()
                        : ((existing != null) ? existing.lengthOffset() : 0.0d);
                double diameter = ((e.radiusGeom() != null) && (e.radiusGeom() >= 0.0d))
                        ? (e.radiusGeom() * 2.0d)
                        : ((existing != null) ? existing.diameter() : 0.0d);
                if (existing != null) {
                    double clampedCorner = Math.min(existing.cornerRadius(), diameter * 0.5d);
                    state.toolTable().put(num, new GCodeTemplate.ToolSpec(
                            lengthOffset, diameter, existing.description(), existing.type(),
                            existing.tipAngleDeg(), existing.fluteLength(), clampedCorner,
                            existing.flutes(), existing.shankDiameter(), existing.overallLength(),
                            existing.color()));
                } else {
                    state.toolTable().put(num, new GCodeTemplate.ToolSpec(
                            lengthOffset, diameter, "Offset #" + num));
                }
            }
        }
    }

    private static void setToolLengthSafe(MachineState state, int toolNum, double lengthOffset) {
        GCodeTemplate.ToolSpec existing = state.toolTable().get(toolNum);
        if (existing != null) {
            state.toolTable().put(toolNum, existing.withLengthOffset(lengthOffset));
        } else {
            state.toolTable().put(toolNum, new GCodeTemplate.ToolSpec(lengthOffset, 0.0d, "Offset #" + toolNum));
        }
    }

    private static void setToolRadiusSafe(MachineState state, int toolNum, double radius) {
        state.radiusGeomOffsets().put(toolNum, radius);
        if (radius < 0.0d) {
            return;
        }
        double dia = radius * 2.0d;
        GCodeTemplate.ToolSpec existing = state.toolTable().get(toolNum);
        if (existing != null) {
            double clampedCorner = Math.min(existing.cornerRadius(), radius);
            state.toolTable().put(toolNum, new GCodeTemplate.ToolSpec(
                    existing.lengthOffset(), dia, existing.description(), existing.type(),
                    existing.tipAngleDeg(), existing.fluteLength(), clampedCorner,
                    existing.flutes(), existing.shankDiameter(), existing.overallLength(),
                    existing.color()));
        } else {
            state.toolTable().put(toolNum, new GCodeTemplate.ToolSpec(0.0d, dia, "Offset #" + toolNum));
        }
    }

    public int pitchErrorCount() {
        synchronized (lock_) {
            return pitchErrorOverrides_.size();
        }
    }

    public int pitchErrorNonZeroCount() {
        synchronized (lock_) {
            int count = 0;
            for (int v : pitchErrorOverrides_.values()) {
                if (v != 0) {
                    count++;
                }
            }
            return count;
        }
    }

    public JsonObject getPitchErrorTableJson() {
        synchronized (lock_) {
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            int nonZero = 0;
            for (Map.Entry<FanucBackupParser.PitchKey, Integer> e : pitchErrorOverrides_.entrySet()) {
                FanucBackupParser.PitchKey k = e.getKey();
                int v = e.getValue();
                if (v != 0) {
                    nonZero++;
                }
                JsonObject obj = new JsonObject();
                obj.addProperty("number", k.fanucNumber());
                obj.addProperty("point", k.point());
                obj.addProperty("direction", k.direction());
                obj.addProperty("value", v);
                arr.add(obj);
            }
            root.addProperty("count", arr.size());
            root.addProperty("nonZeroCount", nonZero);
            root.add("entries", arr);
            return root;
        }
    }

    public JsonObject getToolOffsetsJson() {
        synchronized (lock_) {
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (FanucBackupParser.ToolOffsetEntry e : toolOffsetOverrides_.values()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("number", e.number());
                if (e.lengthGeom() != null) obj.addProperty("lengthGeom", e.lengthGeom());
                if (e.lengthWear() != null) obj.addProperty("lengthWear", e.lengthWear());
                if (e.radiusGeom() != null) obj.addProperty("radiusGeom", e.radiusGeom());
                if (e.radiusWear() != null) obj.addProperty("radiusWear", e.radiusWear());
                if (e.latheXGeom() != null) obj.addProperty("latheXGeom", e.latheXGeom());
                if (e.latheXWear() != null) obj.addProperty("latheXWear", e.latheXWear());
                if (e.latheTipDir() != null) obj.addProperty("latheTipDir", e.latheTipDir());
                arr.add(obj);
            }
            root.addProperty("count", arr.size());
            root.add("offsets", arr);
            return root;
        }
    }

    public String registerProgram(String id, String gcode) {
        String text = (gcode != null) ? gcode : "";
        if (text.length() > MAX_PROGRAM_BYTES) {
            throw new IllegalArgumentException("Program exceeds max bytes (" + MAX_PROGRAM_BYTES + ")");
        }
        List<String> lines = Collections.unmodifiableList(splitLines(text));
        if (lines.size() > MAX_LINES) {
            throw new IllegalArgumentException("Program exceeds max lines (" + MAX_LINES + ")");
        }
        int detectedO = -1;
        String detectedDesc = "";
        Map<Integer, Integer> nIdx = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (detectedO < 0) {
                int o = parseLeadingONumber(raw);
                if (o >= 0) {
                    detectedO = o;
                    detectedDesc = extractInlineComment(raw);
                }
            }
            int n = parseLeadingNNumber(raw);
            if (n >= 0) {
                nIdx.putIfAbsent(n, i);
            }
        }
        String normId;
        if ((id != null) && !id.isBlank()) {
            normId = id.trim();
        } else if (detectedO >= 0) {
            normId = "O" + detectedO;
        } else {
            throw new IllegalArgumentException("Program id is required when no O-number header is present");
        }
        if (detectedO < 0) {
            detectedO = parseONumberFromId(normId);
        }
        StoredProgram sp = new StoredProgram(normId, detectedO, detectedDesc, text, lines,
                Collections.unmodifiableMap(nIdx));
        synchronized (lock_) {
            StoredProgram prev = programMemory_.put(normId.toUpperCase(Locale.ROOT), sp);
            if ((prev != null) && (prev.oNumber() >= 0) && (programMemoryByO_.get(prev.oNumber()) == prev)) {
                programMemoryByO_.remove(prev.oNumber());
            }
            if (sp.oNumber() >= 0) {
                programMemoryByO_.put(sp.oNumber(), sp);
            }
        }
        return normId;
    }

    public boolean removeProgram(String id) {
        if ((id == null) || id.isBlank()) {
            return false;
        }
        synchronized (lock_) {
            StoredProgram removed = programMemory_.remove(id.trim().toUpperCase(Locale.ROOT));
            if (removed == null) {
                int o = parseONumberFromId(id);
                if (o >= 0) {
                    StoredProgram byO = programMemoryByO_.remove(o);
                    if (byO != null) {
                        programMemory_.remove(byO.id().toUpperCase(Locale.ROOT));
                        return true;
                    }
                }
                return false;
            }
            if ((removed.oNumber() >= 0) && (programMemoryByO_.get(removed.oNumber()) == removed)) {
                programMemoryByO_.remove(removed.oNumber());
            }
            return true;
        }
    }

    public void clearPrograms() {
        synchronized (lock_) {
            programMemory_.clear();
            programMemoryByO_.clear();
        }
    }

    public List<ProgramInfo> listPrograms() {
        synchronized (lock_) {
            List<ProgramInfo> result = new ArrayList<>();
            List<Map.Entry<Integer, Integer>> entries = new ArrayList<>(programIndex_.entrySet());
            for (int i = 0; i < entries.size(); i++) {
                int oNum = entries.get(i).getKey();
                int start = entries.get(i).getValue();
                int end = (i + 1 < entries.size()) ? entries.get(i + 1).getValue() : sourceLines_.size();
                String pid = "O" + oNum;
                boolean selected = (selectedProgramId_ != null)
                        && selectedProgramId_.equalsIgnoreCase(pid)
                        && (entryLineIndex_ == start);
                result.add(new ProgramInfo(pid, oNum, programDescriptions_.getOrDefault(oNum, ""),
                        "BUFFER", start + 1, Math.max(1, end - start), selected));
            }
            for (StoredProgram sp : programMemory_.values()) {
                boolean selected = (selectedProgramId_ != null)
                        && selectedProgramId_.equalsIgnoreCase(sp.id())
                        && (sourceLines_ == sp.lines());
                result.add(new ProgramInfo(sp.id(), sp.oNumber(), sp.description(),
                        "MEMORY", 1, sp.lines().size(), selected));
            }
            return result;
        }
    }

    public JsonArray listProgramsJson() {
        JsonArray arr = new JsonArray();
        for (ProgramInfo info : listPrograms()) {
            arr.add(info.toJsonObject());
        }
        return arr;
    }

    public String getSelectedProgram() {
        synchronized (lock_) {
            return (selectedProgramId_ != null) ? selectedProgramId_ : "";
        }
    }

    public boolean selectProgram(String target) {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if ((target == null) || target.isBlank() || "TOP".equalsIgnoreCase(target.trim())) {
                selectedProgramId_ = null;
                entryLineIndex_ = 0;
            } else {
                String trimmed = target.trim();
                int oNum = parseONumberFromId(trimmed);
                Integer bufferPc = (oNum >= 0) ? programIndex_.get(oNum) : null;
                if (bufferPc != null) {
                    selectedProgramId_ = "O" + oNum;
                    entryLineIndex_ = bufferPc;
                } else {
                    StoredProgram mem = programMemory_.get(trimmed.toUpperCase(Locale.ROOT));
                    if ((mem == null) && (oNum >= 0)) {
                        mem = programMemoryByO_.get(oNum);
                    }
                    if (mem == null) {
                        return false;
                    }
                    sourceLines_ = mem.lines();
                    programRevision_++;
                    indexProgramLocked(sourceLines_);
                    selectedProgramId_ = mem.id();
                    entryLineIndex_ = 0;
                }
            }
            captureRetainedFromLiveLocked();
            runPreAnalysisLocked();
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            resetWorkpieceLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public boolean runProgram(String target) {
        if ((target != null) && !target.isBlank()) {
            if (!selectProgram(target)) {
                return false;
            }
        }
        return play();
    }

    public JsonObject executeProgram(String target) {
        boolean explicitTarget = (target != null) && !target.isBlank();
        if (explicitTarget) {
            if (!selectProgram(target)) {
                throw new IllegalArgumentException("Program not found: " + target);
            }
        }
        synchronized (lock_) {
            stopPlaybackLocked();
            if (!explicitTarget && (liveCursor_.ended
                    || (liveCursor_.state.status() == MachineState.ControllerStatus.END))) {
                captureRetainedFromLiveLocked();
            }
            if (!sourceLines_.isEmpty() && (analyzedRetainedRevision_ != retainedRevision_)) {
                runPreAnalysisLocked();
            }
            if (analyzedEndState_ != null) {
                MachineState next = analyzedEndState_.copy();
                next.setTotalLines(sourceLines_.size());
                liveCursor_ = new ExecutionCursor(next);
                liveCursor_.activeLines = sourceLines_;
                liveCursor_.activeNIndex = nNumberIndex_;
                liveCursor_.pc = sourceLines_.size();
                liveCursor_.stepCount = analyzedSteps_.size();
                liveCursor_.lastStepRecord = analyzedSteps_.isEmpty() ? null : analyzedSteps_.get(analyzedSteps_.size() - 1);
                syncWorkpieceToTimeLocked(totalAnalyzedDurationSec_);
                activeSegmentHint_ = analyzedSegments_.isEmpty() ? -1 : (analyzedSegments_.size() - 1);
            } else {
                liveCursor_ = newEntryCursorLocked(template_);
            }
            JsonObject result = analyze();
            result.addProperty("selectedProgram", (selectedProgramId_ != null) ? selectedProgramId_ : "");
            result.add("state", liveCursor_.state.toJsonObject());
            if (workpiece_ != null) {
                result.add("workpiece", workpiece_.toSummaryJsonObject());
            }
            return result;
        }
    }

    public JsonObject analyze() {
        synchronized (lock_) {
            return analyzedSummary_.deepCopy();
        }
    }

    public JsonObject getSummary() {
        synchronized (lock_) {
            return analyzedSummary_.deepCopy();
        }
    }

    public JsonObject getProgramInfo() {
        synchronized (lock_) {
            JsonObject info = new JsonObject();
            info.addProperty("loaded", !sourceLines_.isEmpty());
            info.addProperty("lineCount", nativeLines_.size());
            info.addProperty("format", nativeFormat_.id());
            info.addProperty("formatName", nativeFormat_.displayName());
            info.addProperty("nativeExecution", true);
            info.add("coordinateSystem", coordSystem_.toJsonObject());
            info.addProperty("segmentCount", analyzedSegments_.size());
            info.addProperty("diagnosticCount", analyzedDiagnostics_.size());
            info.addProperty("durationSec", totalAnalyzedDurationSec_);
            info.addProperty("templateId", template_.id());
            info.addProperty("selectedProgram", (selectedProgramId_ != null) ? selectedProgramId_ : "");
            info.addProperty("entryLine", entryLineIndex_ + 1);
            return info;
        }
    }

    public List<String> getSourceLines(int startLine, int count) {
        synchronized (lock_) {
            return sliceLines(nativeLines_, startLine, count);
        }
    }

    public List<String> getActiveSourceLines(int startLine, int count) {
        synchronized (lock_) {
            List<String> lines = liveCursor_.inMemoryProgram
                    ? ((liveCursor_.activeLines != null) && !liveCursor_.activeLines.isEmpty()
                            ? liveCursor_.activeLines : nativeLines_)
                    : nativeLines_;
            return sliceLines(lines, startLine, count);
        }
    }

    public List<String> getProgramLines(String programId, int programNumber, String source,
            int startLine, int count) {
        synchronized (lock_) {
            ResolvedProgramLines resolved = resolveLinesForContextLocked(programId, programNumber, source);
            return sliceLines(resolved.lines(), startLine, count);
        }
    }

    private static List<String> sliceLines(List<String> lines, int startLine, int count) {
        if ((lines == null) || lines.isEmpty()) {
            return List.of();
        }
        int from = Math.max(0, Math.min(lines.size(), startLine - 1));
        int to = Math.max(from, Math.min(lines.size(), from + Math.max(0, count)));
        return new ArrayList<>(lines.subList(from, to));
    }

    private ResolvedProgramLines resolveLinesForContextLocked(String programId, int programNumber, String source) {
        if ("MEMORY".equalsIgnoreCase(source)) {
            StoredProgram mem = null;
            if ((programId != null) && !programId.isBlank()) {
                mem = programMemory_.get(programId.trim().toUpperCase(Locale.ROOT));
            }
            if ((mem == null) && (programNumber >= 0)) {
                mem = programMemoryByO_.get(programNumber);
            }
            if (mem != null) {
                return new ResolvedProgramLines(mem.lines(), mem.nIndex(), true);
            }
        }
        return new ResolvedProgramLines(nativeLines_, nNumberIndex_, false);
    }

    private int resolveDisplayLineLocked(ExecutionCursor cursor, int execLineIdx) {
        if (!cursor.inMemoryProgram && (execToNativeLine_ != null)
                && (execLineIdx >= 0) && (execLineIdx < execToNativeLine_.length) && !nativeLines_.isEmpty()) {
            return Math.max(1, Math.min(nativeLines_.size(), execToNativeLine_[execLineIdx]));
        }
        return execLineIdx + 1;
    }

    private String resolveDisplayRawLineLocked(ExecutionCursor cursor, int execLineIdx) {
        if (!cursor.inMemoryProgram && (execToNativeLine_ != null) && !nativeLines_.isEmpty()) {
            int disp = resolveDisplayLineLocked(cursor, execLineIdx);
            return nativeLines_.get(disp - 1);
        }
        if ((execLineIdx >= 0) && (execLineIdx < cursor.activeLines.size())) {
            return cursor.activeLines.get(execLineIdx);
        }
        return "";
    }

    private void addDiagnosticLocked(ExecutionCursor cursor, int lineNumber,
            GCodeDiagnostic.Severity severity, String code, String message, String rawLine) {
        String pid = cursor.state.activeProgramId();
        int pnum = cursor.state.currentProgramNumber();
        String src = cursor.inMemoryProgram ? "MEMORY" : "BUFFER";
        cursor.diagnostics.add(new GCodeDiagnostic(lineNumber, severity, code, message, rawLine, pid, pnum, src));
    }

    public JsonObject buildAutoStockConfig() {
        JsonObject cfg = new JsonObject();
        synchronized (lock_) {
            if (importedStockBounds_ != null) {
                cfg.addProperty("shape", "BOX");
                cfg.addProperty("resolution", WorkpieceModel.DEFAULT_MILL_RES);
                cfg.addProperty("minX", importedStockBounds_.minX());
                cfg.addProperty("maxX", importedStockBounds_.maxX());
                cfg.addProperty("minY", importedStockBounds_.minY());
                cfg.addProperty("maxY", importedStockBounds_.maxY());
                cfg.addProperty("minZ", importedStockBounds_.minZ());
                cfg.addProperty("maxZ", importedStockBounds_.maxZ());
                return cfg;
            }
        }
        GCodeTemplate tpl = template_;
        if (tpl.machineType() == GCodeTemplate.MachineType.LATHE) {
            cfg.addProperty("shape", "CYLINDER");
            cfg.addProperty("minZ", -80.0d);
            cfg.addProperty("maxZ", 0.0d);
            cfg.addProperty("diameter", 50.0d);
            cfg.addProperty("resolution", 160);
            return cfg;
        }
        if (tpl.machineType() == GCodeTemplate.MachineType.PLOTTER) {
            cfg.addProperty("shape", "BOX");
            cfg.addProperty("resolution", WorkpieceModel.DEFAULT_MILL_RES);
            cfg.addProperty("minX", 0.0d);
            cfg.addProperty("maxX", 100.0d);
            cfg.addProperty("minY", 0.0d);
            cfg.addProperty("maxY", 100.0d);
            cfg.addProperty("minZ", -5.0d);
            cfg.addProperty("maxZ", 0.0d);
            return cfg;
        }
        if (tpl.machineType() == GCodeTemplate.MachineType.PLASMA) {
            cfg.addProperty("shape", "BOX");
            cfg.addProperty("resolution", WorkpieceModel.DEFAULT_MILL_RES);
            cfg.addProperty("minX", 0.0d);
            cfg.addProperty("maxX", 120.0d);
            cfg.addProperty("minY", 0.0d);
            cfg.addProperty("maxY", 120.0d);
            cfg.addProperty("minZ", -10.0d);
            cfg.addProperty("maxZ", 0.0d);
            return cfg;
        }
        if (tpl.machineType() == GCodeTemplate.MachineType.WIRE_EDM) {
            cfg.addProperty("shape", "BOX");
            cfg.addProperty("resolution", WorkpieceModel.DEFAULT_MILL_RES);
            cfg.addProperty("minX", -10.0d);
            cfg.addProperty("maxX", 80.0d);
            cfg.addProperty("minY", -10.0d);
            cfg.addProperty("maxY", 80.0d);
            cfg.addProperty("minZ", -20.0d);
            cfg.addProperty("maxZ", 0.0d);
            return cfg;
        }
        synchronized (lock_) {
            cfg.addProperty("shape", "BOX");
            cfg.addProperty("resolution", WorkpieceModel.DEFAULT_MILL_RES);
            JsonObject bounds = analyzedSummary_.has("cuttingBounds")
                    && analyzedSummary_.getAsJsonObject("cuttingBounds").get("valid").getAsBoolean()
                    ? analyzedSummary_.getAsJsonObject("cuttingBounds")
                    : (analyzedSummary_.has("bounds")
                            && analyzedSummary_.getAsJsonObject("bounds").get("valid").getAsBoolean()
                            ? analyzedSummary_.getAsJsonObject("bounds") : null);
            if (bounds != null) {
                JsonObject min = bounds.getAsJsonObject("min");
                JsonObject max = bounds.getAsJsonObject("max");
                double minX = min.get("x").getAsDouble() - 15.0d;
                double maxX = max.get("x").getAsDouble() + 15.0d;
                double minY = min.get("y").getAsDouble() - 15.0d;
                double maxY = max.get("y").getAsDouble() + 15.0d;
                if (maxX - minX < 40.0d) {
                    double cx = (minX + maxX) * 0.5d;
                    minX = cx - 25.0d;
                    maxX = cx + 25.0d;
                }
                if (maxY - minY < 40.0d) {
                    double cy = (minY + maxY) * 0.5d;
                    minY = cy - 25.0d;
                    maxY = cy + 25.0d;
                }
                double maxZ = Math.max(0.0d, Math.min(20.0d, max.get("z").getAsDouble()));
                double minZ = Math.min(maxZ - 15.0d, min.get("z").getAsDouble() - 10.0d);
                cfg.addProperty("minX", minX);
                cfg.addProperty("maxX", maxX);
                cfg.addProperty("minY", minY);
                cfg.addProperty("maxY", maxY);
                cfg.addProperty("minZ", minZ);
                cfg.addProperty("maxZ", maxZ);
            } else {
                cfg.addProperty("width", 100.0d);
                cfg.addProperty("depth", 80.0d);
                cfg.addProperty("height", 20.0d);
                cfg.addProperty("origin", "TOP_CENTER");
            }
            return cfg;
        }
    }

    public static String sampleProgramFor(GCodeTemplate template) {
        if (template == null) {
            return "";
        }
        if (template.dialect() == GCodeTemplate.Dialect.BIESSE) {
            return String.join("\n",
                    "BEGIN ID CID3",
                    "\tREL=5.0",
                    "END ID",
                    "BEGIN MAINDATA",
                    "\tLPX=800",
                    "\tLPY=400",
                    "\tLPZ=19",
                    "END MAINDATA",
                    "BEGIN MACRO",
                    "\tNAME=BG",
                    "\tPARAM,NAME=X,VALUE=100",
                    "\tPARAM,NAME=Y,VALUE=200",
                    "\tPARAM,NAME=DP,VALUE=12",
                    "\tPARAM,NAME=TNM,VALUE=\"T102\"",
                    "END MACRO",
                    "BEGIN MACRO",
                    "\tNAME=ROUT",
                    "\tPARAM,NAME=DP,VALUE=6",
                    "\tPARAM,NAME=WSP,VALUE=8000",
                    "\tPARAM,NAME=TNM,VALUE=\"T101\"",
                    "END MACRO",
                    "BEGIN MACRO",
                    "\tNAME=START_POINT",
                    "\tPARAM,NAME=X,VALUE=200",
                    "\tPARAM,NAME=Y,VALUE=80",
                    "END MACRO",
                    "BEGIN MACRO",
                    "\tNAME=LINE_EP",
                    "\tPARAM,NAME=XE,VALUE=650",
                    "\tPARAM,NAME=YE,VALUE=80",
                    "END MACRO",
                    "BEGIN MACRO",
                    "\tNAME=LINE_EP",
                    "\tPARAM,NAME=XE,VALUE=650",
                    "\tPARAM,NAME=YE,VALUE=320",
                    "END MACRO",
                    "BEGIN MACRO",
                    "\tNAME=ENDPATH",
                    "END MACRO");
        }
        if (template.dialect() == GCodeTemplate.Dialect.SCM) {
            return String.join("\n",
                    "H DX=800 DY=400 DZ=19 -A C=0 T=0 R=1",
                    "; Sample SCM Xilog panel program",
                    "XB X=100 Y=200 Z=12 D=8 T=102",
                    "G0 X=200 Y=80 Z=6 T=101 S=18000",
                    "G1 X=650 Y=80 V=8",
                    "G1 X=650 Y=320 V=8",
                    "G1 X=200 Y=320 V=8",
                    "G1 X=200 Y=80 V=8");
        }
        if (template.dialect() == GCodeTemplate.Dialect.HOMAG) {
            return String.join("\n",
                    "%HOMAG_PANEL_01",
                    "// Sample HOMAG panel routing and drilling",
                    "G21 G90 G17 G54",
                    "T101 M6",
                    "M3 S18000",
                    "G0 X=50 Y=50 Z=20",
                    "G1 Z=-6 F3000",
                    "G1 X=450 Y=50 F8000",
                    "G1 X=450 Y=250",
                    "G1 X=50 Y=250",
                    "G1 X=50 Y=50",
                    "G0 Z=20",
                    "T102 M6",
                    "G0 X=120 Y=150 Z=20",
                    "G1 Z=-12 F3000",
                    "G0 Z=20",
                    "G0 X=380 Y=150 Z=20",
                    "G1 Z=-12 F3000",
                    "G0 Z=20",
                    "M5",
                    "M30");
        }
        return switch (template.machineType()) {
            case LATHE -> String.join("\n",
                    "G21 G90 G18",
                    "T1 M3 S1200",
                    "G0 X52 Z2",
                    "G0 X42 Z2",
                    "G1 Z-35 F200",
                    "G1 X52 Z-35",
                    "G0 Z2",
                    "G0 X32",
                    "G1 Z-25 F180",
                    "G1 X42 Z-25",
                    "G0 X55 Z10",
                    "M5",
                    "M30");
            case PRINTER_3D -> String.join("\n",
                    "M104 S205",
                    "M140 S60",
                    "M109 S205",
                    "G28",
                    "G92 E0",
                    "M82",
                    "G1 X20 Y20 Z0.2 F1800",
                    "G1 X80 Y20 E4.0 F1200",
                    "G1 X80 Y80 E8.0",
                    "G1 X20 Y80 E12.0",
                    "G1 X20 Y20 E16.0",
                    "M106 S200",
                    "G1 Z0.4 F600",
                    "G1 X80 Y20 E20.0 F1200",
                    "G1 X80 Y80 E24.0",
                    "M107",
                    "M84");
            case LASER -> String.join("\n",
                    "G21 G90 G17",
                    "G0 X10 Y10 Z0",
                    "M3 S800",
                    "G1 X70 Y10 F1200",
                    "G1 X70 Y70",
                    "G1 X10 Y70",
                    "G1 X10 Y10",
                    "G0 X40 Y20",
                    "G2 X40 Y60 I0 J20",
                    "G2 X40 Y20 I0 J-20",
                    "M5",
                    "G0 X0 Y0",
                    "M30");
            case PLASMA -> String.join("\n",
                    "G21 G90 G17",
                    "T1",
                    "G0 X15 Y15 Z10",
                    "G0 Z0",
                    "M3",
                    "G1 Z-3 F600",
                    "G1 X95 Y15 F2500",
                    "G1 X95 Y85",
                    "G1 X15 Y85",
                    "G1 X15 Y15",
                    "M5",
                    "G0 Z15",
                    "G0 X55 Y35",
                    "M3",
                    "G1 Z-3 F600",
                    "G2 X55 Y35 I0 J15 F2200",
                    "M5",
                    "G0 Z20",
                    "M30");
            case PLOTTER -> String.join("\n",
                    "G21 G90 G17",
                    "T1",
                    "G0 X10 Y10 Z3",
                    "G1 Z-1 F800",
                    "G1 X80 Y10 F2000",
                    "G1 X80 Y70",
                    "G1 X10 Y70",
                    "G1 X10 Y10",
                    "G0 Z3",
                    "G0 X45 Y25",
                    "G1 Z-1 F800",
                    "G3 X45 Y25 I0 J15 F1800",
                    "G0 Z3",
                    "G0 X0 Y0",
                    "M30");
            case WIRE_EDM -> String.join("\n",
                    "G21 G90 G17",
                    "G0 X0 Y0 Z0",
                    "G1 Z-5 F200",
                    "G1 X10 Y10 F120",
                    "G1 X60 Y10",
                    "G1 X60 Y50",
                    "G1 X10 Y50",
                    "G1 X10 Y10",
                    "G0 X0 Y0",
                    "M30");
            default -> {
                if ("pcb-mill".equals(template.id())) {
                    yield String.join("\n",
                            "G21 G90 G17",
                            "T1",
                            "M3 S10000",
                            "G0 X10 Y10 Z0",
                            "G1 Z-0.2 F120",
                            "G1 X55 Y10 F240",
                            "G1 X55 Y40",
                            "G1 X10 Y40",
                            "G1 X10 Y10",
                            "G0 Z0",
                            "G0 X25 Y25",
                            "G1 Z-1.6 F100",
                            "G0 Z0",
                            "M5",
                            "M30");
                }
                if (template.enableMacros()) {
                    yield String.join("\n",
                            "O1000",
                            "G21 G90 G17 G54",
                            "#100 = 0",
                            "T1 M6 M3 S10000",
                            "WHILE [#100 LT 2] DO1",
                            "G65 P9000 X[10 + #100 * 30] Y10 Z-4",
                            "#100 = [#100 + 1]",
                            "END1",
                            "G0 Z15",
                            "M5",
                            "M30",
                            "O9000",
                            "G0 X#24 Y#25 Z5",
                            "G1 Z#26 F300",
                            "G1 X[#24 + 20] Y#25 F600",
                            "G1 X[#24 + 20] Y[#25 + 20]",
                            "G1 X#24 Y[#25 + 20]",
                            "G1 X#24 Y#25",
                            "G0 Z5",
                            "M99");
                }
                if (template.dialect() == GCodeTemplate.Dialect.GRBL) {
                    yield String.join("\n",
                            "G21 G90 G17",
                            "M3 S8000",
                            "G0 X10 Y10 Z0",
                            "G1 Z-4 F300",
                            "G1 X60 Y10 F600",
                            "G1 X60 Y50",
                            "G1 X10 Y50",
                            "G1 X10 Y10",
                            "G0 Z0",
                            "G0 X35 Y30",
                            "G1 Z-5 F250",
                            "G2 X35 Y30 I0 J-10 F500",
                            "G0 Z0",
                            "M5",
                            "M30");
                }
                yield String.join("\n",
                        "G21 G90 G17 G54",
                        "T1 M6",
                        "M3 S10000",
                        "G0 X10 Y10 Z5",
                        "G1 Z-4 F300",
                        "G1 X60 Y10 F600",
                        "G1 X60 Y50",
                        "G1 X10 Y50",
                        "G1 X10 Y10",
                        "G0 Z5",
                        "G0 X35 Y30",
                        "G1 Z-5 F250",
                        "G3 X35 Y30 I0 J10 F500",
                        "G0 Z10",
                        "G81 X20 Y20 Z-8 R2 F200",
                        "G80",
                        "M5",
                        "M30");
            }
        };
    }

    public MachineState getStateSnapshot() {
        synchronized (lock_) {
            return liveCursor_.state.copy();
        }
    }

    public List<ToolpathSegment> getActiveSegments() {
        synchronized (lock_) {
            return !sourceLines_.isEmpty()
                    ? analyzedSegments_
                    : Collections.unmodifiableList(new ArrayList<>(liveCursor_.segments));
        }
    }

    public JsonArray getSegmentsJson(int offset, int limit, boolean flattenArcs) {
        synchronized (lock_) {
            List<ToolpathSegment> list = !sourceLines_.isEmpty() ? analyzedSegments_ : liveCursor_.segments;
            int from = Math.max(0, Math.min(list.size(), offset));
            int max = (limit <= 0) ? list.size() : Math.min(list.size(), from + limit);
            double tol = template_.arcSegmentToleranceMm();
            JsonArray arr = new JsonArray();
            for (int i = from; i < max; i++) {
                arr.add(list.get(i).toJsonObject(flattenArcs, tol));
            }
            return arr;
        }
    }

    public JsonArray getDiagnosticsJson(int offset, int limit) {
        synchronized (lock_) {
            List<GCodeDiagnostic> list = !sourceLines_.isEmpty() ? analyzedDiagnostics_ : liveCursor_.diagnostics;
            int from = Math.max(0, Math.min(list.size(), offset));
            int max = (limit <= 0) ? list.size() : Math.min(list.size(), from + limit);
            JsonArray arr = new JsonArray();
            for (int i = from; i < max; i++) {
                arr.add(list.get(i).toJsonObject());
            }
            return arr;
        }
    }

    public String exportDiagnosticsText() {
        synchronized (lock_) {
            List<GCodeDiagnostic> list = !sourceLines_.isEmpty() ? analyzedDiagnostics_ : liveCursor_.diagnostics;
            if (list.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (GCodeDiagnostic d : list) {
                if (!d.programId().isEmpty()) {
                    sb.append('[').append(d.programId()).append("] ");
                }
                sb.append('L').append(d.lineNumber())
                        .append(" [").append(d.severity().name()).append("]");
                if (!d.code().isEmpty()) {
                    sb.append(" [").append(d.code()).append("]");
                }
                sb.append(' ').append(d.message());
                if (!d.rawLine().isEmpty()) {
                    sb.append("  |  ").append(d.rawLine());
                }
                sb.append('\n');
            }
            return sb.toString();
        }
    }

    public String exportDiagnosticsCsv() {
        synchronized (lock_) {
            List<GCodeDiagnostic> list = !sourceLines_.isEmpty() ? analyzedDiagnostics_ : liveCursor_.diagnostics;
            StringBuilder sb = new StringBuilder();
            sb.append("line,severity,code,source,programId,message,raw\n");
            for (GCodeDiagnostic d : list) {
                sb.append(d.lineNumber()).append(',')
                        .append(csvEscape(d.severity().name())).append(',')
                        .append(csvEscape(d.code())).append(',')
                        .append(csvEscape(d.programSource())).append(',')
                        .append(csvEscape(d.programId())).append(',')
                        .append(csvEscape(d.message())).append(',')
                        .append(csvEscape(d.rawLine())).append('\n');
            }
            return sb.toString();
        }
    }

    public String exportDiagnosticsJson() {
        return getDiagnosticsJson(0, Integer.MAX_VALUE).toString();
    }

    private static String csvEscape(String s) {
        if ((s == null) || s.isEmpty()) {
            return "";
        }
        if ((s.indexOf(',') >= 0) || (s.indexOf('"') >= 0) || (s.indexOf('\n') >= 0) || (s.indexOf('\r') >= 0)) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public int activeSegmentIndex() {
        synchronized (lock_) {
            return activeSegmentHint_;
        }
    }

    public double totalDurationSec() {
        synchronized (lock_) {
            return totalAnalyzedDurationSec_;
        }
    }

    public double progress() {
        synchronized (lock_) {
            if (totalAnalyzedDurationSec_ <= 1e-9d) {
                return 0.0d;
            }
            return Math.max(0.0d, Math.min(1.0d, liveCursor_.state.elapsedTimeSec() / totalAnalyzedDurationSec_));
        }
    }

    public MachineState step() {
        return step(1);
    }

    public MachineState step(int count) {
        int steps = Math.max(1, count);
        MachineState snapshot;
        List<ToolpathSegment> newlyExecuted = new ArrayList<>();
        boolean completedNow = false;
        Integer alarmCode = null;
        String alarmMessage = null;

        synchronized (lock_) {
            if (sourceLines_.isEmpty()) {
                return liveCursor_.state.copy();
            }
            if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                return liveCursor_.state.copy();
            }
            int executed = 0;
            while ((executed < steps) && !liveCursor_.ended && (liveCursor_.pc < liveCursor_.activeLines.size())) {
                if (checkLiveMacroLimitLocked(liveCursor_)) {
                    alarmCode = liveCursor_.state.alarmCode();
                    alarmMessage = liveCursor_.state.alarmMessage();
                    break;
                }
                int beforeSeg = liveCursor_.segments.size();
                liveCursor_.stopRequested = false;
                liveCursor_.stopReason = "";
                StepRecord rec = executeTrackedStepLocked(liveCursor_);
                for (int i = beforeSeg; i < liveCursor_.segments.size(); i++) {
                    newlyExecuted.add(liveCursor_.segments.get(i));
                }
                if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                    alarmCode = liveCursor_.state.alarmCode();
                    alarmMessage = liveCursor_.state.alarmMessage();
                    break;
                }
                if (rec != null) {
                    liveCursor_.lastStepRecord = rec;
                    executed++;
                    if (liveCursor_.stopRequested) {
                        liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
                        liveCursor_.state.setPauseReason(liveCursor_.stopReason);
                        break;
                    }
                }
            }
            if ((liveCursor_.ended || (liveCursor_.pc >= liveCursor_.activeLines.size()))
                    && (liveCursor_.state.status() != MachineState.ControllerStatus.ALARM)) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.END);
                completedNow = true;
            } else if ((liveCursor_.state.status() == MachineState.ControllerStatus.IDLE) && !liveCursor_.ended) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
            }
            updateActiveSegmentHintLocked(liveCursor_.state.elapsedTimeSec());
            syncStopPointIndexLocked(liveCursor_.state.elapsedTimeSec(), liveCursor_.state.elapsedTimeSec() <= 1e-9d);
            syncWorkpieceToTimeLocked(liveCursor_.state.elapsedTimeSec());
            snapshot = liveCursor_.state.copy();
        }

        for (ToolpathSegment seg : newlyExecuted) {
            listener_.onSegmentExecuted(seg);
        }
        listener_.onStateChanged(snapshot);
        if (alarmCode != null) {
            listener_.onAlarm(alarmCode, alarmMessage);
        }
        if (completedNow) {
            listener_.onComplete(getSummary());
        }
        return snapshot;
    }

    public MachineState stepBack() {
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (sourceLines_.isEmpty() || (liveCursor_.stepCount <= 0)) {
                liveCursor_ = newEntryCursorLocked(template_);
                activeSegmentHint_ = -1;
                resetWorkpieceLocked();
                snapshot = liveCursor_.state.copy();
            } else {
                int targetSteps = liveCursor_.stepCount - 1;
                liveCursor_ = newEntryCursorLocked(template_);
                while ((liveCursor_.stepCount < targetSteps) && !liveCursor_.ended
                        && (liveCursor_.pc < liveCursor_.activeLines.size())) {
                    if (checkLiveMacroLimitLocked(liveCursor_)) {
                        break;
                    }
                    StepRecord rec = executeTrackedStepLocked(liveCursor_);
                    if (rec != null) {
                        liveCursor_.lastStepRecord = rec;
                    }
                    if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                        break;
                    }
                }
                if (targetSteps > 0) {
                    liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
                }
                updateActiveSegmentHintLocked(liveCursor_.state.elapsedTimeSec());
                resetWorkpieceLocked();
                syncWorkpieceToTimeLocked(liveCursor_.state.elapsedTimeSec());
                snapshot = liveCursor_.state.copy();
            }
        }
        listener_.onStateChanged(snapshot);
        return snapshot;
    }

    public MachineState stepToLine(int targetLine) {
        int line = Math.max(1, targetLine);
        MachineState snapshot;
        List<ToolpathSegment> newlyExecuted = new ArrayList<>();
        boolean completedNow = false;
        Integer alarmCode = null;
        String alarmMessage = null;

        synchronized (lock_) {
            if (sourceLines_.isEmpty()) {
                return liveCursor_.state.copy();
            }
            if (execToNativeLine_ != null) {
                if (liveCursor_.state.currentLine() > line) {
                    liveCursor_ = newEntryCursorLocked(template_);
                    resetWorkpieceLocked();
                }
                while (!liveCursor_.ended && (liveCursor_.pc < liveCursor_.activeLines.size())) {
                    if (checkLiveMacroLimitLocked(liveCursor_)) {
                        alarmCode = liveCursor_.state.alarmCode();
                        alarmMessage = liveCursor_.state.alarmMessage();
                        break;
                    }
                    int nextNative = resolveDisplayLineLocked(liveCursor_, liveCursor_.pc);
                    if (nextNative > line) {
                        break;
                    }
                    int beforeSeg = liveCursor_.segments.size();
                    StepRecord rec = executeTrackedStepLocked(liveCursor_);
                    if (rec != null) {
                        liveCursor_.lastStepRecord = rec;
                    }
                    for (int i = beforeSeg; i < liveCursor_.segments.size(); i++) {
                        newlyExecuted.add(liveCursor_.segments.get(i));
                    }
                    if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                        alarmCode = liveCursor_.state.alarmCode();
                        alarmMessage = liveCursor_.state.alarmMessage();
                        break;
                    }
                }
            } else {
                if ((line - 1) < liveCursor_.pc) {
                    liveCursor_ = newEntryCursorLocked(template_);
                    resetWorkpieceLocked();
                }
                while (!liveCursor_.ended && (liveCursor_.pc < Math.min(line, liveCursor_.activeLines.size()))) {
                    if (checkLiveMacroLimitLocked(liveCursor_)) {
                        alarmCode = liveCursor_.state.alarmCode();
                        alarmMessage = liveCursor_.state.alarmMessage();
                        break;
                    }
                    int beforeSeg = liveCursor_.segments.size();
                    StepRecord rec = executeTrackedStepLocked(liveCursor_);
                    if (rec != null) {
                        liveCursor_.lastStepRecord = rec;
                    }
                    for (int i = beforeSeg; i < liveCursor_.segments.size(); i++) {
                        newlyExecuted.add(liveCursor_.segments.get(i));
                    }
                    if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                        alarmCode = liveCursor_.state.alarmCode();
                        alarmMessage = liveCursor_.state.alarmMessage();
                        break;
                    }
                }
            }
            if ((liveCursor_.ended || (liveCursor_.pc >= liveCursor_.activeLines.size()))
                    && (liveCursor_.state.status() != MachineState.ControllerStatus.ALARM)) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.END);
                completedNow = true;
            }
            updateActiveSegmentHintLocked(liveCursor_.state.elapsedTimeSec());
            syncWorkpieceToTimeLocked(liveCursor_.state.elapsedTimeSec());
            snapshot = liveCursor_.state.copy();
        }

        for (ToolpathSegment seg : newlyExecuted) {
            listener_.onSegmentExecuted(seg);
        }
        listener_.onStateChanged(snapshot);
        if (alarmCode != null) {
            listener_.onAlarm(alarmCode, alarmMessage);
        }
        if (completedNow) {
            listener_.onComplete(getSummary());
        }
        return snapshot;
    }

    public MachineState seekTime(double seconds) {
        if (!Double.isFinite(seconds)) {
            return getStateSnapshot();
        }
        MachineState snapshot;
        synchronized (lock_) {
            stopPlaybackLocked();
            if (!sourceLines_.isEmpty() && (analyzedRetainedRevision_ != retainedRevision_)) {
                runPreAnalysisLocked();
            }
            if (analyzedSegments_.isEmpty()) {
                if ((seconds > 0.0d || totalAnalyzedDurationSec_ <= 1e-9d) && (analyzedEndState_ != null) && !sourceLines_.isEmpty()) {
                    MachineState next = analyzedEndState_.copy();
                    next.setTotalLines(nativeLines_.size());
                    next.setSourceFormat(nativeFormat_.id());
                    liveCursor_ = new ExecutionCursor(next);
                    liveCursor_.activeLines = sourceLines_;
                    liveCursor_.activeNIndex = nNumberIndex_;
                    liveCursor_.pc = sourceLines_.size();
                    liveCursor_.stepCount = analyzedSteps_.size();
                    liveCursor_.lastStepRecord = analyzedSteps_.isEmpty() ? null : analyzedSteps_.get(analyzedSteps_.size() - 1);
                } else {
                    liveCursor_ = newEntryCursorLocked(template_);
                }
                activeSegmentHint_ = -1;
                resetWorkpieceLocked();
                snapshot = liveCursor_.state.copy();
            } else {
                double target = Math.max(0.0d, Math.min(totalAnalyzedDurationSec_, seconds));
                applyAnalyzedTimeLocked(target);
                syncStopPointIndexLocked(target, target <= 1e-9d);
                syncWorkpieceToTimeLocked(target);
                if (target >= totalAnalyzedDurationSec_ - 1e-9d) {
                    liveCursor_.state.setStatus(MachineState.ControllerStatus.END);
                } else if (target <= 1e-9d) {
                    liveCursor_.state.setStatus(MachineState.ControllerStatus.IDLE);
                } else {
                    liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
                }
                snapshot = liveCursor_.state.copy();
            }
        }
        listener_.onStateChanged(snapshot);
        return snapshot;
    }

    public MachineState seekProgress(double ratio) {
        if (!Double.isFinite(ratio)) {
            return getStateSnapshot();
        }
        double clamped = Math.max(0.0d, Math.min(1.0d, ratio));
        double total;
        synchronized (lock_) {
            total = totalAnalyzedDurationSec_;
        }
        return seekTime(clamped * total);
    }

    private boolean executeSingleBlockPlay() {
        synchronized (lock_) {
            if (closed_ || sourceLines_.isEmpty()) {
                return false;
            }
            if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                return false;
            }
            if (liveCursor_.ended || (liveCursor_.state.status() == MachineState.ControllerStatus.END)) {
                captureRetainedFromLiveLocked();
                if (!sourceLines_.isEmpty()) {
                    runPreAnalysisLocked();
                }
                liveCursor_ = newEntryCursorLocked(template_);
                activeSegmentHint_ = -1;
                syncStopPointIndexLocked(0.0d, true);
                resetWorkpieceLocked();
            } else if ((liveCursor_.state.elapsedTimeSec() <= 1e-9d)
                    && !sourceLines_.isEmpty()
                    && (analyzedRetainedRevision_ != retainedRevision_)) {
                runPreAnalysisLocked();
                liveCursor_ = newEntryCursorLocked(template_);
                activeSegmentHint_ = -1;
                syncStopPointIndexLocked(0.0d, true);
                resetWorkpieceLocked();
            }
        }
        MachineState after = step(1);
        if ((after.status() == MachineState.ControllerStatus.PAUSE) && after.pauseReason().isEmpty()) {
            MachineState snapshot;
            synchronized (lock_) {
                if ((liveCursor_.state.status() == MachineState.ControllerStatus.PAUSE)
                        && liveCursor_.state.pauseReason().isEmpty()) {
                    liveCursor_.state.setPauseReason("SBK");
                }
                snapshot = liveCursor_.state.copy();
            }
            listener_.onStateChanged(snapshot);
        }
        return true;
    }

    public boolean play() {
        boolean singleBlock;
        synchronized (lock_) {
            singleBlock = optionalSwitches_.singleBlock();
        }
        if (singleBlock) {
            return executeSingleBlockPlay();
        }
        MachineState snapshot;
        synchronized (lock_) {
            if (closed_) {
                return false;
            }
            if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                return false;
            }
            if ((liveCursor_.state.status() == MachineState.ControllerStatus.END)
                    || (totalAnalyzedDurationSec_ > 1e-9d
                            && liveCursor_.state.elapsedTimeSec() >= totalAnalyzedDurationSec_ - 1e-9d)) {
                captureRetainedFromLiveLocked();
                if (!sourceLines_.isEmpty()) {
                    runPreAnalysisLocked();
                }
                if (analyzedSegments_.isEmpty()) {
                    return false;
                }
                applyAnalyzedTimeLocked(0.0d);
                syncStopPointIndexLocked(0.0d, true);
            } else if ((liveCursor_.state.elapsedTimeSec() <= 1e-9d)
                    && !sourceLines_.isEmpty()
                    && (analyzedRetainedRevision_ != retainedRevision_)) {
                runPreAnalysisLocked();
                if (analyzedSegments_.isEmpty()) {
                    return false;
                }
                applyAnalyzedTimeLocked(0.0d);
                syncStopPointIndexLocked(0.0d, true);
            }
            if (analyzedSegments_.isEmpty()) {
                return false;
            }
            liveCursor_.state.setStatus(MachineState.ControllerStatus.RUN);
            playing_ = true;
            lastTickNanos_ = System.nanoTime();
            startPlaybackTaskLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public void pause() {
        MachineState snapshot;
        synchronized (lock_) {
            playing_ = false;
            stopPlaybackLocked();
            if (liveCursor_.state.status() == MachineState.ControllerStatus.RUN) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
            }
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public boolean resume() {
        boolean singleBlock;
        synchronized (lock_) {
            singleBlock = optionalSwitches_.singleBlock();
        }
        if (singleBlock) {
            return executeSingleBlockPlay();
        }
        MachineState snapshot;
        synchronized (lock_) {
            if (closed_ || analyzedSegments_.isEmpty()) {
                return false;
            }
            if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                return false;
            }
            liveCursor_.state.setStatus(MachineState.ControllerStatus.RUN);
            playing_ = true;
            lastTickNanos_ = System.nanoTime();
            startPlaybackTaskLocked();
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public void stop() {
        reset();
    }

    public boolean isPlaying() {
        return playing_;
    }

    public boolean setSpeedMultiplier(double multiplier) {
        if (!Double.isFinite(multiplier) || (multiplier <= 0.0d) || (multiplier > 1000.0d)) {
            return false;
        }
        speedMultiplier_ = multiplier;
        return true;
    }

    public double speedMultiplier() {
        return speedMultiplier_;
    }

    public void feedHold() {
        MachineState snapshot;
        synchronized (lock_) {
            playing_ = false;
            stopPlaybackLocked();
            if ((liveCursor_.state.status() == MachineState.ControllerStatus.RUN)
                    || (liveCursor_.state.status() == MachineState.ControllerStatus.IDLE)
                    || (liveCursor_.state.status() == MachineState.ControllerStatus.PAUSE)) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.HOLD);
            }
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void cycleStart() {
        MachineState snapshot;
        boolean shouldPlay = false;
        synchronized (lock_) {
            if ((liveCursor_.state.status() == MachineState.ControllerStatus.HOLD)
                    || (liveCursor_.state.status() == MachineState.ControllerStatus.PAUSE)) {
                if (!analyzedSegments_.isEmpty()
                        && (liveCursor_.state.elapsedTimeSec() < totalAnalyzedDurationSec_ - 1e-9d)) {
                    shouldPlay = true;
                } else {
                    liveCursor_.state.setStatus(MachineState.ControllerStatus.IDLE);
                }
            }
            snapshot = liveCursor_.state.copy();
        }
        if (shouldPlay) {
            play();
        } else {
            listener_.onStateChanged(snapshot);
        }
    }

    public void softReset() {
        MachineState snapshot;
        String resp = null;
        synchronized (lock_) {
            stopPlaybackLocked();
            captureRetainedFromLiveLocked();
            if (!sourceLines_.isEmpty()) {
                runPreAnalysisLocked();
            }
            liveCursor_ = newEntryCursorLocked(template_);
            activeSegmentHint_ = -1;
            syncStopPointIndexLocked(0.0d, true);
            resetWorkpieceLocked();
            if (template_.responseProtocol() == GCodeTemplate.ResponseProtocol.GRBL) {
                resp = "Grbl 1.1h ['$' for help]";
                pushResponseLocked(resp);
            }
            snapshot = liveCursor_.state.copy();
        }
        if (resp != null) {
            listener_.onResponse(resp);
        }
        listener_.onStateChanged(snapshot);
    }

    public String home() {
        return sendCommand(template_.responseProtocol() == GCodeTemplate.ResponseProtocol.GRBL ? "$H" : "G28");
    }

    public String unlock() {
        MachineState snapshot;
        String resp;
        synchronized (lock_) {
            liveCursor_.state.clearAlarm();
            resp = (template_.responseProtocol() == GCodeTemplate.ResponseProtocol.GRBL)
                    ? "[MSG:Caution: Unlocked]\nok"
                    : "OK";
            pushResponseLocked(resp);
            snapshot = liveCursor_.state.copy();
        }
        listener_.onResponse(resp);
        listener_.onStateChanged(snapshot);
        return resp;
    }

    public String queryRealtimeStatus() {
        synchronized (lock_) {
            return formatGrblStatus(liveCursor_.state);
        }
    }

    public String sendCommand(String line) {
        if (line == null) {
            return "";
        }
        // Handle GRBL single-char real-time commands immediately (before trim, since \u0018 <= 0x20)
        if ("\u0018".equals(line)) {
            softReset();
            return "Grbl 1.1h ['$' for help]";
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            String emptyResp = (template_.responseProtocol() == GCodeTemplate.ResponseProtocol.ISO) ? "OK" : "ok";
            pushAndNotifyResponse(emptyResp);
            return emptyResp;
        }

        if ("\\x18".equalsIgnoreCase(trimmed)) {
            softReset();
            return "Grbl 1.1h ['$' for help]";
        }
        if ("?".equals(trimmed)) {
            String st = queryRealtimeStatus();
            pushAndNotifyResponse(st);
            return st;
        }
        if ("!".equals(trimmed)) {
            feedHold();
            return "";
        }
        if ("~".equals(trimmed)) {
            cycleStart();
            return "";
        }

        // Handle GRBL '$' system commands
        if (trimmed.startsWith("$")) {
            return handleGrblSystemCommand(trimmed);
        }

        // Handle Marlin query M-codes directly for interactive responses
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (template_.responseProtocol() == GCodeTemplate.ResponseProtocol.MARLIN) {
            if (upper.startsWith("M105")) {
                MachineState s = getStateSnapshot();
                String r = String.format(Locale.ROOT, "ok T:%.1f /%.1f B:%.1f /%.1f",
                        s.hotendTempC(), s.hotendTargetC(), s.bedTempC(), s.bedTargetC());
                pushAndNotifyResponse(r);
                return r;
            }
            if (upper.startsWith("M114")) {
                MachineState s = getStateSnapshot();
                String r = String.format(Locale.ROOT,
                        "X:%.3f Y:%.3f Z:%.3f E:%.3f Count X:%.0f Y:%.0f Z:%.0f\nok",
                        s.wx(), s.wy(), s.wz(), s.e(), s.mx() * 80.0d, s.my() * 80.0d, s.mz() * 400.0d);
                pushAndNotifyResponse(r);
                return r;
            }
            if (upper.startsWith("M115")) {
                String r = "FIRMWARE_NAME:Marlin 2.1 (WebPlugins NcSim Emulator) PROTOCOL_VERSION:1.0\nok";
                pushAndNotifyResponse(r);
                return r;
            }
            if (upper.startsWith("M119")) {
                String r = "Reporting endstop status\nx_min: open\ny_min: open\nz_min: open\nok";
                pushAndNotifyResponse(r);
                return r;
            }
        }

        MachineState snapshot;
        List<ToolpathSegment> addedSegments = new ArrayList<>();
        String response;
        Integer alarmCode = null;
        String alarmMessage = null;

        synchronized (lock_) {
            if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                response = formatErrorResponse(9, "G-code locked out during alarm or jog state");
                pushResponseLocked(response);
                snapshot = liveCursor_.state.copy();
            } else {
                int beforeSeg = liveCursor_.segments.size();
                int beforeDiag = liveCursor_.diagnostics.size();
                int skipMask = effectiveBlockSkipMaskLocked();
                GCodeParser.ParsedBlock block = GCodeParser.parse(
                        liveCursor_.state.currentLine() + 1, trimmed, template_, liveCursor_.state, skipMask);
                if (block.parseError != null) {
                    addDiagnosticLocked(liveCursor_, block.lineNumber, GCodeDiagnostic.Severity.ERROR,
                            "PARSE", block.parseError, trimmed);
                    response = formatErrorResponse(20, block.parseError);
                } else if ((block.blockSkipLevel > 0) && ((skipMask & (1 << (block.blockSkipLevel - 1))) != 0)) {
                    response = formatOkResponse(block);
                } else {
                    executeBlockLocked(liveCursor_, block, false);
                    for (int i = beforeSeg; i < liveCursor_.segments.size(); i++) {
                        ToolpathSegment seg = liveCursor_.segments.get(i);
                        addedSegments.add(seg);
                        if ((workpiece_ != null) && !optionalSwitches_.machineLock()) {
                            GCodeTemplate.ToolSpec tool = liveCursor_.state.toolTable().get(seg.toolNumber());
                            boolean checkSpindle = isSpindleCheckMachine();
                            workpiece_.applySegment(seg, tool, seg.spindleOn(), checkSpindle,
                                    sceneModels_, 0.0d, 1.0d);
                        }
                    }
                    GCodeDiagnostic errorDiag = null;
                    for (int i = beforeDiag; i < liveCursor_.diagnostics.size(); i++) {
                        if (liveCursor_.diagnostics.get(i).severity() == GCodeDiagnostic.Severity.ERROR) {
                            errorDiag = liveCursor_.diagnostics.get(i);
                            break;
                        }
                    }
                    if (liveCursor_.state.status() == MachineState.ControllerStatus.ALARM) {
                        alarmCode = liveCursor_.state.alarmCode();
                        alarmMessage = liveCursor_.state.alarmMessage();
                        response = formatAlarmResponse(alarmCode, alarmMessage);
                    } else if (errorDiag != null) {
                        response = formatErrorResponse(20, errorDiag.message());
                    } else {
                        response = formatOkResponse(block);
                    }
                    captureRetainedFromLiveLocked();
                }
                pushResponseLocked(response);
                snapshot = liveCursor_.state.copy();
            }
        }

        for (ToolpathSegment seg : addedSegments) {
            listener_.onSegmentExecuted(seg);
        }
        listener_.onResponse(response);
        listener_.onStateChanged(snapshot);
        if (alarmCode != null) {
            listener_.onAlarm(alarmCode, alarmMessage);
        }
        return response;
    }

    public JsonArray sendBatch(String multiLineText) {
        JsonArray responses = new JsonArray();
        if (multiLineText == null) {
            return responses;
        }
        for (String line : splitLines(multiLineText)) {
            if (!line.trim().isEmpty()) {
                responses.add(sendCommand(line));
            }
        }
        return responses;
    }

    public int availableResponses() {
        synchronized (lock_) {
            return responseQueue_.size();
        }
    }

    public String readResponseLine() {
        synchronized (lock_) {
            return responseQueue_.pollFirst();
        }
    }

    public List<String> readAllResponses() {
        synchronized (lock_) {
            List<String> all = new ArrayList<>(responseQueue_);
            responseQueue_.clear();
            return all;
        }
    }

    public void clearResponseBuffer() {
        synchronized (lock_) {
            responseQueue_.clear();
        }
    }

    public void setVariable(int number, double value) {
        if (number == 0) {
            return;
        }
        MachineState snapshot;
        synchronized (lock_) {
            Double existing = liveCursor_.state.readVariableOrNull(number);
            if ((existing != null) && Double.isFinite(value) && (Double.compare(existing, value) == 0)) {
                return;
            }
            if ((existing == null) && !Double.isFinite(value)) {
                return;
            }
            liveCursor_.state.writeVariable(number, value);
            if ((number >= 1) && (number <= 33)) {
                if (Double.isFinite(value)) {
                    retainedState_.topLocalVariables.put(number, value);
                } else {
                    retainedState_.topLocalVariables.remove(number);
                }
            } else if (FanucVariableMap.isCommonVariable(liveCursor_.state.systemVariableProfile(), number)) {
                if (Double.isFinite(value)) {
                    retainedState_.commonVariables.put(number, value);
                } else {
                    retainedState_.commonVariables.remove(number);
                }
            } else {
                MachineState tmp = new MachineState(template_);
                retainedState_.applyTo(tmp);
                tmp.writeVariable(number, value);
                retainedState_.captureFrom(tmp, nativeVarNames_, macroVariableNames_);
            }
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public double getVariable(int number) {
        synchronized (lock_) {
            return liveCursor_.state.readVariable(number);
        }
    }

    public Map<Integer, Double> getVariables() {
        synchronized (lock_) {
            return new LinkedHashMap<>(liveCursor_.state.variables());
        }
    }

    public JsonObject getVariableStateJson() {
        synchronized (lock_) {
            JsonObject obj = liveCursor_.state.toVariableStateJson();
            obj.addProperty("stepIndex", liveCursor_.stepCount);
            if (liveCursor_.lastStepRecord != null) {
                obj.add("changed", liveCursor_.lastStepRecord.toJsonObject().getAsJsonObject("changed"));
            } else {
                obj.add("changed", new JsonObject());
            }
            if (!nativeVariables_.isEmpty()) {
                JsonObject nv = new JsonObject();
                for (Map.Entry<String, Double> e : nativeVariables_.entrySet()) {
                    nv.addProperty(e.getKey(), e.getValue());
                }
                obj.add("native", nv);
            }
            obj.addProperty("sourceFormat", nativeFormat_.id());
            return obj;
        }
    }

    public StepRecord getLastStepRecord() {
        synchronized (lock_) {
            return liveCursor_.lastStepRecord;
        }
    }

    public JsonArray getStepTraceJson(int offset, int limit) {
        synchronized (lock_) {
            int from = Math.max(0, Math.min(analyzedSteps_.size(), offset));
            int max = (limit <= 0) ? analyzedSteps_.size() : Math.min(analyzedSteps_.size(), from + limit);
            JsonArray arr = new JsonArray();
            for (int i = from; i < max; i++) {
                arr.add(analyzedSteps_.get(i).toJsonObject());
            }
            return arr;
        }
    }

    public JsonObject getStepStateJson(int stepIndex) {
        synchronized (lock_) {
            if ((stepIndex < 0) || (stepIndex >= analyzedSteps_.size())) {
                return null;
            }
            return analyzedSteps_.get(stepIndex).toJsonObject();
        }
    }

    public void setStock(JsonObject config) {
        if (config == null) {
            throw new IllegalArgumentException("Stock config is null");
        }
        String shape = config.has("shape") ? config.get("shape").getAsString().trim().toUpperCase(Locale.ROOT) : "BOX";
        int defaultRes = (template_.machineType() == GCodeTemplate.MachineType.LATHE)
                ? WorkpieceModel.DEFAULT_LATHE_RES : WorkpieceModel.DEFAULT_MILL_RES;
        int res = config.has("resolution") ? config.get("resolution").getAsInt() : defaultRes;

        WorkpieceModel model;
        if ("LATHE".equals(shape)
                || ("CYLINDER".equals(shape) && (template_.machineType() == GCodeTemplate.MachineType.LATHE))) {
            double minZ = config.has("minZ") ? config.get("minZ").getAsDouble() : -100.0d;
            double maxZ = config.has("maxZ") ? config.get("maxZ").getAsDouble()
                    : (config.has("length") ? minZ + config.get("length").getAsDouble() : 0.0d);
            double diameter = config.has("diameter") ? config.get("diameter").getAsDouble() : 50.0d;
            model = WorkpieceModel.createLatheCylinder(minZ, maxZ, diameter, res);
        } else if ("CYLINDER".equals(shape)) {
            double cx = config.has("cx") ? config.get("cx").getAsDouble() : 0.0d;
            double cy = config.has("cy") ? config.get("cy").getAsDouble() : 0.0d;
            double maxZ = config.has("maxZ") ? config.get("maxZ").getAsDouble() : 0.0d;
            double minZ = config.has("minZ") ? config.get("minZ").getAsDouble()
                    : (config.has("height") ? maxZ - config.get("height").getAsDouble() : -20.0d);
            double diameter = config.has("diameter") ? config.get("diameter").getAsDouble() : 80.0d;
            model = WorkpieceModel.createCylinderMill(cx, cy, minZ, maxZ, diameter, res);
        } else {
            double minX, maxX, minY, maxY, minZ, maxZ;
            if (config.has("minX") && config.has("maxX")) {
                minX = config.get("minX").getAsDouble();
                maxX = config.get("maxX").getAsDouble();
                minY = config.get("minY").getAsDouble();
                maxY = config.get("maxY").getAsDouble();
                minZ = config.get("minZ").getAsDouble();
                maxZ = config.get("maxZ").getAsDouble();
            } else {
                double w = config.has("width") ? config.get("width").getAsDouble() : 100.0d;
                double d = config.has("depth") ? config.get("depth").getAsDouble() : 100.0d;
                double h = config.has("height") ? config.get("height").getAsDouble() : 20.0d;
                String origin = config.has("origin") ? config.get("origin").getAsString().trim().toUpperCase(Locale.ROOT) : "TOP_CENTER";
                if ("CORNER".equals(origin) || "BOTTOM_CORNER".equals(origin)) {
                    minX = 0.0d; maxX = w;
                    minY = 0.0d; maxY = d;
                    minZ = "BOTTOM_CORNER".equals(origin) ? 0.0d : -h;
                    maxZ = "BOTTOM_CORNER".equals(origin) ? h : 0.0d;
                } else {
                    minX = -w * 0.5d; maxX = w * 0.5d;
                    minY = -d * 0.5d; maxY = d * 0.5d;
                    minZ = -h; maxZ = 0.0d;
                }
            }
            model = WorkpieceModel.createBox(minX, maxX, minY, maxY, minZ, maxZ, res, res);
        }
        synchronized (lock_) {
            workpiece_ = model;
            lastStockConfig_ = config.deepCopy();
            lastCutTimeSec_ = 0.0d;
            syncWorkpieceToTimeLocked(liveCursor_.state.elapsedTimeSec());
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public JsonObject getStockConfigJson() {
        synchronized (lock_) {
            return (lastStockConfig_ != null) ? lastStockConfig_.deepCopy() : null;
        }
    }

    public boolean hasCustomParameterOverrides() {
        synchronized (lock_) {
            return !parameterOverrides_.isEmpty()
                    || !pitchErrorOverrides_.isEmpty()
                    || !macroVariableOverrides_.isEmpty()
                    || !toolOffsetOverrides_.isEmpty();
        }
    }

    public JsonObject getOverridesJson() {
        synchronized (lock_) {
            JsonObject ov = new JsonObject();
            ov.addProperty("feed", liveCursor_.state.feedOverridePercent());
            ov.addProperty("rapid", liveCursor_.state.rapidOverridePercent());
            ov.addProperty("spindle", liveCursor_.state.spindleOverridePercent());
            ov.addProperty("flow", liveCursor_.state.flowOverridePercent());
            return ov;
        }
    }

    public JsonObject getWorkOffsetsJson() {
        synchronized (lock_) {
            JsonObject out = new JsonObject();
            for (String cs : List.of("G54", "G55", "G56", "G57", "G58", "G59")) {
                Map<String, Double> map = liveCursor_.state.getWorkOffsetMap(cs);
                JsonObject axes = new JsonObject();
                for (Map.Entry<String, Double> e : map.entrySet()) {
                    if ((e.getValue() != null) && (Math.abs(e.getValue()) > 1e-12d)) {
                        axes.addProperty(e.getKey(), e.getValue());
                    }
                }
                if (!axes.isEmpty()) {
                    out.add(cs, axes);
                }
            }
            return out;
        }
    }

    public void resetWorkOffsets() {
        MachineState snapshot;
        synchronized (lock_) {
            for (String cs : List.of("G54", "G55", "G56", "G57", "G58", "G59")) {
                liveCursor_.state.getWorkOffsetMap(cs).clear();
                retainedState_.workOffsets.computeIfAbsent(cs, k -> new LinkedHashMap<>()).clear();
            }
            liveCursor_.state.clearG92Offsets();
            liveCursor_.state.extWorkOffsets().clear();
            retainedState_.g92Offset.clear();
            retainedState_.extWorkOffsets.clear();
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public void setStockFromMesh(Mesh3D mesh, int resolution) {
        int res = (resolution > 0) ? resolution : WorkpieceModel.DEFAULT_MILL_RES;
        WorkpieceModel model = WorkpieceModel.fromMesh3D(mesh, res, res);
        synchronized (lock_) {
            workpiece_ = model;
            lastStockConfig_ = null;
            lastCutTimeSec_ = 0.0d;
            syncWorkpieceToTimeLocked(liveCursor_.state.elapsedTimeSec());
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public void clearStock() {
        synchronized (lock_) {
            workpiece_ = null;
            lastStockConfig_ = null;
            lastCutTimeSec_ = 0.0d;
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public void resetStock() {
        synchronized (lock_) {
            resetWorkpieceLocked();
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public void addSceneModel(Mesh3D model) {
        if (model == null) {
            throw new IllegalArgumentException("Model is null");
        }
        synchronized (lock_) {
            sceneModels_.removeIf(m -> m.name().equals(model.name()));
            if (sceneModels_.size() >= MAX_SCENE_MODELS) {
                throw new IllegalStateException("Maximum scene models reached (" + MAX_SCENE_MODELS + ")");
            }
            sceneModels_.add(model);
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public boolean removeSceneModel(String name) {
        if ((name == null) || name.isBlank()) {
            return false;
        }
        boolean removed;
        synchronized (lock_) {
            removed = sceneModels_.removeIf(m -> m.name().equals(name.trim()));
        }
        if (removed) {
            listener_.onStateChanged(getStateSnapshot());
        }
        return removed;
    }

    public void clearSceneModels() {
        synchronized (lock_) {
            sceneModels_.clear();
        }
        listener_.onStateChanged(getStateSnapshot());
    }

    public List<Mesh3D> getSceneModels() {
        synchronized (lock_) {
            return new ArrayList<>(sceneModels_);
        }
    }

    public JsonArray listSceneModelsJson() {
        synchronized (lock_) {
            JsonArray arr = new JsonArray();
            for (Mesh3D m : sceneModels_) {
                arr.add(m.toSummaryJsonObject());
            }
            return arr;
        }
    }

    public WorkpieceModel getWorkpieceModel() {
        synchronized (lock_) {
            return workpiece_;
        }
    }

    public JsonObject getWorkpieceSummaryJson() {
        synchronized (lock_) {
            if (workpiece_ == null) {
                JsonObject obj = new JsonObject();
                obj.addProperty("configured", false);
                return obj;
            }
            return workpiece_.toSummaryJsonObject();
        }
    }

    public JsonObject getWorkpieceHeightmapJson(int maxDim) {
        synchronized (lock_) {
            if (workpiece_ == null) {
                return null;
            }
            return workpiece_.toHeightmapJsonObject(maxDim);
        }
    }

    public JsonObject simulateCuttingJson() {
        synchronized (lock_) {
            if (workpiece_ == null) {
                throw new IllegalStateException("Workpiece stock is not configured");
            }
            workpiece_.reset();
            lastCutTimeSec_ = 0.0d;
            syncWorkpieceToTimeLocked(totalAnalyzedDurationSec_);
            JsonObject summary = workpiece_.toSummaryJsonObject();
            if (optionalSwitches_.machineLock()) {
                summary.addProperty("machineLock", true);
            }
            return summary;
        }
    }

    private void resetWorkpieceLocked() {
        if (workpiece_ != null) {
            workpiece_.reset();
        }
        lastCutTimeSec_ = 0.0d;
    }

    private void syncWorkpieceToTimeLocked(double targetTime) {
        if ((workpiece_ == null) || optionalSwitches_.machineLock()) {
            return;
        }
        if (targetTime < lastCutTimeSec_ - 1e-9d) {
            workpiece_.reset();
            lastCutTimeSec_ = 0.0d;
        }
        if (targetTime <= lastCutTimeSec_ + 1e-9d) {
            return;
        }
        boolean checkSpindle = isSpindleCheckMachine();
        Map<Integer, GCodeTemplate.ToolSpec> tools = liveCursor_.state.toolTable();
        for (ToolpathSegment seg : analyzedSegments_) {
            if (seg.startTimeSec() > targetTime + 1e-9d) {
                break;
            }
            if (seg.endTimeSec() <= lastCutTimeSec_ + 1e-9d) {
                continue;
            }
            double dur = seg.durationSec();
            double fromRatio = (dur > 1e-9d)
                    ? Math.max(0.0d, Math.min(1.0d, (lastCutTimeSec_ - seg.startTimeSec()) / dur))
                    : 0.0d;
            double toRatio = (dur > 1e-9d)
                    ? Math.max(0.0d, Math.min(1.0d, (targetTime - seg.startTimeSec()) / dur))
                    : 1.0d;
            GCodeTemplate.ToolSpec tool = tools.get(seg.toolNumber());
            workpiece_.applySegment(seg, tool, seg.spindleOn(), checkSpindle,
                    sceneModels_, fromRatio, toRatio);
        }
        lastCutTimeSec_ = targetTime;
    }

    public boolean setWorkOffset(String cs, Map<String, Double> axisValues) {
        if ((cs == null) || (axisValues == null)) {
            return false;
        }
        String normCs = cs.trim().toUpperCase(Locale.ROOT);
        if (!List.of("G54", "G55", "G56", "G57", "G58", "G59").contains(normCs)) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            for (Map.Entry<String, Double> entry : axisValues.entrySet()) {
                double val = entry.getValue();
                if (!Double.isFinite(val)) {
                    return false;
                }
                String axis = entry.getKey().trim().toUpperCase(Locale.ROOT);
                liveCursor_.state.setWorkOffset(normCs, axis, val);
                retainedState_.workOffsets.computeIfAbsent(normCs, k -> new LinkedHashMap<>()).put(axis, val);
            }
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    private boolean isSpindleCheckMachine() {
        if (optionalSwitches_.dryRun() || optionalSwitches_.mstLock()) {
            return false;
        }
        GCodeTemplate.MachineType type = template_.machineType();
        return (type == GCodeTemplate.MachineType.MILL)
                || (type == GCodeTemplate.MachineType.LATHE)
                || (type == GCodeTemplate.MachineType.ROUTER);
    }

    public boolean setTool(int number, GCodeTemplate.ToolSpec spec) {
        if ((number < 0) || (spec == null)) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            liveCursor_.state.toolTable().put(number, spec);
            retainedState_.toolTable.put(number, spec);
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public GCodeTemplate.ToolSpec getTool(int number) {
        synchronized (lock_) {
            return liveCursor_.state.toolTable().get(number);
        }
    }

    public String getToolJson(int number) {
        synchronized (lock_) {
            GCodeTemplate.ToolSpec spec = liveCursor_.state.toolTable().get(number);
            if (spec == null) {
                return null;
            }
            JsonObject obj = spec.toJsonObject();
            obj.addProperty("number", number);
            return obj.toString();
        }
    }

    public JsonObject getToolTableJsonObject() {
        synchronized (lock_) {
            JsonObject root = new JsonObject();
            root.addProperty("templateId", template_.id());
            root.addProperty("activeTool", liveCursor_.state.activeTool());
            JsonArray arr = new JsonArray();
            TreeMap<Integer, GCodeTemplate.ToolSpec> sorted = new TreeMap<>(liveCursor_.state.toolTable());
            for (Map.Entry<Integer, GCodeTemplate.ToolSpec> entry : sorted.entrySet()) {
                JsonObject obj = entry.getValue().toJsonObject();
                obj.addProperty("number", entry.getKey());
                arr.add(obj);
            }
            root.add("tools", arr);
            return root;
        }
    }

    public String getToolTableJson() {
        return getToolTableJsonObject().toString();
    }

    public String exportToolTableJson() {
        return getToolTableJsonObject().toString();
    }

    public Map<Integer, GCodeTemplate.ToolSpec> getToolTableSnapshot() {
        synchronized (lock_) {
            return new TreeMap<>(liveCursor_.state.toolTable());
        }
    }

    public int getActiveTool() {
        synchronized (lock_) {
            return liveCursor_.state.activeTool();
        }
    }

    public boolean removeTool(int number) {
        if (number < 0) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            if (liveCursor_.state.toolTable().remove(number) == null) {
                return false;
            }
            retainedState_.toolTable.remove(number);
            if (liveCursor_.state.activeTool() == number) {
                int nextActive = liveCursor_.state.toolTable().keySet().stream().min(Integer::compareTo).orElse(0);
                liveCursor_.state.setActiveTool(nextActive);
                retainedState_.activeTool = nextActive;
            } else if (retainedState_.activeTool == number) {
                retainedState_.activeTool = retainedState_.toolTable.keySet().stream().min(Integer::compareTo).orElse(0);
            }
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public void clearTools() {
        MachineState snapshot;
        synchronized (lock_) {
            liveCursor_.state.toolTable().clear();
            liveCursor_.state.setActiveTool(0);
            retainedState_.toolTable.clear();
            retainedState_.activeTool = 0;
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
    }

    public boolean setActiveTool(int number) {
        if (number < 0) {
            return false;
        }
        MachineState snapshot;
        synchronized (lock_) {
            liveCursor_.state.setActiveTool(number);
            retainedState_.activeTool = number;
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public boolean applyToolPreset(int number, String presetId) {
        if ((number < 0) || (presetId == null)) {
            return false;
        }
        ToolPresets.ToolPreset preset = ToolPresets.get(presetId).orElse(null);
        if (preset == null) {
            return false;
        }
        return setTool(number, preset.spec());
    }

    public String listToolPresetsJson() {
        return ToolPresets.toJsonArray().toString();
    }

    public int importToolTableJson(String json, boolean replace) {
        if ((json == null) || json.isBlank()) {
            throw new IllegalArgumentException("Empty tool table JSON");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(json);
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException("Invalid tool table JSON: " + ex.getMessage(), ex);
        }
        Map<Integer, GCodeTemplate.ToolSpec> imported = new LinkedHashMap<>();
        Integer newActive = null;

        if (parsed.isJsonArray()) {
            for (JsonElement elem : parsed.getAsJsonArray()) {
                if (!elem.isJsonObject()) {
                    throw new IllegalArgumentException("Tool entry must be a JSON object");
                }
                JsonObject obj = elem.getAsJsonObject();
                if (!obj.has("number")) {
                    throw new IllegalArgumentException("Tool entry missing 'number'");
                }
                int num = obj.get("number").getAsInt();
                if (num < 0) {
                    throw new IllegalArgumentException("Negative tool number: " + num);
                }
                imported.put(num, GCodeTemplate.ToolSpec.fromJson(obj));
            }
        } else if (parsed.isJsonObject()) {
            JsonObject root = parsed.getAsJsonObject();
            if (root.has("tools") && root.get("tools").isJsonArray()) {
                if (root.has("activeTool") && root.get("activeTool").isJsonPrimitive()) {
                    int candidate = root.get("activeTool").getAsInt();
                    if (candidate >= 0) {
                        newActive = candidate;
                    }
                }
                for (JsonElement elem : root.getAsJsonArray("tools")) {
                    if (!elem.isJsonObject()) {
                        throw new IllegalArgumentException("Tool entry must be a JSON object");
                    }
                    JsonObject obj = elem.getAsJsonObject();
                    if (!obj.has("number")) {
                        throw new IllegalArgumentException("Tool entry missing 'number'");
                    }
                    int num = obj.get("number").getAsInt();
                    if (num < 0) {
                        throw new IllegalArgumentException("Negative tool number: " + num);
                    }
                    imported.put(num, GCodeTemplate.ToolSpec.fromJson(obj));
                }
            } else {
                for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                    String key = entry.getKey().trim();
                    if (key.equals("templateId") || key.equals("activeTool")) {
                        if (key.equals("activeTool") && entry.getValue().isJsonPrimitive()) {
                            int candidate = entry.getValue().getAsInt();
                            if (candidate >= 0) {
                                newActive = candidate;
                            }
                        }
                        continue;
                    }
                    if (!entry.getValue().isJsonObject()) {
                        throw new IllegalArgumentException("Invalid tool entry for key: " + key);
                    }
                    String numText = key.toUpperCase(Locale.ROOT);
                    if (numText.startsWith("T")) {
                        numText = numText.substring(1);
                    }
                    int num;
                    try {
                        num = Integer.parseInt(numText);
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("Invalid tool number key: " + key, ex);
                    }
                    if (num < 0) {
                        throw new IllegalArgumentException("Negative tool number: " + num);
                    }
                    imported.put(num, GCodeTemplate.ToolSpec.fromJson(entry.getValue().getAsJsonObject()));
                }
            }
        } else {
            throw new IllegalArgumentException("Expected JSON object or array for tool table");
        }

        MachineState snapshot;
        synchronized (lock_) {
            if (replace) {
                liveCursor_.state.toolTable().clear();
                retainedState_.toolTable.clear();
            }
            liveCursor_.state.toolTable().putAll(imported);
            retainedState_.toolTable.putAll(imported);
            if (newActive != null) {
                liveCursor_.state.setActiveTool(newActive);
                retainedState_.activeTool = newActive;
            } else if (replace && !liveCursor_.state.toolTable().containsKey(liveCursor_.state.activeTool())) {
                int fallback = liveCursor_.state.toolTable().keySet().stream().min(Integer::compareTo).orElse(0);
                liveCursor_.state.setActiveTool(fallback);
                retainedState_.activeTool = fallback;
            }
            retainedRevision_++;
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return imported.size();
    }

    public boolean setOverrides(Double feedPct, Double rapidPct, Double spindlePct, Double flowPct) {
        MachineState snapshot;
        synchronized (lock_) {
            boolean changed = false;
            if (feedPct != null) {
                if (!Double.isFinite(feedPct) || (feedPct < 1.0d) || (feedPct > 500.0d)) {
                    return false;
                }
                if (Double.compare(liveCursor_.state.feedOverridePercent(), feedPct) != 0) {
                    liveCursor_.state.setFeedOverridePercent(feedPct);
                    changed = true;
                }
                retainedState_.feedOverridePercent = feedPct;
            }
            if (rapidPct != null) {
                if (!Double.isFinite(rapidPct) || (rapidPct < 1.0d) || (rapidPct > 200.0d)) {
                    return false;
                }
                if (Double.compare(liveCursor_.state.rapidOverridePercent(), rapidPct) != 0) {
                    liveCursor_.state.setRapidOverridePercent(rapidPct);
                    changed = true;
                }
                retainedState_.rapidOverridePercent = rapidPct;
            }
            if (spindlePct != null) {
                if (!Double.isFinite(spindlePct) || (spindlePct < 1.0d) || (spindlePct > 500.0d)) {
                    return false;
                }
                if (Double.compare(liveCursor_.state.spindleOverridePercent(), spindlePct) != 0) {
                    liveCursor_.state.setSpindleOverridePercent(spindlePct);
                    changed = true;
                }
                retainedState_.spindleOverridePercent = spindlePct;
            }
            if (flowPct != null) {
                if (!Double.isFinite(flowPct) || (flowPct < 1.0d) || (flowPct > 500.0d)) {
                    return false;
                }
                if (Double.compare(liveCursor_.state.flowOverridePercent(), flowPct) != 0) {
                    liveCursor_.state.setFlowOverridePercent(flowPct);
                    changed = true;
                }
                retainedState_.flowOverridePercent = flowPct;
            }
            if (changed) {
                retainedRevision_++;
            }
            snapshot = liveCursor_.state.copy();
        }
        listener_.onStateChanged(snapshot);
        return true;
    }

    public void resetOverrides() {
        setOverrides(100.0d, 100.0d, 100.0d, 100.0d);
    }

    public String exportToolpathSvg(String viewMode) {
        String raw = (viewMode != null) ? viewMode.trim().toUpperCase(Locale.ROOT) : "XY";
        boolean isMulti = "MULTI".equals(raw) || "MULTI_ORTHO".equals(raw)
                || "ORTHO".equals(raw) || "ORTHO_3".equals(raw)
                || "3VIEW".equals(raw) || "TRI".equals(raw) || "XY_XZ_YZ".equals(raw);

        List<ToolpathSegment> segs;
        CoordinateSystemConfig cs;
        double tol;
        boolean isLathe;
        String fmtName;
        synchronized (lock_) {
            segs = analyzedSegments_;
            cs = coordSystem_;
            tol = Math.max(0.1d, template_.arcSegmentToleranceMm());
            isLathe = (template_.machineType() == GCodeTemplate.MachineType.LATHE);
            fmtName = nativeFormat_.displayName();
        }

        if (isMulti) {
            double totalW = 1200.0d;
            double totalH = 600.0d;
            StringBuilder svg = new StringBuilder();
            svg.append(String.format(Locale.ROOT,
                    "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"%.0f\" height=\"%.0f\" viewBox=\"0 0 %.0f %.0f\">%n",
                    totalW, totalH, totalW, totalH));
            svg.append("<rect width=\"100%\" height=\"100%\" fill=\"#0f1318\"/>\n");
            svg.append("<defs>\n");
            svg.append("  <clipPath id=\"clipXY\"><rect x=\"0\" y=\"0\" width=\"600\" height=\"600\"/></clipPath>\n");
            svg.append("  <clipPath id=\"clipXZ\"><rect x=\"600\" y=\"0\" width=\"600\" height=\"300\"/></clipPath>\n");
            svg.append("  <clipPath id=\"clipYZ\"><rect x=\"600\" y=\"300\" width=\"600\" height=\"300\"/></clipPath>\n");
            svg.append("</defs>\n");
            appendSvgPane(svg, "XY", "clipXY", 0.0d, 0.0d, 600.0d, 600.0d, "XY (Top)", segs, cs, tol, isLathe);
            appendSvgPane(svg, "XZ", "clipXZ", 600.0d, 0.0d, 600.0d, 300.0d, "XZ (Front)", segs, cs, tol, isLathe);
            appendSvgPane(svg, "YZ", "clipYZ", 600.0d, 300.0d, 600.0d, 300.0d, "YZ (Side)", segs, cs, tol, isLathe);
            svg.append("<line x1=\"600\" y1=\"0\" x2=\"600\" y2=\"600\" stroke=\"#334155\" stroke-width=\"1.5\"/>\n");
            svg.append("<line x1=\"600\" y1=\"300\" x2=\"1200\" y2=\"300\" stroke=\"#334155\" stroke-width=\"1.5\"/>\n");
            svg.append(String.format(Locale.ROOT,
                    "<text x=\"12\" y=\"588\" fill=\"#94a3b8\" font-family=\"Consolas,monospace\" font-size=\"11\">NcSim SVG (XY/XZ/YZ) | %s | %s</text>%n",
                    fmtName, cs.summary()));
            svg.append("</svg>\n");
            return svg.toString();
        }

        String mode = ("XZ".equals(raw) || "YZ".equals(raw)) ? raw : "XY";
        double viewW = 800.0d;
        double viewH = 600.0d;
        StringBuilder svg = new StringBuilder();
        svg.append(String.format(Locale.ROOT,
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"%.0f\" height=\"%.0f\" viewBox=\"0 0 %.0f %.0f\">%n",
                viewW, viewH, viewW, viewH));
        svg.append("<rect width=\"100%\" height=\"100%\" fill=\"#0f1318\"/>\n");
        appendSvgPane(svg, mode, null, 0.0d, 0.0d, viewW, viewH, null, segs, cs, tol, isLathe);
        svg.append(String.format(Locale.ROOT,
                "<text x=\"12\" y=\"%.0f\" fill=\"#94a3b8\" font-family=\"Consolas,monospace\" font-size=\"11\">NcSim SVG (%s) | %s | %s</text>%n",
                viewH - 12.0d, mode, fmtName, cs.summary()));
        svg.append("</svg>\n");
        return svg.toString();
    }

    private static void appendSvgPane(StringBuilder svg, String mode, String clipId,
            double px, double py, double viewW, double viewH, String label,
            List<ToolpathSegment> segs, CoordinateSystemConfig cs, double tol, boolean isLathe) {
        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        List<double[][]> projected = new ArrayList<>(segs.size());
        List<Boolean> rapidFlags = new ArrayList<>(segs.size());

        for (ToolpathSegment seg : segs) {
            ToolpathSegment.SegmentType t = seg.type();
            if ((t == ToolpathSegment.SegmentType.DWELL)
                    || (t == ToolpathSegment.SegmentType.TOOL_CHANGE)
                    || (t == ToolpathSegment.SegmentType.SPINDLE)) {
                continue;
            }
            double[][] pts = seg.samplePolyline(tol);
            double[][] proj = new double[pts.length][2];
            for (int i = 0; i < pts.length; i++) {
                double[] d = cs.toDisplay(pts[i][0], pts[i][1], pts[i][2]);
                double u;
                double v;
                if ("XZ".equals(mode)) {
                    u = isLathe ? d[2] : d[0];
                    v = isLathe ? -d[0] : -d[2];
                } else if ("YZ".equals(mode)) {
                    u = d[1];
                    v = -d[2];
                } else {
                    u = d[0];
                    v = -d[1];
                }
                proj[i][0] = u;
                proj[i][1] = v;
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, v);
                maxV = Math.max(maxV, v);
            }
            projected.add(proj);
            rapidFlags.add((t == ToolpathSegment.SegmentType.RAPID)
                    || (t == ToolpathSegment.SegmentType.HOME));
        }

        double[] origD = cs.toDisplay(cs.originX(), cs.originY(), cs.originZ());
        double origU = "XZ".equals(mode) ? (isLathe ? origD[2] : origD[0]) : ("YZ".equals(mode) ? origD[1] : origD[0]);
        double origV = "XZ".equals(mode) ? (isLathe ? -origD[0] : -origD[2]) : ("YZ".equals(mode) ? -origD[2] : -origD[1]);
        if (!Double.isFinite(minU)) {
            minU = -50.0d; maxU = 50.0d;
            minV = -50.0d; maxV = 50.0d;
        }
        double spanU = Math.max(20.0d, maxU - minU);
        double spanV = Math.max(20.0d, maxV - minV);
        double padU = spanU * 0.12d;
        double padV = spanV * 0.12d;
        double scale = Math.min(viewW / (spanU + 2.0d * padU), viewH / (spanV + 2.0d * padV));
        double midU = (minU + maxU) * 0.5d;
        double midV = (minV + maxV) * 0.5d;

        if (clipId != null) {
            svg.append("<g clip-path=\"url(#").append(clipId).append(")\">\n");
        }
        svg.append(String.format(Locale.ROOT,
                "<g transform=\"translate(%.2f,%.2f)\">%n", px + viewW * 0.5d, py + viewH * 0.5d));

        double ox = (origU - midU) * scale;
        double oy = (origV - midV) * scale;
        double axLen = 26.0d;
        String labelH = "XZ".equals(mode)
                ? (isLathe ? cs.zAxisLabel() : cs.xAxisLabel())
                : ("YZ".equals(mode) ? cs.yAxisLabel() : cs.xAxisLabel());
        String labelV = "XZ".equals(mode)
                ? (isLathe ? cs.xAxisLabel() : cs.zAxisLabel())
                : ("YZ".equals(mode) ? cs.zAxisLabel() : cs.yAxisLabel());
        svg.append(String.format(Locale.ROOT,
                "  <line x1=\"%.2f\" y1=\"%.2f\" x2=\"%.2f\" y2=\"%.2f\" stroke=\"#ef4444\" stroke-width=\"1.5\"/>%n",
                ox, oy, ox + axLen, oy));
        svg.append(String.format(Locale.ROOT,
                "  <line x1=\"%.2f\" y1=\"%.2f\" x2=\"%.2f\" y2=\"%.2f\" stroke=\"#22c55e\" stroke-width=\"1.5\"/>%n",
                ox, oy, ox, oy - axLen));
        svg.append(String.format(Locale.ROOT,
                "  <text x=\"%.2f\" y=\"%.2f\" fill=\"#ef4444\" font-family=\"Consolas,monospace\" font-size=\"11\">%s</text>%n",
                ox + axLen + 4.0d, oy + 4.0d, labelH));
        svg.append(String.format(Locale.ROOT,
                "  <text x=\"%.2f\" y=\"%.2f\" fill=\"#22c55e\" font-family=\"Consolas,monospace\" font-size=\"11\">%s</text>%n",
                ox - 6.0d, oy - axLen - 4.0d, labelV));

        for (int i = 0; i < projected.size(); i++) {
            double[][] pts = projected.get(i);
            if (pts.length < 2) {
                continue;
            }
            boolean isRapid = rapidFlags.get(i);
            StringBuilder d = new StringBuilder();
            for (int j = 0; j < pts.length; j++) {
                double sx = (pts[j][0] - midU) * scale;
                double sy = (pts[j][1] - midV) * scale;
                d.append(j == 0 ? 'M' : 'L')
                        .append(String.format(Locale.ROOT, "%.2f,%.2f ", sx, sy));
            }
            if (isRapid) {
                svg.append("  <path d=\"").append(d.toString().trim())
                        .append("\" fill=\"none\" stroke=\"#64748b\" stroke-width=\"1\" stroke-dasharray=\"4,4\"/>\n");
            } else {
                svg.append("  <path d=\"").append(d.toString().trim())
                        .append("\" fill=\"none\" stroke=\"#38bdf8\" stroke-width=\"1.6\"/>\n");
            }
        }
        svg.append("</g>\n");
        if (label != null) {
            svg.append(String.format(Locale.ROOT,
                    "<text x=\"%.0f\" y=\"%.0f\" fill=\"#e2e8f0\" font-family=\"Consolas,monospace\" font-size=\"12\">%s</text>%n",
                    px + 12.0d, py + 20.0d, label));
        }
        if (clipId != null) {
            svg.append("</g>\n");
        }
    }

    public void close() {
        synchronized (lock_) {
            closed_ = true;
            playing_ = false;
            stopPlaybackLocked();
        }
        scheduler_.shutdownNow();
    }

    private void startPlaybackTaskLocked() {
        if (playbackFuture_ != null) {
            playbackFuture_.cancel(false);
            playbackFuture_ = null;
        }
        playbackFuture_ = scheduler_.scheduleAtFixedRate(this::onPlaybackTick,
                PLAYBACK_TICK_MS, PLAYBACK_TICK_MS, TimeUnit.MILLISECONDS);
    }

    private void stopPlaybackLocked() {
        playing_ = false;
        if (playbackFuture_ != null) {
            playbackFuture_.cancel(false);
            playbackFuture_ = null;
        }
    }

    private void onPlaybackTick() {
        MachineState snapshot;
        List<ToolpathSegment> crossedSegments = new ArrayList<>();
        boolean completedNow = false;

        synchronized (lock_) {
            if (closed_ || !playing_) {
                return;
            }
            long now = System.nanoTime();
            double dt = Math.max(0.0d, (now - lastTickNanos_) / 1_000_000_000.0d);
            lastTickNanos_ = now;
            double prevTime = liveCursor_.state.elapsedTimeSec();
            double nextTime = Math.min(totalAnalyzedDurationSec_, prevTime + dt * speedMultiplier_);

            StopPoint triggeredStop = null;
            while (nextStopPointIndex_ < analyzedStopPoints_.size()) {
                StopPoint sp = analyzedStopPoints_.get(nextStopPointIndex_);
                if (sp.timeSec() > nextTime + 1e-9d) {
                    break;
                }
                nextStopPointIndex_++;
                if (!sp.optional() || optionalSwitches_.optionalStop()) {
                    triggeredStop = sp;
                    nextTime = sp.timeSec();
                    break;
                }
            }

            int startHint = Math.max(0, activeSegmentHint_);
            for (int i = startHint; i < analyzedSegments_.size(); i++) {
                ToolpathSegment seg = analyzedSegments_.get(i);
                if (seg.startTimeSec() > nextTime) {
                    break;
                }
                if (seg.endTimeSec() > prevTime) {
                    crossedSegments.add(seg);
                }
            }

            applyAnalyzedTimeLocked(nextTime);
            syncWorkpieceToTimeLocked(nextTime);
            if (triggeredStop != null) {
                liveCursor_.state.setCurrentLine(triggeredStop.lineNumber());
                liveCursor_.state.setStatus(MachineState.ControllerStatus.PAUSE);
                liveCursor_.state.setPauseReason(triggeredStop.code());
                stopPlaybackLocked();
            } else if (nextTime >= totalAnalyzedDurationSec_ - 1e-9d) {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.END);
                stopPlaybackLocked();
                completedNow = true;
            } else {
                liveCursor_.state.setStatus(MachineState.ControllerStatus.RUN);
            }
            snapshot = liveCursor_.state.copy();
        }

        for (ToolpathSegment seg : crossedSegments) {
            listener_.onSegmentExecuted(seg);
        }
        listener_.onStateChanged(snapshot);
        if (completedNow) {
            listener_.onComplete(getSummary());
        }
    }

    private void runPreAnalysisLocked() {
        ExecutionCursor dry = newEntryCursorLocked(template_);
        dry.recordPoint(dry.state.wx(), dry.state.wy(), dry.state.wz(), false);
        dry.checkpoints.add(new Checkpoint(0.0d, 0, dry.state.copy()));
        List<StepRecord> steps = new ArrayList<>();

        while (!dry.ended && (dry.pc < dry.activeLines.size())) {
            if (dry.macroSteps >= MAX_MACRO_STEPS) {
                addDiagnosticLocked(dry, dry.pc + 1, GCodeDiagnostic.Severity.ERROR, "LOOP_LIMIT",
                        "Execution aborted after " + MAX_MACRO_STEPS + " blocks (infinite loop guard)",
                        dry.activeLines.get(dry.pc));
                break;
            }
            if (dry.segments.size() >= MAX_SEGMENTS) {
                addDiagnosticLocked(dry, dry.pc + 1, GCodeDiagnostic.Severity.ERROR, "SEGMENT_LIMIT",
                        "Segment limit reached (" + MAX_SEGMENTS + ")",
                        dry.activeLines.get(dry.pc));
                break;
            }
            int beforeSeg = dry.segments.size();
            double prevHotend = dry.state.hotendTargetC();
            double prevBed = dry.state.bedTargetC();
            int prevFan = dry.state.fanSpeed();
            MachineState.CoolantMode prevCoolant = dry.state.coolantMode();
            MachineState.SpindleMode prevSpindle = dry.state.spindleMode();
            String prevWorkCs = dry.state.activeWorkCs();
            GCodeTemplate.Units prevUnits = dry.state.units();
            GCodeTemplate.Plane prevPlane = dry.state.plane();
            int prevScopeDepth = dry.state.localScopeDepth();
            int prevProgNum = dry.state.currentProgramNumber();
            String prevProgId = dry.state.activeProgramId();
            List<String> prevCallStack = new ArrayList<>(dry.state.callStack());
            Map<Integer, Double> prevLocal = new LinkedHashMap<>(dry.state.currentLocalVariables());
            Map<Integer, Double> prevCommon = new LinkedHashMap<>(dry.state.commonVariables());

            StepRecord stepRec = executeTrackedStepLocked(dry);
            if ((stepRec != null) && (steps.size() < MAX_STEP_RECORDS)) {
                steps.add(stepRec);
            }

            boolean intervalCrossed = (dry.segments.size() > beforeSeg)
                    && ((dry.segments.size() / CHECKPOINT_INTERVAL) > (beforeSeg / CHECKPOINT_INTERVAL));
            boolean modalOrVarChanged = (Double.compare(prevHotend, dry.state.hotendTargetC()) != 0)
                    || (Double.compare(prevBed, dry.state.bedTargetC()) != 0)
                    || (prevFan != dry.state.fanSpeed())
                    || (prevCoolant != dry.state.coolantMode())
                    || (prevSpindle != dry.state.spindleMode())
                    || !prevWorkCs.equals(dry.state.activeWorkCs())
                    || (prevUnits != dry.state.units())
                    || (prevPlane != dry.state.plane())
                    || (prevScopeDepth != dry.state.localScopeDepth())
                    || (prevProgNum != dry.state.currentProgramNumber())
                    || !prevProgId.equals(dry.state.activeProgramId())
                    || !prevCallStack.equals(dry.state.callStack())
                    || !prevLocal.equals(dry.state.currentLocalVariables())
                    || !prevCommon.equals(dry.state.commonVariables());
            if (intervalCrossed || modalOrVarChanged) {
                Checkpoint cp = new Checkpoint(
                        dry.state.elapsedTimeSec(), dry.segments.size(), dry.state.copy());
                Checkpoint last = dry.checkpoints.get(dry.checkpoints.size() - 1);
                if (last.segmentIndex() == cp.segmentIndex()) {
                    dry.checkpoints.set(dry.checkpoints.size() - 1, cp);
                } else if (dry.checkpoints.size() < 4096) {
                    dry.checkpoints.add(cp);
                }
            }
            if (dry.state.status() == MachineState.ControllerStatus.ALARM) {
                break;
            }
        }

        analyzedSegments_ = Collections.unmodifiableList(dry.segments);
        analyzedDiagnostics_ = Collections.unmodifiableList(dry.diagnostics);
        analyzedCheckpoints_ = Collections.unmodifiableList(dry.checkpoints);
        analyzedSteps_ = Collections.unmodifiableList(steps);
        analyzedStopPoints_ = Collections.unmodifiableList(dry.stopPoints);
        nextStopPointIndex_ = 0;
        analyzedEndState_ = dry.state.copy();
        totalAnalyzedDurationSec_ = dry.state.elapsedTimeSec();
        analyzedSummary_ = buildSummary(dry, sourceLines_.size());
        analyzedRetainedRevision_ = retainedRevision_;
    }

    private StepRecord executeTrackedStepLocked(ExecutionCursor cursor) {
        if (cursor.pc >= cursor.activeLines.size()) {
            cursor.ended = true;
            return null;
        }
        int lineIdx = cursor.pc;
        int displayLine = resolveDisplayLineLocked(cursor, lineIdx);
        String displayRaw = resolveDisplayRawLineLocked(cursor, lineIdx);
        int segStart = cursor.segments.size();
        String stepProgId = cursor.state.activeProgramId();
        int stepProgNum = cursor.state.currentProgramNumber();
        String stepProgSource = cursor.inMemoryProgram ? "MEMORY" : "BUFFER";
        List<String> stepCallStack = new ArrayList<>(cursor.state.callStack());
        Map<Integer, Double> prevLocal = new LinkedHashMap<>(cursor.state.currentLocalVariables());
        Map<Integer, Double> prevCommon = new LinkedHashMap<>(cursor.state.commonVariables());
        Map<Integer, Double> prevSystem = cursor.state.getSystemVariables();

        boolean stepped = executeNextProgramLineLocked(cursor);
        if (!stepped) {
            return null;
        }
        // Group contiguous internal execution lines emitted from the same native block
        while (!cursor.ended && (cursor.state.status() != MachineState.ControllerStatus.ALARM)
                && !cursor.inMemoryProgram && (execToNativeLine_ != null)
                && (cursor.pc < cursor.activeLines.size())
                && (resolveDisplayLineLocked(cursor, cursor.pc) == displayLine)) {
            if (checkLiveMacroLimitLocked(cursor)) {
                break;
            }
            executeNextProgramLineLocked(cursor);
        }

        int stepIdx = cursor.stepCount++;
        Map<Integer, Double> curLocal = new LinkedHashMap<>(cursor.state.currentLocalVariables());
        Map<Integer, Double> curCommon = new LinkedHashMap<>(cursor.state.commonVariables());
        Map<Integer, Double> curSystem = cursor.state.getSystemVariables();

        Map<Integer, StepRecord.VarChange> changed = new LinkedHashMap<>();
        diffMaps(prevLocal, curLocal, changed);
        diffMaps(prevCommon, curCommon, changed);
        diffMaps(prevSystem, curSystem, changed);

        StepRecord rec = new StepRecord(stepIdx, displayLine, displayRaw, cursor.state.elapsedTimeSec(),
                segStart, cursor.segments.size(), cursor.state.localScopeDepth(),
                curLocal, curCommon, curSystem, changed,
                stepProgId, stepProgNum, stepProgSource, stepCallStack);
        cursor.lastStepRecord = rec;
        return rec;
    }

    private boolean checkLiveMacroLimitLocked(ExecutionCursor cursor) {
        if (cursor.macroSteps >= MAX_MACRO_STEPS) {
            String msg = "Execution aborted after " + MAX_MACRO_STEPS + " blocks (infinite loop guard)";
            int line = Math.min(Math.max(0, cursor.pc), Math.max(0, cursor.activeLines.size() - 1));
            String raw = cursor.activeLines.isEmpty() ? "" : cursor.activeLines.get(line);
            addDiagnosticLocked(cursor, line + 1, GCodeDiagnostic.Severity.ERROR, "LOOP_LIMIT", msg, raw);
            cursor.state.setAlarm(2, msg);
            cursor.ended = true;
            return true;
        }
        return false;
    }

    private static void diffMaps(Map<Integer, Double> before, Map<Integer, Double> after,
            Map<Integer, StepRecord.VarChange> out) {
        for (Map.Entry<Integer, Double> e : after.entrySet()) {
            Double prev = before.get(e.getKey());
            if ((prev == null) || (Math.abs(prev - e.getValue()) > 1e-9d)) {
                out.put(e.getKey(), new StepRecord.VarChange(prev, e.getValue()));
            }
        }
        for (Map.Entry<Integer, Double> e : before.entrySet()) {
            if (!after.containsKey(e.getKey())) {
                out.put(e.getKey(), new StepRecord.VarChange(e.getValue(), null));
            }
        }
    }

    private void applyAnalyzedTimeLocked(double targetTime) {
        if (analyzedSegments_.isEmpty()) {
            liveCursor_.state.setElapsedTimeSec(0.0d);
            activeSegmentHint_ = -1;
            return;
        }
        if ((targetTime >= totalAnalyzedDurationSec_ - 1e-9d) && (analyzedEndState_ != null)) {
            MachineState next = analyzedEndState_.copy();
            next.setTotalLines(nativeLines_.size());
            next.setSourceFormat(nativeFormat_.id());
            liveCursor_ = new ExecutionCursor(next);
            liveCursor_.activeLines = sourceLines_;
            liveCursor_.activeNIndex = nNumberIndex_;
            liveCursor_.pc = sourceLines_.size();
            liveCursor_.stepCount = analyzedSteps_.size();
            liveCursor_.lastStepRecord = analyzedSteps_.isEmpty() ? null : analyzedSteps_.get(analyzedSteps_.size() - 1);
            activeSegmentHint_ = analyzedSegments_.size() - 1;
            return;
        }
        int segIdx = findSegmentAtTime(analyzedSegments_, targetTime);
        Checkpoint baseCp = analyzedCheckpoints_.isEmpty() ? null : analyzedCheckpoints_.get(0);
        for (Checkpoint cp : analyzedCheckpoints_) {
            if (cp.segmentIndex() <= segIdx) {
                baseCp = cp;
            } else {
                break;
            }
        }

        MachineState next = (baseCp != null) ? baseCp.state().copy() : new MachineState(template_);
        next.setOptionalSwitches(optionalSwitches_);
        int startIdx = (baseCp != null) ? baseCp.segmentIndex() : 0;
        for (int i = startIdx; i < segIdx; i++) {
            applySegmentEndToState(next, analyzedSegments_.get(i));
        }

        ToolpathSegment active = analyzedSegments_.get(segIdx);
        double dur = active.durationSec();
        double t = (dur > 1e-9d) ? Math.max(0.0d, Math.min(1.0d, (targetTime - active.startTimeSec()) / dur)) : 1.0d;
        double[] interp = active.interpolateAt(t);

        ResolvedProgramLines resolved = resolveLinesForContextLocked(
                active.programId(), active.programNumber(), active.programSource());
        next.setMachinePosition(interp[5], interp[6], interp[7], interp[3], interp[4]);
        next.setCurrentLine(active.lineNumber());
        next.setTotalLines(resolved.lines().size());
        next.setSourceFormat(nativeFormat_.id());
        if (!"MEMORY".equalsIgnoreCase(active.programSource())
                && (active.lineNumber() >= 1) && (active.lineNumber() <= nativeLines_.size())) {
            next.setActiveNativeBlock(nativeLines_.get(active.lineNumber() - 1).trim());
        } else if ((active.lineNumber() >= 1) && (active.lineNumber() <= resolved.lines().size())) {
            next.setActiveNativeBlock(resolved.lines().get(active.lineNumber() - 1).trim());
        }
        if (!active.programId().isEmpty()) {
            next.setActiveProgramId(active.programId());
        }
        if (active.programNumber() > 0) {
            next.setCurrentProgramNumber(active.programNumber());
        }
        next.setElapsedTimeSec(targetTime);
        next.setFeedMmPerMin(active.feedMmPerMin() > 0.0d ? active.feedMmPerMin() : next.feedMmPerMin());
        next.setSpindleRpm(active.spindleRpm());
        next.setLaserPower(active.laserPower());
        if (active.toolNumber() > 0) {
            next.setActiveTool(active.toolNumber());
        }
        switch (active.type()) {
            case RAPID -> {
                next.setMotionMode("G0");
                next.addRapidDistanceMm(active.lengthMm() * t);
            }
            case LINEAR, EXTRUDE, LASER_CUT -> {
                next.setMotionMode("G1");
                next.addCutDistanceMm(active.lengthMm() * t);
                if (active.extrusionMm() > 0.0d) {
                    next.addExtrudeDistanceMm(active.lengthMm() * t);
                    next.addFilamentMm(active.extrusionMm() * t);
                }
            }
            case ARC_CW -> {
                next.setMotionMode("G2");
                next.addCutDistanceMm(active.lengthMm() * t);
                if (active.extrusionMm() > 0.0d) {
                    next.addExtrudeDistanceMm(active.lengthMm() * t);
                    next.addFilamentMm(active.extrusionMm() * t);
                }
            }
            case ARC_CCW -> {
                next.setMotionMode("G3");
                next.addCutDistanceMm(active.lengthMm() * t);
                if (active.extrusionMm() > 0.0d) {
                    next.addExtrudeDistanceMm(active.lengthMm() * t);
                    next.addFilamentMm(active.extrusionMm() * t);
                }
            }
            default -> {
            }
        }
        liveCursor_ = new ExecutionCursor(next);
        liveCursor_.activeLines = resolved.lines();
        liveCursor_.activeNIndex = resolved.nIndex();
        liveCursor_.inMemoryProgram = resolved.inMemory();
        liveCursor_.pc = Math.min(resolved.lines().size(), active.lineNumber());
        for (StepRecord sr : analyzedSteps_) {
            if (sr.segmentEndIndex() > segIdx) {
                liveCursor_.stepCount = sr.stepIndex() + 1;
                liveCursor_.lastStepRecord = sr;
                next.setCallStack(sr.callStack());
                if (active.programId().isEmpty() && !sr.programId().isEmpty()) {
                    next.setActiveProgramId(sr.programId());
                }
                break;
            }
        }
        activeSegmentHint_ = segIdx;
    }

    private static void applySegmentEndToState(MachineState state, ToolpathSegment seg) {
        state.setMachinePosition(seg.mx1(), seg.my1(), seg.mz1(), seg.a1(), seg.e1());
        state.setCurrentLine(seg.lineNumber());
        state.setElapsedTimeSec(seg.endTimeSec());
        state.setSpindleRpm(seg.spindleRpm());
        state.setLaserPower(seg.laserPower());
        if (seg.toolNumber() > 0) {
            state.setActiveTool(seg.toolNumber());
        }
        if (seg.type() == ToolpathSegment.SegmentType.RAPID) {
            state.addRapidDistanceMm(seg.lengthMm());
        } else if (seg.isCuttingMove()) {
            state.addCutDistanceMm(seg.lengthMm());
            if (seg.extrusionMm() > 0.0d) {
                state.addExtrudeDistanceMm(seg.lengthMm());
                state.addFilamentMm(seg.extrusionMm());
            }
        }
    }

    private static int findSegmentAtTime(List<ToolpathSegment> segments, double time) {
        int lo = 0;
        int hi = segments.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (segments.get(mid).endTimeSec() < time) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private void updateActiveSegmentHintLocked(double time) {
        if (analyzedSegments_.isEmpty()) {
            activeSegmentHint_ = -1;
            return;
        }
        activeSegmentHint_ = findSegmentAtTime(analyzedSegments_, time);
    }

    private void indexProgramLocked(List<String> lines) {
        Map<Integer, Integer> progMap = new LinkedHashMap<>();
        Map<Integer, String> descMap = new LinkedHashMap<>();
        Map<Integer, Integer> nMap = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            int oNum = parseLeadingONumber(raw);
            if (oNum >= 0) {
                progMap.putIfAbsent(oNum, i);
                String desc = extractInlineComment(raw);
                if (!desc.isEmpty()) {
                    descMap.putIfAbsent(oNum, desc);
                }
            }
            int nNum = parseLeadingNNumber(raw);
            if (nNum >= 0) {
                nMap.putIfAbsent(nNum, i);
            }
        }
        programIndex_ = progMap;
        programDescriptions_ = descMap;
        nNumberIndex_ = nMap;
    }

    private static int parseLeadingONumber(String raw) {
        String trimmed = raw.trim().toUpperCase(Locale.ROOT);
        if (trimmed.startsWith("O") && (trimmed.length() > 1) && Character.isDigit(trimmed.charAt(1))) {
            int j = 1;
            while ((j < trimmed.length()) && Character.isDigit(trimmed.charAt(j))) {
                j++;
            }
            try {
                return Integer.parseInt(trimmed.substring(1, j));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    private static int parseLeadingNNumber(String raw) {
        String trimmed = raw.trim().toUpperCase(Locale.ROOT);
        if (trimmed.startsWith("/")) {
            int skip = ((trimmed.length() >= 2) && (trimmed.charAt(1) >= '1') && (trimmed.charAt(1) <= '9')) ? 2 : 1;
            trimmed = trimmed.substring(skip).trim();
        }
        if (trimmed.startsWith("N") && (trimmed.length() > 1) && Character.isDigit(trimmed.charAt(1))) {
            int j = 1;
            while ((j < trimmed.length()) && Character.isDigit(trimmed.charAt(j))) {
                j++;
            }
            try {
                return Integer.parseInt(trimmed.substring(1, j));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    private static int parseONumberFromId(String id) {
        String s = id.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("O")) {
            s = s.substring(1);
        }
        if (s.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return -1;
            }
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String extractInlineComment(String raw) {
        int lp = raw.indexOf('(');
        int rp = (lp >= 0) ? raw.indexOf(')', lp + 1) : -1;
        if ((lp >= 0) && (rp > lp)) {
            return raw.substring(lp + 1, rp).trim();
        }
        int semi = raw.indexOf(';');
        if (semi >= 0) {
            return raw.substring(semi + 1).trim();
        }
        return "";
    }

    private boolean executeNextProgramLineLocked(ExecutionCursor cursor) {
        if (cursor.pc >= cursor.activeLines.size()) {
            cursor.ended = true;
            return false;
        }
        int lineIdx = cursor.pc;
        cursor.pc++;
        cursor.macroSteps++;
        int displayLine = resolveDisplayLineLocked(cursor, lineIdx);
        String displayRaw = resolveDisplayRawLineLocked(cursor, lineIdx);
        cursor.state.setCurrentLine(displayLine);
        cursor.state.setActiveNativeBlock(displayRaw.trim());
        String raw = cursor.activeLines.get(lineIdx);
        int skipMask = effectiveBlockSkipMaskLocked();
        GCodeParser.ParsedBlock block = GCodeParser.parse(displayLine, raw, template_, cursor.state, skipMask);
        if (block.parseError != null) {
            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "PARSE", block.parseError, displayRaw);
            return false;
        }
        if ((block.blockSkipLevel > 0) && ((skipMask & (1 << (block.blockSkipLevel - 1))) != 0)) {
            return false;
        }
        if (block.programNumber >= 0) {
            if ((selectedProgramId_ != null) && cursor.callStack.isEmpty()
                    && (cursor.activeLines == sourceLines_) && (lineIdx > entryLineIndex_)) {
                cursor.ended = true;
                return false;
            }
            cursor.state.setCurrentProgramNumber(block.programNumber);
            cursor.state.setActiveProgramId("O" + block.programNumber);
        }
        if (block.nNumber >= 0) {
            cursor.state.setCurrentSequenceNumber(block.nNumber);
        }

        // Macro control statements
        switch (block.controlKind) {
            case ASSIGNMENT -> {
                try {
                    int targetVar = (block.assignVarExpr != null)
                            ? (int) Math.rint(GCodeParser.evaluateExpression(block.assignVarExpr, cursor.state))
                            : block.assignVar;
                    Double val = GCodeParser.evaluateExpressionOrNull(block.exprText, cursor.state);
                    cursor.state.writeVariableNullable(targetVar, val);
                } catch (IllegalArgumentException ex) {
                    addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO", ex.getMessage(), raw);
                }
                return true;
            }
            case IF_GOTO -> {
                try {
                    if (GCodeParser.evaluateCondition(block.condText, cursor.state)) {
                        Integer targetPc = cursor.activeNIndex.get(block.targetN);
                        if (targetPc == null) {
                            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO",
                                    "Target sequence N" + block.targetN + " not found", raw);
                        } else {
                            cursor.pc = targetPc;
                        }
                    }
                } catch (IllegalArgumentException ex) {
                    addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO", ex.getMessage(), raw);
                }
                return true;
            }
            case WHILE_DO -> {
                try {
                    if (GCodeParser.evaluateCondition(block.condText, cursor.state)) {
                        cursor.whileStack.push(new WhileFrame(block.doLevel, lineIdx, block.condText));
                    } else {
                        int matchingEnd = findMatchingEndDo(cursor, lineIdx, block.doLevel);
                        if (matchingEnd >= 0) {
                            cursor.pc = matchingEnd + 1;
                        } else {
                            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO",
                                    "Matching END" + block.doLevel + " not found", raw);
                        }
                    }
                } catch (IllegalArgumentException ex) {
                    addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO", ex.getMessage(), raw);
                }
                return true;
            }
            case END_DO -> {
                if (!cursor.whileStack.isEmpty() && (cursor.whileStack.peek().doLevel() == block.doLevel)) {
                    WhileFrame frame = cursor.whileStack.peek();
                    if (GCodeParser.evaluateCondition(frame.condition(), cursor.state)) {
                        cursor.pc = frame.headerPc() + 1;
                    } else {
                        cursor.whileStack.pop();
                    }
                }
                return true;
            }
            case NONE -> {
            }
        }

        if (block.words.isEmpty()) {
            return false;
        }
        executeBlockLocked(cursor, block, true);
        return true;
    }

    private int findMatchingEndDo(ExecutionCursor cursor, int whilePc, int level) {
        int skipMask = effectiveBlockSkipMaskLocked();
        for (int i = whilePc + 1; i < cursor.activeLines.size(); i++) {
            GCodeParser.ParsedBlock b = GCodeParser.parse(i + 1, cursor.activeLines.get(i), template_, null, skipMask);
            if ((b.controlKind == GCodeParser.ControlKind.END_DO) && (b.doLevel == level)) {
                return i;
            }
        }
        return -1;
    }

    private void executeBlockLocked(ExecutionCursor cursor, GCodeParser.ParsedBlock block, boolean programMode) {
        MachineState state = cursor.state;
        Double xVal = null, yVal = null, zVal = null, aVal = null, eVal = null;
        Double iVal = null, jVal = null, kVal = null, rVal = null;
        Double pVal = null, qVal = null, lVal = null;
        Double fVal = null, sVal = null;
        Integer hVal = null, dVal = null, tVal = null;
        boolean hasG53 = false;
        boolean hasG54Dot1 = false;
        boolean hasG28 = false;
        boolean hasG30 = false;
        boolean hasG92 = false;
        boolean hasG92Clear = false;
        boolean hasG10 = false;
        boolean hasG11 = false;
        boolean hasG4 = false;
        boolean hasG65 = false;
        int customGMacroO = -1;
        int customMMacroO = -1;
        int customMSubO = -1;
        boolean triggerTSub = false;
        boolean hasM6 = false;
        boolean hasM98 = false;
        boolean hasM99 = false;
        boolean hasM0 = false;
        boolean hasM1 = false;
        boolean hasM2OrM30 = false;
        boolean mstLock = optionalSwitches_.mstLock();
        boolean hasMoveTrigger = false;
        String pendingMotion = null;
        int spindleCmd = 0; // 3, 4, 5
        boolean hasM104 = false;
        boolean hasM109 = false;
        boolean hasM140 = false;
        boolean hasM190 = false;
        boolean hasM106 = false;
        boolean hasM107 = false;
        boolean hasM220 = false;
        boolean hasM221 = false;

        for (GCodeParser.Word w : block.words) {
            char ch = w.letter();
            double v = w.value();
            switch (ch) {
                case 'X' -> { xVal = v; hasMoveTrigger = true; }
                case 'Y' -> { yVal = v; hasMoveTrigger = true; }
                case 'Z' -> { zVal = v; hasMoveTrigger = true; }
                case 'A' -> { aVal = v; hasMoveTrigger = true; }
                case 'E' -> { eVal = v; hasMoveTrigger = true; }
                case 'I' -> iVal = v;
                case 'J' -> jVal = v;
                case 'K' -> kVal = v;
                case 'R' -> rVal = v;
                case 'P' -> pVal = v;
                case 'Q' -> qVal = v;
                case 'L' -> lVal = v;
                case 'F' -> fVal = v;
                case 'S' -> sVal = v;
                case 'H' -> hVal = (int) Math.rint(v);
                case 'D' -> dVal = (int) Math.rint(v);
                case 'T' -> {
                    tVal = (int) Math.rint(v);
                    if (!mstLock) {
                        state.setPendingTool(tVal);
                        if (template_.machineType() == GCodeTemplate.MachineType.LATHE) {
                            state.setActiveTool(tVal);
                            cursor.toolsUsed.add(tVal);
                        }
                        if (programMode && template_.enableSubprograms()
                                && FanucParameters.isTCodeSubprogramEnabled(state.systemVariableProfile(), state.parameters())
                                && cursor.callStack.isEmpty()) {
                            triggerTSub = true;
                        }
                    }
                }
                case 'G' -> {
                    String code = w.normalizedCode();
                    if (template_.ignoredCodes().contains(code)) {
                        continue;
                    }
                    switch (code) {
                        case "G0", "G1", "G2", "G3",
                                "G73", "G81", "G82", "G83", "G84", "G85" -> {
                            pendingMotion = code;
                            state.setMotionMode(code);
                        }
                        case "G80" -> {
                            pendingMotion = "G80";
                            state.setMotionMode("G80");
                        }
                        case "G4" -> hasG4 = true;
                        case "G65" -> hasG65 = true;
                        case "G7" -> state.setDiameterMode(true);
                        case "G8" -> state.setDiameterMode(false);
                        case "G10" -> hasG10 = true;
                        case "G11" -> hasG11 = true;
                        case "G17" -> state.setPlane(GCodeTemplate.Plane.XY);
                        case "G18" -> state.setPlane(GCodeTemplate.Plane.ZX);
                        case "G19" -> state.setPlane(GCodeTemplate.Plane.YZ);
                        case "G20" -> state.setUnits(GCodeTemplate.Units.INCH);
                        case "G21" -> state.setUnits(GCodeTemplate.Units.MM);
                        case "G28" -> hasG28 = true;
                        case "G30" -> hasG30 = true;
                        case "G40" -> state.setCutterCompMode("G40");
                        case "G41" -> state.setCutterCompMode("G41");
                        case "G42" -> state.setCutterCompMode("G42");
                        case "G43" -> {
                            state.setToolLengthCompActive(true);
                            if (hVal != null) {
                                state.setToolLengthH(hVal);
                            } else {
                                state.setToolLengthH(state.activeTool());
                            }
                        }
                        case "G49" -> state.setToolLengthCompActive(false);
                        case "G53" -> hasG53 = true;
                        case "G54.1" -> hasG54Dot1 = true;
                        case "G54", "G55", "G56", "G57", "G58", "G59" -> {
                            state.setActiveExtWorkP(0);
                            state.setActiveWorkCs(code);
                        }
                        case "G90" -> state.setAbsoluteMode(true);
                        case "G91" -> state.setAbsoluteMode(false);
                        case "G90.1" -> state.setArcIncrementalMode(false);
                        case "G91.1" -> state.setArcIncrementalMode(true);
                        case "G92" -> hasG92 = true;
                        case "G92.1" -> hasG92Clear = true;
                        case "G94" -> state.setFeedPerRevMode(false);
                        case "G95" -> state.setFeedPerRevMode(true);
                        case "G96", "G97" -> { /* Spindle mode accepted */ }
                        case "G98" -> state.setCannedInitialRetract(true);
                        case "G99" -> state.setCannedInitialRetract(false);
                        default -> {
                            int gNum = (int) Math.rint(v);
                            int macroO = (programMode && template_.enableMacros())
                                    ? FanucParameters.resolveCustomGCodeMacro(
                                            state.systemVariableProfile(), state.parameters(), gNum)
                                    : -1;
                            if (macroO >= 0) {
                                customGMacroO = macroO;
                            } else if (template_.strictUnknownCodes()) {
                                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR,
                                        "UNKNOWN_G", "Unsupported G-code: " + code, block.rawLine);
                            } else {
                                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.WARNING,
                                        "UNSUPPORTED_G", "Ignored G-code: " + code, block.rawLine);
                            }
                        }
                    }
                }
                case 'M' -> {
                    String code = w.normalizedCode();
                    if (template_.ignoredCodes().contains(code)) {
                        continue;
                    }
                    int mNum = (int) Math.rint(v);
                    state.setLastMCode(mNum);
                    GCodeTemplate.CustomMCode customM = template_.customMCodes().get(mNum);
                    if (customM != null) {
                        if (!mstLock) {
                            if (customM.dwellSec() > 0.0d) {
                                appendDwellSegment(cursor, block, customM.dwellSec());
                            }
                            if (!customM.message().isEmpty()) {
                                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.INFO,
                                        code, customM.message(), block.rawLine);
                            }
                        }
                        if (customM.pause() && !programMode) {
                            state.setStatus(MachineState.ControllerStatus.PAUSE);
                        }
                        continue;
                    }
                    switch (code) {
                        case "M0" -> hasM0 = true;
                        case "M1" -> hasM1 = true;
                        case "M2", "M30" -> hasM2OrM30 = true;
                        case "M3" -> { if (!mstLock) spindleCmd = 3; }
                        case "M4" -> { if (!mstLock) spindleCmd = 4; }
                        case "M5" -> { if (!mstLock) spindleCmd = 5; }
                        case "M6" -> { if (!mstLock) hasM6 = true; }
                        case "M7" -> { if (!mstLock) state.setCoolantMode(MachineState.CoolantMode.MIST); }
                        case "M8" -> { if (!mstLock) state.setCoolantMode(MachineState.CoolantMode.FLOOD); }
                        case "M9" -> { if (!mstLock) state.setCoolantMode(MachineState.CoolantMode.OFF); }
                        case "M82" -> state.setExtruderAbsoluteMode(true);
                        case "M83" -> state.setExtruderAbsoluteMode(false);
                        case "M84", "M18" -> { /* Steppers disabled */ }
                        case "M98" -> hasM98 = true;
                        case "M99" -> hasM99 = true;
                        case "M104" -> hasM104 = true;
                        case "M109" -> hasM109 = true;
                        case "M140" -> hasM140 = true;
                        case "M190" -> hasM190 = true;
                        case "M106" -> hasM106 = true;
                        case "M107" -> hasM107 = true;
                        case "M220" -> hasM220 = true;
                        case "M221" -> hasM221 = true;
                        case "M105", "M114", "M115", "M117", "M119" -> { /* Informational M-codes */ }
                        default -> {
                            int mMacroO = (programMode && template_.enableMacros())
                                    ? FanucParameters.resolveCustomMCodeMacro(
                                            state.systemVariableProfile(), state.parameters(), mNum)
                                    : -1;
                            int mSubO = (programMode && template_.enableSubprograms())
                                    ? FanucParameters.resolveCustomMCodeSubprogram(
                                            state.systemVariableProfile(), state.parameters(), mNum)
                                    : -1;
                            if (mMacroO >= 0) {
                                customMMacroO = mMacroO;
                            } else if (mSubO >= 0) {
                                customMSubO = mSubO;
                            } else if (template_.strictUnknownCodes()) {
                                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR,
                                        "UNKNOWN_M", "Unsupported M-code: " + code, block.rawLine);
                            } else {
                                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.WARNING,
                                        "UNSUPPORTED_M", "Ignored M-code: " + code, block.rawLine);
                            }
                        }
                    }
                }
                default -> {
                    // Other words (e.g. U, V, W) ignored politely
                }
            }
        }

        // Parameter Entry Mode (G10 L50 / G10 L52 ... G11)
        if (cursor.paramEntryMode) {
            if (hasG11) {
                cursor.paramEntryMode = false;
                return;
            }
            if ((block.nNumber >= 0) && (rVal != null)) {
                int axis = (pVal != null) ? (int) Math.rint(pVal) : 0;
                double val = rVal;
                if (FanucParameters.isBitParameter(state.systemVariableProfile(), block.nNumber)) {
                    Matcher rm = RAW_R_TOKEN.matcher(block.rawLine);
                    if (rm.find()) {
                        val = FanucParameters.parseBitString(rm.group(1));
                    }
                } else {
                    Matcher rnm = RAW_R_NUMBER.matcher(block.rawLine);
                    if (rnm.find()) {
                        try {
                            val = Double.parseDouble(rnm.group(1));
                        } catch (NumberFormatException ignored) {
                            // keep parsed rVal
                        }
                    }
                }
                state.setParameter(block.nNumber, axis, val);
            }
            return;
        }
        if (hasG11) {
            return;
        }

        // G10 L50 / L52 programmable parameter input entry
        if (hasG10 && (lVal != null)) {
            int lNum = (int) Math.rint(lVal);
            if (lNum == 50) {
                if (FanucParameters.supportsG10L50(state.systemVariableProfile())) {
                    cursor.paramEntryMode = true;
                } else {
                    addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "PARAMETER",
                            "G10 L50 is not supported on " + state.systemVariableProfile().name(), block.rawLine);
                }
                return;
            }
            if (lNum == 52) {
                if (FanucParameters.supportsG10L52(state.systemVariableProfile())) {
                    cursor.paramEntryMode = true;
                } else {
                    addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "PARAMETER",
                            "G10 L52 is not supported on " + state.systemVariableProfile().name(), block.rawLine);
                }
                return;
            }
        }

        // Custom G-code / M-code macro calls from Fanuc parameters
        if (customGMacroO >= 0) {
            Map<Integer, Double> macroArgs = extractMacroArgs(block.words);
            invokeSubOrMacroLocked(cursor, block, customGMacroO, 1, true, macroArgs);
            return;
        }
        if (customMMacroO >= 0) {
            Map<Integer, Double> macroArgs = extractMacroArgs(block.words);
            invokeSubOrMacroLocked(cursor, block, customMMacroO, 1, true, macroArgs);
            return;
        }
        if (customMSubO >= 0) {
            invokeSubOrMacroLocked(cursor, block, customMSubO, 1, false, null);
            return;
        }
        if (triggerTSub && (tVal != null)) {
            if (programIndex_.containsKey(9000) || programMemoryByO_.containsKey(9000)) {
                state.commonVariables().put(149, (double) tVal);
                invokeSubOrMacroLocked(cursor, block, 9000, 1, false, null);
                return;
            }
        }

        // Extended work coordinate system G54.1 P1-P300
        if (hasG54Dot1 && (pVal != null)) {
            int pIdx = (int) Math.rint(pVal);
            int maxExt = FanucVariableMap.maxExtWorkOffsets(state.systemVariableProfile());
            if ((pIdx >= 1) && (pIdx <= Math.max(48, maxExt))) {
                state.setActiveExtWorkP(pIdx);
                state.setActiveWorkCs("G54.1 P" + pIdx);
            }
        }

        // Fanuc G65 Macro Call (push local arguments #1-#33 without triggering block motion)
        if (programMode && hasG65 && template_.enableMacros()) {
            if (pVal == null) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "MACRO",
                        "G65 macro call missing P program number", block.rawLine);
                return;
            }
            int subProg = (int) Math.rint(pVal);
            int repeats = (lVal != null) ? Math.max(1, (int) Math.rint(lVal)) : 1;
            Map<Integer, Double> macroArgs = extractMacroArgs(block.words);
            invokeSubOrMacroLocked(cursor, block, subProg, repeats, true, macroArgs);
            return;
        }

        // Apply post-word tool length / cutter comp indices if G43/G41/G42 appeared before H/D
        if (state.toolLengthCompActive() && (hVal != null)) {
            state.setToolLengthH(hVal);
        }
        if (dVal != null) {
            state.setCutterCompD(dVal);
        }

        double unitScale = (state.units() == GCodeTemplate.Units.INCH) ? MM_PER_INCH : 1.0d;

        // Feed rate update
        if (fVal != null) {
            if (fVal < 0.0d) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "FEED",
                        "Negative feed rate F" + fVal, block.rawLine);
            } else {
                double feedMm = fVal * unitScale;
                if (state.feedPerRevMode() && (state.spindleRpm() > 0.0d)) {
                    feedMm *= state.spindleRpm();
                }
                double maxFeed = FanucParameters.effectiveMaxCuttingFeed(
                        state.systemVariableProfile(), state.parameters(), template_.maxFeedMmPerMin());
                feedMm = Math.min(feedMm, maxFeed);
                state.setFeedMmPerMin(feedMm);
            }
        }

        // Override M-codes (M220/M221)
        if (hasM220 && (sVal != null) && (sVal > 0.0d)) {
            state.setFeedOverridePercent(sVal);
        }
        if (hasM221 && (sVal != null) && (sVal > 0.0d)) {
            state.setFlowOverridePercent(sVal);
        }

        // Spindle / laser power update (skip when S belongs to 3D-printer thermal/fan/override M-codes or MST lock)
        boolean sUsedByMCode = hasM104 || hasM109 || hasM140 || hasM190 || hasM106 || hasM220 || hasM221;
        if ((sVal != null) && !sUsedByMCode && !mstLock) {
            double maxRpm = FanucParameters.effectiveMaxSpindleRpm(
                    state.systemVariableProfile(), state.parameters(), template_.maxSpindleRpm());
            double rpm = Math.max(0.0d, (maxRpm > 0.0d) ? Math.min(sVal, maxRpm) : sVal);
            state.setSpindleRpm(rpm);
            if (template_.laserMode() && (maxRpm > 0.0d)) {
                double pwr = Math.max(0.0d, Math.min(1.0d, rpm / maxRpm));
                state.setLaserPower(state.spindleMode() == MachineState.SpindleMode.OFF ? 0.0d : pwr);
            }
        }
        if (spindleCmd == 3) {
            state.setSpindleMode(MachineState.SpindleMode.CW);
            if (template_.laserMode() && (template_.maxSpindleRpm() > 0.0d)) {
                state.setLaserPower(Math.max(0.0d, Math.min(1.0d, state.spindleRpm() / template_.maxSpindleRpm())));
            }
        } else if (spindleCmd == 4) {
            state.setSpindleMode(MachineState.SpindleMode.CCW);
            if (template_.laserMode() && (template_.maxSpindleRpm() > 0.0d)) {
                state.setLaserPower(Math.max(0.0d, Math.min(1.0d, state.spindleRpm() / template_.maxSpindleRpm())));
            }
        } else if (spindleCmd == 5) {
            state.setSpindleMode(MachineState.SpindleMode.OFF);
            state.setLaserPower(0.0d);
        }

        // 3D Printer thermal / fan updates
        if (hasM104 || hasM109) {
            double target = (sVal != null) ? sVal : 0.0d;
            state.setHotendTargetC(target);
            if (hasM109) {
                double diff = Math.abs(target - state.hotendTempC());
                double rampSec = diff / Math.max(1.0d, template_.heaterRampDegPerSec());
                state.setHotendTempC(target);
                if (rampSec > 0.01d) {
                    appendDwellSegment(cursor, block, rampSec);
                }
            } else {
                state.setHotendTempC(target);
            }
        }
        if (hasM140 || hasM190) {
            double target = (sVal != null) ? sVal : 0.0d;
            state.setBedTargetC(target);
            if (hasM190) {
                double diff = Math.abs(target - state.bedTempC());
                double rampSec = diff / Math.max(1.0d, template_.heaterRampDegPerSec() * 0.5d);
                state.setBedTempC(target);
                if (rampSec > 0.01d) {
                    appendDwellSegment(cursor, block, rampSec);
                }
            } else {
                state.setBedTempC(target);
            }
        }
        if (hasM107) {
            state.setFanSpeed(0);
        } else if (hasM106) {
            state.setFanSpeed((sVal != null) ? (int) Math.max(0, Math.min(255, Math.rint(sVal))) : 255);
        }

        // Tool change M6
        if (hasM6 && !mstLock) {
            int nextTool = (tVal != null) ? tVal : state.pendingTool();
            state.setActiveTool(nextTool);
            cursor.toolsUsed.add(nextTool);
            ToolpathSegment seg = new ToolpathSegment.Builder()
                    .index(cursor.segments.size())
                    .lineNumber(block.lineNumber)
                    .nNumber(block.nNumber)
                    .type(ToolpathSegment.SegmentType.TOOL_CHANGE)
                    .startWork(state.wx(), state.wy(), state.wz(), state.wa(), state.e())
                    .endWork(state.wx(), state.wy(), state.wz(), state.wa(), state.e())
                    .startMachine(state.mx(), state.my(), state.mz())
                    .endMachine(state.mx(), state.my(), state.mz())
                    .toolNumber(nextTool)
                    .durationSec(1.0d)
                    .startTimeSec(state.elapsedTimeSec())
                    .endTimeSec(state.elapsedTimeSec() + 1.0d)
                    .programContext(state.activeProgramId(), state.currentProgramNumber(),
                            cursor.inMemoryProgram ? "MEMORY" : "BUFFER")
                    .build();
            cursor.segments.add(seg);
            state.addElapsedTimeSec(1.0d);
        }

        // G10 L10-L13 tool offset programming
        if (hasG10 && (lVal != null) && (pVal != null) && (rVal != null)) {
            int lNum = (int) Math.rint(lVal);
            int pNum = (int) Math.rint(pVal);
            if ((lNum >= 10) && (lNum <= 13) && (pNum > 0)) {
                double rMm = rVal * unitScale;
                boolean abs = state.absoluteMode();
                switch (lNum) {
                    case 10 -> {
                        GCodeTemplate.ToolSpec ex = state.toolTable().get(pNum);
                        double cur = (ex != null) ? ex.lengthOffset() : 0.0d;
                        setToolLengthSafe(state, pNum, abs ? rMm : (cur + rMm));
                    }
                    case 11 -> {
                        double cur = state.lengthWearOffsets().getOrDefault(pNum, 0.0d);
                        state.lengthWearOffsets().put(pNum, abs ? rMm : (cur + rMm));
                    }
                    case 12 -> {
                        Double cur = state.radiusGeomOffsets().get(pNum);
                        double prev = (cur != null) ? cur : 0.0d;
                        setToolRadiusSafe(state, pNum, abs ? rMm : (prev + rMm));
                    }
                    case 13 -> {
                        double cur = state.radiusWearOffsets().getOrDefault(pNum, 0.0d);
                        state.radiusWearOffsets().put(pNum, abs ? rMm : (cur + rMm));
                    }
                    default -> {
                    }
                }
                return;
            }
        }

        // G10 L2 / L20 work offset programming
        if (hasG10 && (pVal != null)) {
            int pIdx = (int) Math.rint(pVal);
            if ((pIdx >= 1) && (pIdx <= 6)) {
                String cs = "G" + (53 + pIdx);
                if (xVal != null) state.setWorkOffset(cs, "X", xVal * unitScale);
                if (yVal != null) state.setWorkOffset(cs, "Y", yVal * unitScale);
                if (zVal != null) state.setWorkOffset(cs, "Z", zVal * unitScale);
                if (aVal != null) state.setWorkOffset(cs, "A", aVal);
            }
            return;
        }

        // G92 / G92.1 coordinate offset
        if (hasG92Clear) {
            state.clearG92Offsets();
            return;
        }
        if (hasG92) {
            if (xVal != null) {
                double wxTarget = state.diameterMode() ? (xVal * unitScale * 0.5d) : (xVal * unitScale);
                double wcsX = state.getWorkOffsetMap(state.activeWorkCs()).getOrDefault("X", 0.0d);
                state.setG92Offset("X", state.mx() - wcsX - wxTarget);
            }
            if (yVal != null) {
                double wcsY = state.getWorkOffsetMap(state.activeWorkCs()).getOrDefault("Y", 0.0d);
                state.setG92Offset("Y", state.my() - wcsY - yVal * unitScale);
            }
            if (zVal != null) {
                double wcsZ = state.getWorkOffsetMap(state.activeWorkCs()).getOrDefault("Z", 0.0d);
                state.setG92Offset("Z", state.mz() - wcsZ - state.activeToolLengthOffset() - zVal * unitScale);
            }
            if (eVal != null) {
                state.setE(eVal * unitScale);
            }
            return;
        }

        // G4 Dwell
        if (hasG4) {
            double sec = 0.0d;
            if (sVal != null) {
                sec = Math.max(0.0d, sVal);
            } else if (pVal != null) {
                if ((template_.dialect() == GCodeTemplate.Dialect.GRBL)
                        || (template_.dialect() == GCodeTemplate.Dialect.MARLIN)) {
                    sec = Math.max(0.0d, pVal / 1000.0d);
                } else {
                    sec = Math.max(0.0d, pVal);
                }
            }
            if (sec > 0.0d) {
                appendDwellSegment(cursor, block, sec);
            }
            return;
        }

        // G28 / G30 Home return
        if (hasG28 || hasG30) {
            double hx = template_.homePosition().getOrDefault("X", 0.0d);
            double hy = template_.homePosition().getOrDefault("Y", 0.0d);
            double hz = template_.homePosition().getOrDefault("Z", 0.0d);
            if (!hasMoveTrigger) {
                appendLinearMoveMachine(cursor, block, ToolpathSegment.SegmentType.HOME,
                        hx, hy, hz, state.ma(), state.e(), template_.rapidFeedMmPerMin());
            } else {
                double tx = (xVal != null) ? hx : state.mx();
                double ty = (yVal != null) ? hy : state.my();
                double tz = (zVal != null) ? hz : state.mz();
                appendLinearMoveMachine(cursor, block, ToolpathSegment.SegmentType.HOME,
                        tx, ty, tz, state.ma(), state.e(), template_.rapidFeedMmPerMin());
            }
            return;
        }

        // Motion & Canned Cycles
        String effectiveMotion = (pendingMotion != null) ? pendingMotion : state.motionMode();
        if (!"G80".equals(effectiveMotion) && (hasMoveTrigger || (pendingMotion != null && isMotionCode(pendingMotion)))) {
            if (isCannedCycle(effectiveMotion)) {
                executeCannedCycle(cursor, block, effectiveMotion, xVal, yVal, zVal, rVal, qVal, pVal, lVal, unitScale);
            } else if ("G2".equals(effectiveMotion) || "G3".equals(effectiveMotion)) {
                executeArcMove(cursor, block, "G2".equals(effectiveMotion),
                        xVal, yVal, zVal, aVal, eVal, iVal, jVal, kVal, rVal, unitScale, hasG53);
            } else {
                boolean isRapid = "G0".equals(effectiveMotion);
                executeLinearMove(cursor, block, isRapid, xVal, yVal, zVal, aVal, eVal, unitScale, hasG53);
            }
        }

        // Program flow: Subprograms & End
        if (programMode && hasM98 && template_.enableSubprograms() && (pVal != null)) {
            int subProg = (int) Math.rint(pVal);
            int repeats = (lVal != null) ? Math.max(1, (int) Math.rint(lVal)) : 1;
            invokeSubOrMacroLocked(cursor, block, subProg, repeats, false, null);
        } else if (programMode && hasM99) {
            if (!cursor.callStack.isEmpty()) {
                SubFrame frame = cursor.callStack.pop();
                if (frame.macroCall()) {
                    state.popLocalScope();
                }
                if (frame.remainingRepeats() > 0) {
                    if (frame.macroCall()) {
                        state.pushLocalScope(frame.macroArgs());
                    }
                    cursor.callStack.push(new SubFrame(
                            frame.returnLines(), frame.returnNIndex(), frame.returnPc(),
                            frame.returnProgNum(), frame.returnProgId(), frame.returnInMemory(),
                            frame.callerLineNumber(), frame.remainingRepeats() - 1,
                            frame.subLines(), frame.subNIndex(), frame.startPc(),
                            frame.subProgNum(), frame.subProgId(), frame.subInMemory(),
                            frame.macroCall(), frame.macroArgs()));
                    cursor.activeLines = frame.subLines();
                    cursor.activeNIndex = frame.subNIndex();
                    cursor.pc = frame.startPc();
                    cursor.inMemoryProgram = frame.subInMemory();
                    state.setCurrentProgramNumber(frame.subProgNum());
                    state.setActiveProgramId(frame.subProgId());
                    state.setTotalLines(frame.subLines().size());
                    state.setCurrentLine(frame.subLines().isEmpty()
                            ? 0 : Math.min(frame.subLines().size(), frame.startPc() + 1));
                } else {
                    cursor.activeLines = frame.returnLines();
                    cursor.activeNIndex = frame.returnNIndex();
                    cursor.pc = frame.returnPc();
                    cursor.inMemoryProgram = frame.returnInMemory();
                    state.setCurrentProgramNumber(frame.returnProgNum());
                    state.setActiveProgramId(frame.returnProgId());
                    state.popCallFrame();
                    state.setTotalLines(frame.returnLines().size());
                    state.setCurrentLine(Math.max(0, Math.min(frame.returnLines().size(), frame.callerLineNumber())));
                }
            } else {
                cursor.ended = true;
            }
        }

        if (hasM0) {
            if (programMode) {
                cursor.stopPoints.add(new StopPoint(state.elapsedTimeSec(), block.lineNumber, "M00", false));
                cursor.stopRequested = true;
                cursor.stopReason = "M00";
            } else {
                state.setStatus(MachineState.ControllerStatus.PAUSE);
                state.setPauseReason("M00");
            }
        } else if (hasM1) {
            if (programMode) {
                cursor.stopPoints.add(new StopPoint(state.elapsedTimeSec(), block.lineNumber, "M01", true));
                if (optionalSwitches_.optionalStop()) {
                    cursor.stopRequested = true;
                    cursor.stopReason = "M01";
                }
            } else if (optionalSwitches_.optionalStop()) {
                state.setStatus(MachineState.ControllerStatus.PAUSE);
                state.setPauseReason("M01");
            }
        }
        if (hasM2OrM30) {
            state.incrementPartsMachined();
            if (programMode) {
                cursor.ended = true;
            } else {
                state.setStatus(MachineState.ControllerStatus.END);
            }
        }
    }

    private void executeLinearMove(ExecutionCursor cursor, GCodeParser.ParsedBlock block,
            boolean isRapid, Double xVal, Double yVal, Double zVal, Double aVal, Double eVal,
            double unitScale, boolean machineCoords) {
        MachineState state = cursor.state;
        double startWx = state.wx();
        double startWy = state.wy();
        double startWz = state.wz();
        double startWa = state.wa();
        double startE = state.e();

        double targetMx = state.mx();
        double targetMy = state.my();
        double targetMz = state.mz();
        double targetMa = state.ma();
        double targetE = state.e();

        if (machineCoords) {
            if (xVal != null) {
                double sx = state.diameterMode() ? (xVal * unitScale * 0.5d) : (xVal * unitScale);
                targetMx = state.absoluteMode() ? sx : (state.mx() + sx);
            }
            if (yVal != null) {
                double sy = yVal * unitScale;
                targetMy = state.absoluteMode() ? sy : (state.my() + sy);
            }
            if (zVal != null) {
                double sz = zVal * unitScale;
                targetMz = state.absoluteMode() ? sz : (state.mz() + sz);
            }
            if (aVal != null) {
                targetMa = state.absoluteMode() ? aVal : (state.ma() + aVal);
            }
        } else {
            double wx = startWx;
            double wy = startWy;
            double wz = startWz;
            double wa = startWa;
            if (xVal != null) {
                double sx = state.diameterMode() ? (xVal * unitScale * 0.5d) : (xVal * unitScale);
                wx = state.absoluteMode() ? sx : (startWx + sx);
            }
            if (yVal != null) {
                double sy = yVal * unitScale;
                wy = state.absoluteMode() ? sy : (startWy + sy);
            }
            if (zVal != null) {
                double sz = zVal * unitScale;
                wz = state.absoluteMode() ? sz : (startWz + sz);
            }
            if (aVal != null) {
                wa = state.absoluteMode() ? aVal : (startWa + aVal);
            }
            targetMx = wx + state.workOffset("X");
            targetMy = wy + state.workOffset("Y");
            targetMz = wz + state.workOffset("Z");
            targetMa = wa + state.workOffset("A");
        }

        double deltaE = 0.0d;
        if (eVal != null) {
            double scaledE = eVal * unitScale * (state.flowOverridePercent() / 100.0d);
            if (state.extruderAbsoluteMode() && state.absoluteMode()) {
                deltaE = scaledE - startE;
                targetE = scaledE;
            } else {
                deltaE = scaledE;
                targetE = startE + scaledE;
            }
        }

        double dx = targetMx - state.mx();
        double dy = targetMy - state.my();
        double dz = targetMz - state.mz();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double feed = isRapid
                ? template_.rapidFeedMmPerMin() * (state.rapidOverridePercent() / 100.0d)
                : effectiveFeedMmPerMin(cursor, block);
        double durSec = (dist > 1e-9d)
                ? (dist / Math.max(1.0d, feed)) * 60.0d
                : ((Math.abs(deltaE) > 1e-6d) ? (Math.abs(deltaE) / Math.max(1.0d, feed)) * 60.0d : 0.0d);

        ToolpathSegment.SegmentType segType;
        if (isRapid) {
            segType = ToolpathSegment.SegmentType.RAPID;
        } else if ((template_.machineType() == GCodeTemplate.MachineType.PRINTER_3D) && (deltaE > 1e-6d)) {
            segType = ToolpathSegment.SegmentType.EXTRUDE;
        } else if (template_.laserMode()
                && (state.spindleMode() != MachineState.SpindleMode.OFF)
                && (state.laserPower() > 0.0d)) {
            segType = ToolpathSegment.SegmentType.LASER_CUT;
        } else {
            segType = ToolpathSegment.SegmentType.LINEAR;
        }

        if (!checkSoftLimits(cursor, block, targetMx, targetMy, targetMz, targetMa)) {
            return;
        }

        double endWx = targetMx - state.workOffset("X");
        double endWy = targetMy - state.workOffset("Y");
        double endWz = targetMz - state.workOffset("Z");
        double endWa = targetMa - state.workOffset("A");

        ToolpathSegment seg = new ToolpathSegment.Builder()
                .index(cursor.segments.size())
                .lineNumber(block.lineNumber)
                .nNumber(block.nNumber)
                .type(segType)
                .startWork(startWx, startWy, startWz, startWa, startE)
                .endWork(endWx, endWy, endWz, endWa, targetE)
                .startMachine(state.mx(), state.my(), state.mz())
                .endMachine(targetMx, targetMy, targetMz)
                .feedMmPerMin(feed)
                .spindleRpm(state.spindleRpm())
                .spindleOn(state.spindleMode() != MachineState.SpindleMode.OFF)
                .laserPower(isRapid ? 0.0d : state.laserPower())
                .toolNumber(state.activeTool())
                .lengthMm(dist)
                .durationSec(durSec)
                .startTimeSec(state.elapsedTimeSec())
                .endTimeSec(state.elapsedTimeSec() + durSec)
                .extrusionMm(deltaE)
                .programContext(state.activeProgramId(), state.currentProgramNumber(),
                        cursor.inMemoryProgram ? "MEMORY" : "BUFFER")
                .build();

        cursor.segments.add(seg);
        state.setMachinePosition(targetMx, targetMy, targetMz, targetMa, targetE);
        state.addElapsedTimeSec(durSec);
        if (isRapid) {
            state.addRapidDistanceMm(dist);
        } else {
            state.addCutDistanceMm(dist);
            if (deltaE > 0.0d) {
                state.addExtrudeDistanceMm(dist);
                state.addFilamentMm(deltaE);
            }
        }
        cursor.recordPoint(endWx, endWy, endWz, seg.isCuttingMove());
    }

    private void executeArcMove(ExecutionCursor cursor, GCodeParser.ParsedBlock block, boolean cw,
            Double xVal, Double yVal, Double zVal, Double aVal, Double eVal,
            Double iVal, Double jVal, Double kVal, Double rVal, double unitScale, boolean machineCoords) {
        MachineState state = cursor.state;
        double wx0 = state.wx();
        double wy0 = state.wy();
        double wz0 = state.wz();
        double wa0 = state.wa();
        double e0 = state.e();

        double wx1 = wx0;
        double wy1 = wy0;
        double wz1 = wz0;
        double wa1 = wa0;

        if (machineCoords) {
            if (xVal != null) {
                double sx = state.diameterMode() ? (xVal * unitScale * 0.5d) : (xVal * unitScale);
                wx1 = (state.absoluteMode() ? sx : (state.mx() + sx)) - state.workOffset("X");
            }
            if (yVal != null) {
                double sy = yVal * unitScale;
                wy1 = (state.absoluteMode() ? sy : (state.my() + sy)) - state.workOffset("Y");
            }
            if (zVal != null) {
                double sz = zVal * unitScale;
                wz1 = (state.absoluteMode() ? sz : (state.mz() + sz)) - state.workOffset("Z");
            }
        } else {
            if (xVal != null) {
                double sx = state.diameterMode() ? (xVal * unitScale * 0.5d) : (xVal * unitScale);
                wx1 = state.absoluteMode() ? sx : (wx0 + sx);
            }
            if (yVal != null) {
                double sy = yVal * unitScale;
                wy1 = state.absoluteMode() ? sy : (wy0 + sy);
            }
            if (zVal != null) {
                double sz = zVal * unitScale;
                wz1 = state.absoluteMode() ? sz : (wz0 + sz);
            }
            if (aVal != null) {
                wa1 = state.absoluteMode() ? aVal : (wa0 + aVal);
            }
        }

        GCodeTemplate.Plane plane = state.plane();
        double u0, v0, u1, v1, hel0, hel1;
        Double offU, offV;
        switch (plane) {
            case ZX -> {
                u0 = wz0; v0 = wx0;
                u1 = wz1; v1 = wx1;
                hel0 = wy0; hel1 = wy1;
                offU = (kVal != null) ? kVal * unitScale : null;
                offV = (iVal != null) ? (state.diameterMode() ? iVal * unitScale * 0.5d : iVal * unitScale) : null;
            }
            case YZ -> {
                u0 = wy0; v0 = wz0;
                u1 = wy1; v1 = wz1;
                hel0 = wx0; hel1 = wx1;
                offU = (jVal != null) ? jVal * unitScale : null;
                offV = (kVal != null) ? kVal * unitScale : null;
            }
            default -> {
                u0 = wx0; v0 = wy0;
                u1 = wx1; v1 = wy1;
                hel0 = wz0; hel1 = wz1;
                offU = (iVal != null) ? iVal * unitScale : null;
                offV = (jVal != null) ? jVal * unitScale : null;
            }
        }

        double cu, cv, radius;
        if (rVal != null) {
            double r = rVal * unitScale;
            double du = u1 - u0;
            double dv = v1 - v0;
            double chord = Math.hypot(du, dv);
            if (chord < 1e-6d) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "ARC",
                        "R-format arc cannot specify a full 360-degree circle", block.rawLine);
                return;
            }
            double absR = Math.abs(r);
            if (chord > 2.0d * absR + 0.05d) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "ARC",
                        "Arc radius R is smaller than half the chord length", block.rawLine);
                return;
            }
            double h = Math.sqrt(Math.max(0.0d, absR * absR - (chord * chord) / 4.0d));
            double midU = (u0 + u1) * 0.5d;
            double midV = (v0 + v1) * 0.5d;
            double perpU = -dv / chord;
            double perpV = du / chord;
            boolean flip = (cw && (r > 0.0d)) || (!cw && (r < 0.0d));
            double sign = flip ? -1.0d : 1.0d;
            cu = midU + sign * h * perpU;
            cv = midV + sign * h * perpV;
            radius = absR;
        } else {
            double duOff = (offU != null) ? offU : 0.0d;
            double dvOff = (offV != null) ? offV : 0.0d;
            if ((offU == null) && (offV == null)) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "ARC",
                        "Arc block missing I/J/K center offsets or R radius", block.rawLine);
                return;
            }
            if (state.arcIncrementalMode()) {
                cu = u0 + duOff;
                cv = v0 + dvOff;
            } else {
                cu = duOff;
                cv = dvOff;
            }
            double r0 = Math.hypot(u0 - cu, v0 - cv);
            double r1 = Math.hypot(u1 - cu, v1 - cv);
            if (r0 < 1e-6d) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "ARC",
                        "Zero-radius arc", block.rawLine);
                return;
            }
            if (Math.abs(r0 - r1) > 0.5d) {
                addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.WARNING, "ARC_RADIUS",
                        String.format(Locale.ROOT, "Arc start/end radius mismatch (%.3f vs %.3f mm)", r0, r1),
                        block.rawLine);
            }
            radius = r0;
        }

        double startAngle = Math.atan2(v0 - cv, u0 - cu);
        double endAngle = Math.atan2(v1 - cv, u1 - cu);
        double sweep = endAngle - startAngle;
        boolean fullCircle = Math.hypot(u1 - u0, v1 - v0) < 1e-5d;
        if (fullCircle) {
            sweep = cw ? -2.0d * Math.PI : 2.0d * Math.PI;
        } else if (cw) {
            while (sweep >= 0.0d) {
                sweep -= 2.0d * Math.PI;
            }
        } else {
            while (sweep <= 0.0d) {
                sweep += 2.0d * Math.PI;
            }
        }

        double cx, cy, cz;
        switch (plane) {
            case ZX -> { cz = cu; cx = cv; cy = hel0; }
            case YZ -> { cy = cu; cz = cv; cx = hel0; }
            default -> { cx = cu; cy = cv; cz = hel0; }
        }

        double arcLen2d = Math.abs(sweep) * radius;
        double dHel = hel1 - hel0;
        double lengthMm = Math.hypot(arcLen2d, dHel);
        double feed = effectiveFeedMmPerMin(cursor, block);
        double durSec = (lengthMm / Math.max(1.0d, feed)) * 60.0d;

        double targetMx = wx1 + state.workOffset("X");
        double targetMy = wy1 + state.workOffset("Y");
        double targetMz = wz1 + state.workOffset("Z");
        double targetMa = wa1 + state.workOffset("A");

        if (!checkSoftLimits(cursor, block, targetMx, targetMy, targetMz, targetMa)) {
            return;
        }

        double deltaE = 0.0d;
        double targetE = e0;
        if (eVal != null) {
            double scaledE = eVal * unitScale * (state.flowOverridePercent() / 100.0d);
            if (state.extruderAbsoluteMode() && state.absoluteMode()) {
                deltaE = scaledE - e0;
                targetE = scaledE;
            } else {
                deltaE = scaledE;
                targetE = e0 + scaledE;
            }
        }

        ToolpathSegment seg = new ToolpathSegment.Builder()
                .index(cursor.segments.size())
                .lineNumber(block.lineNumber)
                .nNumber(block.nNumber)
                .type(cw ? ToolpathSegment.SegmentType.ARC_CW : ToolpathSegment.SegmentType.ARC_CCW)
                .startWork(wx0, wy0, wz0, wa0, e0)
                .endWork(wx1, wy1, wz1, wa1, targetE)
                .startMachine(state.mx(), state.my(), state.mz())
                .endMachine(targetMx, targetMy, targetMz)
                .arc(plane, cx, cy, cz, radius, startAngle, sweep)
                .feedMmPerMin(feed)
                .spindleRpm(state.spindleRpm())
                .spindleOn(state.spindleMode() != MachineState.SpindleMode.OFF)
                .laserPower(state.laserPower())
                .toolNumber(state.activeTool())
                .lengthMm(lengthMm)
                .durationSec(durSec)
                .startTimeSec(state.elapsedTimeSec())
                .endTimeSec(state.elapsedTimeSec() + durSec)
                .extrusionMm(deltaE)
                .programContext(state.activeProgramId(), state.currentProgramNumber(),
                        cursor.inMemoryProgram ? "MEMORY" : "BUFFER")
                .build();

        cursor.segments.add(seg);
        state.setMachinePosition(targetMx, targetMy, targetMz, targetMa, targetE);
        state.addElapsedTimeSec(durSec);
        state.addCutDistanceMm(lengthMm);
        if (deltaE > 0.0d) {
            state.addExtrudeDistanceMm(lengthMm);
            state.addFilamentMm(deltaE);
        }
        for (double[] pt : seg.samplePolyline(template_.arcSegmentToleranceMm())) {
            cursor.recordPoint(pt[0], pt[1], pt[2], true);
        }
    }

    private void executeCannedCycle(ExecutionCursor cursor, GCodeParser.ParsedBlock block, String mode,
            Double xVal, Double yVal, Double zVal, Double rVal, Double qVal, Double pVal, Double lVal,
            double unitScale) {
        MachineState state = cursor.state;
        if (zVal != null) state.setCannedZ(state.absoluteMode() ? (zVal * unitScale) : (state.wz() + zVal * unitScale));
        if (rVal != null) state.setCannedR(state.absoluteMode() ? (rVal * unitScale) : (state.wz() + rVal * unitScale));
        if (qVal != null) state.setCannedQ(Math.abs(qVal * unitScale));
        if (pVal != null) state.setCannedP(Math.max(0.0d, pVal));

        int repeats = (lVal != null) ? Math.max(0, (int) Math.rint(lVal)) : 1;
        if (repeats == 0) {
            return;
        }
        double initialZ = state.wz();
        double rZ = state.cannedR();
        double finalZ = state.cannedZ();
        double retractZ = state.cannedInitialRetract() ? Math.max(initialZ, rZ) : rZ;
        double feed = effectiveFeedMmPerMin(cursor, block);
        double rapid = template_.rapidFeedMmPerMin() * (state.rapidOverridePercent() / 100.0d);

        for (int rep = 0; rep < repeats; rep++) {
            double holeX = state.wx();
            double holeY = state.wy();
            if (xVal != null) {
                holeX = state.absoluteMode() ? (xVal * unitScale) : (holeX + xVal * unitScale);
            }
            if (yVal != null) {
                holeY = state.absoluteMode() ? (yVal * unitScale) : (holeY + yVal * unitScale);
            }
            // Rapid XY to hole center
            appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.RAPID, holeX, holeY, state.wz(), rapid);
            // Rapid Z to R plane
            appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.RAPID, holeX, holeY, rZ, rapid);

            if (("G83".equals(mode) || "G73".equals(mode)) && (state.cannedQ() > 1e-6d) && (rZ > finalZ)) {
                double peck = state.cannedQ();
                double curZ = rZ;
                while (curZ > finalZ + 1e-6d) {
                    double nextZ = Math.max(finalZ, curZ - peck);
                    appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.LINEAR, holeX, holeY, nextZ, feed);
                    if (nextZ > finalZ + 1e-6d) {
                        double chipRetract = "G83".equals(mode) ? rZ : Math.min(rZ, nextZ + 1.0d);
                        appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.RAPID, holeX, holeY, chipRetract, rapid);
                        appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.RAPID,
                                holeX, holeY, Math.min(rZ, nextZ + 0.5d), rapid);
                    }
                    curZ = nextZ;
                }
            } else {
                appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.LINEAR, holeX, holeY, finalZ, feed);
            }

            if ("G82".equals(mode) && (state.cannedP() > 0.0d)) {
                double dwell = (state.cannedP() > 50.0d) ? state.cannedP() / 1000.0d : state.cannedP();
                appendDwellSegment(cursor, block, dwell);
            }
            if ("G85".equals(mode)) {
                appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.LINEAR, holeX, holeY, retractZ, feed);
            } else {
                appendWorkLinear(cursor, block, ToolpathSegment.SegmentType.RAPID, holeX, holeY, retractZ, rapid);
            }
        }
    }

    private void appendWorkLinear(ExecutionCursor cursor, GCodeParser.ParsedBlock block,
            ToolpathSegment.SegmentType type, double wx1, double wy1, double wz1, double feed) {
        MachineState state = cursor.state;
        double mx1 = wx1 + state.workOffset("X");
        double my1 = wy1 + state.workOffset("Y");
        double mz1 = wz1 + state.workOffset("Z");
        appendLinearMoveMachine(cursor, block, type, mx1, my1, mz1, state.ma(), state.e(), feed);
    }

    private void appendLinearMoveMachine(ExecutionCursor cursor, GCodeParser.ParsedBlock block,
            ToolpathSegment.SegmentType type, double mx1, double my1, double mz1, double ma1, double e1, double feed) {
        MachineState state = cursor.state;
        if (!checkSoftLimits(cursor, block, mx1, my1, mz1, ma1)) {
            return;
        }
        double dx = mx1 - state.mx();
        double dy = my1 - state.my();
        double dz = mz1 - state.mz();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double durSec = (dist / Math.max(1.0d, feed)) * 60.0d;
        double wx0 = state.wx(), wy0 = state.wy(), wz0 = state.wz(), wa0 = state.wa(), e0 = state.e();
        double wx1 = mx1 - state.workOffset("X");
        double wy1 = my1 - state.workOffset("Y");
        double wz1 = mz1 - state.workOffset("Z");
        double wa1 = ma1 - state.workOffset("A");

        ToolpathSegment seg = new ToolpathSegment.Builder()
                .index(cursor.segments.size())
                .lineNumber(block.lineNumber)
                .nNumber(block.nNumber)
                .type(type)
                .startWork(wx0, wy0, wz0, wa0, e0)
                .endWork(wx1, wy1, wz1, wa1, e1)
                .startMachine(state.mx(), state.my(), state.mz())
                .endMachine(mx1, my1, mz1)
                .feedMmPerMin(feed)
                .spindleRpm(state.spindleRpm())
                .spindleOn(state.spindleMode() != MachineState.SpindleMode.OFF)
                .laserPower(type == ToolpathSegment.SegmentType.RAPID ? 0.0d : state.laserPower())
                .toolNumber(state.activeTool())
                .lengthMm(dist)
                .durationSec(durSec)
                .startTimeSec(state.elapsedTimeSec())
                .endTimeSec(state.elapsedTimeSec() + durSec)
                .programContext(state.activeProgramId(), state.currentProgramNumber(),
                        cursor.inMemoryProgram ? "MEMORY" : "BUFFER")
                .build();
        cursor.segments.add(seg);
        state.setMachinePosition(mx1, my1, mz1, ma1, e1);
        state.addElapsedTimeSec(durSec);
        if (type == ToolpathSegment.SegmentType.RAPID || type == ToolpathSegment.SegmentType.HOME) {
            state.addRapidDistanceMm(dist);
        } else {
            state.addCutDistanceMm(dist);
        }
        cursor.recordPoint(wx1, wy1, wz1, seg.isCuttingMove());
    }

    private void appendDwellSegment(ExecutionCursor cursor, GCodeParser.ParsedBlock block, double sec) {
        MachineState state = cursor.state;
        ToolpathSegment seg = new ToolpathSegment.Builder()
                .index(cursor.segments.size())
                .lineNumber(block.lineNumber)
                .nNumber(block.nNumber)
                .type(ToolpathSegment.SegmentType.DWELL)
                .startWork(state.wx(), state.wy(), state.wz(), state.wa(), state.e())
                .endWork(state.wx(), state.wy(), state.wz(), state.wa(), state.e())
                .startMachine(state.mx(), state.my(), state.mz())
                .endMachine(state.mx(), state.my(), state.mz())
                .toolNumber(state.activeTool())
                .durationSec(sec)
                .startTimeSec(state.elapsedTimeSec())
                .endTimeSec(state.elapsedTimeSec() + sec)
                .programContext(state.activeProgramId(), state.currentProgramNumber(),
                        cursor.inMemoryProgram ? "MEMORY" : "BUFFER")
                .build();
        cursor.segments.add(seg);
        state.addElapsedTimeSec(sec);
    }

    private double effectiveFeedMmPerMin(ExecutionCursor cursor, GCodeParser.ParsedBlock block) {
        MachineState state = cursor.state;
        if (optionalSwitches_.dryRun()) {
            return optionalSwitches_.dryRunFeedMmPerMin() * (state.feedOverridePercent() / 100.0d);
        }
        double f = state.feedMmPerMin();
        if (f <= 0.0d) {
            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.WARNING, "NO_FEED",
                    "Feed rate is 0; using template default feed " + template_.defaultFeedMmPerMin(),
                    block.rawLine);
            f = template_.defaultFeedMmPerMin();
        }
        return f * (state.feedOverridePercent() / 100.0d);
    }

    private void invokeSubOrMacroLocked(ExecutionCursor cursor, GCodeParser.ParsedBlock block,
            int subProg, int repeats, boolean macroCall, Map<Integer, Double> macroArgs) {
        List<String> targetLines = null;
        Map<Integer, Integer> targetNIdx = null;
        int targetPc = -1;
        boolean targetInMemory = false;
        String targetProgId = "O" + subProg;
        Integer bufferPc = programIndex_.get(subProg);
        if (bufferPc != null) {
            targetLines = sourceLines_;
            targetNIdx = nNumberIndex_;
            targetPc = bufferPc;
            targetInMemory = false;
            targetProgId = "O" + subProg;
        } else {
            StoredProgram mem = programMemoryByO_.get(subProg);
            if (mem != null) {
                targetLines = mem.lines();
                targetNIdx = mem.nIndex();
                targetPc = 0;
                targetInMemory = true;
                targetProgId = mem.id();
            }
        }
        if (targetLines == null) {
            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "SUBPROGRAM",
                    (macroCall ? "Macro program O" : "Subprogram O") + subProg + " not found", block.rawLine);
        } else if (cursor.callStack.size() >= MAX_SUBPROGRAM_DEPTH) {
            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "SUBPROGRAM",
                    "Maximum macro/subprogram nesting depth reached (" + MAX_SUBPROGRAM_DEPTH + ")", block.rawLine);
        } else {
            if (macroCall) {
                cursor.state.pushLocalScope(macroArgs);
            }
            String callerId = !cursor.state.activeProgramId().isEmpty()
                    ? cursor.state.activeProgramId()
                    : ((cursor.state.currentProgramNumber() > 0)
                            ? ("O" + cursor.state.currentProgramNumber())
                            : "MAIN");
            cursor.callStack.push(new SubFrame(
                    cursor.activeLines, cursor.activeNIndex, cursor.pc,
                    cursor.state.currentProgramNumber(), cursor.state.activeProgramId(), cursor.inMemoryProgram,
                    block.lineNumber, Math.max(0, repeats - 1),
                    targetLines, targetNIdx, targetPc, subProg, targetProgId, targetInMemory,
                    macroCall, macroArgs));
            cursor.activeLines = targetLines;
            cursor.activeNIndex = targetNIdx;
            cursor.pc = targetPc;
            cursor.inMemoryProgram = targetInMemory;
            cursor.state.setCurrentProgramNumber(subProg);
            cursor.state.setActiveProgramId(targetProgId);
            cursor.state.pushCallFrame(callerId + ":L" + block.lineNumber);
            cursor.state.setTotalLines(targetLines.size());
            cursor.state.setCurrentLine(targetLines.isEmpty() ? 0 : Math.min(targetLines.size(), targetPc + 1));
        }
    }

    private boolean checkSoftLimits(ExecutionCursor cursor, GCodeParser.ParsedBlock block,
            double mx, double my, double mz, double ma) {
        StringBuilder outOfBounds = new StringBuilder();
        checkAxisLimit(cursor.state, "X", 1, mx, outOfBounds);
        checkAxisLimit(cursor.state, "Y", 2, my, outOfBounds);
        checkAxisLimit(cursor.state, "Z", 3, mz, outOfBounds);
        checkAxisLimit(cursor.state, "A", 4, ma, outOfBounds);
        if (outOfBounds.isEmpty()) {
            return true;
        }
        String msg = "Soft limit exceeded: " + outOfBounds;
        if (isSoftLimitsActive(cursor.state)) {
            cursor.state.setAlarm(2, msg);
            addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.ERROR, "SOFT_LIMIT", msg, block.rawLine);
            return false;
        }
        addDiagnosticLocked(cursor, block.lineNumber, GCodeDiagnostic.Severity.WARNING, "SOFT_LIMIT", msg, block.rawLine);
        return true;
    }

    private boolean isSoftLimitsActive(MachineState state) {
        Double grbl20 = state.grblSettings().get("$20");
        if (grbl20 != null) {
            return grbl20 >= 0.5d;
        }
        return template_.softLimitsEnabled();
    }

    private void checkAxisLimit(MachineState state, String axis, int axisIdx, double val, StringBuilder out) {
        GCodeTemplate.AxisLimit limit = template_.limits().get(axis);
        if (limit == null) {
            return;
        }
        double minLim = FanucParameters.effectiveSoftLimitMin(
                state.systemVariableProfile(), state.parameters(), axisIdx, limit.min());
        double maxLim = FanucParameters.effectiveSoftLimitMax(
                state.systemVariableProfile(), state.parameters(), axisIdx, limit.max());
        if ((val < minLim - 1e-6d) || (val > maxLim + 1e-6d)) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(String.format(Locale.ROOT, "%s=%.3f [%.3f..%.3f]", axis, val, minLim, maxLim));
        }
    }

    private String handleGrblSystemCommand(String cmd) {
        String upper = cmd.toUpperCase(Locale.ROOT);
        MachineState snapshot;
        String resp;
        synchronized (lock_) {
            if ("$H".equals(upper)) {
                liveCursor_.state.clearAlarm();
                double hx = template_.homePosition().getOrDefault("X", 0.0d);
                double hy = template_.homePosition().getOrDefault("Y", 0.0d);
                double hz = template_.homePosition().getOrDefault("Z", 0.0d);
                GCodeParser.ParsedBlock b = GCodeParser.parse(
                        liveCursor_.state.currentLine() + 1, "G28", template_, liveCursor_.state);
                appendLinearMoveMachine(liveCursor_, b, ToolpathSegment.SegmentType.HOME,
                        hx, hy, hz, liveCursor_.state.ma(), liveCursor_.state.e(),
                        template_.rapidFeedMmPerMin());
                captureRetainedFromLiveLocked();
                resp = "ok";
            } else if ("$X".equals(upper)) {
                liveCursor_.state.clearAlarm();
                resp = "[MSG:Caution: Unlocked]\nok";
            } else if ("$G".equals(upper)) {
                MachineState s = liveCursor_.state;
                StringBuilder sb = new StringBuilder("[GC:");
                sb.append(s.motionMode()).append(' ').append(s.activeWorkCs()).append(' ');
                sb.append(switch (s.plane()) {
                    case XY -> "G17";
                    case ZX -> "G18";
                    case YZ -> "G19";
                }).append(' ');
                sb.append(s.units() == GCodeTemplate.Units.INCH ? "G20" : "G21").append(' ');
                sb.append(s.absoluteMode() ? "G90" : "G91").append(' ');
                sb.append(s.feedPerRevMode() ? "G95" : "G94").append(' ');
                sb.append(switch (s.spindleMode()) {
                    case OFF -> "M5";
                    case CW -> "M3";
                    case CCW -> "M4";
                }).append(' ');
                sb.append(switch (s.coolantMode()) {
                    case OFF -> "M9";
                    case MIST -> "M7";
                    case FLOOD -> "M8";
                }).append(' ');
                sb.append("T").append(s.activeTool()).append(' ');
                sb.append(String.format(Locale.ROOT, "F%.0f S%.0f]\nok", s.feedMmPerMin(), s.spindleRpm()));
                resp = sb.toString();
            } else if ("$$".equals(upper)) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, Double> e : liveCursor_.state.grblSettings().entrySet()) {
                    sb.append(e.getKey()).append('=').append(formatNum(e.getValue())).append('\n');
                }
                sb.append("ok");
                resp = sb.toString();
            } else if ("$#".equals(upper)) {
                StringBuilder sb = new StringBuilder();
                for (String cs : new String[]{"G54", "G55", "G56", "G57", "G58", "G59"}) {
                    Map<String, Double> m = liveCursor_.state.getWorkOffsetMap(cs);
                    sb.append('[').append(cs).append(':')
                            .append(String.format(Locale.ROOT, "%.3f,%.3f,%.3f",
                                    m.getOrDefault("X", 0.0d), m.getOrDefault("Y", 0.0d), m.getOrDefault("Z", 0.0d)))
                            .append("]\n");
                }
                sb.append(String.format(Locale.ROOT, "[G92:%.3f,%.3f,%.3f]\nok",
                        liveCursor_.state.getG92Offset("X"),
                        liveCursor_.state.getG92Offset("Y"),
                        liveCursor_.state.getG92Offset("Z")));
                resp = sb.toString();
            } else if ("$I".equals(upper)) {
                resp = "[VER:1.1h.WebPlugins:NcSim]\n[OPT:V,15,128]\nok";
            } else if (upper.matches("^\\$\\d+\\s*=\\s*-?\\d+(?:\\.\\d+)?$")) {
                int eq = upper.indexOf('=');
                String key = upper.substring(0, eq).trim();
                double val = Double.parseDouble(upper.substring(eq + 1).trim());
                liveCursor_.state.grblSettings().put(key, val);
                retainedState_.grblSettings.put(key, val);
                retainedRevision_++;
                resp = "ok";
            } else {
                resp = formatErrorResponse(3, "Unsupported GRBL system command: " + cmd);
            }
            pushResponseLocked(resp);
            snapshot = liveCursor_.state.copy();
        }
        listener_.onResponse(resp);
        listener_.onStateChanged(snapshot);
        return resp;
    }

    private String formatGrblStatus(MachineState s) {
        String stateStr = switch (s.status()) {
            case IDLE, END -> "Idle";
            case RUN -> "Run";
            case HOLD, PAUSE -> "Hold:0";
            case ALARM -> "Alarm";
            case HOMING -> "Home";
        };
        return String.format(Locale.ROOT,
                "<%s|MPos:%.3f,%.3f,%.3f|WPos:%.3f,%.3f,%.3f|FS:%.0f,%.0f|Ov:%.0f,%.0f,%.0f>",
                stateStr, s.mx(), s.my(), s.mz(), s.wx(), s.wy(), s.wz(),
                s.feedMmPerMin(), s.spindleRpm(),
                s.feedOverridePercent(), s.rapidOverridePercent(), s.spindleOverridePercent());
    }

    private String formatOkResponse(GCodeParser.ParsedBlock block) {
        return switch (template_.responseProtocol()) {
            case GRBL, MARLIN -> "ok";
            case ISO -> "OK";
        };
    }

    private String formatErrorResponse(int code, String message) {
        return switch (template_.responseProtocol()) {
            case GRBL -> "error:" + code;
            case MARLIN -> "Error:" + message;
            case ISO -> "ERROR:" + message;
        };
    }

    private String formatAlarmResponse(int code, String message) {
        return switch (template_.responseProtocol()) {
            case GRBL -> "ALARM:" + code;
            case MARLIN -> "Error:" + message;
            case ISO -> "ALARM:" + code + " " + message;
        };
    }

    private void pushAndNotifyResponse(String resp) {
        synchronized (lock_) {
            pushResponseLocked(resp);
        }
        listener_.onResponse(resp);
    }

    private void pushResponseLocked(String resp) {
        if ((resp == null) || resp.isEmpty()) {
            return;
        }
        while (responseQueue_.size() >= MAX_RESPONSE_QUEUE) {
            responseQueue_.pollFirst();
        }
        responseQueue_.addLast(resp);
    }

    private JsonObject buildSummary(ExecutionCursor cursor, int lineCount) {
        JsonObject summary = new JsonObject();
        summary.addProperty("templateId", template_.id());
        summary.addProperty("lineCount", lineCount);
        summary.addProperty("segmentCount", cursor.segments.size());
        summary.addProperty("estimatedDurationSec", cursor.state.elapsedTimeSec());
        summary.addProperty("rapidDistanceMm", cursor.state.rapidDistanceMm());
        summary.addProperty("cutDistanceMm", cursor.state.cutDistanceMm());
        summary.addProperty("extrudeDistanceMm", cursor.state.extrudeDistanceMm());
        summary.addProperty("totalFilamentMm", cursor.state.totalFilamentMm());

        int errorCount = 0;
        int warningCount = 0;
        for (GCodeDiagnostic d : cursor.diagnostics) {
            if (d.severity() == GCodeDiagnostic.Severity.ERROR) {
                errorCount++;
            } else if (d.severity() == GCodeDiagnostic.Severity.WARNING) {
                warningCount++;
            }
        }
        summary.addProperty("errorCount", errorCount);
        summary.addProperty("warningCount", warningCount);
        summary.addProperty("diagnosticCount", cursor.diagnostics.size());

        summary.add("bounds", buildBoundsObj(cursor.minX, cursor.minY, cursor.minZ,
                cursor.maxX, cursor.maxY, cursor.maxZ));
        summary.add("cuttingBounds", buildBoundsObj(cursor.cutMinX, cursor.cutMinY, cursor.cutMinZ,
                cursor.cutMaxX, cursor.cutMaxY, cursor.cutMaxZ));

        JsonArray tools = new JsonArray();
        for (Integer t : cursor.toolsUsed) {
            tools.add(t);
        }
        summary.add("toolsUsed", tools);
        return summary;
    }

    private static JsonObject buildBoundsObj(double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
        JsonObject b = new JsonObject();
        boolean valid = Double.isFinite(minX) && Double.isFinite(maxX);
        b.addProperty("valid", valid);
        if (valid) {
            JsonObject min = new JsonObject();
            min.addProperty("x", minX);
            min.addProperty("y", minY);
            min.addProperty("z", minZ);
            JsonObject max = new JsonObject();
            max.addProperty("x", maxX);
            max.addProperty("y", maxY);
            max.addProperty("z", maxZ);
            b.add("min", min);
            b.add("max", max);
        }
        return b;
    }

    private static Map<Integer, Double> extractMacroArgs(List<GCodeParser.Word> words) {
        Map<Integer, Double> args = new LinkedHashMap<>();
        for (GCodeParser.Word w : words) {
            int varId = switch (w.letter()) {
                case 'A' -> 1;
                case 'B' -> 2;
                case 'C' -> 3;
                case 'I' -> 4;
                case 'J' -> 5;
                case 'K' -> 6;
                case 'D' -> 7;
                case 'E' -> 8;
                case 'F' -> 9;
                case 'H' -> 11;
                case 'M' -> 13;
                case 'Q' -> 17;
                case 'R' -> 18;
                case 'S' -> 19;
                case 'T' -> 20;
                case 'U' -> 21;
                case 'V' -> 22;
                case 'W' -> 23;
                case 'X' -> 24;
                case 'Y' -> 25;
                case 'Z' -> 26;
                default -> -1;
            };
            if (varId > 0) {
                args.put(varId, w.value());
            }
        }
        return args;
    }

    private static boolean isMotionCode(String code) {
        return "G0".equals(code) || "G1".equals(code) || "G2".equals(code) || "G3".equals(code)
                || isCannedCycle(code);
    }

    private static boolean isCannedCycle(String code) {
        return "G73".equals(code) || "G81".equals(code) || "G82".equals(code)
                || "G83".equals(code) || "G84".equals(code) || "G85".equals(code);
    }

    private static List<String> splitLines(String text) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] parts = normalized.split("\n", -1);
        List<String> list = new ArrayList<>(parts.length);
        Collections.addAll(list, parts);
        return list;
    }

    private static String formatNum(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-6d) {
            return Long.toString(Math.round(v));
        }
        return String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
