package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import ken.mizoguch.webviewer.plugin.WebAutoDebugBridge;
import ken.mizoguch.webviewer.plugin.kit.ScriptFunction;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * Real-browser Chrome/Edge backend powered by {@link CdpClient} and {@link CdpBrowserLauncher}.
 */
final class CdpBackend implements BrowserBackend {

    private static final Set<String> ALLOWED_DEBUG_KINDS = Set.of(
            "log", "net", "result", "inspect", "notice", "record");
    private static final String[] PDF_NUMERIC_KEYS = {
            "paperWidth", "paperHeight", "marginTop", "marginBottom", "marginLeft", "marginRight"
    };
    private static final int MAX_DEBUG_PAYLOAD_CHARS = 262_144;
    private static final int MAX_DIALOG_HISTORY = 32;
    private static final int MAX_RECENT_RESPONSES = 200;
    private static final int MAX_RESPONSE_BODY_CHARS = 524_288;
    private static final Pattern MOD_PREFIX = Pattern.compile(
            "^(control|ctrl|shift|alt|option|meta|cmd|command)\\+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_WS_PATH = Pattern.compile("^(.*/devtools/page/)([^/]+)$");

    private record DialogPolicy(boolean accept, String promptText, boolean once) {
    }

    private record RequestMeta(String url, String method) {
    }

    private record ResponseRecord(
            String requestId,
            String url,
            String method,
            int status,
            String statusText,
            String mimeType,
            JsonObject headers,
            long timestamp) {
    }

    private static final class ResponseWaiter {
        final String urlContains;
        final Pattern urlRegex;
        final Integer status;
        final String method;
        final CompletableFuture<ResponseRecord> future = new CompletableFuture<>();

        ResponseWaiter(String urlContains, Pattern urlRegex, Integer status, String method) {
            this.urlContains = urlContains;
            this.urlRegex = urlRegex;
            this.status = status;
            this.method = (method != null) ? method.trim().toUpperCase(Locale.ROOT) : null;
        }

        boolean matches(ResponseRecord rec) {
            if ((urlContains != null) && !urlContains.isEmpty() && !rec.url().contains(urlContains)) {
                return false;
            }
            if ((urlRegex != null) && !urlRegex.matcher(rec.url()).find()) {
                return false;
            }
            if ((status != null) && (rec.status() != status.intValue())) {
                return false;
            }
            if ((method != null) && !method.isEmpty() && !method.equalsIgnoreCase(rec.method())) {
                return false;
            }
            return true;
        }
    }

    static final class DownloadEntry {
        final String guid;
        volatile String url = "";
        volatile String suggestedFilename = "";
        volatile String filePath = "";
        volatile String state = "inProgress";
        volatile long totalBytes;
        volatile long receivedBytes;

        DownloadEntry(String guid) {
            this.guid = guid;
        }
    }

    private final class CdpDebugAttachment implements AutoCloseable {

        final String agentSource_;
        final WebAutoDebugBridge.DebugEventListener listener_;
        final AtomicBoolean detached_ = new AtomicBoolean(false);
        final AtomicBoolean recording_ = new AtomicBoolean(false);
        final ExecutorService notifyExecutor_ = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("webauto-cdp-dbg-", 0).factory());

        volatile String newDocumentScriptId_;
        volatile CancellationToken.Handle bindingSub_;
        volatile CancellationToken.Handle loadSub_;
        volatile CancellationToken.Handle sameDocSub_;

        CdpDebugAttachment(String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
            agentSource_ = agentSource;
            listener_ = listener;
        }

        void closeSubscriptions() {
            closeQuietly(bindingSub_);
            closeQuietly(loadSub_);
            closeQuietly(sameDocSub_);
            bindingSub_ = null;
            loadSub_ = null;
            sameDocSub_ = null;
        }

        @Override
        public void close() {
            detach();
        }

        void detach() {
            if (!detached_.compareAndSet(false, true)) {
                return;
            }
            debugAttachment_.compareAndSet(this, null);
            closeSubscriptions();
            final String docId = newDocumentScriptId_;
            CdpClient c = currentClient();
            try {
                debugCmdExecutor_.execute(() -> {
                    if (!closed_.get() && (c != null) && c.isOpen()) {
                        if ((docId != null) && !docId.isBlank()) {
                            JsonObject rem = new JsonObject();
                            rem.addProperty("identifier", docId);
                            try {
                                c.sendCommand("Page.removeScriptToEvaluateOnNewDocument", rem,
                                        2000L, CancellationToken.NONE);
                            } catch (RuntimeException ignored) {
                            }
                        }
                        try {
                            JsonObject eval = new JsonObject();
                            eval.addProperty("expression",
                                    "if (window.__dbg) {"
                                    + " if (window.__dbg.record) { window.__dbg.record(false); }"
                                    + " if (window.__dbg.exec) { window.__dbg.exec('0', 'unhook', '{}'); }"
                                    + "}");
                            eval.addProperty("returnByValue", true);
                            c.sendCommand("Runtime.evaluate", eval, 2000L, CancellationToken.NONE);
                        } catch (RuntimeException ignored) {
                        }
                        try {
                            JsonObject unbind = new JsonObject();
                            unbind.addProperty("name", "__dbg_cdp_up");
                            c.sendCommand("Runtime.removeBinding", unbind, 2000L, CancellationToken.NONE);
                        } catch (RuntimeException ignored) {
                        }
                    }
                });
            } catch (RejectedExecutionException ignored) {
            }
            notifyExecutor_.shutdown();
        }

        void closeWithSessionClosed(String sessionId) {
            if (!detached_.compareAndSet(false, true)) {
                return;
            }
            closeSubscriptions();
            try {
                notifyExecutor_.execute(() -> {
                    try {
                        listener_.onSessionClosed(sessionId);
                    } catch (RuntimeException ignored) {
                    } finally {
                        notifyExecutor_.shutdown();
                    }
                });
            } catch (RejectedExecutionException ex) {
                notifyExecutor_.shutdown();
            }
        }

        private void closeQuietly(CancellationToken.Handle handle) {
            if (handle != null) {
                try {
                    handle.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private final SessionConfig config_;
    private final WebAutoPolicy policy_;
    private final Process process_;
    private final Path tempUserDataDir_;
    private final Object tabSwitchLock_ = new Object();
    private final AtomicReference<CdpClient> client_ = new AtomicReference<>();
    private final List<CancellationToken.Handle> clientSubscriptions_ = new ArrayList<>();
    private final AtomicBoolean closed_ = new AtomicBoolean(false);
    private final AtomicReference<WebAutoException> lastPolicyError_ = new AtomicReference<>();
    private final AtomicReference<DialogPolicy> defaultDialogPolicy_ = new AtomicReference<>();
    private final AtomicReference<DialogPolicy> dialogPolicy_ = new AtomicReference<>();
    private final ArrayDeque<JsonObject> dialogHistory_ = new ArrayDeque<>(MAX_DIALOG_HISTORY);

    private final ConcurrentHashMap<String, RequestMeta> requestMetas_ = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RequestMeta> inFlightRequests_ = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Void>> loadingFinishedFutures_ = new ConcurrentHashMap<>();
    private final AtomicLong lastNetworkActivityNanos_ = new AtomicLong(System.nanoTime());
    private final ArrayDeque<ResponseRecord> recentResponses_ = new ArrayDeque<>(MAX_RECENT_RESPONSES);
    private final CopyOnWriteArrayList<ResponseWaiter> responseWaiters_ = new CopyOnWriteArrayList<>();

    private final ConcurrentHashMap<String, DownloadEntry> downloads_ = new ConcurrentHashMap<>();
    private final List<String> downloadOrder_ = new ArrayList<>();
    private final CopyOnWriteArrayList<Runnable> downloadWaiters_ = new CopyOnWriteArrayList<>();

    private final ExecutorService debugCmdExecutor_ = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("webauto-cdp-dbg-cmd-", 0).factory());

    private volatile URI baseHttpUri_;
    private volatile String activeTargetId_;
    private volatile Map<String, String> extraHeaders_ = Map.of();
    private volatile Path downloadDir_;
    private final AtomicReference<CdpDebugAttachment> debugAttachment_ = new AtomicReference<>();
    private volatile boolean visible_;

    CdpBackend(SessionConfig config, WebAutoPolicy policy, long timeoutMs, CancellationToken cancel) {
        this(config, CdpBrowserLauncher.launchOrAttach(config, policy, timeoutMs, cancel), policy, timeoutMs, cancel);
    }

    CdpBackend(
            SessionConfig config,
            CdpBrowserLauncher.LaunchResult launch,
            long timeoutMs,
            CancellationToken cancel) {
        this(config, launch, new WebAutoPolicy(), timeoutMs, cancel);
    }

    CdpBackend(
            SessionConfig config,
            CdpBrowserLauncher.LaunchResult launch,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel) {
        config_ = config;
        policy_ = (policy != null) ? policy : new WebAutoPolicy();
        visible_ = config.visible();
        process_ = launch.process();
        tempUserDataDir_ = launch.tempUserDataDir();
        downloadDir_ = config.downloadDir();
        if (config.autoDismissDialogs()) {
            DialogPolicy initial = new DialogPolicy(false, null, false);
            defaultDialogPolicy_.set(initial);
            dialogPolicy_.set(initial);
        }

        URI wsUri = launch.wsUri();
        baseHttpUri_ = deriveHttpBase(wsUri);
        activeTargetId_ = extractTargetIdFromWsUri(wsUri);

        CdpClient initialClient;
        try {
            initialClient = CdpClient.connect(wsUri, timeoutMs, cancel);
        } catch (RuntimeException ex) {
            debugCmdExecutor_.shutdownNow();
            CdpBrowserLauncher.cleanupManagedProcess(process_, tempUserDataDir_);
            throw ex;
        }
        client_.set(initialClient);
        try {
            configureClient(initialClient, timeoutMs, cancel);
            if (downloadDir_ != null) {
                setDownloadDir(downloadDir_, timeoutMs, cancel);
            }
        } catch (RuntimeException ex) {
            close();
            throw ex;
        }
    }

    private void configureClient(CdpClient client, long timeoutMs, CancellationToken cancel) {
        synchronized (clientSubscriptions_) {
            closeClientSubscriptionsLocked();
            clientSubscriptions_.add(client.addEventListener("Page.javascriptDialogOpening",
                    p -> handleDialogOpening(client, p)));
            clientSubscriptions_.add(client.addEventListener("Fetch.requestPaused",
                    p -> handlePausedDocumentRequest(client, p)));
            clientSubscriptions_.add(client.addEventListener("Network.requestWillBeSent",
                    this::handleRequestWillBeSent));
            clientSubscriptions_.add(client.addEventListener("Network.responseReceived",
                    this::handleResponseReceived));
            clientSubscriptions_.add(client.addEventListener("Network.loadingFinished",
                    this::handleLoadingFinished));
            clientSubscriptions_.add(client.addEventListener("Network.loadingFailed",
                    this::handleLoadingFailed));
            clientSubscriptions_.add(client.addEventListener("Browser.downloadWillBegin",
                    this::handleDownloadWillBegin));
            clientSubscriptions_.add(client.addEventListener("Browser.downloadProgress",
                    this::handleDownloadProgress));
        }

        client.sendCommand("Page.enable", new JsonObject(), timeoutMs, cancel);
        client.sendCommand("Runtime.enable", new JsonObject(), timeoutMs, cancel);
        client.sendCommand("DOM.enable", new JsonObject(), timeoutMs, cancel);
        client.sendCommand("Network.enable", new JsonObject(), timeoutMs, cancel);
        enableDocumentFetchPolicy(client, timeoutMs, cancel);

        String sanitizedUa = CdpBrowserLauncher.sanitizeUserAgent(config_.userAgent());
        if (sanitizedUa != null) {
            JsonObject uaParams = new JsonObject();
            uaParams.addProperty("userAgent", sanitizedUa);
            client.sendCommand("Network.setUserAgentOverride", uaParams, timeoutMs, cancel);
        }
        if ((config_.width() > 0) && (config_.height() > 0)) {
            setViewport(config_.width(), config_.height(), timeoutMs, cancel);
        }
        Map<String, String> hdrs = extraHeaders_;
        if ((hdrs != null) && !hdrs.isEmpty()) {
            applyExtraHeaders(client, hdrs, timeoutMs, cancel);
        }
    }

    private void closeClientSubscriptionsLocked() {
        for (CancellationToken.Handle h : clientSubscriptions_) {
            if (h != null) {
                try {
                    h.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
        clientSubscriptions_.clear();
    }

    @Override
    public String engine() {
        return "cdp";
    }

    @Override
    public String sessionId() {
        return config_.sessionId();
    }

    @Override
    public boolean visible() {
        return visible_;
    }

    @Override
    public void navigate(String url, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        lastPolicyError_.set(null);
        long startNanos = System.nanoTime();
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        AtomicReference<String> expectedFrameId = new AtomicReference<>();
        CancellationToken.Handle loadSub = client.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        CancellationToken.Handle stoppedSub = client.addEventListener("Page.frameStoppedLoading", p -> {
            String targetFrame = expectedFrameId.get();
            String fid = JsonUtil.optString(p, "frameId");
            if ((targetFrame != null) && targetFrame.equals(fid)) {
                loadFuture.complete(null);
            }
        });
        CancellationToken.Handle sameDocSub = client.addEventListener("Page.navigatedWithinDocument", p -> {
            String targetFrame = expectedFrameId.get();
            String fid = JsonUtil.optString(p, "frameId");
            if ((targetFrame == null) || targetFrame.equals(fid)) {
                loadFuture.complete(null);
            }
        });
        try {
            JsonObject params = new JsonObject();
            params.addProperty("url", url);
            JsonObject res = client.sendCommand("Page.navigate", params, timeoutMs, cancel);
            WebAutoException policyEx = lastPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            String errText = JsonUtil.optString(res, "errorText");
            if ((errText != null) && !errText.isBlank()) {
                throw new WebAutoException("navigation", errText);
            }
            String frameId = JsonUtil.optString(res, "frameId");
            if ((frameId != null) && !frameId.isBlank()) {
                expectedFrameId.set(frameId);
            }
            String loaderId = JsonUtil.optString(res, "loaderId");
            if ((loaderId == null) || loaderId.isBlank()) {
                return;
            }
            awaitLoadEvent(client, loadFuture, startNanos, timeoutMs, cancel);
            WebAutoException postPolicyEx = lastPolicyError_.getAndSet(null);
            if (postPolicyEx != null) {
                throw postPolicyEx;
            }
        } finally {
            loadSub.close();
            stoppedSub.close();
            sameDocSub.close();
        }
    }

    @Override
    public void back(long timeoutMs, CancellationToken cancel) {
        navigateHistoryOffset(-1, timeoutMs, cancel);
    }

    @Override
    public void forward(long timeoutMs, CancellationToken cancel) {
        navigateHistoryOffset(1, timeoutMs, cancel);
    }

    @Override
    public void reload(long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        lastPolicyError_.set(null);
        long startNanos = System.nanoTime();
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        CancellationToken.Handle loadSub = client.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        try {
            client.sendCommand("Page.reload", new JsonObject(), timeoutMs, cancel);
            awaitLoadEvent(client, loadFuture, startNanos, timeoutMs, cancel);
            WebAutoException postPolicyEx = lastPolicyError_.getAndSet(null);
            if (postPolicyEx != null) {
                throw postPolicyEx;
            }
        } finally {
            loadSub.close();
        }
    }

    @Override
    public PageInfo pageInfo(long timeoutMs, CancellationToken cancel) {
        JsonObject obj = evaluateJson(WebAutoDomScript.pageInfoScript(), timeoutMs, cancel);
        return new PageInfo(
                JsonUtil.optString(obj, "url", ""),
                JsonUtil.optString(obj, "title", ""),
                JsonUtil.optString(obj, "readyState", ""));
    }

    @Override
    public JsonObject evaluateJson(String script, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("expression", script);
        params.addProperty("returnByValue", true);
        params.addProperty("awaitPromise", true);
        JsonObject response = client.sendCommand("Runtime.evaluate", params, timeoutMs, cancel);
        JsonObject exDetails = JsonUtil.optObject(response, "exceptionDetails");
        if (exDetails != null) {
            String desc = extractRuntimeExceptionMessage(exDetails);
            throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.evalFailed", desc));
        }
        JsonObject result = JsonUtil.optObject(response, "result");
        JsonElement valEl = (result != null) ? result.get("value") : null;
        if ((valEl == null) || !valEl.isJsonPrimitive() || !valEl.getAsJsonPrimitive().isString()) {
            throw new WebAutoException("dom",
                    WebAutoI18n.get("webauto.dom.evalFailed", String.valueOf(valEl)));
        }
        return JsonUtil.parseObject(valEl.getAsString(), "evaluateJson");
    }

    @Override
    public boolean supportsNativeMouseClick() {
        return true;
    }

    @Override
    public void clickPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
        clickPoint(x, y, "left", 1, 0, timeoutMs, cancel);
    }

    @Override
    public void clickPoint(
            double x, double y, String button, int clickCount, int modifiers, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        String normBtn = normalizeCdpMouseButton(button);
        int count = Math.clamp(clickCount, 1, 3);
        dispatchMouse(client, "mouseMoved", x, y, "none", 0, modifiers, timeoutMs, cancel);
        for (int c = 1; c <= count; c++) {
            dispatchMouse(client, "mousePressed", x, y, normBtn, c, modifiers, timeoutMs, cancel);
            dispatchMouse(client, "mouseReleased", x, y, normBtn, c, modifiers, timeoutMs, cancel);
        }
    }

    @Override
    public void hoverPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        dispatchMouse(client, "mouseMoved", x, y, "none", 0, 0, timeoutMs, cancel);
    }

    @Override
    public void dragPoints(
            double fromX, double fromY, double toX, double toY, int steps, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        int safeSteps = Math.clamp(steps, 2, 20);
        dispatchMouse(client, "mouseMoved", fromX, fromY, "none", 0, 0, timeoutMs, cancel);
        dispatchMouse(client, "mousePressed", fromX, fromY, "left", 1, 0, timeoutMs, cancel);
        for (int i = 1; i <= safeSteps; i++) {
            double ratio = (double) i / (double) safeSteps;
            double ix = fromX + ((toX - fromX) * ratio);
            double iy = fromY + ((toY - fromY) * ratio);
            dispatchMouse(client, "mouseMoved", ix, iy, "left", 0, 0, timeoutMs, cancel);
        }
        dispatchMouse(client, "mouseReleased", toX, toY, "left", 1, 0, timeoutMs, cancel);
    }

    @Override
    public boolean supportsNativeKeyPress() {
        return true;
    }

    @Override
    public void pressKey(String key, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        ParsedChord chord = parseChord(key);
        KeyDescriptor desc = describeKey(chord.mainKey());
        int modMask = chord.modifiersMask();

        List<KeyDescriptor> heldModifiers = new ArrayList<>(4);
        if (chord.ctrl()) {
            heldModifiers.add(new KeyDescriptor("Control", "ControlLeft", 17, null));
        }
        if (chord.alt()) {
            heldModifiers.add(new KeyDescriptor("Alt", "AltLeft", 18, null));
        }
        if (chord.shift()) {
            heldModifiers.add(new KeyDescriptor("Shift", "ShiftLeft", 16, null));
        }
        if (chord.meta()) {
            heldModifiers.add(new KeyDescriptor("Meta", "MetaLeft", 91, null));
        }

        for (KeyDescriptor mod : heldModifiers) {
            dispatchKey(client, "rawKeyDown", mod, modMask, false, timeoutMs, cancel);
        }
        boolean includeText = (desc.text != null) && ((modMask & (1 | 2 | 4)) == 0);
        dispatchKey(client, includeText ? "keyDown" : "rawKeyDown", desc, modMask, includeText, timeoutMs, cancel);
        dispatchKey(client, "keyUp", desc, modMask, false, timeoutMs, cancel);
        for (int i = heldModifiers.size() - 1; i >= 0; i--) {
            dispatchKey(client, "keyUp", heldModifiers.get(i), 0, false, timeoutMs, cancel);
        }
    }

    @Override
    public void typeTextNative(String text, long delayMs, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if ((text == null) || text.isEmpty()) {
            return;
        }
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        long stepDelay = Math.clamp(delayMs, 0L, 2000L);
        int i = 0;
        int len = text.length();
        while (i < len) {
            token.checkCancelled();
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\n') {
                pressKey("Enter", timeoutMs, token);
            } else if (cp == '\t') {
                pressKey("Tab", timeoutMs, token);
            } else if ((cp >= 0x20) && (cp <= 0x7E)) {
                char ch = (char) cp;
                KeyDescriptor desc = describeSingleCharKey(ch, String.valueOf(ch));
                dispatchKey(client, "keyDown", desc, 0, true, timeoutMs, token);
                dispatchKey(client, "keyUp", desc, 0, false, timeoutMs, token);
            } else {
                JsonObject ins = new JsonObject();
                ins.addProperty("text", new String(Character.toChars(cp)));
                client.sendCommand("Input.insertText", ins, timeoutMs, token);
            }
            if ((stepDelay > 0L) && (i < len)) {
                token.awaitMillis(stepDelay);
            }
        }
    }

    @Override
    public byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("format", "png");
        params.addProperty("fromSurface", true);
        if (fullPage) {
            params.addProperty("captureBeyondViewport", true);
        }
        return sendScreenshotCommand(client, params, timeoutMs, cancel);
    }

    @Override
    public byte[] captureElementScreenshotPng(
            double x, double y, double width, double height, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if ((width <= 0.0) || (height <= 0.0)) {
            throw new WebAutoException("dom",
                    WebAutoI18n.get("webauto.dom.evalFailed", "Element has zero size"));
        }
        JsonObject clip = new JsonObject();
        clip.addProperty("x", Math.max(0.0, x));
        clip.addProperty("y", Math.max(0.0, y));
        clip.addProperty("width", Math.max(1.0, width));
        clip.addProperty("height", Math.max(1.0, height));
        clip.addProperty("scale", 1);

        JsonObject params = new JsonObject();
        params.addProperty("format", "png");
        params.addProperty("fromSurface", true);
        params.add("clip", clip);
        return sendScreenshotCommand(client, params, timeoutMs, cancel);
    }

    private byte[] sendScreenshotCommand(
            CdpClient client, JsonObject params, long timeoutMs, CancellationToken cancel) {
        JsonObject result = client.sendCommand("Page.captureScreenshot", params, timeoutMs, cancel);
        String base64 = JsonUtil.optString(result, "data");
        if ((base64 == null) || base64.isEmpty()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.rpcError", -1, "Empty screenshot data"));
        }
        return Base64.getDecoder().decode(base64);
    }

    @Override
    public byte[] printToPdf(JsonObject options, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("printBackground",
                (options == null) || JsonUtil.optBoolean(options, "printBackground", true));
        if (options != null) {
            Boolean landscape = JsonUtil.optBoolean(options, "landscape");
            if (landscape != null) {
                params.addProperty("landscape", landscape.booleanValue());
            }
            Boolean headerFooter = JsonUtil.optBoolean(options, "displayHeaderFooter");
            if (headerFooter != null) {
                params.addProperty("displayHeaderFooter", headerFooter.booleanValue());
            }
            Boolean preferCss = JsonUtil.optBoolean(options, "preferCSSPageSize");
            if (preferCss != null) {
                params.addProperty("preferCSSPageSize", preferCss.booleanValue());
            }
            Double scale = JsonUtil.optDouble(options, "scale");
            if (scale != null) {
                params.addProperty("scale", Math.max(0.1, Math.min(2.0, scale.doubleValue())));
            }
            for (String numKey : PDF_NUMERIC_KEYS) {
                Double val = JsonUtil.optDouble(options, numKey);
                if (val != null) {
                    params.addProperty(numKey, Math.max(0.0, val.doubleValue()));
                }
            }
            String pageRanges = JsonUtil.optString(options, "pageRanges");
            if ((pageRanges != null) && !pageRanges.isBlank()) {
                params.addProperty("pageRanges", pageRanges.trim());
            }
        }
        JsonObject result = client.sendCommand("Page.printToPDF", params, timeoutMs, cancel);
        String base64 = JsonUtil.optString(result, "data");
        if ((base64 == null) || base64.isEmpty()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.rpcError", -1, "Empty PDF data"));
        }
        return Base64.getDecoder().decode(base64);
    }

    @Override
    public void uploadFile(String targetSelector, Path localFile, long timeoutMs, CancellationToken cancel) {
        uploadFile(List.of(), targetSelector, localFile, timeoutMs, cancel);
    }

    void uploadFile(
            List<String> framePath, String targetSelector, Path localFile, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if (localFile == null) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.path.incorrect", "null"));
        }
        Path normalizedFile = localFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalizedFile)) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.sandbox.notRegularFile", "uploadFile", normalizedFile));
        }

        JsonObject evalParams = new JsonObject();
        evalParams.addProperty("expression", WebAutoDomScript.resolveFileInputScript(framePath, targetSelector));
        evalParams.addProperty("returnByValue", false);
        JsonObject response = client.sendCommand("Runtime.evaluate", evalParams, timeoutMs, cancel);
        JsonObject exDetails = JsonUtil.optObject(response, "exceptionDetails");
        if (exDetails != null) {
            String desc = extractRuntimeExceptionMessage(exDetails);
            if (desc.contains("__WA_NOT_FOUND__")) {
                throw new WebAutoException("not_found", WebAutoI18n.get("webauto.dom.elementNotFound", targetSelector));
            }
            if (desc.contains("__WA_NOT_FILE_INPUT__")) {
                throw new WebAutoException("validation",
                        WebAutoI18n.get("webauto.dom.evalFailed", "Target is not <input type=\"file\">"));
            }
            throw new WebAutoException("dom", WebAutoI18n.get("webauto.dom.evalFailed", desc));
        }
        JsonObject result = JsonUtil.optObject(response, "result");
        String objectId = (result != null) ? JsonUtil.optString(result, "objectId") : null;
        if ((objectId == null) || objectId.isBlank()) {
            throw new WebAutoException("not_found", WebAutoI18n.get("webauto.dom.elementNotFound", targetSelector));
        }

        try {
            JsonArray filesArr = new JsonArray();
            filesArr.add(normalizedFile.toString());
            JsonObject uploadParams = new JsonObject();
            uploadParams.add("files", filesArr);
            uploadParams.addProperty("objectId", objectId);
            client.sendCommand("DOM.setFileInputFiles", uploadParams, timeoutMs, cancel);
        } finally {
            try {
                JsonObject releaseParams = new JsonObject();
                releaseParams.addProperty("objectId", objectId);
                client.sendCommand("Runtime.releaseObject", releaseParams, 2000L, CancellationToken.NONE);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void setViewport(int width, int height, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("width", Math.clamp(width, 320, 4096));
        params.addProperty("height", Math.clamp(height, 240, 4096));
        params.addProperty("deviceScaleFactor", 1);
        params.addProperty("mobile", false);
        client.sendCommand("Emulation.setDeviceMetricsOverride", params, timeoutMs, cancel);
    }

    @Override
    public JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject res = client.sendCommand("Network.getCookies", new JsonObject(), timeoutMs, cancel);
        JsonArray cookies = JsonUtil.optArray(res, "cookies");
        return (cookies != null) ? cookies : new JsonArray();
    }

    @Override
    public void clearCookies(long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        client.sendCommand("Network.clearBrowserCookies", new JsonObject(), timeoutMs, cancel);
    }

    @Override
    public void setCookies(JsonArray cookies, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if ((cookies == null) || cookies.isEmpty()) {
            return;
        }
        String fallbackUrl = null;
        JsonArray sanitized = new JsonArray();
        for (int i = 0; i < cookies.size(); i++) {
            JsonElement el = cookies.get(i);
            if ((el == null) || !el.isJsonObject()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", String.valueOf(el)));
            }
            JsonObject raw = el.getAsJsonObject();
            String name = JsonUtil.optString(raw, "name");
            if ((name == null) || name.trim().isEmpty()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", "name"));
            }
            String url = JsonUtil.optString(raw, "url");
            String domain = JsonUtil.optString(raw, "domain");
            if ((url != null) && !url.isBlank()) {
                policy_.validateNavigationUrl(url.trim());
            }
            if ((domain != null) && !domain.isBlank()) {
                policy_.validateCookieDomain(domain.trim());
            }
            JsonObject copy = raw.deepCopy();
            if (((url == null) || url.isBlank()) && ((domain == null) || domain.isBlank())) {
                if (fallbackUrl == null) {
                    String curUrl = pageInfo(timeoutMs, cancel).url();
                    if ((curUrl != null) && !curUrl.isBlank() && !"about:blank".equalsIgnoreCase(curUrl)) {
                        policy_.validateNavigationUrl(curUrl);
                        fallbackUrl = curUrl;
                    } else {
                        throw new WebAutoException("validation",
                                WebAutoI18n.get("webauto.cookie.invalid", "url/domain"));
                    }
                }
                copy.addProperty("url", fallbackUrl);
            }
            sanitized.add(copy);
        }
        JsonObject params = new JsonObject();
        params.add("cookies", sanitized);
        JsonObject res = client.sendCommand("Network.setCookies", params, timeoutMs, cancel);
        if (res.has("success") && !JsonUtil.optBoolean(res, "success", true)) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cookie.invalid", "Network.setCookies"));
        }
    }

    @Override
    public void deleteCookie(
            String name, String url, String domain, String path, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if ((name == null) || name.trim().isEmpty()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", "name"));
        }
        JsonObject params = new JsonObject();
        params.addProperty("name", name.trim());
        if ((url != null) && !url.isBlank()) {
            policy_.validateNavigationUrl(url.trim());
            params.addProperty("url", url.trim());
        }
        if ((domain != null) && !domain.isBlank()) {
            policy_.validateCookieDomain(domain.trim());
            params.addProperty("domain", domain.trim());
        }
        if ((path != null) && !path.isBlank()) {
            params.addProperty("path", path.trim());
        }
        if (!params.has("url") && !params.has("domain")) {
            String curUrl = pageInfo(timeoutMs, cancel).url();
            if ((curUrl != null) && !curUrl.isBlank() && !"about:blank".equalsIgnoreCase(curUrl)) {
                policy_.validateNavigationUrl(curUrl);
                params.addProperty("url", curUrl);
            }
        }
        client.sendCommand("Network.deleteCookies", params, timeoutMs, cancel);
    }

    @Override
    public void setDialogPolicy(String action, String promptText, boolean once) {
        String norm = (action != null) ? action.trim().toLowerCase(Locale.ROOT) : "dismiss";
        if ("manual".equals(norm) || "none".equals(norm)) {
            dialogPolicy_.set(null);
            defaultDialogPolicy_.set(null);
            return;
        }
        boolean accept;
        if ("accept".equals(norm) || "ok".equals(norm) || "true".equals(norm)) {
            accept = true;
        } else if ("dismiss".equals(norm) || "cancel".equals(norm) || "false".equals(norm)) {
            accept = false;
        } else {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.json.fieldString", "action"));
        }
        DialogPolicy next = new DialogPolicy(accept, promptText, once);
        if (!once) {
            defaultDialogPolicy_.set(next);
        }
        dialogPolicy_.set(next);
    }

    @Override
    public JsonArray getDialogsJson() {
        JsonArray arr = new JsonArray();
        synchronized (dialogHistory_) {
            for (JsonObject entry : dialogHistory_) {
                arr.add(entry.deepCopy());
            }
        }
        return arr;
    }

    @Override
    public void setExtraHeaders(Map<String, String> headers, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        Map<String, String> validated = new LinkedHashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String k = (e.getKey() != null) ? e.getKey().trim() : "";
                String v = (e.getValue() != null) ? e.getValue() : "";
                if (k.isEmpty() || containsControlOrCrLf(k) || containsControlOrCrLf(v)) {
                    throw new WebAutoException("validation", WebAutoI18n.get("webauto.header.invalid", k));
                }
                validated.put(k, v);
            }
        }
        Map<String, String> immutable = Map.copyOf(validated);
        extraHeaders_ = immutable;
        applyExtraHeaders(client, immutable, timeoutMs, cancel);
    }

    private void applyExtraHeaders(
            CdpClient client, Map<String, String> headers, long timeoutMs, CancellationToken cancel) {
        JsonObject hdrObj = new JsonObject();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            hdrObj.addProperty(e.getKey(), e.getValue());
        }
        JsonObject params = new JsonObject();
        params.add("headers", hdrObj);
        client.sendCommand("Network.setExtraHTTPHeaders", params, timeoutMs, cancel);
    }

    @Override
    public boolean supportsNetworkIdleTracking() {
        return true;
    }

    @Override
    public int inFlightRequestCount() {
        return inFlightRequests_.size();
    }

    @Override
    public long lastNetworkActivityNanos() {
        return lastNetworkActivityNanos_.get();
    }

    @Override
    public JsonObject waitForResponse(JsonObject condition, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        JsonObject cond = (condition != null) ? condition : new JsonObject();
        String urlContains = JsonUtil.optString(cond, "urlContains");
        String urlRegexStr = JsonUtil.optString(cond, "urlRegex");
        Pattern urlRegex = null;
        if ((urlRegexStr != null) && !urlRegexStr.isBlank()) {
            try {
                urlRegex = Pattern.compile(urlRegexStr);
            } catch (PatternSyntaxException ex) {
                throw new WebAutoException("validation", ex.getMessage(), ex);
            }
        }
        Integer status = JsonUtil.optInt(cond, "status");
        String method = JsonUtil.optString(cond, "method");
        boolean includePast = JsonUtil.optBoolean(cond, "includePast", false);
        boolean includeBody = JsonUtil.optBoolean(cond, "includeBody", false);

        ResponseWaiter waiter = new ResponseWaiter(urlContains, urlRegex, status, method);
        if (includePast) {
            ResponseRecord past = findRecentResponse(waiter);
            if (past != null) {
                return buildResponsePayload(client, past, includeBody, timeoutMs, token);
            }
        }

        long eff = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;
        long startNanos = System.nanoTime();
        responseWaiters_.add(waiter);
        CancellationToken.Handle cancelHook = token.onCancel(() -> waiter.future.cancel(true));
        try {
            ResponseRecord matched = waiter.future.get(eff, TimeUnit.MILLISECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            long remainingMs = Math.max(1000L, eff - elapsedMs);
            return buildResponsePayload(client, matched, includeBody, remainingMs, token);
        } catch (TimeoutException ex) {
            throw new WebAutoException("timeout", WebAutoI18n.get("webauto.dom.waitTimeout", eff), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            throw new WebAutoException("cdp", ex.getMessage(), ex);
        } finally {
            cancelHook.close();
            responseWaiters_.remove(waiter);
        }
    }

    private ResponseRecord findRecentResponse(ResponseWaiter waiter) {
        synchronized (recentResponses_) {
            for (ResponseRecord rec : recentResponses_) {
                if (waiter.matches(rec)) {
                    return rec;
                }
            }
        }
        return null;
    }

    private JsonObject buildResponsePayload(
            CdpClient client,
            ResponseRecord rec,
            boolean includeBody,
            long timeoutMs,
            CancellationToken cancel) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("url", rec.url());
        out.addProperty("method", rec.method());
        out.addProperty("status", rec.status());
        out.addProperty("statusText", rec.statusText());
        out.addProperty("mimeType", rec.mimeType());
        out.add("headers", (rec.headers() != null) ? rec.headers() : new JsonObject());
        out.addProperty("timestamp", rec.timestamp());
        if (includeBody && !rec.requestId().isBlank()) {
            CompletableFuture<Void> doneFuture = loadingFinishedFutures_.get(rec.requestId());
            if (doneFuture != null) {
                CancellationToken.Handle hook = (cancel != null)
                        ? cancel.onCancel(() -> doneFuture.cancel(false))
                        : () -> {};
                try {
                    doneFuture.get(Math.min(Math.max(timeoutMs, 500L), 5000L), TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
                } catch (java.util.concurrent.CancellationException ex) {
                    if ((cancel != null) && cancel.isCancelled()) {
                        throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
                    }
                } catch (TimeoutException | ExecutionException ignored) {
                } finally {
                    hook.close();
                }
            }
            try {
                JsonObject bp = new JsonObject();
                bp.addProperty("requestId", rec.requestId());
                JsonObject bodyRes = client.sendCommand("Network.getResponseBody", bp, Math.min(timeoutMs, 5000L), cancel);
                String body = JsonUtil.optString(bodyRes, "body", "");
                boolean base64 = JsonUtil.optBoolean(bodyRes, "base64Encoded", false);
                if (body.length() > MAX_RESPONSE_BODY_CHARS) {
                    body = JsonUtil.truncate(body, MAX_RESPONSE_BODY_CHARS);
                    out.addProperty("bodyTruncated", true);
                }
                out.addProperty("body", body);
                out.addProperty("base64Encoded", base64);
            } catch (RuntimeException ex) {
                if ((ex instanceof WebAutoException wae) && "cancelled".equals(wae.code())) {
                    throw ex;
                }
                out.addProperty("bodyError", ex.getMessage());
            }
        }
        return out;
    }

    @Override
    public void setDownloadDir(Path downloadDir, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        if (downloadDir == null) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.path.incorrect", "null"));
        }
        Path norm = downloadDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(norm);
        } catch (Exception ex) {
            throw new WebAutoException("io", ex.getMessage(), ex);
        }
        downloadDir_ = norm;
        JsonObject params = new JsonObject();
        params.addProperty("behavior", "allow");
        params.addProperty("downloadPath", norm.toString());
        params.addProperty("eventsEnabled", true);
        client.sendCommand("Browser.setDownloadBehavior", params, timeoutMs, cancel);
    }

    @Override
    public JsonObject waitForDownload(JsonObject options, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        Path dir = downloadDir_;
        if (dir == null) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.download.notConfigured", config_.sessionId()));
        }
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        JsonObject opts = (options != null) ? options : new JsonObject();
        String filenameContains = JsonUtil.optString(opts, "filenameContains");
        long eff = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(eff);

        Semaphore signal = new Semaphore(0);
        Runnable notify = signal::release;
        downloadWaiters_.add(notify);
        CancellationToken.Handle cancelHook = token.onCancel(signal::release);
        try {
            while (true) {
                signal.drainPermits();
                token.checkCancelled();
                DownloadEntry matched = findFinishedDownload(filenameContains);
                if (matched != null) {
                    if ("canceled".equalsIgnoreCase(matched.state)) {
                        throw new WebAutoException("download",
                                WebAutoI18n.get("webauto.download.canceled", matched.suggestedFilename));
                    }
                    Path resolved = resolveDownloadedFile(dir, matched);
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("guid", matched.guid);
                    out.addProperty("filename", matched.suggestedFilename);
                    out.addProperty("path", resolved.toString());
                    out.addProperty("url", matched.url);
                    out.addProperty("state", matched.state);
                    out.addProperty("bytes", (matched.totalBytes > 0L) ? matched.totalBytes : matched.receivedBytes);
                    return out;
                }
                long remainingNs = deadline - System.nanoTime();
                if (remainingNs <= 0L) {
                    throw new WebAutoException("timeout", WebAutoI18n.get("webauto.dom.waitTimeout", eff));
                }
                long waitMs = Math.min(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)), 500L);
                try {
                    signal.tryAcquire(waitMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    token.checkCancelled();
                }
            }
        } finally {
            cancelHook.close();
            downloadWaiters_.remove(notify);
        }
    }

    private DownloadEntry findFinishedDownload(String filenameContains) {
        List<String> guids;
        synchronized (downloadOrder_) {
            guids = new ArrayList<>(downloadOrder_);
        }
        for (int i = guids.size() - 1; i >= 0; i--) {
            DownloadEntry entry = downloads_.get(guids.get(i));
            if (entry == null) {
                continue;
            }
            if ((filenameContains != null) && !filenameContains.isBlank()
                    && !entry.suggestedFilename.contains(filenameContains)) {
                continue;
            }
            if ("completed".equalsIgnoreCase(entry.state) || "canceled".equalsIgnoreCase(entry.state)) {
                return entry;
            }
        }
        return null;
    }

    static Path resolveDownloadedFile(Path dir, DownloadEntry entry) {
        Path normalizedDir = dir.toAbsolutePath().normalize();
        if ((entry.filePath != null) && !entry.filePath.isBlank()) {
            Path p = Path.of(entry.filePath);
            if (p.isAbsolute() && p.normalize().startsWith(normalizedDir)) {
                return p.normalize();
            }
        }
        if (isSafeDownloadBasename(entry.suggestedFilename)) {
            Path cand = normalizedDir.resolve(entry.suggestedFilename).normalize();
            if (cand.startsWith(normalizedDir) && Files.exists(cand)) {
                return cand;
            }
        }
        if (isSafeDownloadBasename(entry.guid)) {
            Path byGuid = normalizedDir.resolve(entry.guid).normalize();
            if (byGuid.startsWith(normalizedDir) && Files.exists(byGuid)) {
                return byGuid;
            }
        }
        String fallbackName = sanitizeDownloadBasename(entry.suggestedFilename);
        if (fallbackName == null) {
            fallbackName = sanitizeDownloadBasename(entry.guid);
        }
        if (fallbackName == null) {
            fallbackName = "download.bin";
        }
        Path fallback = normalizedDir.resolve(fallbackName).normalize();
        if (!fallback.startsWith(normalizedDir) || fallback.equals(normalizedDir)) {
            return normalizedDir.resolve("download.bin");
        }
        return fallback;
    }

    private static boolean isSafeDownloadBasename(String name) {
        if ((name == null) || name.isBlank() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        return (name.indexOf('/') < 0) && (name.indexOf('\\') < 0)
                && (name.indexOf(':') < 0) && (name.indexOf('\0') < 0);
    }

    private static String sanitizeDownloadBasename(String raw) {
        if (isSafeDownloadBasename(raw)) {
            return raw.trim();
        }
        return null;
    }

    @Override
    public JsonArray listTabs(long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject res = client.sendCommand("Target.getTargets", new JsonObject(), timeoutMs, cancel);
        JsonArray targetInfos = JsonUtil.optArray(res, "targetInfos");
        JsonArray out = new JsonArray();
        String activeId = activeTargetId_;
        if (targetInfos != null) {
            for (int i = 0; i < targetInfos.size(); i++) {
                JsonElement el = targetInfos.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    continue;
                }
                JsonObject info = el.getAsJsonObject();
                String type = JsonUtil.optString(info, "type", "");
                if (!"page".equalsIgnoreCase(type)) {
                    continue;
                }
                String targetId = JsonUtil.optString(info, "targetId", "");
                if (targetId.isEmpty()) {
                    continue;
                }
                JsonObject item = new JsonObject();
                item.addProperty("tabId", targetId);
                item.addProperty("url", JsonUtil.optString(info, "url", ""));
                item.addProperty("title", JsonUtil.optString(info, "title", ""));
                item.addProperty("active", targetId.equals(activeId));
                out.add(item);
            }
        }
        if (out.isEmpty()) {
            PageInfo cur = pageInfo(timeoutMs, cancel);
            JsonObject single = new JsonObject();
            single.addProperty("tabId", ((activeId != null) && !activeId.isBlank()) ? activeId : "main");
            single.addProperty("url", cur.url());
            single.addProperty("title", cur.title());
            single.addProperty("active", true);
            out.add(single);
        }
        return out;
    }

    @Override
    public JsonObject newTab(String url, boolean switchToTab, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        String targetUrl = ((url == null) || url.isBlank()) ? "about:blank" : url.trim();
        policy_.validateNavigationUrl(targetUrl);

        JsonObject params = new JsonObject();
        params.addProperty("url", targetUrl);
        JsonObject created = client.sendCommand("Target.createTarget", params, timeoutMs, cancel);
        String newTargetId = JsonUtil.optString(created, "targetId");
        if ((newTargetId == null) || newTargetId.isBlank()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.rpcError", -1, "Missing targetId"));
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("tabId", newTargetId);
        out.addProperty("url", targetUrl);
        out.addProperty("switched", switchToTab);
        if (switchToTab) {
            JsonObject switched = switchTab(newTargetId, timeoutMs, cancel);
            out.addProperty("url", JsonUtil.optString(switched, "url", targetUrl));
            out.addProperty("title", JsonUtil.optString(switched, "title", ""));
        }
        return out;
    }

    @Override
    public JsonObject switchTab(String tabId, long timeoutMs, CancellationToken cancel) {
        if ((tabId == null) || tabId.isBlank()) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.tab.notFound", String.valueOf(tabId)));
        }
        String wantedId = tabId.trim();
        synchronized (tabSwitchLock_) {
            CdpClient oldClient = ensureOpen(cancel);
            JsonArray tabs = listTabs(timeoutMs, cancel);
            boolean exists = false;
            for (int i = 0; i < tabs.size(); i++) {
                JsonObject t = tabs.get(i).getAsJsonObject();
                if (wantedId.equals(JsonUtil.optString(t, "tabId"))) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                throw new WebAutoException("not_found", WebAutoI18n.get("webauto.tab.notFound", wantedId));
            }
            if (wantedId.equals(activeTargetId_)) {
                JsonObject act = new JsonObject();
                act.addProperty("targetId", wantedId);
                try {
                    oldClient.sendCommand("Target.activateTarget", act, timeoutMs, cancel);
                } catch (RuntimeException ignored) {
                }
                PageInfo info = pageInfo(timeoutMs, cancel);
                JsonObject out = info.toJsonObject();
                out.addProperty("ok", true);
                out.addProperty("tabId", wantedId);
                return out;
            }

            URI nextWsUri = resolveTabWebSocketUri(wantedId, oldClient.wsUri());
            policy_.validateCdpUrl(nextWsUri.toString());

            JsonObject act = new JsonObject();
            act.addProperty("targetId", wantedId);
            oldClient.sendCommand("Target.activateTarget", act, timeoutMs, cancel);

            CdpClient nextClient = CdpClient.connect(nextWsUri, timeoutMs, cancel);
            String oldTargetId = activeTargetId_;
            try {
                inFlightRequests_.clear();
                loadingFinishedFutures_.clear();
                client_.set(nextClient);
                activeTargetId_ = wantedId;
                configureClient(nextClient, timeoutMs, cancel);
                if (downloadDir_ != null) {
                    try {
                        setDownloadDir(downloadDir_, timeoutMs, cancel);
                    } catch (RuntimeException ignored) {
                    }
                }
                reattachDebuggerToClient(nextClient);
            } catch (RuntimeException ex) {
                activeTargetId_ = oldTargetId;
                client_.set(oldClient);
                nextClient.close();
                try {
                    configureClient(oldClient, Math.min(timeoutMs, 3000L), CancellationToken.NONE);
                } catch (RuntimeException ignored) {
                }
                throw ex;
            }
            oldClient.close();

            PageInfo info = pageInfo(timeoutMs, cancel);
            JsonObject out = info.toJsonObject();
            out.addProperty("ok", true);
            out.addProperty("tabId", wantedId);
            return out;
        }
    }

    @Override
    public JsonObject closeTab(String tabId, long timeoutMs, CancellationToken cancel) {
        synchronized (tabSwitchLock_) {
            ensureOpen(cancel);
            JsonArray tabs = listTabs(timeoutMs, cancel);
            if (tabs.size() <= 1) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.tab.cannotCloseLast"));
            }
            String targetToClose = ((tabId == null) || tabId.isBlank()) ? activeTargetId_ : tabId.trim();
            boolean exists = false;
            String fallbackTabId = null;
            for (int i = 0; i < tabs.size(); i++) {
                JsonObject t = tabs.get(i).getAsJsonObject();
                String id = JsonUtil.optString(t, "tabId");
                if (targetToClose.equals(id)) {
                    exists = true;
                } else if (fallbackTabId == null) {
                    fallbackTabId = id;
                }
            }
            if (!exists || (fallbackTabId == null)) {
                throw new WebAutoException("not_found", WebAutoI18n.get("webauto.tab.notFound", targetToClose));
            }
            if (targetToClose.equals(activeTargetId_)) {
                switchTab(fallbackTabId, timeoutMs, cancel);
            }
            CdpClient current = ensureOpen(cancel);
            JsonObject params = new JsonObject();
            params.addProperty("targetId", targetToClose);
            current.sendCommand("Target.closeTarget", params, timeoutMs, cancel);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("closedTabId", targetToClose);
            out.addProperty("activeTabId", activeTargetId_);
            return out;
        }
    }

    private URI resolveTabWebSocketUri(String targetId, URI currentWsUri) {
        URI httpBase = baseHttpUri_;
        if (httpBase != null) {
            try {
                HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2));
                if (WebAutoPolicy.isLoopbackHost(httpBase.getHost())) {
                    builder.proxy(HttpClient.Builder.NO_PROXY);
                }
                try (HttpClient http = builder.build()) {
                    HttpRequest req = HttpRequest.newBuilder(httpBase.resolve("/json/list"))
                            .timeout(Duration.ofSeconds(2)).GET().build();
                    HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                    if ((resp.statusCode() >= 200) && (resp.statusCode() < 300)) {
                        JsonArray arr = JsonUtil.parseArray(resp.body(), "json/list");
                        for (int i = 0; i < arr.size(); i++) {
                            JsonObject obj = arr.get(i).getAsJsonObject();
                            if (targetId.equals(JsonUtil.optString(obj, "id"))) {
                                String ws = JsonUtil.optString(obj, "webSocketDebuggerUrl");
                                if ((ws != null) && !ws.isBlank()) {
                                    return URI.create(ws.trim());
                                }
                            }
                        }
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
            }
        }
        String path = (currentWsUri.getPath() != null) ? currentWsUri.getPath() : "";
        Matcher m = PAGE_WS_PATH.matcher(path);
        String nextPath = m.matches() ? (m.group(1) + targetId) : ("/devtools/page/" + targetId);
        try {
            return new URI(currentWsUri.getScheme(), currentWsUri.getUserInfo(),
                    currentWsUri.getHost(), currentWsUri.getPort(), nextPath, null, null);
        } catch (Exception ex) {
            throw new WebAutoException("cdp", ex.getMessage(), ex);
        }
    }

    @Override
    public void show() {
        visible_ = true;
        CdpClient client = currentClient();
        if (client == null) {
            return;
        }
        try {
            setWindowState(client, "normal");
        } catch (RuntimeException ignored) {
        }
        try {
            client.sendCommand("Page.bringToFront", new JsonObject(), 3000L, CancellationToken.NONE);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void hide() {
        visible_ = false;
        CdpClient client = currentClient();
        if (client == null) {
            return;
        }
        try {
            setWindowState(client, "minimized");
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void applyTheme(String theme) {
        // CDP browser windows use OS / page styling cleanly.
    }

    @Override
    public void updateLocale(Locale locale) {
        // Browser UI is controlled externally by Chrome / Edge.
    }

    @Override
    public AutoCloseable attachDebugger(String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
        CdpClient client = currentClient();
        if ((agentSource == null) || agentSource.isBlank() || (listener == null)
                || closed_.get() || (client == null) || !client.isOpen()) {
            return () -> {
            };
        }
        CdpDebugAttachment att = new CdpDebugAttachment(agentSource, listener);
        CdpDebugAttachment previous = debugAttachment_.getAndSet(att);
        if (previous != null) {
            previous.detach();
        }
        installDebuggerOnClient(att, client);
        return att;
    }

    private void reattachDebuggerToClient(CdpClient client) {
        CdpDebugAttachment att = debugAttachment_.get();
        if ((att != null) && !att.detached_.get() && (client != null) && client.isOpen()) {
            att.closeSubscriptions();
            installDebuggerOnClient(att, client);
        }
    }

    private void installDebuggerOnClient(CdpDebugAttachment att, CdpClient client) {
        att.bindingSub_ = client.addEventListener("Runtime.bindingCalled", params -> {
            if (att.detached_.get() || closed_.get()) {
                return;
            }
            if (!"__dbg_cdp_up".equals(JsonUtil.optString(params, "name"))) {
                return;
            }
            String rawPayload = JsonUtil.optString(params, "payload");
            JsonObject env = JsonUtil.tryParseObject(rawPayload);
            if (env == null) {
                return;
            }
            String kind = JsonUtil.optString(env, "k");
            String payload = JsonUtil.optString(env, "p");
            if ((kind == null) || !ALLOWED_DEBUG_KINDS.contains(kind)
                    || (payload == null) || payload.isEmpty() || (payload.length() > MAX_DEBUG_PAYLOAD_CHARS)) {
                return;
            }
            try {
                att.notifyExecutor_.execute(() -> {
                    if (!att.detached_.get() && !closed_.get()) {
                        try {
                            att.listener_.onAgentMessage(kind, payload);
                        } catch (RuntimeException ignored) {
                        }
                    }
                });
            } catch (RejectedExecutionException ignored) {
            }
        });
        att.loadSub_ = client.addEventListener("Page.loadEventFired", params -> scheduleCdpNavigated(att));
        att.sameDocSub_ = client.addEventListener("Page.navigatedWithinDocument", params -> scheduleCdpNavigated(att));

        try {
            debugCmdExecutor_.execute(() -> {
                if (att.detached_.get() || closed_.get() || !client.isOpen()) {
                    return;
                }
                try {
                    JsonObject bindParams = new JsonObject();
                    bindParams.addProperty("name", "__dbg_cdp_up");
                    client.sendCommand("Runtime.addBinding", bindParams, 5000L, CancellationToken.NONE);

                    String bootstrap = buildCdpBootstrap(att.agentSource_, att.recording_.get());
                    JsonObject addDocParams = new JsonObject();
                    addDocParams.addProperty("source", bootstrap);
                    JsonObject addDocRes = client.sendCommand(
                            "Page.addScriptToEvaluateOnNewDocument", addDocParams, 5000L, CancellationToken.NONE);
                    att.newDocumentScriptId_ = JsonUtil.optString(addDocRes, "identifier");

                    JsonObject evalParams = new JsonObject();
                    evalParams.addProperty("expression", bootstrap);
                    evalParams.addProperty("returnByValue", true);
                    client.sendCommand("Runtime.evaluate", evalParams, 5000L, CancellationToken.NONE);
                } catch (RuntimeException ignored) {
                }
            });
        } catch (RejectedExecutionException ex) {
            att.detach();
        }
    }

    @Override
    public boolean dispatchAgentCommand(String id, String name, String argsJson) {
        CdpDebugAttachment att = debugAttachment_.get();
        CdpClient client = currentClient();
        if (closed_.get() || (client == null) || !client.isOpen() || (att == null) || att.detached_.get()
                || (id == null) || !ScriptFunction.isValid(name)) {
            return false;
        }
        String safeArgs = (argsJson != null) ? argsJson : "{}";
        try {
            debugCmdExecutor_.execute(() -> {
                CdpClient liveClient = currentClient();
                if (att.detached_.get() || closed_.get() || (liveClient == null) || !liveClient.isOpen()) {
                    return;
                }
                try {
                    String expr = "(function () {\n"
                            + "if (!(window.__dbg && window.__dbg.alive)) {\n"
                            + buildCdpBootstrap(att.agentSource_, att.recording_.get())
                            + "\n}\n"
                            + "if (window.__dbg && window.__dbg.exec) {\n"
                            + "  window.__dbg.exec(" + ScriptValue.literal(id, 256)
                            + "," + ScriptValue.literal(name, 256)
                            + "," + ScriptValue.literal(safeArgs, MAX_DEBUG_PAYLOAD_CHARS) + ");\n"
                            + "}\n})();";
                    JsonObject evalParams = new JsonObject();
                    evalParams.addProperty("expression", expr);
                    evalParams.addProperty("returnByValue", true);
                    liveClient.sendCommand("Runtime.evaluate", evalParams, 5000L, CancellationToken.NONE);
                } catch (RuntimeException ignored) {
                }
            });
            return true;
        } catch (RejectedExecutionException ex) {
            return false;
        }
    }

    @Override
    public boolean setDebuggerRecording(boolean active) {
        CdpDebugAttachment att = debugAttachment_.get();
        CdpClient client = currentClient();
        if (closed_.get() || (client == null) || !client.isOpen() || (att == null) || att.detached_.get()) {
            return false;
        }
        att.recording_.set(active);
        try {
            debugCmdExecutor_.execute(() -> {
                CdpClient liveClient = currentClient();
                if (att.detached_.get() || closed_.get() || (liveClient == null) || !liveClient.isOpen()) {
                    return;
                }
                try {
                    String oldId = att.newDocumentScriptId_;
                    if ((oldId != null) && !oldId.isBlank()) {
                        JsonObject rem = new JsonObject();
                        rem.addProperty("identifier", oldId);
                        try {
                            liveClient.sendCommand("Page.removeScriptToEvaluateOnNewDocument", rem,
                                    3000L, CancellationToken.NONE);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    String bootstrap = buildCdpBootstrap(att.agentSource_, active);
                    JsonObject addDoc = new JsonObject();
                    addDoc.addProperty("source", bootstrap);
                    JsonObject addRes = liveClient.sendCommand(
                            "Page.addScriptToEvaluateOnNewDocument", addDoc, 5000L, CancellationToken.NONE);
                    att.newDocumentScriptId_ = JsonUtil.optString(addRes, "identifier");

                    JsonObject eval = new JsonObject();
                    eval.addProperty("expression",
                            "if (window.__dbg && window.__dbg.record) { window.__dbg.record(" + active + "); }");
                    eval.addProperty("returnByValue", true);
                    liveClient.sendCommand("Runtime.evaluate", eval, 5000L, CancellationToken.NONE);
                } catch (RuntimeException ignored) {
                }
            });
            return true;
        } catch (RejectedExecutionException ex) {
            return false;
        }
    }

    private void scheduleCdpNavigated(CdpDebugAttachment att) {
        if ((att == null) || att.detached_.get() || closed_.get()) {
            return;
        }
        CdpClient client = currentClient();
        if ((client == null) || !client.isOpen()) {
            return;
        }
        try {
            att.notifyExecutor_.execute(() -> {
                CdpClient liveClient = currentClient();
                if (att.detached_.get() || closed_.get() || (liveClient == null) || !liveClient.isOpen()) {
                    return;
                }
                String url = "";
                String title = "";
                try {
                    PageInfo info = pageInfo(3000L, CancellationToken.NONE);
                    url = info.url();
                    title = info.title();
                } catch (RuntimeException ignored) {
                }
                if (!att.detached_.get() && !closed_.get()) {
                    try {
                        att.listener_.onPageNavigated(url, title);
                    } catch (RuntimeException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static String buildCdpBootstrap(String agentSource, boolean recording) {
        StringBuilder sb = new StringBuilder(agentSource.length() + 256);
        sb.append("try {\n");
        sb.append(agentSource);
        sb.append("\nif (window.__dbg) {\n");
        sb.append("  window.__dbg.hook(true);\n");
        sb.append("  if (window.__dbg.record) { window.__dbg.record(").append(recording).append("); }\n");
        sb.append("}\n} catch (__dbgErr) {}\n");
        return sb.toString();
    }

    @Override
    public void close() {
        if (!closed_.compareAndSet(false, true)) {
            return;
        }
        CdpDebugAttachment att = debugAttachment_.getAndSet(null);
        if (att != null) {
            att.closeWithSessionClosed(config_.sessionId());
        }
        debugCmdExecutor_.shutdownNow();
        synchronized (clientSubscriptions_) {
            closeClientSubscriptionsLocked();
        }
        for (ResponseWaiter w : responseWaiters_) {
            w.future.cancel(false);
        }
        responseWaiters_.clear();
        CdpClient client = client_.getAndSet(null);
        if ((process_ != null) && process_.isAlive() && (client != null) && client.isOpen()) {
            try {
                client.sendCommand("Browser.close", new JsonObject(), 1500L, CancellationToken.NONE);
            } catch (RuntimeException ignored) {
            }
        }
        if (client != null) {
            client.close();
        }
        CdpBrowserLauncher.cleanupManagedProcess(process_, tempUserDataDir_);
    }

    private void enableDocumentFetchPolicy(CdpClient client, long timeoutMs, CancellationToken cancel) {
        JsonObject docPattern = new JsonObject();
        docPattern.addProperty("requestStage", "Request");
        docPattern.addProperty("resourceType", "Document");
        JsonArray patterns = new JsonArray();
        patterns.add(docPattern);
        JsonObject fetchParams = new JsonObject();
        fetchParams.add("patterns", patterns);
        client.sendCommand("Fetch.enable", fetchParams, timeoutMs, cancel);
    }

    private void handlePausedDocumentRequest(CdpClient client, JsonObject params) {
        String requestId = JsonUtil.optString(params, "requestId");
        if ((requestId == null) || requestId.isBlank() || closed_.get()) {
            return;
        }
        JsonObject request = JsonUtil.optObject(params, "request");
        String url = (request != null) ? JsonUtil.optString(request, "url") : null;
        boolean allowed = false;
        if ((url != null) && !url.isBlank()) {
            String trimmed = url.trim();
            if ("about:blank".equalsIgnoreCase(trimmed) || "about:srcdoc".equalsIgnoreCase(trimmed)) {
                allowed = true;
            } else {
                try {
                    policy_.validateNavigationUrl(trimmed);
                    allowed = true;
                } catch (WebAutoException policyEx) {
                    lastPolicyError_.compareAndSet(null, policyEx);
                    allowed = false;
                } catch (RuntimeException ex) {
                    lastPolicyError_.compareAndSet(null, new WebAutoException("policy", ex.getMessage(), ex));
                    allowed = false;
                }
            }
        }
        try {
            if (allowed) {
                JsonObject cont = new JsonObject();
                cont.addProperty("requestId", requestId);
                client.sendCommand("Fetch.continueRequest", cont, 3000L, CancellationToken.NONE);
            } else {
                JsonObject fail = new JsonObject();
                fail.addProperty("requestId", requestId);
                fail.addProperty("errorReason", "BlockedByClient");
                client.sendCommand("Fetch.failRequest", fail, 3000L, CancellationToken.NONE);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void handleDialogOpening(CdpClient client, JsonObject params) {
        String type = JsonUtil.optString(params, "type", "alert");
        String msg = JsonUtil.optString(params, "message", "");
        String defPrompt = JsonUtil.optString(params, "defaultPrompt", "");
        DialogPolicy policy = dialogPolicy_.getAndUpdate(
                p -> ((p != null) && p.once()) ? defaultDialogPolicy_.get() : p);
        if (policy == null) {
            recordDialog(type, msg, defPrompt, "unhandled", null);
            return;
        }
        boolean accept = policy.accept();
        String promptText = (accept && "prompt".equalsIgnoreCase(type))
                ? ((policy.promptText() != null) ? policy.promptText() : defPrompt)
                : null;
        recordDialog(type, msg, defPrompt, accept ? "accept" : "dismiss", promptText);
        try {
            JsonObject reply = new JsonObject();
            reply.addProperty("accept", accept);
            if (promptText != null) {
                reply.addProperty("promptText", promptText);
            }
            client.sendCommand("Page.handleJavaScriptDialog", reply, 3000L, CancellationToken.NONE);
        } catch (RuntimeException ignored) {
        }
    }

    private void recordDialog(
            String type, String message, String defaultPrompt, String handledAction, String promptText) {
        JsonObject entry = new JsonObject();
        entry.addProperty("type", (type != null) ? type : "alert");
        entry.addProperty("message", (message != null) ? message : "");
        if ((defaultPrompt != null) && !defaultPrompt.isEmpty()) {
            entry.addProperty("defaultPrompt", defaultPrompt);
        }
        entry.addProperty("handledAction", handledAction);
        if (promptText != null) {
            entry.addProperty("promptText", promptText);
        }
        entry.addProperty("timestamp", System.currentTimeMillis());
        synchronized (dialogHistory_) {
            while (dialogHistory_.size() >= MAX_DIALOG_HISTORY) {
                dialogHistory_.removeFirst();
            }
            dialogHistory_.addLast(entry);
        }
    }

    private void handleRequestWillBeSent(JsonObject params) {
        lastNetworkActivityNanos_.set(System.nanoTime());
        String requestId = JsonUtil.optString(params, "requestId");
        if ((requestId == null) || requestId.isBlank()) {
            return;
        }
        JsonObject req = JsonUtil.optObject(params, "request");
        String url = (req != null) ? JsonUtil.optString(req, "url", "") : "";
        String method = (req != null) ? JsonUtil.optString(req, "method", "GET") : "GET";
        RequestMeta meta = new RequestMeta(url, method);
        if (requestMetas_.size() >= 1000) {
            trimMapToMaxEntries(requestMetas_, 900);
        }
        if (inFlightRequests_.size() >= 1000) {
            trimMapToMaxEntries(inFlightRequests_, 900);
        }
        if (loadingFinishedFutures_.size() >= 1000) {
            trimCompletedLoadingFutures(loadingFinishedFutures_, 900);
        }
        requestMetas_.put(requestId, meta);
        inFlightRequests_.put(requestId, meta);
        loadingFinishedFutures_.put(requestId, new CompletableFuture<>());
    }

    private void handleResponseReceived(JsonObject params) {
        lastNetworkActivityNanos_.set(System.nanoTime());
        String requestId = JsonUtil.optString(params, "requestId", "");
        JsonObject resp = JsonUtil.optObject(params, "response");
        if (resp == null) {
            return;
        }
        RequestMeta meta = requestMetas_.get(requestId);
        String url = JsonUtil.optString(resp, "url", (meta != null) ? meta.url() : "");
        String method = (meta != null) ? meta.method() : "GET";
        int status = JsonUtil.optInt(resp, "status", 0);
        String statusText = JsonUtil.optString(resp, "statusText", "");
        String mimeType = JsonUtil.optString(resp, "mimeType", "");
        JsonObject headers = JsonUtil.optObject(resp, "headers");
        ResponseRecord rec = new ResponseRecord(
                requestId, url, method, status, statusText, mimeType, headers, System.currentTimeMillis());
        synchronized (recentResponses_) {
            while (recentResponses_.size() >= MAX_RECENT_RESPONSES) {
                recentResponses_.removeFirst();
            }
            recentResponses_.addLast(rec);
        }
        for (ResponseWaiter waiter : responseWaiters_) {
            if (!waiter.future.isDone() && waiter.matches(rec)) {
                waiter.future.complete(rec);
            }
        }
    }

    private void handleLoadingFinished(JsonObject params) {
        lastNetworkActivityNanos_.set(System.nanoTime());
        String requestId = JsonUtil.optString(params, "requestId");
        if ((requestId == null) || requestId.isBlank()) {
            return;
        }
        requestMetas_.remove(requestId);
        inFlightRequests_.remove(requestId);
        CompletableFuture<Void> f = loadingFinishedFutures_.get(requestId);
        if (f != null) {
            f.complete(null);
        }
        if (loadingFinishedFutures_.size() > 1000) {
            trimCompletedLoadingFutures(loadingFinishedFutures_, 900);
        }
    }

    private void handleLoadingFailed(JsonObject params) {
        lastNetworkActivityNanos_.set(System.nanoTime());
        String requestId = JsonUtil.optString(params, "requestId");
        if ((requestId == null) || requestId.isBlank()) {
            return;
        }
        requestMetas_.remove(requestId);
        inFlightRequests_.remove(requestId);
        CompletableFuture<Void> f = loadingFinishedFutures_.remove(requestId);
        if (f != null) {
            f.complete(null);
        }
    }

    private static <K, V> void trimMapToMaxEntries(ConcurrentHashMap<K, V> map, int maxSize) {
        int excess = map.size() - maxSize;
        if (excess <= 0) {
            return;
        }
        var it = map.keySet().iterator();
        while ((excess > 0) && it.hasNext()) {
            if (map.remove(it.next()) != null) {
                excess--;
            }
        }
    }

    private static void trimCompletedLoadingFutures(
            ConcurrentHashMap<String, CompletableFuture<Void>> futures, int maxSize) {
        if (futures.size() <= maxSize) {
            return;
        }
        futures.entrySet().removeIf(entry -> entry.getValue().isDone());
        if (futures.size() > maxSize) {
            trimMapToMaxEntries(futures, maxSize);
        }
    }

    private void handleDownloadWillBegin(JsonObject params) {
        String guid = JsonUtil.optString(params, "guid");
        if ((guid == null) || guid.isBlank()) {
            return;
        }
        DownloadEntry entry = downloads_.computeIfAbsent(guid, k -> {
            synchronized (downloadOrder_) {
                if (downloadOrder_.size() >= 100) {
                    String oldest = downloadOrder_.remove(0);
                    downloads_.remove(oldest);
                }
                downloadOrder_.add(k);
            }
            return new DownloadEntry(k);
        });
        entry.url = JsonUtil.optString(params, "url", entry.url);
        entry.suggestedFilename = JsonUtil.optString(params, "suggestedFilename", entry.suggestedFilename);
        for (Runnable r : downloadWaiters_) {
            r.run();
        }
    }

    private void handleDownloadProgress(JsonObject params) {
        String guid = JsonUtil.optString(params, "guid");
        if ((guid == null) || guid.isBlank()) {
            return;
        }
        DownloadEntry entry = downloads_.computeIfAbsent(guid, k -> {
            synchronized (downloadOrder_) {
                if (downloadOrder_.size() >= 100) {
                    String oldest = downloadOrder_.remove(0);
                    downloads_.remove(oldest);
                }
                downloadOrder_.add(k);
            }
            return new DownloadEntry(k);
        });
        String state = JsonUtil.optString(params, "state");
        if ((state != null) && !state.isBlank()) {
            entry.state = state;
        }
        String filePath = JsonUtil.optString(params, "filePath");
        if ((filePath != null) && !filePath.isBlank()) {
            entry.filePath = filePath;
        }
        if (params.has("totalBytes") && params.get("totalBytes").isJsonPrimitive()) {
            entry.totalBytes = params.get("totalBytes").getAsLong();
        }
        if (params.has("receivedBytes") && params.get("receivedBytes").isJsonPrimitive()) {
            entry.receivedBytes = params.get("receivedBytes").getAsLong();
        }
        for (Runnable r : downloadWaiters_) {
            r.run();
        }
    }

    private void setWindowState(CdpClient client, String windowState) {
        JsonObject win = client.sendCommand("Browser.getWindowForTarget", new JsonObject(), 2000L,
                CancellationToken.NONE);
        int windowId = JsonUtil.optInt(win, "windowId", -1);
        if (windowId < 0) {
            return;
        }
        JsonObject bounds = new JsonObject();
        bounds.addProperty("windowState", windowState);
        JsonObject params = new JsonObject();
        params.addProperty("windowId", windowId);
        params.add("bounds", bounds);
        client.sendCommand("Browser.setWindowBounds", params, 2000L, CancellationToken.NONE);
    }

    private void navigateHistoryOffset(int offset, long timeoutMs, CancellationToken cancel) {
        CdpClient client = ensureOpen(cancel);
        JsonObject history = client.sendCommand("Page.getNavigationHistory", new JsonObject(), timeoutMs, cancel);
        int currentIdx = JsonUtil.optInt(history, "currentIndex", -1);
        JsonArray entries = JsonUtil.optArray(history, "entries");
        int targetIdx = currentIdx + offset;
        if ((entries == null) || (targetIdx < 0) || (targetIdx >= entries.size())) {
            throw new WebAutoException("navigation",
                    WebAutoI18n.get("webauto.dom.evalFailed", "History entry unavailable"));
        }
        JsonObject targetEntry = entries.get(targetIdx).getAsJsonObject();
        String targetUrl = JsonUtil.optString(targetEntry, "url");
        if ((targetUrl != null) && !targetUrl.isBlank()) {
            policy_.validateNavigationUrl(targetUrl);
        }
        int entryId = JsonUtil.optInt(targetEntry, "id", -1);
        if (entryId < 0) {
            throw new WebAutoException("navigation",
                    WebAutoI18n.get("webauto.dom.evalFailed", "Missing history entryId"));
        }
        lastPolicyError_.set(null);
        long startNanos = System.nanoTime();
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        CancellationToken.Handle loadSub = client.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        try {
            JsonObject params = new JsonObject();
            params.addProperty("entryId", entryId);
            client.sendCommand("Page.navigateToHistoryEntry", params, timeoutMs, cancel);
            awaitLoadEvent(client, loadFuture, startNanos, timeoutMs, cancel);
            WebAutoException postPolicyEx = lastPolicyError_.getAndSet(null);
            if (postPolicyEx != null) {
                throw postPolicyEx;
            }
        } finally {
            loadSub.close();
        }
    }

    private void awaitLoadEvent(
            CdpClient client,
            CompletableFuture<Void> loadFuture,
            long startNanos,
            long timeoutMs,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;
        long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(effectiveTimeout);
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        CancellationToken.Handle cancelHook = token.onCancel(() -> loadFuture.cancel(true));
        try {
            if (remainingMs > 0L) {
                loadFuture.get(remainingMs, TimeUnit.MILLISECONDS);
                return;
            }
            if (loadFuture.isDone()) {
                loadFuture.get();
                return;
            }
            throw new TimeoutException("Timeout elapsed before awaiting load");
        } catch (TimeoutException ex) {
            WebAutoException policyEx = lastPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            if (!token.isCancelled() && (client != null) && client.isOpen()) {
                try {
                    PageInfo info = pageInfo(500L, token);
                    if ("complete".equalsIgnoreCase(info.readyState()) || "interactive".equalsIgnoreCase(info.readyState())) {
                        return;
                    }
                } catch (RuntimeException ignored) {
                }
            }
            throw new WebAutoException("timeout", WebAutoI18n.get("webauto.error.timeout", effectiveTimeout), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            WebAutoException policyEx = lastPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            WebAutoException policyEx = lastPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            throw new WebAutoException("cdp", ex.getMessage(), ex);
        } finally {
            cancelHook.close();
        }
    }

    private void dispatchMouse(
            CdpClient client,
            String type,
            double x,
            double y,
            String button,
            int clickCount,
            int modifiers,
            long timeoutMs,
            CancellationToken cancel) {
        JsonObject params = new JsonObject();
        params.addProperty("type", type);
        params.addProperty("x", x);
        params.addProperty("y", y);
        params.addProperty("button", button);
        if (clickCount > 0) {
            params.addProperty("clickCount", clickCount);
        }
        if (modifiers != 0) {
            params.addProperty("modifiers", modifiers);
        }
        client.sendCommand("Input.dispatchMouseEvent", params, timeoutMs, cancel);
    }

    private void dispatchKey(
            CdpClient client,
            String type,
            KeyDescriptor desc,
            int modifiers,
            boolean includeText,
            long timeoutMs,
            CancellationToken cancel) {
        JsonObject ev = new JsonObject();
        ev.addProperty("type", type);
        ev.addProperty("key", desc.key);
        ev.addProperty("code", desc.code);
        if (desc.vk > 0) {
            ev.addProperty("windowsVirtualKeyCode", desc.vk);
            ev.addProperty("nativeVirtualKeyCode", desc.vk);
        }
        if (modifiers != 0) {
            ev.addProperty("modifiers", modifiers);
        }
        if (includeText && (desc.text != null)) {
            ev.addProperty("text", desc.text);
            ev.addProperty("unmodifiedText", desc.text);
        }
        client.sendCommand("Input.dispatchKeyEvent", ev, timeoutMs, cancel);
    }

    private CdpClient currentClient() {
        return client_.get();
    }

    private CdpClient ensureOpen(CancellationToken cancel) {
        if (cancel != null) {
            cancel.checkCancelled();
        }
        CdpClient client = currentClient();
        if (closed_.get() || (client == null) || !client.isOpen()) {
            throw new WebAutoException("closed", WebAutoI18n.get("webauto.session.closed", config_.sessionId()));
        }
        return client;
    }

    private static URI deriveHttpBase(URI wsUri) {
        if (wsUri == null) {
            return null;
        }
        String scheme = (wsUri.getScheme() != null) ? wsUri.getScheme().toLowerCase(Locale.ROOT) : "";
        String httpScheme = "wss".equals(scheme) ? "https" : ("ws".equals(scheme) ? "http" : scheme);
        try {
            return new URI(httpScheme, wsUri.getUserInfo(), wsUri.getHost(), wsUri.getPort(), "/", null, null);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String extractTargetIdFromWsUri(URI wsUri) {
        if (wsUri == null) {
            return "main";
        }
        String path = (wsUri.getPath() != null) ? wsUri.getPath() : "";
        Matcher m = PAGE_WS_PATH.matcher(path);
        return m.matches() ? m.group(2) : "main";
    }

    private static String normalizeCdpMouseButton(String button) {
        String b = (button != null) ? button.trim().toLowerCase(Locale.ROOT) : "left";
        return switch (b) {
            case "right", "secondary" -> "right";
            case "middle", "auxiliary" -> "middle";
            case "back" -> "back";
            case "forward" -> "forward";
            default -> "left";
        };
    }

    private static boolean containsControlOrCrLf(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch == '\r') || (ch == '\n') || (ch == '\0') || ((ch < 0x20) && (ch != '\t'))) {
                return true;
            }
        }
        return false;
    }

    private static String extractRuntimeExceptionMessage(JsonObject exDetails) {
        JsonObject exception = JsonUtil.optObject(exDetails, "exception");
        if (exception != null) {
            String desc = JsonUtil.optString(exception, "description");
            if ((desc != null) && !desc.isBlank()) {
                return desc;
            }
        }
        return JsonUtil.optString(exDetails, "text", WebAutoI18n.get("webauto.error.unknown"));
    }

    private record ParsedChord(boolean alt, boolean ctrl, boolean meta, boolean shift, String mainKey) {
        int modifiersMask() {
            int mask = 0;
            if (alt) {
                mask |= 1;
            }
            if (ctrl) {
                mask |= 2;
            }
            if (meta) {
                mask |= 4;
            }
            if (shift) {
                mask |= 8;
            }
            return mask;
        }
    }

    private static ParsedChord parseChord(String rawKey) {
        if (" ".equals(rawKey)) {
            return new ParsedChord(false, false, false, false, " ");
        }
        String cur = (rawKey != null) ? rawKey.trim() : "";
        boolean alt = false;
        boolean ctrl = false;
        boolean meta = false;
        boolean shift = false;
        while (true) {
            Matcher m = MOD_PREFIX.matcher(cur);
            if (!m.matches()) {
                break;
            }
            String tok = m.group(1).toLowerCase(Locale.ROOT);
            switch (tok) {
                case "control", "ctrl" -> ctrl = true;
                case "shift" -> shift = true;
                case "alt", "option" -> alt = true;
                case "meta", "cmd", "command" -> meta = true;
                default -> {
                }
            }
            cur = m.group(2);
        }
        return new ParsedChord(alt, ctrl, meta, shift, cur);
    }

    private record KeyDescriptor(String key, String code, int vk, String text) {
    }

    private static KeyDescriptor describeKey(String raw) {
        if (" ".equals(raw)) {
            return new KeyDescriptor(" ", "Space", 32, " ");
        }
        String norm = (raw != null) ? raw.trim() : "";
        String lower = norm.toLowerCase(Locale.ROOT);
        if (lower.startsWith("f") && (lower.length() >= 2) && (lower.length() <= 3)) {
            try {
                int fn = Integer.parseInt(lower.substring(1));
                if ((fn >= 1) && (fn <= 12)) {
                    String fName = "F" + fn;
                    return new KeyDescriptor(fName, fName, 111 + fn, null);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return switch (lower) {
            case "enter", "return" -> new KeyDescriptor("Enter", "Enter", 13, "\r");
            case "tab" -> new KeyDescriptor("Tab", "Tab", 9, null);
            case "escape", "esc" -> new KeyDescriptor("Escape", "Escape", 27, null);
            case "backspace" -> new KeyDescriptor("Backspace", "Backspace", 8, null);
            case "delete", "del" -> new KeyDescriptor("Delete", "Delete", 46, null);
            case "insert", "ins" -> new KeyDescriptor("Insert", "Insert", 45, null);
            case "arrowup", "up" -> new KeyDescriptor("ArrowUp", "ArrowUp", 38, null);
            case "arrowdown", "down" -> new KeyDescriptor("ArrowDown", "ArrowDown", 40, null);
            case "arrowleft", "left" -> new KeyDescriptor("ArrowLeft", "ArrowLeft", 37, null);
            case "arrowright", "right" -> new KeyDescriptor("ArrowRight", "ArrowRight", 39, null);
            case "home" -> new KeyDescriptor("Home", "Home", 36, null);
            case "end" -> new KeyDescriptor("End", "End", 35, null);
            case "pageup" -> new KeyDescriptor("PageUp", "PageUp", 33, null);
            case "pagedown" -> new KeyDescriptor("PageDown", "PageDown", 34, null);
            case "space" -> new KeyDescriptor(" ", "Space", 32, " ");
            default -> {
                if (norm.length() == 1) {
                    yield describeSingleCharKey(norm.charAt(0), norm);
                }
                yield new KeyDescriptor(norm, norm, 0, null);
            }
        };
    }

    private static KeyDescriptor describeSingleCharKey(char ch, String text) {
        if ((ch >= 'a') && (ch <= 'z')) {
            char upper = Character.toUpperCase(ch);
            return new KeyDescriptor(text, "Key" + upper, upper, text);
        }
        if ((ch >= 'A') && (ch <= 'Z')) {
            return new KeyDescriptor(text, "Key" + ch, ch, text);
        }
        if ((ch >= '0') && (ch <= '9')) {
            return new KeyDescriptor(text, "Digit" + ch, ch, text);
        }
        return switch (ch) {
            case '!', '@' -> new KeyDescriptor(text, (ch == '!') ? "Digit1" : "Digit2", (ch == '!') ? '1' : '2', text);
            case '#', '$' -> new KeyDescriptor(text, (ch == '#') ? "Digit3" : "Digit4", (ch == '#') ? '3' : '4', text);
            case '%', '^' -> new KeyDescriptor(text, (ch == '%') ? "Digit5" : "Digit6", (ch == '%') ? '5' : '6', text);
            case '&', '*' -> new KeyDescriptor(text, (ch == '&') ? "Digit7" : "Digit8", (ch == '&') ? '7' : '8', text);
            case '(', ')' -> new KeyDescriptor(text, (ch == '(') ? "Digit9" : "Digit0", (ch == '(') ? '9' : '0', text);
            case '-', '_' -> new KeyDescriptor(text, "Minus", 189, text);
            case '=', '+' -> new KeyDescriptor(text, "Equal", 187, text);
            case '[', '{' -> new KeyDescriptor(text, "BracketLeft", 219, text);
            case ']', '}' -> new KeyDescriptor(text, "BracketRight", 221, text);
            case '\\', '|' -> new KeyDescriptor(text, "Backslash", 220, text);
            case ';', ':' -> new KeyDescriptor(text, "Semicolon", 186, text);
            case '\'', '"' -> new KeyDescriptor(text, "Quote", 222, text);
            case '`', '~' -> new KeyDescriptor(text, "Backquote", 192, text);
            case ',', '<' -> new KeyDescriptor(text, "Comma", 188, text);
            case '.', '>' -> new KeyDescriptor(text, "Period", 190, text);
            case '/', '?' -> new KeyDescriptor(text, "Slash", 191, text);
            default -> new KeyDescriptor(text, "", 0, text);
        };
    }
}
