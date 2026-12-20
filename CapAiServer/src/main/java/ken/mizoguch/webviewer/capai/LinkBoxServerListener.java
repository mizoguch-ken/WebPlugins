package ken.mizoguch.webviewer.capai;

import java.util.EventListener;

/**
 *
 * @author mizoguch-ken
 */
public interface LinkBoxServerListener extends EventListener {

    /**
     *
     */
    public void startLinkBoxServer();

    /**
     *
     */
    public void stopLinkBoxServer();

    /**
     *
     * @param command
     * @param request
     * @param errorCode
     * @param unitNumber
     * @param status
     * @param view
     */
    public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
            Integer status, String view);

    /**
     *
     * @param command
     * @param response
     */
    public void responseLinkBoxServer(String command, String response);

    /**
     *
     * @param errorCode
     * @param message
     */
    public void errorLinkBoxServer(int errorCode, String message);

    /**
     * Returns {@code true} if this listener prefers receiving parsed {@link LinkBoxServerMessage}
     * events via {@link #messageLinkBoxServer(LinkBoxServerMessage)} instead of the legacy
     * 6-argument {@link #requestLinkBoxServer} callback.
     *
     * @return {@code true} for rich message dispatch, {@code false} for legacy dispatch
     */
    default boolean prefersRichMessage() {
        return false;
    }

    /**
     * Called for every recognized incoming frame ({@code AKATT}, {@code t}, or {@code SCANAK}).
     *
     * @param message parsed server message
     */
    default void messageLinkBoxServer(LinkBoxServerMessage message) {
    }

    /**
     * Called when a complete barcode message ({@code t} or completed {@code SCANAK}) is received.
     *
     * @param message parsed barcode message
     */
    default void barcodeLinkBoxServer(LinkBoxServerMessage message) {
    }

    /**
     * Called when a Link Box III peer connects to the listen port.
     *
     * @param remoteAddress remote IP address string
     */
    default void clientConnectedLinkBoxServer(String remoteAddress) {
    }

    /**
     * Called when a Link Box III peer disconnects from the listen port.
     *
     * @param remoteAddress remote IP address string
     */
    default void clientDisconnectedLinkBoxServer(String remoteAddress) {
    }
}
