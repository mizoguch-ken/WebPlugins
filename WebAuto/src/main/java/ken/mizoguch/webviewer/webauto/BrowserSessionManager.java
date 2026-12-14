package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import ken.mizoguch.webviewer.plugin.WebAutoDebugBridge;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 * Manages active isolated browser sessions across both {@code "webview"} and {@code "cdp"}
 * backends, enforcing policy checks, sandboxed file paths, frame context, and unified page actions.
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
    private final Consumer<String> onOpenDevTools_;
    private final Object lock_ = new Object();
    private final Map<String, BrowserBackend> sessions_ = new LinkedHashMap<>();
    private final Set<String> pendingSessions_ = new LinkedHashSet<>();
    private final ConcurrentHashMap<String, List<String>> activeFrames_ = new ConcurrentHashMap<>();
    private final AtomicLong nextSessionSeq_ = new AtomicLong(1L);

    private volatile String theme_ = "light";
    private volatile Locale locale_ = Locale.ENGLISH;

    BrowserSessionManager(
            WebViewerPlugin host,
            WebAutoPolicy policy,
            Supplier<Path> webPathSupplier,
            BackendFactory customFactory,
            Consumer<String> onEmergencyStop) {
        this(host, policy, webPathSupplier, customFactory, onEmergencyStop, null);
    }

    BrowserSessionManager(
            WebViewerPlugin host,
            WebAutoPolicy policy,
            Supplier<Path> webPathSupplier,
            BackendFactory customFactory,
            Consumer<String> onEmergencyStop,
            Consumer<String> onOpenDevTools) {
        host_ = host;
        policy_ = policy;
        webPathSupplier_ = webPathSupplier;
        onEmergencyStop_ = onEmergencyStop;
        onOpenDevTools_ = onOpenDevTools;
        backendFactory_ = (customFactory != null) ? customFactory : this::createDefaultBackend;
    }

    JsonObject createSession(JsonObject configObj, CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();

        JsonObject cfgObj = (configObj != null) ? configObj : new JsonObject();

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
        String rawDownloadDir = JsonUtil.optString(cfgObj, "downloadDir");
        Path downloadDir = null;
        if ((rawDownloadDir != null) && !rawDownloadDir.isBlank()) {
            downloadDir = requireSandboxWritePath(rawDownloadDir, true);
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
                profileDir, autoDismissDialogs, userAgent, downloadDir);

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
        String trimmed = sessionId.trim();
        activeFrames_.remove(trimmed);
        BrowserBackend removed;
        synchronized (lock_) {
            removed = sessions_.remove(trimmed);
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
        activeFrames_.clear();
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
        clearActiveFrame(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.navigate(url.trim(), eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject back(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        clearActiveFrame(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.back(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject forward(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        clearActiveFrame(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.forward(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject reload(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        clearActiveFrame(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        backend.reload(eff, cancel);
        return pageStatusPayload(backend, eff, cancel);
    }

    JsonObject frames(String sessionId, long timeoutMs, CancellationToken cancel) {
        return frames(sessionId, null, timeoutMs, cancel);
    }

    JsonObject frames(String sessionId, String overrideFrame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, overrideFrame);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.framesScript(fp), effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, overrideFrame);
        return res;
    }

    JsonObject switchFrame(String sessionId, String frameTarget, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        String normId = (sessionId != null) ? sessionId.trim() : "";
        List<String> current = activeFrames_.getOrDefault(normId, List.of());
        List<String> next = computeNextFramePath(current, frameTarget);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.verifyFrameScript(next), effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, frameTarget);
        if (next.isEmpty()) {
            activeFrames_.remove(normId);
        } else {
            activeFrames_.put(normId, List.copyOf(next));
        }
        JsonArray pathArr = new JsonArray();
        for (String item : next) {
            pathArr.add(item);
        }
        res.add("framePath", pathArr);
        return res;
    }

    JsonObject snapshot(
            String sessionId, int maxElements, int maxTextChars, long timeoutMs, CancellationToken cancel) {
        return snapshot(sessionId, maxElements, maxTextChars, null, timeoutMs, cancel);
    }

    JsonObject snapshot(
            String sessionId, int maxElements, int maxTextChars, String frame,
            long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        int clampedEls = Math.clamp((maxElements > 0) ? maxElements : DEFAULT_SNAPSHOT_ELEMENTS, 1, 500);
        int clampedTxt = Math.clamp((maxTextChars > 0) ? maxTextChars : DEFAULT_SNAPSHOT_TEXT_CHARS, 100, 50_000);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.snapshotScript(fp, clampedEls, clampedTxt, policy_.redactPasswords()),
                effectiveTimeout(timeoutMs),
                cancel);
        if (res.has("error")) {
            checkDomResult(res, frame);
        }
        return res;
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
        return screenshot(sessionId, fullPage, null, null, savePath, includeDataUrl, timeoutMs, cancel);
    }

    JsonObject screenshot(
            String sessionId,
            boolean fullPage,
            String target,
            String frame,
            String savePath,
            Boolean includeDataUrl,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        byte[] png;
        if ((target != null) && !target.isBlank()) {
            List<String> fp = resolveFramePath(sessionId, frame);
            JsonObject rectRes = backend.evaluateJson(
                    WebAutoDomScript.elementRectScript(fp, target), eff, cancel);
            checkDomResult(rectRes, target);
            JsonObject rect = JsonUtil.optObject(rectRes, "rect");
            if (rect == null) {
                throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.elementNotFound", target));
            }
            double x = rect.get("left").getAsDouble();
            double y = rect.get("top").getAsDouble();
            double w = rect.get("width").getAsDouble();
            double h = rect.get("height").getAsDouble();
            png = backend.captureElementScreenshotPng(x, y, w, h, eff, cancel);
        } else {
            png = backend.captureScreenshotPng(fullPage, eff, cancel);
        }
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
        return click(sessionId, target, "left", 1, List.of(), null, timeoutMs, cancel);
    }

    JsonObject click(
            String sessionId,
            String target,
            String button,
            int clickCount,
            List<String> modifiers,
            String frame,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        String normButton = ((button == null) || button.isBlank()) ? "left" : button.trim().toLowerCase(Locale.ROOT);
        int safeCount = Math.clamp(clickCount, 1, 3);
        List<String> safeMods = (modifiers != null) ? modifiers : List.of();
        boolean nativeMouse = backend.supportsNativeMouseClick();
        JsonObject prep = backend.evaluateJson(
                WebAutoDomScript.clickScript(fp, target, !nativeMouse, normButton, safeCount, safeMods), eff, cancel);
        checkDomResult(prep, target);

        if (nativeMouse) {
            JsonObject rect = JsonUtil.optObject(prep, "rect");
            int w = (rect != null) ? JsonUtil.optInt(rect, "w", 0) : 0;
            int h = (rect != null) ? JsonUtil.optInt(rect, "h", 0) : 0;
            if ((w > 0) && (h > 0)) {
                double x = JsonUtil.optInt(rect, "x", 0);
                double y = JsonUtil.optInt(rect, "y", 0);
                int modMask = toCdpModifierMask(safeMods);
                backend.clickPoint(x, y, normButton, safeCount, modMask, eff, cancel);
            } else {
                JsonObject domFallback = backend.evaluateJson(
                        WebAutoDomScript.clickScript(fp, target, true, normButton, safeCount, safeMods), eff, cancel);
                checkDomResult(domFallback, target);
            }
        }
        prep.addProperty("clicked", true);
        return prep;
    }

    JsonObject hover(String sessionId, String target, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        boolean nativeMouse = backend.supportsNativeMouseClick();
        JsonObject prep = backend.evaluateJson(WebAutoDomScript.hoverScript(fp, target, !nativeMouse), eff, cancel);
        checkDomResult(prep, target);
        if (nativeMouse) {
            JsonObject rect = JsonUtil.optObject(prep, "rect");
            int w = (rect != null) ? JsonUtil.optInt(rect, "w", 0) : 0;
            int h = (rect != null) ? JsonUtil.optInt(rect, "h", 0) : 0;
            if ((w > 0) && (h > 0)) {
                backend.hoverPoint(JsonUtil.optInt(rect, "x", 0), JsonUtil.optInt(rect, "y", 0), eff, cancel);
            } else {
                JsonObject domFallback = backend.evaluateJson(WebAutoDomScript.hoverScript(fp, target, true), eff, cancel);
                checkDomResult(domFallback, target);
            }
        }
        prep.addProperty("hovered", true);
        return prep;
    }

    JsonObject dragAndDrop(
            String sessionId, String source, String target, int steps, String frame,
            long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        boolean nativeMouse = backend.supportsNativeMouseClick();
        JsonObject prep = backend.evaluateJson(
                WebAutoDomScript.dragAndDropScript(fp, source, target, !nativeMouse), eff, cancel);
        checkDomResult(prep, source + " -> " + target);
        if (nativeMouse) {
            JsonObject from = JsonUtil.optObject(prep, "from");
            JsonObject to = JsonUtil.optObject(prep, "to");
            if ((from != null) && (to != null)
                    && (JsonUtil.optInt(from, "w", 0) > 0) && (JsonUtil.optInt(from, "h", 0) > 0)
                    && (JsonUtil.optInt(to, "w", 0) > 0) && (JsonUtil.optInt(to, "h", 0) > 0)) {
                backend.dragPoints(
                        JsonUtil.optInt(from, "x", 0), JsonUtil.optInt(from, "y", 0),
                        JsonUtil.optInt(to, "x", 0), JsonUtil.optInt(to, "y", 0),
                        steps, eff, cancel);
            } else {
                JsonObject domFallback = backend.evaluateJson(
                        WebAutoDomScript.dragAndDropScript(fp, source, target, true), eff, cancel);
                checkDomResult(domFallback, source + " -> " + target);
            }
        }
        prep.addProperty("dragged", true);
        return prep;
    }

    JsonObject focus(String sessionId, String target, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.focusScript(fp, target), effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject clear(String sessionId, String target, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.clearScript(fp, target), effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject type(
            String sessionId,
            String target,
            String text,
            boolean clear,
            boolean submit,
            long timeoutMs,
            CancellationToken cancel) {
        return type(sessionId, target, text, clear, submit, 0L, null, timeoutMs, cancel);
    }

    JsonObject type(
            String sessionId,
            String target,
            String text,
            boolean clear,
            boolean submit,
            long delayMs,
            String frame,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        String safeText = (text != null) ? text : "";
        if (delayMs > 0L) {
            CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
            long stepDelay = Math.clamp(delayMs, 0L, 2000L);
            JsonObject prep = backend.evaluateJson(
                    WebAutoDomScript.typePrepareScript(fp, target, clear), eff, token);
            checkDomResult(prep, target);
            if (backend.supportsNativeKeyPress()) {
                backend.typeTextNative(safeText, stepDelay, eff, token);
            } else {
                int i = 0;
                int len = safeText.length();
                while (i < len) {
                    token.checkCancelled();
                    int cp = safeText.codePointAt(i);
                    i += Character.charCount(cp);
                    String ch = new String(Character.toChars(cp));
                    JsonObject appendRes = backend.evaluateJson(
                            WebAutoDomScript.typeAppendCharScript(fp, target, ch), eff, token);
                    checkDomResult(appendRes, target);
                    if (i < len) {
                        token.awaitMillis(stepDelay);
                    }
                }
            }
            if (submit) {
                JsonObject subRes = backend.evaluateJson(
                        WebAutoDomScript.submitFocusedElementScript(fp, target), eff, token);
                checkDomResult(subRes, target);
            }
            prep.addProperty("typedLength", safeText.length());
            prep.addProperty("delayMs", stepDelay);
            return prep;
        }
        JsonObject res = backend.evaluateJson(WebAutoDomScript.typeScript(fp, target, safeText, clear, submit), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject select(String sessionId, String target, String value, long timeoutMs, CancellationToken cancel) {
        return select(sessionId, target, new JsonPrimitive((value != null) ? value : ""), null, timeoutMs, cancel);
    }

    JsonObject select(
            String sessionId, String target, JsonElement valueOrValues, String frame,
            long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.selectScript(fp, target, valueOrValues), eff, cancel);
        checkDomResult(res, target);
        if (!"custom".equals(JsonUtil.optString(res, "mode", ""))) {
            return res;
        }
        return selectCustomCombobox(backend, fp, target, valueOrValues, res, eff, cancel);
    }

    JsonObject check(String sessionId, String target, boolean checked, long timeoutMs, CancellationToken cancel) {
        return check(sessionId, target, checked, null, timeoutMs, cancel);
    }

    JsonObject check(
            String sessionId, String target, boolean checked, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        boolean nativeMouse = backend.supportsNativeMouseClick();
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.checkScript(fp, target, checked, !nativeMouse), eff, cancel);
        checkDomResult(res, target);
        if (nativeMouse && JsonUtil.optBoolean(res, "needsClick", false)) {
            JsonObject rect = JsonUtil.optObject(res, "rect");
            int w = (rect != null) ? JsonUtil.optInt(rect, "w", 0) : 0;
            int h = (rect != null) ? JsonUtil.optInt(rect, "h", 0) : 0;
            if ((w > 0) && (h > 0)) {
                backend.clickPoint(
                        JsonUtil.optInt(rect, "x", 0),
                        JsonUtil.optInt(rect, "y", 0),
                        "left", 1, 0, eff, cancel);
                JsonObject afterRes = backend.evaluateJson(
                        WebAutoDomScript.readCheckedStateScript(fp, target), eff, cancel);
                if (JsonUtil.optBoolean(afterRes, "ok", false) && afterRes.has("checked")) {
                    res.addProperty("checked", JsonUtil.optBoolean(afterRes, "checked", checked));
                }
            } else {
                res = backend.evaluateJson(WebAutoDomScript.checkScript(fp, target, checked, true), eff, cancel);
                checkDomResult(res, target);
            }
        }
        res.remove("needsClick");
        return res;
    }

    private JsonObject selectCustomCombobox(
            BrowserBackend backend,
            List<String> framePath,
            String target,
            JsonElement valueOrValues,
            JsonObject initRes,
            long effTimeoutMs,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        List<JsonElement> wantedList = new ArrayList<>();
        if ((valueOrValues != null) && valueOrValues.isJsonArray()) {
            JsonArray arr = valueOrValues.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                wantedList.add(arr.get(i));
            }
        } else if ((valueOrValues != null) && !valueOrValues.isJsonNull()) {
            wantedList.add(valueOrValues);
        }
        if (wantedList.isEmpty()) {
            JsonObject emptyOut = new JsonObject();
            emptyOut.addProperty("ok", true);
            emptyOut.addProperty("mode", "custom");
            emptyOut.addProperty("value", "");
            emptyOut.addProperty("text", "");
            emptyOut.add("values", new JsonArray());
            return emptyOut;
        }

        String kind = JsonUtil.optString(initRes, "kind", "combobox");
        boolean initialIsOpen = JsonUtil.optBoolean(initRes, "isOpen", false);
        boolean isMulti = JsonUtil.optBoolean(initRes, "isMulti", false);
        JsonObject initRect = JsonUtil.optObject(initRes, "rect");
        boolean nativeMouse = backend.supportsNativeMouseClick();

        JsonArray chosenValues = new JsonArray();
        String firstVal = null;
        String firstText = null;
        long waitBudgetMs = Math.min(effTimeoutMs, 3000L);

        for (int idx = 0; idx < wantedList.size(); idx++) {
            token.checkCancelled();
            JsonElement wantedItem = wantedList.get(idx);
            boolean openedForItem = false;
            if ((idx == 0) && "combobox".equals(kind) && !initialIsOpen) {
                clickOrOpenCombobox(backend, framePath, target, initRect, nativeMouse, effTimeoutMs, token);
                openedForItem = true;
            }

            boolean filteredOnce = false;
            long startNs = System.nanoTime();
            long deadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(waitBudgetMs);
            String selectOptScript = WebAutoDomScript.selectCustomOptionScript(
                    framePath, target, wantedItem, !nativeMouse, isMulti);

            while (true) {
                token.checkCancelled();
                JsonObject optRes = backend.evaluateJson(selectOptScript, effTimeoutMs, token);
                checkDomResult(optRes, target);
                String status = JsonUtil.optString(optRes, "status", "not_ready");

                if ("selected".equals(status)) {
                    String v = JsonUtil.optString(optRes, "value", "");
                    String t = JsonUtil.optString(optRes, "text", "");
                    if (firstVal == null) {
                        firstVal = v;
                        firstText = t;
                    }
                    chosenValues.add(v);
                    break;
                }
                if ("need_click".equals(status)) {
                    JsonObject optRect = JsonUtil.optObject(optRes, "rect");
                    int ow = (optRect != null) ? JsonUtil.optInt(optRect, "w", 0) : 0;
                    int oh = (optRect != null) ? JsonUtil.optInt(optRect, "h", 0) : 0;
                    if ((ow > 0) && (oh > 0)) {
                        backend.clickPoint(
                                JsonUtil.optInt(optRect, "x", 0),
                                JsonUtil.optInt(optRect, "y", 0),
                                "left", 1, 0, effTimeoutMs, token);
                    } else {
                        JsonObject fallbackRes = backend.evaluateJson(
                                WebAutoDomScript.selectCustomOptionScript(
                                        framePath, target, wantedItem, true, isMulti),
                                effTimeoutMs, token);
                        checkDomResult(fallbackRes, target);
                    }
                    String v = JsonUtil.optString(optRes, "value", "");
                    String t = JsonUtil.optString(optRes, "text", "");
                    if (firstVal == null) {
                        firstVal = v;
                        firstText = t;
                    }
                    chosenValues.add(v);
                    break;
                }

                int optionCount = JsonUtil.optInt(optRes, "optionCount", 0);
                if ((idx > 0) && !openedForItem && "combobox".equals(kind) && (optionCount == 0)) {
                    clickOrOpenCombobox(backend, framePath, target, initRect, nativeMouse, effTimeoutMs, token);
                    openedForItem = true;
                    continue;
                }

                boolean hasSearchInput = JsonUtil.optBoolean(optRes, "hasSearchInput", false);
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
                if (!filteredOnce && hasSearchInput && ((elapsedMs >= 120L) || (optionCount > 0))) {
                    String queryStr = extractFilterQueryString(wantedItem);
                    if (queryStr != null) {
                        backend.evaluateJson(
                                WebAutoDomScript.filterCustomComboboxScript(framePath, target, queryStr),
                                effTimeoutMs, token);
                        filteredOnce = true;
                        token.awaitMillis(60L);
                        continue;
                    }
                }

                if (System.nanoTime() >= deadlineNs) {
                    throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.evalFailed", "option_not_found"));
                }
                token.awaitMillis(60L);
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("mode", "custom");
        out.addProperty("value", (firstVal != null) ? firstVal : "");
        out.addProperty("text", (firstText != null) ? firstText : "");
        out.add("values", chosenValues);
        return out;
    }

    private static void clickOrOpenCombobox(
            BrowserBackend backend,
            List<String> framePath,
            String target,
            JsonObject rect,
            boolean nativeMouse,
            long effTimeoutMs,
            CancellationToken token) {
        int w = (rect != null) ? JsonUtil.optInt(rect, "w", 0) : 0;
        int h = (rect != null) ? JsonUtil.optInt(rect, "h", 0) : 0;
        if (nativeMouse && (w > 0) && (h > 0)) {
            backend.clickPoint(
                    JsonUtil.optInt(rect, "x", 0),
                    JsonUtil.optInt(rect, "y", 0),
                    "left", 1, 0, effTimeoutMs, token);
        } else {
            JsonObject openRes = backend.evaluateJson(
                    WebAutoDomScript.openCustomComboboxScript(framePath, target), effTimeoutMs, token);
            checkDomResult(openRes, target);
        }
    }

    private static String extractFilterQueryString(JsonElement wantedItem) {
        if ((wantedItem == null) || !wantedItem.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = wantedItem.getAsJsonPrimitive();
        if (!prim.isString()) {
            return null;
        }
        String s = prim.getAsString().trim();
        if (s.isEmpty() || s.regionMatches(true, 0, "index=", 0, 6)) {
            return null;
        }
        return s;
    }

    JsonObject press(String sessionId, String key, long timeoutMs, CancellationToken cancel) {
        return press(sessionId, key, null, timeoutMs, cancel);
    }

    JsonObject press(String sessionId, String key, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        if (backend.supportsNativeKeyPress()) {
            backend.pressKey(key, eff, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("key", (key != null) ? key : "");
            return out;
        }
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(WebAutoDomScript.pressKeyScript(fp, key), eff, cancel);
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
        return scroll(sessionId, direction, amount, target, null, timeoutMs, cancel);
    }

    JsonObject scroll(
            String sessionId,
            String direction,
            int amount,
            String target,
            String frame,
            long timeoutMs,
            CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        int safeAmount = Math.clamp(amount, 10, 50_000);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.scrollScript(fp, direction, safeAmount, target), eff, cancel);
        checkDomResult(res, target);
        return res;
    }

    JsonObject waitFor(String sessionId, JsonObject condition, long timeoutMs, CancellationToken cancel) {
        return waitFor(sessionId, condition, null, timeoutMs, cancel);
    }

    JsonObject waitFor(
            String sessionId, JsonObject condition, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        long eff = effectiveTimeout(timeoutMs);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(eff);
        JsonObject flat = flattenCondition(condition);
        boolean needNetworkIdle = JsonUtil.optBoolean(flat, "networkIdle", false);
        long idleMs = Math.clamp(JsonUtil.optLong(flat, "idleMs", 500L), 100L, 30_000L);
        long idleNanos = TimeUnit.MILLISECONDS.toNanos(idleMs);
        List<String> fp = resolveFramePath(sessionId, frame);

        int lastWebViewResourceCount = -1;
        long lastWebViewChangeNanos = System.nanoTime();
        String condScript = WebAutoDomScript.conditionScript(fp, flat, policy_.redactPasswords());
        String resourceCountScript = (needNetworkIdle && !backend.supportsNetworkIdleTracking())
                ? WebAutoDomScript.resourceCountScript()
                : null;

        while (true) {
            token.checkCancelled();
            JsonObject check = backend.evaluateJson(condScript, Math.min(eff, 5000L), token);
            if (!JsonUtil.optBoolean(check, "ok", true)) {
                checkDomResult(check, JsonUtil.optString(flat, "target", JsonUtil.optString(flat, "selector", "")));
            }
            boolean domMatched = JsonUtil.optBoolean(check, "matched", false);
            if (domMatched) {
                if (!needNetworkIdle) {
                    return check;
                }
                boolean idleReached = false;
                if (backend.supportsNetworkIdleTracking()) {
                    long quietFor = System.nanoTime() - backend.lastNetworkActivityNanos();
                    idleReached = (backend.inFlightRequestCount() == 0)
                            && "complete".equalsIgnoreCase(JsonUtil.optString(check, "readyState", ""))
                            && (quietFor >= idleNanos);
                } else {
                    JsonObject rc = backend.evaluateJson(resourceCountScript, 2000L, token);
                    int cnt = JsonUtil.optInt(rc, "resourceCount", 0);
                    String ready = JsonUtil.optString(rc, "readyState", "");
                    long now = System.nanoTime();
                    if (!"complete".equalsIgnoreCase(ready) || (cnt != lastWebViewResourceCount)) {
                        lastWebViewResourceCount = cnt;
                        lastWebViewChangeNanos = now;
                    } else if ((now - lastWebViewChangeNanos) >= idleNanos) {
                        idleReached = true;
                    }
                }
                if (idleReached) {
                    check.addProperty("networkIdle", true);
                    return check;
                }
            }
            if (System.nanoTime() >= deadline) {
                throw new WebAutoException("timeout", WebAutoI18n.get("webauto.dom.waitTimeout", eff));
            }
            token.awaitMillis(100L);
        }
    }

    boolean matchesCondition(String sessionId, JsonObject condition, long timeoutMs, CancellationToken cancel) {
        return matchesCondition(sessionId, condition, null, timeoutMs, cancel);
    }

    boolean matchesCondition(
            String sessionId, JsonObject condition, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject flat = flattenCondition(condition);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject check = backend.evaluateJson(
                WebAutoDomScript.conditionScript(fp, flat, policy_.redactPasswords()),
                effectiveTimeout(timeoutMs), cancel);
        return JsonUtil.optBoolean(check, "ok", true) && JsonUtil.optBoolean(check, "matched", false);
    }

    JsonElement extract(String sessionId, JsonElement schema, long timeoutMs, CancellationToken cancel) {
        return extract(sessionId, schema, null, timeoutMs, cancel);
    }

    JsonElement extract(String sessionId, JsonElement schema, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.extractScript(fp, schema, policy_.redactPasswords()),
                effectiveTimeout(timeoutMs),
                cancel);
        checkDomResult(res, "extract");
        return res.get("value");
    }

    JsonObject inspectTarget(String sessionId, String target, long timeoutMs, CancellationToken cancel) {
        return inspectTarget(sessionId, target, null, timeoutMs, cancel);
    }

    JsonObject inspectTarget(String sessionId, String target, String frame, long timeoutMs, CancellationToken cancel) {
        if ((target == null) || target.isBlank()) {
            return new JsonObject();
        }
        try {
            BrowserBackend backend = requireSession(sessionId);
            List<String> fp = resolveFramePath(sessionId, frame);
            return backend.evaluateJson(
                    WebAutoDomScript.inspectTargetScript(fp, target),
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
        return eval(sessionId, script, null, timeoutMs, cancel);
    }

    JsonElement eval(String sessionId, String script, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, frame);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.evalScript(fp, script), effectiveTimeout(timeoutMs), cancel);
        if (!JsonUtil.optBoolean(res, "ok", false)) {
            checkDomResult(res, "eval");
        }
        return res.get("value");
    }

    JsonObject uploadFile(String sessionId, String target, String localPath, long timeoutMs, CancellationToken cancel) {
        return uploadFile(sessionId, target, localPath, null, timeoutMs, cancel);
    }

    JsonObject uploadFile(
            String sessionId, String target, String localPath, String frame, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        Path resolved = requireSandboxPath(localPath);
        if (!Files.isRegularFile(resolved)) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.sandbox.notRegularFile", "uploadFile", resolved.getFileName()));
        }
        long eff = effectiveTimeout(timeoutMs);
        List<String> fp = resolveFramePath(sessionId, frame);
        if (backend instanceof CdpBackend cdp) {
            cdp.uploadFile(fp, target, resolved, eff, cancel);
        } else {
            backend.uploadFile(target, resolved, eff, cancel);
        }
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

    JsonObject setCookies(String sessionId, JsonElement cookiesOrSingle, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonArray arr;
        if ((cookiesOrSingle == null) || cookiesOrSingle.isJsonNull()) {
            arr = new JsonArray();
        } else if (cookiesOrSingle.isJsonArray()) {
            arr = cookiesOrSingle.getAsJsonArray();
        } else if (cookiesOrSingle.isJsonObject()) {
            JsonObject obj = cookiesOrSingle.getAsJsonObject();
            JsonArray inner = JsonUtil.optArray(obj, "cookies");
            if (inner != null) {
                arr = inner;
            } else {
                arr = new JsonArray();
                arr.add(obj);
            }
        } else {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", String.valueOf(cookiesOrSingle)));
        }
        backend.setCookies(arr, effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("count", arr.size());
        return out;
    }

    JsonObject deleteCookie(
            String sessionId, String name, JsonObject options, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        String url = (options != null) ? JsonUtil.optString(options, "url") : null;
        String domain = (options != null) ? JsonUtil.optString(options, "domain") : null;
        String path = (options != null) ? JsonUtil.optString(options, "path") : null;
        backend.deleteCookie(name, url, domain, path, effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("name", (name != null) ? name.trim() : "");
        return out;
    }

    JsonObject getStorage(String sessionId, String storageType, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.getStorageScript(normalizeStorageType(storageType)),
                effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, "storage");
        return res;
    }

    JsonObject setStorage(
            String sessionId, String storageType, JsonObject entries, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.setStorageScript(normalizeStorageType(storageType), entries),
                effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, "storage");
        return res;
    }

    JsonObject clearStorage(String sessionId, String storageType, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.evaluateJson(
                WebAutoDomScript.clearStorageScript(normalizeStorageType(storageType)),
                effectiveTimeout(timeoutMs), cancel);
        checkDomResult(res, "storage");
        return res;
    }

    JsonObject exportState(String sessionId, String savePath, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        Path targetFile = ((savePath != null) && !savePath.isBlank())
                ? requireSandboxWritePath(savePath, false)
                : null;
        BrowserBackend.PageInfo info = backend.pageInfo(eff, cancel);
        JsonArray cookies = backend.getCookiesJson(eff, cancel);
        JsonObject local = safeReadStorageForExport(backend, "local", eff, cancel);
        JsonObject session = safeReadStorageForExport(backend, "session", eff, cancel);

        JsonObject state = new JsonObject();
        state.addProperty("ok", true);
        state.addProperty("version", 1);
        state.addProperty("url", info.url());
        state.addProperty("title", info.title());
        state.add("cookies", (cookies != null) ? cookies : new JsonArray());
        state.add("localStorage", local);
        state.add("sessionStorage", session);

        if (targetFile != null) {
            try {
                Path parent = targetFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                byte[] bytes = JsonUtil.GSON.toJson(state).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > WorkflowDataCodec.MAX_WRITE_BYTES) {
                    throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes",
                            String.valueOf(targetFile.getFileName()), WorkflowDataCodec.MAX_WRITE_BYTES));
                }
                Files.write(targetFile, bytes);
                state.addProperty("savedPath", targetFile.toString());
                state.addProperty("byteLength", bytes.length);
            } catch (IOException ex) {
                throw new WebAutoException("io", ex.getMessage(), ex);
            }
        }
        return state;
    }

    JsonObject importState(
            String sessionId, String stateJsonOrPath, boolean forceNavigate, long timeoutMs, CancellationToken cancel) {
        requireSession(sessionId);
        if ((stateJsonOrPath == null) || stateJsonOrPath.trim().isEmpty()) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.json.nonEmptyObject", WebAutoI18n.get("webauto.ctx.state")));
        }
        String trimmed = stateJsonOrPath.trim();
        JsonObject stateObj;
        if (trimmed.startsWith("{")) {
            stateObj = JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.state"));
        } else {
            Path resolved = requireSandboxPath(trimmed);
            try {
                String json = WorkflowDataCodec.readUtf8Bounded(
                        resolved, WorkflowDataCodec.MAX_READ_BYTES, WebAutoI18n.get("webauto.ctx.state"));
                stateObj = JsonUtil.parseObject(json, WebAutoI18n.get("webauto.ctx.state"));
            } catch (IOException ex) {
                throw new WebAutoException("io", ex.getMessage(), ex);
            }
        }
        return importStateObject(sessionId, stateObj, forceNavigate, timeoutMs, cancel);
    }

    JsonObject importStateObject(
            String sessionId, JsonObject stateObj, boolean forceNavigate, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        if (stateObj == null) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.json.nonEmptyObject", WebAutoI18n.get("webauto.ctx.state")));
        }
        long eff = effectiveTimeout(timeoutMs);
        String targetUrl = JsonUtil.optString(stateObj, "url");
        if ((targetUrl != null) && !targetUrl.isBlank() && !"about:blank".equalsIgnoreCase(targetUrl.trim())) {
            policy_.validateNavigationUrl(targetUrl.trim());
        }
        JsonArray cookies = JsonUtil.optArray(stateObj, "cookies");
        JsonObject localStorage = JsonUtil.optObject(stateObj, "localStorage");
        JsonObject sessionStorage = JsonUtil.optObject(stateObj, "sessionStorage");

        String currentUrl = backend.pageInfo(eff, cancel).url();
        boolean curBlank = (currentUrl == null) || currentUrl.isBlank() || "about:blank".equalsIgnoreCase(currentUrl);
        if ((targetUrl != null) && !targetUrl.isBlank() && !"about:blank".equalsIgnoreCase(targetUrl.trim())
                && (forceNavigate || curBlank)) {
            clearActiveFrame(sessionId);
            backend.navigate(targetUrl.trim(), eff, cancel);
            currentUrl = backend.pageInfo(eff, cancel).url();
        }

        int cookiesCount = 0;
        if ((cookies != null) && !cookies.isEmpty()) {
            backend.setCookies(cookies, eff, cancel);
            cookiesCount = cookies.size();
        }
        int localCount = 0;
        if ((localStorage != null) && (localStorage.size() > 0)
                && (currentUrl != null) && !currentUrl.isBlank() && !"about:blank".equalsIgnoreCase(currentUrl)) {
            setStorage(sessionId, "local", localStorage, eff, cancel);
            localCount = localStorage.size();
        }
        int sessionCount = 0;
        if ((sessionStorage != null) && (sessionStorage.size() > 0)
                && (currentUrl != null) && !currentUrl.isBlank() && !"about:blank".equalsIgnoreCase(currentUrl)) {
            setStorage(sessionId, "session", sessionStorage, eff, cancel);
            sessionCount = sessionStorage.size();
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("url", (currentUrl != null) ? currentUrl : "");
        out.addProperty("cookiesCount", cookiesCount);
        out.addProperty("localStorageCount", localCount);
        out.addProperty("sessionStorageCount", sessionCount);
        return out;
    }

    JsonObject setDialogPolicy(String sessionId, JsonObject policyObj) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject obj = (policyObj != null) ? policyObj : new JsonObject();
        String action = JsonUtil.optString(obj, "dialogAction");
        if ((action == null) || action.isBlank()) {
            action = JsonUtil.optString(obj, "mode");
        }
        if ((action == null) || action.isBlank()) {
            String actField = JsonUtil.optString(obj, "action", "dismiss");
            if ("dialog".equalsIgnoreCase(actField) || "handledialog".equalsIgnoreCase(actField)) {
                action = "accept";
            } else {
                action = actField;
            }
        }
        String promptText = JsonUtil.optString(obj, "promptText");
        boolean once = JsonUtil.optBoolean(obj, "once", false);
        backend.setDialogPolicy(action, promptText, once);

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("action", action);
        out.addProperty("once", once);
        return out;
    }

    JsonObject dialogs(String sessionId) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("dialogs", backend.getDialogsJson());
        return out;
    }

    JsonObject setHeaders(String sessionId, JsonObject headersObj, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject src = (headersObj != null) ? headersObj : new JsonObject();
        JsonObject inner = JsonUtil.optObject(src, "headers");
        JsonObject actual = (inner != null) ? inner : src;
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : actual.entrySet()) {
            if ("action".equalsIgnoreCase(e.getKey()) || "timeoutMs".equalsIgnoreCase(e.getKey())
                    || "label".equalsIgnoreCase(e.getKey()) || "retries".equalsIgnoreCase(e.getKey())
                    || "continueOnError".equalsIgnoreCase(e.getKey())) {
                if (inner == null) {
                    continue;
                }
            }
            JsonElement v = e.getValue();
            if ((v == null) || v.isJsonNull()) {
                continue;
            }
            if (!v.isJsonPrimitive()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldString", e.getKey()));
            }
            map.put(e.getKey(), v.getAsString());
        }
        backend.setExtraHeaders(map, effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("headerCount", map.size());
        return out;
    }

    JsonObject waitForResponse(String sessionId, JsonObject condition, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        return backend.waitForResponse(condition, effectiveTimeout(timeoutMs), cancel);
    }

    JsonObject printToPdf(String sessionId, JsonObject options, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject opts = (options != null) ? options : new JsonObject();
        String savePath = JsonUtil.optString(opts, "savePath");
        Path savedFile = ((savePath != null) && !savePath.isBlank())
                ? requireSandboxWritePath(savePath, false)
                : null;
        byte[] pdfBytes = backend.printToPdf(opts, effectiveTimeout(timeoutMs), cancel);
        if (savedFile != null) {
            try {
                Path parent = savedFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(savedFile, pdfBytes);
            } catch (IOException ex) {
                throw new WebAutoException("io", ex.getMessage(), ex);
            }
        }
        Boolean includeData = JsonUtil.optBoolean(opts, "includeDataUrl");
        boolean emitData = (includeData != null) ? includeData.booleanValue() : (savedFile == null);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("mimeType", "application/pdf");
        out.addProperty("byteLength", pdfBytes.length);
        if (savedFile != null) {
            out.addProperty("savedPath", savedFile.toString());
        }
        if (emitData) {
            String b64 = Base64.getEncoder().encodeToString(pdfBytes);
            out.addProperty("base64", b64);
            out.addProperty("dataUrl", "data:application/pdf;base64," + b64);
        }
        return out;
    }

    JsonObject setDownloadDir(String sessionId, String dirPath, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        Path dir = requireSandboxWritePath(dirPath, true);
        backend.setDownloadDir(dir, effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("downloadDir", dir.toString());
        return out;
    }

    JsonObject waitForDownload(String sessionId, JsonObject options, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        String requestedDir = (options != null) ? JsonUtil.optString(options, "downloadDir") : null;
        if ((requestedDir != null) && !requestedDir.isBlank()) {
            Path dir = requireSandboxWritePath(requestedDir, true);
            backend.setDownloadDir(dir, eff, cancel);
        }
        return backend.waitForDownload(options, eff, cancel);
    }

    JsonObject tabs(String sessionId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonArray list = backend.listTabs(effectiveTimeout(timeoutMs), cancel);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("tabs", list);
        return out;
    }

    JsonObject newTab(
            String sessionId, String url, boolean switchToTab, long timeoutMs, CancellationToken cancel) {
        String targetUrl = ((url == null) || url.isBlank()) ? "about:blank" : url.trim();
        policy_.validateNavigationUrl(targetUrl);
        BrowserBackend backend = requireSession(sessionId);
        JsonObject res = backend.newTab(targetUrl, switchToTab, effectiveTimeout(timeoutMs), cancel);
        if (switchToTab) {
            clearActiveFrame(sessionId);
        }
        return res;
    }

    JsonObject switchTab(String sessionId, String tabTargetOrOptionsJson, long timeoutMs, CancellationToken cancel) {
        if ((tabTargetOrOptionsJson == null) || tabTargetOrOptionsJson.trim().isEmpty()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.tab.notFound", ""));
        }
        String trimmed = tabTargetOrOptionsJson.trim();
        JsonObject opts;
        if (trimmed.startsWith("{")) {
            opts = JsonUtil.parseObject(trimmed, WebAutoI18n.get("webauto.ctx.tabOptions"));
        } else {
            opts = new JsonObject();
            opts.addProperty("tabId", trimmed);
        }
        return switchTab(sessionId, opts, timeoutMs, cancel);
    }

    JsonObject switchTab(String sessionId, JsonObject opts, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        long eff = effectiveTimeout(timeoutMs);
        String resolvedId = JsonUtil.optString(opts, "tabId");
        if ((resolvedId == null) || resolvedId.isBlank()) {
            JsonArray tabs = backend.listTabs(eff, cancel);
            Integer index = JsonUtil.optInt(opts, "index");
            String urlContains = JsonUtil.optString(opts, "urlContains");
            String titleContains = JsonUtil.optString(opts, "titleContains");
            if ((index != null) && (index.intValue() >= 0) && (index.intValue() < tabs.size())) {
                resolvedId = JsonUtil.optString(tabs.get(index.intValue()).getAsJsonObject(), "tabId");
            } else {
                for (int i = 0; i < tabs.size(); i++) {
                    JsonObject t = tabs.get(i).getAsJsonObject();
                    String url = JsonUtil.optString(t, "url", "");
                    String title = JsonUtil.optString(t, "title", "");
                    boolean urlOk = (urlContains == null) || urlContains.isEmpty() || url.contains(urlContains);
                    boolean titleOk = (titleContains == null) || titleContains.isEmpty() || title.contains(titleContains);
                    if (urlOk && titleOk && (((urlContains != null) && !urlContains.isEmpty())
                            || ((titleContains != null) && !titleContains.isEmpty()))) {
                        resolvedId = JsonUtil.optString(t, "tabId");
                        break;
                    }
                }
            }
        }
        JsonObject switched = backend.switchTab(resolvedId, eff, cancel);
        clearActiveFrame(sessionId);
        return switched;
    }

    JsonObject closeTab(String sessionId, String tabId, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        JsonObject closed = backend.closeTab(tabId, effectiveTimeout(timeoutMs), cancel);
        clearActiveFrame(sessionId);
        return closed;
    }

    void setViewport(String sessionId, int width, int height, long timeoutMs, CancellationToken cancel) {
        requireSession(sessionId).setViewport(width, height, effectiveTimeout(timeoutMs), cancel);
    }

    AutoCloseable attachDebugger(
            String sessionId, String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
        BrowserBackend backend = getSession(sessionId);
        if ((backend == null) || (agentSource == null) || agentSource.isBlank() || (listener == null)) {
            return null;
        }
        return backend.attachDebugger(agentSource, listener);
    }

    boolean dispatchAgentCommand(String sessionId, String id, String name, String argsJson) {
        BrowserBackend backend = getSession(sessionId);
        return (backend != null) && backend.dispatchAgentCommand(id, name, argsJson);
    }

    boolean setSessionRecording(String sessionId, boolean active) {
        BrowserBackend backend = getSession(sessionId);
        return (backend != null) && backend.setDebuggerRecording(active);
    }

    JsonObject testTarget(
            String sessionId, String target, boolean highlight, long timeoutMs, CancellationToken cancel) {
        BrowserBackend backend = requireSession(sessionId);
        List<String> fp = resolveFramePath(sessionId, null);
        return backend.evaluateJson(
                WebAutoDomScript.testTargetScript(fp, target, highlight),
                effectiveTimeout(timeoutMs),
                cancel);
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
        }, () -> {
            if (onOpenDevTools_ != null) {
                onOpenDevTools_.accept(config.sessionId());
            }
        });
    }

    private List<String> resolveFramePath(String sessionId, String overrideFrame) {
        String key = (sessionId != null) ? sessionId.trim() : "";
        List<String> base = activeFrames_.getOrDefault(key, List.of());
        if ((overrideFrame == null) || overrideFrame.isBlank()) {
            return base;
        }
        return computeNextFramePath(base, overrideFrame);
    }

    private void clearActiveFrame(String sessionId) {
        if ((sessionId != null) && !sessionId.isBlank()) {
            activeFrames_.remove(sessionId.trim());
        }
    }

    private static List<String> computeNextFramePath(List<String> current, String frameTarget) {
        if ((frameTarget == null) || frameTarget.isBlank()) {
            return List.of();
        }
        String f = frameTarget.trim();
        if ("main".equalsIgnoreCase(f) || "top".equalsIgnoreCase(f)
                || "_top".equalsIgnoreCase(f) || "default".equalsIgnoreCase(f)) {
            return List.of();
        }
        if ("parent".equalsIgnoreCase(f) || "..".equals(f)) {
            if ((current == null) || (current.size() <= 1)) {
                return List.of();
            }
            return List.copyOf(current.subList(0, current.size() - 1));
        }
        List<String> next = new ArrayList<>(current);
        next.add(f);
        return List.copyOf(next);
    }

    private JsonObject safeReadStorageForExport(
            BrowserBackend backend, String type, long timeoutMs, CancellationToken cancel) {
        try {
            JsonObject res = backend.evaluateJson(WebAutoDomScript.getStorageScript(type), timeoutMs, cancel);
            if (JsonUtil.optBoolean(res, "ok", false)) {
                JsonObject entries = JsonUtil.optObject(res, "entries");
                if (entries != null) {
                    return entries;
                }
            }
        } catch (WebAutoException ex) {
            if ("cancelled".equals(ex.code())) {
                throw ex;
            }
        } catch (RuntimeException ignored) {
        }
        return new JsonObject();
    }

    private static String normalizeStorageType(String raw) {
        String s = (raw != null) ? raw.trim().toLowerCase(Locale.ROOT) : "local";
        if (s.startsWith("session")) {
            return "session";
        }
        return "local";
    }

    private static JsonObject flattenCondition(JsonObject cond) {
        if (cond == null) {
            return new JsonObject();
        }
        JsonObject nested = JsonUtil.optObject(cond, "condition");
        if (nested == null) {
            return cond;
        }
        JsonObject merged = nested.deepCopy();
        for (Map.Entry<String, JsonElement> e : cond.entrySet()) {
            if (!"condition".equals(e.getKey()) && !merged.has(e.getKey())) {
                merged.add(e.getKey(), e.getValue());
            }
        }
        return merged;
    }

    private static int toCdpModifierMask(List<String> modifiers) {
        int mask = 0;
        if (modifiers == null) {
            return 0;
        }
        for (String mod : modifiers) {
            if (mod == null) {
                continue;
            }
            switch (mod.trim().toLowerCase(Locale.ROOT)) {
                case "alt", "option" -> mask |= 1;
                case "control", "ctrl" -> mask |= 2;
                case "meta", "cmd", "command" -> mask |= 4;
                case "shift" -> mask |= 8;
                default -> {
                }
            }
        }
        return mask;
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
            if ("frame_not_found".equals(errCode)) {
                String frameName = JsonUtil.optString(result, "frame", target);
                throw new WebAutoException("not_found", WebAutoI18n.get("webauto.dom.frameNotFound", frameName));
            }
            if ("frame_cross_origin".equals(errCode)) {
                String frameName = JsonUtil.optString(result, "frame", target);
                throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.frameCrossOrigin", frameName));
            }
            throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.evalFailed", errCode));
        }
    }
}
