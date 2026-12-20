package ken.mizoguch.webviewer.capai.common;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.event.EventListenerList;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;

/**
 * TCP protocol client implementing the Link Box III command set.
 *
 * @author mizoguch-ken
 */
public final class LinkBoxClient {

    private static final int MAX_RESPONSE_LENGTH = 65536;
    private static final long DEFAULT_GET_NUM_TIMEOUT_MS = 600_000L;
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(LinkBoxClient.class);

    private final EventListenerList eventListenerList_;
    private final Object connectionLock_ = new Object();

    private volatile InetAddress serverAddress_;
    private Socket socket_;
    private InputStream inputStream_;
    private OutputStream outputStream_;

    private volatile int connectPort_ = LinkBoxProtocol.DEFAULT_CONNECT_PORT;
    private volatile int adminPort_ = LinkBoxProtocol.DEFAULT_ADMIN_PORT;
    private volatile int clientPort_;
    private volatile int clientTimeout_;
    private volatile int connectCloseDelayMs_ = 1000;
    private volatile int ecoModeWaitMs_ = 3000;
    private volatile int initWaitMs_ = 100;
    private volatile int rebootWaitMs_ = 5000;
    private volatile long getNumTimeoutMs_ = DEFAULT_GET_NUM_TIMEOUT_MS;
    private volatile LinkBoxResponse lastResponse_;

    private volatile boolean isRunning_;
    private volatile boolean stopping_;

    /**
     * Creates a new disconnected {@code LinkBoxClient}.
     */
    public LinkBoxClient() {
        eventListenerList_ = new EventListenerList();
        serverAddress_ = null;
        isRunning_ = false;
    }

    /**
     * Registers a listener if not already registered.
     *
     * @param listener listener instance
     */
    public void addLinkBoxClientListener(LinkBoxClientListener listener) {
        boolean isListener = false;
        for (LinkBoxClientListener lbsl : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            if (lbsl == listener) {
                isListener = true;
                break;
            }
        }
        if (!isListener) {
            eventListenerList_.add(LinkBoxClientListener.class, listener);
        }
    }

    /**
     * Removes a previously registered listener.
     *
     * @param listener listener instance
     */
    public void removeLinkBoxClientListener(LinkBoxClientListener listener) {
        eventListenerList_.remove(LinkBoxClientListener.class, listener);
    }

    /**
     * @return {@code true} when connected to the work-order port
     */
    public boolean isRunning() {
        return isRunning_;
    }

    /**
     * @param address Link Box server address
     * @return {@code true}
     */
    public boolean setServerAddress(InetAddress address) {
        serverAddress_ = address;
        return true;
    }

    /**
     * @param address Link Box hostname or IP string
     * @return {@code true} when resolved, {@code false} on {@link UnknownHostException}
     */
    public boolean setServerAddress(String address) {
        try {
            serverAddress_ = InetAddress.getByName(address);
            return true;
        } catch (UnknownHostException ex) {
            exceptionCaught(ex);
        }
        return false;
    }

    /**
     * @param address1 IPv4 octet 1
     * @param address2 IPv4 octet 2
     * @param address3 IPv4 octet 3
     * @param address4 IPv4 octet 4
     * @return {@code true} when accepted
     */
    public boolean setServerAddress(byte address1, byte address2, byte address3, byte address4) {
        try {
            serverAddress_ = InetAddress.getByAddress(new byte[] { address1, address2, address3, address4 });
            return true;
        } catch (UnknownHostException ex) {
            exceptionCaught(ex);
        }
        return false;
    }

    /**
     * @return configured server IP address string, or {@code null} when unset
     */
    public String getServerAddress() {
        InetAddress address = serverAddress_;
        return (address == null) ? null : address.getHostAddress();
    }

    /**
     * @return negotiated work-order TCP port
     */
    public int getConnectionPort() {
        return clientPort_;
    }

    /**
     * @param port work-order TCP port
     */
    public void setConnectionPort(int port) {
        clientPort_ = port;
    }

    /**
     * @return handshake Connect TCP port (default {@code 50001})
     */
    public int getConnectPort() {
        return connectPort_;
    }

    /**
     * @param port handshake Connect TCP port ({@code 1..65535})
     */
    public void setConnectPort(int port) {
        if ((port >= 1) && (port <= 65535)) {
            connectPort_ = port;
        }
    }

    /**
     * @return port-administration TCP port (default {@code 50099})
     */
    public int getAdminPort() {
        return adminPort_;
    }

    /**
     * @param port port-administration TCP port ({@code 1..65535})
     */
    public void setAdminPort(int port) {
        if ((port >= 1) && (port <= 65535)) {
            adminPort_ = port;
        }
    }

    /**
     * @return configured socket read timeout in milliseconds
     */
    public int getTimeout() {
        return clientTimeout_;
    }

    /**
     * @param timeout socket read timeout in milliseconds ({@code 0} = infinite)
     */
    public void setTimeout(int timeout) {
        clientTimeout_ = timeout;
    }

    /**
     * @return post-Connect close delay in milliseconds (default {@code 1000})
     */
    public int getConnectCloseDelayMs() {
        return connectCloseDelayMs_;
    }

    /**
     * @param delayMs post-Connect close delay in milliseconds (&gt;= 0)
     */
    public void setConnectCloseDelayMs(int delayMs) {
        if (delayMs >= 0) {
            connectCloseDelayMs_ = delayMs;
        }
    }

    /**
     * @return eco-mode wake wait after connecting the work-order port in milliseconds (default {@code 3000})
     */
    public int getEcoModeWaitMs() {
        return ecoModeWaitMs_;
    }

    /**
     * @param waitMs eco-mode wake wait in milliseconds (&gt;= 0)
     */
    public void setEcoModeWaitMs(int waitMs) {
        if (waitMs >= 0) {
            ecoModeWaitMs_ = waitMs;
        }
    }

    /**
     * @return post-InitAK wait in milliseconds (default {@code 100})
     */
    public int getInitWaitMs() {
        return initWaitMs_;
    }

    /**
     * @param waitMs post-InitAK wait in milliseconds (&gt;= 0)
     */
    public void setInitWaitMs(int waitMs) {
        if (waitMs >= 0) {
            initWaitMs_ = waitMs;
        }
    }

    /**
     * @return post-Reboot wait in milliseconds (default {@code 5000})
     */
    public int getRebootWaitMs() {
        return rebootWaitMs_;
    }

    /**
     * @param waitMs post-Reboot wait in milliseconds (&gt;= 0)
     */
    public void setRebootWaitMs(int waitMs) {
        if (waitMs >= 0) {
            rebootWaitMs_ = waitMs;
        }
    }

    /**
     * @return extra read timeout applied to {@code GetNum} in milliseconds (default {@code 600000})
     */
    public long getGetNumTimeoutMs() {
        return getNumTimeoutMs_;
    }

    /**
     * @param timeoutMs extra read timeout for {@code GetNum} in milliseconds (&gt;= 0)
     */
    public void setGetNumTimeoutMs(long timeoutMs) {
        if (timeoutMs >= 0L) {
            getNumTimeoutMs_ = timeoutMs;
        }
    }

    /**
     * @return most recently parsed response, or {@code null} if none has been received
     */
    public LinkBoxResponse getLastResponse() {
        return lastResponse_;
    }

    // -------------------------------------------------------------------------
    // Port Administration Commands (Port 50099)
    // -------------------------------------------------------------------------

    /**
     * Force-resets all communication ports on the Link Box III.
     *
     * @return {@code true} on success
     */
    public boolean cmdPortClose() {
        return cmdPortClose(0);
    }

    /**
     * Force-resets a specific port (when {@code port > 50000}) or all ports.
     *
     * @param port port number (e.g. {@code 50011..50014}), or {@code <= 50000} for all ports
     * @return {@code true} on success
     */
    public boolean cmdPortClose(int port) {
        String request = (port > 50000) ? ("PortClose" + port) : "PortClose";
        boolean closed = sendAdminCommand("PortClose", request, 5000L + clientTimeout_);
        if (closed && isRunning_ && ((port <= 50000) || (port == clientPort_))) {
            tearDownWorkSession();
        }
        return closed;
    }

