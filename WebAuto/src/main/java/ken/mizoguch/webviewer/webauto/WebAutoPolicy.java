package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.IDN;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runtime security and resource-governance policy for {@link WebAuto}, controlling allowed/blocked
 * URL schemes and hosts, loopback-only CDP enforcement, custom browser executables, password
 * redaction, step limits, and confirmation keywords.
 */
final class WebAutoPolicy {

    static final int MIN_MAX_SESSIONS = 1;
    static final int MAX_MAX_SESSIONS = 8;
    static final int DEFAULT_MAX_SESSIONS = 4;

    static final int MIN_WORKFLOW_STEPS = 1;
    static final int MAX_WORKFLOW_STEPS = 2000;
    static final int DEFAULT_WORKFLOW_STEPS = 500;

    static final int MIN_AGENT_STEPS = 1;
    static final int MAX_AGENT_STEPS = 100;
    static final int DEFAULT_AGENT_STEPS = 100;

    static final long MIN_TIMEOUT_MS = 1000L;
    static final long MAX_TIMEOUT_MS = 300_000L;
    static final long DEFAULT_TIMEOUT_MS = 15_000L;

    private static final Pattern IPV4_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^\\d+$");
    private static final Pattern NUMERIC_OR_HEX_DOTS = Pattern.compile("^(?:0[xX][0-9a-fA-F]+|0[0-7]+|\\d+)(?:\\.(?:0[xX][0-9a-fA-F]+|0[0-7]+|\\d+))*$");

    private final Object lock_ = new Object();
    private final Set<String> allowedSchemes_ = new LinkedHashSet<>(List.of("http", "https"));
    private final List<String> allowedHosts_ = new ArrayList<>();
    private final List<String> blockedHosts_ = new ArrayList<>();
    private final List<String> confirmKeywords_ = new ArrayList<>();
    private boolean allowRemoteCdp_;
    private boolean allowCustomExecutable_;
    private boolean redactPasswords_ = true;
    private int maxSessions_ = DEFAULT_MAX_SESSIONS;
    private int maxWorkflowSteps_ = DEFAULT_WORKFLOW_STEPS;
    private int maxAgentSteps_ = DEFAULT_AGENT_STEPS;
    private long defaultTimeoutMs_ = DEFAULT_TIMEOUT_MS;

    void reset() {
        synchronized (lock_) {
            allowedSchemes_.clear();
            allowedSchemes_.add("http");
            allowedSchemes_.add("https");
            allowedHosts_.clear();
            blockedHosts_.clear();
            confirmKeywords_.clear();
            allowRemoteCdp_ = false;
            allowCustomExecutable_ = false;
            redactPasswords_ = true;
            maxSessions_ = DEFAULT_MAX_SESSIONS;
            maxWorkflowSteps_ = DEFAULT_WORKFLOW_STEPS;
            maxAgentSteps_ = DEFAULT_AGENT_STEPS;
            defaultTimeoutMs_ = DEFAULT_TIMEOUT_MS;
        }
    }

