package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;

/**
 * Public JavaScript sub-facade ({@code webauto.sessions()}) for detecting local Chromium browsers
 * and creating/managing isolated {@code "webview"} or {@code "cdp"} browser sessions.
 */
public final class SessionApi {

    private final WebAuto owner_;
    private final BrowserSessionManager sessions_;
    private final WebAutoPolicy policy_;
    private final TaskManager tasks_;

    SessionApi(
            WebAuto owner,
            BrowserSessionManager sessions,
            WebAutoPolicy policy,
            TaskManager tasks) {
        owner_ = owner;
        sessions_ = sessions;
        policy_ = policy;
        tasks_ = tasks;
    }

    /**
     * Detects locally installed Chrome, Edge, Chromium, or Brave executables.
     */
    public String detectBrowsers() {
        List<CdpBrowserLauncher.DetectedBrowser> list = CdpBrowserLauncher.detectBrowsers();
        JsonArray arr = new JsonArray();
        for (CdpBrowserLauncher.DetectedBrowser b : list) {
            arr.add(b.toJsonObject());
        }
        return JsonUtil.GSON.toJson(arr);
    }

    /**
     * Asynchronously creates a {@code "webview"} or {@code "cdp"} session and returns its {@code taskId}.
     */
    public String create(String configJson) {
        try {
            String requestedId = null;
            JsonObject obj = ((configJson != null) && !configJson.trim().isEmpty())
                    ? JsonUtil.parseObject(configJson, WebAutoI18n.get("webauto.ctx.sessionConfig"))
                    : new JsonObject();
            if (obj.size() > 0) {
                String idVal = JsonUtil.optString(obj, "id", JsonUtil.optString(obj, "sessionId"));
                if ((idVal != null) && !idVal.isBlank()) {
                    requestedId = idVal.trim();
                }
                String url = JsonUtil.optString(obj, "url");
                if ((url != null) && !url.isBlank()) {
                    policy_.validateNavigationUrl(url);
                }
                String cdpUrl = JsonUtil.optString(obj, "cdpUrl");
                if ((cdpUrl != null) && !cdpUrl.isBlank()) {
                    policy_.validateCdpUrl(cdpUrl);
                }
                String profileDir = JsonUtil.optString(obj, "profileDir");
                if ((profileDir != null) && !profileDir.isBlank()) {
                    sessions_.requireSandboxWritePath(profileDir, true);
                }
                String downloadDir = JsonUtil.optString(obj, "downloadDir");
                if ((downloadDir != null) && !downloadDir.isBlank()) {
                    sessions_.requireSandboxWritePath(downloadDir, true);
                }
                String userAgent = JsonUtil.optString(obj, "userAgent");
                if ((userAgent != null) && !userAgent.isBlank()) {
                    CdpBrowserLauncher.sanitizeUserAgent(userAgent);
                }
            }
            JsonObject parsedConfig = obj;
            String taskId = tasks_.submit("session_create", requestedId, (id, cancel) -> {
                JsonObject summary = sessions_.createSession(parsedConfig, cancel);
                return new TaskManager.TaskOutcome(JsonUtil.GSON.toJson(summary), cancel.isCancelled());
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
     * Closes an active session (and shuts down any managed CDP browser process).
     */
    public Boolean close(String sessionId) {
        tasks_.cancelSession(sessionId);
        return Boolean.valueOf(sessions_.closeSession(sessionId));
    }

    /**
     * Closes all active sessions.
     */
    public Integer closeAll() {
        tasks_.cancelAll();
        return Integer.valueOf(sessions_.closeAll());
    }

    /**
     * Returns JSON array of active sessions ({@code sessionId}, {@code engine}, {@code visible}).
     */
    public String list() {
        return JsonUtil.GSON.toJson(sessions_.listSessionsJson());
    }

    /**
     * Asynchronously queries live page info for {@code sessionId}.
     */
    public String info(String sessionId) {
        try {
            sessions_.requireSession(sessionId);
            return tasks_.submit("session_info", sessionId, (taskId, cancel) -> {
                JsonObject summary = sessions_.sessionInfo(sessionId, 0L, cancel);
                return new TaskManager.TaskOutcome(JsonUtil.GSON.toJson(summary), cancel.isCancelled());
            });
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    /**
     * Shows / brings to front the browser window of {@code sessionId}.
     */
    public Boolean show(String sessionId) {
        return Boolean.valueOf(sessions_.showSession(sessionId));
    }

    /**
     * Hides the {@code WebView} window of {@code sessionId} cleanly without closing the session.
     */
    public Boolean hide(String sessionId) {
        return Boolean.valueOf(sessions_.hideSession(sessionId));
    }

    /**
     * Opens or focuses {@code Dbg} DevTools attached to {@code sessionId}.
     */
    public Boolean openDevTools(String sessionId) {
        try {
            return Boolean.valueOf(owner_.openDevToolsForSession(sessionId, "webauto"));
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return Boolean.FALSE;
        }
    }
}
