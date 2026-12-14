package ken.mizoguch.webviewer.plugin;

/**
 * Capability interface implemented by a debugger plug-in (such as {@code Dbg}) so automation
 * plug-ins can open or focus DevTools attached to an active automation session.
 */
public interface WebViewerDebugHost {

    /**
     * Opens or focuses the debugger panel attached to {@code sessionId} and optionally selects
     * {@code initialTab} (for example {@code "webauto"}, {@code "elements"}, or {@code "console"}).
     *
     * @param sessionId target automation session identifier
     * @param initialTab optional panel tab identifier
     * @return {@code true} if the debugger accepted the request
     */
    boolean openForAutomationSession(String sessionId, String initialTab);
}
