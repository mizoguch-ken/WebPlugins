package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Deterministic structured workflow validator and executor with variable templating
 * ({@code {{var}}}), retries, conditionals ({@code if}), loops ({@code forEach}, {@code while}),
 * error handling ({@code try}), sub-workflows ({@code call}), sandbox data I/O ({@code readData},
 * {@code writeData}), assertions, human confirmations ({@code confirm}), and hybrid
 * {@code llmDecide} steps.
 */
final class WorkflowEngine {

    static final int MAX_WORKFLOW_DEPTH = 8;
    static final int DEFAULT_WHILE_MAX_ITERATIONS = 20;
    static final int MAX_WHILE_ITERATIONS = 200;

    private static final Pattern TEMPLATE_TOKEN = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}");
    private static final Set<String> VALID_ACTIONS = Set.of(
            "navigate", "open", "back", "forward", "reload",
            "waitfor", "wait", "click", "hover", "doubleclick", "dblclick",
            "rightclick", "contextmenu", "draganddrop", "drag", "focus", "clear",
            "type", "fill", "select", "check", "press", "scroll",
            "frames", "switchframe", "frame",
            "tabs", "newtab", "switchtab", "closetab",
            "setcookies", "clearcookies", "deletecookie",
            "getstorage", "setstorage", "clearstorage", "exportstate", "importstate",
            "dialog", "handledialog", "dialogs", "setheaders",
            "waitforresponse", "printtopdf", "pdf", "setdownloaddir", "waitfordownload",
            "extract", "assert", "snapshot", "screenshot",
            "eval", "uploadfile", "confirm", "setvar", "set", "appendvar", "push",
            "readdata", "readfile", "writedata", "writefile", "savefile", "log",
            "if", "foreach", "while", "try", "call", "subworkflow", "llmdecide");
    private static final String[] LLMDECIDE_OPT_KEYS = {
            "profile", "maxSteps", "includeScreenshot", "confirmActions",
            "temperature", "maxTokens", "timeoutMs", "systemPrompt", "startUrl"
    };

    private final BrowserSessionManager sessions_;
    private final WebAutoPolicy policy_;
    private final TaskManager tasks_;
    private final EventDispatcher dispatcher_;
    private final LlmAgentRunner agentRunner_;

    WorkflowEngine(
            BrowserSessionManager sessions,
            WebAutoPolicy policy,
            TaskManager tasks,
            EventDispatcher dispatcher,
            LlmAgentRunner agentRunner) {
        sessions_ = sessions;
        policy_ = policy;
        tasks_ = tasks;
        dispatcher_ = dispatcher;
        agentRunner_ = agentRunner;
    }

    String validate(String workflowJson) {
        List<String> errors = new ArrayList<>();
        int count = 0;
        try {
            JsonObject root = JsonUtil.parseObject(workflowJson, WebAutoI18n.get("webauto.ctx.workflow"));
            JsonArray steps = JsonUtil.optArray(root, "steps");
            if ((steps == null) || steps.isEmpty()) {
                errors.add(WebAutoI18n.get("webauto.workflow.empty"));
            } else {
                count = validateSteps(steps, "steps", errors);
            }
        } catch (IllegalArgumentException ex) {
            errors.add(ex.getMessage());
        }
        JsonObject result = new JsonObject();
        result.addProperty("valid", errors.isEmpty());
        result.addProperty("stepCount", count);
        JsonArray errArr = new JsonArray();
        for (String err : errors) {
            errArr.add(err);
        }
        result.add("errors", errArr);
        return JsonUtil.GSON.toJson(result);
    }

    private int validateSteps(JsonArray steps, String path, List<String> errors) {
        int count = 0;
        for (int i = 0; i < steps.size(); i++) {
            JsonElement item = steps.get(i);
            String stepPath = path + "[" + i + "]";
            if ((item == null) || !item.isJsonObject()) {
                errors.add(WebAutoI18n.get("webauto.json.mustBeObject", stepPath));
                continue;
            }
            JsonObject step = item.getAsJsonObject();
            String action = JsonUtil.optString(step, "action");
            if ((action == null) || action.isBlank()) {
                errors.add(WebAutoI18n.get("webauto.workflow.missingField", stepPath, "action"));
                continue;
            }
            String norm = action.trim().toLowerCase(Locale.ROOT);
            if (!VALID_ACTIONS.contains(norm)) {
                errors.add(WebAutoI18n.get("webauto.workflow.unknownAction", action));
                continue;
            }
            count++;
            if ("if".equals(norm)) {
                JsonArray thenArr = JsonUtil.optArray(step, "then");
                if (thenArr != null) {
                    count += validateSteps(thenArr, stepPath + ".then", errors);
                }
                JsonArray elseArr = JsonUtil.optArray(step, "else");
                if (elseArr != null) {
                    count += validateSteps(elseArr, stepPath + ".else", errors);
                }
            } else if ("foreach".equals(norm)) {
                JsonArray nested = JsonUtil.optArray(step, "steps");
                if (nested == null) {
                    errors.add(WebAutoI18n.get("webauto.workflow.missingField", stepPath, "steps"));
                } else {
                    count += validateSteps(nested, stepPath + ".steps", errors);
                }
            } else if ("while".equals(norm)) {
                JsonObject cond = JsonUtil.optObject(step, "condition");
                if (cond == null) {
                    errors.add(WebAutoI18n.get("webauto.workflow.missingField", stepPath, "condition"));
                }
                JsonArray nested = JsonUtil.optArray(step, "steps");
                if (nested == null) {
                    errors.add(WebAutoI18n.get("webauto.workflow.missingField", stepPath, "steps"));
                } else {
                    count += validateSteps(nested, stepPath + ".steps", errors);
                }
            } else if ("try".equals(norm)) {
                JsonArray tryArr = JsonUtil.optArray(step, "try");
                String tryKey = "try";
                if (tryArr == null) {
                    tryArr = JsonUtil.optArray(step, "steps");
                    tryKey = "steps";
                }
                if (tryArr == null) {
                    errors.add(WebAutoI18n.get("webauto.workflow.missingField", stepPath, "try"));
                } else {
                    count += validateSteps(tryArr, stepPath + "." + tryKey, errors);
                }
                JsonArray catchArr = JsonUtil.optArray(step, "catch");
                if (catchArr != null) {
                    count += validateSteps(catchArr, stepPath + ".catch", errors);
                }
                JsonArray finallyArr = JsonUtil.optArray(step, "finally");
                if (finallyArr != null) {
                    count += validateSteps(finallyArr, stepPath + ".finally", errors);
                }
            }
        }
        return count;
    }

    String execute(
            String taskId,
            String sessionId,
            JsonObject workflow,
            JsonObject options,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        sessions_.requireSession(sessionId);

        JsonArray steps = JsonUtil.optArray(workflow, "steps");
        if ((steps == null) || steps.isEmpty()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.empty"));
        }

        String name = JsonUtil.optString(workflow, "name", "workflow");
        Map<String, JsonElement> vars = new LinkedHashMap<>();
        mergeVars(vars, JsonUtil.optObject(workflow, "vars"));
        if (options != null) {
            mergeVars(vars, JsonUtil.optObject(options, "vars"));
        }

        ExecState state = new ExecState(taskId, sessionId, vars, policy_.maxWorkflowSteps(), token);
        long startNs = System.nanoTime();
        executeStepList(steps, state);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("workflowName", name);
        out.addProperty("sessionId", sessionId);
        out.addProperty("stepsExecuted", state.stepsExecuted_);
        out.addProperty("elapsedMs", elapsedMs);
        out.add("vars", varsToJson(state.vars_));
        out.add("extracted", state.extracted_);
        out.add("steps", state.stepLogs_);
        return JsonUtil.GSON.toJson(out);
    }

    String executeSingleStep(
            String taskId,
            String sessionId,
            JsonObject step,
            JsonObject vars,
            CancellationToken cancel) {
        if (step == null) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.mustBeObject", "step"));
        }
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("name", "single-step");
        if (vars != null) {
            wrapper.add("vars", vars.deepCopy());
        }
        JsonArray steps = new JsonArray();
        steps.add(step.deepCopy());
        wrapper.add("steps", steps);
        return execute(taskId, sessionId, wrapper, null, cancel);
    }

    private void executeStepList(JsonArray steps, ExecState state) {
        for (int i = 0; i < steps.size(); i++) {
            state.cancel_.checkCancelled();
            JsonElement el = steps.get(i);
            if ((el == null) || !el.isJsonObject()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.mustBeObject", "step[" + i + "]"));
            }
            executeSingleStep(i, el.getAsJsonObject(), state);
        }
    }

    private void executeSingleStep(int index, JsonObject rawStep, ExecState state) {
        state.incrementAndCheckStepLimit();

        JsonObject step = resolveStepTemplates(rawStep, state.vars_);
        String rawAction = JsonUtil.optString(step, "action");
        if ((rawAction == null) || rawAction.isBlank()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", "step[" + index + "]", "action"));
        }
        String action = rawAction.trim().toLowerCase(Locale.ROOT);
        int retries = Math.clamp(JsonUtil.optInt(step, "retries", 0), 0, 10);
        long retryDelayMs = Math.clamp(JsonUtil.optLong(step, "retryDelayMs", 500L), 0L, 60_000L);
        long timeoutMs = JsonUtil.optLong(step, "timeoutMs", 0L);
        boolean continueOnError = JsonUtil.optBoolean(step, "continueOnError", false);
        String label = JsonUtil.optString(step, "label", JsonUtil.optString(step, "name"));

        long stepStartNs = System.nanoTime();
        RuntimeException lastError = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            state.cancel_.checkCancelled();
            try {
                JsonElement result = dispatchAction(action, step, timeoutMs, state);
                long elapsedMs = (System.nanoTime() - stepStartNs) / 1_000_000L;
                JsonObject logEntry = buildStepLog(index, action, label, true, elapsedMs, null, result);
                state.stepLogs_.add(logEntry);
                dispatcher_.emitStep(state.taskId_, state.sessionId_, logEntry);
                return;
            } catch (WebAutoException ex) {
                if (isNonCatchableCode(ex.code())) {
                    throw ex;
                }
                lastError = ex;
            } catch (RuntimeException ex) {
                lastError = ex;
            }
            if (attempt < retries) {
                state.cancel_.awaitMillis(retryDelayMs);
            }
        }

        long elapsedMs = (System.nanoTime() - stepStartNs) / 1_000_000L;
        String errMsg = (lastError != null) ? lastError.getMessage() : WebAutoI18n.get("webauto.error.unknown");
        JsonObject logEntry = buildStepLog(index, action, label, false, elapsedMs, errMsg, null);
        state.stepLogs_.add(logEntry);
        dispatcher_.emitStep(state.taskId_, state.sessionId_, logEntry);

        if (!continueOnError) {
            throw (lastError != null) ? lastError
                    : new WebAutoException("error", WebAutoI18n.get("webauto.error.unknown"));
        }
    }

    private JsonElement dispatchAction(String action, JsonObject step, long timeoutMs, ExecState state) {
        String frame = JsonUtil.optString(step, "frame");
        return switch (action) {
            case "navigate", "open" -> {
                String url = requireString(step, action, "url");
                confirmIfPolicyKeyword(action, url, url, frame, timeoutMs, state);
                yield sessions_.navigate(state.sessionId_, url, timeoutMs, state.cancel_);
            }
            case "back" -> sessions_.back(state.sessionId_, timeoutMs, state.cancel_);
            case "forward" -> sessions_.forward(state.sessionId_, timeoutMs, state.cancel_);
            case "reload" -> sessions_.reload(state.sessionId_, timeoutMs, state.cancel_);
            case "waitfor", "wait" -> {
                Long delayMs = JsonUtil.optLong(step, "ms");
                if (delayMs == null) {
                    delayMs = JsonUtil.optLong(step, "delayMs");
                }
                if ((delayMs != null) && !hasWaitConditionKey(step)) {
                    long safeDelay = Math.clamp(delayMs.longValue(), 0L, 60_000L);
                    state.cancel_.awaitMillis(safeDelay);
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("waitedMs", safeDelay);
                    yield out;
                }
                yield sessions_.waitFor(state.sessionId_, step, frame, timeoutMs, state.cancel_);
            }
            case "click" -> {
                String target = requireString(step, action, "target");
                String button = JsonUtil.optString(step, "button", "left");
                int clickCount = JsonUtil.optInt(step, "clickCount", 1);
                List<String> modifiers = JsonUtil.optStringList(step, "modifiers");
                confirmIfPolicyKeyword(action, target, null, frame, timeoutMs, state);
                yield sessions_.click(
                        state.sessionId_, target, button, clickCount,
                        (modifiers != null) ? modifiers : List.of(), frame, timeoutMs, state.cancel_);
            }
            case "hover" -> {
                String target = requireString(step, action, "target");
                confirmIfPolicyKeyword(action, target, null, frame, timeoutMs, state);
                yield sessions_.hover(state.sessionId_, target, frame, timeoutMs, state.cancel_);
            }
            case "doubleclick", "dblclick" -> {
                String target = requireString(step, action, "target");
                List<String> modifiers = JsonUtil.optStringList(step, "modifiers");
                confirmIfPolicyKeyword(action, target, null, frame, timeoutMs, state);
                yield sessions_.click(
                        state.sessionId_, target, "left", 2,
                        (modifiers != null) ? modifiers : List.of(), frame, timeoutMs, state.cancel_);
            }
            case "rightclick", "contextmenu" -> {
                String target = requireString(step, action, "target");
                List<String> modifiers = JsonUtil.optStringList(step, "modifiers");
                confirmIfPolicyKeyword(action, target, null, frame, timeoutMs, state);
                yield sessions_.click(
                        state.sessionId_, target, "right", 1,
                        (modifiers != null) ? modifiers : List.of(), frame, timeoutMs, state.cancel_);
            }
            case "draganddrop", "drag" -> {
                String source = requireString(step, action, "source");
                String target = requireString(step, action, "target");
                int steps = JsonUtil.optInt(step, "steps", 5);
                confirmIfPolicyKeyword(action, target, source, frame, timeoutMs, state);
                yield sessions_.dragAndDrop(state.sessionId_, source, target, steps, frame, timeoutMs, state.cancel_);
            }
            case "focus" -> {
                String target = requireString(step, action, "target");
                yield sessions_.focus(state.sessionId_, target, frame, timeoutMs, state.cancel_);
            }
            case "clear" -> {
                String target = requireString(step, action, "target");
                yield sessions_.clear(state.sessionId_, target, frame, timeoutMs, state.cancel_);
            }
            case "type", "fill" -> {
                String target = requireString(step, action, "target");
                String text = JsonUtil.optString(step, "text", "");
                boolean clear = JsonUtil.optBoolean(step, "clear", true);
                boolean submit = JsonUtil.optBoolean(step, "submit", false);
                long delayMs = JsonUtil.optLong(step, "delayMs", 0L);
                confirmIfPolicyKeyword(action, target, text, frame, timeoutMs, state);
                yield sessions_.type(state.sessionId_, target, text, clear, submit, delayMs, frame, timeoutMs, state.cancel_);
            }
            case "select" -> {
                String target = requireString(step, action, "target");
                JsonElement valEl = step.has("values") ? step.get("values") : step.get("value");
                if ((valEl == null) || valEl.isJsonNull()
                        || (valEl.isJsonPrimitive() && valEl.getAsString().trim().isEmpty())) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "value"));
                }
                confirmIfPolicyKeyword(action, target, elementAsString(valEl), frame, timeoutMs, state);
                yield sessions_.select(state.sessionId_, target, valEl, frame, timeoutMs, state.cancel_);
            }
            case "check" -> {
                String target = requireString(step, action, "target");
                boolean checked = JsonUtil.optBoolean(step, "checked", true);
                confirmIfPolicyKeyword(action, target, String.valueOf(checked), frame, timeoutMs, state);
                yield sessions_.check(state.sessionId_, target, checked, frame, timeoutMs, state.cancel_);
            }
            case "press" -> {
                String key = requireString(step, action, "key");
                confirmIfPolicyKeyword(action, null, key, frame, timeoutMs, state);
                yield sessions_.press(state.sessionId_, key, frame, timeoutMs, state.cancel_);
            }
            case "scroll" -> {
                String direction = JsonUtil.optString(step, "direction", "down");
                int amount = JsonUtil.optInt(step, "amount", 500);
                String target = JsonUtil.optString(step, "target");
                yield sessions_.scroll(state.sessionId_, direction, amount, target, frame, timeoutMs, state.cancel_);
            }
            case "frames" -> {
                JsonObject res = sessions_.frames(state.sessionId_, frame, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "switchframe", "frame" -> {
                String target = JsonUtil.optString(step, "target", (frame != null) ? frame : "");
                JsonObject res = sessions_.switchFrame(state.sessionId_, target, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "setcookies" -> {
                JsonElement cookiesEl = step.has("cookies") ? step.get("cookies") : step.get("cookie");
                if ((cookiesEl == null) || cookiesEl.isJsonNull()) {
                    throw new WebAutoException("validation",
                            WebAutoI18n.get("webauto.workflow.missingField", action, "cookies"));
                }
                confirmIfPolicyKeyword(action, null, elementAsString(cookiesEl), frame, timeoutMs, state);
                yield sessions_.setCookies(state.sessionId_, cookiesEl, timeoutMs, state.cancel_);
            }
            case "clearcookies" -> {
                sessions_.clearCookies(state.sessionId_, timeoutMs, state.cancel_);
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                yield out;
            }
            case "deletecookie" -> {
                String name = requireString(step, action, "name");
                yield sessions_.deleteCookie(state.sessionId_, name, step, timeoutMs, state.cancel_);
            }
            case "getstorage" -> {
                String type = JsonUtil.optString(step, "type", "local");
                JsonObject res = sessions_.getStorage(state.sessionId_, type, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res.has("entries") ? res.get("entries") : res, state);
                yield res;
            }
            case "setstorage" -> {
                String type = JsonUtil.optString(step, "type", "local");
                JsonObject entries = JsonUtil.optObject(step, "entries");
                if (entries == null) {
                    throw new WebAutoException("validation",
                            WebAutoI18n.get("webauto.workflow.missingField", action, "entries"));
                }
                yield sessions_.setStorage(state.sessionId_, type, entries, timeoutMs, state.cancel_);
            }
            case "clearstorage" -> {
                String type = JsonUtil.optString(step, "type", "local");
                yield sessions_.clearStorage(state.sessionId_, type, timeoutMs, state.cancel_);
            }
            case "exportstate" -> {
                String savePath = JsonUtil.optString(step, "savePath", JsonUtil.optString(step, "path"));
                JsonObject res = sessions_.exportState(state.sessionId_, savePath, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "importstate" -> {
                boolean nav = JsonUtil.optBoolean(step, "navigate", false);
                String path = JsonUtil.optString(step, "path");
                JsonElement stateEl = step.get("state");
                if ((path != null) && !path.isBlank()) {
                    confirmIfPolicyKeyword(action, path, null, frame, timeoutMs, state);
                    yield sessions_.importState(state.sessionId_, path, nav, timeoutMs, state.cancel_);
                }
                if ((stateEl != null) && stateEl.isJsonObject()) {
                    confirmIfPolicyKeyword(action, JsonUtil.optString(stateEl.getAsJsonObject(), "url", ""),
                            null, frame, timeoutMs, state);
                    yield sessions_.importStateObject(
                            state.sessionId_, stateEl.getAsJsonObject(), nav, timeoutMs, state.cancel_);
                }
                if ((stateEl != null) && stateEl.isJsonPrimitive()) {
                    yield sessions_.importState(state.sessionId_, stateEl.getAsString(), nav, timeoutMs, state.cancel_);
                }
                throw new WebAutoException("validation",
                        WebAutoI18n.get("webauto.workflow.missingField", action, "path/state"));
            }
            case "dialog", "handledialog" -> {
                confirmIfPolicyKeyword(action, null, JsonUtil.optString(step, "promptText", ""), frame, timeoutMs, state);
                yield sessions_.setDialogPolicy(state.sessionId_, step);
            }
            case "dialogs" -> {
                JsonObject res = sessions_.dialogs(state.sessionId_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "setheaders" -> sessions_.setHeaders(state.sessionId_, step, timeoutMs, state.cancel_);
            case "waitforresponse" -> {
                JsonObject res = sessions_.waitForResponse(state.sessionId_, step, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "printtopdf", "pdf" -> {
                JsonObject res = sessions_.printToPdf(state.sessionId_, step, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "setdownloaddir" -> {
                String path = requireString(step, action, "path");
                yield sessions_.setDownloadDir(state.sessionId_, path, timeoutMs, state.cancel_);
            }
            case "waitfordownload" -> {
                JsonObject res = sessions_.waitForDownload(state.sessionId_, step, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "tabs" -> {
                JsonObject res = sessions_.tabs(state.sessionId_, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "newtab" -> {
                String url = JsonUtil.optString(step, "url", "about:blank");
                boolean switchToTab = JsonUtil.optBoolean(step, "switch", true);
                confirmIfPolicyKeyword(action, url, url, frame, timeoutMs, state);
                JsonObject res = sessions_.newTab(state.sessionId_, url, switchToTab, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "switchtab" -> {
                JsonObject res = sessions_.switchTab(state.sessionId_, step, timeoutMs, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            case "closetab" -> sessions_.closeTab(
                    state.sessionId_, JsonUtil.optString(step, "tabId"), timeoutMs, state.cancel_);
            case "extract" -> {
                JsonElement schema = step.has("schema") ? step.get("schema")
                        : ((step.has("fields") || step.has("table") || step.has("target")
                                || step.has("attr") || step.has("html")
                                || step.has("checked") || step.has("selected")
                                || step.has("all") || step.has("limit"))
                                        ? step
                                        : step.get("selector"));
                if (schema == null) {
                    throw new WebAutoException("validation",
                            WebAutoI18n.get("webauto.workflow.missingField", action, "schema/fields/selector"));
                }
                JsonElement extracted = sessions_.extract(state.sessionId_, schema, frame, timeoutMs, state.cancel_);
                String saveAs = JsonUtil.optString(step, "saveAs");
                if ((saveAs != null) && !saveAs.isBlank()) {
                    JsonElement safeVal = (extracted != null) ? extracted : JsonNull.INSTANCE;
                    state.vars_.put(saveAs.trim(), safeVal);
                    state.extracted_.add(saveAs.trim(), safeVal);
                }
                yield (extracted != null) ? extracted : JsonNull.INSTANCE;
            }
            case "assert" -> {
                boolean passed = evaluateCondition(step, timeoutMs, state);
                if (!passed) {
                    String detail = JsonUtil.optString(step, "message", JsonUtil.GSON.toJson(step));
                    throw new WebAutoException("assertion",
                            WebAutoI18n.get("webauto.workflow.assertionFailed", detail));
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                yield out;
            }
            case "snapshot" -> {
                int maxEl = JsonUtil.optInt(step, "maxElements", BrowserSessionManager.DEFAULT_SNAPSHOT_ELEMENTS);
                int maxTxt = JsonUtil.optInt(step, "maxTextChars", BrowserSessionManager.DEFAULT_SNAPSHOT_TEXT_CHARS);
                JsonObject snap = sessions_.snapshot(state.sessionId_, maxEl, maxTxt, frame, timeoutMs, state.cancel_);
                saveResultIfRequested(step, snap, state);
                yield snap;
            }
            case "screenshot" -> {
                boolean fullPage = JsonUtil.optBoolean(step, "fullPage", false);
                String target = JsonUtil.optString(step, "target");
                String savePath = JsonUtil.optString(step, "savePath");
                Boolean includeData = JsonUtil.optBoolean(step, "includeDataUrl");
                JsonObject shot = sessions_.screenshot(
                        state.sessionId_, fullPage, target, frame, savePath, includeData, timeoutMs, state.cancel_);
                saveResultIfRequested(step, shot, state);
                yield shot;
            }
            case "eval" -> {
                String script = requireString(step, action, "script");
                confirmIfPolicyKeyword(action, null, script, frame, timeoutMs, state);
                JsonElement res = sessions_.eval(state.sessionId_, script, frame, timeoutMs, state.cancel_);
                saveResultIfRequested(step, (res != null) ? res : JsonNull.INSTANCE, state);
                yield (res != null) ? res : JsonNull.INSTANCE;
            }
            case "uploadfile" -> {
                String target = requireString(step, action, "target");
                String path = requireString(step, action, "path");
                confirmIfPolicyKeyword(action, target, path, frame, timeoutMs, state);
                yield sessions_.uploadFile(state.sessionId_, target, path, frame, timeoutMs, state.cancel_);
            }
            case "confirm" -> {
                String target = JsonUtil.optString(step, "target", "");
                String detail = JsonUtil.optString(step, "message", JsonUtil.optString(step, "detail", ""));
                boolean approved = tasks_.awaitConfirmation(
                        state.taskId_, state.sessionId_, action, target, detail,
                        (timeoutMs > 0L) ? timeoutMs : 120_000L, state.cancel_);
                if (!approved) {
                    throw new WebAutoException("confirm_denied",
                            WebAutoI18n.get("webauto.workflow.confirmDenied", action));
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("approved", true);
                yield out;
            }
            case "setvar", "set" -> {
                JsonObject batch = JsonUtil.optObject(step, "vars");
                if (batch != null) {
                    mergeVars(state.vars_, batch);
                } else {
                    String varName = requireString(step, action, "name");
                    JsonElement val = step.has("value") ? step.get("value") : JsonNull.INSTANCE;
                    state.vars_.put(varName, val);
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                yield out;
            }
            case "appendvar", "push" -> {
                String varName = requireString(step, action, "name");
                JsonElement val = step.has("value") ? step.get("value") : JsonNull.INSTANCE;
                boolean flatten = JsonUtil.optBoolean(step, "flatten", false);
                JsonElement existing = state.vars_.get(varName);
                JsonArray arr;
                if ((existing == null) || existing.isJsonNull()) {
                    arr = new JsonArray();
                } else if (existing.isJsonArray()) {
                    arr = existing.getAsJsonArray().deepCopy();
                } else {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldArray", varName));
                }
                if (flatten && (val != null) && val.isJsonArray()) {
                    JsonArray addArr = val.getAsJsonArray();
                    for (int i = 0; i < addArr.size(); i++) {
                        arr.add(addArr.get(i).deepCopy());
                    }
                } else {
                    arr.add((val != null) ? val.deepCopy() : JsonNull.INSTANCE);
                }
                state.vars_.put(varName, arr);
                saveResultIfRequested(step, arr, state);
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("name", varName);
                out.addProperty("size", arr.size());
                yield out;
            }
            case "readdata", "readfile" -> {
                String path = requireString(step, action, "path");
                String format = JsonUtil.optString(step, "format", "auto");
                boolean headers = JsonUtil.optBoolean(step, "headers", true);
                Path resolved = sessions_.requireSandboxPath(path);
                JsonElement data;
                try {
                    data = WorkflowDataCodec.readData(resolved, format, headers);
                } catch (IOException ex) {
                    throw new WebAutoException("io", ex.getMessage(), ex);
                }
                saveResultIfRequested(step, data, state);
                yield data;
            }
            case "writedata", "writefile", "savefile" -> {
                String path = requireString(step, action, "path");
                String format = JsonUtil.optString(step, "format", "auto");
                boolean append = JsonUtil.optBoolean(step, "append", false);
                boolean bom = JsonUtil.optBoolean(step, "bom", false);
                JsonElement data;
                if (step.has("value")) {
                    data = step.get("value");
                } else if (step.has("var")) {
                    data = lookupVar(requireString(step, action, "var"), state.vars_);
                } else {
                    data = state.extracted_;
                }
                Path resolved = sessions_.requireSandboxWritePath(path, false);
                long bytes;
                try {
                    bytes = WorkflowDataCodec.writeData(resolved, data, format, append, bom);
                } catch (IOException ex) {
                    throw new WebAutoException("io", ex.getMessage(), ex);
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("path", resolved.toString());
                out.addProperty("format", WorkflowDataCodec.resolveFormat(resolved, format));
                out.addProperty("bytes", bytes);
                yield out;
            }
            case "log" -> {
                String msg = step.has("message")
                        ? elementAsString(step.get("message"))
                        : (step.has("value") ? elementAsString(step.get("value")) : "");
                dispatcher_.emitLog(state.taskId_, state.sessionId_, msg);
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("message", msg);
                yield out;
            }
            case "if" -> {
                JsonObject cond = JsonUtil.optObject(step, "condition");
                if (cond == null) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "condition"));
                }
                boolean branch = evaluateCondition(cond, timeoutMs, state);
                JsonArray branchSteps = branch ? JsonUtil.optArray(step, "then") : JsonUtil.optArray(step, "else");
                if ((branchSteps != null) && !branchSteps.isEmpty()) {
                    executeStepList(branchSteps, state);
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("branch", branch ? "then" : "else");
                yield out;
            }
            case "foreach" -> {
                JsonArray items = resolveForEachItems(step, state.vars_);
                JsonArray body = JsonUtil.optArray(step, "steps");
                if (body == null) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "steps"));
                }
                String itemVar = JsonUtil.optString(step, "as", "item");
                String indexVar = JsonUtil.optString(step, "indexAs", "index");
                boolean hadItem = state.vars_.containsKey(itemVar);
                JsonElement prevItem = state.vars_.get(itemVar);
                boolean hadIndex = state.vars_.containsKey(indexVar);
                JsonElement prevIndex = state.vars_.get(indexVar);
                try {
                    for (int idx = 0; idx < items.size(); idx++) {
                        state.cancel_.checkCancelled();
                        state.vars_.put(itemVar, items.get(idx));
                        state.vars_.put(indexVar, new JsonPrimitive(idx));
                        executeStepList(body, state);
                    }
                } finally {
                    restoreVar(state.vars_, itemVar, hadItem, prevItem);
                    if (!indexVar.equals(itemVar)) {
                        restoreVar(state.vars_, indexVar, hadIndex, prevIndex);
                    }
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("iterations", items.size());
                yield out;
            }
            case "while" -> {
                JsonObject rawCond = JsonUtil.optObject(step, "condition");
                if (rawCond == null) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "condition"));
                }
                JsonArray body = JsonUtil.optArray(step, "steps");
                if (body == null) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "steps"));
                }
                int maxIter = Math.clamp(
                        JsonUtil.optInt(step, "maxIterations", DEFAULT_WHILE_MAX_ITERATIONS),
                        1, MAX_WHILE_ITERATIONS);
                String indexVar = JsonUtil.optString(step, "indexAs", "whileIndex");
                boolean hadIndex = state.vars_.containsKey(indexVar);
                JsonElement prevIndex = state.vars_.get(indexVar);
                int iterations = 0;
                try {
                    for (int idx = 0; idx < maxIter; idx++) {
                        state.cancel_.checkCancelled();
                        JsonElement resolvedEl = resolveTemplates(rawCond, state.vars_);
                        if (!resolvedEl.isJsonObject()) {
                            break;
                        }
                        if (!evaluateCondition(resolvedEl.getAsJsonObject(), timeoutMs, state)) {
                            break;
                        }
                        state.vars_.put(indexVar, new JsonPrimitive(idx));
                        executeStepList(body, state);
                        iterations++;
                    }
                } finally {
                    restoreVar(state.vars_, indexVar, hadIndex, prevIndex);
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("iterations", iterations);
                yield out;
            }
            case "try" -> {
                JsonArray trySteps = JsonUtil.optArray(step, "try");
                if (trySteps == null) {
                    trySteps = JsonUtil.optArray(step, "steps");
                }
                if (trySteps == null) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, "try"));
                }
                JsonArray catchSteps = JsonUtil.optArray(step, "catch");
                JsonArray finallySteps = JsonUtil.optArray(step, "finally");
                String errorVar = JsonUtil.optString(step, "errorVar", "lastError");
                boolean caught = false;
                String errorMsg = null;
                try {
                    executeStepList(trySteps, state);
                } catch (WebAutoException ex) {
                    if (isNonCatchableCode(ex.code())) {
                        throw ex;
                    }
                    caught = true;
                    errorMsg = (ex.getMessage() != null) ? ex.getMessage() : ex.code();
                    if (catchSteps != null) {
                        state.vars_.put(errorVar, new JsonPrimitive(errorMsg));
                        executeStepList(catchSteps, state);
                    } else {
                        throw ex;
                    }
                } catch (RuntimeException ex) {
                    caught = true;
                    errorMsg = (ex.getMessage() != null) ? ex.getMessage() : ex.getClass().getSimpleName();
                    if (catchSteps != null) {
                        state.vars_.put(errorVar, new JsonPrimitive(errorMsg));
                        executeStepList(catchSteps, state);
                    } else {
                        throw ex;
                    }
                } finally {
                    if ((finallySteps != null) && !finallySteps.isEmpty() && !state.cancel_.isCancelled()) {
                        executeStepList(finallySteps, state);
                    }
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("caught", caught);
                if (errorMsg != null) {
                    out.addProperty("error", errorMsg);
                }
                yield out;
            }
            case "call", "subworkflow" -> {
                if (state.depth_ >= MAX_WORKFLOW_DEPTH) {
                    throw new WebAutoException("limit", WebAutoI18n.get("webauto.workflow.maxDepth", MAX_WORKFLOW_DEPTH));
                }
                String path = requireString(step, action, "path");
                Path resolved = sessions_.requireSandboxPath(path);
                JsonObject subWf;
                try {
                    String json = WorkflowDataCodec.readUtf8Bounded(resolved, WorkflowDataCodec.MAX_READ_BYTES,
                            WebAutoI18n.get("webauto.ctx.workflowFile"));
                    subWf = JsonUtil.parseObject(json, WebAutoI18n.get("webauto.ctx.workflow"));
                } catch (IOException ex) {
                    throw new WebAutoException("io", ex.getMessage(), ex);
                }
                JsonArray subSteps = JsonUtil.optArray(subWf, "steps");
                if ((subSteps == null) || subSteps.isEmpty()) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.empty"));
                }
                mergeVars(state.vars_, JsonUtil.optObject(subWf, "vars"));
                mergeVars(state.vars_, JsonUtil.optObject(step, "vars"));
                JsonObject beforeExtracted = state.extracted_.deepCopy();
                int beforeCount = state.stepsExecuted_;
                state.depth_++;
                try {
                    executeStepList(subSteps, state);
                } finally {
                    state.depth_--;
                }
                JsonObject deltaExtracted = new JsonObject();
                for (Map.Entry<String, JsonElement> e : state.extracted_.entrySet()) {
                    JsonElement prev = beforeExtracted.get(e.getKey());
                    if ((prev == null) || !prev.equals(e.getValue())) {
                        deltaExtracted.add(e.getKey(), e.getValue());
                    }
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("workflowName", JsonUtil.optString(subWf, "name", resolved.getFileName().toString()));
                out.addProperty("stepsExecuted", state.stepsExecuted_ - beforeCount);
                saveResultIfRequested(step, (deltaExtracted.size() > 0) ? deltaExtracted : out, state);
                yield out;
            }
            case "llmdecide" -> {
                String goal = requireString(step, action, "goal");
                if (agentRunner_ == null) {
                    throw new WebAutoException("llm", "Agent runner is unavailable");
                }
                JsonObject agentOpts = new JsonObject();
                for (String optKey : LLMDECIDE_OPT_KEYS) {
                    if (step.has(optKey)) {
                        agentOpts.add(optKey, step.get(optKey));
                    }
                }
                if (!agentOpts.has("maxSteps")) {
                    agentOpts.addProperty("maxSteps", 5);
                }
                JsonObject res = agentRunner_.runAsObject(state.taskId_, state.sessionId_, goal, agentOpts, state.cancel_);
                saveResultIfRequested(step, res, state);
                yield res;
            }
            default -> throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.unknownAction", action));
        };
    }

    private void confirmIfPolicyKeyword(
            String action, String target, String detail, String frame, long timeoutMs, ExecState state) {
        if (!policy_.hasConfirmKeywords()) {
            return;
        }
        String matched = policy_.matchesConfirmKeyword(target, detail);
        if ((matched == null)
                && (target != null) && !target.isBlank()
                && !"navigate".equals(action) && !"open".equals(action)
                && !"newtab".equals(action) && !"importstate".equals(action)) {
            JsonObject inspected = sessions_.inspectTarget(state.sessionId_, target, frame, timeoutMs, state.cancel_);
            String label = JsonUtil.optString(inspected, "label", null);
            String domText = JsonUtil.optString(inspected, "text", null);
            String href = JsonUtil.optString(inspected, "href", null);
            matched = policy_.matchesConfirmKeyword(label, domText, href);
        }
        if (matched == null) {
            return;
        }
        String info = WebAutoI18n.get("webauto.confirm.keywordMatched") + ": " + matched;
        String desc = (target != null && !target.isBlank()) ? target : ((detail != null) ? detail : "");
        boolean approved = tasks_.awaitConfirmation(
                state.taskId_, state.sessionId_, action, desc, info,
                (timeoutMs > 0L) ? timeoutMs : 120_000L, state.cancel_);
        if (!approved) {
            throw new WebAutoException("confirm_denied",
                    WebAutoI18n.get("webauto.workflow.confirmDenied", action));
        }
    }

    private boolean evaluateCondition(JsonObject cond, long timeoutMs, ExecState state) {
        boolean negate = JsonUtil.optBoolean(cond, "not", false);
        boolean raw = evaluateConditionCore(cond, timeoutMs, state);
        return negate ? !raw : raw;
    }

    private boolean evaluateConditionCore(JsonObject cond, long timeoutMs, ExecState state) {
        if (cond.has("var") || cond.has("actual")) {
            JsonElement val = cond.has("var")
                    ? lookupVar(JsonUtil.optString(cond, "var", ""), state.vars_)
                    : cond.get("actual");
            boolean hasOp = false;
            if (cond.has("equals")) {
                hasOp = true;
                if (!jsonEquals(val, cond.get("equals"))) {
                    return false;
                }
            }
            if (cond.has("notEquals")) {
                hasOp = true;
                if (jsonEquals(val, cond.get("notEquals"))) {
                    return false;
                }
            }
            if (cond.has("contains")) {
                hasOp = true;
                if (!elementAsString(val).contains(JsonUtil.optString(cond, "contains", ""))) {
                    return false;
                }
            }
            if (cond.has("notContains")) {
                hasOp = true;
                if (elementAsString(val).contains(JsonUtil.optString(cond, "notContains", ""))) {
                    return false;
                }
            }
            if (cond.has("regex")) {
                hasOp = true;
                String pat = JsonUtil.optString(cond, "regex", "");
                try {
                    if (!Pattern.compile(pat).matcher(elementAsString(val)).find()) {
                        return false;
                    }
                } catch (PatternSyntaxException ex) {
                    throw new WebAutoException("validation", ex.getMessage(), ex);
                }
            }
            if (cond.has("notEmpty")) {
                hasOp = true;
                boolean wantNotEmpty = JsonUtil.optBoolean(cond, "notEmpty", true);
                if (wantNotEmpty == isNullOrBlankElement(val)) {
                    return false;
                }
            }
            if (cond.has("gt")) {
                hasOp = true;
                Integer cmp = compareNumeric(val, cond.get("gt"));
                if ((cmp == null) || (cmp.intValue() <= 0)) {
                    return false;
                }
            }
            if (cond.has("gte")) {
                hasOp = true;
                Integer cmp = compareNumeric(val, cond.get("gte"));
                if ((cmp == null) || (cmp.intValue() < 0)) {
                    return false;
                }
            }
            if (cond.has("lt")) {
                hasOp = true;
                Integer cmp = compareNumeric(val, cond.get("lt"));
                if ((cmp == null) || (cmp.intValue() >= 0)) {
                    return false;
                }
            }
            if (cond.has("lte")) {
                hasOp = true;
                Integer cmp = compareNumeric(val, cond.get("lte"));
                if ((cmp == null) || (cmp.intValue() > 0)) {
                    return false;
                }
            }
            if (cond.has("length")) {
                hasOp = true;
                int expected = JsonUtil.optInt(cond, "length", -1);
                if (elementLength(val) != expected) {
                    return false;
                }
            }
            if (cond.has("minLength")) {
                hasOp = true;
                int minLen = JsonUtil.optInt(cond, "minLength", 0);
                if (elementLength(val) < minLen) {
                    return false;
                }
            }
            if (cond.has("maxLength")) {
                hasOp = true;
                int maxLen = JsonUtil.optInt(cond, "maxLength", Integer.MAX_VALUE);
                if (elementLength(val) > maxLen) {
                    return false;
                }
            }
            if (cond.has("in")) {
                hasOp = true;
                JsonElement inEl = cond.get("in");
                if ((inEl == null) || inEl.isJsonNull()) {
                    return false;
                }
                if (inEl.isJsonArray()) {
                    boolean found = false;
                    JsonArray arr = inEl.getAsJsonArray();
                    for (int i = 0; i < arr.size(); i++) {
                        if (jsonEquals(val, arr.get(i))) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        return false;
                    }
                } else if (!elementAsString(inEl).contains(elementAsString(val))) {
                    return false;
                }
            }
            return hasOp ? true : isTruthy(val);
        }
        if (cond.has("notEmpty")) {
            JsonElement v = cond.get("notEmpty");
            if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
                return !isNullOrBlankElement(lookupVar(v.getAsString(), state.vars_));
            }
            if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() && !v.getAsBoolean()) {
                return false;
            }
            return !isNullOrBlankElement(v);
        }
        return sessions_.matchesCondition(state.sessionId_, cond, JsonUtil.optString(cond, "frame"), timeoutMs, state.cancel_);
    }

    private void saveResultIfRequested(JsonObject step, JsonElement value, ExecState state) {
        String saveAs = JsonUtil.optString(step, "saveAs");
        if ((saveAs != null) && !saveAs.isBlank()) {
            String key = saveAs.trim();
            state.vars_.put(key, value);
            state.extracted_.add(key, value);
        }
    }

    private static boolean hasWaitConditionKey(JsonObject step) {
        return step.has("target") || step.has("selector") || step.has("text") || step.has("textGone")
                || step.has("urlContains") || step.has("urlRegex") || step.has("ready")
                || step.has("exists") || step.has("visible") || step.has("enabled")
                || step.has("checked") || step.has("state") || step.has("value") || step.has("valueContains")
                || step.has("count") || step.has("minCount") || step.has("maxCount")
                || step.has("js") || step.has("expression") || step.has("networkIdle") || step.has("condition");
    }

    private static boolean isNonCatchableCode(String code) {
        return "cancelled".equals(code) || "confirm_denied".equals(code)
                || "policy".equals(code) || "limit".equals(code);
    }

    private static void restoreVar(
            Map<String, JsonElement> vars, String name, boolean hadPrev, JsonElement prevVal) {
        if (hadPrev) {
            vars.put(name, prevVal);
        } else {
            vars.remove(name);
        }
    }

    private static Integer compareNumeric(JsonElement actual, JsonElement expected) {
        BigDecimal a = toBigDecimal(actual);
        BigDecimal b = toBigDecimal(expected);
        if ((a == null) || (b == null)) {
            return null;
        }
        return Integer.valueOf(a.compareTo(b));
    }

    private static BigDecimal toBigDecimal(JsonElement el) {
        if ((el == null) || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return null;
        }
        if (p.isNumber()) {
            return p.getAsBigDecimal();
        }
        String s = p.getAsString().trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int elementLength(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return 0;
        }
        if (el.isJsonArray()) {
            return el.getAsJsonArray().size();
        }
        if (el.isJsonObject()) {
            return el.getAsJsonObject().size();
        }
        return elementAsString(el).length();
    }

    private static JsonArray resolveForEachItems(JsonObject step, Map<String, JsonElement> vars) {
        JsonElement itemsEl = step.get("items");
        if ((itemsEl == null) || itemsEl.isJsonNull()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", "forEach", "items"));
        }
        if (itemsEl.isJsonArray()) {
            return itemsEl.getAsJsonArray();
        }
        if (itemsEl.isJsonPrimitive() && itemsEl.getAsJsonPrimitive().isString()) {
            String s = itemsEl.getAsString().trim();
            JsonElement varVal = lookupVar(s, vars);
            if ((varVal != null) && varVal.isJsonArray()) {
                return varVal.getAsJsonArray();
            }
            JsonElement parsed = JsonUtil.parseElementQuietly(s);
            if (parsed.isJsonArray()) {
                return parsed.getAsJsonArray();
            }
        }
        throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldArray", "items"));
    }

    private static JsonObject resolveStepTemplates(JsonObject rawStep, Map<String, JsonElement> vars) {
        JsonElement actionEl = resolveTemplates(rawStep.get("action"), vars);
        String action = ((actionEl != null) && actionEl.isJsonPrimitive())
                ? actionEl.getAsString().trim().toLowerCase(Locale.ROOT)
                : "";
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : rawStep.entrySet()) {
            String key = entry.getKey();
            JsonElement val = entry.getValue();
            if ("action".equals(key)) {
                out.add(key, (actionEl != null) ? actionEl : JsonNull.INSTANCE);
            } else if (isDeferredStepBlock(action, key)) {
                out.add(key, (val != null) ? val : JsonNull.INSTANCE);
            } else {
                out.add(key, resolveTemplates(val, vars));
            }
        }
        return out;
    }

    private static boolean isDeferredStepBlock(String action, String key) {
        if ("foreach".equals(action)) {
            return "steps".equals(key);
        }
        if ("if".equals(action)) {
            return "then".equals(key) || "else".equals(key);
        }
        if ("while".equals(action)) {
            return "condition".equals(key) || "steps".equals(key);
        }
        if ("try".equals(action)) {
            return "try".equals(key) || "steps".equals(key) || "catch".equals(key) || "finally".equals(key);
        }
        return false;
    }

    private static JsonElement resolveTemplates(JsonElement element, Map<String, JsonElement> vars) {
        if ((element == null) || element.isJsonNull()) {
            return JsonNull.INSTANCE;
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive prim = element.getAsJsonPrimitive();
            if (!prim.isString()) {
                return prim;
            }
            String raw = prim.getAsString();
            if (!raw.contains("{{")) {
                return prim;
            }
            Matcher m = TEMPLATE_TOKEN.matcher(raw);
            if (m.matches()) {
                JsonElement direct = lookupVar(m.group(1), vars);
                return (direct != null) ? direct.deepCopy() : new JsonPrimitive("");
            }
            m.reset();
            if (!m.find()) {
                return prim;
            }
            StringBuilder sb = new StringBuilder();
            int lastEnd = 0;
            do {
                sb.append(raw, lastEnd, m.start());
                JsonElement val = lookupVar(m.group(1), vars);
                sb.append(elementAsString(val));
                lastEnd = m.end();
            } while (m.find());
            sb.append(raw, lastEnd, raw.length());
            return new JsonPrimitive(sb.toString());
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            JsonArray out = new JsonArray();
            for (int i = 0; i < arr.size(); i++) {
                out.add(resolveTemplates(arr.get(i), vars));
            }
            return out;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                out.add(entry.getKey(), resolveTemplates(entry.getValue(), vars));
            }
            return out;
        }
        return element;
    }

    private static JsonElement lookupVar(String path, Map<String, JsonElement> vars) {
        if ((path == null) || path.isEmpty() || (vars == null)) {
            return null;
        }
        if (vars.containsKey(path)) {
            return vars.get(path);
        }
        String[] parts = path.split("\\.");
        JsonElement current = vars.get(parts[0]);
        for (int i = 1; (i < parts.length) && (current != null); i++) {
            if (current.isJsonObject()) {
                current = current.getAsJsonObject().get(parts[i]);
            } else if (current.isJsonArray()) {
                try {
                    int idx = Integer.parseInt(parts[i]);
                    JsonArray arr = current.getAsJsonArray();
                    current = ((idx >= 0) && (idx < arr.size())) ? arr.get(idx) : null;
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                return null;
            }
        }
        return current;
    }

    private static void mergeVars(Map<String, JsonElement> target, JsonObject source) {
        if (source == null) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
            target.put(entry.getKey(), (entry.getValue() != null) ? entry.getValue().deepCopy() : JsonNull.INSTANCE);
        }
    }

    private static JsonObject varsToJson(Map<String, JsonElement> vars) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : vars.entrySet()) {
            out.add(entry.getKey(), (entry.getValue() != null) ? entry.getValue() : JsonNull.INSTANCE);
        }
        return out;
    }

    private static String elementAsString(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return "";
        }
        if (el.isJsonPrimitive()) {
            return el.getAsString();
        }
        return JsonUtil.GSON.toJson(el);
    }

    private static boolean jsonEquals(JsonElement a, JsonElement b) {
        if (a == null) {
            a = JsonNull.INSTANCE;
        }
        if (b == null) {
            b = JsonNull.INSTANCE;
        }
        if (a.equals(b)) {
            return true;
        }
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) {
            return elementAsString(a).equals(elementAsString(b));
        }
        return false;
    }

    private static boolean isNullOrBlankElement(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return true;
        }
        if (el.isJsonPrimitive()) {
            return el.getAsString().trim().isEmpty();
        }
        if (el.isJsonArray()) {
            return el.getAsJsonArray().isEmpty();
        }
        if (el.isJsonObject()) {
            return el.getAsJsonObject().size() == 0;
        }
        return false;
    }

    private static boolean isTruthy(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return false;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsDouble() != 0.0;
            }
            String s = p.getAsString().trim();
            return !s.isEmpty() && !"false".equalsIgnoreCase(s) && !"0".equals(s);
        }
        return !isNullOrBlankElement(el);
    }

    private static String requireString(JsonObject step, String action, String field) {
        String val = JsonUtil.optString(step, field);
        if ((val == null) || val.trim().isEmpty()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.workflow.missingField", action, field));
        }
        return val;
    }

    private static JsonObject buildStepLog(
            int index, String action, String label, boolean ok, long elapsedMs, String error, JsonElement result) {
        JsonObject log = new JsonObject();
        log.addProperty("index", index);
        log.addProperty("action", action);
        if ((label != null) && !label.isBlank()) {
            log.addProperty("label", label);
        }
        log.addProperty("ok", ok);
        log.addProperty("elapsedMs", elapsedMs);
        if (error != null) {
            log.addProperty("error", error);
        }
        if ((result != null) && isJsonWithinLimit(result, 2048)) {
            log.add("result", result);
        }
        return log;
    }

    private static boolean isJsonWithinLimit(JsonElement el, int maxChars) {
        BoundedLengthWriter writer = new BoundedLengthWriter(maxChars);
        try {
            JsonUtil.GSON_COMPACT.toJson(el, writer);
            return !writer.exceeded();
        } catch (BoundedLengthException ex) {
            return false;
        }
    }

    private static final class BoundedLengthException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class BoundedLengthWriter extends Writer {

        private final int maxChars_;
        private int count_;
        private boolean exceeded_;

        BoundedLengthWriter(int maxChars) {
            maxChars_ = maxChars;
        }

        boolean exceeded() {
            return exceeded_;
        }

        private void advance(int delta) {
            count_ += delta;
            if (count_ > maxChars_) {
                exceeded_ = true;
                throw new BoundedLengthException();
            }
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            advance(len);
        }

        @Override
        public void write(String str, int off, int len) {
            advance(len);
        }

        @Override
        public void write(int c) {
            advance(1);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static final class ExecState {
        final String taskId_;
        final String sessionId_;
        final Map<String, JsonElement> vars_;
        final int maxSteps_;
        final CancellationToken cancel_;
        final JsonObject extracted_ = new JsonObject();
        final JsonArray stepLogs_ = new JsonArray();
        int stepsExecuted_;
        int depth_;

        ExecState(
                String taskId,
                String sessionId,
                Map<String, JsonElement> vars,
                int maxSteps,
                CancellationToken cancel) {
            taskId_ = taskId;
            sessionId_ = sessionId;
            vars_ = vars;
            maxSteps_ = maxSteps;
            cancel_ = cancel;
        }

        void incrementAndCheckStepLimit() {
            if (++stepsExecuted_ > maxSteps_) {
                throw new WebAutoException("limit", WebAutoI18n.get("webauto.workflow.tooManySteps", maxSteps_));
            }
        }
    }
}
