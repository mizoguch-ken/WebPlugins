package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Multi-provider HTTP LLM client supporting OpenAI-compatible endpoints (OpenAI, Ollama,
 * llama.cpp, vLLM, Azure) and native Anthropic Messages API for {@link LlmAgentRunner},
 * with secret redaction, native tool calling, and JSON-action fallback for local models.
 */
final class LlmAgentClient implements AutoCloseable {

    static final String DEFAULT_PROFILE = "default";
    static final int MAX_PROFILES = 32;
    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final Pattern PROFILE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "connection", "content-length", "expect", "host", "keep-alive", "upgrade");

    enum Provider {
        OPENAI("openai"),
        ANTHROPIC("anthropic");

        private final String id_;

        Provider(String id) {
            id_ = id;
        }

        String id() {
            return id_;
        }

        static Provider parse(String raw) {
            if ((raw == null) || raw.trim().isEmpty()) {
                return OPENAI;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "openai" -> OPENAI;
                case "anthropic" -> ANTHROPIC;
                default -> throw new WebAutoException("llm",
                        WebAutoI18n.get("webauto.agent.unsupportedProvider", raw));
            };
        }
    }

    record AgentProfile(
            Provider provider,
            URI endpointUri,
            String baseUrl,
            String apiKey,
            String authHeader,
            String authPrefix,
            String model,
            int timeoutSeconds,
            double temperature,
            int maxTokens,
            Map<String, String> headers) {

        JsonObject toPublicJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("provider", provider.id());
            obj.addProperty("baseUrl", stripQueryAndFragment(baseUrl));
            obj.addProperty("endpoint", stripQueryAndFragment(endpointUri.toString()));
            obj.addProperty("keySet", (apiKey != null) && !apiKey.isEmpty());
            obj.addProperty("authHeader", authHeader);
            obj.addProperty("authPrefix", authPrefix);
            obj.addProperty("model", model);
            obj.addProperty("timeout", timeoutSeconds);
            obj.addProperty("temperature", temperature);
            obj.addProperty("maxTokens", maxTokens);
            JsonArray headerKeys = new JsonArray();
            for (String key : headers.keySet()) {
                headerKeys.add(key);
            }
            obj.add("headerNames", headerKeys);
            return obj;
        }
    }

    record ToolCall(String id, String name, JsonObject arguments) {
    }

    record AgentModelResponse(String text, List<ToolCall> toolCalls, String stopReason) {
    }

    sealed interface TurnMessage permits UserTurn, AssistantTurn, ToolResultTurn {
    }

    record UserTurn(String text, byte[] imagePng) implements TurnMessage {
    }

    record AssistantTurn(String text, List<ToolCall> toolCalls) implements TurnMessage {
    }

    record ToolResultTurn(String toolCallId, String toolName, String contentJson) implements TurnMessage {
    }

    private final WebAutoPolicy policy_;
    private final Object lock_ = new Object();
    private final Map<String, AgentProfile> profiles_ = new LinkedHashMap<>();
    private final Object clientLock_ = new Object();
    private volatile HttpClient httpClient_;
    private volatile HttpClient loopbackHttpClient_;
    private String activeProfile_ = DEFAULT_PROFILE;

    LlmAgentClient() {
        this(null);
    }

    LlmAgentClient(WebAutoPolicy policy) {
        policy_ = policy;
    }

    private HttpClient obtainHttpClient(URI endpoint) {
        boolean loopback = (endpoint != null) && WebAutoPolicy.isLoopbackHost(endpoint.getHost());
        HttpClient client = loopback ? loopbackHttpClient_ : httpClient_;
        if (client != null) {
            return client;
        }
        synchronized (clientLock_) {
            if (loopback) {
                if (loopbackHttpClient_ == null) {
                    loopbackHttpClient_ = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(20))
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .proxy(HttpClient.Builder.NO_PROXY)
                            .build();
                }
                return loopbackHttpClient_;
            }
            if (httpClient_ == null) {
                httpClient_ = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(20))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
            }
            return httpClient_;
        }
    }

    AgentProfile setProfile(String name, String configInput) {
        if ((configInput == null) || configInput.trim().isEmpty()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileEmpty"));
        }
        String resolvedName;
        synchronized (lock_) {
            resolvedName = ((name == null) || name.trim().isEmpty()) ? activeProfile_ : name.trim();
        }
        if (!PROFILE_NAME_PATTERN.matcher(resolvedName).matches()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileInvalidName", resolvedName));
        }

        AgentProfile existing;
        synchronized (lock_) {
            existing = profiles_.get(resolvedName);
            if ((existing == null) && (profiles_.size() >= MAX_PROFILES)) {
                throw new WebAutoException("llm", "Maximum profile count reached (" + MAX_PROFILES + ")");
            }
        }
        AgentProfile merged = parseAndMerge(existing, configInput.trim());
        synchronized (lock_) {
            profiles_.put(resolvedName, merged);
            activeProfile_ = resolvedName;
        }
        return merged;
    }

    AgentProfile useProfile(String name) {
        if ((name == null) || name.trim().isEmpty()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileInvalidName", String.valueOf(name)));
        }
        String key = name.trim();
        synchronized (lock_) {
            AgentProfile prof = profiles_.get(key);
            if (prof == null) {
                throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileNotConfigured", key));
            }
            activeProfile_ = key;
            return prof;
        }
    }

    boolean removeProfile(String name) {
        if ((name == null) || name.trim().isEmpty()) {
            return false;
        }
        String key = name.trim();
        synchronized (lock_) {
            AgentProfile removed = profiles_.remove(key);
            if (removed == null) {
                return false;
            }
            if (key.equals(activeProfile_)) {
                activeProfile_ = DEFAULT_PROFILE;
            }
            return true;
        }
    }

    AgentProfile requireProfile(String name) {
        synchronized (lock_) {
            String key = ((name == null) || name.trim().isEmpty()) ? activeProfile_ : name.trim();
            AgentProfile prof = profiles_.get(key);
            if (prof == null) {
                throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileNotConfigured", key));
            }
            return prof;
        }
    }

    String profileInfoJson(String name) {
        synchronized (lock_) {
            String key = ((name == null) || name.trim().isEmpty()) ? activeProfile_ : name.trim();
            AgentProfile prof = profiles_.get(key);
            return (prof == null) ? null : JsonUtil.GSON.toJson(prof.toPublicJson());
        }
    }

    String listProfilesJson() {
        JsonObject root = new JsonObject();
        JsonObject map = new JsonObject();
        synchronized (lock_) {
            root.addProperty("active", activeProfile_);
            for (Map.Entry<String, AgentProfile> entry : profiles_.entrySet()) {
                map.add(entry.getKey(), entry.getValue().toPublicJson());
            }
        }
        root.add("profiles", map);
        return JsonUtil.GSON.toJson(root);
    }

    AgentModelResponse complete(
            AgentProfile profile,
            String systemPrompt,
            List<TurnMessage> history,
            JsonArray openAiTools,
            Double overrideTemperature,
            Integer overrideMaxTokens,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();

        JsonObject payload = (profile.provider() == Provider.ANTHROPIC)
                ? buildAnthropicRequest(profile, systemPrompt, history, openAiTools,
                        overrideTemperature, overrideMaxTokens)
                : buildOpenAiRequest(profile, systemPrompt, history, openAiTools,
                        overrideTemperature, overrideMaxTokens);

        HttpRequest.Builder req = HttpRequest.newBuilder(profile.endpointUri())
                .timeout(Duration.ofSeconds(profile.timeoutSeconds()))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json");
        if ((profile.apiKey() != null) && !profile.apiKey().isEmpty()) {
            String authVal = profile.authPrefix().isEmpty()
                    ? profile.apiKey()
                    : (profile.authPrefix() + profile.apiKey());
            req.header(profile.authHeader(), authVal);
        }
        if ((profile.provider() == Provider.ANTHROPIC)
                && !profile.headers().containsKey("anthropic-version")) {
            req.header("anthropic-version", "2023-06-01");
        }
        for (Map.Entry<String, String> h : profile.headers().entrySet()) {
            req.header(h.getKey(), h.getValue());
        }
        req.POST(HttpRequest.BodyPublishers.ofString(JsonUtil.GSON_COMPACT.toJson(payload), StandardCharsets.UTF_8));

        CompletableFuture<HttpResponse<InputStream>> future = obtainHttpClient(profile.endpointUri()).sendAsync(
                req.build(), HttpResponse.BodyHandlers.ofInputStream());
        CancellationToken.Handle cancelHook = token.onCancel(() -> future.cancel(true));
        try {
            HttpResponse<InputStream> resp = future.get(profile.timeoutSeconds() + 5L, TimeUnit.SECONDS);
            String body;
            try (InputStream bodyStream = resp.body()) {
                body = readBoundedUtf8(bodyStream, MAX_RESPONSE_BYTES);
            }
            int status = resp.statusCode();
            if ((status < 200) || (status >= 300)) {
                String safeBody = redactSecret(JsonUtil.truncate(body, 512), profile.apiKey());
                throw new WebAutoException("llm",
                        WebAutoI18n.get("webauto.agent.httpError", status, safeBody));
            }
            return (profile.provider() == Provider.ANTHROPIC)
                    ? parseAnthropicResponse(body)
                    : parseOpenAiResponse(body);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new WebAutoException("timeout",
                    WebAutoI18n.get("webauto.error.timeout", profile.timeoutSeconds() * 1000L), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (IOException ex) {
            throw new WebAutoException("llm", redactSecret(ex.getMessage(), profile.apiKey()), ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof WebAutoException wae) {
                throw new WebAutoException(wae.code(), redactSecret(wae.getMessage(), profile.apiKey()), wae);
            }
            String rawMsg = (cause != null) ? cause.getMessage() : WebAutoI18n.get("webauto.error.unknown");
            throw new WebAutoException("llm", redactSecret(rawMsg, profile.apiKey()), cause);
        } finally {
            cancelHook.close();
        }
    }

    static JsonObject buildOpenAiRequest(
            AgentProfile profile,
            String systemPrompt,
            List<TurnMessage> history,
            JsonArray openAiTools,
            Double overrideTemperature,
            Integer overrideMaxTokens) {
        JsonObject req = new JsonObject();
        if ((profile.model() != null) && !profile.model().isBlank()) {
            req.addProperty("model", profile.model());
        }
        double temp = (overrideTemperature != null) ? overrideTemperature.doubleValue() : profile.temperature();
        int maxTok = (overrideMaxTokens != null) ? overrideMaxTokens.intValue() : profile.maxTokens();
        req.addProperty("temperature", temp);
        if (maxTok > 0) {
            req.addProperty("max_tokens", maxTok);
        }

        JsonArray messages = new JsonArray();
        if ((systemPrompt != null) && !systemPrompt.isBlank()) {
            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", systemPrompt);
            messages.add(sys);
        }
        for (TurnMessage turn : history) {
            switch (turn) {
                case UserTurn u -> {
                    JsonObject msg = new JsonObject();
                    msg.addProperty("role", "user");
                    if ((u.imagePng() != null) && (u.imagePng().length > 0)) {
                        JsonArray parts = new JsonArray();
                        JsonObject txtPart = new JsonObject();
                        txtPart.addProperty("type", "text");
                        txtPart.addProperty("text", u.text());
                        parts.add(txtPart);
                        JsonObject imgUrl = new JsonObject();
                        imgUrl.addProperty("url", "data:image/png;base64,"
                                + Base64.getEncoder().encodeToString(u.imagePng()));
                        JsonObject imgPart = new JsonObject();
                        imgPart.addProperty("type", "image_url");
                        imgPart.add("image_url", imgUrl);
                        parts.add(imgPart);
                        msg.add("content", parts);
                    } else {
                        msg.addProperty("content", u.text());
                    }
                    messages.add(msg);
                }
                case AssistantTurn a -> {
                    JsonObject msg = new JsonObject();
                    msg.addProperty("role", "assistant");
                    if ((a.text() != null) && !a.text().isEmpty()) {
                        msg.addProperty("content", a.text());
                    }
                    if ((a.toolCalls() != null) && !a.toolCalls().isEmpty()) {
                        JsonArray tcArr = new JsonArray();
                        for (ToolCall tc : a.toolCalls()) {
                            JsonObject fn = new JsonObject();
                            fn.addProperty("name", tc.name());
                            fn.addProperty("arguments", JsonUtil.GSON_COMPACT.toJson(tc.arguments()));
                            JsonObject call = new JsonObject();
                            call.addProperty("id", tc.id());
                            call.addProperty("type", "function");
                            call.add("function", fn);
                            tcArr.add(call);
                        }
                        msg.add("tool_calls", tcArr);
                    }
                    messages.add(msg);
                }
                case ToolResultTurn t -> {
                    JsonObject msg = new JsonObject();
                    msg.addProperty("role", "tool");
                    msg.addProperty("tool_call_id", t.toolCallId());
                    msg.addProperty("name", t.toolName());
                    msg.addProperty("content", t.contentJson());
                    messages.add(msg);
                }
            }
        }
        req.add("messages", messages);
        if ((openAiTools != null) && !openAiTools.isEmpty()) {
            req.add("tools", openAiTools);
            req.addProperty("tool_choice", "auto");
        }
        return req;
    }

    static JsonObject buildAnthropicRequest(
            AgentProfile profile,
            String systemPrompt,
            List<TurnMessage> history,
            JsonArray openAiTools,
            Double overrideTemperature,
            Integer overrideMaxTokens) {
        JsonObject req = new JsonObject();
        if ((profile.model() != null) && !profile.model().isBlank()) {
            req.addProperty("model", profile.model());
        }
        int maxTok = (overrideMaxTokens != null) ? overrideMaxTokens.intValue() : profile.maxTokens();
        req.addProperty("max_tokens", Math.max(1, maxTok));
        double temp = (overrideTemperature != null) ? overrideTemperature.doubleValue() : profile.temperature();
        req.addProperty("temperature", temp);
        if ((systemPrompt != null) && !systemPrompt.isBlank()) {
            req.addProperty("system", systemPrompt);
        }

        JsonArray messages = new JsonArray();
        for (int i = 0; i < history.size(); i++) {
            TurnMessage turn = history.get(i);
            switch (turn) {
                case UserTurn u -> {
                    JsonObject msg = new JsonObject();
                    msg.addProperty("role", "user");
                    if ((u.imagePng() != null) && (u.imagePng().length > 0)) {
                        JsonArray parts = new JsonArray();
                        JsonObject src = new JsonObject();
                        src.addProperty("type", "base64");
                        src.addProperty("media_type", "image/png");
                        src.addProperty("data", Base64.getEncoder().encodeToString(u.imagePng()));
                        JsonObject img = new JsonObject();
                        img.addProperty("type", "image");
                        img.add("source", src);
                        parts.add(img);
                        JsonObject txt = new JsonObject();
                        txt.addProperty("type", "text");
                        txt.addProperty("text", u.text());
                        parts.add(txt);
                        msg.add("content", parts);
                    } else {
                        msg.addProperty("content", u.text());
                    }
                    appendAnthropicMessage(messages, msg);
                }
                case AssistantTurn a -> {
                    JsonArray content = new JsonArray();
                    if ((a.text() != null) && !a.text().isEmpty()) {
                        JsonObject txt = new JsonObject();
                        txt.addProperty("type", "text");
                        txt.addProperty("text", a.text());
                        content.add(txt);
                    }
                    if (a.toolCalls() != null) {
                        for (ToolCall tc : a.toolCalls()) {
                            JsonObject tu = new JsonObject();
                            tu.addProperty("type", "tool_use");
                            tu.addProperty("id", tc.id());
                            tu.addProperty("name", tc.name());
                            tu.add("input", tc.arguments());
                            content.add(tu);
                        }
                    }
                    if (!content.isEmpty()) {
                        JsonObject msg = new JsonObject();
                        msg.addProperty("role", "assistant");
                        msg.add("content", content);
                        messages.add(msg);
                    }
                }
                case ToolResultTurn t -> {
                    JsonArray content = new JsonArray();
                    JsonObject firstTr = new JsonObject();
                    firstTr.addProperty("type", "tool_result");
                    firstTr.addProperty("tool_use_id", t.toolCallId());
                    firstTr.addProperty("content", t.contentJson());
                    content.add(firstTr);
                    while ((i + 1) < history.size() && (history.get(i + 1) instanceof ToolResultTurn nextTr)) {
                        i++;
                        JsonObject extra = new JsonObject();
                        extra.addProperty("type", "tool_result");
                        extra.addProperty("tool_use_id", nextTr.toolCallId());
                        extra.addProperty("content", nextTr.contentJson());
                        content.add(extra);
                    }
                    JsonObject msg = new JsonObject();
                    msg.addProperty("role", "user");
                    msg.add("content", content);
                    appendAnthropicMessage(messages, msg);
                }
            }
        }
        req.add("messages", messages);

        if ((openAiTools != null) && !openAiTools.isEmpty()) {
            JsonArray anthropicTools = new JsonArray();
            for (int i = 0; i < openAiTools.size(); i++) {
                JsonObject fn = JsonUtil.optObject(openAiTools.get(i).getAsJsonObject(), "function");
                if (fn == null) {
                    continue;
                }
                JsonObject tool = new JsonObject();
                tool.addProperty("name", JsonUtil.optString(fn, "name", ""));
                tool.addProperty("description", JsonUtil.optString(fn, "description", ""));
                JsonObject params = JsonUtil.optObject(fn, "parameters");
                tool.add("input_schema", (params != null) ? params : new JsonObject());
                anthropicTools.add(tool);
            }
            req.add("tools", anthropicTools);
        }
        return req;
    }

    static AgentModelResponse parseOpenAiResponse(String bodyJson) {
        JsonObject root = JsonUtil.tryParseObject(bodyJson);
        if (root == null) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.invalidResponse", "Not a JSON object"));
        }
        JsonArray choices = JsonUtil.optArray(root, "choices");
        if ((choices == null) || choices.isEmpty()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.invalidResponse", "Missing choices"));
        }
        JsonObject first = choices.get(0).getAsJsonObject();
        String finishReason = JsonUtil.optString(first, "finish_reason", "");
        JsonObject message = JsonUtil.optObject(first, "message");
        if (message == null) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.invalidResponse", "Missing message"));
        }
        String text = JsonUtil.optString(message, "content", "");
        List<ToolCall> calls = new ArrayList<>();
        JsonArray toolCallsArr = JsonUtil.optArray(message, "tool_calls");
        if (toolCallsArr != null) {
            for (int i = 0; i < toolCallsArr.size(); i++) {
                JsonObject callObj = toolCallsArr.get(i).getAsJsonObject();
                String id = JsonUtil.optString(callObj, "id", "call-" + (i + 1));
                JsonObject fn = JsonUtil.optObject(callObj, "function");
                if (fn == null) {
                    continue;
                }
                String name = JsonUtil.optString(fn, "name", "");
                String argsStr = JsonUtil.optString(fn, "arguments", "{}");
                JsonObject args = JsonUtil.tryParseObject(argsStr);
                if (args == null) {
                    args = new JsonObject();
                }
                if (!name.isBlank()) {
                    calls.add(new ToolCall(id, name, args));
                }
            }
        }
        if (calls.isEmpty() && (text != null) && !text.isBlank()) {
            ToolCall fallback = tryParseJsonFallbackToolCall(text);
            if (fallback != null) {
                calls.add(fallback);
            }
        }
        return new AgentModelResponse((text != null) ? text : "", calls, finishReason);
    }

    static AgentModelResponse parseAnthropicResponse(String bodyJson) {
        JsonObject root = JsonUtil.tryParseObject(bodyJson);
        if (root == null) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.invalidResponse", "Not a JSON object"));
        }
        String stopReason = JsonUtil.optString(root, "stop_reason", "");
        JsonArray content = JsonUtil.optArray(root, "content");
        if (content == null) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.invalidResponse", "Missing content"));
        }
        StringBuilder textOut = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        for (int i = 0; i < content.size(); i++) {
            JsonObject block = content.get(i).getAsJsonObject();
            String type = JsonUtil.optString(block, "type", "");
            if ("text".equals(type)) {
                String t = JsonUtil.optString(block, "text", "");
                if (!t.isEmpty()) {
                    if (!textOut.isEmpty()) {
                        textOut.append('\n');
                    }
                    textOut.append(t);
                }
            } else if ("tool_use".equals(type)) {
                String id = JsonUtil.optString(block, "id", "call-" + (i + 1));
                String name = JsonUtil.optString(block, "name", "");
                JsonObject input = JsonUtil.optObject(block, "input");
                if (!name.isBlank()) {
                    calls.add(new ToolCall(id, name, (input != null) ? input : new JsonObject()));
                }
            }
        }
        String text = textOut.toString();
        if (calls.isEmpty() && !text.isBlank()) {
            ToolCall fallback = tryParseJsonFallbackToolCall(text);
            if (fallback != null) {
                calls.add(fallback);
            }
        }
        return new AgentModelResponse(text, calls, stopReason);
    }

    static ToolCall tryParseJsonFallbackToolCall(String text) {
        if ((text == null) || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        for (String candidate : extractBalancedJsonObjects(trimmed)) {
            JsonObject obj = JsonUtil.tryParseObject(candidate);
            if (obj == null) {
                continue;
            }
            String name = JsonUtil.optString(obj, "tool", JsonUtil.optString(obj, "name"));
            if ((name == null) || !name.startsWith("browser_")) {
                continue;
            }
            JsonObject args = JsonUtil.optObject(obj, "arguments");
            if (args == null) {
                args = JsonUtil.optObject(obj, "args");
            }
            if (args == null) {
                args = new JsonObject();
                for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                    String k = e.getKey();
                    if (!"tool".equals(k) && !"name".equals(k)) {
                        args.add(k, e.getValue());
                    }
                }
            }
            return new ToolCall("fallback-1", name, args);
        }
        return null;
    }

    private static List<String> extractBalancedJsonObjects(String text) {
        List<String> results = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) != '{') {
                i++;
                continue;
            }
            int depth = 0;
            boolean inString = false;
            boolean escaped = false;
            int end = -1;
            for (int j = i; j < text.length(); j++) {
                char ch = text.charAt(j);
                if (escaped) {
                    escaped = false;
                    continue;
                }
                if (inString) {
                    if (ch == '\\') {
                        escaped = true;
                    } else if (ch == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (ch == '"') {
                    inString = true;
                } else if (ch == '{') {
                    depth++;
                } else if (ch == '}') {
                    depth--;
                    if (depth == 0) {
                        end = j + 1;
                        break;
                    }
                }
            }
            if (end > i) {
                results.add(text.substring(i, end));
                i = end;
            } else {
                break;
            }
        }
        return results;
    }

    private AgentProfile parseAndMerge(AgentProfile base, String input) {
        if (!input.startsWith("{")) {
            Provider p = (base != null) ? base.provider() : Provider.OPENAI;
            URI endpoint = resolveEndpoint(input, p);
            boolean sameOrigin = (base != null) && sameOrigin(base.endpointUri(), endpoint);
            String authHeader = (base != null) ? base.authHeader() : defaultAuthHeader(p);
            String authPrefix = (base != null) ? base.authPrefix() : defaultAuthPrefix(p, authHeader);
            return new AgentProfile(
                    p, endpoint, normalizeBaseUrl(input),
                    sameOrigin ? base.apiKey() : null,
                    authHeader, authPrefix,
                    (base != null) ? base.model() : "",
                    (base != null) ? base.timeoutSeconds() : 120,
                    (base != null) ? base.temperature() : 0.1,
                    (base != null) ? base.maxTokens() : 2048,
                    sameOrigin ? base.headers() : Map.of());
        }

        JsonObject obj = JsonUtil.parseObject(input, WebAutoI18n.get("webauto.ctx.agentProfile"));
        Provider provider = obj.has("provider")
                ? Provider.parse(JsonUtil.optString(obj, "provider"))
                : ((base != null) ? base.provider() : Provider.OPENAI);
        String rawBase = JsonUtil.optString(obj, "baseUrl", (base != null) ? base.baseUrl() : null);
        if ((rawBase == null) || rawBase.isBlank()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.agent.profileEmpty"));
        }
        URI endpoint = resolveEndpoint(rawBase, provider);
        boolean sameOrigin = (base != null) && sameOrigin(base.endpointUri(), endpoint);

        String apiKey = sameOrigin ? base.apiKey() : null;
        if (obj.has("apiKey")) {
            apiKey = sanitizeHeaderValue(JsonUtil.optString(obj, "apiKey"), "apiKey");
        } else if (obj.has("apiKeyEnv")) {
            String envName = JsonUtil.optString(obj, "apiKeyEnv");
            if ((envName != null) && !envName.isBlank()) {
                String envVal = System.getenv(envName.trim());
                if (envVal != null) {
                    apiKey = sanitizeHeaderValue(envVal, "apiKeyEnv");
                }
            }
        }
        String authHeader = sanitizeHeaderName(obj.has("authHeader")
                ? JsonUtil.optString(obj, "authHeader", defaultAuthHeader(provider))
                : ((base != null) && (base.provider() == provider)
                        ? base.authHeader()
                        : defaultAuthHeader(provider)));
        String authPrefix = sanitizeHeaderValue(obj.has("authPrefix")
                ? JsonUtil.optString(obj, "authPrefix", "")
                : ((base != null) && (base.provider() == provider)
                        ? base.authPrefix()
                        : defaultAuthPrefix(provider, authHeader)), "authPrefix");
        if (authPrefix == null) {
            authPrefix = "";
        }
        String model = JsonUtil.optString(obj, "model", (base != null) ? base.model() : "");
        int timeout = Math.clamp(JsonUtil.optInt(obj, "timeout", (base != null) ? base.timeoutSeconds() : 120), 5, 3600);
        Double tempObj = JsonUtil.optDouble(obj, "temperature");
        double temperature = (tempObj != null)
                ? Math.clamp(tempObj.doubleValue(), 0.0, 2.0)
                : ((base != null) ? base.temperature() : 0.1);
        int maxTokens = Math.clamp(JsonUtil.optInt(obj, "maxTokens", (base != null) ? base.maxTokens() : 2048), 64, 65536);

        Map<String, String> headers = new LinkedHashMap<>(sameOrigin ? base.headers() : Map.of());
        JsonObject customHeaders = JsonUtil.optObject(obj, "headers");
        if (customHeaders != null) {
            for (Map.Entry<String, JsonElement> e : customHeaders.entrySet()) {
                String hk = (e.getKey() != null) ? e.getKey().trim() : "";
                if (hk.isEmpty() || RESTRICTED_HEADERS.contains(hk.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String safeKey = sanitizeHeaderName(hk);
                if ((e.getValue() != null) && !e.getValue().isJsonNull() && e.getValue().isJsonPrimitive()) {
                    String safeVal = sanitizeHeaderValue(e.getValue().getAsString(), safeKey);
                    headers.put(safeKey, (safeVal != null) ? safeVal : "");
                }
            }
        }

        return new AgentProfile(
                provider, endpoint, normalizeBaseUrl(rawBase), apiKey, authHeader, authPrefix,
                model, timeout, temperature, maxTokens, Collections.unmodifiableMap(headers));
    }

    private URI resolveEndpoint(String rawBase, Provider provider) {
        String base = normalizeBaseUrl(rawBase);
        URI uri;
        try {
            uri = URI.create(base);
        } catch (IllegalArgumentException ex) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.policy.invalidUrl", rawBase), ex);
        }
        if (uri.getRawUserInfo() != null) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.policy.invalidUrl", rawBase));
        }
        String scheme = (uri.getScheme() != null) ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.schemeBlocked", scheme));
        }
        if ((uri.getHost() == null) || uri.getHost().isBlank()) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.policy.invalidUrl", rawBase));
        }
        int port = uri.getPort();
        if ((port != -1) && ((port < 1) || (port > 65535))) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.policy.invalidUrl", rawBase));
        }
        if (isMetadataOrLinkLocalHost(uri.getHost())) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostBlocked", uri.getHost()));
        }
        if (policy_ != null) {
            policy_.checkHostBlockedOnly(uri.getHost());
        }
        String suffix = (provider == Provider.ANTHROPIC) ? "/messages" : "/chat/completions";
        if (base.endsWith(suffix)) {
            return uri;
        }
        String path = (uri.getRawPath() == null) ? "" : uri.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        try {
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(),
                    path + suffix, uri.getRawQuery(), null);
        } catch (URISyntaxException ex) {
            throw new WebAutoException("llm", WebAutoI18n.get("webauto.policy.invalidUrl", rawBase), ex);
        }
    }

    private static final Set<String> METADATA_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "metadata",
            "169.254.169.254",
            "169.254.170.2",
            "100.100.100.200",
            "fd00:ec2::254");

    private static boolean isMetadataOrLinkLocalHost(String rawHost) {
        if (rawHost == null) {
            return true;
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (METADATA_HOSTS.contains(host)) {
            return true;
        }
        try {
            if (host.startsWith("169.254.")) {
                return true;
            }
            java.net.InetAddress[] addrs = java.net.InetAddress.getAllByName(host);
            for (java.net.InetAddress addr : addrs) {
                if (addr.isLinkLocalAddress() || METADATA_HOSTS.contains(addr.getHostAddress().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        } catch (java.net.UnknownHostException ignored) {
            // Do not fail offline unit tests using synthetic hostnames.
        }
        return false;
    }

    private static String normalizeBaseUrl(String raw) {
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String defaultAuthHeader(Provider provider) {
        return (provider == Provider.ANTHROPIC) ? "x-api-key" : "Authorization";
    }

    private static String defaultAuthPrefix(Provider provider, String header) {
        if ((provider == Provider.ANTHROPIC) || "x-api-key".equalsIgnoreCase(header) || "api-key".equalsIgnoreCase(header)) {
            return "";
        }
        return "Bearer ";
    }

    @Override
    public void close() {
        HttpClient client;
        HttpClient loopbackClient;
        synchronized (clientLock_) {
            client = httpClient_;
            loopbackClient = loopbackHttpClient_;
            httpClient_ = null;
            loopbackHttpClient_ = null;
        }
        if (client != null) {
            client.close();
        }
        if (loopbackClient != null) {
            loopbackClient.close();
        }
    }

    private static void appendAnthropicMessage(JsonArray messages, JsonObject nextMsg) {
        if (messages.isEmpty()) {
            messages.add(nextMsg);
            return;
        }
        JsonObject last = messages.get(messages.size() - 1).getAsJsonObject();
        if (!"user".equals(JsonUtil.optString(last, "role")) || !"user".equals(JsonUtil.optString(nextMsg, "role"))) {
            messages.add(nextMsg);
            return;
        }
        JsonArray merged = new JsonArray();
        appendAnthropicContent(merged, last.get("content"));
        appendAnthropicContent(merged, nextMsg.get("content"));
        last.add("content", merged);
    }

    private static void appendAnthropicContent(JsonArray target, JsonElement contentEl) {
        if ((contentEl == null) || contentEl.isJsonNull()) {
            return;
        }
        if (contentEl.isJsonArray()) {
            JsonArray arr = contentEl.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                target.add(arr.get(i));
            }
            return;
        }
        if (contentEl.isJsonPrimitive()) {
            JsonObject txt = new JsonObject();
            txt.addProperty("type", "text");
            txt.addProperty("text", contentEl.getAsString());
            target.add(txt);
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        if ((a == null) || (b == null)) {
            return false;
        }
        String schemeA = (a.getScheme() != null) ? a.getScheme().toLowerCase(Locale.ROOT) : "";
        String schemeB = (b.getScheme() != null) ? b.getScheme().toLowerCase(Locale.ROOT) : "";
        String hostA = WebAutoPolicy.normalizeHostForLookup(a.getHost());
        String hostB = WebAutoPolicy.normalizeHostForLookup(b.getHost());
        int portA = (a.getPort() != -1) ? a.getPort() : ("https".equals(schemeA) ? 443 : 80);
        int portB = (b.getPort() != -1) ? b.getPort() : ("https".equals(schemeB) ? 443 : 80);
        return schemeA.equals(schemeB) && (hostA != null) && hostA.equals(hostB) && (portA == portB);
    }

    private static String stripQueryAndFragment(String rawUrl) {
        if ((rawUrl == null) || rawUrl.isBlank()) {
            return "";
        }
        int cut = rawUrl.length();
        int q = rawUrl.indexOf('?');
        int h = rawUrl.indexOf('#');
        if ((q >= 0) && (q < cut)) {
            cut = q;
        }
        if ((h >= 0) && (h < cut)) {
            cut = h;
        }
        return rawUrl.substring(0, cut);
    }

    private static String readBoundedUtf8(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new WebAutoException("llm",
                        WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes", "LLM response", maxBytes));
            }
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String redactSecret(String text, String secret) {
        if (text == null) {
            return "";
        }
        if ((secret != null) && (secret.length() >= 4)) {
            return text.replace(secret, "***");
        }
        return text;
    }

    private static String sanitizeHeaderName(String name) {
        if ((name == null) || name.isBlank()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldString", "authHeader"));
        }
        String trimmed = name.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if ((ch <= 0x20) || (ch >= 0x7f) || (ch == ':')) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldString", "headerName"));
            }
        }
        return trimmed;
    }

    private static String sanitizeHeaderValue(String value, String field) {
        if (value == null) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch == '\r') || (ch == '\n') || (ch == '\0')) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldString", field));
            }
        }
        return value;
    }
}
