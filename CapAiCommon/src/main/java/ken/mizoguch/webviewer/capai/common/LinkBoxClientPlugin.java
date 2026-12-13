package ken.mizoguch.webviewer.capai.common;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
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
 * Base class of a CapAi client plug-in : it holds a default LinkBox client as well as a registry of
 * named child client instances ({@link #create(String)}, {@link #get(String)}, {@link #list()},
 * {@link #remove(String)}, {@link #closeAll()}) and reports each client's traffic to the javascript
 * of the page.
 *
 * The notifications are kept in a queue and executed in the page when the task of the page has
 * succeeded, so a page which does not read them can not fill the memory of the WebViewer.
 *
 * @author mizoguch-ken
 */
public abstract class LinkBoxClientPlugin extends PluginSupport implements LinkBoxClientListener {

    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(LinkBoxClientPlugin.class);

    private final LinkBoxClient linkBoxClient_;
    private final String instanceId_;
    private final LinkBoxClientPlugin root_;
    private final InstanceRegistry<LinkBoxClientPlugin> registry_;

    private final ScriptNotifier clientStart_;
    private final ScriptNotifier clientStop_;
    private final ScriptNotifier clientRequest_;
    private final ScriptNotifier clientResponse_;
    private final ScriptNotifier clientError_;
    private final Gson gson_;
    private final Object jsApiLock_ = new Object();
    private final Object instanceJsApiLock_ = new Object();
    private JsApi jsApi_;
    private InstanceJsApi instanceJsApi_;
    private volatile Runnable licensesAction_;
    private volatile String lastError_;

    /**
     * a CapAi client which reports the traffic of its Link Box to the page
     *
     * The notifications of the page only keep the plug-in, they do not read it, so the warning on a
     * this which would escape before the class is built is kept quiet : the class is abstract and a
     * subclass reads its own notifications after its own construction.
     */
    protected LinkBoxClientPlugin() {
        this(null, null);
    }

    @SuppressWarnings("this-escape")
    private LinkBoxClientPlugin(LinkBoxClientPlugin root, String instanceId) {
        root_ = root;
        instanceId_ = instanceId;
        registry_ = (root == null)
                ? new InstanceRegistry<>(this, "client-", id -> new ChildClient(this, id), this::logError)
                : null;
        linkBoxClient_ = new LinkBoxClient();
        clientStart_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.start.dropped"));
        clientStop_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.stop.dropped"));
        clientRequest_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.request.dropped"));
        clientResponse_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.response.dropped"));
        clientError_ = new ScriptNotifier(this, () -> I18N.get(this, "capai.notify.error.dropped"));
        gson_ = new Gson();
    }

    private static final class ChildClient extends LinkBoxClientPlugin {

        private ChildClient(LinkBoxClientPlugin root, String instanceId) {
            super(root, instanceId);
        }

        @Override
        public String functionName() {
            return rootFunctionName() + "[" + id() + "]";
        }

        @Override
        public Object jsApi() {
            return super.instanceJsApi();
        }
    }

    final String rootFunctionName() {
        return (root_ != null) ? root_.functionName() : functionName();
    }

    /**
     * Returns the identifier of a named child client instance, or {@code null} on the default instance.
     *
     * @return child instance ID or {@code null}
     */
    public String id() {
        return instanceId_;
    }

    /**
     * Opens the bundled third-party license dialog when implemented by the concrete plug-in.
     */
    public void licenses() {
        if (root_ != null) {
            root_.invokeLicenses();
        }
    }

    private void invokeLicenses() {
        if (root_ != null) {
            root_.invokeLicenses();
            return;
        }
        Runnable action = licensesAction_;
        if (action != null) {
            action.run();
        } else {
            licenses();
        }
    }

    /**
     * Creates and registers a new named LinkBox client instance with an auto-generated ID.
     *
     * @return JS API handle for the new client, or {@code null} when the instance limit is reached
     */
    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.create();
        return (client != null) ? client.instanceJsApi() : null;
    }

    /**
     * Returns an existing LinkBox client instance for {@code id}, or creates and registers a new one.
     *
     * @param id instance identifier (1..128 characters, trimmed, no control characters)
     * @return JS API handle for the client, or {@code null} on invalid ID or limit overflow
     */
    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.create(id);
        return (client != null) ? client.instanceJsApi() : null;
    }

    /**
     * Looks up a registered LinkBox client instance by ID.
     *
     * @param id instance identifier
     * @return JS API handle, or {@code null} if not registered or invalid ID
     */
    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.get(id);
        return (client != null) ? client.instanceJsApi() : null;
    }

    /**
     * Checks whether a named LinkBox client instance with {@code id} exists.
     *
     * @param id instance identifier
     * @return {@code true} if registered
     */
    public Boolean has(String id) {
        return (registry_ != null) && registry_.has(id);
    }

    /**
     * Returns registered LinkBox client instance IDs as a JSON string array.
     *
     * @return JSON array of instance IDs
     */
    public String list() {
        return gson_.toJson((registry_ != null) ? registry_.listIds() : List.of());
    }

    /**
     * Closes and removes the named LinkBox client instance identified by {@code id}.
     *
     * @param id instance identifier
     * @return {@code true} if the instance existed and was closed
     */
    public Boolean remove(String id) {
        return (registry_ != null) && registry_.remove(id);
    }

    /**
     * the function of the page which reads the notification of the start of the client
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyClientStart(String func) {
        setNotify(clientStart_, func);
    }

    /**
     * the function of the page which reads the notification of the stop of the client
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyClientStop(String func) {
        setNotify(clientStop_, func);
    }

    /**
     * the function of the page which reads the notification of a request of the client
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyClientRequest(String func) {
        setNotify(clientRequest_, func);
    }

    /**
     * the function of the page which reads the notification of a response of the client
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyClientResponse(String func) {
        setNotify(clientResponse_, func);
    }

    /**
     * the function of the page which reads the notification of an error of the client
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyClientError(String func) {
        setNotify(clientError_, func);
    }

    /**
     * the function of the page of one of the notifications : the client of the Link Box is
     * listened only while the page wants at least one notification, so the client of a page
     * which wants none stops reporting.
     *
     * @param notifier the notification of the client
     * @param func name of the function of the page, null when the page does not want it
     */
    private void setNotify(ScriptNotifier notifier, String func) {
        notifier.setFunction(scriptFunction(func));
        syncClientListener();
    }

    private void syncClientListener() {
        if ((clientStart_.function() == null) && (clientStop_.function() == null)
                && (clientRequest_.function() == null) && (clientResponse_.function() == null)
                && (clientError_.function() == null)) {
            linkBoxClient_.removeLinkBoxClientListener(this);
        } else {
            linkBoxClient_.addLinkBoxClientListener(this);
        }
    }

    /**
     *
     * @return
     */
    public Boolean isLinkBoxClientRunning() {
        return linkBoxClient_.isRunning();
    }

    /**
     *
     * @param address
     * @param timeout
     * @return
     */
    public Boolean setLinkBoxClientConfig(String address, int timeout) {
        if (!linkBoxClient_.isRunning()) {
            if (timeout < 0) {
                logError(I18N.get(this, "capai.arg.timeoutNegative", timeout));
                return false;
            }
            try {
                InetAddress linkBoxAddress;

                if (address == null) {
                    linkBoxAddress = InetAddress.getByName("192.168.10.51");
                } else {
                    linkBoxAddress = InetAddress.getByName(address);
                }
                linkBoxClient_.setServerAddress(linkBoxAddress);
                linkBoxClient_.setTimeout(timeout);
                return true;
            } catch (UnknownHostException ex) {
                logException(ex);
            }
            return false;
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean openLinkBoxClient() {
        if (!linkBoxClient_.isRunning()) {
            syncClientListener();
            return linkBoxClient_.start();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean closeLinkBoxClient() {
        if (linkBoxClient_.isRunning()) {
            linkBoxClient_.stop();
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

    /**
     *
     * @return configured Link Box server address, or null if unset
     */
    public String getServerAddress() {
        return linkBoxClient_.getServerAddress();
    }

    /**
     *
     * @return configured socket timeout in milliseconds
     */
    public Integer getTimeout() {
        return linkBoxClient_.getTimeout();
    }

    /**
     *
     * @return
     */
    public Integer getConnectionPort() {
        return linkBoxClient_.getConnectionPort();
    }

    /**
     * force-reset default port connection state
     *
     * @return true when command succeeded
     */
    public Boolean portClose() {
        return linkBoxClient_.cmdPortClose();
    }

    /**
     *
     * @param port
     * @return
     */
    public Boolean portClose(int port) {
        return linkBoxClient_.cmdPortClose(port);
    }

    /**
     *
     * @param port
     * @return
     */
    public Boolean getPortInfo(int port) {
        return linkBoxClient_.cmdGetPortInfo(port);
    }

    /**
     *
     * @return
     */
    public Boolean initAK() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdInitAK();
        }
        return null;
    }

    /**
     * start auto-response monitoring on default channel (0)
     *
     * @return true when command succeeded, null if not running
     */
    public Boolean mnt() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdMnt();
        }
        return null;
    }

    /**
     *
     * @param ch
     * @return
     */
    public Boolean mnt(int ch) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdMnt(ch);
        }
        return null;
    }

    /**
     *
     * @param unit
     * @return
     */
    public Boolean addrAK(int unit) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdAddrAK(unit);
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean setAutoATT() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdSetAutoATT();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean clearAutoATT() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdClearAutoATT();
        }
        return null;
    }

    /**
     *
     * @param accNum
     * @param normalDirection
     * @param normalLed
     * @param normalSeg
     * @param normalBuz
     * @param answerDirection
     * @param answerLed
     * @param answerSeg
     * @param answerBuz
     * @param jsonElement
     * @return
     */
    public Boolean setL1(int accNum,
            String normalDirection, String normalLed, String normalSeg, String normalBuz,
            String answerDirection, String answerLed, String answerSeg, String answerBuz,
            String jsonElement) {
        if (linkBoxClient_.isRunning()) {
            LinkBoxEnums nmlDir = parseDirection(normalDirection);
            LinkBoxEnums nmlLed = parseLed(normalLed);
            LinkBoxEnums nmlSeg = parseSeg(normalSeg);
            LinkBoxEnums nmlBuz = parseBuz(normalBuz);
            LinkBoxEnums ansDir = parseDirection(answerDirection);
            LinkBoxEnums ansLed = parseLed(answerLed);
            LinkBoxEnums ansSeg = parseSeg(answerSeg);
            LinkBoxEnums ansBuz = parseBuz(answerBuz);
            List<Integer> units = new ArrayList<>();
            List<String> views = new ArrayList<>();

            try {
                JsonArray buffer = gson_.fromJson(jsonElement, JsonArray.class);
                if (buffer == null) {
                    return false;
                }
                for (JsonElement buff : buffer) {
                    units.add(buff.getAsJsonObject().get("unit").getAsInt());
                    views.add(buff.getAsJsonObject().get("view").getAsString());
                }

                return linkBoxClient_.cmdSetL1(accNum, nmlDir, nmlLed, nmlSeg, nmlBuz, ansDir, ansLed, ansSeg, ansBuz,
                        units, views);
            } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                    | NullPointerException | NumberFormatException ex) {
                logException(ex);
            }
            return false;
        }
        return null;
    }

    static LinkBoxEnums parseDirection(String value) {
        if (value == null) {
            return LinkBoxEnums.DIRECTION_NONE;
        }
        switch (value) {
            case "DOWN":
                return LinkBoxEnums.DIRECTION_DOWN;
            case "UP":
                return LinkBoxEnums.DIRECTION_UP;
            case "NO_CHANGE":
                return LinkBoxEnums.DIRECTION_NO_CHANGE;
            default:
                return LinkBoxEnums.DIRECTION_NONE;
        }
    }

    static LinkBoxEnums parseLed(String value) {
        if (value == null) {
            return LinkBoxEnums.LED_OFF;
        }
        switch (value) {
            case "RED":
                return LinkBoxEnums.LED_RED;
            case "GREEN":
                return LinkBoxEnums.LED_GREEN;
            case "BLUE":
                return LinkBoxEnums.LED_BLUE;
            case "YELLOW":
                return LinkBoxEnums.LED_YELLOW;
            case "CYAN":
                return LinkBoxEnums.LED_CYAN;
            case "MAGENTA":
                return LinkBoxEnums.LED_MAGENTA;
            case "WHITE":
                return LinkBoxEnums.LED_WHITE;
            case "RED_BLINK":
                return LinkBoxEnums.LED_RED_BLINK;
            case "GREEN_BLINK":
                return LinkBoxEnums.LED_GREEN_BLINK;
            case "BLUE_BLINK":
                return LinkBoxEnums.LED_BLUE_BLINK;
            case "YELLOW_BLINK":
                return LinkBoxEnums.LED_YELLOW_BLINK;
            case "CYAN_BLINK":
                return LinkBoxEnums.LED_CYAN_BLINK;
            case "MAGENTA_BLINK":
                return LinkBoxEnums.LED_MAGENTA_BLINK;
            case "WHITE_BLINK":
                return LinkBoxEnums.LED_WHITE_BLINK;
            case "RED_FAST_BLINK":
                return LinkBoxEnums.LED_RED_FAST_BLINK;
            case "GREEN_FAST_BLINK":
                return LinkBoxEnums.LED_GREEN_FAST_BLINK;
            case "BLUE_FAST_BLINK":
                return LinkBoxEnums.LED_BLUE_FAST_BLINK;
            case "YELLOW_FAST_BLINK":
                return LinkBoxEnums.LED_YELLOW_FAST_BLINK;
            case "CYAN_FAST_BLINK":
                return LinkBoxEnums.LED_CYAN_FAST_BLINK;
            case "MAGENTA_FAST_BLINK":
                return LinkBoxEnums.LED_MAGENTA_FAST_BLINK;
            case "WHITE_FAST_BLINK":
                return LinkBoxEnums.LED_WHITE_FAST_BLINK;
            case "NO_CHANGE":
                return LinkBoxEnums.LED_NO_CHANGE;
            default:
                return LinkBoxEnums.LED_OFF;
        }
    }

    static LinkBoxEnums parseSeg(String value) {
        if (value == null) {
            return LinkBoxEnums.SEG_OFF;
        }
        switch (value) {
            case "LIGHT":
                return LinkBoxEnums.SEG_LIGHT;
            case "BLINK":
                return LinkBoxEnums.SEG_BLINK;
            case "FAST_BLINK":
                return LinkBoxEnums.SEG_FAST_BLINK;
            case "NO_CHANGE":
                return LinkBoxEnums.SEG_NO_CHANGE;
            default:
                return LinkBoxEnums.SEG_OFF;
        }
    }

    static LinkBoxEnums parseBuz(String value) {
        if (value == null) {
            return LinkBoxEnums.BUZ_OFF;
        }
        switch (value) {
            case "LIGHT":
                return LinkBoxEnums.BUZ_LIGHT;
            case "BLINK":
                return LinkBoxEnums.BUZ_BLINK;
            case "FAST_BLINK":
                return LinkBoxEnums.BUZ_FAST_BLINK;
            case "NO_CHANGE":
                return LinkBoxEnums.BUZ_NO_CHANGE;
            default:
                return LinkBoxEnums.BUZ_OFF;
        }
    }

    /**
     *
     * @return
     */
    public Boolean getAK() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdGetAK();
        }
        return null;
    }

    /**
     *
     * @param jsonElement
     * @return
     */
    public Boolean startDev(String jsonElement) {
        if (linkBoxClient_.isRunning()) {
            if (jsonElement == null) {
                return linkBoxClient_.cmdStartDev(null);
            } else {
                List<Integer> units = new ArrayList<>();
                try {
                    JsonArray buffer = gson_.fromJson(jsonElement, JsonArray.class);
                    if (buffer == null) {
                        return false;
                    }
                    for (JsonElement buff : buffer) {
                        units.add(buff.getAsInt());
                    }
                    return linkBoxClient_.cmdStartDev(units);
                } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                        | NullPointerException | NumberFormatException ex) {
                    logException(ex);
                }
            }
            return false;
        }
        return null;
    }

    /**
     *
     * @param unit
     * @param view
     * @return
     */
    public Boolean demoAK(int unit, String view) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdDemoAK(unit, view);
        }
        return null;
    }

    /**
     *
     * @param jsonElement
     * @return
     */
    public Boolean clearAK(String jsonElement) {
        if (linkBoxClient_.isRunning()) {
            try {
                List<Integer> units = new ArrayList<>();
                JsonArray buffer = gson_.fromJson(jsonElement, JsonArray.class);
                if (buffer == null) {
                    return false;
                }
                for (JsonElement buff : buffer) {
                    units.add(buff.getAsInt());
                }
                return linkBoxClient_.cmdClearAK(units);
            } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                    | NullPointerException | NumberFormatException ex) {
                logException(ex);
            }
            return false;
        }
        return null;
    }

    /**
     *
     * @param unit
     * @return
     */
    public Boolean lock(int unit) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdLock(unit);
        }
        return null;
    }

    /**
     *
     * @param unit
     * @return
     */
    public Boolean unLock(int unit) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdUnLock(unit);
        }
        return null;
    }

    /**
     *
     * @param unit
     * @return
     */
    public Boolean getLock(int unit) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdGetLock(unit);
        }
        return null;
    }

    /**
     *
     * @param unit
     * @return
     */
    public Boolean clearLock(int unit) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdClearLock(unit);
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean getErrorCode() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdGetErrCode();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean clearErrorCode() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdClearErrCode();
        }
        return null;
    }

    /**
     *
     * @param address
     * @param mask
     * @param gateway
     * @return
     */
    public Boolean setIPAddr(String address, String mask, String gateway) {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdSetIPAddr(address, mask, gateway);
        }
        return null;
    }

    /**
     *
     * @param jsonElement
     * @return
     */
    public Boolean setHostAddr(String jsonElement) {
        if (linkBoxClient_.isRunning()) {
            try {
                List<String> address = new ArrayList<>();

                JsonArray buffer = gson_.fromJson(jsonElement, JsonArray.class);
                if (buffer == null) {
                    return false;
                }
                for (JsonElement buff : buffer) {
                    address.add(buff.getAsString());
                }
                return linkBoxClient_.cmdSetHostAddr(address);
            } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                    | NullPointerException ex) {
                logException(ex);
            }
            return false;
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean reboot() {
        if (linkBoxClient_.isRunning()) {
            return linkBoxClient_.cmdReboot();
        }
        return null;
    }

    @Override
    public void startLinkBoxClient() {
        clientStart_.send();
    }

    @Override
    public void stopLinkBoxClient() {
        clientStop_.send();
    }

    @Override
    public void requestLinkBoxClient(String command, String request) {
        clientRequest_.send(ScriptValue.literal(command) + "," + ScriptValue.literal(request));
    }

    @Override
    public void responseLinkBoxClient(String command, String response, Integer errorCode, String ipAddress,
            Integer unitNumber, Integer portNumber, Integer ipAddress1, String status) {
        JsonObject jsonElement = new JsonObject();

        jsonElement.addProperty("errorCode", errorCode);
        jsonElement.addProperty("ipAddress", ipAddress);
        jsonElement.addProperty("unitNumber", unitNumber);
        jsonElement.addProperty("portNumber", portNumber);
        jsonElement.addProperty("ipAddress1", ipAddress1);
        jsonElement.addProperty("status", status);

        clientResponse_.send(ScriptValue.literal(command) + "," + ScriptValue.literal(response)
                + "," + ScriptValue.literal(gson_.toJson(jsonElement)));
    }

    @Override
    public void errorLinkBoxClient(int errorCode, String message) {
        lastError_ = message;
        clientError_.send(errorCode + "," + ScriptValue.literal(message));
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);

        clientStart_.setEngine(webEngine());
        clientStop_.setEngine(webEngine());
        clientRequest_.setEngine(webEngine());
        clientResponse_.setEngine(webEngine());
        clientError_.setEngine(webEngine());
        if (registry_ != null) {
            registry_.initialize(webViewer);
        }
    }

    @Override
    public abstract String functionName();

    @Override
    public void state(State state) {
        clientStart_.setState(state);
        clientStop_.setState(state);
        clientRequest_.setState(state);
        clientResponse_.setState(state);
        clientError_.setState(state);
        if (registry_ != null) {
            registry_.state(state);
        }
    }

    private void closeSelf() {
        if (linkBoxClient_.isRunning()) {
            linkBoxClient_.stop();
        }
        linkBoxClient_.removeLinkBoxClientListener(this);

        clientStart_.clear();
        clientStop_.clear();
        clientRequest_.clear();
        clientResponse_.clear();
        clientError_.clear();
    }

    /**
     * Closes all named child LinkBox client instances as well as the default client instance.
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
     * Returns the most recent logged error message, or {@code null} when none has occurred.
     *
     * @return last error message or {@code null}
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a JSON snapshot of the Link Box client state.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject info = new JsonObject();
        if (instanceId_ != null) {
            info.addProperty("id", instanceId_);
        }
        info.addProperty("running", linkBoxClient_.isRunning());
        String local = getLocalAddress();
        info.add("localAddress", (local != null) ? gson_.fromJson(local, JsonArray.class) : null);
        info.addProperty("serverAddress", linkBoxClient_.getServerAddress());
        info.addProperty("connectionPort", linkBoxClient_.getConnectionPort());
        info.addProperty("timeout", linkBoxClient_.getTimeout());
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
    public PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    protected Object buildJsApi(Runnable licensesAction) {
        licensesAction_ = licensesAction;
        synchronized (jsApiLock_) {
            if (jsApi_ == null) {
                jsApi_ = new JsApi(licensesAction);
            }
            return jsApi_;
        }
    }

    final InstanceJsApi instanceJsApi() {
        synchronized (instanceJsApiLock_) {
            if (instanceJsApi_ == null) {
                instanceJsApi_ = new InstanceJsApi();
            }
            return instanceJsApi_;
        }
    }

    /**
     * Restricted JavaScript bridge exposing only script-facing APIs.
     */
    public final class JsApi {

        private final Runnable licensesAction_;

        private JsApi(Runnable licensesAction) {
            licensesAction_ = licensesAction;
        }

        public void licenses() {
            if (licensesAction_ != null) {
                licensesAction_.run();
            }
        }

        public InstanceJsApi create() {
            return LinkBoxClientPlugin.this.create();
        }

        public InstanceJsApi create(String id) {
            return LinkBoxClientPlugin.this.create(id);
        }

        public InstanceJsApi get(String id) {
            return LinkBoxClientPlugin.this.get(id);
        }

        public Boolean has(String id) {
            return LinkBoxClientPlugin.this.has(id);
        }

        public String list() {
            return LinkBoxClientPlugin.this.list();
        }

        public Boolean remove(String id) {
            return LinkBoxClientPlugin.this.remove(id);
        }

        public void closeAll() {
            LinkBoxClientPlugin.this.closeAll();
        }

        public String lastError() {
            return LinkBoxClientPlugin.this.lastError();
        }

        public String status() {
            return LinkBoxClientPlugin.this.status();
        }

        public Boolean isLinkBoxClientRunning() {
            return LinkBoxClientPlugin.this.isLinkBoxClientRunning();
        }

        public void setNotifyClientStart(String func) {
            LinkBoxClientPlugin.this.setNotifyClientStart(func);
        }

        public void setNotifyClientStop(String func) {
            LinkBoxClientPlugin.this.setNotifyClientStop(func);
        }

        public void setNotifyClientRequest(String func) {
            LinkBoxClientPlugin.this.setNotifyClientRequest(func);
        }

        public void setNotifyClientResponse(String func) {
            LinkBoxClientPlugin.this.setNotifyClientResponse(func);
        }

        public void setNotifyClientError(String func) {
            LinkBoxClientPlugin.this.setNotifyClientError(func);
        }

        public Boolean setLinkBoxClientConfig(String address, int timeout) {
            return LinkBoxClientPlugin.this.setLinkBoxClientConfig(address, timeout);
        }

        public Boolean openLinkBoxClient() {
            return LinkBoxClientPlugin.this.openLinkBoxClient();
        }

        public Boolean closeLinkBoxClient() {
            return LinkBoxClientPlugin.this.closeLinkBoxClient();
        }

        public String getLocalAddress() {
            return LinkBoxClientPlugin.this.getLocalAddress();
        }

        public String getServerAddress() {
            return LinkBoxClientPlugin.this.getServerAddress();
        }

        public Integer getTimeout() {
            return LinkBoxClientPlugin.this.getTimeout();
        }

        public Integer getConnectionPort() {
            return LinkBoxClientPlugin.this.getConnectionPort();
        }

        public Boolean portClose() {
            return LinkBoxClientPlugin.this.portClose();
        }

        public Boolean portClose(int port) {
            return LinkBoxClientPlugin.this.portClose(port);
        }

        public Boolean getPortInfo(int port) {
            return LinkBoxClientPlugin.this.getPortInfo(port);
        }

        public Boolean initAK() {
            return LinkBoxClientPlugin.this.initAK();
        }

        public Boolean mnt() {
            return LinkBoxClientPlugin.this.mnt();
        }

        public Boolean mnt(int ch) {
            return LinkBoxClientPlugin.this.mnt(ch);
        }

        public Boolean addrAK(int unit) {
            return LinkBoxClientPlugin.this.addrAK(unit);
        }

        public Boolean setAutoATT() {
            return LinkBoxClientPlugin.this.setAutoATT();
        }

        public Boolean clearAutoATT() {
            return LinkBoxClientPlugin.this.clearAutoATT();
        }

        public Boolean setL1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setL1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean getAK() {
            return LinkBoxClientPlugin.this.getAK();
        }

        public Boolean startDev(String jsonElement) {
            return LinkBoxClientPlugin.this.startDev(jsonElement);
        }

        public Boolean demoAK(int unit, String view) {
            return LinkBoxClientPlugin.this.demoAK(unit, view);
        }

        public Boolean clearAK(String jsonElement) {
            return LinkBoxClientPlugin.this.clearAK(jsonElement);
        }

        public Boolean lock(int unit) {
            return LinkBoxClientPlugin.this.lock(unit);
        }

        public Boolean unLock(int unit) {
            return LinkBoxClientPlugin.this.unLock(unit);
        }

        public Boolean getLock(int unit) {
            return LinkBoxClientPlugin.this.getLock(unit);
        }

        public Boolean clearLock(int unit) {
            return LinkBoxClientPlugin.this.clearLock(unit);
        }

        public Boolean getErrorCode() {
            return LinkBoxClientPlugin.this.getErrorCode();
        }

        public Boolean clearErrorCode() {
            return LinkBoxClientPlugin.this.clearErrorCode();
        }

        public Boolean setIPAddr(String address, String mask, String gateway) {
            return LinkBoxClientPlugin.this.setIPAddr(address, mask, gateway);
        }

        public Boolean setHostAddr(String jsonElement) {
            return LinkBoxClientPlugin.this.setHostAddr(jsonElement);
        }

        public Boolean reboot() {
            return LinkBoxClientPlugin.this.reboot();
        }

        public void close() {
            LinkBoxClientPlugin.this.closeSelf();
        }
    }

    /**
     * Restricted JavaScript bridge for a named child LinkBox client instance.
     */
    public final class InstanceJsApi {

        private InstanceJsApi() {
        }

        public String id() {
            return LinkBoxClientPlugin.this.id();
        }

        public void licenses() {
            LinkBoxClientPlugin.this.invokeLicenses();
        }

        public String lastError() {
            return LinkBoxClientPlugin.this.lastError();
        }

        public String status() {
            return LinkBoxClientPlugin.this.status();
        }

        public Boolean isLinkBoxClientRunning() {
            return LinkBoxClientPlugin.this.isLinkBoxClientRunning();
        }

        public void setNotifyClientStart(String func) {
            LinkBoxClientPlugin.this.setNotifyClientStart(func);
        }

        public void setNotifyClientStop(String func) {
            LinkBoxClientPlugin.this.setNotifyClientStop(func);
        }

        public void setNotifyClientRequest(String func) {
            LinkBoxClientPlugin.this.setNotifyClientRequest(func);
        }

        public void setNotifyClientResponse(String func) {
            LinkBoxClientPlugin.this.setNotifyClientResponse(func);
        }

        public void setNotifyClientError(String func) {
            LinkBoxClientPlugin.this.setNotifyClientError(func);
        }

        public Boolean setLinkBoxClientConfig(String address, int timeout) {
            return LinkBoxClientPlugin.this.setLinkBoxClientConfig(address, timeout);
        }

        public Boolean openLinkBoxClient() {
            return LinkBoxClientPlugin.this.openLinkBoxClient();
        }

        public Boolean closeLinkBoxClient() {
            return LinkBoxClientPlugin.this.closeLinkBoxClient();
        }

        public String getLocalAddress() {
            return LinkBoxClientPlugin.this.getLocalAddress();
        }

        public String getServerAddress() {
            return LinkBoxClientPlugin.this.getServerAddress();
        }

        public Integer getTimeout() {
            return LinkBoxClientPlugin.this.getTimeout();
        }

        public Integer getConnectionPort() {
            return LinkBoxClientPlugin.this.getConnectionPort();
        }

        public Boolean portClose() {
            return LinkBoxClientPlugin.this.portClose();
        }

        public Boolean portClose(int port) {
            return LinkBoxClientPlugin.this.portClose(port);
        }

        public Boolean getPortInfo(int port) {
            return LinkBoxClientPlugin.this.getPortInfo(port);
        }

        public Boolean initAK() {
            return LinkBoxClientPlugin.this.initAK();
        }

        public Boolean mnt() {
            return LinkBoxClientPlugin.this.mnt();
        }

        public Boolean mnt(int ch) {
            return LinkBoxClientPlugin.this.mnt(ch);
        }

        public Boolean addrAK(int unit) {
            return LinkBoxClientPlugin.this.addrAK(unit);
        }

        public Boolean setAutoATT() {
            return LinkBoxClientPlugin.this.setAutoATT();
        }

        public Boolean clearAutoATT() {
            return LinkBoxClientPlugin.this.clearAutoATT();
        }

        public Boolean setL1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setL1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean getAK() {
            return LinkBoxClientPlugin.this.getAK();
        }

        public Boolean startDev(String jsonElement) {
            return LinkBoxClientPlugin.this.startDev(jsonElement);
        }

        public Boolean demoAK(int unit, String view) {
            return LinkBoxClientPlugin.this.demoAK(unit, view);
        }

        public Boolean clearAK(String jsonElement) {
            return LinkBoxClientPlugin.this.clearAK(jsonElement);
        }

        public Boolean lock(int unit) {
            return LinkBoxClientPlugin.this.lock(unit);
        }

        public Boolean unLock(int unit) {
            return LinkBoxClientPlugin.this.unLock(unit);
        }

        public Boolean getLock(int unit) {
            return LinkBoxClientPlugin.this.getLock(unit);
        }

        public Boolean clearLock(int unit) {
            return LinkBoxClientPlugin.this.clearLock(unit);
        }

        public Boolean getErrorCode() {
            return LinkBoxClientPlugin.this.getErrorCode();
        }

        public Boolean clearErrorCode() {
            return LinkBoxClientPlugin.this.clearErrorCode();
        }

        public Boolean setIPAddr(String address, String mask, String gateway) {
            return LinkBoxClientPlugin.this.setIPAddr(address, mask, gateway);
        }

        public Boolean setHostAddr(String jsonElement) {
            return LinkBoxClientPlugin.this.setHostAddr(jsonElement);
        }

        public Boolean reboot() {
            return LinkBoxClientPlugin.this.reboot();
        }

        public void close() {
            LinkBoxClientPlugin.this.closeSelf();
        }
    }

}
