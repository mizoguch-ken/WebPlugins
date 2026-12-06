package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonObject;

/**
 * Public JavaScript sub-facade ({@code webauto.agent()}) managing LLM endpoint profiles and
 * running the turnkey Observe -&gt; Think -&gt; Act autonomous browser agent.
 */
public final class AgentApi {

    private final WebAuto owner_;
    private final BrowserSessionManager sessions_;
    private final LlmAgentClient llmClient_;
    private final LlmAgentRunner runner_;
    private final WebAutoPolicy policy_;
    private final TaskManager tasks_;

    AgentApi(
            WebAuto owner,
            BrowserSessionManager sessions,
            LlmAgentClient llmClient,
            LlmAgentRunner runner,
            WebAutoPolicy policy,
            TaskManager tasks) {
        owner_ = owner;
        sessions_ = sessions;
        llmClient_ = llmClient;
        runner_ = runner;
        policy_ = policy;
        tasks_ = tasks;
    }

    public String setProfile(String name, String configJson) {
        try {
            LlmAgentClient.AgentProfile prof = llmClient_.setProfile(name, configJson);
            return JsonUtil.GSON.toJson(prof.toPublicJson());
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    public String useProfile(String name) {
        try {
            LlmAgentClient.AgentProfile prof = llmClient_.useProfile(name);
            return JsonUtil.GSON.toJson(prof.toPublicJson());
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    public Boolean removeProfile(String name) {
        try {
            return Boolean.valueOf(llmClient_.removeProfile(name));
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return Boolean.FALSE;
        }
    }

    public String profileInfo(String name) {
        return llmClient_.profileInfoJson(name);
    }

    public String listProfiles() {
        return llmClient_.listProfilesJson();
    }

    /**
     * Asynchronously executes the autonomous LLM browser agent for {@code goal} on {@code sessionId}.
     */
    public String run(String sessionId, String goal, String optionsJson) {
        try {
            sessions_.requireSession(sessionId);
            if ((goal == null) || goal.trim().isEmpty()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.agent.goalEmpty"));
            }
            JsonObject opts = ((optionsJson == null) || optionsJson.trim().isEmpty())
                    ? new JsonObject()
                    : JsonUtil.parseObject(optionsJson, WebAutoI18n.get("webauto.ctx.agentOptions"));
            llmClient_.requireProfile(JsonUtil.optString(opts, "profile"));
            String startUrl = JsonUtil.optString(opts, "startUrl");
            if ((startUrl != null) && !startUrl.isBlank()) {
                policy_.validateNavigationUrl(startUrl);
            }
            String taskId = tasks_.submit("agent_run", sessionId, (id, cancel) -> {
                String resultJson = runner_.run(id, sessionId, goal, opts, cancel);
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
}
