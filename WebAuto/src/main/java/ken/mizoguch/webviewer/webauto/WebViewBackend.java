package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.concurrent.Worker;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javax.imageio.ImageIO;
import ken.mizoguch.webviewer.plugin.WebAutoDebugBridge;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginTheme;
import ken.mizoguch.webviewer.plugin.kit.ScriptFunction;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;
import netscape.javascript.JSObject;

/**
 * Isolated JavaFX {@link WebView} automation backend running in its own non-modal {@link Stage}
 * without exposing any host {@code window.<plugin>} bridges to automated target pages.
 */
final class WebViewBackend implements BrowserBackend {

    /**
     * Minimal write-only bridge injected temporarily while loading {@code agent.js} onto an
     * inspected target page so page scripts cannot access {@code window.dbg} or {@code window.webauto}.
     */
    public static final class AgentUploadBridge {

        private static final Set<String> ALLOWED_KINDS = Set.of(
                "log", "net", "result", "inspect", "notice", "record");
        private static final int MAX_PAYLOAD_CHARS = 262_144;

        private final WebAutoDebugBridge.DebugEventListener listener_;
        private final AtomicBoolean detached_;

        private AgentUploadBridge(
                WebAutoDebugBridge.DebugEventListener listener,
                AtomicBoolean detached) {
            listener_ = listener;
            detached_ = detached;
        }