    String updateFromJson(String configJson) {
        JsonObject obj = JsonUtil.parseObject(configJson, WebAutoI18n.get("webauto.ctx.policyConfig"));
        synchronized (lock_) {
            List<String> schemes = JsonUtil.optStringList(obj, "allowedSchemes");
            if (schemes != null) {
                allowedSchemes_.clear();
                for (String raw : schemes) {
                    String norm = normalizeScheme(raw);
                    if (norm != null) {
                        allowedSchemes_.add(norm);
                    }
                }
            }
            List<String> allowed = JsonUtil.optStringList(obj, "allowedHosts");
            if (allowed != null) {
                allowedHosts_.clear();
                addNormalizedPatterns(allowed, allowedHosts_);
            }
            List<String> blocked = JsonUtil.optStringList(obj, "blockedHosts");
            if (blocked != null) {
                blockedHosts_.clear();
                addNormalizedPatterns(blocked, blockedHosts_);
            }
            List<String> keywords = JsonUtil.optStringList(obj, "confirmKeywords");
            if (keywords != null) {
                confirmKeywords_.clear();
                for (String raw : keywords) {
                    String normKw = normalizeKeywordText(raw);
                    if (!normKw.isEmpty()) {
                        confirmKeywords_.add(normKw);
                    }
                }
            }
            Boolean allowRemote = JsonUtil.optBoolean(obj, "allowRemoteCdp");
            if (allowRemote != null) {
                allowRemoteCdp_ = allowRemote.booleanValue();
            }
            Boolean allowExec = JsonUtil.optBoolean(obj, "allowCustomExecutable");
            if (allowExec != null) {
                allowCustomExecutable_ = allowExec.booleanValue();
            }
            Boolean redact = JsonUtil.optBoolean(obj, "redactPasswords");
            if (redact != null) {
                redactPasswords_ = redact.booleanValue();
            }
            Integer maxSess = JsonUtil.optInt(obj, "maxSessions");
            if (maxSess != null) {
                maxSessions_ = clampInt(maxSess.intValue(), MIN_MAX_SESSIONS, MAX_MAX_SESSIONS);
            }
            Integer maxWf = JsonUtil.optInt(obj, "maxWorkflowSteps");
            if (maxWf != null) {
                maxWorkflowSteps_ = clampInt(maxWf.intValue(), MIN_WORKFLOW_STEPS, MAX_WORKFLOW_STEPS);
            }
            Integer maxAg = JsonUtil.optInt(obj, "maxAgentSteps");
            if (maxAg != null) {
                maxAgentSteps_ = clampInt(maxAg.intValue(), MIN_AGENT_STEPS, MAX_AGENT_STEPS);
            }
            Long timeoutMs = JsonUtil.optLong(obj, "defaultTimeoutMs");
            if (timeoutMs != null) {
                defaultTimeoutMs_ = clampLong(timeoutMs.longValue(), MIN_TIMEOUT_MS, MAX_TIMEOUT_MS);
            }
        }
        return toJson();
    }

    String toJson() {
        return JsonUtil.GSON.toJson(toJsonObject());
    }

    JsonObject toJsonObject() {
        synchronized (lock_) {
            JsonObject obj = new JsonObject();
            obj.add("allowedSchemes", toJsonArray(allowedSchemes_));
            obj.add("allowedHosts", toJsonArray(allowedHosts_));
            obj.add("blockedHosts", toJsonArray(blockedHosts_));
            obj.addProperty("allowRemoteCdp", allowRemoteCdp_);
            obj.addProperty("allowCustomExecutable", allowCustomExecutable_);
            obj.addProperty("redactPasswords", redactPasswords_);
            obj.addProperty("maxSessions", maxSessions_);
            obj.addProperty("maxWorkflowSteps", maxWorkflowSteps_);
            obj.addProperty("maxAgentSteps", maxAgentSteps_);
            obj.addProperty("defaultTimeoutMs", defaultTimeoutMs_);
            obj.add("confirmKeywords", toJsonArray(confirmKeywords_));
            return obj;
        }
    }

