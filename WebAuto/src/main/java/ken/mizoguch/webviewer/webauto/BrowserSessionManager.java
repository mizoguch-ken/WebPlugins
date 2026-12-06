package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 * Manages active isolated browser sessions across both {@code "webview"} and {@code "cdp"}
 * backends, enforcing policy checks, sandboxed file paths, and unified page actions.
 */
final class BrowserSessionManager {

    @FunctionalInterface
    interface BackendFactory {
        BrowserBackend create(
                BrowserBackend.SessionConfig config,
                WebAutoPolicy policy,
                long timeoutMs,
                CancellationToken cancel);
    }

    static final int DEFAULT_WIDTH = 1280;
    static final int DEFAULT_HEIGHT = 800;
    static final int DEFAULT_SNAPSHOT_ELEMENTS = 120;
    static final int DEFAULT_SNAPSHOT_TEXT_CHARS = 6000;
    private static final Pattern SESSION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");

    private final WebViewerPlugin host_;
    private final WebAutoPolicy policy_;
    private final Supplier<Path> webPathSupplier_;
    private final BackendFactory backendFactory_;
    private final Consumer<String> onEmergencyStop_;
    private final Object lock_ = new Object();
    private final Map<String, BrowserBackend> sessions_ = new LinkedHashMap<>();
    private final Set<String> pendingSessions_ = new LinkedHashSet<>();
    private final AtomicLong nextSessionSeq_ = new AtomicLong(1L);

    private volatile String theme_ = "light";
    private volatile Locale locale_ = Locale.ENGLISH;

    BrowserSessionManager(
            WebViewerPlugin host,
            WebAutoPolicy policy,
            Supplier<Path> webPathSupplier,
            BackendFactory customFactory,
            Consumer<String> onEmergencyStop) {
        host_ = host;
        policy_ = policy;
        webPathSupplier_ = webPathSupplier;
        onEmergencyStop_ = onEmergencyStop;
        backendFactory_ = (customFactory != null) ? customFactory : this::createDefaultBackend;
    }

    JsonObject createSession(String configJson, CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();

        JsonObject cfgObj = ((configJson == null) || configJson.trim().isEmpty())
                ? new JsonObject()
                : JsonUtil.parseObject(configJson, WebAutoI18n.get("webauto.ctx.sessionConfig"));

        String engine = JsonUtil.optString(cfgObj, "engine", "webview").trim().toLowerCase(Locale.ROOT);
        if (!"webview".equals(engine) && !"cdp".equals(engine)) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.session.unsupportedEngine", engine));
        }

        String requestedId = JsonUtil.optString(cfgObj, "id");
        if (requestedId == null) {
            requestedId = JsonUtil.optString(cfgObj, "sessionId");
        }
        String sessionId = ((requestedId != null) && !requestedId.isBlank())
                ? requestedId.trim()
                : ("session-" + nextSessionSeq_.getAndIncrement());
        if (!SESSION_ID_PATTERN.matcher(sessionId).matches()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.session.invalidId", sessionId));
        }

        boolean visible = JsonUtil.optBoolean(cfgObj, "visible", true);
        int width = Math.clamp(JsonUtil.optInt(cfgObj, "width", DEFAULT_WIDTH), 320, 4096);
        int height = Math.clamp(JsonUtil.optInt(cfgObj, "height", DEFAULT_HEIGHT), 240, 4096);
        String cdpUrl = JsonUtil.optString(cfgObj, "cdpUrl");
        String executablePath = JsonUtil.optString(cfgObj, "executablePath");
        String rawProfileDir = JsonUtil.optString(cfgObj, "profileDir");
        Path profileDir = null;
        if ((rawProfileDir != null) && !rawProfileDir.isBlank()) {
            profileDir = requireSandboxWritePath(rawProfileDir, true);
        }
        boolean autoDismissDialogs = JsonUtil.optBoolean(cfgObj, "autoDismissDialogs", true);
        String userAgent = JsonUtil.optString(cfgObj, "userAgent");
        long timeoutMs = effectiveTimeout(JsonUtil.optLong(cfgObj, "timeoutMs"));
        String initialUrl = JsonUtil.optString(cfgObj, "url");
        if ((initialUrl != null) && !initialUrl.isBlank()) {
            policy_.validateNavigationUrl(initialUrl);
        }

