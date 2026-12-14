package ken.mizoguch.webviewer.plugin.kit;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javafx.concurrent.Service;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * Base class of a plug-in which is a javafx Service : the plug-in of the page runs a task which
 * is restarted when the page is reloaded, so it can not extend PluginSupport, which is a class.
 *
 * The WebViewer which loaded the plug-in is kept here like in PluginSupport, so the plug-in has
 * only to write its own functions, its name and the task of the service.
 *
 * @param <V> the value of the task of the service
 *
 * @author mizoguch-ken
 */
public abstract class ServiceSupport<V> extends Service<V> implements WebViewerPlugin {

    private final HostRef host_;

    /**
     * a plug-in which holds no WebViewer yet : the WebViewer gives itself with initialize().<br>
     * The class extends a javafx Service, so it is built on the thread of the page.
     */
    protected ServiceSupport() {
        host_ = new HostRef();
    }

    /**
     * the WebViewer which loads the plug-in
     *
     * @param webViewer the WebViewer which loads the plug-in
     */
    @Override
    public void initialize(WebViewerPlugin webViewer) {
        host_.setWebViewer(webViewer);
    }

    /**
     * the WebViewer which loaded the plug-in
     *
     * @return the WebViewer, null when the plug-in is not initialized
     */
    protected WebViewerPlugin webViewer() {
        return host_.webViewer();
    }

    /**
     * the name of the object of the plug-in in the javascript of the page
     *
     * @return the name of the object
     */
    @Override
    public abstract String functionName();

    /**
     * Forwards the page load worker state to {@link HostRef#state(Worker.State)} (a default no-op).
     * Subclasses that hold page-scoped state, {@link ScriptNotifier} instances, open connections or
     * approvals, or an {@link InstanceRegistry} must override this method to reset or forward
     * page transitions ({@code SCHEDULED}, {@code RUNNING}, {@code CANCELLED}, {@code SUCCEEDED}).
     *
     * @param state the state of the task
     */
    @Override
    public void state(Worker.State state) {
        host_.state(state);
    }

    /**
     * nothing is closed when the WebViewer closes the plug-in
     */
    @Override
    public void close() {
        LicenseDialog.closeOpenDialogs(this);
        host_.close();
    }

    /**
     * the window of the WebViewer
     *
     * @return the window, null when the plug-in is not initialized
     */
    @Override
    public Stage stage() {
        return host_.stage();
    }

    /**
     * the icons of the window of the WebViewer
     *
     * @return the icons, empty when the plug-in is not initialized
     */
    @Override
    public List<Image> icons() {
        return host_.icons();
    }

    /**
     * the engine of the page of the WebViewer
     *
     * @return the engine, null when the plug-in is not initialized
     */
    @Override
    public WebEngine webEngine() {
        return host_.webEngine();
    }

    /**
     * the path of the directory of the page of the WebViewer
     *
     * @return the path, null when the plug-in is not initialized
     */
    @Override
    public Path webPath() {
        return host_.webPath();
    }

    @Override
    public boolean isLocalOrigin() {
        return host_.isLocalOrigin();
    }

    @Override
    public WebViewerPlugin findPlugin(String functionName) {
        return host_.findPlugin(functionName);
    }

    /**
     * write the trace of an exception in the console of the WebViewer
     *
     * @param name name of the plug-in
     * @param throwable the exception to write
     */
    @Override
    public void writeStackTrace(String name, Throwable throwable) {
        host_.writeStackTrace(name, throwable);
    }

    /**
     * write a message in the console of the WebViewer
     *
     * @param name name of the plug-in
     * @param msg message to write
     * @param err error flag of the console of the application
     */
    @Override
    public void write(String name, String msg, boolean err) {
        host_.write(name, msg, err);
    }

    @Override
    public Locale locale() {
        return host_.locale();
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        host_.onLanguageChanged(locale);
    }

    @Override
    public String theme() {
        return host_.theme();
    }

    @Override
    public String themeStylesheetUrl() {
        return host_.themeStylesheetUrl();
    }

    @Override
    public void onThemeChanged(String theme) {
        host_.onThemeChanged(theme);
    }

    /**
     * name of a function of the page the plug-in has to execute : the plug-in writes the name in
     * the javascript it executes in the page, so a name which comes from the page can not carry an
     * other javascript.<br>
     * The name is refused when it is not a name of function ; the plug-in of the page is written
     * in the console of the WebViewer.
     *
     * @param func name of the function of the page, null when the page does not want a notification
     * @return the name of the function, null when the name is refused or when the page wants none
     */
    protected String scriptFunction(String func) {
        if ((func == null) || ScriptFunction.isValid(func)) {
            return func;
        }
        write(functionName(), PluginI18n.kit(this, "kit.script.invalidFunctionName"), true);
        return null;
    }
}