    void validateNavigationUrl(String rawUrl) {
        if ((rawUrl == null) || rawUrl.trim().isEmpty()) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.emptyUrl"));
        }
        String trimmed = rawUrl.trim();
        if ("about:blank".equalsIgnoreCase(trimmed)) {
            return;
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed), ex);
        }
        if (uri.getRawUserInfo() != null) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
        }
        String scheme = normalizeScheme(uri.getScheme());
        if (scheme == null) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
        }

        Set<String> schemes;
        List<String> allowedHosts;
        List<String> blockedHosts;
        synchronized (lock_) {
            schemes = new LinkedHashSet<>(allowedSchemes_);
            allowedHosts = new ArrayList<>(allowedHosts_);
            blockedHosts = new ArrayList<>(blockedHosts_);
        }

        if (!schemes.contains(scheme)) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.schemeBlocked", scheme));
        }
        if ("file".equals(scheme)) {
            String auth = uri.getRawAuthority();
            if (uri.isOpaque() || ((auth != null) && !auth.isEmpty() && !"localhost".equalsIgnoreCase(auth))) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
            }
            return;
        }

        String host = normalizeHost(uri.getHost());
        if (host == null) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
        }
        checkHostRules(host, allowedHosts, blockedHosts);
    }

    void validateHostOnly(String rawHost) {
        String host = normalizeHost(rawHost);
        if (host == null) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", String.valueOf(rawHost)));
        }
        List<String> allowedHosts;
        List<String> blockedHosts;
        synchronized (lock_) {
            allowedHosts = new ArrayList<>(allowedHosts_);
            blockedHosts = new ArrayList<>(blockedHosts_);
        }
        for (String blocked : blockedHosts) {
            if (hostMatches(host, blocked)) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostBlocked", host));
            }
        }
        if (!allowedHosts.isEmpty()) {
            boolean matched = false;
            for (String allowed : allowedHosts) {
                if (hostMatches(host, allowed)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostNotAllowed", host));
            }
        }
    }

    void checkHostBlockedOnly(String rawHost) {
        String host = normalizeHost(rawHost);
        if (host == null) {
            return;
        }
        List<String> blockedHosts;
        synchronized (lock_) {
            blockedHosts = new ArrayList<>(blockedHosts_);
        }
        for (String blocked : blockedHosts) {
            if (hostMatches(host, blocked)) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostBlocked", host));
            }
        }
    }

    private static void checkHostRules(String host, List<String> allowedHosts, List<String> blockedHosts) {
        for (String blocked : blockedHosts) {
            if (hostMatches(host, blocked)) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostBlocked", host));
            }
        }
        if (!allowedHosts.isEmpty()) {
            boolean matched = false;
            for (String allowed : allowedHosts) {
                if (hostMatches(host, allowed)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.hostNotAllowed", host));
            }
        }
    }

    URI validateCdpUrl(String rawCdpUrl) {
        if ((rawCdpUrl == null) || rawCdpUrl.trim().isEmpty()) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.emptyUrl"));
        }
        String trimmed = rawCdpUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed), ex);
        }
        if ((uri.getRawUserInfo() != null) || (uri.getRawFragment() != null)) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
        }
        String scheme = normalizeScheme(uri.getScheme());
        if ((scheme == null)
                || (!"http".equals(scheme) && !"https".equals(scheme)
                        && !"ws".equals(scheme) && !"wss".equals(scheme))) {
            throw new WebAutoException("policy",
                    WebAutoI18n.get("webauto.policy.schemeBlocked", String.valueOf(scheme)));
        }
        String host = normalizeHost(uri.getHost());
        if (host == null) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.invalidUrl", trimmed));
        }
        boolean allowRemote;
        synchronized (lock_) {
            allowRemote = allowRemoteCdp_;
        }
        if (!allowRemote && !isLoopbackHost(host)) {
            throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.remoteCdpBlocked", trimmed));
        }
        return uri;
    }

    String matchesConfirmKeyword(String... values) {
        List<String> keywords;
        synchronized (lock_) {
            if (confirmKeywords_.isEmpty()) {
                return null;
            }
            keywords = new ArrayList<>(confirmKeywords_);
        }
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if ((value == null) || value.isEmpty()) {
                continue;
            }
            String lower = normalizeKeywordText(value);
            if (lower.isEmpty()) {
                continue;
            }
            for (String keyword : keywords) {
                if (lower.contains(keyword)) {
                    return keyword;
                }
            }
        }
        return null;
    }

    boolean allowCustomExecutable() {
        synchronized (lock_) {
            return allowCustomExecutable_;
        }
    }

    boolean redactPasswords() {
        synchronized (lock_) {
            return redactPasswords_;
        }
    }

    int maxSessions() {
        synchronized (lock_) {
            return maxSessions_;
        }
    }

    int maxWorkflowSteps() {
        synchronized (lock_) {
            return maxWorkflowSteps_;
        }
    }

    int maxAgentSteps() {
        synchronized (lock_) {
            return maxAgentSteps_;
        }
    }

    long defaultTimeoutMs() {
        synchronized (lock_) {
            return defaultTimeoutMs_;
        }
    }

    static boolean hostMatches(String host, String pattern) {
        if ((host == null) || (pattern == null) || pattern.isEmpty()) {
            return false;
        }
        if (pattern.startsWith("*.")) {
            String suffix = pattern.substring(2);
            return !suffix.isEmpty() && host.endsWith("." + suffix);
        }
        return host.equals(pattern);
    }

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    static boolean isLoopbackHost(String rawHost) {
        return isLoopbackHost(rawHost, InetAddress::getAllByName);
    }

    static boolean isLoopbackHost(String rawHost, HostResolver resolver) {
        String normalizedHost = normalizeHost(rawHost);
        if ((normalizedHost == null) || normalizedHost.isEmpty()) {
            return false;
        }
        if ("localhost".equals(normalizedHost)) {
            return true;
        }
        if (IPV4_PATTERN.matcher(normalizedHost).matches() || normalizedHost.contains(":")) {
            try {
                InetAddress addr = InetAddress.getByName(normalizedHost);
                return addr.isLoopbackAddress();
            } catch (UnknownHostException ex) {
                return false;
            }
        }
        if (normalizedHost.endsWith(".localhost")) {
            if (resolver == null) {
                return false;
            }
            try {
                InetAddress[] addrs = resolver.resolve(normalizedHost);
                if ((addrs == null) || (addrs.length == 0)) {
                    return false;
                }
                for (InetAddress addr : addrs) {
                    if ((addr == null) || !addr.isLoopbackAddress()) {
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

    static String normalizeHostForLookup(String raw) {
        return normalizeHost(raw);
    }

    private static String normalizeKeywordText(String raw) {
        if (raw == null) {
            return "";
        }
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(nfkc.length());
        for (int i = 0; i < nfkc.length(); i++) {
            int cp = nfkc.codePointAt(i);
            if (Character.isSupplementaryCodePoint(cp)) {
                i++;
            }
            if (Character.getType(cp) != Character.FORMAT) {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString().trim().toLowerCase(Locale.ROOT);
    }

    private static void addNormalizedPatterns(List<String> source, List<String> target) {
        for (String raw : source) {
            String norm = normalizeHostPattern(raw);
            if (norm != null) {
                target.add(norm);
            }
        }
    }

    private static String normalizeScheme(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (norm.endsWith(":")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return norm.isEmpty() ? null : norm;
    }

    private static String normalizeHostPattern(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        while (norm.endsWith(".")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        if (norm.startsWith("*.")) {
            String rest = normalizeHost(norm.substring(2));
            return (rest != null) ? ("*." + rest) : null;
        }
        return normalizeHost(norm);
    }

    private static String normalizeHost(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim();
        if (norm.startsWith("[") && norm.endsWith("]") && (norm.length() > 2)) {
            norm = norm.substring(1, norm.length() - 1);
        }
        while (norm.endsWith(".")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        if (norm.isEmpty() || norm.contains("*")) {
            return null;
        }
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if ((c <= 0x20) || Character.isWhitespace(c)) {
                return null;
            }
        }
        if (norm.contains(":")) {
            try {
                InetAddress addr = InetAddress.getByName(norm);
                return addr.getHostAddress().toLowerCase(Locale.ROOT);
            } catch (UnknownHostException ex) {
                return null;
            }
        }
        String ascii;
        try {
            ascii = IDN.toASCII(norm, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        if (ascii.isEmpty() || ascii.contains("*")) {
            return null;
        }
        if (DIGITS_ONLY.matcher(ascii).matches() || isNonCanonicalNumericIpv4(ascii)) {
            return null;
        }
        return ascii;
    }

    private static boolean isNonCanonicalNumericIpv4(String host) {
        if (!NUMERIC_OR_HEX_DOTS.matcher(host).matches()) {
            return false;
        }
        if (!IPV4_PATTERN.matcher(host).matches()) {
            return true;
        }
        for (String octet : host.split("\\.")) {
            if ((octet.length() > 1) && octet.startsWith("0")) {
                return true;
            }
            try {
                int v = Integer.parseInt(octet);
                if ((v < 0) || (v > 255)) {
                    return true;
                }
            } catch (NumberFormatException ex) {
                return true;
            }
        }
        return false;
    }

    private static JsonArray toJsonArray(Iterable<String> items) {
        JsonArray arr = new JsonArray();
        for (String item : items) {
            arr.add(item);
        }
        return arr;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clampLong(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
