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
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * CapAi Link Box III TCP server plug-in exposed to the page under {@code "capaiserver"}.
 *
 * <p>Supports a default server directly on {@code capaiserver} as well as named child servers
 * managed via {@code capaiserver.create(id)} / {@code capaiserver.create()}.
 *
 * @author mizoguch-ken
 */
public class CapAiServer extends PluginSupport implements LinkBoxServerListener {

    private static final String FUNCTION_NAME = "capaiserver";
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
    private final Gson gson_;
    private final JsApi jsApi_;
    private final InstanceJsApi instanceJsApi_;
    private volatile String lastError_;

    /**
     * a CapAi server which reports the traffic of its Link Box to the page
     */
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
        gson_ = new Gson();
    }

    /**
     * Returns the identifier of a named child server instance, or {@code null} on the default instance.
     *
     * @return child instance ID or {@code null}
     */
    public String id() {
        return instanceId_;
    }

    /**
     * Opens the bundled third-party license dialog.
     */
    public void licenses() {
        if (root_ != null) {
            root_.licenses();
            return;
        }
        new Licenses().show(this);
    }

    /**
     * Creates and registers a new named LinkBox server instance with an auto-generated ID.
     *
     * @return JS API handle for the new server, or {@code null} when the instance limit is reached
     */
    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.create();
        return (server != null) ? server.instanceJsApi_ : null;
    }

    /**
     * Returns an existing LinkBox server instance for {@code id}, or creates and registers a new one.
     *
     * @param id instance identifier (1..128 characters, trimmed, no control characters)
     * @return JS API handle for the server, or {@code null} on invalid ID or limit overflow
     */
    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.create(id);
        return (server != null) ? server.instanceJsApi_ : null;
    }

    /**
     * Looks up a registered LinkBox server instance by ID.
     *
     * @param id instance identifier
     * @return JS API handle, or {@code null} if not registered or invalid ID
     */
    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        CapAiServer server = registry_.get(id);
        return (server != null) ? server.instanceJsApi_ : null;
    }

    /**
     * Checks whether a named LinkBox server instance with {@code id} exists.
     *
     * @param id instance identifier
     * @return {@code true} if registered
     */
    public Boolean has(String id) {
        return (registry_ != null) && registry_.has(id);
    }

    /**
     * Returns registered LinkBox server instance IDs as a JSON string array.
     *
     * @return JSON array of instance IDs
     */
    public String list() {
        return gson_.toJson((registry_ != null) ? registry_.listIds() : List.of());
    }

    /**
     * Stops and removes the named LinkBox server instance identified by {@code id}.
     *
     * @param id instance identifier
     * @return {@code true} if the instance existed and was closed
     */
    public Boolean remove(String id) {
        return (registry_ != null) && registry_.remove(id);
    }

    /**
     * Returns the most recent logged error message, or {@code null} when none has occurred.
     *
     * @return last error message or {@code null}
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a JSON snapshot of the Link Box server state.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject info = new JsonObject();
        if (instanceId_ != null) {
            info.addProperty("id", instanceId_);
        }
        info.addProperty("running", linkBoxServer_.isServerRunning());
        info.addProperty("listenPort", linkBoxServer_.getListenPort());
        String local = getLocalAddress();
        info.add("localAddress", (local != null) ? gson_.fromJson(local, JsonArray.class) : null);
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

    /**
     * the function of the page which reads the notification of the start of the server
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyServerStart(String func) {
        setNotify(serverStart_, func);
    }

    /**
     * the function of the page which reads the notification of the stop of the server
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyServerStop(String func) {
        setNotify(serverStop_, func);
    }

    /**
     * the function of the page which reads the notification of a request of the server
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyServerRequest(String func) {
        setNotify(serverRequest_, func);
    }

    /**
     * the function of the page which reads the notification of a response of the server
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyServerResponse(String func) {
        setNotify(serverResponse_, func);
    }

    /**
     * the function of the page which reads the notification of an error of the server
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyServerError(String func) {
        setNotify(serverError_, func);
    }

    /**
     * the function of the page of one of the notifications : the server of the Link Box is
     * listened only while the page wants at least one notification, so the server of a page
     * which wants none stops reporting.
     *
     * @param notifier the notification of the server
     * @param func name of the function of the page, null when the page does not want it
     */
    private void setNotify(ScriptNotifier notifier, String func) {
        notifier.setFunction(scriptFunction(func));
        syncServerListener();
    }

    private void syncServerListener() {
        if ((serverStart_.function() == null) && (serverStop_.function() == null)
                && (serverRequest_.function() == null) && (serverResponse_.function() == null)
                && (serverError_.function() == null)) {
            linkBoxServer_.removeLinkBoxServerListener(this);
        } else {
            linkBoxServer_.addLinkBoxServerListener(this);
        }
    }

    /**
     *
     * @return
     */
    public Boolean isLinkBoxServerRunning() {
        return linkBoxServer_.isServerRunning();
    }

    /**
     *
     * @return configured TCP listen port
     */
    public Integer getListenPort() {
        return linkBoxServer_.getListenPort();
    }

    /**
     * configure TCP listen port when server is stopped
     *
     * @param port TCP port (50001..65535)
     * @return true if updated, false if invalid port, null if server is already running
     */
    public Boolean setListenPort(int port) {
        if (!linkBoxServer_.isServerRunning()) {
            return linkBoxServer_.setListenPort(port);
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean openLinkBoxServer() {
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

    /**
     *
     * @return
     */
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
                        StringBuilder text = new StringBuilder();

                        for (byte value : address.getAddress()) {
                            text.append(String.format("%02X", value));
                        }
                        localAddress.add(text.toString());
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

        serverRequest_.send(ScriptValue.literal(command) + "," + ScriptValue.literal(request)
                + "," + ScriptValue.literal(gson_.toJson(jsonElement)));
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
    }

    /**
     * Stops and removes all named child LinkBox server instances as well as the default server instance.
     */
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

        public String status() {
            return CapAiServer.this.status();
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

        public Boolean isLinkBoxServerRunning() {
            return CapAiServer.this.isLinkBoxServerRunning();
        }

        public Integer getListenPort() {
            return CapAiServer.this.getListenPort();
        }

        public Boolean setListenPort(int port) {
            return CapAiServer.this.setListenPort(port);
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

        public String status() {
            return CapAiServer.this.status();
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

        public Boolean isLinkBoxServerRunning() {
            return CapAiServer.this.isLinkBoxServerRunning();
        }

        public Integer getListenPort() {
            return CapAiServer.this.getListenPort();
        }

        public Boolean setListenPort(int port) {
            return CapAiServer.this.setListenPort(port);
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