        synchronized (lock_) {
            if (sessions_.containsKey(sessionId) || pendingSessions_.contains(sessionId)) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.session.alreadyExists", sessionId));
            }
            if ((sessions_.size() + pendingSessions_.size()) >= policy_.maxSessions()) {
                throw new WebAutoException("policy",
                        WebAutoI18n.get("webauto.policy.maxSessionsReached", policy_.maxSessions()));
            }
            pendingSessions_.add(sessionId);
        }

        BrowserBackend.SessionConfig config = new BrowserBackend.SessionConfig(
                engine, sessionId, visible, width, height, cdpUrl, executablePath,
                profileDir, autoDismissDialogs, userAgent);

        BrowserBackend backend = null;
        boolean registered = false;
        try {
            backend = backendFactory_.create(config, policy_, timeoutMs, token);
            backend.applyTheme(theme_);
            backend.updateLocale(locale_);
            synchronized (lock_) {
                if (sessions_.containsKey(sessionId)) {
                    throw new WebAutoException("validation",
                            WebAutoI18n.get("webauto.session.alreadyExists", sessionId));
                }
                if (sessions_.size() >= policy_.maxSessions()) {
                    throw new WebAutoException("policy",
                            WebAutoI18n.get("webauto.policy.maxSessionsReached", policy_.maxSessions()));
                }
                sessions_.put(sessionId, backend);
                pendingSessions_.remove(sessionId);
                registered = true;
            }
            if ((initialUrl != null) && !initialUrl.isBlank()) {
                backend.navigate(initialUrl.trim(), timeoutMs, token);
            }
            return sessionSummary(backend, timeoutMs, token);
        } catch (RuntimeException ex) {
            if (registered && (backend != null)) {
                synchronized (lock_) {
                    sessions_.remove(sessionId, backend);
                }
            }
            if (backend != null) {
                try {
                    backend.close();
                } catch (RuntimeException ignored) {
                }
            }
            throw ex;
        } finally {
            synchronized (lock_) {
                pendingSessions_.remove(sessionId);
            }
        }
    }

    boolean closeSession(String sessionId) {
        if ((sessionId == null) || sessionId.isBlank()) {
            return false;
        }
        BrowserBackend removed;
        synchronized (lock_) {
            removed = sessions_.remove(sessionId.trim());
        }
        if (removed == null) {
            return false;
        }
        try {
            removed.close();
        } catch (RuntimeException ignored) {
        }
        return true;
    }

    int closeAll() {
        List<BrowserBackend> snapshot;
        synchronized (lock_) {
            snapshot = new ArrayList<>(sessions_.values());
            sessions_.clear();
        }
        for (BrowserBackend backend : snapshot) {
            try {
                backend.close();
            } catch (RuntimeException ignored) {
            }
        }
        return snapshot.size();
    }

    JsonArray listSessionsJson() {
        List<BrowserBackend> snapshot;
        synchronized (lock_) {
            snapshot = new ArrayList<>(sessions_.values());
        }
        JsonArray arr = new JsonArray();
        for (BrowserBackend backend : snapshot) {
            JsonObject obj = new JsonObject();
            obj.addProperty("sessionId", backend.sessionId());
            obj.addProperty("engine", backend.engine());
            obj.addProperty("visible", backend.visible());
            arr.add(obj);
        }
        return arr;
    }

    JsonObject sessionInfo(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        return sessionSummary(backend, effectiveTimeout(timeoutMs), cancel);
    }

    boolean showSession(String sessionId) {
        BrowserBackend backend = getSession(sessionId);
        if (backend == null) {
            return false;
        }
        backend.show();
        return true;
    }

    boolean hideSession(String sessionId) {
        BrowserBackend backend = getSession(sessionId);
        if (backend == null) {
            return false;
        }
        backend.hide();
        return true;
    }

    void applyTheme(String theme) {
        theme_ = (theme != null) ? theme : "light";
        List<BrowserBackend> snapshot;
        synchronized (lock_) {
            snapshot = new ArrayList<>(sessions_.values());
        }
        for (BrowserBackend backend : snapshot) {
            backend.applyTheme(theme_);
        }
    }

    void updateLocale(Locale locale) {
        locale_ = (locale != null) ? locale : Locale.ENGLISH;
        List<BrowserBackend> snapshot;
        synchronized (lock_) {
            snapshot = new ArrayList<>(sessions_.values());
        }
        for (BrowserBackend backend : snapshot) {
            backend.updateLocale(locale_);
        }
    }

    JsonObject navigate(String sessionId, String url, long timeoutMs, CancellationToken cancel) {
        policy_.validateNavigationUrl(url);
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.navigate(url.trim(), eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject back(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.back(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject forward(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.forward(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject reload(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.reload(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject snapshot(
            String sessionId, int maxElements, int maxTextChars, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        int clampedEls = Math.clamp((maxElements > 0) ? maxElements : DEFAULT_SNAPSHOT_ELEMENTS, 1, 500);
        int clampedTxt = Math.clamp((maxTextChars > 0) ? maxTextChars : DEFAULT_SNAPSHOT_TEXT_CHARS, 100, 50_000);
        return backend.evaluateJson(
                WebAutoDomScript.snapshotScript(clampedEls, clampedTxt, policy_.redactPasswords()),
                effectiveTimeout(timeoutMs),
                cancel);
    }

    byte[] captureScreenshotPng(String sessionId, boolean fullPage, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        return backend.captureScreenshotPng(fullPage, effectiveTimeout(timeoutMs), cancel);
    }

    JsonObject screenshot(
            String sessionId,
            boolean fullPage,
            String savePath,
            Boolean includeDataUrl,
            long timeoutMs,
            CancellationToken cancel) {
        byte[] png = captureScreenshotPng(sessionId, fullPage, timeoutMs, cancel);
        Path savedFile = null;
        if ((savePath != null) && !savePath.isBlank()) {
            savedFile = requireSandboxWritePath(savePath, false);
            try {
                Path parent = savedFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(savedFile, png);
            } catch (IOException ex) {
                throw new WebAutoException("io", ex.getMessage(), ex);
            }
        }
        boolean emitDataUrl = (includeDataUrl != null)
                ? includeDataUrl.booleanValue()
                : (savedFile == null);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("mimeType", "image/png");
        out.addProperty("byteLength", png.length);
        if (savedFile != null) {
            out.addProperty("savedPath", savedFile.toString());
        }
        if (emitDataUrl) {
            String b64 = Base64.getEncoder().encodeToString(png);
            out.addProperty("base64", b64);
            out.addProperty("dataUrl", "data:image/png;base64," + b64);
        }
        return out;
    }

    JsonObject click(String sessionId, String target, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        boolean nativeMouse = backend.supportsNativeMouseClick();
        JsonObject prep = backend.evaluateJson(WebAutoDomScript.clickScript(target, !nativeMouse), eff, cancel);
        checkDomResult(prep, target);

        if (nativeMouse) {
            JsonObject rect = JsonUtil.optObject(prep, "rect");
            int w = (rect != null) ? JsonUtil.optInt(rect, "w", 0) : 0;
            int h = (rect != null) ? JsonUtil.optInt(rect, "h", 0) : 0;
            if ((w > 0) && (h > 0)) {
                double x = JsonUtil.optInt(rect, "x", 0);
                double y = JsonUtil.optInt(rect, "y", 0);
                backend.clickPoint(x, y, eff, cancel);
            } else {
                JsonObject domFallback = backend.evaluateJson(WebAutoDomScript.clickScript(target, true), eff, cancel);
                checkDomResult(domFallback, target);
            }
        }
        prep.addProperty("clicked", true);
        return prep;
    }

    JsonObject type(
            String sessionId,
            String target,
            String text,
            boolean clear,
            boolean submit,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.typeScript(target, text, clear, submit), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject select(String sessionId, String target, String value, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.selectScript(target, value), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject check(String sessionId, String target, boolean checked, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.checkScript(target, checked), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject press(String sessionId, String key, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        if (backend.supportsNativeKeyPress()) {
            backend.pressKey(key, eff, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("key", (key != null) ? key : "");
            return out;
        }
        JsonObject res = backend.evaluateJson(WebAutoDomScript.pressKeyScript(key), eff, cancel);
        checkDomResult(res, key);
        return res;
    }

    JsonObject scroll(
            String sessionId,
            String direction,
            int amount,
            String target,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        int safeAmount = Math.clamp(amount, 10, 50_000);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.scrollScript(direction, safeAmount, target), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject waitFor(String sessionId, JsonObject condition, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        long eff = effectiveTimeout(timeoutMs);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(eff);

        while (true) {
            token.checkCancelled();
            JsonObject check = backend.evaluateJson(WebAutoDomScript.conditionScript(condition), Math.min(eff, 5000L), token);
            if (!JsonUtil.optBoolean(check, "ok", true)) {
                throw new WebAutoException("dom",
                        WebAutoI18n.get("webauto.dom.evalFailed", JsonUtil.optString(check, "error", "")));
            }
            if (JsonUtil.optBoolean(check, "matched", false)) {
                return check;
            }
            if (System.nanoTime() >= deadline) {
                throw new WebAutoException("timeout", WebAutoI18n.get("webauto.dom.waitTimeout", eff));
            }
            token.awaitMillis(150L);
        }
    }

    boolean matchesCondition(String sessionId, JsonObject condition, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject check = backend.evaluateJson(
                WebAutoDomScript.conditionScript(condition), effectiveTimeout(timeoutMs), cancel);
        return JsonUtil.optBoolean(check, "matched", false);
    }

    JsonElement extract(String sessionId, JsonElement schema, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.extractScript(schema, policy_.redactPasswords()),
                effectiveTimeout(timeoutMs),
                cancel);
        checkDomResult(res, "extract");
        return res.get("value");
    }

    JsonObject inspectTarget(String sessionId, String target, long timeoutMs, CancellationToken cancel) {
        if ((target == null) || target.isBlank()) {
            return new JsonObject();
        }
        try {
            BrowserBackend backend = requireSession(sessionId);
            return backend.evaluateJson(
                    WebAutoDomScript.inspectTargetScript(target),
                    Math.min(effectiveTimeout(timeoutMs), 3000L),
                    cancel);
        } catch (WebAutoException ex) {
            if ("cancelled".equals(ex.code())) {
                throw ex;
            }
            return new JsonObject();
        } catch (RuntimeException ex) {
            return new JsonObject();
        }
    }

    JsonElement eval(String sessionId, String script, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.evalScript(script), effectiveTimeout(timeoutMs), cancel);
        if (!JsonUtil.optBoolean(res, "ok", false)) {
            throw new WebAutoException("dom",
                    WebAutoI18n.get("webauto.dom.evalFailed", JsonUtil.optString(res, "error", "")));
        }
        return res.get("value");
    }

    JsonObject uploadFile(String sessionId, String target, String localPath, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        Path resolved = requireSandboxPath(localPath);
        if (!Files.isRegularFile(resolved)) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.sandbox.notRegularFile", "uploadFile", resolved.getFileName()));
        }
        backend.uploadFile(target, resolved, effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("target", target);
        out.addProperty("file", resolved.toString());
        return out;
    }

    JsonArray cookies(String sessionId, long timeoutMs, CancellationToken cancel) {
        return requireSession(sessionId).getCookiesJson(effectiveTimeout(timeoutMs), cancel);
    }

    void clearCookies(String sessionId, long timeoutMs, CancellationToken cancel) {
        requireSession(sessionId).clearCookies(effectiveTimeout(timeoutMs), cancel);
    }

    void setViewport(String sessionId, int width, int height, long timeoutMs, CancellationToken cancel) {
        requireSession(sessionId).setViewport(width, height, effectiveTimeout(timeoutMs), cancel);
    }

    Path requireSandboxPath(String userPath) {
        Path root = (webPathSupplier_ != null) ? webPathSupplier_.get() : null;
        try {
            return SandboxPath.require(root, root, userPath);
        } catch (IOException ex) {
            throw new WebAutoException("path", WebAutoI18n.get("webauto.path.incorrect", userPath), ex);
        }
    }

    Path requireSandboxWritePath(String userPath, boolean rejectRoot) {
        Path resolved = requireSandboxPath(userPath);
        Path root = (webPathSupplier_ != null) ? webPathSupplier_.get() : null;
        if (root != null) {
            try {
                Path normRoot = root.toAbsolutePath().normalize();
                if (Files.exists(normRoot)) {
                    normRoot = normRoot.toRealPath();
                }
                Path pluginsDir = normRoot.resolve("plugins").normalize();
                if (rejectRoot && resolved.equals(normRoot)) {
                    throw new WebAutoException("path", WebAutoI18n.get("webauto.path.incorrect", userPath));
                }
                if (resolved.equals(pluginsDir) || resolved.startsWith(pluginsDir)) {
                    throw new WebAutoException("path", WebAutoI18n.get("webauto.path.incorrect", userPath));
                }
            } catch (IOException ex) {
                throw new WebAutoException("path", WebAutoI18n.get("webauto.path.incorrect", userPath), ex);
            }
        }
        return resolved;
    }

    BrowserBackend requireSession(String sessionId) {
        BrowserBackend backend = getSession(sessionId);
        if (backend == null) {
            throw new WebAutoException("not_found", WebAutoI18n.get("webauto.session.notFound", sessionId));
        }
        return backend;
    }

    private BrowserBackend getSession(String sessionId) {
        if ((sessionId == null) || sessionId.isBlank()) {
            return null;
        }
        synchronized (lock_) {
            return sessions_.get(sessionId.trim());
        }
    }

    private BrowserBackend createDefaultBackend(
            BrowserBackend.SessionConfig config,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel) {
        if ("cdp".equals(config.engine())) {
            return new CdpBackend(config, policy, timeoutMs, cancel);
        }
        return new WebViewBackend(host_, config, policy, timeoutMs, cancel, () -> {
            if (onEmergencyStop_ != null) {
                onEmergencyStop_.accept(config.sessionId());
            }
        });
    }

    private JsonObject sessionSummary(BrowserBackend backend, long timeoutMs, CancellationToken cancel) {
        BrowserBackend.PageInfo info = backend.pageInfo(timeoutMs, cancel);
        JsonObject out = new JsonObject();
        out.addProperty("sessionId", backend.sessionId());
        out.addProperty("engine", backend.engine());
        out.addProperty("visible", backend.visible());
        out.addProperty("url", info.url());
        out.addProperty("title", info.title());
        out.addProperty("readyState", info.readyState());
        return out;
    }

    private JsonObject pageStatusPayload(BrowserBackend backend, long timeoutMs, CancellationToken cancel) {
        JsonObject obj = backend.pageInfo(timeoutMs, cancel).toJsonObject();
        obj.addProperty("ok", true);
        return obj;
    }

    private long effectiveTimeout(Long requestedTimeoutMs) {
        if ((requestedTimeoutMs != null) && (requestedTimeoutMs.longValue() > 0L)) {
            return Math.clamp(requestedTimeoutMs.longValue(),
                    WebAutoPolicy.MIN_TIMEOUT_MS, WebAutoPolicy.MAX_TIMEOUT_MS);
        }
        return policy_.defaultTimeoutMs();
    }

    private long effectiveTimeout(long requestedTimeoutMs) {
        if (requestedTimeoutMs > 0L) {
            return Math.clamp(requestedTimeoutMs, WebAutoPolicy.MIN_TIMEOUT_MS, WebAutoPolicy.MAX_TIMEOUT_MS);
        }
        return policy_.defaultTimeoutMs();
    }

    private static void checkDomResult(JsonObject result, String target) {
        if (!JsonUtil.optBoolean(result, "ok", false)) {
            String errCode = JsonUtil.optString(result, "error", "dom");
            if ("not_found".equals(errCode)) {
                throw new WebAutoException("not_found", WebAutoI18n.get("webauto.dom.elementNotFound", target));
            }
            throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.evalFailed", errCode));
        }
    }
}
