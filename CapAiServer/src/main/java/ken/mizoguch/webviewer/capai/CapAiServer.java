package ken.mizoguch.webviewer.capai;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.List;
import javafx.concurrent.Worker.State;
import ken.mizoguch.webviewer.capai.common.LinkBoxProtocol;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * CapAi Link Box III TCP server plug-in exposed to the page under {@code "capaiserver"}.
 *
 * <p>Handles all Link Box III port-50021 push frames ({@code AKATT}, {@code t}, and {@code SCANAK}
 * single/multi-packet reassembly), supports a default server directly on {@code capaiserver} as
 * well as named child servers managed via {@code capaiserver.create(id)} / {@code capaiserver.create()}.
 *
 * @author mizoguch-ken
 */
public class CapAiServer extends PluginSupport implements LinkBoxServerListener {

    private static final String FUNCTION_NAME = "capaiserver";
    public static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.capaiserver.allowRemoteOrigin";
    private static final int SCRIPT_MAX_LENGTH = 65536;
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(CapAiServer.class);

    private final LinkBoxServer linkBoxServer_;
    private final String instanceId_;
    private final CapAiServer root_;
    private final InstanceRegistry<CapAiServer> registry_;

    private final ScriptNotifier serverStart_;
    private final ScriptNotifier serverStop_;
    private final ScriptNotifier serverRequest_;
    private final ScriptNotifier serverResponse_;
    private final ScriptNotifier serverError_;
    private final ScriptNotifier serverBarcode_;
    private final ScriptNotifier serverAkatt_;
    private final ScriptNotifier clientConnect_;
    private final ScriptNotifier clientDisconnect_;
    private final Gson gson_;
    private final JsApi jsApi_;
    private final InstanceJsApi instanceJsApi_;
    private volatile String lastError_;

    public CapAiServer() {
        this(null, null);
    }

    @SuppressWarnings("this-escape")
    private CapAiServer(CapAiServer root, String instanceId) {
        root_ = root;
        instanceId_ = instanceId;
        registry_ = (root == null)
                ? new InstanceRegistry<>(this, "server-", id -> new CapAiServer(this, id), this::logError)
                : null;
        jsApi_ = (root == null) ? new JsApi() : null;
        instanceJsApi_ = (root == null) ? null : new InstanceJsApi();
        linkBoxServer_ = new LinkBoxServer();
        serverStart_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.start.dropped"));
        serverStop_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.stop.dropped"));
        serverRequest_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.request.dropped"));
        serverResponse_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.response.dropped"));
        serverError_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.error.dropped"));
        serverBarcode_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.barcode.dropped"));
        serverAkatt_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.akatt.dropped"));
        clientConnect_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.connect.dropped"));
        clientDisconnect_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.disconnect.dropped"));
        gson_ = new Gson();
        linkBoxServer_.addLinkBoxServerListener(this);
    }

    public String id() {
        return instanceId_;
    }

    public void licenses() {
        if (root_ != null) {
            root_.licenses();
            return;
        }
        new Licenses().show(this);
    }

