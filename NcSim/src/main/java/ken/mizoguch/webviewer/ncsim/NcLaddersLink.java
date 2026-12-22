package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bidirectional PMC/PLC link between {@link GCodeEngine} and DecoTofu's {@code LaddersPlugin}.
 *
 * <p>Polls {@code LADDERS_TO_NC} addresses for rising-edge NC commands, optional switch states,
 * overrides, and macro variables ({@code VAR:<num>}), and pushes changed {@code NC_TO_LADDERS}
 * status bits, positions, modal values, and macro variables back to {@code ladders}.
 *
 * @author mizoguch-ken
 */
public final class NcLaddersLink {

    public enum Direction {
        LADDERS_TO_NC,
        NC_TO_LADDERS;

        public static Direction parse(String value) {
            if (value == null) {
                return null;
            }
            return switch (value.trim().toUpperCase(Locale.ROOT)) {
                case "LADDERS_TO_NC", "PLC_TO_NC", "IN", "INPUT", "READ" -> LADDERS_TO_NC;
                case "NC_TO_LADDERS", "NC_TO_PLC", "OUT", "OUTPUT", "WRITE" -> NC_TO_LADDERS;
                default -> null;
            };
        }
    }

    public record SignalMapping(Direction direction, String signal, String address) {

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("direction", direction.name());
            obj.addProperty("signal", signal);
            obj.addProperty("address", address);
            return obj;
        }
    }

    public static final int DEFAULT_POLL_INTERVAL_MS = 50;
    public static final int MIN_POLL_INTERVAL_MS = 10;
    public static final int MAX_POLL_INTERVAL_MS = 5000;

    public static final List<String> INPUT_SIGNALS = List.of(
            "CYCLE_START",
            "FEED_HOLD",
            "PAUSE",
            "STOP",
            "RESET",
            "CLEAR_POS",
            "CLEAR_VARS",
            "CLEAR_STATE",
            "STEP",
            "STEP_BACK",
            "UNLOCK",
            "HOME",
            "OPT_STOP",
            "BLOCK_SKIP",
            "BLOCK_SKIP_1",
            "BLOCK_SKIP_2",
            "BLOCK_SKIP_3",
            "BLOCK_SKIP_4",
            "BLOCK_SKIP_5",
            "BLOCK_SKIP_6",
            "BLOCK_SKIP_7",
            "BLOCK_SKIP_8",
            "BLOCK_SKIP_9",
            "SINGLE_BLOCK",
            "DRY_RUN",
            "MACHINE_LOCK",
            "MST_LOCK",
            "FEED_OVERRIDE",
            "RAPID_OVERRIDE",
            "SPINDLE_OVERRIDE",
            "DRY_RUN_FEED",
            "SPEED_MULTIPLIER",
            "VAR:1000");

    public static final List<String> OUTPUT_SIGNALS = List.of(
            "RUN",
            "IDLE",
            "PAUSE",
            "HOLD",
            "ALARM",
            "END",
            "SPINDLE_ON",
            "SPINDLE_CW",
            "SPINDLE_CCW",
            "COOLANT_MIST",
            "COOLANT_FLOOD",
            "OPT_STOP_ACTIVE",
            "BLOCK_SKIP_ACTIVE",
            "SINGLE_BLOCK_ACTIVE",
            "DRY_RUN_ACTIVE",
            "MACHINE_LOCK_ACTIVE",
            "MST_LOCK_ACTIVE",
            "WX",
            "WY",
            "WZ",
            "WA",
            "E",
            "MX",
            "MY",
            "MZ",
            "MA",
            "FEED",
            "SPINDLE_RPM",
            "TOOL",
            "M_CODE",
            "LINE",
            "PROGRESS",
            "ALARM_CODE",
            "PARTS",
            "VAR:1100");

    private static final Set<String> INPUT_SIGNAL_SET = new LinkedHashSet<>(INPUT_SIGNALS);
    private static final Set<String> OUTPUT_SIGNAL_SET = new LinkedHashSet<>(OUTPUT_SIGNALS);

    private static final Set<String> COMMAND_SIGNALS = Set.of(
            "CYCLE_START", "FEED_HOLD", "PAUSE", "STOP", "RESET",
            "CLEAR_POS", "CLEAR_VARS", "CLEAR_STATE",
            "STEP", "STEP_BACK", "UNLOCK", "HOME");

    private final LaddersBridge bridge_;
    private final GCodeEngine engine_;
    private final Runnable onLinkUpdated_;
    private final Object lock_ = new Object();
    private final AtomicBoolean syncing_ = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler_;

    private final List<SignalMapping> mappings_ = new ArrayList<>();
    private final Map<String, Double> prevInputValues_ = new LinkedHashMap<>();
    private final Map<String, Double> lastWrittenOutputs_ = new LinkedHashMap<>();

    private boolean enabled_ = false;
    private int pollIntervalMs_ = DEFAULT_POLL_INTERVAL_MS;
    private ScheduledFuture<?> pollFuture_ = null;
    private long syncCount_ = 0L;
    private long lastSyncMs_ = 0L;
    private String lastError_ = "";
    private boolean closed_ = false;

    public NcLaddersLink(LaddersBridge bridge, GCodeEngine engine, Runnable onLinkUpdated) {
        bridge_ = bridge;
        engine_ = engine;
        onLinkUpdated_ = (onLinkUpdated != null) ? onLinkUpdated : () -> {};
        scheduler_ = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ncsim-ladders-link");
            t.setDaemon(true);
            return t;
        });
    }

    public LaddersBridge bridge() {
        return bridge_;
    }

    public boolean isAvailable() {
        return bridge_.isAvailable();
    }

    public boolean isLaddersRunning() {
        return bridge_.isRunning();
    }

    public boolean isEnabled() {
        synchronized (lock_) {
            return enabled_;
        }
    }

    public int pollIntervalMs() {
        synchronized (lock_) {
            return pollIntervalMs_;
        }
    }

    public List<SignalMapping> listMappings() {
        synchronized (lock_) {
            return List.copyOf(mappings_);
        }
    }

    public static List<SignalMapping> defaultMappings() {
        return List.of(
                new SignalMapping(Direction.LADDERS_TO_NC, "CYCLE_START", "NC_START"),
                new SignalMapping(Direction.LADDERS_TO_NC, "FEED_HOLD", "NC_HOLD"),
                new SignalMapping(Direction.LADDERS_TO_NC, "RESET", "NC_RESET"),
                new SignalMapping(Direction.LADDERS_TO_NC, "CLEAR_POS", "NC_CLEAR_POS"),
                new SignalMapping(Direction.LADDERS_TO_NC, "CLEAR_VARS", "NC_CLEAR_VARS"),
                new SignalMapping(Direction.LADDERS_TO_NC, "CLEAR_STATE", "NC_CLEAR_STATE"),
                new SignalMapping(Direction.LADDERS_TO_NC, "OPT_STOP", "NC_OPT_STOP"),
                new SignalMapping(Direction.LADDERS_TO_NC, "BLOCK_SKIP", "NC_BLK_SKIP"),
                new SignalMapping(Direction.LADDERS_TO_NC, "SINGLE_BLOCK", "NC_SBK"),
                new SignalMapping(Direction.LADDERS_TO_NC, "DRY_RUN", "NC_DRY_RUN"),
                new SignalMapping(Direction.LADDERS_TO_NC, "MACHINE_LOCK", "NC_MLK"),
                new SignalMapping(Direction.LADDERS_TO_NC, "MST_LOCK", "NC_MST_LOCK"),
                new SignalMapping(Direction.LADDERS_TO_NC, "VAR:1000", "NC_UI0"),
                new SignalMapping(Direction.NC_TO_LADDERS, "RUN", "NC_RUN"),
                new SignalMapping(Direction.NC_TO_LADDERS, "PAUSE", "NC_PAUSE"),
                new SignalMapping(Direction.NC_TO_LADDERS, "HOLD", "NC_IS_HOLD"),
                new SignalMapping(Direction.NC_TO_LADDERS, "ALARM", "NC_ALARM"),
                new SignalMapping(Direction.NC_TO_LADDERS, "END", "NC_END"),
                new SignalMapping(Direction.NC_TO_LADDERS, "SPINDLE_ON", "NC_SPINDLE"),
                new SignalMapping(Direction.NC_TO_LADDERS, "COOLANT_FLOOD", "NC_COOLANT"),
                new SignalMapping(Direction.NC_TO_LADDERS, "TOOL", "NC_TOOL"),
                new SignalMapping(Direction.NC_TO_LADDERS, "M_CODE", "NC_MCODE"),
                new SignalMapping(Direction.NC_TO_LADDERS, "LINE", "NC_LINE"),
                new SignalMapping(Direction.NC_TO_LADDERS, "WX", "NC_WX"),
                new SignalMapping(Direction.NC_TO_LADDERS, "WY", "NC_WY"),
                new SignalMapping(Direction.NC_TO_LADDERS, "WZ", "NC_WZ"),
                new SignalMapping(Direction.NC_TO_LADDERS, "VAR:1100", "NC_UO0"));
    }

    public static String normalizeSignal(Direction dir, String signal) {
        if ((dir == null) || (signal == null) || signal.isBlank()) {
            throw new IllegalArgumentException("Direction and signal are required");
        }
        String norm = signal.trim().toUpperCase(Locale.ROOT);
        if (norm.startsWith("VAR:")) {
            String numPart = norm.substring(4).trim();
            int num;
            try {
                num = Integer.parseInt(numPart);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid macro variable signal: " + signal);
            }
            if (num < 1) {
                throw new IllegalArgumentException("Macro variable number must be >= 1: " + num);
            }
            return "VAR:" + num;
        }
        Set<String> validSet = (dir == Direction.LADDERS_TO_NC) ? INPUT_SIGNAL_SET : OUTPUT_SIGNAL_SET;
        if (!validSet.contains(norm)) {
            throw new IllegalArgumentException("Unknown " + dir.name() + " signal: " + signal);
        }
        return norm;
    }

    public static void validateConfigJson(JsonObject obj) {
        if (obj == null) {
            return;
        }
        if (obj.has("pollIntervalMs") && !obj.get("pollIntervalMs").isJsonNull()) {
            int ms = obj.get("pollIntervalMs").getAsInt();
            if ((ms < MIN_POLL_INTERVAL_MS) || (ms > MAX_POLL_INTERVAL_MS)) {
                throw new IllegalArgumentException(
                        "pollIntervalMs must be between " + MIN_POLL_INTERVAL_MS + " and " + MAX_POLL_INTERVAL_MS + ": " + ms);
            }
        }
        if (obj.has("mappings") && !obj.get("mappings").isJsonNull()) {
            if (!obj.get("mappings").isJsonArray()) {
                throw new IllegalArgumentException("laddersLink.mappings must be an array");
            }
            for (JsonElement el : obj.getAsJsonArray("mappings")) {
                if (!el.isJsonObject()) {
                    throw new IllegalArgumentException("Each laddersLink mapping must be an object");
                }
                JsonObject m = el.getAsJsonObject();
                Direction dir = m.has("direction") ? Direction.parse(m.get("direction").getAsString()) : null;
                if (dir == null) {
                    throw new IllegalArgumentException("Invalid mapping direction");
                }
                String sig = m.has("signal") ? m.get("signal").getAsString() : null;
                normalizeSignal(dir, sig);
                String addr = m.has("address") ? m.get("address").getAsString() : null;
                if (!LaddersBridge.isValidGlobalAddress(addr)) {
                    throw new IllegalArgumentException("Invalid global ladder address: " + addr);
                }
            }
        }
    }

    public void setEnabled(boolean enabled) {
        List<SignalMapping> primeInputs = List.of();
        boolean pushInitial = false;
        synchronized (lock_) {
            if (closed_) {
                return;
            }
            if (enabled_ == enabled) {
                if (enabled && (pollFuture_ == null)) {
                    startPollingLocked();
                }
                return;
            }
            enabled_ = enabled;
            if (enabled) {
                prevInputValues_.clear();
                lastWrittenOutputs_.clear();
                primeInputs = List.copyOf(mappings_);
                pushInitial = true;
                startPollingLocked();
            } else {
                stopPollingLocked();
            }
        }
        if (enabled && bridge_.isAvailable()) {
            // Register missing PLC->NC addresses and prime previous values so already-high commands do not misfire
            for (SignalMapping m : primeInputs) {
                if (m.direction() == Direction.LADDERS_TO_NC) {
                    ensureInputRegistered(m);
                }
            }
            if (pushInitial) {
                pushOutputs(engine_.getStateSnapshot(), true);
            }
        }
        onLinkUpdated_.run();
    }

    public void setPollIntervalMs(int ms) {
        if ((ms < MIN_POLL_INTERVAL_MS) || (ms > MAX_POLL_INTERVAL_MS)) {
            throw new IllegalArgumentException(
                    "pollIntervalMs must be between " + MIN_POLL_INTERVAL_MS + " and " + MAX_POLL_INTERVAL_MS + ": " + ms);
        }
        synchronized (lock_) {
            pollIntervalMs_ = ms;
            if (enabled_ && !closed_) {
                startPollingLocked();
            }
        }
        onLinkUpdated_.run();
    }

    public void addMapping(Direction dir, String signal, String address) {
        String normSig = normalizeSignal(dir, signal);
        if (!LaddersBridge.isValidGlobalAddress(address)) {
            throw new IllegalArgumentException("Invalid global ladder address: " + address);
        }
        String normAddr = address.trim();
        SignalMapping mapping = new SignalMapping(dir, normSig, normAddr);
        synchronized (lock_) {
            mappings_.removeIf(m -> (m.direction() == dir)
                    && m.signal().equals(normSig)
                    && m.address().equals(normAddr));
            mappings_.add(mapping);
            String key = mappingKey(mapping);
            prevInputValues_.remove(key);
            lastWrittenOutputs_.remove(key);
        }
        onLinkUpdated_.run();
    }

    public boolean removeMapping(Direction dir, String signal, String address) {
        if (dir == null) {
            return false;
        }
        String normSig = (signal != null && !signal.isBlank()) ? signal.trim().toUpperCase(Locale.ROOT) : null;
        String normAddr = (address != null && !address.isBlank()) ? address.trim() : null;
        boolean removed;
        synchronized (lock_) {
            removed = mappings_.removeIf(m -> (m.direction() == dir)
                    && ((normSig == null) || m.signal().equals(normSig))
                    && ((normAddr == null) || m.address().equals(normAddr)));
            if (removed) {
                prevInputValues_.clear();
                lastWrittenOutputs_.clear();
            }
        }
        if (removed) {
            onLinkUpdated_.run();
        }
        return removed;
    }

    public void clearMappings() {
        synchronized (lock_) {
            mappings_.clear();
            prevInputValues_.clear();
            lastWrittenOutputs_.clear();
        }
        onLinkUpdated_.run();
    }

    public void applyDefaultMappings() {
        synchronized (lock_) {
            mappings_.clear();
            mappings_.addAll(defaultMappings());
            prevInputValues_.clear();
            lastWrittenOutputs_.clear();
        }
        onLinkUpdated_.run();
    }

    public void reset() {
        synchronized (lock_) {
            enabled_ = false;
            stopPollingLocked();
            pollIntervalMs_ = DEFAULT_POLL_INTERVAL_MS;
            mappings_.clear();
            prevInputValues_.clear();
            lastWrittenOutputs_.clear();
            lastError_ = "";
        }
        onLinkUpdated_.run();
    }

    public void onNcStateChanged(MachineState state) {
        if (state == null) {
            return;
        }
        boolean enabled;
        synchronized (lock_) {
            enabled = enabled_ && !closed_;
        }
        if (!enabled || !bridge_.isAvailable()) {
            return;
        }
        pushOutputs(state);
    }

    public boolean syncNow() {
        return syncInternal(true);
    }

    private boolean syncInternal(boolean registerAndForceOutputs) {
        if (!bridge_.isAvailable()) {
            return false;
        }
        if (!syncing_.compareAndSet(false, true)) {
            return true;
        }
        try {
            List<SignalMapping> snapshot;
            synchronized (lock_) {
                if (closed_) {
                    return false;
                }
                snapshot = List.copyOf(mappings_);
            }
            if (registerAndForceOutputs) {
                for (SignalMapping m : snapshot) {
                    if (m.direction() == Direction.LADDERS_TO_NC) {
                        ensureInputRegistered(m);
                    }
                }
            }
            // Pass 1: switches & dry-run feed (may trigger program re-analysis)
            for (SignalMapping m : snapshot) {
                if ((m.direction() == Direction.LADDERS_TO_NC) && isSwitchOrReanalyzeInput(m.signal())) {
                    processInputMapping(m);
                }
            }
            // Pass 2: numeric overrides, speed multiplier, and macro variables
            for (SignalMapping m : snapshot) {
                if ((m.direction() == Direction.LADDERS_TO_NC)
                        && !isSwitchOrReanalyzeInput(m.signal())
                        && !COMMAND_SIGNALS.contains(m.signal())) {
                    processInputMapping(m);
                }
            }
            // Pass 3: rising-edge NC commands
            for (SignalMapping m : snapshot) {
                if ((m.direction() == Direction.LADDERS_TO_NC) && COMMAND_SIGNALS.contains(m.signal())) {
                    processInputMapping(m);
                }
            }
            pushOutputsInternal(engine_.getStateSnapshot(), snapshot, registerAndForceOutputs);
            synchronized (lock_) {
                syncCount_++;
                lastSyncMs_ = System.currentTimeMillis();
                lastError_ = bridge_.lastError();
            }
            return true;
        } catch (RuntimeException ex) {
            synchronized (lock_) {
                lastError_ = (ex.getMessage() != null) ? ex.getMessage() : ex.getClass().getSimpleName();
            }
            return false;
        } finally {
            syncing_.set(false);
        }
    }

    private void ensureInputRegistered(SignalMapping m) {
        Double cur = bridge_.getValue(m.address());
        if (cur == null) {
            double initVal = initialInputValue(m.signal());
            if (bridge_.setValue(m.address(), initVal)) {
                synchronized (lock_) {
                    prevInputValues_.put(mappingKey(m), initVal);
                }
            }
        } else {
            synchronized (lock_) {
                prevInputValues_.putIfAbsent(mappingKey(m), cur);
            }
        }
    }

    private double initialInputValue(String sig) {
        if (COMMAND_SIGNALS.contains(sig)) {
            return 0.0d;
        }
        OptionalSwitches sw = engine_.getOptionalSwitches();
        return switch (sig) {
            case "OPT_STOP" -> sw.optionalStop() ? 1.0d : 0.0d;
            case "BLOCK_SKIP", "BLOCK_SKIP_1" -> sw.isBlockSkipEnabled(1) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_2" -> sw.isBlockSkipEnabled(2) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_3" -> sw.isBlockSkipEnabled(3) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_4" -> sw.isBlockSkipEnabled(4) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_5" -> sw.isBlockSkipEnabled(5) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_6" -> sw.isBlockSkipEnabled(6) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_7" -> sw.isBlockSkipEnabled(7) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_8" -> sw.isBlockSkipEnabled(8) ? 1.0d : 0.0d;
            case "BLOCK_SKIP_9" -> sw.isBlockSkipEnabled(9) ? 1.0d : 0.0d;
            case "SINGLE_BLOCK" -> sw.singleBlock() ? 1.0d : 0.0d;
            case "DRY_RUN" -> sw.dryRun() ? 1.0d : 0.0d;
            case "MACHINE_LOCK" -> sw.machineLock() ? 1.0d : 0.0d;
            case "MST_LOCK" -> sw.mstLock() ? 1.0d : 0.0d;
            case "FEED_OVERRIDE" -> engine_.getStateSnapshot().feedOverridePercent();
            case "RAPID_OVERRIDE" -> engine_.getStateSnapshot().rapidOverridePercent();
            case "SPINDLE_OVERRIDE" -> engine_.getStateSnapshot().spindleOverridePercent();
            case "DRY_RUN_FEED" -> sw.dryRunFeedMmPerMin();
            case "SPEED_MULTIPLIER" -> engine_.speedMultiplier();
            default -> {
                if (sig.startsWith("VAR:")) {
                    int varNum = Integer.parseInt(sig.substring(4));
                    yield engine_.getVariable(varNum);
                }
                yield 0.0d;
            }
        };
    }

    private void onPollTick() {
        boolean enabled;
        synchronized (lock_) {
            enabled = enabled_ && !closed_;
        }
        if (!enabled) {
            return;
        }
        syncInternal(false);
    }

    private static boolean isSwitchOrReanalyzeInput(String sig) {
        return switch (sig) {
            case "OPT_STOP", "BLOCK_SKIP", "BLOCK_SKIP_1", "BLOCK_SKIP_2", "BLOCK_SKIP_3",
                    "BLOCK_SKIP_4", "BLOCK_SKIP_5", "BLOCK_SKIP_6", "BLOCK_SKIP_7",
                    "BLOCK_SKIP_8", "BLOCK_SKIP_9", "SINGLE_BLOCK", "DRY_RUN",
                    "DRY_RUN_FEED", "MACHINE_LOCK", "MST_LOCK" -> true;
            default -> false;
        };
    }

    private void processInputMapping(SignalMapping m) {
        Double cur = bridge_.getValue(m.address());
        if (cur == null) {
            return;
        }
        String key = mappingKey(m);
        Double prev;
        synchronized (lock_) {
            prev = prevInputValues_.put(key, cur);
        }
        String sig = m.signal();
        if (COMMAND_SIGNALS.contains(sig)) {
            boolean wasHigh = (prev != null) && (Math.abs(prev) > 1e-9d);
            boolean isHigh = Math.abs(cur) > 1e-9d;
            if (!wasHigh && isHigh) {
                executeCommandSignal(sig);
            }
            return;
        }
        boolean changed = (prev == null) || (Math.abs(prev - cur) > 1e-9d);
        if (!changed) {
            return;
        }
        boolean active = Math.abs(cur) > 1e-9d;
        switch (sig) {
            case "OPT_STOP" -> engine_.setOptionalStop(active);
            case "BLOCK_SKIP", "BLOCK_SKIP_1" -> engine_.setBlockSkipLevel(1, active);
            case "BLOCK_SKIP_2" -> engine_.setBlockSkipLevel(2, active);
            case "BLOCK_SKIP_3" -> engine_.setBlockSkipLevel(3, active);
            case "BLOCK_SKIP_4" -> engine_.setBlockSkipLevel(4, active);
            case "BLOCK_SKIP_5" -> engine_.setBlockSkipLevel(5, active);
            case "BLOCK_SKIP_6" -> engine_.setBlockSkipLevel(6, active);
            case "BLOCK_SKIP_7" -> engine_.setBlockSkipLevel(7, active);
            case "BLOCK_SKIP_8" -> engine_.setBlockSkipLevel(8, active);
            case "BLOCK_SKIP_9" -> engine_.setBlockSkipLevel(9, active);
            case "SINGLE_BLOCK" -> engine_.setSingleBlock(active);
            case "DRY_RUN" -> engine_.setDryRun(active);
            case "MACHINE_LOCK" -> engine_.setMachineLock(active);
            case "MST_LOCK" -> engine_.setMstLock(active);
            case "FEED_OVERRIDE" -> {
                if ((cur >= 1.0d) && (cur <= 500.0d)) {
                    engine_.setOverrides(cur, null, null, null);
                }
            }
            case "RAPID_OVERRIDE" -> {
                if ((cur >= 1.0d) && (cur <= 200.0d)) {
                    engine_.setOverrides(null, cur, null, null);
                }
            }
            case "SPINDLE_OVERRIDE" -> {
                if ((cur >= 1.0d) && (cur <= 500.0d)) {
                    engine_.setOverrides(null, null, cur, null);
                }
            }
            case "DRY_RUN_FEED" -> {
                if ((cur > 0.0d) && (cur <= OptionalSwitches.MAX_DRY_RUN_FEED_MM_PER_MIN)) {
                    engine_.setDryRunFeed(cur);
                }
            }
            case "SPEED_MULTIPLIER" -> {
                if ((cur > 0.0d) && (cur <= 1000.0d)) {
                    engine_.setSpeedMultiplier(cur);
                }
            }
            default -> {
                if (sig.startsWith("VAR:")) {
                    int varNum = Integer.parseInt(sig.substring(4));
                    engine_.setVariable(varNum, cur);
                }
            }
        }
    }

    private void executeCommandSignal(String sig) {
        switch (sig) {
            case "CYCLE_START" -> {
                MachineState st = engine_.getStateSnapshot();
                boolean sbk = engine_.getOptionalSwitches().singleBlock();
                if (sbk || (st.status() == MachineState.ControllerStatus.IDLE)
                        || (st.status() == MachineState.ControllerStatus.END)) {
                    engine_.play();
                } else {
                    engine_.cycleStart();
                }
            }
            case "FEED_HOLD" -> engine_.feedHold();
            case "PAUSE" -> engine_.pause();
            case "STOP" -> engine_.stop();
            case "RESET" -> engine_.reset();
            case "CLEAR_POS" -> engine_.clearPosition();
            case "CLEAR_VARS" -> engine_.clearVariables();
            case "CLEAR_STATE" -> engine_.clearState();
            case "STEP" -> engine_.step(1);
            case "STEP_BACK" -> engine_.stepBack();
            case "UNLOCK" -> engine_.unlock();
            case "HOME" -> engine_.home();
            default -> {
            }
        }
    }

    private void pushOutputs(MachineState state) {
        pushOutputs(state, false);
    }

    private void pushOutputs(MachineState state, boolean forceWrite) {
        if (!syncing_.compareAndSet(false, true)) {
            return;
        }
        try {
            List<SignalMapping> snapshot;
            synchronized (lock_) {
                if (closed_) {
                    return;
                }
                snapshot = List.copyOf(mappings_);
            }
            pushOutputsInternal(state, snapshot, forceWrite);
        } finally {
            syncing_.set(false);
        }
    }

    private void pushOutputsInternal(MachineState state, List<SignalMapping> snapshot, boolean forceWrite) {
        if (state == null) {
            return;
        }
        for (SignalMapping m : snapshot) {
            if (m.direction() != Direction.NC_TO_LADDERS) {
                continue;
            }
            double val = evaluateOutputSignal(m.signal(), state);
            if (!Double.isFinite(val)) {
                continue;
            }
            String key = mappingKey(m);
            Double prev;
            synchronized (lock_) {
                prev = lastWrittenOutputs_.get(key);
            }
            boolean needsWrite = (prev == null)
                    || (Math.abs(prev - val) > 1e-9d)
                    || (forceWrite && (bridge_.getValue(m.address()) == null));
            if (needsWrite) {
                if (bridge_.setValue(m.address(), val)) {
                    synchronized (lock_) {
                        lastWrittenOutputs_.put(key, val);
                    }
                }
            }
        }
    }

    private double evaluateOutputSignal(String sig, MachineState state) {
        OptionalSwitches sw = state.optionalSwitches();
        return switch (sig) {
            case "RUN" -> (state.status() == MachineState.ControllerStatus.RUN) ? 1.0d : 0.0d;
            case "IDLE" -> (state.status() == MachineState.ControllerStatus.IDLE) ? 1.0d : 0.0d;
            case "PAUSE" -> (state.status() == MachineState.ControllerStatus.PAUSE) ? 1.0d : 0.0d;
            case "HOLD" -> (state.status() == MachineState.ControllerStatus.HOLD) ? 1.0d : 0.0d;
            case "ALARM" -> (state.status() == MachineState.ControllerStatus.ALARM) ? 1.0d : 0.0d;
            case "END" -> (state.status() == MachineState.ControllerStatus.END) ? 1.0d : 0.0d;
            case "SPINDLE_ON" -> (state.spindleMode() != MachineState.SpindleMode.OFF) ? 1.0d : 0.0d;
            case "SPINDLE_CW" -> (state.spindleMode() == MachineState.SpindleMode.CW) ? 1.0d : 0.0d;
            case "SPINDLE_CCW" -> (state.spindleMode() == MachineState.SpindleMode.CCW) ? 1.0d : 0.0d;
            case "COOLANT_MIST" -> (state.coolantMode() == MachineState.CoolantMode.MIST) ? 1.0d : 0.0d;
            case "COOLANT_FLOOD" -> (state.coolantMode() == MachineState.CoolantMode.FLOOD) ? 1.0d : 0.0d;
            case "OPT_STOP_ACTIVE" -> sw.optionalStop() ? 1.0d : 0.0d;
            case "BLOCK_SKIP_ACTIVE" -> (sw.blockSkipMask() != 0) ? 1.0d : 0.0d;
            case "SINGLE_BLOCK_ACTIVE" -> sw.singleBlock() ? 1.0d : 0.0d;
            case "DRY_RUN_ACTIVE" -> sw.dryRun() ? 1.0d : 0.0d;
            case "MACHINE_LOCK_ACTIVE" -> sw.machineLock() ? 1.0d : 0.0d;
            case "MST_LOCK_ACTIVE" -> sw.mstLock() ? 1.0d : 0.0d;
            case "WX" -> state.wx();
            case "WY" -> state.wy();
            case "WZ" -> state.wz();
            case "WA" -> state.wa();
            case "E" -> state.e();
            case "MX" -> state.mx();
            case "MY" -> state.my();
            case "MZ" -> state.mz();
            case "MA" -> state.ma();
            case "FEED" -> state.feedMmPerMin();
            case "SPINDLE_RPM" -> state.spindleRpm();
            case "TOOL" -> (double) state.activeTool();
            case "M_CODE" -> (double) state.lastMCode();
            case "LINE" -> (double) state.currentLine();
            case "PROGRESS" -> engine_.progress() * 100.0d;
            case "ALARM_CODE" -> (double) state.alarmCode();
            case "PARTS" -> (double) state.partsMachined();
            default -> {
                if (sig.startsWith("VAR:")) {
                    int varNum = Integer.parseInt(sig.substring(4));
                    yield engine_.getVariable(varNum);
                }
                yield 0.0d;
            }
        };
    }

    public Double lastValueFor(SignalMapping mapping) {
        if (mapping == null) {
            return null;
        }
        String key = mappingKey(mapping);
        synchronized (lock_) {
            return (mapping.direction() == Direction.LADDERS_TO_NC)
                    ? prevInputValues_.get(key)
                    : lastWrittenOutputs_.get(key);
        }
    }

    public JsonObject toConfigJson() {
        JsonObject obj = new JsonObject();
        synchronized (lock_) {
            obj.addProperty("enabled", enabled_);
            obj.addProperty("pollIntervalMs", pollIntervalMs_);
            JsonArray arr = new JsonArray();
            for (SignalMapping m : mappings_) {
                arr.add(m.toJsonObject());
            }
            obj.add("mappings", arr);
        }
        return obj;
    }

    public void applyConfigJson(JsonObject obj) {
        if (obj == null) {
            return;
        }
        validateConfigJson(obj);
        Boolean nextEnabled = (obj.has("enabled") && !obj.get("enabled").isJsonNull())
                ? obj.get("enabled").getAsBoolean() : null;
        Integer nextPoll = (obj.has("pollIntervalMs") && !obj.get("pollIntervalMs").isJsonNull())
                ? obj.get("pollIntervalMs").getAsInt() : null;
        List<SignalMapping> nextMappings = null;
        if (obj.has("mappings") && !obj.get("mappings").isJsonNull()) {
            nextMappings = new ArrayList<>();
            for (JsonElement el : obj.getAsJsonArray("mappings")) {
                JsonObject m = el.getAsJsonObject();
                Direction dir = Direction.parse(m.get("direction").getAsString());
                String sig = normalizeSignal(dir, m.get("signal").getAsString());
                String addr = m.get("address").getAsString().trim();
                nextMappings.add(new SignalMapping(dir, sig, addr));
            }
        }
        synchronized (lock_) {
            if (nextPoll != null) {
                pollIntervalMs_ = nextPoll;
            }
            if (nextMappings != null) {
                mappings_.clear();
                mappings_.addAll(nextMappings);
                prevInputValues_.clear();
                lastWrittenOutputs_.clear();
            }
        }
        if (nextEnabled != null) {
            setEnabled(nextEnabled);
        } else {
            synchronized (lock_) {
                if (enabled_ && !closed_) {
                    startPollingLocked();
                }
            }
            onLinkUpdated_.run();
        }
    }

    public JsonObject getStatusJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("available", bridge_.isAvailable());
        obj.addProperty("laddersRunning", bridge_.isRunning());
        synchronized (lock_) {
            obj.addProperty("enabled", enabled_);
            obj.addProperty("pollIntervalMs", pollIntervalMs_);
            obj.addProperty("syncCount", syncCount_);
            obj.addProperty("lastSyncMs", lastSyncMs_);
            obj.addProperty("lastError", lastError_);
            JsonArray arr = new JsonArray();
            for (SignalMapping m : mappings_) {
                arr.add(m.toJsonObject());
            }
            obj.add("mappings", arr);
            JsonObject inputs = new JsonObject();
            for (Map.Entry<String, Double> e : prevInputValues_.entrySet()) {
                inputs.addProperty(e.getKey(), e.getValue());
            }
            obj.add("lastInputValues", inputs);
            JsonObject outputs = new JsonObject();
            for (Map.Entry<String, Double> e : lastWrittenOutputs_.entrySet()) {
                outputs.addProperty(e.getKey(), e.getValue());
            }
            obj.add("lastOutputValues", outputs);
        }
        return obj;
    }

    public void close() {
        synchronized (lock_) {
            closed_ = true;
            enabled_ = false;
            stopPollingLocked();
        }
        scheduler_.shutdownNow();
    }

    private void startPollingLocked() {
        stopPollingLocked();
        pollFuture_ = scheduler_.scheduleAtFixedRate(
                this::onPollTick, pollIntervalMs_, pollIntervalMs_, TimeUnit.MILLISECONDS);
    }

    private void stopPollingLocked() {
        if (pollFuture_ != null) {
            pollFuture_.cancel(false);
            pollFuture_ = null;
        }
    }

    private static String mappingKey(SignalMapping m) {
        return m.direction().name() + ":" + m.signal() + ":" + m.address();
    }
}
