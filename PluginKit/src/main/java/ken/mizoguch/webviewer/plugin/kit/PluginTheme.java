package ken.mizoguch.webviewer.plugin.kit;

import java.net.URL;
import java.util.Locale;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * Shared visual theme helper (Light / Dark) for WebPlugins JavaFX windows and dialogs.
 *
 * <p>Resolves the active theme from the host {@link WebViewerPlugin#theme()} when available,
 * falling back to the {@code decotofu.theme} system property and defaulting to {@code "light"}.
 */
public final class PluginTheme {

    public static final String PROPERTY_THEME = "decotofu.theme";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    private static final String LIGHT_RESOURCE = "plugin-light.css";
    private static final String DARK_RESOURCE = "plugin-dark.css";
    private static final String SCENE_PROP_KIT_URL = "webplugins.pluginTheme.url";
    private static final String SCENE_PROP_HOST_URL = "webplugins.hostTheme.url";

    private PluginTheme() {
    }

    /**
     * Normalizes an arbitrary theme string into {@code "dark"} or {@code "light"}.
     *
     * @param theme raw theme identifier
     * @return {@link #THEME_DARK} or {@link #THEME_LIGHT}
     */
    public static String normalize(String theme) {
        if ((theme != null) && THEME_DARK.equalsIgnoreCase(theme.trim())) {
            return THEME_DARK;
        }
        return THEME_LIGHT;
    }

    /**
     * Resolves the effective theme without a host reference.
     *
     * @return {@link #THEME_DARK} or {@link #THEME_LIGHT}
     */
    public static String resolve() {
        return normalize(System.getProperty(PROPERTY_THEME));
    }

    /**
     * Resolves the effective theme from the given host plugin when available.
     *
     * @param host host {@link WebViewerPlugin}, may be {@code null}
     * @return {@link #THEME_DARK} or {@link #THEME_LIGHT}
     */
    public static String resolve(WebViewerPlugin host) {
        if (host != null) {
            String hostTheme = host.theme();
            if ((hostTheme != null) && !hostTheme.trim().isEmpty()) {
                return normalize(hostTheme);
            }
        }
        return resolve();
    }

    /**
     * @param theme theme id to inspect
     * @return {@code true} when dark theme is active
     */
    public static boolean isDark(String theme) {
        return THEME_DARK.equals(normalize(theme));
    }

    /**
     * @param host host plugin to inspect
     * @return {@code true} when host uses dark theme
     */
    public static boolean isDark(WebViewerPlugin host) {
        return THEME_DARK.equals(resolve(host));
    }

    /**
     * Returns the window/scene fill color paired with the given theme to eliminate white flashes
     * before CSS finishes its first pass.
     *
     * @param theme theme id
     * @return matching scene background color
     */
    public static Color backgroundColor(String theme) {
        return isDark(theme) ? Color.web("#151a20") : Color.web("#f8fafc");
    }

    /**
     * Returns the external URL of PluginKit's built-in stylesheet for the given theme.
     *
     * @param theme theme id
     * @return external URL string, or {@code null} if resource cannot be located
     */
    public static String stylesheetUrl(String theme) {
        String resource = isDark(theme) ? DARK_RESOURCE : LIGHT_RESOURCE;
        URL url = PluginTheme.class.getResource(resource);
        return (url != null) ? url.toExternalForm() : null;
    }

    /**
     * Applies host and PluginKit stylesheets and background fill to a JavaFX {@link Scene}.
     *
     * @param scene target scene, may be {@code null}
     * @param host optional host plugin supplying theme id and stylesheet URL
     * @param overrideTheme explicit theme override ({@code "light"} / {@code "dark"}), or {@code null}
     */
    public static void applyToScene(Scene scene, WebViewerPlugin host, String overrideTheme) {
        if (scene == null) {
            return;
        }
        String effective = ((overrideTheme != null) && !overrideTheme.trim().isEmpty())
                ? normalize(overrideTheme)
                : resolve(host);

        Object prevHost = scene.getProperties().remove(SCENE_PROP_HOST_URL);
        if (prevHost instanceof String prevHostUrl) {
            scene.getStylesheets().remove(prevHostUrl);
        }
        Object prevKit = scene.getProperties().remove(SCENE_PROP_KIT_URL);
        if (prevKit instanceof String prevKitUrl) {
            scene.getStylesheets().remove(prevKitUrl);
        }

        String lightUrl = stylesheetUrl(THEME_LIGHT);
        if (lightUrl != null) {
            scene.getStylesheets().remove(lightUrl);
        }
        String darkUrl = stylesheetUrl(THEME_DARK);
        if (darkUrl != null) {
            scene.getStylesheets().remove(darkUrl);
        }

        String hostUrl = resolveHostStylesheetUrl(host, effective);
        if (hostUrl != null) {
            if (!scene.getStylesheets().contains(hostUrl)) {
                scene.getStylesheets().add(hostUrl);
            }
            scene.getProperties().put(SCENE_PROP_HOST_URL, hostUrl);
        }

        String kitUrl = isDark(effective) ? darkUrl : lightUrl;
        if ((kitUrl != null) && !scene.getStylesheets().contains(kitUrl)) {
            scene.getStylesheets().add(kitUrl);
            scene.getProperties().put(SCENE_PROP_KIT_URL, kitUrl);
        }

        scene.setFill(backgroundColor(effective));
    }

    static String resolveHostStylesheetUrl(WebViewerPlugin host, String effectiveTheme) {
        if ((host == null) || !equalsTheme(resolve(host), effectiveTheme)) {
            return null;
        }
        String hostUrl = host.themeStylesheetUrl();
        return ((hostUrl != null) && !hostUrl.isBlank()) ? hostUrl.trim() : null;
    }

    /**
     * Applies the host's resolved theme to a JavaFX {@link Scene}.
     *
     * @param scene target scene, may be {@code null}
     * @param host optional host plugin
     */
    public static void applyToScene(Scene scene, WebViewerPlugin host) {
        applyToScene(scene, host, null);
    }

    /**
     * Formats theme id consistently in lowercase English ({@code "light"} / {@code "dark"}).
     *
     * @param dark true for dark
     * @return theme id
     */
    public static String id(boolean dark) {
        return dark ? THEME_DARK : THEME_LIGHT;
    }

    static boolean equalsTheme(String a, String b) {
        return normalize(a).toLowerCase(Locale.ROOT).equals(normalize(b).toLowerCase(Locale.ROOT));
    }
}
