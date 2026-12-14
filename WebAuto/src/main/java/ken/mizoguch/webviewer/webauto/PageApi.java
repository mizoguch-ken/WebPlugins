package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Public JavaScript sub-facade ({@code webauto.page()}) exposing unified asynchronous page
 * navigation, observation, interaction, frames, storage, cookies, dialogs, network, PDF,
 * downloads, tabs, and extraction operations across {@code "webview"} and {@code "cdp"} sessions.
 */
public final class PageApi {

    private record NewTabSpec(String url, boolean switchToTab, long timeoutMs) {
    }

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
                (opts, cancel) -> {
                    int maxEl = JsonUtil.optInt(opts, "maxElements", BrowserSessionManager.DEFAULT_SNAPSHOT_ELEMENTS);
                    int maxTxt = JsonUtil.optInt(opts, "maxTextChars", BrowserSessionManager.DEFAULT_SNAPSHOT_TEXT_CHARS);
                    String frame = JsonUtil.optString(opts, "frame");
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(sessions_.snapshot(sessionId, maxEl, maxTxt, frame, timeoutMs, cancel));
                });
    }

    public String screenshot(String sessionId, String optionsJson) {
        return submitForSession("page_screenshot", sessionId, () -> {
            JsonObject opts = parseOptional(optionsJson, "screenshotOptions");
            String savePath = JsonUtil.optString(opts, "savePath");
            if ((savePath != null) && !savePath.isBlank()) {
                sessions_.requireSandboxWritePath(savePath, false);
            }
            return opts;
        }, (opts, cancel) -> {
            boolean fullPage = JsonUtil.optBoolean(opts, "fullPage", false);
            String target = JsonUtil.optString(opts, "target");
            String frame = JsonUtil.optString(opts, "frame");
            String savePath = JsonUtil.optString(opts, "savePath");
            Boolean includeData = JsonUtil.optBoolean(opts, "includeDataUrl");
            long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
            return JsonUtil.GSON.toJson(
                    sessions_.screenshot(sessionId, fullPage, target, frame, savePath, includeData, timeoutMs, cancel));
        });
    }

    public String click(String sessionId, String target) {
        return submitForSession("page_click", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.click(sessionId, target, 0L, cancel)));
    }

    public String hover(String sessionId, String target) {
        return submitForSession("page_hover", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.hover(sessionId, target, null, 0L, cancel)));
    }

    public String doubleClick(String sessionId, String target) {
        return submitForSession("page_doubleClick", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(
                        sessions_.click(sessionId, target, "left", 2, List.of(), null, 0L, cancel)));
    }

    public String rightClick(String sessionId, String target) {
        return submitForSession("page_rightClick", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(
                        sessions_.click(sessionId, target, "right", 1, List.of(), null, 0L, cancel)));
    }

    public String dragAndDrop(String sessionId, String source, String target) {
        return submitForSession("page_dragAndDrop", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(
                        sessions_.dragAndDrop(sessionId, source, target, 5, null, 0L, cancel)));
    }

    public String focus(String sessionId, String target) {
        return submitForSession("page_focus", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.focus(sessionId, target, null, 0L, cancel)));
    }

    public String clear(String sessionId, String target) {
        return submitForSession("page_clear", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.clear(sessionId, target, null, 0L, cancel)));
    }

    public String type(String sessionId, String target, String text, String optionsJson) {
        return submitForSession("page_type", sessionId, () -> parseOptional(optionsJson, "typeOptions"),
                (opts, cancel) -> {
                    boolean clear = JsonUtil.optBoolean(opts, "clear", true);
                    boolean submit = JsonUtil.optBoolean(opts, "submit", false);
                    long delayMs = JsonUtil.optLong(opts, "delayMs", 0L);
                    String frame = JsonUtil.optString(opts, "frame");
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(
                            sessions_.type(sessionId, target, text, clear, submit, delayMs, frame, timeoutMs, cancel));
                });
    }

    public String select(String sessionId, String target, String value) {
        return submitForSession("page_select", sessionId, null, cancel -> {
            JsonElement parsed = parseSelectValueOrArray(value);
            return JsonUtil.GSON.toJson(sessions_.select(sessionId, target, parsed, null, 0L, cancel));
        });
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
                (opts, cancel) -> {
                    String direction = JsonUtil.optString(opts, "direction", "down");
                    int amount = JsonUtil.optInt(opts, "amount", 500);
                    String target = JsonUtil.optString(opts, "target");
                    String frame = JsonUtil.optString(opts, "frame");
                    long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(
                            sessions_.scroll(sessionId, direction, amount, target, frame, timeoutMs, cancel));
                });
    }

    public String frames(String sessionId) {
        return submitForSession("page_frames", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.frames(sessionId, 0L, cancel)));
    }

    public String switchFrame(String sessionId, String frameTarget) {
        return submitForSession("page_switchFrame", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.switchFrame(sessionId, frameTarget, 0L, cancel)));
    }

    public String waitFor(String sessionId, String conditionJson) {
        return submitForSession("page_waitFor", sessionId,
                () -> JsonUtil.parseObject(conditionJson, WebAutoI18n.get("webauto.ctx.condition")),
                (cond, cancel) -> {
                    String frame = JsonUtil.optString(cond, "frame");
                    long timeoutMs = JsonUtil.optLong(cond, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(sessions_.waitFor(sessionId, cond, frame, timeoutMs, cancel));
                });
    }

    public String extract(String sessionId, String schemaJson) {
        return submitForSession("page_extract", sessionId, () -> parseSchema(schemaJson),
                (schema, cancel) -> {
                    String frame = schema.isJsonObject() ? JsonUtil.optString(schema.getAsJsonObject(), "frame") : null;
                    JsonElement extracted = sessions_.extract(sessionId, schema, frame, 0L, cancel);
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

    public String setCookies(String sessionId, String cookiesJson) {
        return submitForSession("page_setCookies", sessionId, () -> parseCookiesElement(cookiesJson),
                (parsed, cancel) -> JsonUtil.GSON.toJson(sessions_.setCookies(sessionId, parsed, 0L, cancel)));
    }

    public String deleteCookie(String sessionId, String name, String optionsJson) {
        return submitForSession("page_deleteCookie", sessionId,
                () -> parseOptional(optionsJson, WebAutoI18n.get("webauto.ctx.cookies")),
                (opts, cancel) -> JsonUtil.GSON.toJson(sessions_.deleteCookie(sessionId, name, opts, 0L, cancel)));
    }

    public String getStorage(String sessionId, String type) {
        return submitForSession("page_getStorage", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.getStorage(sessionId, type, 0L, cancel)));
    }

    public String setStorage(String sessionId, String type, String entriesJson) {
        return submitForSession("page_setStorage", sessionId,
                () -> JsonUtil.parseObject(entriesJson, WebAutoI18n.get("webauto.ctx.storage")),
                (entries, cancel) -> JsonUtil.GSON.toJson(sessions_.setStorage(sessionId, type, entries, 0L, cancel)));
    }

    public String clearStorage(String sessionId, String type) {
        return submitForSession("page_clearStorage", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.clearStorage(sessionId, type, 0L, cancel)));
    }

    public String exportState(String sessionId, String savePath) {
        return submitForSession("page_exportState", sessionId, () -> {
            if ((savePath != null) && !savePath.isBlank()) {
                sessions_.requireSandboxWritePath(savePath, false);
            }
        }, cancel -> JsonUtil.GSON.toJson(sessions_.exportState(sessionId, savePath, 0L, cancel)));
    }

    public String importState(String sessionId, String stateJsonOrPath) {
        return submitForSession("page_importState", sessionId, () -> {
            if ((stateJsonOrPath == null) || stateJsonOrPath.trim().isEmpty()) {
                throw new IllegalArgumentException(
                        WebAutoI18n.get("webauto.json.nonEmptyObject", WebAutoI18n.get("webauto.ctx.state")));
            }
            String trimmed = stateJsonOrPath.trim();
            if (trimmed.startsWith("{")) {
                return JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.state"));
            }
            sessions_.requireSandboxPath(trimmed);
            return null;
        }, (parsedObj, cancel) -> JsonUtil.GSON.toJson(
                (parsedObj != null)
                        ? sessions_.importStateObject(sessionId, parsedObj, false, 0L, cancel)
                        : sessions_.importState(sessionId, stateJsonOrPath, false, 0L, cancel)));
    }

    public String handleDialog(String sessionId, String policyJson) {
        return submitForSession("page_handleDialog", sessionId,
                () -> parseOptional(policyJson, WebAutoI18n.get("webauto.ctx.dialogPolicy")),
                (opts, cancel) -> JsonUtil.GSON.toJson(sessions_.setDialogPolicy(sessionId, opts)));
    }

    public String dialogs(String sessionId) {
        return submitForSession("page_dialogs", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.dialogs(sessionId)));
    }

    public String setHeaders(String sessionId, String headersJson) {
        return submitForSession("page_setHeaders", sessionId,
                () -> JsonUtil.parseObject(headersJson, WebAutoI18n.get("webauto.ctx.headers")),
                (hdrs, cancel) -> JsonUtil.GSON.toJson(sessions_.setHeaders(sessionId, hdrs, 0L, cancel)));
    }

    public String waitForResponse(String sessionId, String conditionJson) {
        return submitForSession("page_waitForResponse", sessionId,
                () -> parseOptional(conditionJson, WebAutoI18n.get("webauto.ctx.condition")),
                (cond, cancel) -> {
                    long timeoutMs = JsonUtil.optLong(cond, "timeoutMs", 0L);
                    return JsonUtil.GSON.toJson(sessions_.waitForResponse(sessionId, cond, timeoutMs, cancel));
                });
    }

    public String printToPdf(String sessionId, String optionsJson) {
        return submitForSession("page_printToPdf", sessionId, () -> {
            JsonObject opts = parseOptional(optionsJson, WebAutoI18n.get("webauto.ctx.pdfOptions"));
            String savePath = JsonUtil.optString(opts, "savePath");
            if ((savePath != null) && !savePath.isBlank()) {
                sessions_.requireSandboxWritePath(savePath, false);
            }
            return opts;
        }, (opts, cancel) -> {
            long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
            return JsonUtil.GSON.toJson(sessions_.printToPdf(sessionId, opts, timeoutMs, cancel));
        });
    }

    public String setDownloadDir(String sessionId, String dirPath) {
        return submitForSession("page_setDownloadDir", sessionId,
                () -> sessions_.requireSandboxWritePath(dirPath, true),
                cancel -> JsonUtil.GSON.toJson(sessions_.setDownloadDir(sessionId, dirPath, 0L, cancel)));
    }

    public String waitForDownload(String sessionId, String optionsJson) {
        return submitForSession("page_waitForDownload", sessionId, () -> {
            JsonObject opts = parseOptional(optionsJson, WebAutoI18n.get("webauto.ctx.downloadOptions"));
            String dlDir = JsonUtil.optString(opts, "downloadDir");
            if ((dlDir != null) && !dlDir.isBlank()) {
                sessions_.requireSandboxWritePath(dlDir, true);
            }
            return opts;
        }, (opts, cancel) -> {
            long timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
            return JsonUtil.GSON.toJson(sessions_.waitForDownload(sessionId, opts, timeoutMs, cancel));
        });
    }

    public String tabs(String sessionId) {
        return submitForSession("page_tabs", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.tabs(sessionId, 0L, cancel)));
    }

    public String newTab(String sessionId, String optionsJson) {
        return submitForSession("page_newTab", sessionId, () -> {
            String trimmed = (optionsJson != null) ? optionsJson.trim() : "";
            String url = "about:blank";
            boolean switchToTab = true;
            long timeoutMs = 0L;
            if (trimmed.startsWith("{")) {
                JsonObject opts = JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.tabOptions"));
                url = JsonUtil.optString(opts, "url", "about:blank");
                switchToTab = JsonUtil.optBoolean(opts, "switch", true);
                timeoutMs = JsonUtil.optLong(opts, "timeoutMs", 0L);
            } else if (!trimmed.isEmpty()) {
                url = trimmed;
            }
            policy_.validateNavigationUrl(url);
            return new NewTabSpec(url, switchToTab, timeoutMs);
        }, (spec, cancel) -> JsonUtil.GSON.toJson(
                sessions_.newTab(sessionId, spec.url(), spec.switchToTab(), spec.timeoutMs(), cancel)));
    }

    public String switchTab(String sessionId, String tabTargetOrOptionsJson) {
        return submitForSession("page_switchTab", sessionId, () -> {
            String trimmed = (tabTargetOrOptionsJson != null) ? tabTargetOrOptionsJson.trim() : "";
            if (trimmed.startsWith("{")) {
                return JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.tabOptions"));
            }
            return null;
        }, (opts, cancel) -> JsonUtil.GSON.toJson(
                (opts != null)
                        ? sessions_.switchTab(sessionId, opts, 0L, cancel)
                        : sessions_.switchTab(sessionId, tabTargetOrOptionsJson, 0L, cancel)));
    }

    public String closeTab(String sessionId, String tabId) {
        return submitForSession("page_closeTab", sessionId, null,
                cancel -> JsonUtil.GSON.toJson(sessions_.closeTab(sessionId, tabId, 0L, cancel)));
    }

    private String submitForSession(
            String kind,
            String sessionId,
            Runnable preflight,
            Function<CancellationToken, String> work) {
        return submitForSession(kind, sessionId,
                (preflight == null) ? null : () -> {
                    preflight.run();
                    return null;
                },
                (ignored, cancel) -> work.apply(cancel));
    }

    private <T> String submitForSession(
            String kind,
            String sessionId,
            Supplier<T> preflight,
            BiFunction<T, CancellationToken, String> work) {
        try {
            sessions_.requireSession(sessionId);
            T prepared = (preflight != null) ? preflight.get() : null;
            String taskId = tasks_.submit(kind, sessionId, (id, cancel) ->
                    new TaskManager.TaskOutcome(work.apply(prepared, cancel), cancel.isCancelled()));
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

    private static JsonElement parseCookiesElement(String json) {
        String ctx = WebAutoI18n.get("webauto.ctx.cookies");
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.nonEmptyObject", ctx));
        }
        String trimmed = json.trim();
        if (trimmed.startsWith("[")) {
            return JsonUtil.parseArray(trimmed, ctx);
        }
        return JsonUtil.parseObject(trimmed, ctx);
    }

    private static JsonElement parseSelectValueOrArray(String value) {
        if (value == null) {
            return new JsonPrimitive("");
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            try {
                return JsonUtil.parseArray(trimmed, "value");
            } catch (RuntimeException ignored) {
            }
        }
        return new JsonPrimitive(value);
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
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && (trimmed.length() >= 2)) {
            JsonElement strEl = JsonUtil.parseElementQuietly(trimmed);
            if (strEl.isJsonPrimitive() && strEl.getAsJsonPrimitive().isString()) {
                return strEl;
            }
        }
        return new JsonPrimitive(trimmed);
    }
}
