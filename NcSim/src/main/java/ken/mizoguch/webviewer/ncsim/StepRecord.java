package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable per-step snapshot capturing local, common, and system variable states and step diffs.
 *
 * @author mizoguch-ken
 */
public final class StepRecord {

    public record VarChange(Double before, Double after) {

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            if (before != null) {
                obj.addProperty("before", before);
            } else {
                obj.add("before", null);
            }
            if (after != null) {
                obj.addProperty("after", after);
            } else {
                obj.add("after", null);
            }
            return obj;
        }
    }

    private final int stepIndex_;
    private final int lineNumber_;
    private final String rawLine_;
    private final double timeSec_;
    private final int segmentStartIndex_;
    private final int segmentEndIndex_;
    private final int localScopeDepth_;
    private final Map<Integer, Double> localVariables_;
    private final Map<Integer, Double> commonVariables_;
    private final Map<Integer, Double> systemVariables_;
    private final Map<Integer, VarChange> changedVariables_;
    private final String programId_;
    private final int programNumber_;
    private final String programSource_;
    private final List<String> callStack_;

    public StepRecord(int stepIndex, int lineNumber, String rawLine, double timeSec,
            int segmentStartIndex, int segmentEndIndex, int localScopeDepth,
            Map<Integer, Double> localVariables, Map<Integer, Double> commonVariables,
            Map<Integer, Double> systemVariables, Map<Integer, VarChange> changedVariables) {
        this(stepIndex, lineNumber, rawLine, timeSec, segmentStartIndex, segmentEndIndex, localScopeDepth,
                localVariables, commonVariables, systemVariables, changedVariables, "", 0, "BUFFER", List.of());
    }

    public StepRecord(int stepIndex, int lineNumber, String rawLine, double timeSec,
            int segmentStartIndex, int segmentEndIndex, int localScopeDepth,
            Map<Integer, Double> localVariables, Map<Integer, Double> commonVariables,
            Map<Integer, Double> systemVariables, Map<Integer, VarChange> changedVariables,
            String programId, int programNumber, String programSource, List<String> callStack) {
        stepIndex_ = stepIndex;
        lineNumber_ = lineNumber;
        rawLine_ = (rawLine != null) ? rawLine : "";
        timeSec_ = timeSec;
        segmentStartIndex_ = segmentStartIndex;
        segmentEndIndex_ = segmentEndIndex;
        localScopeDepth_ = localScopeDepth;
        localVariables_ = Collections.unmodifiableMap(new LinkedHashMap<>(localVariables));
        commonVariables_ = Collections.unmodifiableMap(new LinkedHashMap<>(commonVariables));
        systemVariables_ = Collections.unmodifiableMap(new LinkedHashMap<>(systemVariables));
        changedVariables_ = Collections.unmodifiableMap(new LinkedHashMap<>(changedVariables));
        programId_ = (programId != null) ? programId : "";
        programNumber_ = programNumber;
        programSource_ = ((programSource != null) && !programSource.isBlank()) ? programSource : "BUFFER";
        callStack_ = (callStack != null)
                ? Collections.unmodifiableList(new ArrayList<>(callStack))
                : List.of();
    }

    public int stepIndex() {
        return stepIndex_;
    }

    public int lineNumber() {
        return lineNumber_;
    }

    public String rawLine() {
        return rawLine_;
    }

    public double timeSec() {
        return timeSec_;
    }

    public int segmentStartIndex() {
        return segmentStartIndex_;
    }

    public int segmentEndIndex() {
        return segmentEndIndex_;
    }

    public int localScopeDepth() {
        return localScopeDepth_;
    }

    public Map<Integer, Double> localVariables() {
        return localVariables_;
    }

    public Map<Integer, Double> commonVariables() {
        return commonVariables_;
    }

    public Map<Integer, Double> systemVariables() {
        return systemVariables_;
    }

    public Map<Integer, VarChange> changedVariables() {
        return changedVariables_;
    }

    public String programId() {
        return programId_;
    }

    public int programNumber() {
        return programNumber_;
    }

    public String programSource() {
        return programSource_;
    }

    public List<String> callStack() {
        return callStack_;
    }

    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("stepIndex", stepIndex_);
        obj.addProperty("line", lineNumber_);
        obj.addProperty("raw", rawLine_);
        if (!programId_.isEmpty()) {
            obj.addProperty("programId", programId_);
        }
        if (programNumber_ > 0) {
            obj.addProperty("programNumber", programNumber_);
        }
        obj.addProperty("programSource", programSource_);
        JsonArray cs = new JsonArray();
        for (String frame : callStack_) {
            cs.add(frame);
        }
        obj.add("callStack", cs);
        obj.addProperty("timeSec", timeSec_);
        obj.addProperty("segmentStart", segmentStartIndex_);
        obj.addProperty("segmentEnd", segmentEndIndex_);
        obj.addProperty("localScopeDepth", localScopeDepth_);
        obj.add("local", mapToJson(localVariables_));
        obj.add("common", mapToJson(commonVariables_));
        obj.add("system", mapToJson(systemVariables_));
        JsonObject chg = new JsonObject();
        for (Map.Entry<Integer, VarChange> e : changedVariables_.entrySet()) {
            chg.add(String.valueOf(e.getKey()), e.getValue().toJsonObject());
        }
        obj.add("changed", chg);
        return obj;
    }

    private static JsonObject mapToJson(Map<Integer, Double> map) {
        JsonObject obj = new JsonObject();
        for (Map.Entry<Integer, Double> e : map.entrySet()) {
            obj.addProperty(String.valueOf(e.getKey()), e.getValue());
        }
        return obj;
    }
}