    // -------------------------------------------------------------------------
    // Multi-Instance Registry
    // -------------------------------------------------------------------------

    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.create();
        return (server != null) ? server.instanceJsApi_ : null;
    }

    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.create(id);
        return (server != null) ? server.instanceJsApi_ : null;
    }

    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.get(id);
        return (server != null) ? server.instanceJsApi_ : null;
    }

    public Boolean has(String id) {
        return (registry_ != null) && registry_.has(id);
    }

    public String list() {
        return gson_.toJson((registry_ != null) ? registry_.listIds() : List.of());
    }

    public Boolean remove(String id) {
        return (registry_ != null) && registry_.remove(id);
    }

    // -------------------------------------------------------------------------
    // Diagnostics & State
    // -------------------------------------------------------------------------

    public String lastError() {
        return lastError_;
    }

    public String lastRequest() {
        LinkBoxServerMessage msg = linkBoxServer_.getLastMessage();
        return (msg == null) ? null : msg.toJson(gson_);
    }

    public String getConnectedPeers() {
        return gson_.toJson(linkBoxServer_.getConnectedPeers());
    }

    public String getStats() {
        return gson_.toJson(linkBoxServer_.getStats());
    }

    public void resetStats() {
        linkBoxServer_.resetStats();
    }

    public void clearPendingScans() {
        linkBoxServer_.clearPendingScans();
    }

    public String status() {
        JsonObject info = new JsonObject();
        if (instanceId_ != null) {
            info.addProperty("id", instanceId_);
        }
        info.addProperty("running", linkBoxServer_.isServerRunning());
        info.addProperty("listenPort", linkBoxServer_.getListenPort());
        info.addProperty("bindAddress", linkBoxServer_.getBindAddress());
        info.addProperty("maxNakRetries", linkBoxServer_.getMaxNakRetries());
        String local = getLocalAddress();
        info.add("localAddress", (local != null) ? gson_.fromJson(local, JsonArray.class) : null);
        JsonArray peers = new JsonArray();
        for (String peer : linkBoxServer_.getConnectedPeers()) {
            peers.add(peer);
        }
        info.add("connectedPeers", peers);
        info.add("stats", linkBoxServer_.getStats());
        info.addProperty("lastError", lastError_);
        if (registry_ != null) {
            JsonArray instances = new JsonArray();
            for (String id : registry_.listIds()) {
                instances.add(id);
            }
            info.add("instances", instances);
        }
        return gson_.toJson(info);
    }

    // -------------------------------------------------------------------------
    // Notification Setters
    // -------------------------------------------------------------------------

    public void setNotifyServerStart(String func) {
        setNotify(serverStart_, func);
    }

    public void setNotifyServerStop(String func) {
        setNotify(serverStop_, func);
    }

    public void setNotifyServerRequest(String func) {
        setNotify(serverRequest_, func);
    }

    public void setNotifyServerResponse(String func) {
        setNotify(serverResponse_, func);
    }

    public void setNotifyServerError(String func) {
        setNotify(serverError_, func);
    }

    public void setNotifyBarcode(String func) {
        setNotify(serverBarcode_, func);
    }

    public void setNotifyAkatt(String func) {
        setNotify(serverAkatt_, func);
    }

    public void setNotifyClientConnect(String func) {
        setNotify(clientConnect_, func);
    }

    public void setNotifyClientDisconnect(String func) {
        setNotify(clientDisconnect_, func);
    }

    private void setNotify(ScriptNotifier notifier, String func) {
        notifier.setFunction(scriptFunction(func));
        syncServerListener();
    }

    private void syncServerListener() {
        // Keep registered so lastError() and status().lastError are always captured even with no JS callbacks.
        linkBoxServer_.addLinkBoxServerListener(this);
    }

    // -------------------------------------------------------------------------
    // Server Configuration & Lifecycle
    // -------------------------------------------------------------------------

    public Boolean isLinkBoxServerRunning() {
        return linkBoxServer_.isServerRunning();
    }

    public Integer getListenPort() {
        return linkBoxServer_.getListenPort();
    }

    public Boolean setListenPort(int port) {
        if (!linkBoxServer_.isServerRunning()) {
            return linkBoxServer_.setListenPort(port);
        }
        return null;
    }

    public String getBindAddress() {
        return linkBoxServer_.getBindAddress();
    }

    public Boolean setBindAddress(String address) {
        if (!linkBoxServer_.isServerRunning()) {
            syncServerListener();
            return linkBoxServer_.setBindAddress(address);
        }
        return null;
    }

    public Integer getMaxNakRetries() {
        return linkBoxServer_.getMaxNakRetries();
    }

    public Boolean setMaxNakRetries(int retries) {
        if (retries < 0) {
            return false;
        }
        linkBoxServer_.setMaxNakRetries(retries);
        return true;
    }

    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        logError(I18N.get(this, "capaiserver.origin.remoteBlocked"));
        return false;
    }

    public Boolean openLinkBoxServer() {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxServer_.isServerRunning()) {
            syncServerListener();
            if (linkBoxServer_.getState() == State.READY) {
                linkBoxServer_.start();
            } else {
                linkBoxServer_.restart();
            }
            return true;
        }
        return null;
    }

    public Boolean closeLinkBoxServer() {
        if (linkBoxServer_.isServerRunning()) {
            linkBoxServer_.stop();
            return true;
        }
        return null;
    }

    public String getLocalAddress() {
        JsonArray localAddress = new JsonArray();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    NetworkInterface anInterface = interfaces.nextElement();
                    for (Enumeration<InetAddress> addresses = anInterface.getInetAddresses();
                            addresses.hasMoreElements();) {
                        InetAddress address = addresses.nextElement();
                        localAddress.add(LinkBoxProtocol.toHex(address.getAddress()));
                    }
                }
            }
            return gson_.toJson(localAddress);
        } catch (SocketException ex) {
            logException(ex);
        }
        return null;
    }

    private void logError(String message) {
        lastError_ = message;
        write(functionName(), message, true);
    }

    private void logException(Throwable ex) {
        String msg = ex.getMessage();
        lastError_ = ((msg != null) && !msg.isBlank()) ? msg : ex.getClass().getSimpleName();
        writeStackTrace(functionName(), ex);
    }

    // -------------------------------------------------------------------------
    // LinkBoxServerListener Implementation
    // -------------------------------------------------------------------------

    @Override
    public boolean prefersRichMessage() {
        return true;
    }

    @Override
    public void startLinkBoxServer() {
        serverStart_.send();
    }

    @Override
    public void stopLinkBoxServer() {
        serverStop_.send();
    }

    @Override
    public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
            Integer status, String view) {
        JsonObject jsonElement = new JsonObject();
        jsonElement.addProperty("errorCode", errorCode);
        jsonElement.addProperty("unitNumber", unitNumber);
        jsonElement.addProperty("status", status);
        jsonElement.addProperty("view", view);

        serverRequest_.send(ScriptValue.literal(command) + ","
                + ScriptValue.literal(request, SCRIPT_MAX_LENGTH) + ","
                + ScriptValue.literal(gson_.toJson(jsonElement), SCRIPT_MAX_LENGTH));
    }

    @Override
    public void messageLinkBoxServer(LinkBoxServerMessage message) {
        String json = message.toJson(gson_);
        serverRequest_.send(ScriptValue.literal(message.getCommand()) + ","
                + ScriptValue.literal(message.getRawRequest(), SCRIPT_MAX_LENGTH) + ","
                + ScriptValue.literal(json, SCRIPT_MAX_LENGTH));
        if ("AKATT".equals(message.getCommand()) && message.isValid()) {
            String unitArg = (message.getUnitNumber() != null) ? message.getUnitNumber().toString() : "null";
            String statusArg = (message.getStatus() != null) ? message.getStatus().toString() : "null";
            String viewArg = (message.getView() != null) ? ScriptValue.literal(message.getView()) : "null";
            serverAkatt_.send(unitArg + "," + statusArg + "," + viewArg + ","
                    + ScriptValue.literal(json, SCRIPT_MAX_LENGTH));
        }
    }

    @Override
    public void barcodeLinkBoxServer(LinkBoxServerMessage message) {
        String barcode = (message.getAssembledBarcode() != null)
                ? message.getAssembledBarcode()
                : message.getBarcode();
        String unitArg = (message.getUnitNumber() != null) ? message.getUnitNumber().toString() : "null";
        serverBarcode_.send(ScriptValue.literal(message.getCommand()) + ","
                + unitArg + ","
                + ScriptValue.literal(barcode, SCRIPT_MAX_LENGTH) + ","
                + ScriptValue.literal(message.toJson(gson_), SCRIPT_MAX_LENGTH));
    }

    @Override
    public void responseLinkBoxServer(String command, String response) {
        serverResponse_.send(ScriptValue.literal(command) + "," + ScriptValue.literal(response));
    }

    @Override
    public void errorLinkBoxServer(int errorCode, String message) {
        lastError_ = message;
        serverError_.send(errorCode + "," + ScriptValue.literal(message));
    }

    @Override
    public void clientConnectedLinkBoxServer(String remoteAddress) {
        clientConnect_.send(ScriptValue.literal(remoteAddress));
    }

    @Override
    public void clientDisconnectedLinkBoxServer(String remoteAddress) {
        clientDisconnect_.send(ScriptValue.literal(remoteAddress));
    }

    // -------------------------------------------------------------------------
    // WebViewerPlugin Lifecycle
    // -------------------------------------------------------------------------

    @Override
    public Object jsApi() {
        return (jsApi_ != null) ? jsApi_ : instanceJsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        serverStart_.setEngine(webEngine());
        serverStop_.setEngine(webEngine());
        serverRequest_.setEngine(webEngine());
        serverResponse_.setEngine(webEngine());
        serverError_.setEngine(webEngine());
        serverBarcode_.setEngine(webEngine());
        serverAkatt_.setEngine(webEngine());
        clientConnect_.setEngine(webEngine());
        clientDisconnect_.setEngine(webEngine());
        if (registry_ != null) {
            registry_.initialize(webViewer);
        }
    }

    @Override
    public String functionName() {
        return (instanceId_ == null) ? FUNCTION_NAME : (FUNCTION_NAME + "[" + instanceId_ + "]");
    }

    @Override
    public void state(State state) {
        serverStart_.setState(state);
        serverStop_.setState(state);
        serverRequest_.setState(state);
        serverResponse_.setState(state);
        serverError_.setState(state);
        serverBarcode_.setState(state);
        serverAkatt_.setState(state);
        clientConnect_.setState(state);
        clientDisconnect_.setState(state);
        if (registry_ != null) {
            registry_.state(state);
        }
    }

    private void closeSelf() {
        linkBoxServer_.stop();
        linkBoxServer_.removeLinkBoxServerListener(this);
        serverStart_.clear();
        serverStop_.clear();
        serverRequest_.clear();
        serverResponse_.clear();
        serverError_.clear();
        serverBarcode_.clear();
        serverAkatt_.clear();
        clientConnect_.clear();
        clientDisconnect_.clear();
    }

    public void closeAll() {
        if (registry_ != null) {
            registry_.closeAll();
        }
        closeSelf();
    }

    @Override
    public void close() {
        try {
            closeAll();
        } finally {
            super.close();
        }
    }

    /**
     * Restricted JavaScript bridge exposing only script-facing APIs.
     */
    public final class JsApi {

        public void licenses() {
            CapAiServer.this.licenses();
        }

        public InstanceJsApi create() {
            return CapAiServer.this.create();
        }

        public InstanceJsApi create(String id) {
            return CapAiServer.this.create(id);
        }

        public InstanceJsApi get(String id) {
            return CapAiServer.this.get(id);
        }

        public Boolean has(String id) {
            return CapAiServer.this.has(id);
        }

        public String list() {
            return CapAiServer.this.list();
        }

        public Boolean remove(String id) {
            return CapAiServer.this.remove(id);
        }

        public void closeAll() {
            CapAiServer.this.closeAll();
        }

        public String lastError() {
            return CapAiServer.this.lastError();
        }

        public String lastRequest() {
            return CapAiServer.this.lastRequest();
        }

        public String status() {
            return CapAiServer.this.status();
        }

        public String getConnectedPeers() {
            return CapAiServer.this.getConnectedPeers();
        }

        public String getStats() {
            return CapAiServer.this.getStats();
        }

        public void resetStats() {
            CapAiServer.this.resetStats();
        }

        public void clearPendingScans() {
            CapAiServer.this.clearPendingScans();
        }

        public void setNotifyServerStart(String func) {
            CapAiServer.this.setNotifyServerStart(func);
        }

        public void setNotifyServerStop(String func) {
            CapAiServer.this.setNotifyServerStop(func);
        }

        public void setNotifyServerRequest(String func) {
            CapAiServer.this.setNotifyServerRequest(func);
        }

        public void setNotifyServerResponse(String func) {
            CapAiServer.this.setNotifyServerResponse(func);
        }

        public void setNotifyServerError(String func) {
            CapAiServer.this.setNotifyServerError(func);
        }

        public void setNotifyBarcode(String func) {
            CapAiServer.this.setNotifyBarcode(func);
        }

        public void setNotifyAkatt(String func) {
            CapAiServer.this.setNotifyAkatt(func);
        }

        public void setNotifyClientConnect(String func) {
            CapAiServer.this.setNotifyClientConnect(func);
        }

        public void setNotifyClientDisconnect(String func) {
            CapAiServer.this.setNotifyClientDisconnect(func);
        }

        public Boolean isLinkBoxServerRunning() {
            return CapAiServer.this.isLinkBoxServerRunning();
        }

        public Integer getListenPort() {
            return CapAiServer.this.getListenPort();
        }

        public Boolean setListenPort(int port) {
            return CapAiServer.this.setListenPort(port);
        }

        public String getBindAddress() {
            return CapAiServer.this.getBindAddress();
        }

        public Boolean setBindAddress(String address) {
            return CapAiServer.this.setBindAddress(address);
        }

        public Integer getMaxNakRetries() {
            return CapAiServer.this.getMaxNakRetries();
        }

        public Boolean setMaxNakRetries(int retries) {
            return CapAiServer.this.setMaxNakRetries(retries);
        }

        public Boolean openLinkBoxServer() {
            return CapAiServer.this.openLinkBoxServer();
        }

        public Boolean closeLinkBoxServer() {
            return CapAiServer.this.closeLinkBoxServer();
        }

        public String getLocalAddress() {
            return CapAiServer.this.getLocalAddress();
        }

        public void close() {
            CapAiServer.this.closeSelf();
        }
    }

    /**
     * Restricted JavaScript bridge for a named child LinkBox server instance.
     */
    public final class InstanceJsApi {

        private InstanceJsApi() {
        }

        public String id() {
            return CapAiServer.this.id();
        }

        public void licenses() {
            CapAiServer.this.licenses();
        }

        public String lastError() {
            return CapAiServer.this.lastError();
        }

        public String lastRequest() {
            return CapAiServer.this.lastRequest();
        }

        public String status() {
            return CapAiServer.this.status();
        }

        public String getConnectedPeers() {
            return CapAiServer.this.getConnectedPeers();
        }

        public String getStats() {
            return CapAiServer.this.getStats();
        }

        public void resetStats() {
            CapAiServer.this.resetStats();
        }

        public void clearPendingScans() {
            CapAiServer.this.clearPendingScans();
        }

        public void setNotifyServerStart(String func) {
            CapAiServer.this.setNotifyServerStart(func);
        }

        public void setNotifyServerStop(String func) {
            CapAiServer.this.setNotifyServerStop(func);
        }

        public void setNotifyServerRequest(String func) {
            CapAiServer.this.setNotifyServerRequest(func);
        }

        public void setNotifyServerResponse(String func) {
            CapAiServer.this.setNotifyServerResponse(func);
        }

        public void setNotifyServerError(String func) {
            CapAiServer.this.setNotifyServerError(func);
        }

        public void setNotifyBarcode(String func) {
            CapAiServer.this.setNotifyBarcode(func);
        }

        public void setNotifyAkatt(String func) {
            CapAiServer.this.setNotifyAkatt(func);
        }

        public void setNotifyClientConnect(String func) {
            CapAiServer.this.setNotifyClientConnect(func);
        }

        public void setNotifyClientDisconnect(String func) {
            CapAiServer.this.setNotifyClientDisconnect(func);
        }

        public Boolean isLinkBoxServerRunning() {
            return CapAiServer.this.isLinkBoxServerRunning();
        }

        public Integer getListenPort() {
            return CapAiServer.this.getListenPort();
        }

        public Boolean setListenPort(int port) {
            return CapAiServer.this.setListenPort(port);
        }

        public String getBindAddress() {
            return CapAiServer.this.getBindAddress();
        }

        public Boolean setBindAddress(String address) {
            return CapAiServer.this.setBindAddress(address);
        }

        public Integer getMaxNakRetries() {
            return CapAiServer.this.getMaxNakRetries();
        }

        public Boolean setMaxNakRetries(int retries) {
            return CapAiServer.this.setMaxNakRetries(retries);
        }

        public Boolean openLinkBoxServer() {
            return CapAiServer.this.openLinkBoxServer();
        }

        public Boolean closeLinkBoxServer() {
            return CapAiServer.this.closeLinkBoxServer();
        }

        public String getLocalAddress() {
            return CapAiServer.this.getLocalAddress();
        }

        public void close() {
            CapAiServer.this.closeSelf();
        }
    }
}
