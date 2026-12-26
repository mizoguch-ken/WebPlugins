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
import java.util.Locale;
import javafx.concurrent.Worker.State;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * Base class of a CapAi client plug-in : holds a default LinkBox III client as well as a registry
 * of named child client instances ({@link #create(String)}, {@link #get(String)}, {@link #list()},
 * {@link #remove(String)}, {@link #closeAll()}) and reports each client's traffic to the page.
 *
 * @author mizoguch-ken
 */
public abstract class LinkBoxClientPlugin extends PluginSupport implements LinkBoxClientListener {

    private static final int RESPONSE_SCRIPT_MAX_LENGTH = 65536;
    public static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.capai.allowRemoteOrigin";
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
        linkBoxClient_.addLinkBoxClientListener(this);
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

    public String id() {
        return instanceId_;
    }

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

    // -------------------------------------------------------------------------
    // Multi-Instance Registry
    // -------------------------------------------------------------------------

    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.create();
        return (client != null) ? client.instanceJsApi() : null;
    }

    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.create(id);
        return (client != null) ? client.instanceJsApi() : null;
    }

    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        LinkBoxClientPlugin client = registry_.get(id);
        return (client != null) ? client.instanceJsApi() : null;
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
    // Notification Setters
    // -------------------------------------------------------------------------

    public void setNotifyClientStart(String func) {
        setNotify(clientStart_, func);
    }

    public void setNotifyClientStop(String func) {
        setNotify(clientStop_, func);
    }

    public void setNotifyClientRequest(String func) {
        setNotify(clientRequest_, func);
    }

    public void setNotifyClientResponse(String func) {
        setNotify(clientResponse_, func);
    }

    public void setNotifyClientError(String func) {
        setNotify(clientError_, func);
    }

    private void setNotify(ScriptNotifier notifier, String func) {
        notifier.setFunction(scriptFunction(func));
        syncClientListener();
    }

    private void syncClientListener() {
        // Keep registered so lastError() and status().lastError are always captured even with no JS callbacks.
        linkBoxClient_.addLinkBoxClientListener(this);
    }

    // -------------------------------------------------------------------------
    // Connection, Config, Ports & Timings
    // -------------------------------------------------------------------------

    public Boolean isLinkBoxClientRunning() {
        return linkBoxClient_.isRunning();
    }

    public Boolean setLinkBoxClientConfig(String address, int timeout) {
        if (!linkBoxClient_.isRunning()) {
            if (timeout < 0) {
                logError(I18N.get(this, "capai.arg.timeoutNegative", timeout));
                return false;
            }
            try {
                InetAddress linkBoxAddress = InetAddress.getByName(
                        (address == null) ? LinkBoxProtocol.DEFAULT_HOST : address);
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

    public Boolean setLinkBoxClientTimings(int connectCloseDelayMs, int ecoModeWaitMs) {
        if (linkBoxClient_.isRunning()) {
            return null;
        }
        if ((connectCloseDelayMs < 0) || (ecoModeWaitMs < 0)) {
            return false;
        }
        linkBoxClient_.setConnectCloseDelayMs(connectCloseDelayMs);
        linkBoxClient_.setEcoModeWaitMs(ecoModeWaitMs);
        return true;
    }

    public Boolean setLinkBoxClientPorts(int connectPort, int adminPort) {
        if (linkBoxClient_.isRunning()) {
            return null;
        }
        if ((connectPort < 1) || (connectPort > 65535) || (adminPort < 1) || (adminPort > 65535)) {
            return false;
        }
        linkBoxClient_.setConnectPort(connectPort);
        linkBoxClient_.setAdminPort(adminPort);
        return true;
    }

    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        logError(I18N.get(this, "capai.origin.remoteBlocked"));
        return false;
    }

    public Boolean openLinkBoxClient() {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            syncClientListener();
            return linkBoxClient_.start();
        }
        return null;
    }

    public Boolean closeLinkBoxClient() {
        if (linkBoxClient_.isRunning()) {
            linkBoxClient_.stop();
            return true;
        }
        return null;
    }

    public Boolean reconnect() {
        return reconnect(false);
    }

    public Boolean reconnect(boolean resetPorts) {
        if (!requireLocalOrigin()) {
            return false;
        }
        syncClientListener();
        return linkBoxClient_.reconnect(resetPorts);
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

    public String getServerAddress() {
        return linkBoxClient_.getServerAddress();
    }

    public Integer getTimeout() {
        return linkBoxClient_.getTimeout();
    }

    public Integer getConnectionPort() {
        return linkBoxClient_.getConnectionPort();
    }

    public String lastResponse() {
        LinkBoxResponse response = linkBoxClient_.getLastResponse();
        return (response == null) ? null : response.toJson();
    }

    // -------------------------------------------------------------------------
    // Port Admin Commands (Available While Stopped)
    // -------------------------------------------------------------------------

    public Boolean portClose() {
        if (!requireLocalOrigin()) {
            return false;
        }
        syncClientListener();
        return linkBoxClient_.cmdPortClose();
    }

    public Boolean portClose(int port) {
        if (!requireLocalOrigin()) {
            return false;
        }
        syncClientListener();
        return linkBoxClient_.cmdPortClose(port);
    }

    public Boolean getPortInfo(int port) {
        if (!requireLocalOrigin()) {
            return false;
        }
        syncClientListener();
        return linkBoxClient_.cmdGetPortInfo(port);
    }

    // -------------------------------------------------------------------------
    // Init, Maintenance, Diagnostics & Address Config
    // -------------------------------------------------------------------------

    public Boolean initialConfig(boolean zeroRetry, boolean autoOffBatchDisplay) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning()
                ? linkBoxClient_.cmdInitialConfig(zeroRetry, autoOffBatchDisplay) : null;
    }

    public Boolean initAK() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdInitAK() : null;
    }

    public Boolean forceInitAK() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdForceInitAK() : null;
    }

    public Boolean mnt() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdMnt() : null;
    }

    public Boolean mnt(int ch) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdMnt(ch) : null;
    }

    public Boolean mnt(String ch, boolean on) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdMnt(ch, on) : null;
    }

    public Boolean chkAK(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdChkAK(unit) : null;
    }

    public Boolean forceChkAK(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdForceChkAK(unit) : null;
    }

    public Boolean addrAK(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdAddrAK(unit) : null;
    }

    public Boolean setAutoATT() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetAutoATT() : null;
    }

    public Boolean clearAutoATT() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdClearAutoATT() : null;
    }

    // -------------------------------------------------------------------------
    // Operating Mode Commands (Binary Set1AK/Set2AK* & ASCII SetM/SetAm*)
    // -------------------------------------------------------------------------

    public Boolean set1AK(String addr, int normalByte, int ansByte, int keyByte, int speedByte, int canByte) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning()
                ? linkBoxClient_.cmdSet1AK(addr, normalByte, ansByte, keyByte, speedByte, canByte) : null;
    }

    public Boolean set2AK1(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSet2AK1(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean set2AK2(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSet2AK2(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean set2AK3(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSet2AK3(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean set2AK4(String addr, int canRedisplay, int canKey, int ansKey) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning()
                ? linkBoxClient_.cmdSet2AK4(addr, canRedisplay, canKey, ansKey) : null;
    }

    public Boolean set2AK7(String addr, String view) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSet2AK7(addr, view) : null;
    }

    public Boolean set2AK9(String addr, String ledPattern) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSet2AK9(addr, ledPattern) : null;
    }

    public Boolean setM(String addr,
            String nmlDir, String nmlLed, String nmlSeg, String nmlBuz,
            String ansDir, String ansLed, String ansSeg, String ansBuz,
            String canDir, String canLed, String canSeg, String canBuz,
            int canRedisplay, int canKey, int ansKey) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] nmlRgb = parseRgbLed(nmlLed);
        LinkBoxEnums[] ansRgb = parseRgbLed(ansLed);
        LinkBoxEnums[] canRgb = parseRgbLed(canLed);
        return linkBoxClient_.cmdSetM(addr,
                parseDirection(nmlDir), nmlRgb[0], nmlRgb[1], nmlRgb[2], parseSeg(nmlSeg), parseBuz(nmlBuz),
                parseDirection(ansDir), ansRgb[0], ansRgb[1], ansRgb[2], parseSeg(ansSeg), parseBuz(ansBuz),
                parseDirection(canDir), canRgb[0], canRgb[1], canRgb[2], parseSeg(canSeg), parseBuz(canBuz),
                canRedisplay, canKey, ansKey);
    }

    public Boolean setAm1(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSetAm1(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean setAm2(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSetAm2(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean setAm3(String addr, String dir, String led, String seg, String buz) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] rgb = parseRgbLed(led);
        return linkBoxClient_.cmdSetAm3(addr, parseDirection(dir), rgb[0], rgb[1], rgb[2],
                parseSeg(seg), parseBuz(buz));
    }

    public Boolean setAm4(String addr, int canRedisplay, int canKey, int ansKey) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning()
                ? linkBoxClient_.cmdSetAm4(addr, canRedisplay, canKey, ansKey) : null;
    }

    public Boolean setAm7(String addr, String view) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetAm7(addr, view) : null;
    }

    public Boolean setAm9(String addr, String ledPattern) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetAm9(addr, ledPattern) : null;
    }

    // -------------------------------------------------------------------------
    // Work Orders & Display Commands
    // -------------------------------------------------------------------------

    public Boolean lightAK(int accNum, String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<Integer> units = new ArrayList<>();
        List<String> views = new ArrayList<>();
        if (!parseUnitViews(jsonElement, units, views)) {
            return false;
        }
        return linkBoxClient_.cmdLightAK(accNum, units, views);
    }

    public Boolean forceLightAK(int accNum, String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<Integer> units = new ArrayList<>();
        List<String> views = new ArrayList<>();
        if (!parseUnitViews(jsonElement, units, views)) {
            return false;
        }
        return linkBoxClient_.cmdForceLightAK(accNum, units, views);
    }

    public Boolean setLightAK1(int accNum,
            String normalDirection, String normalLed, String normalSeg, String normalBuz,
            String answerDirection, String answerLed, String answerSeg, String answerBuz,
            String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] nmlRgb = parseRgbLed(normalLed);
        LinkBoxEnums[] ansRgb = parseRgbLed(answerLed);
        List<Integer> units = new ArrayList<>();
        List<String> views = new ArrayList<>();
        if (!parseUnitViews(jsonElement, units, views)) {
            return false;
        }
        return linkBoxClient_.cmdSetLightAK1(accNum,
                parseDirection(normalDirection), nmlRgb[0], nmlRgb[1], nmlRgb[2],
                parseSeg(normalSeg), parseBuz(normalBuz),
                parseDirection(answerDirection), ansRgb[0], ansRgb[1], ansRgb[2],
                parseSeg(answerSeg), parseBuz(answerBuz),
                units, views);
    }

    public Boolean setL1(int accNum,
            String normalDirection, String normalLed, String normalSeg, String normalBuz,
            String answerDirection, String answerLed, String answerSeg, String answerBuz,
            String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        LinkBoxEnums[] nmlRgb = parseRgbLed(normalLed);
        LinkBoxEnums[] ansRgb = parseRgbLed(answerLed);
        List<Integer> units = new ArrayList<>();
        List<String> views = new ArrayList<>();
        if (!parseUnitViews(jsonElement, units, views)) {
            return false;
        }
        return linkBoxClient_.cmdSetL1(accNum,
                parseDirection(normalDirection), nmlRgb[0], nmlRgb[1], nmlRgb[2],
                parseSeg(normalSeg), parseBuz(normalBuz),
                parseDirection(answerDirection), ansRgb[0], ansRgb[1], ansRgb[2],
                parseSeg(answerSeg), parseBuz(answerBuz),
                units, views);
    }

    public Boolean demoAK(int unit, String view) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdDemoAK(unit, view) : null;
    }

    public Boolean demoAK(String addr, String view) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdDemoAK(addr, view) : null;
    }

    public Boolean clearAK(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<String> addrs = parseAddressList(jsonElement);
        if (addrs == null) {
            return false;
        }
        return linkBoxClient_.cmdClearAKAddresses(addrs);
    }

    public Boolean clearAKByAcc(int accNum) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdClearAKByAcc(accNum) : null;
    }

    // -------------------------------------------------------------------------
    // Batch Display, CapLight, Option & BCR I/F Commands
    // -------------------------------------------------------------------------

    public Boolean bd(String addr, String text) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdBD(addr, text) : null;
    }

    public Boolean bdRaw(String addr, String hexBytes) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        byte[] data = LinkBoxProtocol.parseHexBytes(hexBytes);
        if ((data == null) || (data.length != 12)) {
            return false;
        }
        return linkBoxClient_.cmdBDRaw(addr, data);
    }

    public Boolean lightAN(String addr, String text) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdLightAN(addr, text) : null;
    }

    public Boolean bayLamp(String addr, boolean on) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdBayLamp(addr, on) : null;
    }

    public Boolean dt(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdDT(unit) : null;
    }

    public Boolean openIF(String addr) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdOpenIF(addr) : null;
    }

    public Boolean closeIF(String addr) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdCloseIF(addr) : null;
    }

    public Boolean watchIF(String addr, int interval) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdWatchIF(addr, interval) : null;
    }

    public Boolean initIF(String addr, String hexData) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdInitIF(addr, hexData) : null;
    }

    // -------------------------------------------------------------------------
    // Polling, Device Registration, Info & Counts
    // -------------------------------------------------------------------------

    public Boolean getAK() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetAK() : null;
    }

    public Boolean getAK(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetAK(unit) : null;
    }

    public Boolean getAKByAcc(int accNum) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetAKByAcc(accNum) : null;
    }

    public Boolean startDev(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        if (jsonElement == null) {
            return linkBoxClient_.cmdStartDev(null);
        }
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
        return false;
    }

    public Boolean getDev() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetDev() : null;
    }

    public Boolean getDev2() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetDev2() : null;
    }

    public Boolean getNum() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetNum() : null;
    }

    public Boolean getNum(String ch) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetNum(ch) : null;
    }

    // -------------------------------------------------------------------------
    // Exclusive Locks
    // -------------------------------------------------------------------------

    public Boolean lock(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdLock(unit) : null;
    }

    public Boolean lockAddresses(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<String> addrs = parseAddressList(jsonElement);
        return (addrs != null) && linkBoxClient_.cmdLock(addrs);
    }

    public Boolean unLock(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdUnLock(unit) : null;
    }

    public Boolean unLockAddresses(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<String> addrs = parseAddressList(jsonElement);
        return (addrs != null) && linkBoxClient_.cmdUnLock(addrs);
    }

    public Boolean getLock(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetLock(unit) : null;
    }

    public Boolean getLockAddresses(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<String> addrs = parseAddressList(jsonElement);
        return (addrs != null) && linkBoxClient_.cmdGetLock(addrs);
    }

    public Boolean clearLock(int unit) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdClearLock(unit) : null;
    }

    public Boolean clearLockAddresses(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
        List<String> addrs = parseAddressList(jsonElement);
        return (addrs != null) && linkBoxClient_.cmdClearLock(addrs);
    }

    // -------------------------------------------------------------------------
    // Errors, Log, Date/Time, Network, Reboot & Raw
    // -------------------------------------------------------------------------

    public Boolean getErrorCode() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetErrCode() : null;
    }

    public Boolean clearErrorCode() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdClearErrCode() : null;
    }

    public Boolean logControl(boolean enable) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdLogControl(enable) : null;
    }

    public Boolean getDate() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetDate() : null;
    }

    public Boolean setDate(int year, int month, int day) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetDate(year, month, day) : null;
    }

    public Boolean getTime() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdGetTime() : null;
    }

    public Boolean setTime(int hour, int minute, int second) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetTime(hour, minute, second) : null;
    }

    public Boolean syncDateTime() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSyncDateTime() : null;
    }

    public Boolean setIPAddr(String address, String mask, String gateway) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdSetIPAddr(address, mask, gateway) : null;
    }

    public Boolean resetIPAddr() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdResetIPAddr() : null;
    }

    public Boolean setHostAddr(String jsonElement) {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (!linkBoxClient_.isRunning()) {
            return null;
        }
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

    public Boolean resetHostAddr() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdResetHostAddr() : null;
    }

    public Boolean reboot() {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdReboot() : null;
    }

    public Boolean sendRawCommand(String command, String frame) {
        if (!requireLocalOrigin()) {
            return false;
        }
        return linkBoxClient_.isRunning() ? linkBoxClient_.cmdRaw(command, frame) : null;
    }

    // -------------------------------------------------------------------------
    // Parsing Helpers
    // -------------------------------------------------------------------------

    private boolean parseUnitViews(String jsonElement, List<Integer> units, List<String> views) {
        try {
            JsonArray buffer = gson_.fromJson(jsonElement, JsonArray.class);
            if (buffer == null) {
                return false;
            }
            for (JsonElement buff : buffer) {
                JsonObject obj = buff.getAsJsonObject();
                units.add(obj.get("unit").getAsInt());
                views.add(obj.get("view").getAsString());
            }
            return true;
        } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                | NullPointerException | NumberFormatException ex) {
            logException(ex);
            return false;
        }
    }

    private List<String> parseAddressList(String jsonElement) {
        if (jsonElement == null) {
            return null;
        }
        String trimmed = jsonElement.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        // Accept a single address/wildcard string directly (e.g. "????" or "12??")
        if (!trimmed.startsWith("[")) {
            return List.of(trimmed);
        }
        List<String> result = new ArrayList<>();
        try {
            JsonArray buffer = gson_.fromJson(trimmed, JsonArray.class);
            if (buffer == null) {
                return null;
            }
            for (JsonElement elem : buffer) {
                if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isNumber()) {
                    String formatted = LinkBoxProtocol.formatUnit(elem.getAsInt());
                    if (formatted == null) {
                        return null;
                    }
                    result.add(formatted);
                } else {
                    result.add(elem.getAsString());
                }
            }
            return result;
        } catch (JsonSyntaxException | IllegalStateException | UnsupportedOperationException
                | NullPointerException | NumberFormatException ex) {
            logException(ex);
            return null;
        }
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

    /**
     * Parses either a composite LED name (e.g. {@code "GREEN_BLINK"}) or an independent RGB
     * specification ({@code "RGB:<R>:<G>:<B>"}, where each token is {@code OFF}/{@code LIGHT}/
     * {@code BLINK}/{@code FAST_BLINK}/{@code NO_CHANGE} or {@code 1}/{@code 2}/{@code 3}/{@code 4}/{@code F}).
     *
     * @param value LED specification string
     * @return 3-element array {@code [R, G, B]}
     */
    static LinkBoxEnums[] parseRgbLed(String value) {
        if ((value != null) && value.regionMatches(true, 0, "RGB:", 0, 4)) {
            String[] parts = value.substring(4).split(":", -1);
            if (parts.length == 3) {
                return new LinkBoxEnums[] {
                    parseSingleLed(parts[0], LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDR_LIGHT,
                            LinkBoxEnums.LEDR_BLINK, LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDR_NO_CHANGE),
                    parseSingleLed(parts[1], LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDG_LIGHT,
                            LinkBoxEnums.LEDG_BLINK, LinkBoxEnums.LEDG_FAST_BLINK, LinkBoxEnums.LEDG_NO_CHANGE),
                    parseSingleLed(parts[2], LinkBoxEnums.LEDB_OFF, LinkBoxEnums.LEDB_LIGHT,
                            LinkBoxEnums.LEDB_BLINK, LinkBoxEnums.LEDB_FAST_BLINK, LinkBoxEnums.LEDB_NO_CHANGE)
                };
            }
        }
        return LinkBoxProtocol.ledToRgb(parseLed(value));
    }

    private static LinkBoxEnums parseSingleLed(String token, LinkBoxEnums off, LinkBoxEnums light,
            LinkBoxEnums blink, LinkBoxEnums fastBlink, LinkBoxEnums noChange) {
        if (token == null) {
            return off;
        }
        switch (token.trim().toUpperCase(Locale.ROOT)) {
            case "LIGHT":
            case "2":
                return light;
            case "BLINK":
            case "3":
                return blink;
            case "FAST_BLINK":
            case "4":
                return fastBlink;
            case "NO_CHANGE":
            case "F":
                return noChange;
            default:
                return off;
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

    // -------------------------------------------------------------------------
    // LinkBoxClientListener Implementation
    // -------------------------------------------------------------------------

    @Override
    public boolean prefersRichResponse() {
        return true;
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

        clientResponse_.send(ScriptValue.literal(command) + ","
                + ScriptValue.literal(response, RESPONSE_SCRIPT_MAX_LENGTH) + ","
                + ScriptValue.literal(gson_.toJson(jsonElement), RESPONSE_SCRIPT_MAX_LENGTH));
    }

    @Override
    public void responseLinkBoxClient(LinkBoxResponse response) {
        clientResponse_.send(ScriptValue.literal(response.getCommand()) + ","
                + ScriptValue.literal(response.getRawResponse(), RESPONSE_SCRIPT_MAX_LENGTH) + ","
                + ScriptValue.literal(response.toJson(), RESPONSE_SCRIPT_MAX_LENGTH));
    }

    @Override
    public void errorLinkBoxClient(int errorCode, String message) {
        lastError_ = message;
        clientError_.send(errorCode + "," + ScriptValue.literal(message));
    }

    // -------------------------------------------------------------------------
    // Plugin Lifecycle & Status
    // -------------------------------------------------------------------------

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

    public String lastError() {
        return lastError_;
    }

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
        info.addProperty("connectPort", linkBoxClient_.getConnectPort());
        info.addProperty("adminPort", linkBoxClient_.getAdminPort());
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

        public String lastResponse() {
            return LinkBoxClientPlugin.this.lastResponse();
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

        public Boolean setLinkBoxClientTimings(int connectCloseDelayMs, int ecoModeWaitMs) {
            return LinkBoxClientPlugin.this.setLinkBoxClientTimings(connectCloseDelayMs, ecoModeWaitMs);
        }

        public Boolean setLinkBoxClientPorts(int connectPort, int adminPort) {
            return LinkBoxClientPlugin.this.setLinkBoxClientPorts(connectPort, adminPort);
        }

        public Boolean openLinkBoxClient() {
            return LinkBoxClientPlugin.this.openLinkBoxClient();
        }

        public Boolean closeLinkBoxClient() {
            return LinkBoxClientPlugin.this.closeLinkBoxClient();
        }

        public Boolean reconnect() {
            return LinkBoxClientPlugin.this.reconnect();
        }

        public Boolean reconnect(boolean resetPorts) {
            return LinkBoxClientPlugin.this.reconnect(resetPorts);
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

        public Boolean initialConfig(boolean zeroRetry, boolean autoOffBatchDisplay) {
            return LinkBoxClientPlugin.this.initialConfig(zeroRetry, autoOffBatchDisplay);
        }

        public Boolean initAK() {
            return LinkBoxClientPlugin.this.initAK();
        }

        public Boolean forceInitAK() {
            return LinkBoxClientPlugin.this.forceInitAK();
        }

        public Boolean mnt() {
            return LinkBoxClientPlugin.this.mnt();
        }

        public Boolean mnt(int ch) {
            return LinkBoxClientPlugin.this.mnt(ch);
        }

        public Boolean mnt(String ch, boolean on) {
            return LinkBoxClientPlugin.this.mnt(ch, on);
        }

        public Boolean chkAK(int unit) {
            return LinkBoxClientPlugin.this.chkAK(unit);
        }

        public Boolean forceChkAK(int unit) {
            return LinkBoxClientPlugin.this.forceChkAK(unit);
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

        public Boolean set1AK(String addr, int normalByte, int ansByte, int keyByte, int speedByte, int canByte) {
            return LinkBoxClientPlugin.this.set1AK(addr, normalByte, ansByte, keyByte, speedByte, canByte);
        }

        public Boolean set2AK1(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK1(addr, dir, led, seg, buz);
        }

        public Boolean set2AK2(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK2(addr, dir, led, seg, buz);
        }

        public Boolean set2AK3(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK3(addr, dir, led, seg, buz);
        }

        public Boolean set2AK4(String addr, int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.set2AK4(addr, canRedisplay, canKey, ansKey);
        }

        public Boolean set2AK7(String addr, String view) {
            return LinkBoxClientPlugin.this.set2AK7(addr, view);
        }

        public Boolean set2AK9(String addr, String ledPattern) {
            return LinkBoxClientPlugin.this.set2AK9(addr, ledPattern);
        }

        public Boolean setM(String addr, String nmlDir, String nmlLed, String nmlSeg, String nmlBuz,
                String ansDir, String ansLed, String ansSeg, String ansBuz,
                String canDir, String canLed, String canSeg, String canBuz,
                int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.setM(addr, nmlDir, nmlLed, nmlSeg, nmlBuz,
                    ansDir, ansLed, ansSeg, ansBuz, canDir, canLed, canSeg, canBuz,
                    canRedisplay, canKey, ansKey);
        }

        public Boolean setAm1(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm1(addr, dir, led, seg, buz);
        }

        public Boolean setAm2(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm2(addr, dir, led, seg, buz);
        }

        public Boolean setAm3(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm3(addr, dir, led, seg, buz);
        }

        public Boolean setAm4(String addr, int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.setAm4(addr, canRedisplay, canKey, ansKey);
        }

        public Boolean setAm7(String addr, String view) {
            return LinkBoxClientPlugin.this.setAm7(addr, view);
        }

        public Boolean setAm9(String addr, String ledPattern) {
            return LinkBoxClientPlugin.this.setAm9(addr, ledPattern);
        }

        public Boolean lightAK(int accNum, String jsonElement) {
            return LinkBoxClientPlugin.this.lightAK(accNum, jsonElement);
        }

        public Boolean forceLightAK(int accNum, String jsonElement) {
            return LinkBoxClientPlugin.this.forceLightAK(accNum, jsonElement);
        }

        public Boolean setLightAK1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setLightAK1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean setL1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setL1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean demoAK(int unit, String view) {
            return LinkBoxClientPlugin.this.demoAK(unit, view);
        }

        public Boolean demoAK(String addr, String view) {
            return LinkBoxClientPlugin.this.demoAK(addr, view);
        }

        public Boolean clearAK(String jsonElement) {
            return LinkBoxClientPlugin.this.clearAK(jsonElement);
        }

        public Boolean clearAKByAcc(int accNum) {
            return LinkBoxClientPlugin.this.clearAKByAcc(accNum);
        }

        public Boolean bd(String addr, String text) {
            return LinkBoxClientPlugin.this.bd(addr, text);
        }

        public Boolean bdRaw(String addr, String hexBytes) {
            return LinkBoxClientPlugin.this.bdRaw(addr, hexBytes);
        }

        public Boolean lightAN(String addr, String text) {
            return LinkBoxClientPlugin.this.lightAN(addr, text);
        }

        public Boolean bayLamp(String addr, boolean on) {
            return LinkBoxClientPlugin.this.bayLamp(addr, on);
        }

        public Boolean dt(int unit) {
            return LinkBoxClientPlugin.this.dt(unit);
        }

        public Boolean openIF(String addr) {
            return LinkBoxClientPlugin.this.openIF(addr);
        }

        public Boolean closeIF(String addr) {
            return LinkBoxClientPlugin.this.closeIF(addr);
        }

        public Boolean watchIF(String addr, int interval) {
            return LinkBoxClientPlugin.this.watchIF(addr, interval);
        }

        public Boolean initIF(String addr, String hexData) {
            return LinkBoxClientPlugin.this.initIF(addr, hexData);
        }

        public Boolean getAK() {
            return LinkBoxClientPlugin.this.getAK();
        }

        public Boolean getAK(int unit) {
            return LinkBoxClientPlugin.this.getAK(unit);
        }

        public Boolean getAKByAcc(int accNum) {
            return LinkBoxClientPlugin.this.getAKByAcc(accNum);
        }

        public Boolean startDev(String jsonElement) {
            return LinkBoxClientPlugin.this.startDev(jsonElement);
        }

        public Boolean getDev() {
            return LinkBoxClientPlugin.this.getDev();
        }

        public Boolean getDev2() {
            return LinkBoxClientPlugin.this.getDev2();
        }

        public Boolean getNum() {
            return LinkBoxClientPlugin.this.getNum();
        }

        public Boolean getNum(String ch) {
            return LinkBoxClientPlugin.this.getNum(ch);
        }

        public Boolean lock(int unit) {
            return LinkBoxClientPlugin.this.lock(unit);
        }

        public Boolean lockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.lockAddresses(jsonElement);
        }

        public Boolean unLock(int unit) {
            return LinkBoxClientPlugin.this.unLock(unit);
        }

        public Boolean unLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.unLockAddresses(jsonElement);
        }

        public Boolean getLock(int unit) {
            return LinkBoxClientPlugin.this.getLock(unit);
        }

        public Boolean getLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.getLockAddresses(jsonElement);
        }

        public Boolean clearLock(int unit) {
            return LinkBoxClientPlugin.this.clearLock(unit);
        }

        public Boolean clearLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.clearLockAddresses(jsonElement);
        }

        public Boolean getErrorCode() {
            return LinkBoxClientPlugin.this.getErrorCode();
        }

        public Boolean clearErrorCode() {
            return LinkBoxClientPlugin.this.clearErrorCode();
        }

        public Boolean logControl(boolean enable) {
            return LinkBoxClientPlugin.this.logControl(enable);
        }

        public Boolean getDate() {
            return LinkBoxClientPlugin.this.getDate();
        }

        public Boolean setDate(int year, int month, int day) {
            return LinkBoxClientPlugin.this.setDate(year, month, day);
        }

        public Boolean getTime() {
            return LinkBoxClientPlugin.this.getTime();
        }

        public Boolean setTime(int hour, int minute, int second) {
            return LinkBoxClientPlugin.this.setTime(hour, minute, second);
        }

        public Boolean syncDateTime() {
            return LinkBoxClientPlugin.this.syncDateTime();
        }

        public Boolean setIPAddr(String address, String mask, String gateway) {
            return LinkBoxClientPlugin.this.setIPAddr(address, mask, gateway);
        }

        public Boolean resetIPAddr() {
            return LinkBoxClientPlugin.this.resetIPAddr();
        }

        public Boolean setHostAddr(String jsonElement) {
            return LinkBoxClientPlugin.this.setHostAddr(jsonElement);
        }

        public Boolean resetHostAddr() {
            return LinkBoxClientPlugin.this.resetHostAddr();
        }

        public Boolean reboot() {
            return LinkBoxClientPlugin.this.reboot();
        }

        public Boolean sendRawCommand(String command, String frame) {
            return LinkBoxClientPlugin.this.sendRawCommand(command, frame);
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

        public String lastResponse() {
            return LinkBoxClientPlugin.this.lastResponse();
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

        public Boolean setLinkBoxClientTimings(int connectCloseDelayMs, int ecoModeWaitMs) {
            return LinkBoxClientPlugin.this.setLinkBoxClientTimings(connectCloseDelayMs, ecoModeWaitMs);
        }

        public Boolean setLinkBoxClientPorts(int connectPort, int adminPort) {
            return LinkBoxClientPlugin.this.setLinkBoxClientPorts(connectPort, adminPort);
        }

        public Boolean openLinkBoxClient() {
            return LinkBoxClientPlugin.this.openLinkBoxClient();
        }

        public Boolean closeLinkBoxClient() {
            return LinkBoxClientPlugin.this.closeLinkBoxClient();
        }

        public Boolean reconnect() {
            return LinkBoxClientPlugin.this.reconnect();
        }

        public Boolean reconnect(boolean resetPorts) {
            return LinkBoxClientPlugin.this.reconnect(resetPorts);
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

        public Boolean initialConfig(boolean zeroRetry, boolean autoOffBatchDisplay) {
            return LinkBoxClientPlugin.this.initialConfig(zeroRetry, autoOffBatchDisplay);
        }

        public Boolean initAK() {
            return LinkBoxClientPlugin.this.initAK();
        }

        public Boolean forceInitAK() {
            return LinkBoxClientPlugin.this.forceInitAK();
        }

        public Boolean mnt() {
            return LinkBoxClientPlugin.this.mnt();
        }

        public Boolean mnt(int ch) {
            return LinkBoxClientPlugin.this.mnt(ch);
        }

        public Boolean mnt(String ch, boolean on) {
            return LinkBoxClientPlugin.this.mnt(ch, on);
        }

        public Boolean chkAK(int unit) {
            return LinkBoxClientPlugin.this.chkAK(unit);
        }

        public Boolean forceChkAK(int unit) {
            return LinkBoxClientPlugin.this.forceChkAK(unit);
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

        public Boolean set1AK(String addr, int normalByte, int ansByte, int keyByte, int speedByte, int canByte) {
            return LinkBoxClientPlugin.this.set1AK(addr, normalByte, ansByte, keyByte, speedByte, canByte);
        }

        public Boolean set2AK1(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK1(addr, dir, led, seg, buz);
        }

        public Boolean set2AK2(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK2(addr, dir, led, seg, buz);
        }

        public Boolean set2AK3(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.set2AK3(addr, dir, led, seg, buz);
        }

        public Boolean set2AK4(String addr, int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.set2AK4(addr, canRedisplay, canKey, ansKey);
        }

        public Boolean set2AK7(String addr, String view) {
            return LinkBoxClientPlugin.this.set2AK7(addr, view);
        }

        public Boolean set2AK9(String addr, String ledPattern) {
            return LinkBoxClientPlugin.this.set2AK9(addr, ledPattern);
        }

        public Boolean setM(String addr, String nmlDir, String nmlLed, String nmlSeg, String nmlBuz,
                String ansDir, String ansLed, String ansSeg, String ansBuz,
                String canDir, String canLed, String canSeg, String canBuz,
                int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.setM(addr, nmlDir, nmlLed, nmlSeg, nmlBuz,
                    ansDir, ansLed, ansSeg, ansBuz, canDir, canLed, canSeg, canBuz,
                    canRedisplay, canKey, ansKey);
        }

        public Boolean setAm1(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm1(addr, dir, led, seg, buz);
        }

        public Boolean setAm2(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm2(addr, dir, led, seg, buz);
        }

        public Boolean setAm3(String addr, String dir, String led, String seg, String buz) {
            return LinkBoxClientPlugin.this.setAm3(addr, dir, led, seg, buz);
        }

        public Boolean setAm4(String addr, int canRedisplay, int canKey, int ansKey) {
            return LinkBoxClientPlugin.this.setAm4(addr, canRedisplay, canKey, ansKey);
        }

        public Boolean setAm7(String addr, String view) {
            return LinkBoxClientPlugin.this.setAm7(addr, view);
        }

        public Boolean setAm9(String addr, String ledPattern) {
            return LinkBoxClientPlugin.this.setAm9(addr, ledPattern);
        }

        public Boolean lightAK(int accNum, String jsonElement) {
            return LinkBoxClientPlugin.this.lightAK(accNum, jsonElement);
        }

        public Boolean forceLightAK(int accNum, String jsonElement) {
            return LinkBoxClientPlugin.this.forceLightAK(accNum, jsonElement);
        }

        public Boolean setLightAK1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setLightAK1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean setL1(int accNum, String normalDirection, String normalLed, String normalSeg,
                String normalBuz, String answerDirection, String answerLed, String answerSeg,
                String answerBuz, String jsonElement) {
            return LinkBoxClientPlugin.this.setL1(accNum, normalDirection, normalLed, normalSeg, normalBuz,
                    answerDirection, answerLed, answerSeg, answerBuz, jsonElement);
        }

        public Boolean demoAK(int unit, String view) {
            return LinkBoxClientPlugin.this.demoAK(unit, view);
        }

        public Boolean demoAK(String addr, String view) {
            return LinkBoxClientPlugin.this.demoAK(addr, view);
        }

        public Boolean clearAK(String jsonElement) {
            return LinkBoxClientPlugin.this.clearAK(jsonElement);
        }

        public Boolean clearAKByAcc(int accNum) {
            return LinkBoxClientPlugin.this.clearAKByAcc(accNum);
        }

        public Boolean bd(String addr, String text) {
            return LinkBoxClientPlugin.this.bd(addr, text);
        }

        public Boolean bdRaw(String addr, String hexBytes) {
            return LinkBoxClientPlugin.this.bdRaw(addr, hexBytes);
        }

        public Boolean lightAN(String addr, String text) {
            return LinkBoxClientPlugin.this.lightAN(addr, text);
        }

        public Boolean bayLamp(String addr, boolean on) {
            return LinkBoxClientPlugin.this.bayLamp(addr, on);
        }

        public Boolean dt(int unit) {
            return LinkBoxClientPlugin.this.dt(unit);
        }

        public Boolean openIF(String addr) {
            return LinkBoxClientPlugin.this.openIF(addr);
        }

        public Boolean closeIF(String addr) {
            return LinkBoxClientPlugin.this.closeIF(addr);
        }

        public Boolean watchIF(String addr, int interval) {
            return LinkBoxClientPlugin.this.watchIF(addr, interval);
        }

        public Boolean initIF(String addr, String hexData) {
            return LinkBoxClientPlugin.this.initIF(addr, hexData);
        }

        public Boolean getAK() {
            return LinkBoxClientPlugin.this.getAK();
        }

        public Boolean getAK(int unit) {
            return LinkBoxClientPlugin.this.getAK(unit);
        }

        public Boolean getAKByAcc(int accNum) {
            return LinkBoxClientPlugin.this.getAKByAcc(accNum);
        }

        public Boolean startDev(String jsonElement) {
            return LinkBoxClientPlugin.this.startDev(jsonElement);
        }

        public Boolean getDev() {
            return LinkBoxClientPlugin.this.getDev();
        }

        public Boolean getDev2() {
            return LinkBoxClientPlugin.this.getDev2();
        }

        public Boolean getNum() {
            return LinkBoxClientPlugin.this.getNum();
        }

        public Boolean getNum(String ch) {
            return LinkBoxClientPlugin.this.getNum(ch);
        }

        public Boolean lock(int unit) {
            return LinkBoxClientPlugin.this.lock(unit);
        }

        public Boolean lockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.lockAddresses(jsonElement);
        }

        public Boolean unLock(int unit) {
            return LinkBoxClientPlugin.this.unLock(unit);
        }

        public Boolean unLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.unLockAddresses(jsonElement);
        }

        public Boolean getLock(int unit) {
            return LinkBoxClientPlugin.this.getLock(unit);
        }

        public Boolean getLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.getLockAddresses(jsonElement);
        }

        public Boolean clearLock(int unit) {
            return LinkBoxClientPlugin.this.clearLock(unit);
        }

        public Boolean clearLockAddresses(String jsonElement) {
            return LinkBoxClientPlugin.this.clearLockAddresses(jsonElement);
        }

        public Boolean getErrorCode() {
            return LinkBoxClientPlugin.this.getErrorCode();
        }

        public Boolean clearErrorCode() {
            return LinkBoxClientPlugin.this.clearErrorCode();
        }

        public Boolean logControl(boolean enable) {
            return LinkBoxClientPlugin.this.logControl(enable);
        }

        public Boolean getDate() {
            return LinkBoxClientPlugin.this.getDate();
        }

        public Boolean setDate(int year, int month, int day) {
            return LinkBoxClientPlugin.this.setDate(year, month, day);
        }

        public Boolean getTime() {
            return LinkBoxClientPlugin.this.getTime();
        }

        public Boolean setTime(int hour, int minute, int second) {
            return LinkBoxClientPlugin.this.setTime(hour, minute, second);
        }

        public Boolean syncDateTime() {
            return LinkBoxClientPlugin.this.syncDateTime();
        }

        public Boolean setIPAddr(String address, String mask, String gateway) {
            return LinkBoxClientPlugin.this.setIPAddr(address, mask, gateway);
        }

        public Boolean resetIPAddr() {
            return LinkBoxClientPlugin.this.resetIPAddr();
        }

        public Boolean setHostAddr(String jsonElement) {
            return LinkBoxClientPlugin.this.setHostAddr(jsonElement);
        }

        public Boolean resetHostAddr() {
            return LinkBoxClientPlugin.this.resetHostAddr();
        }

        public Boolean reboot() {
            return LinkBoxClientPlugin.this.reboot();
        }

        public Boolean sendRawCommand(String command, String frame) {
            return LinkBoxClientPlugin.this.sendRawCommand(command, frame);
        }

        public void close() {
            LinkBoxClientPlugin.this.closeSelf();
        }
    }
}
