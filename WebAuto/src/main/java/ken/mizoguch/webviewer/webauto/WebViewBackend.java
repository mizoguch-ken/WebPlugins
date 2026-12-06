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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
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
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginTheme;

/**
 * Isolated JavaFX {@link WebView} automation backend running in its own non-modal {@link Stage}
 * without exposing any host {@code window.<plugin>} bridges to automated target pages.
 */
final class WebViewBackend implements BrowserBackend {

    private final WebViewerPlugin host_;
    private final SessionConfig config_;
    private final WebAutoPolicy policy_;
    private final Runnable onEmergencyStop_;
    private final AtomicBoolean closed_ = new AtomicBoolean(false);
    private final AtomicBoolean internallyLoadingBlank_ = new AtomicBoolean(false);
    private final AtomicReference<WebAutoException> pendingPolicyError_ = new AtomicReference<>();

    private volatile Stage stage_;
    private volatile WebView webView_;
    private volatile WebEngine engine_;
    private volatile Label lblBadge_;
    private volatile Label lblUrl_;
    private volatile Label lblStatus_;
    private volatile Button btnStop_;
    private volatile CompletableFuture<Void> activeLoadFuture_;
    private volatile boolean visible_;
    private volatile String themeOverride_;
    private volatile Locale locale_;
    private volatile int viewportWidth_;
    private volatile int viewportHeight_;

    WebViewBackend(WebViewerPlugin host, SessionConfig config, Runnable onEmergencyStop) {
        this(host, config, new WebAutoPolicy(), WebAutoPolicy.DEFAULT_TIMEOUT_MS, CancellationToken.NONE, onEmergencyStop);
    }

    WebViewBackend(
            WebViewerPlugin host,
            SessionConfig config,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel,
            Runnable onEmergencyStop) {
        host_ = host;
        config_ = config;
        policy_ = (policy != null) ? policy : new WebAutoPolicy();
        onEmergencyStop_ = onEmergencyStop;
        visible_ = config.visible();
        locale_ = (host != null) ? host.locale() : Locale.ENGLISH;
        viewportWidth_ = Math.clamp(config.width(), 320, 4096);
        viewportHeight_ = Math.clamp(config.height(), 240, 4096);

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

        Button stopBtn = new Button(WebAutoI18n.get(locale_, "webauto.window.stop"));
        stopBtn.setFocusTraversable(false);
        stopBtn.setTooltip(new Tooltip(WebAutoI18n.get(locale_, "webauto.window.stopTooltip")));
        stopBtn.setOnAction(e -> {
            if (onEmergencyStop_ != null) {
                onEmergencyStop_.run();
            }
        });

        HBox topBar = new HBox(8.0, badge, urlLabel, statusLabel, stopBtn);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(6.0, 10.0, 6.0, 10.0));
        topBar.getStyleClass().add("tool-bar");

        WebView view = new WebView();
        view.setPrefSize(viewportWidth_, viewportHeight_);
        VBox.setVgrow(view, Priority.ALWAYS);
        WebEngine engine = view.getEngine();
        engine.setJavaScriptEnabled(true);
        String sanitizedUa = CdpBrowserLauncher.sanitizeUserAgent(config.userAgent());
        if (sanitizedUa != null) {
            engine.setUserAgent(sanitizedUa);
        }

        engine.setCreatePopupHandler(features -> null);
        if (config.autoDismissDialogs()) {
            engine.setOnAlert(ev -> logConsole(WebAutoI18n.get(locale_, "webauto.window.alertLogged", ev.getData())));
            engine.setConfirmHandler(msg -> {
                logConsole(WebAutoI18n.get(locale_, "webauto.window.confirmLogged", msg));
                return Boolean.FALSE;
            });
            engine.setPromptHandler(data -> {
                logConsole(WebAutoI18n.get(locale_, "webauto.window.promptLogged",
                        (data != null) ? data.getMessage() : ""));
                return null;
            });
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
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(buffered, "png", out);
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
    public void close() {
        if (!closed_.compareAndSet(false, true)) {
            return;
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
                    ChangeListener<Worker.State> self = listenerRef.get();
                    if (newVal == Worker.State.SUCCEEDED) {
                        if (self != null) {
                            worker.stateProperty().removeListener(self);
                        }
                        loadFuture.complete(null);
                    } else if (newVal == Worker.State.FAILED) {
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
                        worker.stateProperty().removeListener(listener);
                        loadFuture.complete(null);
                    }
                } catch (RuntimeException ex) {
                    worker.stateProperty().removeListener(listener);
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
            ChangeListener<Worker.State> listener = listenerRef.get();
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
