package ken.mizoguch.webviewer.dbg;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.web.WebEngine;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.PluginTheme;
import ken.mizoguch.webviewer.plugin.kit.ScriptFunction;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 * the debugger of the page : the plug-in reads the messages of the console of the page, the
 * errors of the page and the requests of the page, and it shows them in a panel of its own which
 * keeps the elements, the sources, the requests and the storage of the page, as the debugger of a
 * browser does.<br>
 * The plug-in writes the messages of the page in the console of the WebViewer too, when the page
 * asks it.<br>
 * The files of the debugger are kept in the jar of the plug-in : the plug-in writes them in a
 * directory created for the run of the WebViewer and removes them when the plug-in closes, so the
 * page needs no network and an other user of the computer can not read the files of the page.
 *
 * @author mizoguch-ken
 */
public class Dbg extends PluginSupport {

    private static final String FUNCTION_NAME = "dbg";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Dbg.class);

    /**
     * the tree of the jar of the plug-in which holds Firebug Lite
     */
    private static final String FIREBUG_TREE = "firebug-lite";

    /**
     * the tree of the jar of the plug-in which holds the panel of the plug-in, the agent of the
     * page, the page of the test of the plug-in and the page which probes the engine of the page
     */
    static final String DBG_TREE = "dbg";

    /**
     * the directory of the tree of the jar which holds the file of Firebug Lite
     */
    private static final String FIREBUG_BUILD = "build";

    private volatile boolean isConsoleOut_;
    private volatile boolean isHook_;
    private volatile boolean isFirebug_;

    private final Bridge bridge_ = new Bridge(this);
    private final Agent agent_ = new Agent(this);
    private final DevTools devTools_ = new DevTools(this, bridge_);
    private final PageJsApi jsApi_ = new PageJsApi();
    private final PanelJsApi panelJsApi_ = new PanelJsApi();

    private Path filesDir_;
    private boolean isFilesWritten_;
    private volatile String version_;
    private volatile String lastError_;

    /**
     * Restricted JavaScript API facade bound to {@code window.dbg} inside WebViewer pages.
     */
    public final class PageJsApi {

        private PageJsApi() {
        }

        public void licenses() {
            Dbg.this.licenses();
        }

        public void firebug() throws IOException {
            Dbg.this.firebug();
        }

        public void devtools() {
            Dbg.this.devtools();
        }

        public void devtoolsClose() {
            Dbg.this.devtoolsClose();
        }

        public boolean isDevtools() {
            return Dbg.this.isDevtools();
        }

        public void setConsoleHook(boolean state) {
            Dbg.this.setConsoleHook(state);
        }

        public boolean isConsoleHook() {
            return Dbg.this.isConsoleHook();
        }

        public String journal(String kind, String limit) {
            return Dbg.this.journal(kind, limit);
        }

        public String cmd(String name, String arguments) {
            return Dbg.this.cmd(name, arguments);
        }

        public void up(String kind, String json) {
            Dbg.this.up(kind, json);
        }

        public void clear() {
            Dbg.this.clear();
        }

        public void clearConsole() {
            Dbg.this.clearConsole();
        }

        public void clearNetwork() {
            Dbg.this.clearNetwork();
        }

        public boolean copyText(String text) {
            return Dbg.this.copyText(text);
        }

        public String save(String kind, String file) {
            return Dbg.this.save(kind, file);
        }

        public String exportJournal(String kind) {
            return Dbg.this.exportJournal(kind);
        }

        public String version() {
            return Dbg.this.version();
        }

        public void setConsoleOut(boolean state) {
            Dbg.this.setConsoleOut(state);
        }

        public boolean isConsoleOut() {
            return Dbg.this.isConsoleOut();
        }

        public void debug(String value) {
            Dbg.this.debug(value);
        }

        public void info(String value) {
            Dbg.this.info(value);
        }

        public void log(String value) {
            Dbg.this.log(value);
        }

        public void error(String value) {
            Dbg.this.error(value);
        }

        public void warn(String value) {
            Dbg.this.warn(value);
        }

        public String lastError() {
            return Dbg.this.lastError();
        }

        public String status() {
            return Dbg.this.status();
        }
    }

    /**
     * Dedicated restricted bridge bound to {@code window.dbg} inside the DevTools panel itself.
     */
    public final class PanelJsApi {

        private PanelJsApi() {
        }

        public void licenses() {
            Dbg.this.licenses();
        }

        public String cmd(String name, String arguments) {
            return Dbg.this.cmd(name, arguments);
        }

        public String journal(String kind, String limit) {
            return Dbg.this.journal(kind, limit);
        }

        public String save(String kind, String file) {
            return Dbg.this.save(kind, file);
        }

        public String exportJournal(String kind) {
            return Dbg.this.exportJournal(kind);
        }

        public void clear() {
            Dbg.this.clear();
        }

        public void clearConsole() {
            Dbg.this.clearConsole();
        }

        public void clearNetwork() {
            Dbg.this.clearNetwork();
        }

        public boolean copyText(String text) {
            return Dbg.this.copyText(text);
        }

        public String version() {
            return Dbg.this.version();
        }

        public String theme() {
            return devTools_.effectiveTheme();
        }

        public void setTheme(String theme) {
            Dbg.this.setTheme(theme);
        }
    }

    /**
     * the page and the window of the test of the plug-in, kept when the plug-in is not loaded by a
     * WebViewer, as when the jar of the plug-in is run alone
     */
    private WebEngine localEngine_;
    private Stage localStage_;

    /**
     *
     */
    public Dbg() {
        isConsoleOut_ = false;
        isHook_ = false;
        isFirebug_ = false;
        filesDir_ = null;
        isFilesWritten_ = false;
    }

    /**
     * show the licenses of the libraries the jar of the plug-in ships with
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * @return the most recent error logged by this plug-in, or null
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * @return runtime status snapshot JSON for the debugger plug-in
     */
    public String status() {
        Journal journal = bridge_.journal();
        String errField = (lastError_ == null)
                ? (Json.string("lastError") + ":null")
                : Json.field("lastError", lastError_);
        return "{" + Json.field("devtools", devTools_.isOpen())
                + "," + Json.field("hook", isHook_)
                + "," + Json.field("consoleOut", isConsoleOut_)
                + "," + Json.field("firebug", isFirebug_)
                + "," + Json.field("consoleCount", journal.size(Journal.CONSOLE))
                + "," + Json.field("networkCount", journal.size(Journal.NETWORK))
                + "," + Json.field("dropped", journal.dropped())
                + "," + Json.field("version", version())
                + "," + Json.field("theme", devTools_.effectiveTheme())
                + "," + errField
                + "}";
    }

    /**
     * updates the DevTools panel visual theme ({@code "light"} or {@code "dark"})
     *
     * @param theme requested theme identifier
     */
    public void setTheme(String theme) {
        devTools_.applyTheme(theme);
        bridge_.send("dbgUi.theme", "{\"theme\":" + Json.string(devTools_.effectiveTheme()) + "}");
    }

    /**
     * show the debugger of the page kept in the jar of the plug-in : Firebug Lite is an other
     * debugger than the panel of the plug-in, which reads less of the page ; the page keeps
     * calling it, so the plug-in writes it again when the page is loaded again
     */
    public void firebug() throws IOException {
        isFirebug_ = true;
        injectFirebug();
    }

    /**
     * write the script tag of Firebug Lite in the page
     *
     * @throws java.io.IOException when the files of the plug-in can not be written
     */
    private void injectFirebug() throws IOException {
        final Path local = files().resolve(FIREBUG_TREE);
        final String build = local.resolve(FIREBUG_BUILD).toUri().toString();
        final String base = local.toUri().toString();

        runLaterFx(() -> {
            WebEngine webEngine = pageEngine();

            if (webEngine == null) {
                return;
            }
            try {
                webEngine.executeScript(
                        "if(!document.getElementById('FirebugLite')){"
                                + "E=document['createElement'+'NS']&&document.documentElement.namespaceURI;"
                                + "E=E?document['createElement'+'NS'](E,'script'):document['createElement']('script');"
                                + "E['setAttribute']('id','FirebugLite');"
                                + "E['setAttribute']('src','"
                                + ScriptValue.quote(build)
                                + "' + 'firebug-lite-beta.js'+'#startOpened');"
                                + "E['setAttribute']('FirebugLite','4');"
                                + "(document['getElementsByTagName']('head')[0]||document['getElementsByTagName']('body')[0]).appendChild(E);"
                                + "E=new Image;"
                                + "E['setAttribute']('src','" + ScriptValue.quote(base) + "'+'#startOpened');"
                                + "}");
            } catch (RuntimeException ex) {
                writeStackTrace(FUNCTION_NAME, ex);
            }
        });
    }

    /**
     * show the panel of the plug-in : the console, the elements, the sources, the requests and the
     * storage of the page. The agent of the page is written when the panel is opened, so the panel
     * reads the messages of the page from its opening
     */
    public void devtools() {
        setConsoleHook(true);
        devTools_.open();
    }

    /**
     * close the panel of the plug-in : the plug-in keeps the messages of the page it read, so the
     * panel shows them again when it is opened again
     */
    public void devtoolsClose() {
        devTools_.close();
    }

    /**
     * the panel of the plug-in
     *
     * @return true when the panel of the plug-in is open
     */
    public boolean isDevtools() {
        return devTools_.isOpen();
    }

    /**
     * read the messages of the page : the console of the page, the errors of the page and the
     * requests of the page are read by the agent the plug-in writes in the page
     *
     * @param state state of the hook of the page
     */
    public void setConsoleHook(boolean state) {
        isHook_ = state;
        if (state) {
            agent_.install();
        } else {
            agent_.remove();
        }
    }

    /**
     * the messages of the page
     *
     * @return true when the plug-in reads the console, the errors and the requests of the page
     */
    public boolean isConsoleHook() {
        return isHook_;
    }

    /**
     * the messages of the page kept for the panel, oldest first, as a json array : the panel reads
     * them when it is opened, after the page wrote them already
     *
     * @param kind kind of the messages, network for the requests of the page, console else
     * @param limit maximum number of the messages, the last ones are kept
     * @return a json array of the messages of the page
     */
    public String journal(String kind, String limit) {
        Journal journal = bridge_.journal();

        if (Journal.NETWORK.equals(kind)) {
            return journal.entries(Journal.NETWORK, Journal.limit(limit, Journal.NETWORK_MAX));
        }
        return journal.entries(Journal.CONSOLE, Journal.limit(limit, Journal.CONSOLE_MAX));
    }

    /**
     * a work the panel of the plug-in asks the page for : the page answers with a message which
     * carries the identifier given back here, because the answer of the page is not ready when
     * this function gives back
     *
     * @param name name of the work of the agent of the page
     * @param arguments arguments of the work, written in json by the panel
     * @return a json object which carries the identifier of the work
     */
    public String cmd(String name, String arguments) {
        String work = scriptFunction(name);

        if (work == null) {
            return "{\"error\":" + Json.string(I18N.get(this, "dbg.cmd.incorrectWorkName")) + "}";
        }
        return bridge_.command(work, arguments);
    }

    /**
     * a message the agent of the page sends to the plug-in
     *
     * @param kind kind of the message, written by the agent of the plug-in
     * @param json the message of the page, written in json
     */
    public void up(String kind, String json) {
        bridge_.page(kind, json);
    }

    /**
     * forget the messages of the page kept for the panel
     */
    public void clear() {
        bridge_.journal().clear();
        bridge_.send("dbgUi.clear", "{}");
    }

    /**
     * forget only the console messages kept for the panel
     */
    public void clearConsole() {
        bridge_.journal().clearConsole();
        bridge_.send("dbgUi.clearConsole", "{}");
    }

    /**
     * forget only the network request messages kept for the panel
     */
    public void clearNetwork() {
        bridge_.journal().clearNetwork();
        bridge_.send("dbgUi.clearNetwork", "{}");
    }

    /**
     * copy text to the system clipboard on the JavaFX application thread
     *
     * @param text text to copy
     * @return true when text was accepted, false if null
     */
    public boolean copyText(String text) {
        if (text == null) {
            return false;
        }
        runOnFx(() -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(text);
            Clipboard.getSystemClipboard().setContent(content);
        });
        return true;
    }

    /**
     * opens a save file dialog to persistently export captured console or network logs as text or JSON
     *
     * @param kind {@code "network"} for network logs, otherwise console logs
     * @return JSON result with {@code file}/{@code count}, {@code {"cancelled":true}}, or {@code {"error":...}}
     */
    public String exportJournal(String kind) {
        if (!Platform.isFxApplicationThread()) {
            return "{" + Json.field("error", I18N.get(this, "dbg.export.notFxThread")) + "}";
        }
        boolean net = Journal.NETWORK.equals(kind);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(this, net ? "dbg.export.title.network" : "dbg.export.title.console"));
        chooser.setInitialFileName(net ? "network-log.txt" : "console-log.txt");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(I18N.get(this, "dbg.export.filter.txt"), "*.txt"),
                new FileChooser.ExtensionFilter(I18N.get(this, "dbg.export.filter.json"), "*.json"));
        Path root = webPath();
        if ((root != null) && Files.isDirectory(root)) {
            chooser.setInitialDirectory(root.toFile());
        }
        Window owner = devTools_.ownerWindow();
        java.io.File chosen = chooser.showSaveDialog(owner);
        if (chosen == null) {
            return "{" + Json.field("cancelled", true) + "}";
        }
        Path to = chosen.toPath();
        Journal journal = bridge_.journal();
        String journalKind = net ? Journal.NETWORK : Journal.CONSOLE;
        String text = to.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json")
                ? journal.entries(journalKind, net ? Journal.NETWORK_MAX : Journal.CONSOLE_MAX)
                : journal.text(journalKind);
        try {
            Path parent = to.getParent();
            if ((parent != null) && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            Files.writeString(to, text, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
            return "{" + Json.field("error", I18N.get(this, "dbg.save.writeFailed", to.toString())) + "}";
        }
        return "{" + Json.field("file", to.toString().replace('\\', '/'))
                + "," + Json.field("count", journal.size(journalKind)) + "}";
    }

    /**
     * write the messages of the page the plug-in keeps in a file of the run of the WebViewer, so
     * the user reads them out of the panel : a name which ends with .txt holds the messages as
     * text, an other name holds them in json, as the panel reads them<br>
     * The file is kept in the directory the plug-in wrote for the run and removed when the
     * WebViewer closes the plug-in, so an other user of the computer can not read the page.
     *
     * @param kind kind of the messages, network for the requests of the page, console else
     * @param file name of the file under the directory of the run, journal.json else
     * @return a json object which carries the file the plug-in wrote and the number of the messages
     */
    public String save(String kind, String file) {
        String name = ((file == null) || file.trim().isEmpty()) ? "journal.json" : file.trim();
        Path local;

        try {
            local = files();
        } catch (IOException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
            return "{" + Json.field("error", I18N.get(this, "dbg.save.filesUnavailable")) + "}";
        }
        Path to = SandboxPath.resolve(local, name);

        if (to == null) {
            return "{" + Json.field("error", I18N.get(this, "dbg.save.pathIncorrect", name)) + "}";
        }
        Path normLocal = local.toAbsolutePath().normalize();
        Path normTo = to.toAbsolutePath().normalize();
        Path dbgDir = normLocal.resolve(DBG_TREE).normalize();
        Path firebugDir = normLocal.resolve(FIREBUG_TREE).normalize();
        if (normTo.equals(normLocal)
                || normTo.equals(dbgDir) || normTo.startsWith(dbgDir)
                || normTo.equals(firebugDir) || normTo.startsWith(firebugDir)) {
            return "{" + Json.field("error", I18N.get(this, "dbg.save.pathIncorrect", name)) + "}";
        }
        boolean net = Journal.NETWORK.equals(kind);
        Journal journal = bridge_.journal();
        String text = name.toLowerCase(Locale.ROOT).endsWith(".txt")
                ? journal.text(net ? Journal.NETWORK : Journal.CONSOLE)
                : journal.entries(net ? Journal.NETWORK : Journal.CONSOLE, net ? Journal.NETWORK_MAX : Journal.CONSOLE_MAX);

        try {
            Path parent = to.getParent();

            if ((parent != null) && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            Files.writeString(to, text, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
            return "{" + Json.field("error", I18N.get(this, "dbg.save.writeFailed", name)) + "}";
        }
        return "{" + Json.field("file", local.relativize(to).toString().replace('\\', '/'))
                + "," + Json.field("count", journal.size(net ? Journal.NETWORK : Journal.CONSOLE)) + "}";
    }

    /**
     * the version of the plug-in, kept in the manifest of the jar of the plug-in
     *
     * @return the version of the plug-in, dev when the jar of the plug-in holds no version
     */
    public String version() {
        if (version_ == null) {
            version_ = readVersion();
        }
        return version_;
    }

    /**
     * the version of the jar which holds the classes of the plug-in
     *
     * @return the version of the plug-in, dev when it is unknown
     */
    private String readVersion() {
        try {
            Path jar = Path.of(Dbg.class.getProtectionDomain().getCodeSource().getLocation().toURI());

            if (!Files.isDirectory(jar)) {
                try (JarFile jarFile = new JarFile(jar.toFile())) {
                    Manifest manifest = jarFile.getManifest();
                    if (manifest != null) {
                        Attributes attributes = manifest.getMainAttributes();
                        String version = attributes.getValue(Attributes.Name.IMPLEMENTATION_VERSION);

                        if (version != null) {
                            return version;
                        }
                    }
                }
            }
        } catch (Exception ex) {
            // the plug-in is run out of a jar : the version of the build is not kept
        }
        Package pack = Dbg.class.getPackage();
        String version = (pack == null) ? null : pack.getImplementationVersion();

        return (version == null) ? "dev" : version;
    }

    /**
     * write the messages of the page in the console of the WebViewer too
     *
     * @param state state of the console of the WebViewer
     */
    public void setConsoleOut(boolean state) {
        isConsoleOut_ = state;
    }

    /**
     * @return true when messages are mirrored to the WebViewer console
     */
    public boolean isConsoleOut() {
        return isConsoleOut_;
    }

    /**
     *
     * @param value
     */
    public void debug(String value) {
        console("console.debug", value, false);
    }

    /**
     *
     * @param value
     */
    public void info(String value) {
        console("console.info", value, false);
    }

    /**
     *
     * @param value
     */
    public void log(String value) {
        console("console.log", value, false);
    }

    /**
     *
     * @param value
     */
    public void error(String value) {
        console("console.error", value, true);
    }

    /**
     *
     * @param value
     */
    public void warn(String value) {
        console("console.warn", value, false);
    }

    /**
     * mirror an incoming page console message to the WebViewer console when enabled
     *
     * @param json serialized console event from agent.js
     */
    void mirrorToConsole(String json) {
        if (!isConsoleOut_ || (json == null) || "webviewer".equals(Json.fieldText(json, "src"))) {
            return;
        }
        String rendered = Journal.render(Journal.CONSOLE, json);
        if (rendered.isEmpty()) {
            return;
        }
        boolean err = "error".equals(Json.fieldText(json, "level"));
        writeToHostConsole(FUNCTION_NAME, rendered, err);
    }

    private void writeToHostConsole(String name, String msg, boolean err) {
        super.write(name, msg, err);
        if (webViewer() == null) {
            // the jar of the plug-in is run alone : the plug-in holds no console of a WebViewer
            System.out.println(name + ": " + msg);
        }
    }

    /**
     * write a message on the console of the web page and on the console of the application
     *
     * @param console javascript name of the console function of the web page
     * @param value message of the page
     * @param err error flag of the console of the application
     */
    private void console(String console, String value, boolean err) {
        // the name of the function of the page is written in the javascript of the plug-in
        if (!ScriptFunction.isValid(console)) {
            write(FUNCTION_NAME, I18N.get(this, "dbg.console.invalidFunction", console), true);
            return;
        }
        if (isConsoleOut_ && !isHook_) {
            write(FUNCTION_NAME, value, err);
        }
        runLaterFx(() -> {
            WebEngine webEngine = pageEngine();

            if (webEngine != null) {
                // the message of the page is escaped : it can not carry an other javascript
                try {
                    webEngine.executeScript(console + "(" + ScriptValue.literal(value) + ")");
                } catch (RuntimeException ex) {
                    writeStackTrace(FUNCTION_NAME, ex);
                }
            } else if (isConsoleOut_ && isHook_) {
                write(FUNCTION_NAME, value, err);
            }
        });
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    Object panelApi() {
        return panelJsApi_;
    }

    Bridge bridge() {
        return bridge_;
    }

    @Override
    public void state(Worker.State state) {
        super.state(state);
        if (state != Worker.State.SUCCEEDED) {
            return;
        }
        // a page which is loaded again knows nothing of the agent and of the debugger of the page before it
        if (isHook_) {
            agent_.install();
        }
        if (isFirebug_) {
            try {
                injectFirebug();
            } catch (IOException ex) {
                writeStackTrace(FUNCTION_NAME, ex);
            }
        }
        bridge_.send("dbgUi.state", panelState());
    }

    @Override
    public void writeStackTrace(String name, Throwable throwable) {
        if (throwable != null) {
            String msg = throwable.getMessage();
            lastError_ = ((msg != null) && !msg.isEmpty()) ? msg : throwable.getClass().getSimpleName();
        }
        super.writeStackTrace(name, throwable);
    }

    @Override
    public void write(String name, String msg, boolean err) {
        if (err && (msg != null) && !msg.isEmpty()) {
            lastError_ = msg;
        }
        writeToHostConsole(name, msg, err);
        bridge_.page(Bridge.LOG, message(err ? "error" : "log", "webviewer", Json.string(msg)));
    }

    @Override
    public void close() {
        try {
            devTools_.close(this::removeFiles);
            isHook_ = false;
            isFirebug_ = false;
            lastError_ = null;
        } finally {
            super.close();
        }
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.ISOLATED;
    }

    /**
     * the messages of the page which are read by the plug-in
     *
     * @param level level of the message of the console
     * @param source origin of the message, the page or the console of the WebViewer
     * @param value value of the message, written in json
     * @return the message of the console, written in json as the agent of the page writes it
     */
    private static String message(String level, String source, String value) {
        return "{\"level\":" + Json.string(level) + ",\"time\":" + System.currentTimeMillis()
                + ",\"src\":" + Json.string(source) + ",\"args\":[{\"t\":\"string\",\"v\":" + value + "}]}";
    }

    /**
     * the directory of the run of the WebViewer which holds the files of the plug-in : the
     * directory is created for the run and removed when the WebViewer closes the plug-in, so an
     * other user of the computer can not read the files of the page
     *
     * @return the path of the directory
     * @throws java.io.IOException when the directory can not be created
     */
    synchronized Path files() throws IOException {
        if (filesDir_ == null) {
            filesDir_ = Files.createTempDirectory(FUNCTION_NAME + "_");
            try {
                Files.setPosixFilePermissions(filesDir_,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            } catch (UnsupportedOperationException | IOException ignored) {
            }
        }
        if (!isFilesWritten_) {
            Archive.write(Dbg.class, filesDir_,
                    name -> write(FUNCTION_NAME, I18N.get(this, "dbg.archive.invalidFile", name), true),
                    FIREBUG_TREE, DBG_TREE);
            isFilesWritten_ = true;
        }
        return filesDir_;
    }

    /**
     * the address of a file of the plug-in, written in the directory of the run
     *
     * @param file name of the file under the tree of the plug-in
     * @return the address the page of a web view reads
     * @throws java.io.IOException when the files of the plug-in can not be written
     */
    String pageUri(String file) throws IOException {
        return files().resolve(DBG_TREE).resolve(file).toUri().toString();
    }

    /**
     * remove the files of the plug-in written for the run of the WebViewer
     */
    private synchronized void removeFiles() {
        Path local = filesDir_;

        filesDir_ = null;
        isFilesWritten_ = false;
        if (local == null) {
            return;
        }
        try (Stream<Path> tree = Files.walk(local)) {
            tree.sorted(Comparator.reverseOrder()).forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ex) {
                    writeStackTrace(FUNCTION_NAME, ex);
                }
            });
        } catch (IOException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
        }
    }

    /**
     * the engine of the page of the WebViewer, or the page of the test of the plug-in when the
     * plug-in is run alone
     *
     * @return the engine of the page, null when no page is read
     */
    WebEngine pageEngine() {
        WebEngine engine = webEngine();

        return (engine != null) ? engine : localEngine_;
    }

    /**
     * the window of the WebViewer, or the window of the test of the plug-in when the plug-in is
     * run alone
     *
     * @return the window which owns the window of the panel, null when no window is known
     */
    Stage ownerStage() {
        Stage stage = stage();

        return (stage != null) ? stage : localStage_;
    }

    /**
     * the plug-in is run out of a WebViewer : the page and the window of the test of the plug-in
     * are given to it
     *
     * @param stage the window of the test
     * @param engine the page of the test
     */
    void useLocal(Stage stage, WebEngine engine) {
        localStage_ = stage;
        localEngine_ = engine;
    }

    /**
     * write a script in a page : the script is written on the thread of the page of javafx, and a
     * page which refuses the script is told in the console of the WebViewer only, so a refused
     * script can not ask for the panel of the plug-in again
     *
     * @param engine the engine of the page
     * @param script the javascript of the plug-in
     */
    void runScript(WebEngine engine, String script) {
        if ((engine == null) || (script == null) || script.isEmpty()) {
            return;
        }
        runLaterFx(() -> {
            try {
                engine.executeScript(script);
            } catch (RuntimeException ex) {
                String msg = I18N.get(this, "dbg.page.refusedScript", ex.getMessage());

                if (webViewer() != null) {
                    super.write(FUNCTION_NAME, msg, true);
                } else {
                    System.err.println(FUNCTION_NAME + ": " + msg);
                }
            }
        });
    }

    private static void runLaterFx(Runnable task) {
        try {
            Platform.runLater(task);
        } catch (IllegalStateException ignored) {
        }
    }

    private static void runOnFx(Runnable task) {
        if (Platform.isFxApplicationThread()) {
            task.run();
        } else {
            runLaterFx(task);
        }
    }

    /**
     * the state of the plug-in, which the panel reads when it is opened and when the page is
     * loaded again
     *
     * @return the state of the plug-in, written in json
     */
    String panelState() {
        return panelState(PluginI18n.resolveLocale(this));
    }

    String panelState(Locale locale) {
        Journal journal = bridge_.journal();
        String lang = PluginI18n.isJapanese(locale) ? PluginI18n.LANG_JA : PluginI18n.LANG_EN;

        return "{" + Json.field("k", "state")
                + "," + Json.field("devtools", devTools_.isOpen())
                + "," + Json.field("hook", isHook_)
                + "," + Json.field("firebug", isFirebug_)
                + "," + Json.field("console", journal.size(Journal.CONSOLE))
                + "," + Json.field("network", journal.size(Journal.NETWORK))
                + "," + Json.field("dropped", journal.dropped())
                + "," + Json.field("version", version())
                + "," + Json.field("page", pageLocation())
                + "," + Json.field("lang", lang)
                + "," + Json.field("theme", devTools_.effectiveTheme())
                + "}";
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        super.onLanguageChanged(locale);
        devTools_.updateTitle(locale);
        String lang = PluginI18n.isJapanese(locale) ? PluginI18n.LANG_JA : PluginI18n.LANG_EN;
        bridge_.send("dbgUi.lang", "{\"lang\":" + Json.string(lang) + "}");
    }

    @Override
    public void onThemeChanged(String theme) {
        super.onThemeChanged(theme);
        devTools_.applyTheme(theme);
        bridge_.send("dbgUi.theme", "{\"theme\":" + Json.string(devTools_.effectiveTheme()) + "}");
    }

    /**
     * the address of the page the plug-in reads
     *
     * @return the address of the page, empty when no page is read
     */
    private String pageLocation() {
        WebEngine page = pageEngine();

        try {
            return (page == null) ? "" : page.getLocation();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    /**
     * run the plug-in alone : the plug-in shows a page kept in its jar and its own panel, so the
     * debugger of the page is read and tested without a WebViewer
     *
     * @param arguments name of the page of the jar to read, sample.html else
     */
    public static void main(String[] arguments) {
        Harness.run(arguments);
    }
}
