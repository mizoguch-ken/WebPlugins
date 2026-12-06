package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.function.Function;

/**
 * Public JavaScript sub-facade ({@code webauto.page()}) exposing unified asynchronous page
 * navigation, observation, interaction, extraction, and cookie operations across both
 * {@code "webview"} and {@code "cdp"} sessions.
 */
public final class PageApi {

    private final WebAuto owner_;
    private final BrowserSessionManager sessions_;
    private final WebAutoPolicy policy_;
    private final TaskManager tasks_;

    PageApi(
            WebAuto owner,
            BrowserSessionManager sessions,
            WebAutoPolicy policy,
            TaskManager tasks) {
        owner_ = owner;
        sessions_ = sessions;
        policy_ = policy;
        tasks_ = tasks;
    }

    public String navigate(String sessionId, String url) {
        return submitForSession("page_navigate", sessionId, () -> policy_.validateNavigationUrl(url),
                cancel -> JsonUtil.GSON.toJson(sessions_.navigate(sessionId, url, 0L, cancel)));
    }

    public String back(String sessionId) {
        return submitForSession("page_back", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.back(sessionId, 0L, cancel)));
    }

    public String forward(String sessionId) {
        return submitForSession("page_forward", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.forward(sessionId, 0L, cancel)));
    }

    public String reload(String sessionId) {
        return submitForSession("page_reload", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.reload(sessionId, 0L, cancel)));
    }

    public String snapshot(String sessionId, String optionsJson) {
        return submitForSession("page_snapshot", sessionId, () -> parseOptional(optionsJson, "snapshotOptions"),
                cancel -> {
                    JsonObject opts = parseOptional(optionsJson, "snapshotOptions");
                    int maxEl = JsonUtil.optInt(opts, "maxElements", BrowserSessionManager.DEFAULT_SNAPSHOT_ELEMENTS);
                    int maxTxt = JsonUtil.optInt(opts, "maxTextChars", BrowserSessionManager.DEFAULT_SNAPSHOT_TEXT_CHARS);
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(sessions_.snapshot(sessionId, maxEl, maxTxt, timeoutMs, cancel));
                });
    }

    public String screenshot(String sessionId, String optionsJson) {
        return submitForSession("page_screenshot", sessionId, () -> {
            JsonObject opts = parseOptional(optionsJson, "screenshotOptions");
            String savePath = JsonUtil.optString(opts, "savePath");
            if ((savePath != null) && !savePath.isBlank()) {
                sessions_.requireSandboxWritePath(savePath, false);
            }
        }, cancel -> {
            JsonObject opts = parseOptional(optionsJson, "screenshotOptions");
            boolean fullPage = JsonUtil.optBoolean(opts, "fullPage", false);
            String savePath = JsonUtil.optString(opts, "savePath");
            Boolean includeData = JsonUtil.optBoolean(opts, "includeDataUrl");
            long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
            return JsonUtil.GSON.toJson(
                    sessions_.screenshot(sessionId, fullPage, savePath, includeData, timeoutMs, cancel));
        });
    }

    public String click(String sessionId, String target) {
        return submitForSession("page_click", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.click(sessionId, target, 0L, cancel)));
    }

    public String type(String sessionId, String target, String text, String optionsJson) {
        return submitForSession("page_type", sessionId, () -> parseOptional(optionsJson, "typeOptions"),
                cancel -> {
                    JsonObject opts = parseOptional(optionsJson, "typeOptions");
                    boolean clear = JsonUtil.optBoolean(opts, "clear", true);
                    boolean submit = JsonUtil.optBoolean(opts, "submit", false);
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(
                            sessions_.type(sessionId, target, text, clear, submit, timeoutMs, cancel));
                });
    }

    public String select(String sessionId, String target, String value) {
        return submitForSession("page_select", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.select(sessionId, target, value, 0L, cancel)));
    }

    public String check(String sessionId, String target, boolean checked) {
        return submitForSession("page_check", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.check(sessionId, target, checked, 0L, cancel)));
    }

    public String press(String sessionId, String key) {
        return submitForSession("page_press", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.press(sessionId, key, 0L, cancel)));
    }

    public String scroll(String sessionId, String optionsJson) {
        return submitForSession("page_scroll", sessionId, () -> parseOptional(optionsJson, "scrollOptions"),
                cancel -> {
                    JsonObject opts = parseOptional(optionsJson, "scrollOptions");
                    String direction = JsonUtil.optString(opts, "direction", "down");
                    int amount = JsonUtil.optInt(opts, "amount", 500);
                    String target = JsonUtil.optString(opts, "target");
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(
                            sessions_.scroll(sessionId, direction, amount, target, timeoutMs, cancel));
                });
    }

    public String waitFor(String sessionId, String conditionJson) {
        return submitForSession("page_waitFor", sessionId,
                () -> JsonUtil.parseObject(conditionJson, WebAutoI18n.get("webauto.ctx.condition")),
                cancel -> {
                    JsonObject cond = JsonUtil.parseObject(conditionJson, WebAutoI18n.get("webauto.ctx.condition"));
                    long timeoutMs = JsonUtil.optLong(cond, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(sessions_.waitFor(sessionId, cond, timeoutMs, cancel));
                });
    }

    public String extract(String sessionId, String schemaJson) {
        return submitForSession("page_extract", sessionId, () -> parseSchema(schemaJson),
                cancel -> {
                    JsonElement schema = parseSchema(schemaJson);
                    JsonElement extracted = sessions_.extract(sessionId, schema, 0L, cancel);
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.add("value", extracted);
                    return JsonUtil.GSON.toJson(out);
                });
    }

    public String eval(String sessionId, String script) {
        return submitForSession("page_eval", sessionId, null, cancel -> {
            JsonElement res = sessions_.eval(sessionId, script, 0L, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("value", res);
            return JsonUtil.GSON.toJson(out);
        });
    }

    public String uploadFile(String sessionId, String target, String localPath) {
        return submitForSession("page_uploadFile", sessionId, () -> sessions_.requireSandboxPath(localPath),
                cancel -> JsonUtil.GSON.toJson(sessions_.uploadFile(sessionId, target, localPath, 0L, cancel)));
    }

    public String setViewport(String sessionId, int width, int height) {
        return submitForSession("page_setViewport", sessionId, null, cancel -> {
            sessions_.setViewport(sessionId, width, height, 0L, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("width", width);
            out.addProperty("height", height);
            return JsonUtil.GSON.toJson(out);
        });
    }

    public String cookies(String sessionId) {
        return submitForSession("page_cookies", sessionId, null, cancel -> {
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("cookies", sessions_.cookies(sessionId, 0L, cancel));
            return JsonUtil.GSON.toJson(out);
        });
    }

    public String clearCookies(String sessionId) {
        return submitForSession("page_clearCookies", sessionId, null, cancel -> {
            sessions_.clearCookies(sessionId, 0L, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            return JsonUtil.GSON.toJson(out);
        });
    }

    private String submitForSession(
            String kind,
            String sessionId,
            Runnable preflight,
            Function<CancellationToken, String> work) {
        try {
            sessions_.requireSession(sessionId);
            if (preflight != null) {
                preflight.run();
            }
            String taskId = tasks_.submit(kind, sessionId, (id, cancel) ->
                    new TaskManager.TaskOutcome(work.apply(cancel), cancel.isCancelled()));
            if (taskId == null) {
                owner_.logError(WebAutoI18n.get("webauto.task.rejected"));
            }
            return taskId;
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    private static JsonObject parseOptional(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            return new JsonObject();
        }
        return JsonUtil.parseObject(json, context);
    }

    private static JsonElement parseSchema(String schemaJson) {
        if ((schemaJson == null) || schemaJson.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    WebAutoI18n.get("webauto.json.nonEmptyObject", WebAutoI18n.get("webauto.ctx.extractSchema")));
        }
        String trimmed = schemaJson.trim();
        if (trimmed.startsWith("{")) {
            return JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.extractSchema"));
        }
        return new com.google.gson.JsonPrimitive(trimmed);
    }
}
