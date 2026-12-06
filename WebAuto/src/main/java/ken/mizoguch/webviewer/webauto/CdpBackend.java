package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real-browser Chrome/Edge backend powered by {@link CdpClient} and {@link CdpBrowserLauncher}.
 */
final class CdpBackend implements BrowserBackend {

    private final SessionConfig config_;
    private final WebAutoPolicy policy_;
    private final CdpClient client_;
    private final Process process_;
    private final Path tempUserDataDir_;
    private final CancellationToken.Handle dialogSubscription_;
    private final CancellationToken.Handle fetchSubscription_;
    private final AtomicBoolean closed_ = new AtomicBoolean(false);
    private final AtomicReference<WebAutoException> lastPolicyError_ = new AtomicReference<>();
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
        try {
            client_ = CdpClient.connect(launch.wsUri(), timeoutMs, cancel);
        } catch (RuntimeException ex) {
            CdpBrowserLauncher.cleanupManagedProcess(process_, tempUserDataDir_);
            throw ex;
        }
        dialogSubscription_ = config.autoDismissDialogs()
                ? client_.addEventListener("Page.javascriptDialogOpening", this::dismissDialog)
                : () -> {
                };
        fetchSubscription_ = client_.addEventListener("Fetch.requestPaused", this::handlePausedDocumentRequest);
        try {
            client_.sendCommand("Page.enable", new JsonObject(), timeoutMs, cancel);
            client_.sendCommand("Runtime.enable", new JsonObject(), timeoutMs, cancel);
            client_.sendCommand("DOM.enable", new JsonObject(), timeoutMs, cancel);
            client_.sendCommand("Network.enable", new JsonObject(), timeoutMs, cancel);
            enableDocumentFetchPolicy(timeoutMs, cancel);
            String sanitizedUa = CdpBrowserLauncher.sanitizeUserAgent(config.userAgent());
            if (sanitizedUa != null) {
                JsonObject uaParams = new JsonObject();
                uaParams.addProperty("userAgent", sanitizedUa);
                client_.sendCommand("Network.setUserAgentOverride", uaParams, timeoutMs, cancel);
            }
            if ((config.width() > 0) && (config.height() > 0)) {
                setViewport(config.width(), config.height(), timeoutMs, cancel);
            }
        } catch (RuntimeException ex) {
            close();
            throw ex;
        }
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
        ensureOpen(cancel);
        lastPolicyError_.set(null);
        long startNanos = System.nanoTime();
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        AtomicReference<String> expectedFrameId = new AtomicReference<>();
        CancellationToken.Handle loadSub = client_.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        CancellationToken.Handle stoppedSub = client_.addEventListener("Page.frameStoppedLoading", p -> {
            String targetFrame = expectedFrameId.get();
            String fid = JsonUtil.optString(p, "frameId");
            if ((targetFrame != null) && targetFrame.equals(fid)) {
                loadFuture.complete(null);
            }
        });
        CancellationToken.Handle sameDocSub = client_.addEventListener("Page.navigatedWithinDocument", p -> {
            String targetFrame = expectedFrameId.get();
            String fid = JsonUtil.optString(p, "frameId");
            if ((targetFrame == null) || targetFrame.equals(fid)) {
                loadFuture.complete(null);
            }
        });
        try {
            JsonObject params = new JsonObject();
            params.addProperty("url", url);
            JsonObject res = client_.sendCommand("Page.navigate", params, timeoutMs, cancel);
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
            awaitLoadEvent(loadFuture, startNanos, timeoutMs, cancel);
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
        ensureOpen(cancel);
        lastPolicyError_.set(null);
        long startNanos = System.nanoTime();
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        CancellationToken.Handle loadSub = client_.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        try {
            client_.sendCommand("Page.reload", new JsonObject(), timeoutMs, cancel);
            awaitLoadEvent(loadFuture, startNanos, timeoutMs, cancel);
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
        ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("expression", script);
        params.addProperty("returnByValue", true);
        params.addProperty("awaitPromise", true);
        JsonObject response = client_.sendCommand("Runtime.evaluate", params, timeoutMs, cancel);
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
        ensureOpen(cancel);
        dispatchMouse("mouseMoved", x, y, "none", 0, timeoutMs, cancel);
        dispatchMouse("mousePressed", x, y, "left", 1, timeoutMs, cancel);
        dispatchMouse("mouseReleased", x, y, "left", 1, timeoutMs, cancel);
    }

    @Override
    public boolean supportsNativeKeyPress() {
        return true;
    }

    @Override
    public void pressKey(String key, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        String raw = (key != null) ? key : "";
        KeyDescriptor desc = describeKey(raw);

        JsonObject down = new JsonObject();
        down.addProperty("type", (desc.text != null) ? "keyDown" : "rawKeyDown");
        down.addProperty("key", desc.key);
        down.addProperty("code", desc.code);
        if (desc.vk > 0) {
            down.addProperty("windowsVirtualKeyCode", desc.vk);
            down.addProperty("nativeVirtualKeyCode", desc.vk);
        }
        if (desc.text != null) {
            down.addProperty("text", desc.text);
            down.addProperty("unmodifiedText", desc.text);
        }
        client_.sendCommand("Input.dispatchKeyEvent", down, timeoutMs, cancel);

        JsonObject up = new JsonObject();
        up.addProperty("type", "keyUp");
        up.addProperty("key", desc.key);
        up.addProperty("code", desc.code);
        if (desc.vk > 0) {
            up.addProperty("windowsVirtualKeyCode", desc.vk);
            up.addProperty("nativeVirtualKeyCode", desc.vk);
        }
        client_.sendCommand("Input.dispatchKeyEvent", up, timeoutMs, cancel);
    }

    @Override
    public byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("format", "png");
        params.addProperty("fromSurface", true);
        if (fullPage) {
            params.addProperty("captureBeyondViewport", true);
        }
        JsonObject result = client_.sendCommand("Page.captureScreenshot", params, timeoutMs, cancel);
        String base64 = JsonUtil.optString(result, "data");
        if ((base64 == null) || base64.isEmpty()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.rpcError", -1, "Empty screenshot data"));
        }
        return Base64.getDecoder().decode(base64);
    }

