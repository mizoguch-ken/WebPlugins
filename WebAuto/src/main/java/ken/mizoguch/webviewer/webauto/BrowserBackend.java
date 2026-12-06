package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Locale;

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
            String userAgent) {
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

    default boolean supportsNativeKeyPress() {
        return false;
    }

    default void pressKey(String key, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "pressKey", engine()));
    }

    byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel);

    default void uploadFile(String targetSelector, Path localFile, long timeoutMs, CancellationToken cancel) {
        throw new WebAutoException("unsupported",
                WebAutoI18n.get("webauto.cdp.unsupportedOperation", "uploadFile", engine()));
    }

    void setViewport(int width, int height, long timeoutMs, CancellationToken cancel);

    JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel);

    void clearCookies(long timeoutMs, CancellationToken cancel);

    void show();

    void hide();

    void applyTheme(String theme);

    void updateLocale(Locale locale);

    @Override
    void close();
}
