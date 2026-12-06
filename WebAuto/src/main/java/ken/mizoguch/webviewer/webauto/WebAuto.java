package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonObject;
import java.util.Locale;
import javafx.concurrent.Worker.State;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.LicenseDialog;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;

/**
 * WebViewer plug-in entry facade exposed to trusted page JavaScript under {@code window.webauto}.
 *
 * <p>Provides unified browser automation over both isolated JavaFX {@code WebView} windows and
 * Chrome/Edge CDP instances across cohesive sub-APIs:
 * <ul>
 *   <li>{@link #sessions()}: browser detection and isolated session lifecycle ({@code webview} / {@code cdp}).</li>
 *   <li>{@link #page()}: navigation, snapshots, screenshots, clicks, typing, selection, waits, and extraction.</li>
 *   <li>{@link #workflow()}: deterministic structured business workflows with templates, retries, and branches.</li>
 *   <li>{@link #agent()}: turnkey Observe -&gt; Think -&gt; Act autonomous browser automation via OpenAI / Anthropic APIs.</li>
 *   <li>{@link #tools()}: canonical {@code browser_*} tool schemas and executor for {@code window.llm} integration.</li>
 *   <li>{@link #policy()}: scheme/host allowlists, loopback CDP enforcement, password redaction, and step caps.</li>
 *   <li>{@link #tasks()}: async task monitoring, cancellation, and interactive confirmation approval.</li>
 * </ul>
 */
public final class WebAuto extends PluginSupport {

    public static final String VERSION = "1.0.0";
    private static final String FUNCTION_NAME = "webauto";

    private final WebAutoPolicy policy_ = new WebAutoPolicy();
    private final EventDispatcher dispatcher_;
    private final TaskManager tasks_;
    private final LlmAgentClient llmClient_ = new LlmAgentClient(policy_);
    private final BrowserSessionManager sessions_;
    private final LlmAgentRunner agentRunner_;
    private final WorkflowEngine workflowEngine_;

    private final SessionApi sessionApi_;
    private final PageApi pageApi_;
    private final WorkflowApi workflowApi_;
    private final AgentApi agentApi_;
    private final ToolsApi toolsApi_;
    private final PolicyApi policyApi_;
    private final TaskApi taskApi_;

    private final JsApi jsApi_ = new JsApi();
    private volatile String lastError_;

    /**
     * Public no-argument constructor required by the WebViewer plug-in loader.
     */
    public WebAuto() {
        this(null, null);
    }

    /**
     * Package-private constructor allowing unit tests to observe emitted event JSON and inject
     * fake {@link BrowserBackend} implementations headlessly.
     */
    WebAuto(EventDispatcher.EventSink sink, BrowserSessionManager.BackendFactory backendFactory) {
        dispatcher_ = new EventDispatcher(this, sink);
        tasks_ = new TaskManager(dispatcher_);
        sessions_ = new BrowserSessionManager(
                this,
                policy_,
                this::webPath,
                backendFactory,
                tasks_::cancelSession);
        agentRunner_ = new LlmAgentRunner(sessions_, policy_, tasks_, dispatcher_, llmClient_);
        workflowEngine_ = new WorkflowEngine(sessions_, policy_, tasks_, dispatcher_, agentRunner_);

        sessionApi_ = new SessionApi(this, sessions_, policy_, tasks_);
        pageApi_ = new PageApi(this, sessions_, policy_, tasks_);
        workflowApi_ = new WorkflowApi(this, sessions_, workflowEngine_, tasks_);
        agentApi_ = new AgentApi(this, sessions_, llmClient_, agentRunner_, policy_, tasks_);
        toolsApi_ = new ToolsApi(this, sessions_, agentRunner_, tasks_);
        policyApi_ = new PolicyApi(this, policy_);
        taskApi_ = new TaskApi(tasks_);
    }

    /**
     * Restricted JavaScript bridge bound to {@code window.webauto}.
     */
    public final class JsApi {

        private JsApi() {
        }

        public void licenses() {
            WebAuto.this.licenses();
        }

        public String version() {
            return WebAuto.this.version();
        }

        public String lastError() {
            return WebAuto.this.lastError();
        }

        public void onEvent(String func) {
            WebAuto.this.onEvent(func);
        }

        public String status() {
            return WebAuto.this.status();
        }

        public SessionApi sessions() {
            return WebAuto.this.sessions();
        }

        public PageApi page() {
            return WebAuto.this.page();
        }

        public WorkflowApi workflow() {
            return WebAuto.this.workflow();
        }

        public AgentApi agent() {
            return WebAuto.this.agent();
        }

        public ToolsApi tools() {
            return WebAuto.this.tools();
        }

        public PolicyApi policy() {
            return WebAuto.this.policy();
        }

        public TaskApi tasks() {
            return WebAuto.this.tasks();
        }
    }

    public void licenses() {
        new Licenses().show(this);
    }

    public String version() {
        return VERSION;
    }

    public String lastError() {
        return lastError_;
    }

    public void onEvent(String func) {
        dispatcher_.setEventFunction(scriptFunction(func));
    }

    public String status() {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.addProperty("idle", tasks_.isIdle());
        root.addProperty("activeTaskCount", tasks_.activeCount());
        root.add("sessions", sessions_.listSessionsJson());
        root.add("policy", policy_.toJsonObject());
        root.add("activeTasks", tasks_.activeTasksJsonArray());
        return JsonUtil.GSON.toJson(root);
    }

    public SessionApi sessions() {
        return sessionApi_;
    }

    public PageApi page() {
        return pageApi_;
    }

    public WorkflowApi workflow() {
        return workflowApi_;
    }

    public AgentApi agent() {
        return agentApi_;
    }

    public ToolsApi tools() {
        return toolsApi_;
    }

    public PolicyApi policy() {
        return policyApi_;
    }

    public TaskApi tasks() {
        return taskApi_;
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.ISOLATED;
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        dispatcher_.attachEngine(webEngine());
        sessions_.applyTheme(theme());
        sessions_.updateLocale(locale());
    }

    @Override
    public void state(State state) {
        dispatcher_.onPageState(state);
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        sessions_.updateLocale(locale);
    }

    @Override
    public void onThemeChanged(String theme) {
        sessions_.applyTheme(theme);
    }

    @Override
    public void close() {
        try {
            LicenseDialog.closeOpenDialogs(this);
            tasks_.close();
            sessions_.closeAll();
            llmClient_.close();
            dispatcher_.clear();
            lastError_ = null;
        } finally {
            super.close();
        }
    }

    void logError(String message) {
        String text = ((message == null) || message.isEmpty())
                ? WebAutoI18n.get(this, "webauto.error.unknown")
                : message;
        lastError_ = text;
        write(FUNCTION_NAME, text, true);
    }

    void logException(Throwable ex) {
        String msg = (ex == null) ? null : ex.getMessage();
        lastError_ = ((msg == null) || msg.isEmpty())
                ? ((ex == null) ? WebAutoI18n.get(this, "webauto.error.unknown")
                        : ex.getClass().getSimpleName())
                : msg;
        writeStackTrace(FUNCTION_NAME, ex);
    }

    BrowserSessionManager sessionManagerForTest() {
        return sessions_;
    }

    TaskManager taskManagerForTest() {
        return tasks_;
    }

    WebAutoPolicy policyForTest() {
        return policy_;
    }
}
