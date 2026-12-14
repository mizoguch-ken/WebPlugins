package ken.mizoguch.webviewer.plugin;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;

/**
 * The WebViewer gives this interface to its plug-ins and loads the plug-in jars with itself as
 * the parent of their class loader, so the copy of the interface which links a plug-in is the
 * copy of the WebViewer which reads it : a plug-in must not shade this package, it is compiled
 * against it.
 *
 * @author mizoguch-ken
 */
public interface WebViewerPlugin {

    /**
     * Controls how a plug-in participates when a popup {@code WebViewer} window is opened from
     * a trusted page.
     */
    enum PopupPolicy {
        /**
         * Creates a dedicated plug-in instance owned and closed by the popup window.
         */
        ISOLATED,
        /**
         * Shares the parent window's plug-in instance without transferring close ownership.
         */
        SHARED,
        /**
         * Excludes the plug-in from popup windows.
         */
        NONE
    }

    // webviewer -> plugin
    /**
     * Initializes this plug-in with its host WebViewer.
     * Invoked on the JavaFX Application Thread.
     *
     * @param webViewer host WebViewer instance
     */
    void initialize(WebViewerPlugin webViewer);

    /**
     * Returns the JavaScript property name under {@code window} where {@link #jsApi()} is bound.
     * May be invoked before {@link #initialize(WebViewerPlugin)} to check for duplicate names.
     *
     * @return member name, or {@code null}/empty if no JavaScript object is exposed
     */
    String functionName();

    /**
     * Notifies this plug-in of the WebEngine load worker state for trusted pages.
     * Invoked on the JavaFX Application Thread.
     *
     * @param state current load worker state (never {@code SUCCEEDED} for untrusted origins)
     */
    void state(Worker.State state);

    /**
     * Releases resources held by this plug-in.
     * May be invoked either on the JavaFX Application Thread during normal window shutdown
     * or on a JVM shutdown hook thread during non-UI fallback cleanup.
     */
    void close();

    /**
     * Returns the facade object bound onto {@code window.<functionName>} in WebView JavaScript.
     * Built-in plug-ins override this to expose only intended script API methods while hiding host
     * lifecycle and internal accessors.
     *
     * @return object exposed to WebView JavaScript
     */
    default Object jsApi() {
        return this;
    }

    /**
     * Returns how this plug-in should participate when a trusted page opens a popup window.
     *
     * @return popup participation policy (defaults to {@link PopupPolicy#SHARED})
     */
    default PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    /**
     * Creates a dedicated instance for a popup window when {@link #popupPolicy()} is
     * {@link PopupPolicy#ISOLATED}.
     *
     * @return fresh uninitialized plug-in instance for the popup host
     * @throws ReflectiveOperationException if instantiation fails
     */
    default WebViewerPlugin createPopupInstance() throws ReflectiveOperationException {
        return getClass().getDeclaredConstructor().newInstance();
    }

    // plugin -> webviewer
    /**
     * Returns the primary JavaFX stage hosting the WebView.
     *
     * @return host stage, or {@code null} when detached
     */
    Stage stage();

    /**
     * Returns the window icon list shared by the host stage.
     *
     * @return icon list, or {@code null} when detached
     */
    List<Image> icons();

    /**
     * Returns the JavaFX {@link WebEngine} for the host WebView.
     *
     * @return host web engine, or {@code null} when detached
     */
    WebEngine webEngine();

    /**
     * Returns the root web directory trusted for script bridge injection.
     *
     * @return web root directory path, or {@code null} when detached
     */
    Path webPath();

    /**
     * Returns whether the host currently displays a local trusted {@code file://} page under
     * {@link #webPath()}. Hosts that do not track origin locality default to {@code true}.
     *
     * @return {@code true} for local trusted pages, {@code false} for remote HTTP(S) origins
     */
    default boolean isLocalOrigin() {
        return true;
    }

    /**
     * Looks up another active {@link WebViewerPlugin} registered on the same host {@code WebViewer}
     * by its JavaScript {@link #functionName()}.
     *
     * @param functionName plug-in function name (such as {@code "webauto"} or {@code "dbg"})
     * @return matching plug-in instance, or {@code null} when unavailable
     */
    default WebViewerPlugin findPlugin(String functionName) {
        return null;
    }

    // console
    /**
     * Writes an exception stack trace to the host console log.
     *
     * @param name logger/source name
     * @param throwable exception to log
     */
    void writeStackTrace(String name, Throwable throwable);

    /**
     * Writes a log message to the host console log.
     *
     * @param name logger/source name
     * @param msg message text
     * @param err {@code true} to log as an error/warning
     */
    void write(String name, String msg, boolean err);

    // localization
    /**
     * Returns the active display locale configured for the host application.
     *
     * @return active locale ({@link Locale#JAPANESE} or {@link Locale#ENGLISH})
     */
    default Locale locale() {
        String prop = System.getProperty("decotofu.language");
        if (prop != null) {
            String norm = prop.trim().toLowerCase(Locale.ROOT);
            if ("ja".equals(norm) || "japanese".equals(norm)
                    || norm.startsWith("ja-") || norm.startsWith("ja_")) {
                return Locale.JAPANESE;
            }
            if (!norm.isEmpty() && !"auto".equals(norm)) {
                return Locale.ENGLISH;
            }
        }
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        if ((display != null) && "ja".equalsIgnoreCase(display.getLanguage())) {
            return Locale.JAPANESE;
        }
        return Locale.ENGLISH;
    }

    /**
     * Called when the application display language changes at runtime.
     * Invoked on the JavaFX Application Thread.
     *
     * @param locale newly selected display locale
     */
    default void onLanguageChanged(Locale locale) {
    }

    // theme
    /**
     * Returns the active visual theme id configured for the host application.
     *
     * @return {@code "dark"} or {@code "light"}
     */
    default String theme() {
        String prop = System.getProperty("decotofu.theme");
        if ((prop != null) && "dark".equalsIgnoreCase(prop.trim())) {
            return "dark";
        }
        return "light";
    }

    /**
     * Returns the external URL of the host application's active JavaFX theme stylesheet,
     * if available.
     *
     * @return stylesheet external URL, or {@code null} when unavailable
     */
    default String themeStylesheetUrl() {
        return null;
    }

    /**
     * Called when the application visual theme changes at runtime.
     * Invoked on the JavaFX Application Thread.
     *
     * @param theme newly selected theme id ({@code "light"} or {@code "dark"})
     */
    default void onThemeChanged(String theme) {
    }
}