        public void up(String kind, String json) {
            if (detached_.get() || (kind == null) || !ALLOWED_KINDS.contains(kind)) {
                return;
            }
            if ((json == null) || json.isEmpty() || (json.length() > MAX_PAYLOAD_CHARS)) {
                return;
            }
            WebAutoDebugBridge.DebugEventListener listener = listener_;
            if (listener != null) {
                try {
                    listener.onAgentMessage(kind, json);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private final class DebugAttachment implements AutoCloseable {

        final String agentSource_;
        final WebAutoDebugBridge.DebugEventListener listener_;
        final AtomicBoolean detached_ = new AtomicBoolean(false);
        final AtomicBoolean recording_ = new AtomicBoolean(false);
        final AgentUploadBridge uploadBridge_;
        final ExecutorService notifyExecutor_ = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("webauto-wv-dbg-", 0).factory());

        DebugAttachment(String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
            agentSource_ = agentSource;
            listener_ = listener;
            uploadBridge_ = new AgentUploadBridge(listener, detached_);
        }

        void notifyNavigated(String url, String title) {
            if (detached_.get()) {
                return;
            }
            try {
                notifyExecutor_.execute(() -> {
                    if (!detached_.get()) {
                        try {
                            listener_.onPageNavigated(url, title);
                        } catch (RuntimeException ignored) {
                        }
                    }
                });
            } catch (RejectedExecutionException ignored) {
            }
        }

        @Override
        public void close() {
            if (!detached_.compareAndSet(false, true)) {
                return;
            }
            debugAttachment_.compareAndSet(this, null);
            runOnFxQuietly(() -> {
                WebEngine engine = engine_;
                if (engine != null) {
                    try {
                        engine.executeScript(
                                "if (window.__dbg) {"
                                + " if (window.__dbg.record) { window.__dbg.record(false); }"
                                + " if (window.__dbg.exec) { window.__dbg.exec('0', 'unhook', '{}'); }"
                                + "}");
                    } catch (RuntimeException ignored) {
                    }
                }
            });
            notifyExecutor_.shutdown();
        }

        void closeWithSessionClosed(String sessionId) {
            if (!detached_.compareAndSet(false, true)) {
                return;
            }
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
    }

    private record DialogPolicy(boolean accept, String promptText, boolean once) {
    }

    private static final int MAX_DIALOG_HISTORY = 32;

    private final WebViewerPlugin host_;
    private final SessionConfig config_;
    private final WebAutoPolicy policy_;
    private final Runnable onEmergencyStop_;
    private final Runnable onOpenDevTools_;
    private final AtomicBoolean closed_ = new AtomicBoolean(false);
    private final AtomicBoolean internallyLoadingBlank_ = new AtomicBoolean(false);
    private final AtomicReference<WebAutoException> pendingPolicyError_ = new AtomicReference<>();
    private final AtomicReference<DialogPolicy> defaultDialogPolicy_ = new AtomicReference<>();
    private final AtomicReference<DialogPolicy> dialogPolicy_ = new AtomicReference<>();
    private final java.util.ArrayDeque<JsonObject> dialogHistory_ = new java.util.ArrayDeque<>(MAX_DIALOG_HISTORY);

    private volatile Stage stage_;
    private volatile WebView webView_;
    private volatile WebEngine engine_;
    private volatile Label lblBadge_;
    private volatile Label lblUrl_;
    private volatile Label lblStatus_;
    private volatile Button btnDevTools_;
    private volatile Button btnStop_;
    private volatile CompletableFuture<Void> activeLoadFuture_;
    private final AtomicReference<DebugAttachment> debugAttachment_ = new AtomicReference<>();
    private volatile boolean visible_;
    private volatile String themeOverride_;
    private volatile Locale locale_;
    private volatile int viewportWidth_;
    private volatile int viewportHeight_;

    WebViewBackend(WebViewerPlugin host, SessionConfig config, Runnable onEmergencyStop) {
        this(host, config, new WebAutoPolicy(), WebAutoPolicy.DEFAULT_TIMEOUT_MS, CancellationToken.NONE, onEmergencyStop, null);
    }

    WebViewBackend(
            WebViewerPlugin host,
            SessionConfig config,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel,
            Runnable onEmergencyStop) {
        this(host, config, policy, timeoutMs, cancel, onEmergencyStop, null);
    }

    WebViewBackend(
            WebViewerPlugin host,
            SessionConfig config,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel,
            Runnable onEmergencyStop,
            Runnable onOpenDevTools) {
        host_ = host;
        config_ = config;
        policy_ = (policy != null) ? policy : new WebAutoPolicy();
        onEmergencyStop_ = onEmergencyStop;
        onOpenDevTools_ = onOpenDevTools;
        visible_ = config.visible();
        locale_ = (host != null) ? host.locale() : Locale.ENGLISH;
        viewportWidth_ = Math.clamp(config.width(), 320, 4096);
        viewportHeight_ = Math.clamp(config.height(), 240, 4096);
        if (config.autoDismissDialogs()) {
            DialogPolicy initial = new DialogPolicy(false, null, false);
            defaultDialogPolicy_.set(initial);
            dialogPolicy_.set(initial);
        }

        runOnFxAndAwait(() -> initUi(config), timeoutMs, cancel);
    }

    private void initUi(SessionConfig config) {
        Stage stage = new Stage(StageStyle.DECORATED);
        stage.setResizable(true);
        if (host_ != null) {
            List<Image> icons = host_.icons();
            if ((icons != null) && !icons.isEmpty()) {
                stage.getIcons().addAll(icons);
            }
        }

        Label badge = new Label(WebAutoI18n.get(locale_, "webauto.window.badge"));
        badge.getStyleClass().add("status-badge");

        Label urlLabel = new Label("about:blank");
        urlLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(urlLabel, Priority.ALWAYS);

        Label statusLabel = new Label(WebAutoI18n.get(locale_, "webauto.window.status.ready"));

        Button devToolsBtn = new Button(WebAutoI18n.get(locale_, "webauto.window.devtools"));
        devToolsBtn.setFocusTraversable(false);
        devToolsBtn.setTooltip(new Tooltip(WebAutoI18n.get(locale_, "webauto.window.devtoolsTooltip")));
        devToolsBtn.setOnAction(e -> {
            if (onOpenDevTools_ != null) {
                onOpenDevTools_.run();
            }
        });

        Button stopBtn = new Button(WebAutoI18n.get(locale_, "webauto.window.stop"));
        stopBtn.setFocusTraversable(false);
        stopBtn.setTooltip(new Tooltip(WebAutoI18n.get(locale_, "webauto.window.stopTooltip")));
        stopBtn.setOnAction(e -> {
            if (onEmergencyStop_ != null) {
                onEmergencyStop_.run();
            }
        });

        HBox topBar = new HBox(8.0, badge, urlLabel, statusLabel, devToolsBtn, stopBtn);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(6.0, 10.0, 6.0, 10.0));
        topBar.getStyleClass().add("tool-bar");

        WebView view = new WebView();
        view.setPrefSize(viewportWidth_, viewportHeight_);
        VBox.setVgrow(view, Priority.ALWAYS);
        WebEngine engine = view.getEngine();
        engine.setJavaScriptEnabled(true);
        if (config.profileDir() != null) {
            try {
                java.nio.file.Files.createDirectories(config.profileDir());
                engine.setUserDataDirectory(config.profileDir().toFile());
            } catch (IOException ex) {
                throw new WebAutoException("io", ex.getMessage(), ex);
            }
        }
        String sanitizedUa = CdpBrowserLauncher.sanitizeUserAgent(config.userAgent());
        if (sanitizedUa != null) {
            engine.setUserAgent(sanitizedUa);
        }

        engine.setCreatePopupHandler(features -> null);
        if (dialogPolicy_.get() != null) {
            installDialogHandlers(engine);
        }
        engine.locationProperty().addListener((obs, oldLoc, newLoc) -> {
            String display = ((newLoc == null) || newLoc.isEmpty()) ? "about:blank" : newLoc;
            urlLabel.setText(display);
            if (!internallyLoadingBlank_.get()
                    && (newLoc != null)
                    && !newLoc.isEmpty()
                    && !"about:blank".equalsIgnoreCase(newLoc)) {
                try {
                    policy_.validateNavigationUrl(newLoc);
                } catch (WebAutoException policyEx) {
                    pendingPolicyError_.compareAndSet(null, policyEx);
                    CompletableFuture<Void> currentLoad = activeLoadFuture_;
                    if (currentLoad != null) {
                        currentLoad.completeExceptionally(policyEx);
                    }
                    internallyLoadingBlank_.set(true);
                    try {
                        engine.getLoadWorker().cancel();
                        engine.load("about:blank");
                    } finally {
                        internallyLoadingBlank_.set(false);
                    }
                    return;
                }
            }
            DebugAttachment att = debugAttachment_.get();
            if ((att != null) && !att.detached_.get() && !internallyLoadingBlank_.get()) {
                Worker.State workerState = engine.getLoadWorker().getState();
                if ((workerState != Worker.State.SCHEDULED)
                        && (workerState != Worker.State.RUNNING)
                        && !Objects.equals(oldLoc, newLoc)) {
                    att.notifyNavigated(display, engine.getTitle());
                }
            }
        });
        engine.getLoadWorker().stateProperty().addListener((obs, oldState, newState) -> {
            if ((newState == Worker.State.SCHEDULED) || (newState == Worker.State.RUNNING)) {
                statusLabel.setText(WebAutoI18n.get(locale_, "webauto.window.status.navigating"));
            } else if (newState == Worker.State.FAILED) {
                statusLabel.setText(WebAutoI18n.get(locale_, "webauto.window.status.failed"));
            } else {
                statusLabel.setText(WebAutoI18n.get(locale_, "webauto.window.status.ready"));
            }
            if ((newState == Worker.State.SUCCEEDED) && !internallyLoadingBlank_.get()) {
                DebugAttachment att = debugAttachment_.get();
                if ((att != null) && !att.detached_.get()) {
                    injectAgentLocked(engine, att);
                    String loc = engine.getLocation();
                    String display = ((loc == null) || loc.isEmpty()) ? "about:blank" : loc;
                    att.notifyNavigated(display, engine.getTitle());
                }
            }
        });

        VBox root = new VBox(topBar, view);
        Scene scene = new Scene(root);
        PluginTheme.applyToScene(scene, host_, themeOverride_);
        stage.setScene(scene);
        stage.sizeToScene();
        stage.setTitle(WebAutoI18n.get(locale_, "webauto.window.title", config.sessionId()));
        stage.setOnCloseRequest(ev -> {
            ev.consume();
            visible_ = false;
            stage.hide();
        });

        stage_ = stage;
        webView_ = view;
        engine_ = engine;
        lblBadge_ = badge;
        lblUrl_ = urlLabel;
        lblStatus_ = statusLabel;
        btnDevTools_ = devToolsBtn;
        btnStop_ = stopBtn;

        if (config.visible()) {
            stage.show();
        }
    }

    @Override
    public String engine() {
        return "webview";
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
        policy_.validateNavigationUrl(url);
        runLoadAndAwait(() -> {
            String current = engine_.getLocation();
            engine_.load(url);
            return isSameDocumentFragmentChange(current, url);
        }, timeoutMs, cancel);
    }

    @Override
    public void back(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        runLoadAndAwait(() -> {
            var history = engine_.getHistory();
            int curIdx = (history != null) ? history.getCurrentIndex() : -1;
            if ((history == null) || (curIdx <= 0)) {
                throw new WebAutoException("navigation", WebAutoI18n.get("webauto.dom.evalFailed", "No back history"));
            }
            String current = engine_.getLocation();
            String targetUrl = history.getEntries().get(curIdx - 1).getUrl();
            if ((targetUrl != null) && !targetUrl.isBlank()) {
                policy_.validateNavigationUrl(targetUrl);
            }
            history.go(-1);
            return isSameDocumentFragmentChange(current, targetUrl);
        }, timeoutMs, cancel);
    }

    @Override
    public void forward(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        runLoadAndAwait(() -> {
            var history = engine_.getHistory();
            int curIdx = (history != null) ? history.getCurrentIndex() : -1;
            if ((history == null) || (curIdx >= (history.getEntries().size() - 1))) {
                throw new WebAutoException("navigation",
                        WebAutoI18n.get("webauto.dom.evalFailed", "No forward history"));
            }
            String current = engine_.getLocation();
            String targetUrl = history.getEntries().get(curIdx + 1).getUrl();
            if ((targetUrl != null) && !targetUrl.isBlank()) {
                policy_.validateNavigationUrl(targetUrl);
            }
            history.go(1);
            return isSameDocumentFragmentChange(current, targetUrl);
        }, timeoutMs, cancel);
    }

    @Override
    public void reload(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        runLoadAndAwait(() -> {
            String current = engine_.getLocation();
            if ((current != null) && !current.isBlank() && !"about:blank".equalsIgnoreCase(current)) {
                policy_.validateNavigationUrl(current);
            }
            engine_.reload();
            return false;
        }, timeoutMs, cancel);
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
        Object raw = runOnFxAndAwait(() -> engine_.executeScript(script), timeoutMs, cancel);
        if (!(raw instanceof String str)) {
            throw new WebAutoException("dom",
                    WebAutoI18n.get("webauto.dom.evalFailed", String.valueOf(raw)));
        }
        return JsonUtil.parseObject(str, "evaluateJson");
    }

    @Override
    public byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        BufferedImage buffered = captureWebViewBufferedImage(timeoutMs, cancel);
        return encodePng(buffered);
    }

    @Override
    public byte[] captureElementScreenshotPng(
            double x, double y, double width, double height, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        BufferedImage full = captureWebViewBufferedImage(timeoutMs, cancel);
        int imgW = full.getWidth();
        int imgH = full.getHeight();
        int ix = Math.max(0, (int) Math.floor(x));
        int iy = Math.max(0, (int) Math.floor(y));
        int right = Math.min(imgW, (int) Math.ceil(x + width));
        int bottom = Math.min(imgH, (int) Math.ceil(y + height));
        int cw = right - ix;
        int ch = bottom - iy;
        if ((cw <= 0) || (ch <= 0)) {
            throw new WebAutoException("dom",
                    WebAutoI18n.get("webauto.dom.evalFailed", "Target element is outside the viewport bounds"));
        }
        return encodePng(full.getSubimage(ix, iy, cw, ch));
    }

    private BufferedImage captureWebViewBufferedImage(long timeoutMs, CancellationToken cancel) {
        BufferedImage buffered = runOnFxAndAwait(() -> {
            WebView view = webView_;
            Stage stage = stage_;
            if ((view == null) || (stage == null)) {
                return null;
            }
            if ((view.getScene() != null)
                    && (!stage.isShowing() || (view.getWidth() <= 0.0) || (view.getHeight() <= 0.0))) {
                if (view.getScene().getRoot() instanceof Region rootRegion) {
                    double barHeight = 36.0;
                    if (!rootRegion.getChildrenUnmodifiable().isEmpty()
                            && (rootRegion.getChildrenUnmodifiable().get(0) instanceof Region topBar)) {
                        barHeight = Math.max(topBar.prefHeight(-1), 36.0);
                    }
                    view.setPrefSize(viewportWidth_, viewportHeight_);
                    rootRegion.resizeRelocate(0.0, 0.0, viewportWidth_, viewportHeight_ + barHeight);
                    rootRegion.applyCss();
                    rootRegion.layout();
                } else {
                    view.getScene().getRoot().applyCss();
                    view.getScene().getRoot().layout();
                }
            }
            WritableImage fxImage = view.snapshot(null, null);
            return SwingFXUtils.fromFXImage(fxImage, null);
        }, timeoutMs, cancel);
        if (buffered == null) {
            throw new WebAutoException("dom", WebAutoI18n.get("webauto.session.closed", config_.sessionId()));
        }
        return buffered;
    }

    private static byte[] encodePng(BufferedImage image) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new WebAutoException("io", ex.getMessage(), ex);
        }
    }