    @Override
    public void uploadFile(String targetSelector, Path localFile, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        if (localFile == null) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.path.incorrect", "null"));
        }
        Path normalizedFile = localFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalizedFile)) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.sandbox.notRegularFile", "uploadFile", normalizedFile));
        }

        JsonObject evalParams = new JsonObject();
        evalParams.addProperty("expression", WebAutoDomScript.resolveFileInputScript(targetSelector));
        evalParams.addProperty("returnByValue", false);
        JsonObject response = client_.sendCommand("Runtime.evaluate", evalParams, timeoutMs, cancel);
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
            client_.sendCommand("DOM.setFileInputFiles", uploadParams, timeoutMs, cancel);
        } finally {
            try {
                JsonObject releaseParams = new JsonObject();
                releaseParams.addProperty("objectId", objectId);
                client_.sendCommand("Runtime.releaseObject", releaseParams, 2000L, CancellationToken.NONE);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void setViewport(int width, int height, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        JsonObject params = new JsonObject();
        params.addProperty("width", Math.clamp(width, 320, 4096));
        params.addProperty("height", Math.clamp(height, 240, 4096));
        params.addProperty("deviceScaleFactor", 1);
        params.addProperty("mobile", false);
        client_.sendCommand("Emulation.setDeviceMetricsOverride", params, timeoutMs, cancel);
    }

    @Override
    public JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        JsonObject res = client_.sendCommand("Network.getCookies", new JsonObject(), timeoutMs, cancel);
        JsonArray cookies = JsonUtil.optArray(res, "cookies");
        return (cookies != null) ? cookies : new JsonArray();
    }

    @Override
    public void clearCookies(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        client_.sendCommand("Network.clearBrowserCookies", new JsonObject(), timeoutMs, cancel);
    }

    @Override
    public void show() {
        visible_ = true;
        try {
            setWindowState("normal");
        } catch (RuntimeException ignored) {
        }
        try {
            client_.sendCommand("Page.bringToFront", new JsonObject(), 3000L, CancellationToken.NONE);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void hide() {
        visible_ = false;
        try {
            setWindowState("minimized");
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
    public void close() {
        if (!closed_.compareAndSet(false, true)) {
            return;
        }
        try {
            fetchSubscription_.close();
        } catch (RuntimeException ignored) {
        }
        try {
            dialogSubscription_.close();
        } catch (RuntimeException ignored) {
        }
        if ((process_ != null) && process_.isAlive() && client_.isOpen()) {
            try {
                client_.sendCommand("Browser.close", new JsonObject(), 1500L, CancellationToken.NONE);
            } catch (RuntimeException ignored) {
            }
        }
        client_.close();
        CdpBrowserLauncher.cleanupManagedProcess(process_, tempUserDataDir_);
    }

    private void enableDocumentFetchPolicy(long timeoutMs, CancellationToken cancel) {
        JsonObject docPattern = new JsonObject();
        docPattern.addProperty("requestStage", "Request");
        docPattern.addProperty("resourceType", "Document");
        JsonArray patterns = new JsonArray();
        patterns.add(docPattern);
        JsonObject fetchParams = new JsonObject();
        fetchParams.add("patterns", patterns);
        client_.sendCommand("Fetch.enable", fetchParams, timeoutMs, cancel);
    }

    private void handlePausedDocumentRequest(JsonObject params) {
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
                client_.sendCommand("Fetch.continueRequest", cont, 3000L, CancellationToken.NONE);
            } else {
                JsonObject fail = new JsonObject();
                fail.addProperty("requestId", requestId);
                fail.addProperty("errorReason", "BlockedByClient");
                client_.sendCommand("Fetch.failRequest", fail, 3000L, CancellationToken.NONE);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void setWindowState(String windowState) {
        JsonObject win = client_.sendCommand("Browser.getWindowForTarget", new JsonObject(), 2000L,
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
        client_.sendCommand("Browser.setWindowBounds", params, 2000L, CancellationToken.NONE);
    }

    private void navigateHistoryOffset(int offset, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        JsonObject history = client_.sendCommand("Page.getNavigationHistory", new JsonObject(), timeoutMs, cancel);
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
        CancellationToken.Handle loadSub = client_.addEventListener(
                "Page.loadEventFired", p -> loadFuture.complete(null));
        try {
            JsonObject params = new JsonObject();
            params.addProperty("entryId", entryId);
            client_.sendCommand("Page.navigateToHistoryEntry", params, timeoutMs, cancel);
            awaitLoadEvent(loadFuture, startNanos, timeoutMs, cancel);
            WebAutoException postPolicyEx = lastPolicyError_.getAndSet(null);
            if (postPolicyEx != null) {
                throw postPolicyEx;
            }
        } finally {
            loadSub.close();
        }
    }

    private void awaitLoadEvent(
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
            if (!token.isCancelled()) {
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
            String type, double x, double y, String button, int clickCount, long timeoutMs, CancellationToken cancel) {
        JsonObject params = new JsonObject();
        params.addProperty("type", type);
        params.addProperty("x", x);
        params.addProperty("y", y);
        params.addProperty("button", button);
        if (clickCount > 0) {
            params.addProperty("clickCount", clickCount);
        }
        client_.sendCommand("Input.dispatchMouseEvent", params, timeoutMs, cancel);
    }

    private void dismissDialog(JsonObject params) {
        try {
            JsonObject reply = new JsonObject();
            reply.addProperty("accept", false);
            client_.sendCommand("Page.handleJavaScriptDialog", reply, 3000L, CancellationToken.NONE);
        } catch (RuntimeException ignored) {
        }
    }

    private void ensureOpen(CancellationToken cancel) {
        if (cancel != null) {
            cancel.checkCancelled();
        }
        if (closed_.get() || !client_.isOpen()) {
            throw new WebAutoException("closed", WebAutoI18n.get("webauto.session.closed", config_.sessionId()));
        }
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

    private record KeyDescriptor(String key, String code, int vk, String text) {
    }

    private static KeyDescriptor describeKey(String raw) {
        if (" ".equals(raw)) {
            return new KeyDescriptor(" ", "Space", 32, " ");
        }
        String norm = (raw != null) ? raw.trim() : "";
        String lower = norm.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "enter", "return" -> new KeyDescriptor("Enter", "Enter", 13, "\r");
            case "tab" -> new KeyDescriptor("Tab", "Tab", 9, null);
            case "escape", "esc" -> new KeyDescriptor("Escape", "Escape", 27, null);
            case "backspace" -> new KeyDescriptor("Backspace", "Backspace", 8, null);
            case "delete", "del" -> new KeyDescriptor("Delete", "Delete", 46, null);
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
