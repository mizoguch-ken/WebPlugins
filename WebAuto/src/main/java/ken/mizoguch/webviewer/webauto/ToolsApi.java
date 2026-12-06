package ken.mizoguch.webviewer.webauto;

/**
 * Public JavaScript sub-facade ({@code webauto.tools()}) exposing canonical OpenAI/Anthropic
 * tool schemas and asynchronous tool execution for custom {@code window.llm} orchestration loops.
 */
public final class ToolsApi {

    private final WebAuto owner_;
    private final BrowserSessionManager sessions_;
    private final LlmAgentRunner runner_;
    private final TaskManager tasks_;

    ToolsApi(
            WebAuto owner,
            BrowserSessionManager sessions,
            LlmAgentRunner runner,
            TaskManager tasks) {
        owner_ = owner;
        sessions_ = sessions;
        runner_ = runner;
        tasks_ = tasks;
    }

    /**
     * Returns JSON array of OpenAI-compatible {@code browser_*} tool definitions.
     */
    public String schema() {
        return runner_.toolsSchemaJson();
    }

    /**
     * Asynchronously executes a single {@code browser_*} tool call against {@code sessionId}
     * and returns its {@code taskId}.
     */
    public String execute(String sessionId, String toolName, String argsJson) {
        try {
            sessions_.requireSession(sessionId);
            if ((argsJson != null) && !argsJson.trim().isEmpty()) {
                JsonUtil.parseObject(argsJson, WebAutoI18n.get("webauto.ctx.toolArgs"));
            }
            String taskId = tasks_.submit("tool_execute", sessionId, (id, cancel) -> {
                String res = runner_.executeToolAsJson(sessionId, toolName, argsJson, cancel);
                return new TaskManager.TaskOutcome(res, cancel.isCancelled());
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
}