    @Override
    public void setViewport(int width, int height, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        int safeW = Math.clamp(width, 320, 4096);
        int safeH = Math.clamp(height, 240, 4096);
        viewportWidth_ = safeW;
        viewportHeight_ = safeH;
        runOnFxAndAwait(() -> {
            WebView view = webView_;
            Stage stage = stage_;
            if (view != null) {
                view.setPrefSize(safeW, safeH);
            }
            if (stage != null) {
                stage.sizeToScene();
            }
            return null;
        }, timeoutMs, cancel);
    }

    @Override
    public JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        JsonObject docCookies = evaluateJson("""
                (function () {
                    var list = [];
                    var raw = String(document.cookie || '');
                    if (raw) {
                        var parts = raw.split(';');
                        for (var i = 0; i < parts.length; i++) {
                            var p = parts[i].trim();
                            if (!p) { continue; }
                            var eq = p.indexOf('=');
                            list.push({
                                name: eq >= 0 ? p.substring(0, eq).trim() : p,
                                value: eq >= 0 ? p.substring(eq + 1).trim() : ''
                            });
                        }
                    }
                    return JSON.stringify({ ok: true, url: String(window.location ? window.location.href : ''), cookies: list });
                })();
                """, timeoutMs, cancel);
        JsonArray merged = new JsonArray();
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        JsonArray docArr = JsonUtil.optArray(docCookies, "cookies");
        if (docArr != null) {
            for (int i = 0; i < docArr.size(); i++) {
                JsonObject item = docArr.get(i).getAsJsonObject();
                String name = JsonUtil.optString(item, "name", "");
                if (!name.isEmpty()) {
                    seenNames.add(name);
                    merged.add(item);
                }
            }
        }
        String urlStr = JsonUtil.optString(docCookies, "url", "");
        CookieHandler handler = CookieHandler.getDefault();
        if ((handler != null) && !urlStr.isEmpty()) {
            try {
                Map<String, List<String>> headers = handler.get(URI.create(urlStr), Map.of());
                List<String> cookieHeaders = (headers != null) ? headers.get("Cookie") : null;
                if (cookieHeaders != null) {
                    for (String line : cookieHeaders) {
                        for (String part : line.split(";")) {
                            String trimmed = part.trim();
                            if (trimmed.isEmpty()) {
                                continue;
                            }
                            int eq = trimmed.indexOf('=');
                            String name = (eq >= 0) ? trimmed.substring(0, eq).trim() : trimmed;
                            if (!name.isEmpty() && seenNames.add(name)) {
                                JsonObject item = new JsonObject();
                                item.addProperty("name", name);
                                item.addProperty("value", (eq >= 0) ? trimmed.substring(eq + 1).trim() : "");
                                merged.add(item);
                            }
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return merged;
    }

    @Override
    public void clearCookies(long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        evaluateJson("""
                (function () {
                    var raw = String(document.cookie || '');
                    if (!raw) { return JSON.stringify({ ok: true }); }
                    var parts = raw.split(';');
                    var path = String((window.location && window.location.pathname) || '/');
                    var pathParts = path.split('/');
                    var paths = ['/'];
                    var accum = '';
                    for (var p = 0; p < pathParts.length; p++) {
                        if (pathParts[p]) {
                            accum += '/' + pathParts[p];
                            paths.push(accum);
                        }
                    }
                    var host = String((window.location && window.location.hostname) || '');
                    var domains = [''];
                    if (host) {
                        domains.push(host);
                        domains.push('.' + host);
                        var hParts = host.split('.');
                        for (var d = 1; d < hParts.length - 1; d++) {
                            domains.push('.' + hParts.slice(d).join('.'));
                        }
                    }
                    for (var i = 0; i < parts.length; i++) {
                        var eq = parts[i].indexOf('=');
                        var name = (eq >= 0 ? parts[i].substring(0, eq) : parts[i]).trim();
                        if (!name) { continue; }
                        for (var pi = 0; pi < paths.length; pi++) {
                            for (var di = 0; di < domains.length; di++) {
                                var domAttr = domains[di] ? (';domain=' + domains[di]) : '';
                                document.cookie = name + '=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=' + paths[pi] + domAttr;
                            }
                        }
                    }
                    return JSON.stringify({ ok: true });
                })();
                """, timeoutMs, cancel);
    }

    @Override
    public void setCookies(JsonArray cookies, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        if ((cookies == null) || cookies.isEmpty()) {
            return;
        }
        JsonArray validatedForJs = new JsonArray();
        CookieHandler handler = CookieHandler.getDefault();
        for (int i = 0; i < cookies.size(); i++) {
            var el = cookies.get(i);
            if ((el == null) || !el.isJsonObject()) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", String.valueOf(el)));
            }
            JsonObject c = el.getAsJsonObject();
            String name = validateCookieToken(JsonUtil.optString(c, "name"), false, "name");
            String value = validateCookieToken(JsonUtil.optString(c, "value", ""), true, "value");
            String url = JsonUtil.optString(c, "url");
            String domain = JsonUtil.optString(c, "domain");
            String path = JsonUtil.optString(c, "path", "/");
            if (hasCookieControlChars(path) || path.contains(";")) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", "path"));
            }
            if ((url != null) && !url.isBlank()) {
                policy_.validateNavigationUrl(url.trim());
            }
            if ((domain != null) && !domain.isBlank()) {
                policy_.validateCookieDomain(domain.trim());
            }
            if ((handler != null) && (url != null) && !url.isBlank()) {
                try {
                    StringBuilder hdr = new StringBuilder();
                    hdr.append(name).append('=').append(value).append("; Path=").append(path);
                    if ((domain != null) && !domain.isBlank()) {
                        hdr.append("; Domain=").append(domain.trim());
                    }
                    if (JsonUtil.optBoolean(c, "secure", false)) {
                        hdr.append("; Secure");
                    }
                    handler.put(URI.create(url.trim()), Map.of("Set-Cookie", List.of(hdr.toString())));
                } catch (IOException | RuntimeException ignored) {
                }
            }
            JsonObject norm = new JsonObject();
            norm.addProperty("name", name);
            norm.addProperty("value", value);
            norm.addProperty("path", path);
            if ((domain != null) && !domain.isBlank()) {
                norm.addProperty("domain", domain.trim());
            }
            if (c.has("secure")) {
                norm.addProperty("secure", JsonUtil.optBoolean(c, "secure", false));
            }
            if (c.has("sameSite")) {
                String ss = JsonUtil.optString(c, "sameSite");
                if ((ss != null) && !hasCookieControlChars(ss) && !ss.contains(";")) {
                    norm.addProperty("sameSite", ss);
                }
            }
            if (c.has("expires")) {
                Long exp = JsonUtil.optLong(c, "expires");
                if (exp != null) {
                    norm.addProperty("expires", exp.longValue());
                }
            }
            validatedForJs.add(norm);
        }
        String script = "(function () {\n"
                + "var LIST = " + WebAutoDomScript.toJsLiteral(validatedForJs) + ";\n"
                + """
                    for (var i = 0; i < LIST.length; i++) {
                        var c = LIST[i];
                        var line = c.name + '=' + c.value + ';path=' + (c.path || '/');
                        if (c.domain) { line += ';domain=' + c.domain; }
                        if (c.secure) { line += ';secure'; }
                        if (c.sameSite) { line += ';samesite=' + c.sameSite; }
                        if (typeof c.expires === 'number' && c.expires > 0) {
                            line += ';expires=' + new Date(c.expires * 1000).toUTCString();
                        }
                        document.cookie = line;
                    }
                    return JSON.stringify({ ok: true, count: LIST.length });
                })();
                """;
        evaluateJson(script, timeoutMs, cancel);
    }

    @Override
    public void deleteCookie(
            String name, String url, String domain, String path, long timeoutMs, CancellationToken cancel) {
        ensureOpen(cancel);
        String safeName = validateCookieToken(name, false, "name");
        if ((url != null) && !url.isBlank()) {
            policy_.validateNavigationUrl(url.trim());
        }
        if ((domain != null) && !domain.isBlank()) {
            policy_.validateCookieDomain(domain.trim());
        }
        String safePath = ((path != null) && !path.isBlank()) ? path.trim() : "/";
        if (hasCookieControlChars(safePath) || safePath.contains(";")) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", "path"));
        }
        String script = "(function () {\n"
                + "var NAME = " + WebAutoDomScript.toJsLiteral(safeName) + ";\n"
                + "var REQ_PATH = " + WebAutoDomScript.toJsLiteral(safePath) + ";\n"
                + "var REQ_DOMAIN = " + WebAutoDomScript.toJsLiteral((domain != null) ? domain.trim() : "") + ";\n"
                + """
                    var paths = ['/', REQ_PATH];
                    var curPath = String((window.location && window.location.pathname) || '/');
                    if (paths.indexOf(curPath) < 0) { paths.push(curPath); }
                    var host = String((window.location && window.location.hostname) || '');
                    var domains = [''];
                    if (REQ_DOMAIN) { domains.push(REQ_DOMAIN); }
                    if (host) {
                        if (domains.indexOf(host) < 0) { domains.push(host); }
                        if (domains.indexOf('.' + host) < 0) { domains.push('.' + host); }
                    }
                    for (var pi = 0; pi < paths.length; pi++) {
                        for (var di = 0; di < domains.length; di++) {
                            var domAttr = domains[di] ? (';domain=' + domains[di]) : '';
                            document.cookie = NAME + '=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=' + paths[pi] + domAttr;
                        }
                    }
                    return JSON.stringify({ ok: true });
                })();
                """;
        evaluateJson(script, timeoutMs, cancel);
    }

    @Override
    public void setDialogPolicy(String action, String promptText, boolean once) {
        String norm = (action != null) ? action.trim().toLowerCase(Locale.ROOT) : "dismiss";
        if ("manual".equals(norm) || "none".equals(norm)) {
            dialogPolicy_.set(null);
            defaultDialogPolicy_.set(null);
            runOnFxQuietly(() -> {
                WebEngine engine = engine_;
                if (engine != null) {
                    engine.setOnAlert(null);
                    engine.setConfirmHandler(null);
                    engine.setPromptHandler(null);
                }
            });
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
        DialogPolicy policy = new DialogPolicy(accept, promptText, once);
        if (!once) {
            defaultDialogPolicy_.set(policy);
        }
        dialogPolicy_.set(policy);
        runOnFxQuietly(() -> {
            WebEngine engine = engine_;
            if (engine != null) {
                installDialogHandlers(engine);
            }
        });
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

    private void installDialogHandlers(WebEngine engine) {
        if (engine == null) {
            return;
        }
        engine.setOnAlert(ev -> {
            String msg = (ev != null) ? ev.getData() : "";
            consumeDialogPolicy();
            recordDialog("alert", msg, "accept", null);
            logConsole(WebAutoI18n.get(locale_, "webauto.window.alertLogged", msg));
        });
        engine.setConfirmHandler(msg -> {
            DialogPolicy p = consumeDialogPolicy();
            boolean accept = (p != null) && p.accept();
            recordDialog("confirm", msg, accept ? "accept" : "dismiss", null);
            logConsole(WebAutoI18n.get(locale_, "webauto.window.confirmLogged", msg));
            return Boolean.valueOf(accept);
        });
        engine.setPromptHandler(data -> {
            DialogPolicy p = consumeDialogPolicy();
            String msg = (data != null) ? data.getMessage() : "";
            boolean accept = (p != null) && p.accept();
            String reply = null;
            if (accept) {
                reply = (p.promptText() != null)
                        ? p.promptText()
                        : ((data != null) ? data.getDefaultValue() : "");
            }
            recordDialog("prompt", msg, accept ? "accept" : "dismiss", reply);
            logConsole(WebAutoI18n.get(locale_, "webauto.window.promptLogged", msg));
            return reply;
        });
    }

    private DialogPolicy consumeDialogPolicy() {
        DialogPolicy cur = dialogPolicy_.getAndUpdate(
                p -> ((p != null) && p.once()) ? defaultDialogPolicy_.get() : p);
        return cur;
    }

    private void recordDialog(String type, String message, String handledAction, String promptText) {
        JsonObject entry = new JsonObject();
        entry.addProperty("type", (type != null) ? type : "alert");
        entry.addProperty("message", (message != null) ? message : "");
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

    private static String validateCookieToken(String raw, boolean allowEmpty, String fieldName) {
        if (raw == null) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", fieldName));
        }
        String s = allowEmpty ? raw : raw.trim();
        if ((!allowEmpty && s.isEmpty()) || hasCookieControlChars(s) || s.contains(";")) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", fieldName));
        }
        if (!allowEmpty && (s.contains("=") || s.contains(",") || s.chars().anyMatch(Character::isWhitespace))) {
            throw new WebAutoException("validation", WebAutoI18n.get("webauto.cookie.invalid", fieldName));
        }
        return s;
    }

    private static boolean hasCookieControlChars(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch == '\r') || (ch == '\n') || (ch == '\0')) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void show() {
        visible_ = true;
        runOnFxQuietly(() -> {
            Stage stage = stage_;
            if (stage != null) {
                if (!stage.isShowing()) {
                    stage.show();
                } else if (stage.isIconified()) {
                    stage.setIconified(false);
                }
                stage.toFront();
                stage.requestFocus();
            }
        });
    }

    @Override
    public void hide() {
        visible_ = false;
        runOnFxQuietly(() -> {
            Stage stage = stage_;
            if ((stage != null) && stage.isShowing()) {
                stage.hide();
            }
        });
    }

    @Override
    public void applyTheme(String theme) {
        themeOverride_ = theme;
        runOnFxQuietly(() -> {
            Stage stage = stage_;
            if ((stage != null) && (stage.getScene() != null)) {
                PluginTheme.applyToScene(stage.getScene(), host_, theme);
            }
        });
    }

    @Override
    public void updateLocale(Locale locale) {
        locale_ = (locale != null) ? locale : Locale.ENGLISH;
        runOnFxQuietly(() -> {
            Stage stage = stage_;
            if (stage != null) {
                stage.setTitle(WebAutoI18n.get(locale_, "webauto.window.title", config_.sessionId()));
            }
            if (lblBadge_ != null) {
                lblBadge_.setText(WebAutoI18n.get(locale_, "webauto.window.badge"));
            }
            if (btnDevTools_ != null) {
                btnDevTools_.setText(WebAutoI18n.get(locale_, "webauto.window.devtools"));
                Tooltip tip = btnDevTools_.getTooltip();
                if (tip != null) {
                    tip.setText(WebAutoI18n.get(locale_, "webauto.window.devtoolsTooltip"));
                }
            }
            if (btnStop_ != null) {
                btnStop_.setText(WebAutoI18n.get(locale_, "webauto.window.stop"));
                Tooltip tip = btnStop_.getTooltip();
                if (tip != null) {
                    tip.setText(WebAutoI18n.get(locale_, "webauto.window.stopTooltip"));
                }
            }
            if (lblStatus_ != null) {
                lblStatus_.setText(WebAutoI18n.get(locale_, "webauto.window.status.ready"));
            }
        });
    }

    @Override
    public AutoCloseable attachDebugger(String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
        if ((agentSource == null) || agentSource.isBlank() || (listener == null) || closed_.get()) {
            return () -> {
            };
        }
        DebugAttachment attachment = new DebugAttachment(agentSource, listener);
        DebugAttachment previous = debugAttachment_.getAndSet(attachment);
        if (previous != null) {
            previous.close();
        }
        runOnFxQuietly(() -> {
            if (!closed_.get() && !attachment.detached_.get()) {
                injectAgentLocked(engine_, attachment);
            }
        });
        return attachment;
    }

    @Override
    public boolean dispatchAgentCommand(String id, String name, String argsJson) {
        DebugAttachment att = debugAttachment_.get();
        if (closed_.get() || (att == null) || att.detached_.get()
                || (id == null) || !ScriptFunction.isValid(name)) {
            return false;
        }
        String safeArgs = (argsJson != null) ? argsJson : "{}";
        runOnFxQuietly(() -> {
            WebEngine engine = engine_;
            if (closed_.get() || att.detached_.get() || (engine == null)) {
                return;
            }
            try {
                Object alive = engine.executeScript("Boolean(window.__dbg && window.__dbg.alive)");
                if (!Boolean.TRUE.equals(alive)) {
                    injectAgentLocked(engine, att);
                }
                engine.executeScript(
                        "if (window.__dbg && window.__dbg.exec) {"
                        + " window.__dbg.exec(" + ScriptValue.literal(id, 256)
                        + "," + ScriptValue.literal(name, 256)
                        + "," + ScriptValue.literal(safeArgs, 262_144) + "); }");
            } catch (RuntimeException ignored) {
            }
        });
        return true;
    }

    @Override
    public boolean setDebuggerRecording(boolean active) {
        DebugAttachment att = debugAttachment_.get();
        if (closed_.get() || (att == null) || att.detached_.get()) {
            return false;
        }
        att.recording_.set(active);
        runOnFxQuietly(() -> {
            WebEngine engine = engine_;
            if (closed_.get() || att.detached_.get() || (engine == null)) {
                return;
            }
            try {
                Object alive = engine.executeScript("Boolean(window.__dbg && window.__dbg.alive)");
                if (!Boolean.TRUE.equals(alive)) {
                    injectAgentLocked(engine, att);
                } else {
                    engine.executeScript(
                            "if (window.__dbg && window.__dbg.record) { window.__dbg.record(" + active + "); }");
                }
            } catch (RuntimeException ignored) {
            }
        });
        return true;
    }

    private static void injectAgentLocked(WebEngine engine, DebugAttachment att) {
        if ((engine == null) || (att == null) || att.detached_.get()) {
            return;
        }
        try {
            Object window = engine.executeScript("window");
            if (window instanceof JSObject obj) {
                obj.setMember("__dbg_bridge_init", att.uploadBridge_);
            }
            try {
                engine.executeScript(att.agentSource_);
            } finally {
                if (window instanceof JSObject obj) {
                    try {
                        obj.removeMember("__dbg_bridge_init");
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            engine.executeScript("if (window.__dbg) { window.__dbg.hook(true); }");
            if (att.recording_.get()) {
                engine.executeScript("if (window.__dbg && window.__dbg.record) { window.__dbg.record(true); }");
            }
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void close() {
        if (!closed_.compareAndSet(false, true)) {
            return;
        }
        DebugAttachment att = debugAttachment_.getAndSet(null);
        if (att != null) {
            att.closeWithSessionClosed(config_.sessionId());
        }
        Stage stage = stage_;
        WebEngine engine = engine_;
        stage_ = null;
        webView_ = null;
        engine_ = null;
        visible_ = false;
        runOnFxQuietly(() -> {
            if (engine != null) {
                try {
                    engine.getLoadWorker().cancel();
                    engine.load(null);
                } catch (RuntimeException ignored) {
                }
            }
            if (stage != null) {
                try {
                    stage.close();
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    @FunctionalInterface
    private interface LoadAction {
        boolean executeAndIsSameDoc();
    }

    private void runLoadAndAwait(LoadAction fxAction, long timeoutMs, CancellationToken cancel) {
        if (Platform.isFxApplicationThread()) {
            throw new WebAutoException("error",
                    WebAutoI18n.get("webauto.dom.evalFailed", "Cannot block FX application thread waiting for navigation"));
        }
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();

        pendingPolicyError_.set(null);
        CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;
        CancellationToken.Handle cancelHook = token.onCancel(() -> loadFuture.cancel(true));
        AtomicReference<ChangeListener<Worker.State>> listenerRef = new AtomicReference<>();
        AtomicReference<Worker<Void>> workerRef = new AtomicReference<>();

        activeLoadFuture_ = loadFuture;
        try {
            runLaterFx(() -> {
                if (closed_.get() || token.isCancelled()) {
                    loadFuture.cancel(false);
                    return;
                }
                WebEngine engine = engine_;
                if (engine == null) {
                    loadFuture.completeExceptionally(
                            new WebAutoException("closed",
                                    WebAutoI18n.get("webauto.session.closed", config_.sessionId())));
                    return;
                }
                Worker<Void> worker = engine.getLoadWorker();
                workerRef.set(worker);
                internallyLoadingBlank_.set(false);
                if ((worker.getState() == Worker.State.SCHEDULED) || (worker.getState() == Worker.State.RUNNING)) {
                    worker.cancel();
                }
                final boolean[] sawActive = { false };
                ChangeListener<Worker.State> listener = (obs, oldVal, newVal) -> {
                    if ((newVal == Worker.State.SCHEDULED) || (newVal == Worker.State.RUNNING)) {
                        sawActive[0] = true;
                        return;
                    }
                    if (newVal == Worker.State.SUCCEEDED) {
                        ChangeListener<Worker.State> self = listenerRef.getAndSet(null);
                        if (self != null) {
                            worker.stateProperty().removeListener(self);
                        }
                        loadFuture.complete(null);
                    } else if (newVal == Worker.State.FAILED) {
                        ChangeListener<Worker.State> self = listenerRef.getAndSet(null);
                        if (self != null) {
                            worker.stateProperty().removeListener(self);
                        }
                        WebAutoException policyEx = pendingPolicyError_.getAndSet(null);
                        if (policyEx != null) {
                            loadFuture.completeExceptionally(policyEx);
                            return;
                        }
                        Throwable ex = worker.getException();
                        String msg = ((ex != null) && (ex.getMessage() != null))
                                ? ex.getMessage()
                                : WebAutoI18n.get(locale_, "webauto.window.status.failed");
                        loadFuture.completeExceptionally(new WebAutoException("navigation", msg, ex));
                    } else if (newVal == Worker.State.CANCELLED) {
                        if (sawActive[0] || !loadFuture.isDone()) {
                            ChangeListener<Worker.State> self = listenerRef.getAndSet(null);
                            if (self != null) {
                                worker.stateProperty().removeListener(self);
                            }
                            WebAutoException policyEx = pendingPolicyError_.getAndSet(null);
                            if (policyEx != null) {
                                loadFuture.completeExceptionally(policyEx);
                            } else {
                                loadFuture.cancel(false);
                            }
                        }
                    }
                };
                listenerRef.set(listener);
                worker.stateProperty().addListener(listener);
                try {
                    boolean sameDoc = fxAction.executeAndIsSameDoc();
                    if (sameDoc && !worker.isRunning()) {
                        ChangeListener<Worker.State> self = listenerRef.getAndSet(null);
                        if (self != null) {
                            worker.stateProperty().removeListener(self);
                        }
                        loadFuture.complete(null);
                    }
                } catch (RuntimeException ex) {
                    ChangeListener<Worker.State> self = listenerRef.getAndSet(null);
                    if (self != null) {
                        worker.stateProperty().removeListener(self);
                    }
                    loadFuture.completeExceptionally(ex);
                }
            });

            loadFuture.get(effectiveTimeout, TimeUnit.MILLISECONDS);
            WebAutoException policyEx = pendingPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
        } catch (TimeoutException ex) {
            cancelLoadWorkerQuietly();
            WebAutoException policyEx = pendingPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            throw new WebAutoException("timeout", WebAutoI18n.get("webauto.error.timeout", effectiveTimeout), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cancelLoadWorkerQuietly();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            cancelLoadWorkerQuietly();
            WebAutoException policyEx = pendingPolicyError_.getAndSet(null);
            if (policyEx != null) {
                throw policyEx;
            }
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof WebAutoException wae) {
                throw wae;
            }
            throw new WebAutoException("navigation",
                    (cause != null) ? cause.getMessage() : WebAutoI18n.get("webauto.error.unknown"), cause);
        } finally {
            activeLoadFuture_ = null;
            cancelHook.close();
            ChangeListener<Worker.State> listener = listenerRef.getAndSet(null);
            Worker<Void> worker = workerRef.get();
            if ((listener != null) && (worker != null)) {
                runOnFxQuietly(() -> worker.stateProperty().removeListener(listener));
            }
        }
    }

    private static boolean isSameDocumentFragmentChange(String currentUrl, String targetUrl) {
        if ((currentUrl == null) || (targetUrl == null) || !targetUrl.contains("#")) {
            return false;
        }
        try {
            URI cur = URI.create(currentUrl.trim());
            URI tgt = URI.create(targetUrl.trim());
            return cur.getScheme() != null
                    && cur.getScheme().equalsIgnoreCase(tgt.getScheme())
                    && String.valueOf(cur.getAuthority()).equalsIgnoreCase(String.valueOf(tgt.getAuthority()))
                    && String.valueOf(cur.getPath()).equals(String.valueOf(tgt.getPath()))
                    && String.valueOf(cur.getQuery()).equals(String.valueOf(tgt.getQuery()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private void cancelLoadWorkerQuietly() {
        runOnFxQuietly(() -> {
            WebEngine engine = engine_;
            if (engine != null) {
                engine.getLoadWorker().cancel();
            }
        });
    }

    private void ensureOpen(CancellationToken cancel) {
        if (cancel != null) {
            cancel.checkCancelled();
        }
        if (closed_.get() || (engine_ == null)) {
            throw new WebAutoException("closed", WebAutoI18n.get("webauto.session.closed", config_.sessionId()));
        }
    }

    private void logConsole(String msg) {
        if ((host_ != null) && (msg != null) && !msg.isEmpty()) {
            host_.write("webauto", msg, false);
        }
    }

    private void runOnFxAndAwait(Runnable action, long timeoutMs, CancellationToken cancel) {
        runOnFxAndAwait(() -> {
            action.run();
            return null;
        }, timeoutMs, cancel);
    }

    private <T> T runOnFxAndAwait(java.util.concurrent.Callable<T> callable, long timeoutMs,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        if (Platform.isFxApplicationThread()) {
            try {
                return callable.call();
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new WebAutoException("error", ex.getMessage(), ex);
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        CancellationToken.Handle cancelHook = token.onCancel(() -> future.cancel(true));
        try {
            runLaterFx(() -> {
                if (token.isCancelled()) {
                    future.cancel(false);
                    return;
                }
                try {
                    future.complete(callable.call());
                } catch (Throwable ex) {
                    future.completeExceptionally(ex);
                }
            });
            long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;
            return future.get(effectiveTimeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            throw new WebAutoException("timeout",
                    WebAutoI18n.get("webauto.error.timeout", (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS),
                    ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof WebAutoException wae) {
                throw wae;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new WebAutoException("error",
                    (cause != null) ? cause.getMessage() : WebAutoI18n.get("webauto.error.unknown"), cause);
        } finally {
            cancelHook.close();
        }
    }

    private static void runLaterFx(Runnable task) {
        try {
            if (Platform.isFxApplicationThread()) {
                task.run();
            } else {
                Platform.runLater(task);
            }
        } catch (IllegalStateException ex) {
            throw new WebAutoException("unavailable", WebAutoI18n.get("webauto.session.webviewUnavailable"), ex);
        }
    }

    private static void runOnFxQuietly(Runnable task) {
        try {
            if (Platform.isFxApplicationThread()) {
                task.run();
            } else {
                Platform.runLater(task);
            }
        } catch (IllegalStateException ignored) {
        }
    }
}
