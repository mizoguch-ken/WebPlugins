package ken.mizoguch.webviewer.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable configuration snapshot for a remote OpenAI, Azure OpenAI, or Anthropic endpoint.
 * Secrets ({@code apiKey} and custom header values) are omitted from {@link #toString()} and
 * {@link #toPublicJson(String)} so credentials never leak to page JavaScript or console logs.
 *
 * @author mizoguch-ken
 */
record RemoteConfig(
        Provider provider,
        URI baseUri,
        String apiKey,
        String authHeader,
        String authPrefix,
        String defaultModel,
        int timeoutSeconds,
        int connectTimeoutSeconds,
        int streamIdleTimeoutSeconds,
        int maxRetries,
        boolean http2,
        Map<String, String> headers,
        Map<String, String> queryParams) {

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
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            return switch (norm) {
                case "openai" -> OPENAI;
                case "anthropic" -> ANTHROPIC;
                default -> throw LlmRemoteException.config(
                        LlmI18n.get("llm.remoteCfg.unsupportedProvider", raw));
            };
        }
    }

    public static final String PROPERTY_ALLOW_INSECURE_HTTP = "decotofu.llm.allowInsecureHttp";

    static final int DEFAULT_TIMEOUT_SECONDS = 120;
    static final int MAX_TIMEOUT_SECONDS = 3600;
    static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 20;
    static final int MAX_CONNECT_TIMEOUT_SECONDS = 120;
    static final int DEFAULT_RETRIES = 2;
    static final int MAX_RETRIES = 5;
    static final int MAX_HEADERS = 32;
    static final int MAX_QUERY_PARAMS = 32;
    static final int MAX_VALUE_LENGTH = 8192;

    private static final Pattern IPV4_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Set<String> METADATA_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "metadata",
            "169.254.169.254",
            "169.254.170.2",
            "100.100.100.200",
            "fd00:ec2::254");

    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "connection",
            "content-length",
            "expect",
            "host",
            "keep-alive",
            "proxy-connection",
            "te",
            "transfer-encoding",
            "upgrade");

    RemoteConfig {
        provider = (provider == null) ? Provider.OPENAI : provider;
        authHeader = (authHeader == null) ? defaultAuthHeader(provider) : authHeader;
        authPrefix = (authPrefix == null) ? defaultAuthPrefix(provider, authHeader) : authPrefix;
        headers = ((headers == null) || headers.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        queryParams = ((queryParams == null) || queryParams.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
    }

    static RemoteConfig parseAndMerge(RemoteConfig base, String configInput) {
        if ((configInput == null) || configInput.trim().isEmpty()) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.empty"));
        }
        String trimmed = configInput.trim();
        if (!trimmed.startsWith("{")) {
            ParsedUrl url = parseUrlAndQuery(trimmed);
            boolean sameOrigin = (base != null) && sameOrigin(base.baseUri(), url.baseUri());
            Map<String, String> mergedQuery = sameOrigin
                    ? mergeQueryMaps(base.queryParams(), url.queryParams(), false)
                    : url.queryParams();
            return new RemoteConfig(
                    (base != null) ? base.provider() : Provider.OPENAI,
                    url.baseUri(),
                    sameOrigin ? base.apiKey() : null,
                    (base != null) ? base.authHeader() : defaultAuthHeader(Provider.OPENAI),
                    (base != null) ? base.authPrefix()
                            : defaultAuthPrefix(Provider.OPENAI, defaultAuthHeader(Provider.OPENAI)),
                    (base != null) ? base.defaultModel() : null,
                    (base != null) ? base.timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS,
                    (base != null) ? base.connectTimeoutSeconds() : DEFAULT_CONNECT_TIMEOUT_SECONDS,
                    (base != null) ? base.streamIdleTimeoutSeconds() : DEFAULT_TIMEOUT_SECONDS,
                    (base != null) ? base.maxRetries() : DEFAULT_RETRIES,
                    (base != null) && base.http2(),
                    sameOrigin ? base.headers() : Map.of(),
                    mergedQuery);
        }

        JsonObject json;
        try {
            json = JsonUtil.parseObject(trimmed, LlmI18n.get("llm.ctx.remoteConfig"));
        } catch (IllegalArgumentException ex) {
            throw LlmRemoteException.config(ex.getMessage());
        }

        Provider provider;
        String rawUrl;
        String rawAuthHeader;
        String rawAuthPrefix;
        String defaultModel;
        int timeoutSeconds;
        int connectTimeoutSeconds;
        int streamIdleTimeoutSeconds;
        int maxRetries;
        boolean http2;
        String apiKey;
        String apiKeyEnv;
        JsonObject headerObj;
        JsonObject queryObj;

        try {
            String providerStr = JsonUtil.optString(json, "provider");
            provider = (providerStr != null)
                    ? Provider.parse(providerStr)
                    : ((base != null) ? base.provider() : Provider.OPENAI);
            rawUrl = JsonUtil.optString(json, "baseUrl");
            rawAuthHeader = JsonUtil.optString(json, "authHeader");
            rawAuthPrefix = JsonUtil.optString(json, "authPrefix");
            defaultModel = JsonUtil.optString(json, "model");
            Integer timeout = JsonUtil.optInt(json, "timeout");
            Integer connectTimeout = JsonUtil.optInt(json, "connectTimeout");
            Integer streamIdle = JsonUtil.optInt(json, "streamIdleTimeout");
            Integer retries = JsonUtil.optInt(json, "retries");
            Boolean h2 = JsonUtil.optBoolean(json, "http2");
            apiKey = JsonUtil.optString(json, "apiKey");
            apiKeyEnv = JsonUtil.optString(json, "apiKeyEnv");
            headerObj = JsonUtil.optObject(json, "headers");
            queryObj = JsonUtil.optObject(json, "queryParams");

            timeoutSeconds = (timeout != null) ? timeout.intValue()
                    : ((base != null) ? base.timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS);
            connectTimeoutSeconds = (connectTimeout != null) ? connectTimeout.intValue()
                    : ((base != null) ? base.connectTimeoutSeconds() : DEFAULT_CONNECT_TIMEOUT_SECONDS);
            if (streamIdle != null) {
                streamIdleTimeoutSeconds = streamIdle.intValue();
            } else if ((base != null) && (base.streamIdleTimeoutSeconds() != base.timeoutSeconds())) {
                streamIdleTimeoutSeconds = base.streamIdleTimeoutSeconds();
            } else {
                streamIdleTimeoutSeconds = timeoutSeconds;
            }
            maxRetries = (retries != null) ? retries.intValue()
                    : ((base != null) ? base.maxRetries() : DEFAULT_RETRIES);
            http2 = (h2 != null) ? h2.booleanValue() : ((base != null) && base.http2());
        } catch (IllegalArgumentException ex) {
            throw LlmRemoteException.config(ex.getMessage());
        }

        if ((timeoutSeconds < 1) || (timeoutSeconds > MAX_TIMEOUT_SECONDS)) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.timeoutRange", MAX_TIMEOUT_SECONDS));
        }
        if ((connectTimeoutSeconds < 1) || (connectTimeoutSeconds > MAX_CONNECT_TIMEOUT_SECONDS)) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.connectTimeoutRange", MAX_CONNECT_TIMEOUT_SECONDS));
        }
        if ((streamIdleTimeoutSeconds < 1) || (streamIdleTimeoutSeconds > MAX_TIMEOUT_SECONDS)) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.streamIdleTimeoutRange", MAX_TIMEOUT_SECONDS));
        }
        if ((maxRetries < 0) || (maxRetries > MAX_RETRIES)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.retriesRange", MAX_RETRIES));
        }

        URI baseUri;
        Map<String, String> urlQueryParams = Map.of();
        if (rawUrl != null) {
            ParsedUrl url = parseUrlAndQuery(rawUrl);
            baseUri = url.baseUri();
            urlQueryParams = url.queryParams();
        } else if (base != null) {
            baseUri = base.baseUri();
            urlQueryParams = (queryObj == null) ? base.queryParams() : Map.of();
        } else {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.baseUrlRequired"));
        }

        Map<String, String> resolvedQueryParams;
        if (queryObj != null) {
            Map<String, String> jsonQuery = validateQueryParams(queryObj);
            resolvedQueryParams = mergeQueryMaps(urlQueryParams, jsonQuery, true);
        } else {
            resolvedQueryParams = urlQueryParams;
        }

        String resolvedAuthHeader;
        if (rawAuthHeader != null) {
            String trimmedAuth = rawAuthHeader.trim();
            validateHeaderName("authHeader", trimmedAuth);
            resolvedAuthHeader = trimmedAuth;
        } else if ((base != null) && (base.provider() == provider)) {
            resolvedAuthHeader = base.authHeader();
        } else {
            resolvedAuthHeader = defaultAuthHeader(provider);
        }

        String resolvedAuthPrefix;
        if (rawAuthPrefix != null) {
            validateControlChars("authPrefix", rawAuthPrefix);
            resolvedAuthPrefix = rawAuthPrefix;
        } else if (rawAuthHeader != null) {
            resolvedAuthPrefix = defaultAuthPrefix(provider, resolvedAuthHeader);
        } else if ((base != null) && (base.provider() == provider)) {
            resolvedAuthPrefix = base.authPrefix();
        } else {
            resolvedAuthPrefix = defaultAuthPrefix(provider, resolvedAuthHeader);
        }

        boolean sameOrigin = (base == null) || sameOrigin(base.baseUri(), baseUri);
        String resolvedKey = resolveApiKey(sameOrigin ? base : null, apiKey, apiKeyEnv);
        String resolvedModel = resolveModel(base, defaultModel);
        Map<String, String> resolvedHeaders = (headerObj != null)
                ? validateHeaders(headerObj)
                : (((base != null) && sameOrigin) ? base.headers() : Map.of());

        if ((resolvedKey != null) && hasHeaderIgnoreCase(resolvedHeaders, resolvedAuthHeader)) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.conflictApiKeyHeader", resolvedAuthHeader));
        }

        return new RemoteConfig(
                provider,
                baseUri,
                resolvedKey,
                resolvedAuthHeader,
                resolvedAuthPrefix,
                resolvedModel,
                timeoutSeconds,
                connectTimeoutSeconds,
                streamIdleTimeoutSeconds,
                maxRetries,
                http2,
                resolvedHeaders,
                resolvedQueryParams);
    }

    private static String defaultAuthHeader(Provider provider) {
        return (provider == Provider.ANTHROPIC) ? "x-api-key" : "Authorization";
    }

    private static String defaultAuthPrefix(Provider provider, String authHeader) {
        if ((provider == Provider.ANTHROPIC) || !"authorization".equalsIgnoreCase(authHeader)) {
            return "";
        }
        return "Bearer ";
    }

    private static String resolveApiKey(RemoteConfig base, String apiKey, String apiKeyEnv) {
        if (apiKey != null) {
            if (apiKey.isEmpty()) {
                return null;
            }
            validateControlChars("apiKey", apiKey);
            return apiKey;
        }
        if ((apiKeyEnv != null) && !apiKeyEnv.trim().isEmpty()) {
            String envValue = System.getenv(apiKeyEnv.trim());
            if ((envValue != null) && !envValue.isEmpty()) {
                validateControlChars("apiKeyEnv", envValue);
                return envValue;
            }
        }
        return (base != null) ? base.apiKey() : null;
    }

    private static String resolveModel(RemoteConfig base, String model) {
        if (model == null) {
            return (base != null) ? base.defaultModel() : null;
        }
        return model.isEmpty() ? null : model;
    }

    private record ParsedUrl(URI baseUri, Map<String, String> queryParams) {
    }

    private static String normalizeHost(String rawHost) {
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static boolean isMetadataOrLinkLocalHost(String host) {
        if (host.isEmpty()) {
            return true;
        }
        if (METADATA_HOSTS.contains(host) || host.startsWith("169.254.")) {
            return true;
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress addr : addrs) {
                if (addr.isLinkLocalAddress()
                        || METADATA_HOSTS.contains(addr.getHostAddress().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        } catch (UnknownHostException ignored) {
            // Do not reject synthetic test hostnames that cannot be resolved offline.
        }
        return false;
    }

    private static boolean isLoopbackHost(String host) {
        if ("localhost".equals(host)) {
            return true;
        }
        if (IPV4_PATTERN.matcher(host).matches() || host.contains(":")) {
            try {
                return InetAddress.getByName(host).isLoopbackAddress();
            } catch (UnknownHostException ex) {
                return false;
            }
        }
        if (host.endsWith(".localhost")) {
            try {
                InetAddress[] addrs = InetAddress.getAllByName(host);
                if (addrs.length == 0) {
                    return false;
                }
                for (InetAddress addr : addrs) {
                    if (!addr.isLoopbackAddress()) {
                        return false;
                    }
                }
                return true;
            } catch (UnknownHostException ex) {
                return false;
            }
        }
        return false;
    }

    private static ParsedUrl parseUrlAndQuery(String rawUrl) {
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.baseUrlEmpty"));
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.invalidBaseUrl", trimmed));
        }
        String scheme = (uri.getScheme() == null) ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.baseUrlScheme"));
        }
        if ((uri.getHost() == null) || uri.getHost().isEmpty()) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.baseUrlHost", trimmed));
        }
        String host = normalizeHost(uri.getHost());
        if (isMetadataOrLinkLocalHost(host)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.metadataHostBlocked", host));
        }
        if ("http".equals(scheme) && !isLoopbackHost(host)
                && !Boolean.getBoolean(PROPERTY_ALLOW_INSECURE_HTTP)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.insecureHttpBlocked", trimmed));
        }
        if ((uri.getRawUserInfo() != null) || (uri.getRawFragment() != null)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.baseUrlUserinfoOrFragment"));
        }
        String path = (uri.getRawPath() == null) ? "" : uri.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        Map<String, String> parsedQuery = parseRawQuery(uri.getRawQuery());
        try {
            URI baseOnly = new URI(scheme, null, uri.getHost(), uri.getPort(), path, null, null);
            return new ParsedUrl(baseOnly, parsedQuery);
        } catch (URISyntaxException ex) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.invalidBaseUrl", trimmed));
        }
    }

    private static Map<String, String> parseRawQuery(String rawQuery) {
        if ((rawQuery == null) || rawQuery.isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            if (map.size() >= MAX_QUERY_PARAMS) {
                throw LlmRemoteException.config(
                        LlmI18n.get("llm.remoteCfg.tooManyUrlQueryParams", MAX_QUERY_PARAMS));
            }
            int eq = pair.indexOf('=');
            String rawKey = (eq < 0) ? pair : pair.substring(0, eq);
            String rawVal = (eq < 0) ? "" : pair.substring(eq + 1);
            String key;
            String val;
            try {
                key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8).trim();
                val = URLDecoder.decode(rawVal, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.invalidQueryEncoding"));
            }
            if (key.isEmpty()) {
                throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.queryParamNameEmpty"));
            }
            validateControlChars(LlmI18n.get("llm.ctx.queryParamName"), key);
            validateControlChars(LlmI18n.get("llm.ctx.queryParamNamed", key), val);
            map.put(key, val);
        }
        return map;
    }

    private static Map<String, String> validateQueryParams(JsonObject queryObj) {
        if (queryObj.size() > MAX_QUERY_PARAMS) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.tooManyQueryParams", MAX_QUERY_PARAMS));
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : queryObj.entrySet()) {
            JsonElement rawVal = entry.getValue();
            if ((rawVal == null) || rawVal.isJsonNull()) {
                continue;
            }
            if (!rawVal.isJsonPrimitive() || !rawVal.getAsJsonPrimitive().isString()) {
                throw LlmRemoteException.config(
                        LlmI18n.get("llm.remoteCfg.queryParamMustBeString", entry.getKey()));
            }
            String name = entry.getKey().trim();
            if (name.isEmpty()) {
                throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.queryParamNameEmpty"));
            }
            validateControlChars(LlmI18n.get("llm.ctx.queryParamName"), name);
            String val = rawVal.getAsString();
            validateControlChars(LlmI18n.get("llm.ctx.queryParamNamed", name), val);
            map.put(name, val);
        }
        return map;
    }

    private static Map<String, String> mergeQueryMaps(Map<String, String> first,
            Map<String, String> second, boolean combine) {
        if (!combine) {
            return second.isEmpty() ? Map.of() : second;
        }
        Map<String, String> merged = new LinkedHashMap<>(first);
        merged.putAll(second);
        if (merged.size() > MAX_QUERY_PARAMS) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.tooManyQueryParams", MAX_QUERY_PARAMS));
        }
        return merged;
    }

    private static Map<String, String> validateHeaders(JsonObject headerObj) {
        if (headerObj.size() > MAX_HEADERS) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.tooManyCustomHeaders", MAX_HEADERS));
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : headerObj.entrySet()) {
            JsonElement rawVal = entry.getValue();
            if ((rawVal == null) || rawVal.isJsonNull()) {
                continue;
            }
            if (!rawVal.isJsonPrimitive() || !rawVal.getAsJsonPrimitive().isString()) {
                throw LlmRemoteException.config(
                        LlmI18n.get("llm.remoteCfg.headerMustBeString", entry.getKey()));
            }
            String name = entry.getKey().trim();
            validateHeaderName(name, name);
            String val = rawVal.getAsString();
            validateControlChars(LlmI18n.get("llm.ctx.headerNamed", name), val);
            map.put(name, val);
        }
        return map;
    }

    private static void validateHeaderName(String label, String name) {
        if (!isValidHeaderName(name)) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.invalidHeaderName", label, name));
        }
        if (RESTRICTED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.restrictedHeader", name));
        }
    }

    private static boolean hasHeaderIgnoreCase(Map<String, String> headers, String target) {
        for (String name : headers.keySet()) {
            if (target.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidHeaderName(String name) {
        if ((name == null) || name.isEmpty() || (name.length() > 128)) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean tokenChar = (c >= '0' && c <= '9')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
            if (!tokenChar) {
                return false;
            }
        }
        return true;
    }

    private static void validateControlChars(String label, String value) {
        if (value.length() > MAX_VALUE_LENGTH) {
            throw LlmRemoteException.config(
                    LlmI18n.get("llm.remoteCfg.exceedsMaxLength", label, MAX_VALUE_LENGTH));
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c == '\r') || (c == '\n') || (c == '\0')) {
                throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.controlLineBreaks", label));
            }
        }
    }

    URI resolveEndpoint(String suffix) {
        StringBuilder url = new StringBuilder(baseUri.toString()).append(suffix);
        if (!queryParams.isEmpty()) {
            url.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                if (!first) {
                    url.append('&');
                }
                first = false;
                url.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            }
        }
        try {
            return new URI(url.toString());
        } catch (URISyntaxException ex) {
            throw LlmRemoteException.config(LlmI18n.get("llm.remoteCfg.invalidEndpointPath", url));
        }
    }

    JsonObject toPublicJson(String state) {
        JsonObject out = new JsonObject();
        out.addProperty("provider", provider.id());
        out.addProperty("baseUrl", baseUri.toString());
        out.addProperty("model", defaultModel);
        out.addProperty("keySet", apiKey != null);
        out.addProperty("authHeader", authHeader);
        out.addProperty("timeout", timeoutSeconds);
        out.addProperty("connectTimeout", connectTimeoutSeconds);
        out.addProperty("streamIdleTimeout", streamIdleTimeoutSeconds);
        out.addProperty("retries", maxRetries);
        out.addProperty("http2", http2);
        JsonArray headerNames = new JsonArray();
        for (String name : headers.keySet()) {
            headerNames.add(name);
        }
        out.add("headers", headerNames);
        JsonArray queryKeys = new JsonArray();
        for (String key : queryParams.keySet()) {
            queryKeys.add(key);
        }
        out.add("queryParams", queryKeys);
        out.addProperty("state", state);
        return out;
    }

    static JsonObject emptyPublicJson(String state) {
        JsonObject out = new JsonObject();
        out.addProperty("provider", Provider.OPENAI.id());
        out.addProperty("baseUrl", (String) null);
        out.addProperty("model", (String) null);
        out.addProperty("keySet", false);
        out.addProperty("authHeader", "Authorization");
        out.addProperty("timeout", DEFAULT_TIMEOUT_SECONDS);
        out.addProperty("connectTimeout", DEFAULT_CONNECT_TIMEOUT_SECONDS);
        out.addProperty("streamIdleTimeout", DEFAULT_TIMEOUT_SECONDS);
        out.addProperty("retries", DEFAULT_RETRIES);
        out.addProperty("http2", false);
        out.add("headers", new JsonArray());
        out.add("queryParams", new JsonArray());
        out.addProperty("state", state);
        return out;
    }

    private static boolean sameOrigin(URI a, URI b) {
        if ((a == null) || (b == null)) {
            return false;
        }
        String schemeA = a.getScheme();
        String schemeB = b.getScheme();
        String hostA = a.getHost();
        String hostB = b.getHost();
        if ((schemeA == null) || (schemeB == null) || (hostA == null) || (hostB == null)) {
            return false;
        }
        return schemeA.equalsIgnoreCase(schemeB)
                && hostA.equalsIgnoreCase(hostB)
                && (effectivePort(a) == effectivePort(b));
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port >= 0) {
            return port;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    @Override
    public String toString() {
        return "RemoteConfig[provider=" + provider.id()
                + ", baseUri=" + baseUri
                + ", defaultModel=" + defaultModel
                + ", keySet=" + (apiKey != null)
                + ", authHeader=" + authHeader
                + ", timeoutSeconds=" + timeoutSeconds
                + ", connectTimeoutSeconds=" + connectTimeoutSeconds
                + ", streamIdleTimeoutSeconds=" + streamIdleTimeoutSeconds
                + ", maxRetries=" + maxRetries
                + ", http2=" + http2
                + ", headers=" + headers.keySet()
                + ", queryParams=" + queryParams.keySet() + "]";
    }
}