    /**
     * Retrieves connection information for the specified Link Box III port.
     *
     * @param port port number ({@code 50011..50014})
     * @return {@code true} on success
     */
    public boolean cmdGetPortInfo(int port) {
        return sendAdminCommand("GetPortInfo", "GetPortInfo" + port, clientTimeout_);
    }

    private boolean sendAdminCommand(String command, String request, long timeout) {
        InetAddress address = serverAddress_;
        if (address == null) {
            reportMissingAddress();
            return false;
        }
        boolean result = false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, adminPort_), 5000);
            socket.setTcpNoDelay(true);
            try (InputStream in = new BufferedInputStream(socket.getInputStream());
                    OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {
                result = checkErrorCode(sendRequest(command, asciiBytes(request), request,
                        timeout, 0, socket, in, out, false));
            }
        } catch (IOException ex) {
            exceptionCaught(ex);
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // Connection & Session Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Requests a work-order port from the Link Box III handshake port.
     *
     * @return {@code true} when a port was assigned
     */
    public boolean cmdConnect() {
        InetAddress address = serverAddress_;
        if (address == null) {
            reportMissingAddress();
            return false;
        }
        clientPort_ = 0;
        boolean result = false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, connectPort_), 30000);
            socket.setTcpNoDelay(true);
            try (InputStream in = new BufferedInputStream(socket.getInputStream())) {
                result = checkErrorCode(sendRequest("Connect", null, null,
                        clientTimeout_, connectCloseDelayMs_, socket, in, null, false));
            }
        } catch (IOException ex) {
            exceptionCaught(ex);
        }
        return result;
    }

    /**
     * Sends {@code Disconnect} on the active work-order socket.
     *
     * @return {@code true} on success
     */
    public boolean cmdDisconnect() {
        return checkErrorCode(sendAsciiOnConnection("Disconnect", "Disconnect", clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Initial Config, Initialization, Maintenance & Diagnostics
    // -------------------------------------------------------------------------

    /**
     * Sends the {@code @} initial configuration command and retrieves firmware version.
     *
     * @param zeroRetry {@code true} for 0 internal retries, {@code false} for default 5 retries
     * @param autoOffBatchDisplay {@code true} to auto-off batch display, {@code false} for cap light (default)
     * @return {@code true} on success
     */
    public boolean cmdInitialConfig(boolean zeroRetry, boolean autoOffBatchDisplay) {
        String request = "@" + (zeroRetry ? "1" : "0") + "00" + (autoOffBatchDisplay ? "1" : "0") + "0";
        return checkErrorCode(sendAsciiOnConnection("@", request, clientTimeout_, 0));
    }

    /**
     * Initializes all connected devices ({@code InitAK}).
     *
     * @return {@code true} on success
     */
    public boolean cmdInitAK() {
        return checkErrorCode(sendAsciiOnConnection("InitAK", "InitAK", 100L + clientTimeout_, initWaitMs_));
    }

    /**
     * Force-initializes all connected devices ignoring locks and auto-response mode ({@code #InitAK}).
     *
     * @return {@code true} on success
     */
    public boolean cmdForceInitAK() {
        return checkErrorCode(sendAsciiOnConnection("#InitAK", "#InitAK", 100L + clientTimeout_, initWaitMs_));
    }

    /**
     * Enters maintenance mode on all channels ({@code Mnt}).
     *
     * @return {@code true} on success
     */
    public boolean cmdMnt() {
        return checkErrorCode(sendAsciiOnConnection("Mnt", "Mnt", clientTimeout_, 0));
    }

    /**
     * Enters maintenance mode on the specified channel (or all channels when {@code ch == 0}).
     *
     * @param ch channel ({@code 0..7})
     * @return {@code true} on success
     */
    public boolean cmdMnt(int ch) {
        if (ch == 0) {
            return cmdMnt();
        }
        return cmdMnt(ch, true);
    }

    /**
     * Controls maintenance mode for a numeric channel ({@code 0..7}).
     *
     * @param ch channel ({@code 0..7})
     * @param on {@code true} to turn on, {@code false} to turn off
     * @return {@code true} on success
     */
    public boolean cmdMnt(int ch, boolean on) {
        if ((ch < 0) || (ch > 7)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return cmdMnt(Integer.toString(ch), on);
    }

    /**
     * Controls maintenance mode for a logical channel ({@code "0".."7"} or {@code "F"}).
     *
     * @param ch channel code
     * @param on {@code true} to turn on, {@code false} to turn off
     * @return {@code true} on success
     */
    public boolean cmdMnt(String ch, boolean on) {
        String validCh = LinkBoxProtocol.validateChannel(ch, true);
        if (validCh == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("Mnt", "Mnt" + validCh + (on ? "1" : "0"), clientTimeout_, 0));
    }

    /**
     * Queries an Answer-Kit unit status ({@code ChkAK}).
     *
     * @param unit unit address ({@code 0..7999})
     * @return {@code true} on success
     */
    public boolean cmdChkAK(int unit) {
        if ((unit < 0) || (unit > 7999)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("ChkAK", "ChkAK" + String.format("%04d", unit), clientTimeout_, 0));
    }

    /**
     * Force-queries an Answer-Kit unit status ignoring exclusive locks ({@code #ChkAK}).
     *
     * @param unit unit address ({@code 0..7999})
     * @return {@code true} on success
     */
    public boolean cmdForceChkAK(int unit) {
        if ((unit < 0) || (unit > 7999)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("#ChkAK", "#ChkAK" + String.format("%04d", unit), clientTimeout_, 0));
    }

    /**
     * Assigns an address to the unit whose ANS key is currently held ({@code AddrAK}).
     *
     * @param unit target address ({@code 0..9999})
     * @return {@code true} on success
     */
    public boolean cmdAddrAK(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if (formatted == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("AddrAK", "AddrAK" + formatted, clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Auto-Response Mode
    // -------------------------------------------------------------------------

    /**
     * Enables automatic event-driven response mode ({@code SetAutoATT}).
     *
     * @return {@code true} on success
     */
    public boolean cmdSetAutoATT() {
        return checkErrorCode(sendAsciiOnConnection("SetAutoATT", "SetAutoATT", clientTimeout_, 0));
    }

    /**
     * Disables automatic event-driven response mode ({@code ClearAutoATT}).
     *
     * @return {@code true} on success
     */
    public boolean cmdClearAutoATT() {
        return checkErrorCode(sendAsciiOnConnection("ClearAutoATT", "ClearAutoATT", clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Operating Mode — Binary Commands
    // -------------------------------------------------------------------------

    /**
     * Sends the binary batch operating mode command ({@code Set1AK}).
     * Rejects any parameter byte equal to {@code 0x0D}.
     *
     * @param addr 4-char address (wildcards allowed, {@code 0000..9999})
     * @param normalByte normal display byte
     * @param ansByte post-ANS display byte
     * @param keyByte ANS/CAN key configuration byte
     * @param speedByte blink speed byte
     * @param canByte post-CAN display byte
     * @return {@code true} on success
     */
    public boolean cmdSet1AK(String addr, int normalByte, int ansByte, int keyByte, int speedByte, int canByte) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        if ((validAddr == null) || !validBinaryByte(normalByte) || !validBinaryByte(ansByte)
                || !validBinaryByte(keyByte) || !validBinaryByte(speedByte) || !validBinaryByte(canByte)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(16);
        writeAscii(frame, "Set1AK" + validAddr);
        frame.write(normalByte);
        frame.write(ansByte);
        frame.write(keyByte);
        frame.write(speedByte);
        frame.write(canByte);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("Set1AK", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    public boolean cmdSet2AK1(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendBinaryModeCommand("Set2AK1", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSet2AK1(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSet2AK1(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    public boolean cmdSet2AK2(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendBinaryModeCommand("Set2AK2", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSet2AK2(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSet2AK2(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    public boolean cmdSet2AK3(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendBinaryModeCommand("Set2AK3", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSet2AK3(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSet2AK3(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    private boolean sendBinaryModeCommand(String command, String addr, LinkBoxEnums dir, LinkBoxEnums ledR,
            LinkBoxEnums ledG, LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        byte[] mode = LinkBoxProtocol.encodeBinaryMode3(dir, ledR, ledG, ledB, seg, buz);
        if ((validAddr == null) || (mode == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(15);
        writeAscii(frame, command + validAddr);
        frame.write(mode, 0, mode.length);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection(command, bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    /**
     * Sets ANS/CAN key configuration in binary ({@code Set2AK4}).
     */
    public boolean cmdSet2AK4(String addr, int canRedisplay, int canKey, int ansKey) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        int keyByte = LinkBoxProtocol.encodeKeyByte(canRedisplay, canKey, ansKey);
        if ((validAddr == null) || (keyByte < 0)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(13);
        writeAscii(frame, "Set2AK4" + validAddr);
        frame.write(keyByte);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("Set2AK4", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    /**
     * Sets the post-CAN display text ({@code Set2AK7}).
     */
    public boolean cmdSet2AK7(String addr, String view) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        String formattedView = LinkBoxProtocol.formatView5(view);
        if ((validAddr == null) || (formattedView == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("Set2AK7", "Set2AK7" + validAddr + formattedView,
                clientTimeout_, 0));
    }

    /**
     * Sets the 9-digit per-state LED pattern ({@code Set2AK9}).
     */
    public boolean cmdSet2AK9(String addr, String ledPattern9) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        if ((validAddr == null) || !LinkBoxProtocol.validateSet2AK9Pattern(ledPattern9)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("Set2AK9", "Set2AK9" + validAddr + ledPattern9,
                clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Operating Mode — ASCII Commands
    // -------------------------------------------------------------------------

    /**
     * Sends the ASCII batch operating mode command with independent RGB LEDs ({@code SetM}).
     */
    public boolean cmdSetM(String addr,
            LinkBoxEnums nmlDir, LinkBoxEnums nmlLedR, LinkBoxEnums nmlLedG, LinkBoxEnums nmlLedB,
            LinkBoxEnums nmlSeg, LinkBoxEnums nmlBuz,
            LinkBoxEnums ansDir, LinkBoxEnums ansLedR, LinkBoxEnums ansLedG, LinkBoxEnums ansLedB,
            LinkBoxEnums ansSeg, LinkBoxEnums ansBuz,
            LinkBoxEnums canDir, LinkBoxEnums canLedR, LinkBoxEnums canLedG, LinkBoxEnums canLedB,
            LinkBoxEnums canSeg, LinkBoxEnums canBuz,
            int canRedisplay, int canKey, int ansKey) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        String nml = LinkBoxProtocol.encodeAsciiMode6(nmlDir, nmlLedR, nmlLedG, nmlLedB, nmlSeg, nmlBuz);
        String ans = LinkBoxProtocol.encodeAsciiMode6(ansDir, ansLedR, ansLedG, ansLedB, ansSeg, ansBuz);
        String can = LinkBoxProtocol.encodeAsciiMode6(canDir, canLedR, canLedG, canLedB, canSeg, canBuz);
        String key = LinkBoxProtocol.encodeKeyAscii8(canRedisplay, canKey, ansKey);
        if ((validAddr == null) || (nml == null) || (ans == null) || (can == null) || (key == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        String request = "SetM" + validAddr + nml + ans + can + key;
        return checkErrorCode(sendAsciiOnConnection("SetM", request, clientTimeout_, 0));
    }

    /**
     * Sends the ASCII batch operating mode command with composite LED enums ({@code SetM}).
     */
    public boolean cmdSetM(String addr,
            LinkBoxEnums nmlDir, LinkBoxEnums nmlLed, LinkBoxEnums nmlSeg, LinkBoxEnums nmlBuz,
            LinkBoxEnums ansDir, LinkBoxEnums ansLed, LinkBoxEnums ansSeg, LinkBoxEnums ansBuz,
            LinkBoxEnums canDir, LinkBoxEnums canLed, LinkBoxEnums canSeg, LinkBoxEnums canBuz,
            int canRedisplay, int canKey, int ansKey) {
        LinkBoxEnums[] nmlRgb = LinkBoxProtocol.ledToRgb(nmlLed);
        LinkBoxEnums[] ansRgb = LinkBoxProtocol.ledToRgb(ansLed);
        LinkBoxEnums[] canRgb = LinkBoxProtocol.ledToRgb(canLed);
        return cmdSetM(addr,
                nmlDir, nmlRgb[0], nmlRgb[1], nmlRgb[2], nmlSeg, nmlBuz,
                ansDir, ansRgb[0], ansRgb[1], ansRgb[2], ansSeg, ansBuz,
                canDir, canRgb[0], canRgb[1], canRgb[2], canSeg, canBuz,
                canRedisplay, canKey, ansKey);
    }

    public boolean cmdSetAm1(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendAsciiModeCommand("SetAm1", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSetAm1(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSetAm1(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    public boolean cmdSetAm2(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendAsciiModeCommand("SetAm2", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSetAm2(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSetAm2(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    public boolean cmdSetAm3(String addr, LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        return sendAsciiModeCommand("SetAm3", addr, dir, ledR, ledG, ledB, seg, buz);
    }

    public boolean cmdSetAm3(String addr, LinkBoxEnums dir, LinkBoxEnums led, LinkBoxEnums seg, LinkBoxEnums buz) {
        LinkBoxEnums[] rgb = LinkBoxProtocol.ledToRgb(led);
        return cmdSetAm3(addr, dir, rgb[0], rgb[1], rgb[2], seg, buz);
    }

    private boolean sendAsciiModeCommand(String command, String addr, LinkBoxEnums dir, LinkBoxEnums ledR,
            LinkBoxEnums ledG, LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        String mode = LinkBoxProtocol.encodeAsciiMode6(dir, ledR, ledG, ledB, seg, buz);
        if ((validAddr == null) || (mode == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection(command, command + validAddr + mode, clientTimeout_, 0));
    }

    /**
     * Sets ANS/CAN key configuration in ASCII ({@code SetAm4}).
     */
    public boolean cmdSetAm4(String addr, int canRedisplay, int canKey, int ansKey) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        String key = LinkBoxProtocol.encodeKeyAscii8(canRedisplay, canKey, ansKey);
        if ((validAddr == null) || (key == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("SetAm4", "SetAm4" + validAddr + key, clientTimeout_, 0));
    }

    /**
     * Sets the post-CAN display text in ASCII ({@code SetAm7}).
     */
    public boolean cmdSetAm7(String addr, String view) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        String formattedView = LinkBoxProtocol.formatView5(view);
        if ((validAddr == null) || (formattedView == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("SetAm7", "SetAm7" + validAddr + formattedView,
                clientTimeout_, 0));
    }

    /**
     * Sets the 9-digit per-state LED pattern in ASCII ({@code SetAm9}).
     */
    public boolean cmdSetAm9(String addr, String ledPattern9) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 0, 9999);
        if ((validAddr == null) || !LinkBoxProtocol.validateSet2AK9Pattern(ledPattern9)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("SetAm9", "SetAm9" + validAddr + ledPattern9,
                clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Work Order & Display Commands
    // -------------------------------------------------------------------------

    /**
     * Sends a work order to a single unit ({@code LightAK}).
     */
    public boolean cmdLightAK(int accNumber, int unit, String view) {
        return sendLightCommand("LightAK", accNumber, List.of(unit), List.of(view == null ? "" : view), view == null);
    }

    /**
     * Sends a work order to up to 128 units ({@code LightAK}).
     */
    public boolean cmdLightAK(int accNumber, List<Integer> units, List<String> views) {
        return sendLightCommand("LightAK", accNumber, units, views, false);
    }

    /**
     * Sends a work order without option-device control to a single unit ({@code #LightAK}).
     */
    public boolean cmdForceLightAK(int accNumber, int unit, String view) {
        return sendLightCommand("#LightAK", accNumber, List.of(unit), List.of(view == null ? "" : view), view == null);
    }

    /**
     * Sends a work order without option-device control to up to 128 units ({@code #LightAK}).
     */
    public boolean cmdForceLightAK(int accNumber, List<Integer> units, List<String> views) {
        return sendLightCommand("#LightAK", accNumber, units, views, false);
    }

    private boolean sendLightCommand(String command, int accNumber, List<Integer> units, List<String> views,
            boolean nullView) {
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        if (nullView || (acc == null) || (units == null) || (views == null)
                || units.isEmpty() || (units.size() != views.size())
                || (units.size() > LinkBoxProtocol.MAX_WORK_ORDER_ITEMS)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        StringBuilder request = new StringBuilder();
        request.append(command).append(acc);
        for (int i = 0; i < units.size(); i++) {
            Integer unit = units.get(i);
            String formattedView = LinkBoxProtocol.formatView5(views.get(i));
            if ((unit == null) || (unit < 1) || (unit > 8199) || (formattedView == null)) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            request.append(String.format("%04d", unit)).append(formattedView);
        }
        return checkErrorCode(sendAsciiOnConnection(command, request.toString(), clientTimeout_, 0));
    }

    /**
     * Sends a binary-mode work order to a single unit ({@code SetLightAK1}).
     */
    public boolean cmdSetLightAK1(
            int accNumber,
            LinkBoxEnums normalDirection,
            LinkBoxEnums normalLedR, LinkBoxEnums normalLedG, LinkBoxEnums normalLedB,
            LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection,
            LinkBoxEnums answerLedR, LinkBoxEnums answerLedG, LinkBoxEnums answerLedB,
            LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            int unit, String view) {
        if (view == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return cmdSetLightAK1(accNumber,
                normalDirection, normalLedR, normalLedG, normalLedB, normalSeg, normalBuz,
                answerDirection, answerLedR, answerLedG, answerLedB, answerSeg, answerBuz,
                List.of(unit), List.of(view));
    }

    /**
     * Sends a binary-mode work order to up to 128 units ({@code SetLightAK1}).
     */
    public boolean cmdSetLightAK1(
            int accNumber,
            LinkBoxEnums normalDirection,
            LinkBoxEnums normalLedR, LinkBoxEnums normalLedG, LinkBoxEnums normalLedB,
            LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection,
            LinkBoxEnums answerLedR, LinkBoxEnums answerLedG, LinkBoxEnums answerLedB,
            LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            List<Integer> units, List<String> views) {
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        byte[] nmlMode = LinkBoxProtocol.encodeBinaryMode3(normalDirection, normalLedR, normalLedG, normalLedB,
                normalSeg, normalBuz);
        byte[] ansMode = LinkBoxProtocol.encodeBinaryMode3(answerDirection, answerLedR, answerLedG, answerLedB,
                answerSeg, answerBuz);
        if ((acc == null) || (nmlMode == null) || (ansMode == null) || (units == null) || (views == null)
                || units.isEmpty() || (units.size() != views.size())
                || (units.size() > LinkBoxProtocol.MAX_WORK_ORDER_ITEMS)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(32 + units.size() * 9);
        writeAscii(frame, "SetLightAK1" + acc);
        frame.write(nmlMode, 0, nmlMode.length);
        frame.write(ansMode, 0, ansMode.length);
        for (int i = 0; i < units.size(); i++) {
            Integer unit = units.get(i);
            String formattedView = LinkBoxProtocol.formatView5(views.get(i));
            if ((unit == null) || (unit < 1) || (unit > 8199) || (formattedView == null)) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            writeAscii(frame, String.format("%04d", unit) + formattedView);
        }
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("SetLightAK1", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    public boolean cmdSetLightAK1(
            int accNumber,
            LinkBoxEnums normalDirection, LinkBoxEnums normalLed, LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection, LinkBoxEnums answerLed, LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            int unit, String view) {
        LinkBoxEnums[] normalRgb = LinkBoxProtocol.ledToRgb(normalLed);
        LinkBoxEnums[] answerRgb = LinkBoxProtocol.ledToRgb(answerLed);
        return cmdSetLightAK1(accNumber,
                normalDirection, normalRgb[0], normalRgb[1], normalRgb[2], normalSeg, normalBuz,
                answerDirection, answerRgb[0], answerRgb[1], answerRgb[2], answerSeg, answerBuz,
                unit, view);
    }

    public boolean cmdSetLightAK1(
            int accNumber,
            LinkBoxEnums normalDirection, LinkBoxEnums normalLed, LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection, LinkBoxEnums answerLed, LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            List<Integer> units, List<String> views) {
        LinkBoxEnums[] normalRgb = LinkBoxProtocol.ledToRgb(normalLed);
        LinkBoxEnums[] answerRgb = LinkBoxProtocol.ledToRgb(answerLed);
        return cmdSetLightAK1(accNumber,
                normalDirection, normalRgb[0], normalRgb[1], normalRgb[2], normalSeg, normalBuz,
                answerDirection, answerRgb[0], answerRgb[1], answerRgb[2], answerSeg, answerBuz,
                units, views);
    }

    /**
     * Sends an ASCII-mode work order to a single unit ({@code SetL1}).
     */
    public boolean cmdSetL1(
            int accNumber,
            LinkBoxEnums normalDirection,
            LinkBoxEnums normalLedR, LinkBoxEnums normalLedG, LinkBoxEnums normalLedB,
            LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection,
            LinkBoxEnums answerLedR, LinkBoxEnums answerLedG, LinkBoxEnums answerLedB,
            LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            int unit, String view) {
        if ((normalDirection == null) || (normalLedR == null) || (normalLedG == null) || (normalLedB == null)
                || (normalSeg == null) || (normalBuz == null)
                || (answerDirection == null) || (answerLedR == null) || (answerLedG == null) || (answerLedB == null)
                || (answerSeg == null) || (answerBuz == null) || !LinkBoxProtocol.isValidView(view)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        if (acc == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        String request = "SetL1" + acc
                + LinkBoxProtocol.encodeAsciiMode6(normalDirection, normalLedR, normalLedG, normalLedB,
                        normalSeg, normalBuz)
                + LinkBoxProtocol.encodeAsciiMode6(answerDirection, answerLedR, answerLedG, answerLedB,
                        answerSeg, answerBuz)
                + String.format("%04d", unit)
                + String.format("%5s", view);
        return checkErrorCode(sendAsciiOnConnection("SetL1", request, clientTimeout_, 0));
    }

    /**
     * Sends an ASCII-mode work order to up to 128 units ({@code SetL1}).
     */
    public boolean cmdSetL1(
            int accNumber,
            LinkBoxEnums normalDirection,
            LinkBoxEnums normalLedR, LinkBoxEnums normalLedG, LinkBoxEnums normalLedB,
            LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection,
            LinkBoxEnums answerLedR, LinkBoxEnums answerLedG, LinkBoxEnums answerLedB,
            LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            List<Integer> units, List<String> views) {
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        if ((acc == null)
                || (normalDirection == null) || (normalLedR == null) || (normalLedG == null) || (normalLedB == null)
                || (normalSeg == null) || (normalBuz == null)
                || (answerDirection == null) || (answerLedR == null) || (answerLedG == null) || (answerLedB == null)
                || (answerSeg == null) || (answerBuz == null)
                || (units == null) || (views == null) || (units.size() != views.size())
                || (units.size() > LinkBoxProtocol.MAX_WORK_ORDER_ITEMS)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        StringBuilder request = new StringBuilder();
        request.append("SetL1").append(acc);
        request.append(LinkBoxProtocol.encodeAsciiMode6(normalDirection, normalLedR, normalLedG, normalLedB,
                normalSeg, normalBuz));
        request.append(LinkBoxProtocol.encodeAsciiMode6(answerDirection, answerLedR, answerLedG, answerLedB,
                answerSeg, answerBuz));
        for (int i = 0; i < units.size(); i++) {
            Integer unit = units.get(i);
            String view = views.get(i);
            if ((unit == null) || !LinkBoxProtocol.isValidView(view)) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            request.append(String.format("%04d", unit));
            request.append(String.format("%5s", view));
        }
        return checkErrorCode(sendAsciiOnConnection("SetL1", request.toString(), clientTimeout_, 0));
    }

    public boolean cmdSetL1(
            int accNumber,
            LinkBoxEnums normalDirection, LinkBoxEnums normalLed, LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection, LinkBoxEnums answerLed, LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            int unit, String view) {
        LinkBoxEnums[] normalRgb = LinkBoxProtocol.ledToRgb(normalLed);
        LinkBoxEnums[] answerRgb = LinkBoxProtocol.ledToRgb(answerLed);
        return cmdSetL1(accNumber,
                normalDirection, normalRgb[0], normalRgb[1], normalRgb[2], normalSeg, normalBuz,
                answerDirection, answerRgb[0], answerRgb[1], answerRgb[2], answerSeg, answerBuz,
                unit, view);
    }

    public boolean cmdSetL1(
            int accNumber,
            LinkBoxEnums normalDirection, LinkBoxEnums normalLed, LinkBoxEnums normalSeg, LinkBoxEnums normalBuz,
            LinkBoxEnums answerDirection, LinkBoxEnums answerLed, LinkBoxEnums answerSeg, LinkBoxEnums answerBuz,
            List<Integer> units, List<String> views) {
        LinkBoxEnums[] normalRgb = LinkBoxProtocol.ledToRgb(normalLed);
        LinkBoxEnums[] answerRgb = LinkBoxProtocol.ledToRgb(answerLed);
        return cmdSetL1(accNumber,
                normalDirection, normalRgb[0], normalRgb[1], normalRgb[2], normalSeg, normalBuz,
                answerDirection, answerRgb[0], answerRgb[1], answerRgb[2], answerSeg, answerBuz,
                units, views);
    }

    /**
     * Displays demo text on a numeric unit address ({@code DemoAK}).
     */
    public boolean cmdDemoAK(int unit, String view) {
        String formattedView = LinkBoxProtocol.formatView5(view);
        if ((unit < 1) || (unit > 9999) || (formattedView == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("DemoAK",
                "DemoAK" + String.format("%04d", unit) + formattedView, clientTimeout_, 0));
    }

    /**
     * Displays demo text on a unit address or wildcard pattern ({@code DemoAK}).
     */
    public boolean cmdDemoAK(String addr, String view) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 1, 9999);
        String formattedView = LinkBoxProtocol.formatView5(view);
        if ((validAddr == null) || (formattedView == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("DemoAK", "DemoAK" + validAddr + formattedView,
                clientTimeout_, 0));
    }

    /**
     * Clears a single unit's work order ({@code ClearAK}).
     */
    public boolean cmdClearAK(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if ((formatted == null) || (unit < 1)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("ClearAK", "ClearAK" + formatted, clientTimeout_, 0));
    }

    /**
     * Clears up to 128 units' work orders ({@code ClearAK}).
     */
    public boolean cmdClearAK(List<Integer> units) {
        if ((units == null) || units.isEmpty() || (units.size() > LinkBoxProtocol.MAX_WORK_ORDER_ITEMS)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        StringBuilder request = new StringBuilder();
        request.append("ClearAK");
        for (Integer unit : units) {
            if ((unit == null) || (unit < 1) || (unit > 9999)) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            request.append(String.format("%04d", unit));
        }
        return checkErrorCode(sendAsciiOnConnection("ClearAK", request.toString(), clientTimeout_, 0));
    }

    /**
     * Clears a unit or wildcard pattern ({@code ClearAK}).
     */
    public boolean cmdClearAK(String addr) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 1, 9999);
        if (validAddr == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("ClearAK", "ClearAK" + validAddr, clientTimeout_, 0));
    }

    /**
     * Clears up to 128 unit addresses or wildcard patterns ({@code ClearAK}).
     */
    public boolean cmdClearAKAddresses(List<String> addrs) {
        return sendAddressListCommand("ClearAK", addrs, true, 1, 9999, LinkBoxProtocol.MAX_WORK_ORDER_ITEMS);
    }

    /**
     * Clears all work orders associated with an ACC block number ({@code ClearAK<ACC-No:2>}).
     */
    public boolean cmdClearAKByAcc(int accNumber) {
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        if (acc == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("ClearAK", "ClearAK" + acc, clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Batch Display, CapLight & Option Devices
    // -------------------------------------------------------------------------

    /**
     * Sends 12-byte MS932 display text to a batch display or 10-digit alphanumeric unit ({@code BD}).
     */
    public boolean cmdBD(String addr, String text) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 1, 9999);
        byte[] data = LinkBoxProtocol.encodeFixedShiftJis(text, 12);
        if ((validAddr == null) || (data == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return cmdBDRaw(validAddr, data);
    }

    /**
     * Sends exact 12 raw bytes (e.g. {@code 0xFF x 12} full-dot test) to a batch display ({@code BD}).
     */
    public boolean cmdBDRaw(String addr, byte[] data12) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 1, 9999);
        if ((validAddr == null) || (data12 == null) || (data12.length != 12)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        for (byte b : data12) {
            if (b == LinkBoxProtocol.CR) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(18);
        writeAscii(frame, "BD" + validAddr);
        frame.write(data12, 0, 12);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("BD", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    /**
     * Sends a 10-byte alphanumeric display work order ({@code LightAN}).
     */
    public boolean cmdLightAN(int unit, String text) {
        if ((unit < 1) || (unit > 9999)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return cmdLightAN(String.format("%04d", unit), text);
    }

    /**
     * Sends a 10-byte alphanumeric display work order ({@code LightAN}).
     */
    public boolean cmdLightAN(String addr, String text) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, false, 1, 9999);
        byte[] data = LinkBoxProtocol.encodeFixedShiftJis(text, 10);
        if ((validAddr == null) || (data == null)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(21);
        writeAscii(frame, "LightAN" + validAddr);
        frame.write(data, 0, 10);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("LightAN", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    /**
     * Turns a CapLight / signal tower on or off ({@code BayLamp}).
     */
    public boolean cmdBayLamp(String addr, boolean on) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 8001, 8099);
        if (validAddr == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("BayLamp", "BayLamp" + (on ? "1" : "0") + validAddr,
                clientTimeout_, 0));
    }

    /**
     * Toggles an optional sensor/accessory device ({@code DT}).
     */
    public boolean cmdDT(int unit) {
        if ((unit < 1) || (unit > 9999)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("DT", "DT" + String.format("%04d", unit), clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Barcode Reader Interface Commands
    // -------------------------------------------------------------------------

    /**
     * Opens a barcode reader interface ({@code OpenIF}).
     */
    public boolean cmdOpenIF(String addr) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 9101, 9199);
        if (validAddr == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("OpenIF", "OpenIF" + validAddr, clientTimeout_, 0));
    }

    /**
     * Closes a barcode reader interface ({@code CloseIF}).
     */
    public boolean cmdCloseIF(String addr) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 9101, 9199);
        if (validAddr == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("CloseIF", "CloseIF" + validAddr, clientTimeout_, 0));
    }

    /**
     * Sets the barcode reader interface polling interval ({@code WatchIF}).
     *
     * @param addr interface address ({@code 9101..9199}, wildcards allowed)
     * @param interval polling interval ({@code 1..99})
     * @return {@code true} on success
     */
    public boolean cmdWatchIF(String addr, int interval) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 9101, 9199);
        if ((validAddr == null) || (interval < 1) || (interval > 99)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("WatchIF",
                "WatchIF" + validAddr + String.format("%02d", interval), clientTimeout_, 0));
    }

    /**
     * Sends raw configuration bytes to a barcode reader interface ({@code InitIF}).
     */
    public boolean cmdInitIF(String addr, byte[] data) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, true, 9101, 9199);
        if ((validAddr == null) || (data == null) || (data.length > LinkBoxProtocol.MAX_INIT_IF_BYTES)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        for (byte b : data) {
            if (b == LinkBoxProtocol.CR) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream(12 + data.length);
        writeAscii(frame, "InitIF" + validAddr);
        writeAscii(frame, String.format("%02X", data.length));
        frame.write(data, 0, data.length);
        byte[] bytes = frame.toByteArray();
        return checkErrorCode(sendBytesOnConnection("InitIF", bytes, toDisplayString(bytes), clientTimeout_, 0));
    }

    /**
     * Sends hex-encoded configuration bytes to a barcode reader interface ({@code InitIF}).
     */
    public boolean cmdInitIF(String addr, String hexData) {
        byte[] data = (hexData == null) ? new byte[0] : LinkBoxProtocol.parseHexBytes(hexData);
        if (data == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return cmdInitIF(addr, data);
    }

    // -------------------------------------------------------------------------
    // Polling, Registration & Device Info
    // -------------------------------------------------------------------------

    /**
     * Checks session status (auto-response mode, returns {@code 0x80}) or polls work progress
     * (polling mode, returns {@code 0x00}) ({@code GetAK}).
     */
    public boolean cmdGetAK() {
        return checkErrorCode(sendAsciiOnConnection("GetAK", "GetAK", clientTimeout_, 0),
                LinkBoxEnums.ERROR_AUTO_MODE_OPERATION.getNumber());
    }

    /**
     * Polls work progress for a specific Answer-Kit unit ({@code GetAK<unit:4>}).
     */
    public boolean cmdGetAK(int unit) {
        if ((unit < 1) || (unit > 7999)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("GetAK", "GetAK" + String.format("%04d", unit), clientTimeout_, 0),
                LinkBoxEnums.ERROR_AUTO_MODE_OPERATION.getNumber());
    }

    /**
     * Polls work progress for all units in an ACC block ({@code GetAK<ACC-No:2>}).
     */
    public boolean cmdGetAKByAcc(int accNumber) {
        String acc = LinkBoxProtocol.formatAccNo(accNumber);
        if (acc == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("GetAK", "GetAK" + acc, clientTimeout_, 0),
                LinkBoxEnums.ERROR_AUTO_MODE_OPERATION.getNumber());
    }

    /**
     * Clears all registered device information on the Link Box III ({@code StartDev}).
     */
    public boolean cmdStartDev() {
        return cmdStartDev(null);
    }

    /**
     * Registers up to 400 devices, or clears all registrations when {@code units} is {@code null} or empty.
     */
    public boolean cmdStartDev(List<Integer> units) {
        if ((units == null) || units.isEmpty()) {
            return checkErrorCode(sendAsciiOnConnection("StartDev", "StartDev", 5000L + clientTimeout_, 0));
        }
        if (units.size() > LinkBoxProtocol.MAX_START_DEV_ITEMS) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        Set<Integer> seen = new HashSet<>();
        StringBuilder request = new StringBuilder();
        request.append("StartDev");
        for (Integer unit : units) {
            if ((unit == null) || (unit < 1) || (unit > 9998) || !seen.add(unit)) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            request.append(String.format("%04d", unit));
        }
        long extraTimeout = 1000L * units.size();
        return checkErrorCode(sendAsciiOnConnection("StartDev", request.toString(),
                extraTimeout + clientTimeout_, 0));
    }

    /**
     * Retrieves registered device information in legacy format ({@code GetDev}).
     */
    public boolean cmdGetDev() {
        return checkErrorCode(sendAsciiOnConnection("GetDev", "GetDev", clientTimeout_, 0));
    }

    /**
     * Retrieves registered device information in extended format ({@code GetDev2}).
     */
    public boolean cmdGetDev2() {
        return checkErrorCode(sendAsciiOnConnection("GetDev2", "GetDev2", clientTimeout_, 0));
    }

    /**
     * Retrieves connected device counts for all channels ({@code GetNum}).
     */
    public boolean cmdGetNum() {
        return checkErrorCode(sendAsciiOnConnection("GetNum", "GetNum", getNumTimeoutMs_ + clientTimeout_, 0));
    }

    /**
     * Retrieves connected device count for a single channel ({@code "1".."7"} or {@code "F"}) ({@code GetNum}).
     */
    public boolean cmdGetNum(String ch) {
        String validCh = LinkBoxProtocol.validateChannel(ch, false);
        if (validCh == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("GetNum", "GetNum" + validCh,
                getNumTimeoutMs_ + clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Exclusive Lock Control
    // -------------------------------------------------------------------------

    public boolean cmdLock(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if ((formatted == null) || (unit < 1)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("Lock", "Lock" + formatted, clientTimeout_, 0));
    }

    public boolean cmdLock(String addr) {
        return sendSingleAddressCommand("Lock", addr, true, 1, 9999);
    }

    public boolean cmdLock(List<String> addrs) {
        return sendAddressListCommand("Lock", addrs, true, 1, 9999, Integer.MAX_VALUE);
    }

    public boolean cmdUnLock(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if ((formatted == null) || (unit < 1)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("UnLock", "UnLock" + formatted, clientTimeout_, 0));
    }

    public boolean cmdUnLock(String addr) {
        return sendSingleAddressCommand("UnLock", addr, true, 1, 9999);
    }

    public boolean cmdUnLock(List<String> addrs) {
        return sendAddressListCommand("UnLock", addrs, true, 1, 9999, Integer.MAX_VALUE);
    }

    public boolean cmdGetLock(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if ((formatted == null) || (unit < 1)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("GetLock", "GetLock" + formatted, clientTimeout_, 0));
    }

    public boolean cmdGetLock(String addr) {
        return sendSingleAddressCommand("GetLock", addr, true, 1, 9999);
    }

    public boolean cmdGetLock(List<String> addrs) {
        return sendAddressListCommand("GetLock", addrs, true, 1, 9999, Integer.MAX_VALUE);
    }

    public boolean cmdClearLock(int unit) {
        String formatted = LinkBoxProtocol.formatUnit(unit);
        if ((formatted == null) || (unit < 1)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection("ClearLock", "ClearLock" + formatted, clientTimeout_, 0));
    }

    public boolean cmdClearLock(String addr) {
        return sendSingleAddressCommand("ClearLock", addr, true, 1, 9999);
    }

    public boolean cmdClearLock(List<String> addrs) {
        return sendAddressListCommand("ClearLock", addrs, true, 1, 9999, Integer.MAX_VALUE);
    }

    private boolean sendSingleAddressCommand(String command, String addr, boolean allowWildcard, int min, int max) {
        String validAddr = LinkBoxProtocol.validateAddress(addr, allowWildcard, min, max);
        if (validAddr == null) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return checkErrorCode(sendAsciiOnConnection(command, command + validAddr, clientTimeout_, 0));
    }

    private boolean sendAddressListCommand(String command, List<String> addrs, boolean allowWildcard,
            int min, int max, int maxItems) {
        if ((addrs == null) || addrs.isEmpty() || (addrs.size() > maxItems)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        StringBuilder request = new StringBuilder();
        request.append(command);
        for (String addr : addrs) {
            String validAddr = LinkBoxProtocol.validateAddress(addr, allowWildcard, min, max);
            if (validAddr == null) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
            request.append(validAddr);
        }
        return checkErrorCode(sendAsciiOnConnection(command, request.toString(), clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Error, Log, Date/Time, Network, Reboot & Raw
    // -------------------------------------------------------------------------

    /**
     * Reads the latest error code displayed on the Link Box III board ({@code GetErrCode}).
     */
    public boolean cmdGetErrCode() {
        return checkErrorCode(sendAsciiOnConnection("GetErrCode", "GetErrCode", clientTimeout_, 0));
    }

    /**
     * Clears the error code display and history on the Link Box III ({@code ClearErrCode}).
     */
    public boolean cmdClearErrCode() {
        return checkErrorCode(sendAsciiOnConnection("ClearErrCode", "ClearErrCode", clientTimeout_, 0));
    }

    /**
     * Enables or disables local RS-232C communication log output ({@code LogControl}).
     */
    public boolean cmdLogControl(boolean enable) {
        return checkErrorCode(sendAsciiOnConnection("LogControl",
                "LogControl" + (enable ? "1" : "0"), clientTimeout_, 0));
    }

    /**
     * Reads the current date configured on the Link Box III ({@code GetDate}).
     */
    public boolean cmdGetDate() {
        return checkErrorCode(sendAsciiOnConnection("GetDate", "GetDate", clientTimeout_, 0));
    }

    /**
     * Sets the date on the Link Box III ({@code SetDate}; year {@code 2001..2099}).
     */
    public boolean cmdSetDate(int year, int month, int day) {
        if ((year < 2001) || (year > 2099)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        try {
            LocalDate.of(year, month, day);
        } catch (DateTimeException ex) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        String request = String.format("SetDate%04d%02d%02d", year, month, day);
        return checkErrorCode(sendAsciiOnConnection("SetDate", request, clientTimeout_, 0));
    }

    /**
     * Reads the current time configured on the Link Box III ({@code GetTime}).
     */
    public boolean cmdGetTime() {
        return checkErrorCode(sendAsciiOnConnection("GetTime", "GetTime", clientTimeout_, 0));
    }

    /**
     * Sets the time on the Link Box III ({@code SetTime}).
     */
    public boolean cmdSetTime(int hour, int minute, int second) {
        if ((hour < 0) || (hour > 23) || (minute < 0) || (minute > 59) || (second < 0) || (second > 59)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        String request = String.format("SetTime%02d%02d%02d", hour, minute, second);
        return checkErrorCode(sendAsciiOnConnection("SetTime", request, clientTimeout_, 0));
    }

    /**
     * Synchronizes both date and time on the Link Box III to the local system clock.
     */
    public boolean cmdSyncDateTime() {
        LocalDateTime now = LocalDateTime.now();
        return cmdSetDate(now.getYear(), now.getMonthValue(), now.getDayOfMonth())
                && cmdSetTime(now.getHour(), now.getMinute(), now.getSecond());
    }

    /**
     * Configures Link Box III IPv4 address, subnet mask, and default gateway ({@code SetIPAddr}).
     */
    public boolean cmdSetIPAddr(String address, String mask, String gateway) {
        if ((address == null) || (mask == null) || (gateway == null)) {
            exceptionCaught(new IllegalArgumentException(I18N.get("capai.arg.addrMaskGatewayNull")));
            return false;
        }
        try {
            String adr = LinkBoxProtocol.ipv4To12Digits(address);
            String msk = LinkBoxProtocol.ipv4To12Digits(mask);
            String gwy = LinkBoxProtocol.ipv4To12Digits(gateway);
            if ((adr == null) || (msk == null) || (gwy == null)) {
                exceptionCaught(new IllegalArgumentException(I18N.get("capai.arg.ipv4Required")));
                return false;
            }
            String request = "SetIPAddr<" + adr + "><" + msk + "><" + gwy + ">";
            return checkErrorCode(sendAsciiOnConnection("SetIPAddr", request, clientTimeout_, 0));
        } catch (UnknownHostException ex) {
            exceptionCaught(ex);
        }
        return false;
    }

    /**
     * Resets Link Box III network settings to factory defaults ({@code SetIPAddr}).
     */
    public boolean cmdResetIPAddr() {
        return checkErrorCode(sendAsciiOnConnection("SetIPAddr", "SetIPAddr", clientTimeout_, 0));
    }

    /**
     * Registers up to 15 allowed host PC IPv4 addresses ({@code SetHostAddr}).
     */
    public boolean cmdSetHostAddr(List<String> address) {
        if (address == null) {
            exceptionCaught(new IllegalArgumentException(I18N.get("capai.arg.hostAddrListNull")));
            return false;
        }
        if (address.size() > LinkBoxProtocol.MAX_HOST_ADDRESSES) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        try {
            StringBuilder request = new StringBuilder();
            request.append("SetHostAddr");
            for (String host : address) {
                if (host == null) {
                    exceptionCaught(new IllegalArgumentException(I18N.get("capai.arg.hostAddrNull")));
                    return false;
                }
                String adr = LinkBoxProtocol.ipv4To12Digits(host);
                if (adr == null) {
                    exceptionCaught(new IllegalArgumentException(I18N.get("capai.arg.ipv4Required")));
                    return false;
                }
                request.append("<").append(adr).append(">");
            }
            return checkErrorCode(sendAsciiOnConnection("SetHostAddr", request.toString(), clientTimeout_, 0));
        } catch (UnknownHostException ex) {
            exceptionCaught(ex);
        }
        return false;
    }

    /**
     * Resets allowed host PC IPv4 addresses to factory defaults ({@code SetHostAddr}).
     */
    public boolean cmdResetHostAddr() {
        return checkErrorCode(sendAsciiOnConnection("SetHostAddr", "SetHostAddr", clientTimeout_, 0));
    }

    /**
     * Remotely reboots the Link Box III using the two-step confirmation sequence ({@code Reboot}).
     */
    public boolean cmdReboot() {
        if (checkErrorCode(sendAsciiOnConnection("Reboot", "Reboot", clientTimeout_, 0))) {
            boolean ok = checkErrorCode(sendAsciiOnConnection("Reboot",
                    "Reboot" + LinkBoxProtocol.REBOOT_PASSWORD, clientTimeout_, rebootWaitMs_));
            if (ok) {
                tearDownWorkSession();
            }
            return ok;
        }
        return false;
    }

    /**
     * Sends an arbitrary ASCII command frame (without trailing CR) over the active connection.
     */
    public boolean cmdRaw(String command, String frame) {
        if ((frame == null) || frame.isEmpty()) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        byte[] bytes = frame.getBytes(StandardCharsets.ISO_8859_1);
        for (byte b : bytes) {
            if (b == LinkBoxProtocol.CR) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
        }
        String cmdName = (command != null) ? command : frame;
        return checkErrorCode(sendBytesOnConnection(cmdName, bytes, frame, clientTimeout_, 0));
    }

    /**
     * Sends an arbitrary raw byte frame (without trailing CR) over the active connection.
     */
    public boolean cmdRawBytes(String command, byte[] frame) {
        if ((frame == null) || (frame.length == 0)) {
            return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        for (byte b : frame) {
            if (b == LinkBoxProtocol.CR) {
                return checkErrorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            }
        }
        String cmdName = (command != null) ? command : "RAW";
        return checkErrorCode(sendBytesOnConnection(cmdName, frame, toDisplayString(frame), clientTimeout_, 0));
    }

    // -------------------------------------------------------------------------
    // Start / Stop
    // -------------------------------------------------------------------------

    /**
     * Performs the port-50001 handshake and connects to the assigned work-order port.
     *
     * @return {@code true} when connected
     */
    public boolean start() {
        InetAddress address = serverAddress_;
        if (address != null) {
            if (cmdConnect()) {
                if (clientPort_ <= 0) {
                    for (LinkBoxClientListener listener : eventListenerList_
                            .getListeners(LinkBoxClientListener.class)) {
                        listener.errorLinkBoxClient(LinkBoxEnums.ERROR_WORK_ORDER_PORT_ACQUISITION.getNumber(),
                                CapAiSystemEnums.FAILED_WORK_ORDER_PORT_ACQUISITION.toString());
                    }
                    isRunning_ = false;
                    return false;
                }
                Socket sock = null;
                try {
                    InetSocketAddress endpoint = new InetSocketAddress(address, clientPort_);
                    sock = new Socket();
                    sock.connect(endpoint, 30000);
                    sock.setTcpNoDelay(true);
                    sock.setKeepAlive(true);

                    if (ecoModeWaitMs_ > 0) {
                        try {
                            TimeUnit.MILLISECONDS.sleep(ecoModeWaitMs_);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            exceptionCaught(ex);
                            closeQuietly(sock);
                            closeConnectionResources();
                            isRunning_ = false;
                            return false;
                        }
                    }

                    InputStream in = new BufferedInputStream(sock.getInputStream());
                    OutputStream out = new BufferedOutputStream(sock.getOutputStream());

                    synchronized (connectionLock_) {
                        closeConnectionResources();
                        socket_ = sock;
                        inputStream_ = in;
                        outputStream_ = out;
                        isRunning_ = true;
                    }
                    for (LinkBoxClientListener listener : eventListenerList_
                            .getListeners(LinkBoxClientListener.class)) {
                        listener.startLinkBoxClient();
                    }
                    return true;
                } catch (IOException ex) {
                    closeQuietly(sock);
                    closeConnectionResources();
                    exceptionCaught(ex);
                }
            } else {
                for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
                    listener.errorLinkBoxClient(LinkBoxEnums.ERROR_WORK_ORDER_PORT_ACQUISITION.getNumber(),
                            CapAiSystemEnums.FAILED_WORK_ORDER_PORT_ACQUISITION.toString());
                }
            }
        } else {
            reportMissingAddress();
        }
        isRunning_ = false;
        return false;
    }

    /**
     * Disconnects cleanly (sending {@code Disconnect} if running) and closes all resources.
     */
    public void stop() {
        stopping_ = true;
        try {
            if (isRunning_) {
                cmdDisconnect();
            }

            synchronized (connectionLock_) {
                isRunning_ = false;
                clientPort_ = 0;
                closeConnectionResources();
            }

            for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
                listener.stopLinkBoxClient();
            }
        } finally {
            stopping_ = false;
        }
    }

    /**
     * Convenience recovery method: stops any active session, optionally resets all ports via
     * {@code PortClose} on the admin port, and establishes a fresh connection via {@link #start()}.
     *
     * @param resetPorts {@code true} to run {@link #cmdPortClose()} before reconnecting
     * @return {@code true} when reconnected
     */
    public boolean reconnect(boolean resetPorts) {
        if (isRunning_) {
            stop();
        }
        if (resetPorts && !cmdPortClose()) {
            return false;
        }
        return start();
    }

    private void handleWorkConnectionLost() {
        boolean notify;
        synchronized (connectionLock_) {
            if (!isRunning_) {
                closeConnectionResources();
                return;
            }
            isRunning_ = false;
            clientPort_ = 0;
            closeConnectionResources();
            notify = !stopping_;
        }
        if (notify) {
            for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
                listener.stopLinkBoxClient();
            }
        }
    }

    private void tearDownWorkSession() {
        boolean wasRunning;
        synchronized (connectionLock_) {
            wasRunning = isRunning_;
            isRunning_ = false;
            clientPort_ = 0;
            closeConnectionResources();
        }
        if (wasRunning) {
            for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
                listener.stopLinkBoxClient();
            }
        }
    }

    private void reportMissingAddress() {
        for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            listener.errorLinkBoxClient(LinkBoxEnums.ERROR_SET_ADDRESS.getNumber(),
                    CapAiSystemEnums.SET_ADDRESS.toString());
        }
    }

    private void closeQuietly(Socket sock) {
        if (sock != null) {
            try {
                sock.close();
            } catch (IOException ex) {
                exceptionCaught(ex);
            }
        }
    }

    private void closeConnectionResources() {
        synchronized (connectionLock_) {
            if (inputStream_ != null) {
                try {
                    inputStream_.close();
                } catch (IOException ex) {
                    exceptionCaught(ex);
                } finally {
                    inputStream_ = null;
                }
            }
            if (outputStream_ != null) {
                try {
                    outputStream_.close();
                } catch (IOException ex) {
                    exceptionCaught(ex);
                } finally {
                    outputStream_ = null;
                }
            }
            if (socket_ != null) {
                try {
                    socket_.close();
                } catch (IOException ex) {
                    exceptionCaught(ex);
                } finally {
                    socket_ = null;
                }
            }
        }
    }

    /**
     * Reports an unexpected exception to all listeners.
     *
     * @param cause exception instance
     */
    public void exceptionCaught(Throwable cause) {
        String message = (cause == null) ? "" : ((cause.getMessage() != null) ? cause.getMessage() : cause.toString());
        for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            listener.errorLinkBoxClient(LinkBoxEnums.ERROR_EXCEPTION.getNumber(), message);
        }
    }

    // -------------------------------------------------------------------------
    // Internal Binary I/O & Response Dispatch
    // -------------------------------------------------------------------------

    private static boolean validBinaryByte(int value) {
        return (value >= 0) && (value <= 0xFF) && (value != LinkBoxProtocol.CR);
    }

    private static byte[] asciiBytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        byte[] b = text.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }

    private static String toDisplayString(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private int sendAsciiOnConnection(String command, String request, long timeout, int wait) {
        return sendBytesOnConnection(command, asciiBytes(request), request, timeout, wait);
    }

    private int sendBytesOnConnection(String command, byte[] requestBytes, String displayRequest,
            long timeout, int wait) {
        Socket sock;
        InputStream in;
        OutputStream out;
        synchronized (connectionLock_) {
            sock = socket_;
            in = inputStream_;
            out = outputStream_;
        }
        return sendRequest(command, requestBytes, displayRequest, timeout, wait, sock, in, out, true);
    }

    private synchronized int sendRequest(String command, byte[] requestBytes, String displayRequest,
            long timeout, int wait, Socket sock, InputStream in, OutputStream out, boolean isWorkConnection) {
        if ((sock == null) || (in == null)) {
            return LinkBoxEnums.ERROR_NOT_CONNECTED.getNumber();
        }

        int effectiveTimeout = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, timeout));
        int result = LinkBoxEnums.ERROR_REQUEST.getNumber();

        for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            listener.requestLinkBoxClient(command, displayRequest);
        }

        try {
            sock.setSoTimeout(effectiveTimeout);

            if ((out != null) && (requestBytes != null)) {
                if (isWorkConnection) {
                    while (in.available() > 0) {
                        if (in.read() == -1) {
                            handleWorkConnectionLost();
                            return LinkBoxEnums.ERROR_HOST_DISCONNECTION.getNumber();
                        }
                    }
                }
                out.write(requestBytes);
                out.write(LinkBoxProtocol.CR);
                out.flush();
            }

            ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
            boolean timedOut = false;
            boolean eof = false;
            boolean overflow = false;
            while (!Thread.currentThread().isInterrupted()) {
                int data;
                try {
                    data = in.read();
                } catch (SocketTimeoutException ex) {
                    timedOut = true;
                    buffer.reset();
                    break;
                }
                if (data == -1) {
                    eof = true;
                    break;
                }
                if (data == LinkBoxProtocol.CR) {
                    break;
                }
                if (buffer.size() >= MAX_RESPONSE_LENGTH) {
                    overflow = true;
                    buffer.reset();
                    break;
                }
                buffer.write(data);
            }

            if (eof) {
                if (isWorkConnection) {
                    handleWorkConnectionLost();
                    result = LinkBoxEnums.ERROR_HOST_DISCONNECTION.getNumber();
                } else {
                    result = LinkBoxEnums.ERROR_NO_RESPONSE.getNumber();
                }
            } else if (overflow) {
                if (isWorkConnection) {
                    handleWorkConnectionLost();
                }
                result = LinkBoxEnums.ERROR_REQUEST.getNumber();
            } else if (timedOut || (buffer.size() == 0)) {
                result = LinkBoxEnums.ERROR_NO_RESPONSE.getNumber();
            } else {
                String raw = buffer.toString(StandardCharsets.ISO_8859_1);
                result = dispatchResponse(command, raw);
            }

            if (wait > 0) {
                try {
                    TimeUnit.MILLISECONDS.sleep(wait);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exceptionCaught(ex);
                }
            }
        } catch (IOException ex) {
            exceptionCaught(new IOException(I18N.get("capai.io.writeFailed", command), ex));
            if (isWorkConnection) {
                handleWorkConnectionLost();
            }
            result = LinkBoxEnums.ERROR_EXCEPTION.getNumber();
        }
        return result;
    }

    private synchronized int dispatchResponse(String command, String raw) {
        LinkBoxResponse parsed = LinkBoxResponseParser.parse(command, raw);
        lastResponse_ = parsed;
        if ("Connect".equalsIgnoreCase(command) && (parsed.getPortNumber() != null)) {
            clientPort_ = parsed.getPortNumber();
        }
        for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            if (listener.prefersRichResponse()) {
                listener.responseLinkBoxClient(parsed);
            } else {
                listener.responseLinkBoxClient(
                        command,
                        raw,
                        parsed.getErrorCode(),
                        parsed.getIpAddress(),
                        parsed.getUnitNumber(),
                        parsed.getPortNumber(),
                        parsed.getIpAddress1(),
                        parsed.getStatus());
            }
        }
        return parsed.getErrorCode();
    }

    private boolean checkErrorCode(int errorCode) {
        return checkErrorCode(errorCode, -1);
    }

    private boolean checkErrorCode(int errorCode, int alternateOkCode) {
        if ((errorCode == LinkBoxEnums.ERROR_NONE.getNumber())
                || ((alternateOkCode >= 0) && (errorCode == alternateOkCode))) {
            return true;
        }
        if (errorCode == LinkBoxEnums.ERROR_EXCEPTION.getNumber()) {
            return false;
        }
        String message = LinkBoxProtocol.errorMessage(errorCode);
        for (LinkBoxClientListener listener : eventListenerList_.getListeners(LinkBoxClientListener.class)) {
            listener.errorLinkBoxClient(errorCode, message);
        }
        return false;
    }
}
