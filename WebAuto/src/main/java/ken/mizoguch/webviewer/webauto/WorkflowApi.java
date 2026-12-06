package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Public JavaScript sub-facade ({@code webauto.workflow()}) validating and asynchronously executing
 * deterministic JSON business workflows (including hybrid {@code llmDecide} steps).
 */
public final class WorkflowApi {

    private static final long MAX_WORKFLOW_FILE_BYTES = 8L * 1024L * 1024L;

    private final WebAuto owner_;
    private final BrowserSessionManager sessions_;
    private final WorkflowEngine engine_;
    private final TaskManager tasks_;

    WorkflowApi(
            WebAuto owner,
            BrowserSessionManager sessions,
            WorkflowEngine engine,
            TaskManager tasks) {
        owner_ = owner;
        sessions_ = sessions;
        engine_ = engine;
        tasks_ = tasks;
    }

    /**
     * Validates a workflow JSON string synchronously and returns {@code {valid, stepCount, errors}}.
     */
    public String validate(String workflowJson) {
        return engine_.validate(workflowJson);
    }

    /**
     * Asynchronously executes a JSON workflow against {@code sessionId} and returns {@code taskId}.
     */
    public String run(String sessionId, String workflowJson, String optionsJson) {
        try {
            sessions_.requireSession(sessionId);
            JsonObject workflow = JsonUtil.parseObject(workflowJson, WebAutoI18n.get("webauto.ctx.workflow"));
            JsonObject options = ((optionsJson == null) || optionsJson.trim().isEmpty())
                    ? new JsonObject()
                    : JsonUtil.parseObject(optionsJson, WebAutoI18n.get("webauto.ctx.workflowOptions"));
            String taskId = tasks_.submit("workflow_run", sessionId, (id, cancel) -> {
                String resultJson = engine_.execute(id, sessionId, workflow, options, cancel);
                return new TaskManager.TaskOutcome(resultJson, cancel.isCancelled());
            });
            if (taskId == null) {
                owner_.logError(WebAutoI18n.get("webauto.task.rejected"));
            }
            return taskId;
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    /**
     * Loads a workflow JSON file inside {@code webPath} and executes it asynchronously against {@code sessionId}.
     */
    public String runFile(String sessionId, String path, String optionsJson) {
        try {
            sessions_.requireSession(sessionId);
            Path resolved = sessions_.requireSandboxPath(path);
            String json = readUtf8Bounded(resolved, MAX_WORKFLOW_FILE_BYTES,
                    WebAutoI18n.get("webauto.ctx.workflowFile"));
            JsonObject workflow = JsonUtil.parseObject(json, WebAutoI18n.get("webauto.ctx.workflow"));
            JsonObject options = ((optionsJson == null) || optionsJson.trim().isEmpty())
                    ? new JsonObject()
                    : JsonUtil.parseObject(optionsJson, WebAutoI18n.get("webauto.ctx.workflowOptions"));
            String taskId = tasks_.submit("workflow_run_file", sessionId, (id, cancel) -> {
                String resultJson = engine_.execute(id, sessionId, workflow, options, cancel);
                return new TaskManager.TaskOutcome(resultJson, cancel.isCancelled());
            });
            if (taskId == null) {
                owner_.logError(WebAutoI18n.get("webauto.task.rejected"));
            }
            return taskId;
        } catch (IOException | RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    private static String readUtf8Bounded(Path file, long maxBytes, String label) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException(WebAutoI18n.get("webauto.sandbox.notRegularFile", label, file.getFileName()));
        }
        if (Files.size(file) > maxBytes) {
            throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes", label, maxBytes));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        long total = 0L;
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes", label, maxBytes));
                }
                out.write(buf, 0, n);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
