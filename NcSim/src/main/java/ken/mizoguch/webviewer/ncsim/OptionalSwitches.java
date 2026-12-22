package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable CNC operator panel optional switch configuration.
 *
 * <p>Supports Optional Stop ({@code M01}), 9-level Optional Block Skip ({@code /}, {@code /1}-{@code /9}),
 * Single Block ({@code SBK}), Dry Run ({@code DRY}) with configurable feedrate, Machine Lock ({@code MLK}),
 * and MST Lock ({@code MST}).
 *
 * @author mizoguch-ken
 */
public final class OptionalSwitches {

    public static final double DEFAULT_DRY_RUN_FEED_MM_PER_MIN = 1500.0d;
    public static final double MAX_DRY_RUN_FEED_MM_PER_MIN = 100_000.0d;
    public static final int ALL_BLOCK_SKIP_MASK = 0x1FF;

    public static final OptionalSwitches DEFAULT = new OptionalSwitches(
            false, 0, false, false, DEFAULT_DRY_RUN_FEED_MM_PER_MIN, false, false);

    private final boolean optionalStop_;
    private final int blockSkipMask_;
    private final boolean singleBlock_;
    private final boolean dryRun_;
    private final double dryRunFeedMmPerMin_;
    private final boolean machineLock_;
    private final boolean mstLock_;

    public OptionalSwitches(boolean optionalStop, int blockSkipMask, boolean singleBlock,
            boolean dryRun, double dryRunFeedMmPerMin, boolean machineLock, boolean mstLock) {
        if (!Double.isFinite(dryRunFeedMmPerMin) || (dryRunFeedMmPerMin <= 0.0d)
                || (dryRunFeedMmPerMin > MAX_DRY_RUN_FEED_MM_PER_MIN)) {
            throw new IllegalArgumentException(
                    "Invalid dryRunFeedMmPerMin (expected 0 < feed <= 100000): " + dryRunFeedMmPerMin);
        }
        optionalStop_ = optionalStop;
        blockSkipMask_ = blockSkipMask & ALL_BLOCK_SKIP_MASK;
        singleBlock_ = singleBlock;
        dryRun_ = dryRun;
        dryRunFeedMmPerMin_ = dryRunFeedMmPerMin;
        machineLock_ = machineLock;
        mstLock_ = mstLock;
    }

    public boolean optionalStop() {
        return optionalStop_;
    }

    public int blockSkipMask() {
        return blockSkipMask_;
    }

    public boolean blockSkip() {
        return (blockSkipMask_ & 1) != 0;
    }

    public boolean isBlockSkipEnabled(int level) {
        if ((level < 1) || (level > 9)) {
            return false;
        }
        return (blockSkipMask_ & (1 << (level - 1))) != 0;
    }

    public boolean singleBlock() {
        return singleBlock_;
    }

    public boolean dryRun() {
        return dryRun_;
    }

    public double dryRunFeedMmPerMin() {
        return dryRunFeedMmPerMin_;
    }

    public boolean machineLock() {
        return machineLock_;
    }

    public boolean mstLock() {
        return mstLock_;
    }

    public boolean anyActive() {
        return optionalStop_ || (blockSkipMask_ != 0) || singleBlock_ || dryRun_ || machineLock_ || mstLock_;
    }

