package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic structured workflow validator and executor with variable templating
 * ({@code {{var}}}), retries, conditionals ({@code if}), loops ({@code forEach}),
 * assertions, human confirmations ({@code confirm}), and hybrid {@code llmDecide} steps.
 */
final class WorkflowEngine {

    private static final Pattern TEMPLATE_TOKEN = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}");
    private static final Set<String> VALID_ACTIONS = Set.of(
            "navigate", "open", "back", "forward", "reload",
            "waitfor", "wait", "click", "type", "fill", "select", "check",
            "press", "scroll", "extract", "assert", "snapshot", "screenshot",
            "eval", "uploadfile", "confirm", "setvar", "set", "if", "foreach", "llmdecide");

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
                if ("cancelled".equals(ex.code()) || "confirm_denied".equals(ex.code()) || "policy".equals(ex.code())) {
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
        return switch (action) {
            case "navigate", "open" -> {
                String url = requireString(step, action, "url");
                confirmIfPolicyKeyword(action, url, url, timeoutMs, state);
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
                if ((delayMs != null) && !step.has("target") && !step.has("text")
                        && !step.has("urlContains") && !step.has("urlRegex") && !step.has("ready")) {
                    long safeDelay = Math.clamp(delayMs.longValue(), 0L, 60_000L);
                    state.cancel_.awaitMillis(safeDelay);
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("waitedMs", safeDelay);
                    yield out;
                }
                yield sessions_.waitFor(state.sessionId_, step, timeoutMs, state.cancel_);
            }
            case "click" -> {
                String target = requireString(step, action, "target");
                confirmIfPolicyKeyword(action, target, null, timeoutMs, state);
                yield sessions_.click(state.sessionId_, target, timeoutMs, state.cancel_);
            }
            case "type", "fill" -> {
                String target = requireString(step, action, "target");
                String text = JsonUtil.optString(step, "text", "");
                boolean clear = JsonUtil.optBoolean(step, "clear", true);
                boolean submit = JsonUtil.optBoolean(step, "submit", false);
                confirmIfPolicyKeyword(action, target, text, timeoutMs, state);
                yield sessions_.type(state.sessionId_, target, text, clear, submit, timeoutMs, state.cancel_);
            }
            case "select" -> {
                String target = requireString(step, action, "target");
                String value = requireString(step, action, "value");
                confirmIfPolicyKeyword(action, target, value, timeoutMs, state);
                yield sessions_.select(state.sessionId_, target, value, timeoutMs, state.cancel_);
            }
            case "check" -> {
                String target = requireString(step, action, "target");
                boolean checked = JsonUtil.optBoolean(step, "checked", true);
                confirmIfPolicyKeyword(action, target, String.valueOf(checked), timeoutMs, state);
                yield sessions_.check(state.sessionId_, target, checked, timeoutMs, state.cancel_);
            }
            case "press" -> {
                String key = requireString(step, action, "key");
                confirmIfPolicyKeyword(action, null, key, timeoutMs, state);
                yield sessions_.press(state.sessionId_, key, timeoutMs, state.cancel_);
            }
            case "scroll" -> {
                String direction = JsonUtil.optString(step, "direction", "down");
                int amount = JsonUtil.optInt(step, "amount", 500);
                String target = JsonUtil.optString(step, "target");
                yield sessions_.scroll(state.sessionId_, direction, amount, target, timeoutMs, state.cancel_);
            }
            case "extract" -> {
                JsonElement schema = step.has("schema") ? step.get("schema")
                        : ((step.has("fields") || step.has("table") || step.has("target")
                                || step.has("attr") || step.has("html")
                                || step.has("all") || step.has("limit"))
                                        ? step
                                        : step.get("selector"));
                if (schema == null) {
                    throw new WebAutoException("validation",
                            WebAutoI18n.get("webauto.workflow.missingField", action, "schema/fields/selector"));
                }
                JsonElement extracted = sessions_.extract(state.sessionId_, schema, timeoutMs, state.cancel_);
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
                JsonObject snap = sessions_.snapshot(state.sessionId_, maxEl, maxTxt, timeoutMs, state.cancel_);
                saveResultIfRequested(step, snap, state);
                yield snap;
            }
            case "screenshot" -> {
                boolean fullPage = JsonUtil.optBoolean(step, "fullPage", false);
                String savePath = JsonUtil.optString(step, "savePath");
                Boolean includeData = JsonUtil.optBoolean(step, "includeDataUrl");
                JsonObject shot = sessions_.screenshot(
                        state.sessionId_, fullPage, savePath, includeData, timeoutMs, state.cancel_);
                saveResultIfRequested(step, shot, state);
                yield shot;
            }
            case "eval" -> {
                String script = requireString(step, action, "script");
                confirmIfPolicyKeyword(action, null, script, timeoutMs, state);
                JsonElement res = sessions_.eval(state.sessionId_, script, timeoutMs, state.cancel_);
                saveResultIfRequested(step, (res != null) ? res : JsonNull.INSTANCE, state);
                yield (res != null) ? res : JsonNull.INSTANCE;
            }
            case "uploadfile" -> {
                String target = requireString(step, action, "target");
                String path = requireString(step, action, "path");
                confirmIfPolicyKeyword(action, target, path, timeoutMs, state);
                yield sessions_.uploadFile(state.sessionId_, target, path, timeoutMs, state.cancel_);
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
                    if (hadItem) {
                        state.vars_.put(itemVar, prevItem);
                    } else {
                        state.vars_.remove(itemVar);
                    }
                    if (!indexVar.equals(itemVar)) {
                        if (hadIndex) {
                            state.vars_.put(indexVar, prevIndex);
                        } else {
                            state.vars_.remove(indexVar);
                        }
                    }
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("iterations", items.size());
                yield out;
            }
            case "llmdecide" -> {
                String goal = requireString(step, action, "goal");
                if (agentRunner_ == null) {
                    throw new WebAutoException("llm", "Agent runner is unavailable");
                }
                JsonObject agentOpts = new JsonObject();
                for (String optKey : new String[] {
                        "profile", "maxSteps", "includeScreenshot", "confirmActions",
                        "temperature", "maxTokens", "timeoutMs", "systemPrompt", "startUrl" }) {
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
            String action, String target, String detail, long timeoutMs, ExecState state) {
        String label = null;
        String domText = null;
        String href = null;
        if ((target != null) && !target.isBlank()) {
            JsonObject inspected = sessions_.inspectTarget(state.sessionId_, target, timeoutMs, state.cancel_);
            label = JsonUtil.optString(inspected, "label", null);
            domText = JsonUtil.optString(inspected, "text", null);
            href = JsonUtil.optString(inspected, "href", null);
        }
        String matched = policy_.matchesConfirmKeyword(target, detail, label, domText, href);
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
        if (cond.has("var")) {
            String varName = JsonUtil.optString(cond, "var", "");
            JsonElement val = lookupVar(varName, state.vars_);
            if (cond.has("equals")) {
                return jsonEquals(val, cond.get("equals"));
            }
            if (cond.has("contains")) {
                String needle = JsonUtil.optString(cond, "contains", "");
                return elementAsString(val).contains(needle);
            }
            if (cond.has("notEmpty")) {
                boolean wantNotEmpty = JsonUtil.optBoolean(cond, "notEmpty", true);
                return wantNotEmpty ? !isNullOrBlankElement(val) : isNullOrBlankElement(val);
            }
            return isTruthy(val);
        }
        if (cond.has("equals") && cond.has("actual")) {
            return jsonEquals(cond.get("actual"), cond.get("equals"));
        }
        if (cond.has("contains") && cond.has("actual")) {
            return elementAsString(cond.get("actual")).contains(JsonUtil.optString(cond, "contains", ""));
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
        return sessions_.matchesCondition(state.sessionId_, cond, timeoutMs, state.cancel_);
    }

    private void saveResultIfRequested(JsonObject step, JsonElement value, ExecState state) {
        String saveAs = JsonUtil.optString(step, "saveAs");
        if ((saveAs != null) && !saveAs.isBlank()) {
            String key = saveAs.trim();
            state.vars_.put(key, value);
            state.extracted_.add(key, value);
        }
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
            if (isDeferredStepBlock(action, key)) {
                out.add(key, (val != null) ? val.deepCopy() : JsonNull.INSTANCE);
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
            Matcher fullMatcher = TEMPLATE_TOKEN.matcher(raw);
            if (fullMatcher.matches()) {
                JsonElement direct = lookupVar(fullMatcher.group(1), vars);
                return (direct != null) ? direct.deepCopy() : new JsonPrimitive("");
            }
            Matcher m = TEMPLATE_TOKEN.matcher(raw);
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
        if (result != null) {
            String compact = JsonUtil.GSON_COMPACT.toJson(result);
            if (compact.length() <= 2048) {
                log.add("result", result);
            }
        }
        return log;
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
