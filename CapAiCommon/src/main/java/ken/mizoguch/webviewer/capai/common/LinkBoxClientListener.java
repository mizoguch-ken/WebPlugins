package ken.mizoguch.webviewer.capai.common;

import java.util.EventListener;

/**
 *
 * @author mizoguch-ken
 */
public interface LinkBoxClientListener extends EventListener {

    /**
     *
     */
    public void startLinkBoxClient();

    /**
     *
     */
    public void stopLinkBoxClient();

    /**
     *
     * @param command
     * @param request
     */
    public void requestLinkBoxClient(String command, String request);

    /**
     *
     * @param command
     * @param response
     * @param errorCode
     * @param ipAddress
     * @param unitNumber
     * @param portNumber
     * @param ipAddress1
     * @param status
     */
    public void responseLinkBoxClient(String command, String response, Integer errorCode, String ipAddress,
            Integer unitNumber, Integer portNumber, Integer ipAddress1, String status);

    /**
     *
     * @param errorCode
     * @param message
     */
    public void errorLinkBoxClient(int errorCode, String message);

    /**
     * Returns {@code true} if this listener prefers receiving the parsed {@link LinkBoxResponse}
     * via {@link #responseLinkBoxClient(LinkBoxResponse)} instead of the legacy 8-argument callback.
     *
     * @return {@code true} for rich response dispatch, {@code false} for legacy dispatch
     */
    default boolean prefersRichResponse() {
        return false;
    }

    /**
     * Called when a response frame has been parsed (only when {@link #prefersRichResponse()} is {@code true}).
     *
     * @param response parsed Link Box response
     */
    default void responseLinkBoxClient(LinkBoxResponse response) {
    }
}