    public OptionalSwitches withOptionalStop(boolean enabled) {
        return new OptionalSwitches(enabled, blockSkipMask_, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    public OptionalSwitches withBlockSkip(boolean enabled) {
        return withBlockSkipLevel(1, enabled);
    }

    public OptionalSwitches withBlockSkipLevel(int level, boolean enabled) {
        if ((level < 1) || (level > 9)) {
            throw new IllegalArgumentException("Block skip level must be between 1 and 9: " + level);
        }
        int bit = 1 << (level - 1);
        int nextMask = enabled ? (blockSkipMask_ | bit) : (blockSkipMask_ & ~bit);
        return new OptionalSwitches(optionalStop_, nextMask, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    public OptionalSwitches withBlockSkipMask(int mask) {
        return new OptionalSwitches(optionalStop_, mask & ALL_BLOCK_SKIP_MASK, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    public OptionalSwitches withSingleBlock(boolean enabled) {
        return new OptionalSwitches(optionalStop_, blockSkipMask_, enabled, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    public OptionalSwitches withDryRun(boolean enabled) {
        return new OptionalSwitches(optionalStop_, blockSkipMask_, singleBlock_, enabled,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    public OptionalSwitches withDryRunFeed(double feedMmPerMin) {
        return new OptionalSwitches(optionalStop_, blockSkipMask_, singleBlock_, dryRun_,
                feedMmPerMin, machineLock_, mstLock_);
    }

    public OptionalSwitches withMachineLock(boolean enabled) {
        return new OptionalSwitches(optionalStop_, blockSkipMask_, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, enabled, mstLock_);
    }

    public OptionalSwitches withMstLock(boolean enabled) {
        return new OptionalSwitches(optionalStop_, blockSkipMask_, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, enabled);
    }

    public String summary() {
        if (!anyActive()) {
            return "OFF";
        }
        StringBuilder sb = new StringBuilder();
        if (optionalStop_) {
            appendPart(sb, "OPT-STOP");
        }
        if (blockSkipMask_ != 0) {
            StringBuilder lv = new StringBuilder();
            for (int i = 1; i <= 9; i++) {
                if (isBlockSkipEnabled(i)) {
                    if (!lv.isEmpty()) {
                        lv.append(' ');
                    }
                    lv.append('/').append(i);
                }
            }
            appendPart(sb, lv.toString());
        }
        if (singleBlock_) {
            appendPart(sb, "SBK");
        }
        if (dryRun_) {
            String feedStr = (Math.abs(dryRunFeedMmPerMin_ - Math.rint(dryRunFeedMmPerMin_)) < 1e-6d)
                    ? Long.toString(Math.round(dryRunFeedMmPerMin_))
                    : String.format(Locale.ROOT, "%.1f", dryRunFeedMmPerMin_);
            appendPart(sb, "DRY(" + feedStr + ")");
        }
        if (machineLock_) {
            appendPart(sb, "MLK");
        }
        if (mstLock_) {
            appendPart(sb, "MST");
        }
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (!sb.isEmpty()) {
            sb.append(" | ");
        }
        sb.append(part);
    }

    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("optionalStop", optionalStop_);
        obj.addProperty("blockSkip", blockSkip());
        obj.addProperty("blockSkipMask", blockSkipMask_);
        JsonArray levels = new JsonArray();
        for (int i = 1; i <= 9; i++) {
            if (isBlockSkipEnabled(i)) {
                levels.add(i);
            }
        }
        obj.add("blockSkipLevels", levels);
        obj.addProperty("singleBlock", singleBlock_);
        obj.addProperty("dryRun", dryRun_);
        obj.addProperty("dryRunFeedMmPerMin", dryRunFeedMmPerMin_);
        obj.addProperty("machineLock", machineLock_);
        obj.addProperty("mstLock", mstLock_);
        return obj;
    }

    public static OptionalSwitches fromJson(JsonObject obj, OptionalSwitches base) {
        OptionalSwitches cur = (base != null) ? base : DEFAULT;
        if (obj == null) {
            return cur;
        }
        boolean optStop = cur.optionalStop_;
        int skipMask = cur.blockSkipMask_;
        boolean singleBlock = cur.singleBlock_;
        boolean dryRun = cur.dryRun_;
        double dryRunFeed = cur.dryRunFeedMmPerMin_;
        boolean machineLock = cur.machineLock_;
        boolean mstLock = cur.mstLock_;

        Boolean optStopVal = getBooleanAlias(obj, "optionalStop", "m01", "optStop");
        if (optStopVal != null) {
            optStop = optStopVal;
        }

        if (obj.has("blockSkipMask") && !obj.get("blockSkipMask").isJsonNull()) {
            skipMask = obj.get("blockSkipMask").getAsInt() & ALL_BLOCK_SKIP_MASK;
        }
        if (obj.has("blockSkipLevels") && !obj.get("blockSkipLevels").isJsonNull()) {
            if (!obj.get("blockSkipLevels").isJsonArray()) {
                throw new IllegalArgumentException("blockSkipLevels must be an array of integers (1-9)");
            }
            int nextMask = 0;
            for (JsonElement el : obj.getAsJsonArray("blockSkipLevels")) {
                int lv = el.getAsInt();
                if ((lv < 1) || (lv > 9)) {
                    throw new IllegalArgumentException("Block skip level out of range (1-9): " + lv);
                }
                nextMask |= (1 << (lv - 1));
            }
            skipMask = nextMask;
        }
        Boolean skipLevel1 = getBooleanAlias(obj, "blockSkip", "blockDelete", "bdt");
        if (skipLevel1 != null) {
            skipMask = skipLevel1 ? (skipMask | 1) : (skipMask & ~1);
        }
        for (int i = 1; i <= 9; i++) {
            String key = "blockSkip" + i;
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                int bit = 1 << (i - 1);
                skipMask = obj.get(key).getAsBoolean() ? (skipMask | bit) : (skipMask & ~bit);
            }
        }

        Boolean sbkVal = getBooleanAlias(obj, "singleBlock", "sbk");
        if (sbkVal != null) {
            singleBlock = sbkVal;
        }
        if (obj.has("dryRun") && !obj.get("dryRun").isJsonNull()) {
            dryRun = obj.get("dryRun").getAsBoolean();
        }
        if (obj.has("dryRunFeedMmPerMin") && !obj.get("dryRunFeedMmPerMin").isJsonNull()) {
            dryRunFeed = obj.get("dryRunFeedMmPerMin").getAsDouble();
        } else if (obj.has("dryRunFeed") && !obj.get("dryRunFeed").isJsonNull()) {
            dryRunFeed = obj.get("dryRunFeed").getAsDouble();
        }
        Boolean mlkVal = getBooleanAlias(obj, "machineLock", "mlk");
        if (mlkVal != null) {
            machineLock = mlkVal;
        }
        Boolean mstVal = getBooleanAlias(obj, "mstLock", "mst");
        if (mstVal != null) {
            mstLock = mstVal;
        }

        return new OptionalSwitches(optStop, skipMask, singleBlock, dryRun, dryRunFeed, machineLock, mstLock);
    }

    private static Boolean getBooleanAlias(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                return obj.get(key).getAsBoolean();
            }
        }
        return null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof OptionalSwitches that)) {
            return false;
        }
        return (optionalStop_ == that.optionalStop_)
                && (blockSkipMask_ == that.blockSkipMask_)
                && (singleBlock_ == that.singleBlock_)
                && (dryRun_ == that.dryRun_)
                && (Double.compare(dryRunFeedMmPerMin_, that.dryRunFeedMmPerMin_) == 0)
                && (machineLock_ == that.machineLock_)
                && (mstLock_ == that.mstLock_);
    }

    @Override
    public int hashCode() {
        return Objects.hash(optionalStop_, blockSkipMask_, singleBlock_, dryRun_,
                dryRunFeedMmPerMin_, machineLock_, mstLock_);
    }

    @Override
    public String toString() {
        return summary();
    }
}
