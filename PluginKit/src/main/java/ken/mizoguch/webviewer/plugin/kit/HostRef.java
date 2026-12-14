package ken.mizoguch.webviewer.plugin.kit;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * the WebViewer which loaded a plug-in : the methods of the WebViewer are kept here, so a
 * plug-in has only one copy of them whatever the class it extends.
 *
 * @author mizoguch-ken
 */
public class HostRef {

    private volatile WebViewerPlugin webViewer_;

    /**
     * a reference which holds no WebViewer yet
     */
    HostRef() {
        webViewer_ = null;
    }

    /**
     * the WebViewer which loads the plug-in
     *
     * @param webViewer the WebViewer
     */
    public void setWebViewer(WebViewerPlugin webViewer) {
        webViewer_ = webViewer;
    }

    /**
     * the WebViewer which loaded the plug-in
     *
     * @return the WebViewer, null when the plug-in is not initialized
     */
    public WebViewerPlugin webViewer() {
        return webViewer_;
    }

    /**
     * the plug-in is initialized when the WebViewer gave itself to it
     *
     * @return true when the WebViewer is known
     */
    public boolean isSet() {
        return webViewer_ != null;
    }

    /**
     * Default lifecycle hook invoked when the page load worker state changes.
     * Subclasses that retain page-scoped resources or notifiers must override {@code state(Worker.State)}.
     *
     * @param state the state of the task
     */
    public void state(Worker.State state) {
    }

    /**
     * Default lifecycle hook invoked when the host closes the plug-in.
     * Subclasses that hold native or external resources must override {@code close()}.
     */
    public void close() {
    }

    /**
     * the window of the WebViewer
     *
     * @return the window, null when the plug-in is not initialized
     */
    public Stage stage() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? viewer.stage() : null;
    }

    /**
     * the icons of the window of the WebViewer
     *
     * @return the icons, empty when the plug-in is not initialized
     */
    public List<Image> icons() {
        WebViewerPlugin viewer = webViewer_;
        if (viewer == null) {
            return new ArrayList<>();
        }
        List<Image> icons = viewer.icons();
        return (icons == null) ? new ArrayList<>() : icons;
    }

    /**
     * the engine of the page of the WebViewer
     *
     * @return the engine, null when the plug-in is not initialized
     */
    public WebEngine webEngine() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? viewer.webEngine() : null;
    }

    /**
     * the path of the directory of the page of the WebViewer
     *
     * @return the path, null when the plug-in is not initialized
     */
    public Path webPath() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? viewer.webPath() : null;
    }

    /**
     * Returns whether the host currently displays a local trusted {@code file://} page under
     * {@link #webPath()}. Fails closed ({@code false}) when detached ({@code webViewer_ == null})
     * or when the host reports a non-local origin.
     *
     * @return {@code true} when attached and the host reports a local origin, {@code false} otherwise
     */
    public boolean isLocalOrigin() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) && viewer.isLocalOrigin();
    }

    /**
     * Looks up another active {@link WebViewerPlugin} registered on the same host {@code WebViewer}
     * by its JavaScript {@link WebViewerPlugin#functionName()}.
     *
     * @param functionName plug-in function name (such as {@code "webauto"} or {@code "dbg"})
     * @return matching plug-in instance, or {@code null} when detached or unavailable
     */
    public WebViewerPlugin findPlugin(String functionName) {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? viewer.findPlugin(functionName) : null;
    }

    /**
     * write the trace of an exception in the console of the WebViewer
     *
     * @param name name of the plug-in
     * @param throwable the exception to write
     */
    public void writeStackTrace(String name, Throwable throwable) {
        WebViewerPlugin viewer = webViewer_;
        if (viewer != null) {
            viewer.writeStackTrace(name, throwable);
        }
    }

    /**
     * write a message in the console of the WebViewer
     *
     * @param name name of the plug-in
     * @param msg message to write
     * @param err error flag of the console of the application
     */
    public void write(String name, String msg, boolean err) {
        WebViewerPlugin viewer = webViewer_;
        if (viewer != null) {
            viewer.write(name, msg, err);
        }
    }

    /**
     * the display locale of the WebViewer
     *
     * @return the resolved locale
     */
    public Locale locale() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? PluginI18n.resolveLocale(viewer) : PluginI18n.resolveLocale();
    }

    /**
     * the visual theme of the WebViewer
     *
     * @return the resolved theme id ({@code "light"} or {@code "dark"})
     */
    public String theme() {
        WebViewerPlugin viewer = webViewer_;
        return PluginTheme.resolve(viewer);
    }

    /**
     * external stylesheet URL of the active host theme, or {@code null}
     *
     * @return stylesheet URL or {@code null}
     */
    public String themeStylesheetUrl() {
        WebViewerPlugin viewer = webViewer_;
        return (viewer != null) ? viewer.themeStylesheetUrl() : null;
    }

    /**
     * notifies shared kit dialogs of a host display language change
     *
     * @param locale newly selected display locale
     */
    public void onLanguageChanged(Locale locale) {
        LicenseDialog.refreshOpenDialogsLocale();
    }

    /**
     * notifies shared kit dialogs of a host visual theme change
     *
     * @param theme newly selected theme id
     */
    public void onThemeChanged(String theme) {
        LicenseDialog.applyThemeToOpenDialogs(theme);
    }
}
