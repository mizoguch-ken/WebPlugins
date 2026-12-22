package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonObject;

/**
 * Diagnostic entry recorded during G-code parsing, analysis, or virtual execution.
 *
 * @author mizoguch-ken
 */
public final class GCodeDiagnostic {

    public enum Severity {
        ERROR,
        WARNING,
        INFO
    }

    private final int lineNumber_;
    private final Severity severity_;
    private final String code_;
    private final String message_;
    private final String rawLine_;
    private final String programId_;
    private final int programNumber_;
    private final String programSource_;

    public GCodeDiagnostic(int lineNumber, Severity severity, String code, String message, String rawLine) {
        this(lineNumber, severity, code, message, rawLine, "", -1, "BUFFER");
    }

    public GCodeDiagnostic(int lineNumber, Severity severity, String code, String message, String rawLine,
            String programId, int programNumber, String programSource) {
        lineNumber_ = lineNumber;
        severity_ = (severity != null) ? severity : Severity.INFO;
        code_ = (code != null) ? code : "";
        message_ = (message != null) ? message : "";
        rawLine_ = (rawLine != null) ? rawLine : "";
        programId_ = (programId != null) ? programId : "";
        programNumber_ = programNumber;
        programSource_ = ((programSource != null) && !programSource.isBlank()) ? programSource : "BUFFER";
    }

    public int lineNumber() {
        return lineNumber_;
    }

    public Severity severity() {
        return severity_;
    }

    public String code() {
        return code_;
    }

    public String message() {
        return message_;
    }

    public String rawLine() {
        return rawLine_;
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

    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("line", lineNumber_);
        obj.addProperty("severity", severity_.name());
        obj.addProperty("code", code_);
        obj.addProperty("message", message_);
        obj.addProperty("raw", rawLine_);
        if (!programId_.isEmpty()) {
            obj.addProperty("programId", programId_);
        }
        if (programNumber_ >= 0) {
            obj.addProperty("programNumber", programNumber_);
        }
        obj.addProperty("source", programSource_);
        return obj;
    }
}
