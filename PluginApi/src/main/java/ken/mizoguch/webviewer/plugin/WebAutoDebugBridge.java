package ken.mizoguch.webviewer.plugin;

import java.util.function.Consumer;

/**
 * Capability interface implemented by a browser automation plug-in (such as {@code WebAuto}) to
 * allow an in-process debugger plug-in (such as {@code Dbg}) to inspect, record, validate, and
 * run workflows against isolated {@code webview} and {@code cdp} automation sessions.
 *
 * <p>All methods are non-blocking and safe to invoke from the JavaFX Application Thread without
 * stalling page automation tasks.
 */
public interface WebAutoDebugBridge {

    /**
     * Receives live debugger agent messages, navigation notifications, and session closure events
     * from an attached automation session.
     */
    interface DebugEventListener {

        /**
         * Receives an agent payload uploaded from the inspected session page.
         *
         * @param kind message kind ({@code "log"}, {@code "net"}, {@code "result"}, {@code "inspect"},
         *     {@code "notice"}, {@code "record"})
         * @param json serialized JSON message payload
         */
        void onAgentMessage(String kind, String json);

        /**
         * Notifies the debugger that the inspected session navigated or reloaded.
         *
         * @param url current page URL
         * @param title current page title
         */
        void onPageNavigated(String url, String title);

        /**
         * Notifies the debugger that the attached automation session closed.
         *
         * @param sessionId closed session identifier
         */
        void onSessionClosed(String sessionId);
    }

    String listSessionsJson();

    String detectBrowsersJson();

    String createSessionAsync(String configJson);

    boolean closeSession(String sessionId);

    boolean showSession(String sessionId);

    boolean hideSession(String sessionId);

    String navigateSessionAsync(String sessionId, String url);

    String reloadSessionAsync(String sessionId);

    String backSessionAsync(String sessionId);

    String forwardSessionAsync(String sessionId);

    AutoCloseable attachDebugger(String sessionId, String agentSource, DebugEventListener listener);

    boolean dispatchAgentCommand(String sessionId, String id, String name, String argsJson);

    boolean setSessionRecording(String sessionId, boolean active);

    String validateWorkflowJson(String workflowJson);

    String runWorkflowAsync(String sessionId, String workflowJson, String optionsJson);

    String runStepAsync(String sessionId, String stepJson, String varsJson);

    String snapshotSessionAsync(String sessionId, String optionsJson);

    String testTargetAsync(String sessionId, String target, boolean highlight);

    boolean cancelTask(String taskId);

    int cancelSessionTasks(String sessionId);

    boolean confirmTask(String confirmId, boolean approved);

    String taskStatusJson(String taskId);

    String taskResultJson(String taskId);

    AutoCloseable addWorkflowEventListener(Consumer<String> eventJsonListener);
}
