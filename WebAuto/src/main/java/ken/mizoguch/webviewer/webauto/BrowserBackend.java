package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import ken.mizoguch.webviewer.plugin.WebAutoDebugBridge;

/**
 * Unified abstraction over an isolated browser session ({@code WebView} or CDP Chrome/Edge).
 */
interface BrowserBackend extends AutoCloseable {

    record PageInfo(String url, String title, String readyState) {

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("url", (url != null) ? url : "");
            obj.addProperty("title", (title != null) ? title : "");
            obj.addProperty("readyState", (readyState != null) ? readyState : "");
            return obj;
        }
    }

    record SessionConfig(
            String engine,
            String sessionId,
            boolean visible,
            int width,
            int height,
            String cdpUrl,
            String executablePath,
            Path profileDir,
            boolean autoDismissDialogs,
            String userAgent,
            Path downloadDir) {

        SessionConfig(
                String engine,
                String sessionId,
                boolean visible,
                int width,
                int height,
                String cdpUrl,
                String executablePath,
                Path profileDir,
                boolean autoDismissDialogs,
                String userAgent) {
            this(engine, sessionId, visible, width, height, cdpUrl, executablePath,
                    profileDir, autoDismissDialogs, userAgent, null);
        }
    }

    String engine();

    String sessionId();

    boolean visible();

    void navigate(String url, long timeoutMs, CancellationToken cancel);

    void back(long timeoutMs, CancellationToken cancel);

    void forward(long timeoutMs, CancellationToken cancel);

    void reload(long timeoutMs, CancellationToken cancel);

    PageInfo pageInfo(long timeoutMs, CancellationToken cancel);

    JsonObject evaluateJson(String script, long timeoutMs, CancellationToken cancel);

    default boolean supportsNativeMouseClick() {
        return false;
    }

    default void clickPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "clickPoint", engine()));
    }

    default void clickPoint(
            double x, double y, String button, int clickCount, int modifiers, long timeoutMs, CancellationToken cancel) {
        String norm = (button != null) ? button.trim().toLowerCase(Locale.ROOT) : "left";
        if ("left".equals(norm) && (clickCount <= 1) && (modifiers == 0)) {
            clickPoint(x, y, timeoutMs, cancel);
            return;
        }
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "clickPoint", engine()));
    }

    default void hoverPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "hoverPoint", engine()));
    }

    default void dragPoints(
            double fromX, double fromY, double toX, double toY, int steps, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "dragPoints", engine()));
    }

    default boolean supportsNativeKeyPress() {
        return false;
    }

    default void pressKey(String key, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "pressKey", engine()));
    }

    default void typeTextNative(String text, long delayMs, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "typeTextNative", engine()));
    }

    byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel);

    default byte[] captureElementScreenshotPng(
            double x, double y, double width, double height, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "elementScreenshot", engine()));
    }

    default void uploadFile(String targetSelector, Path localFile, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "uploadFile", engine()));
    }

    void setViewport(int width, int height, long timeoutMs, CancellationToken cancel);

    JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel);

    void clearCookies(long timeoutMs, CancellationToken cancel);

    default void setCookies(JsonArray cookies, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "setCookies", engine()));
    }

    default void deleteCookie(
            String name, String url, String domain, String path, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "deleteCookie", engine()));
    }

    default void setDialogPolicy(String action, String promptText, boolean once) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "handleDialog", engine()));
    }

    default JsonArray getDialogsJson() {
        return new JsonArray();
    }

    default void setExtraHeaders(Map<String, String> headers, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "setHeaders", engine()));
    }

    default boolean supportsNetworkIdleTracking() {
        return false;
    }

    default int inFlightRequestCount() {
        return 0;
    }

    default long lastNetworkActivityNanos() {
        return 0L;
    }

    default JsonObject waitForResponse(JsonObject condition, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "waitForResponse", engine()));
    }

    default byte[] printToPdf(JsonObject options, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "printToPdf", engine()));
    }

    default void setDownloadDir(Path downloadDir, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "setDownloadDir", engine()));
    }

    default JsonObject waitForDownload(JsonObject options, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "waitForDownload", engine()));
    }

    default JsonArray listTabs(long timeoutMs, CancellationToken cancel) {
        PageInfo info = pageInfo(timeoutMs, cancel);
        JsonObject tab = new JsonObject();
        tab.addProperty("tabId", "main");
        tab.addProperty("url", info.url());
        tab.addProperty("title", info.title());
        tab.addProperty("active", true);
        JsonArray arr = new JsonArray();
        arr.add(tab);
        return arr;
    }

    default JsonObject newTab(String url, boolean switchToTab, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "newTab", engine()));
    }

    default JsonObject switchTab(String tabId, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "switchTab", engine()));
    }

    default JsonObject closeTab(String tabId, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "closeTab", engine()));
    }

    void show();

    void hide();

    void applyTheme(String theme);

    void updateLocale(Locale locale);

    default AutoCloseable attachDebugger(String agentSource, WebAutoDebugBridge.DebugEventListener listener) {
        return () -> {
        };
    }

    default boolean dispatchAgentCommand(String id, String name, String argsJson) {
        return false;
    }

    default boolean setDebuggerRecording(boolean active) {
        return false;
    }

    @Override
    void close();
}
