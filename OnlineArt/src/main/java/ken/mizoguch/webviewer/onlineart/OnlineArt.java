package ken.mizoguch.webviewer.onlineart;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import gnu.io.CommPort;
import gnu.io.CommPortIdentifier;
import gnu.io.NoSuchPortException;
import gnu.io.PortInUseException;
import gnu.io.SerialPort;
import gnu.io.UnsupportedCommOperationException;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javax.swing.event.EventListenerList;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;
import ken.mizoguch.webviewer.plugin.kit.ServiceSupport;

/**
 * Online Art<br>
 * Format:<br>
 * | STX(1 byte) | Destination(1 byte) | Source(1 byte) | DataType(1 byte) |
 * Command(1 byte) | Data(n byte) | CRC(ASCII)(4 byte) | CR(1 byte) | LF (1
 * byte) |<br>
 * ※ Escape : 0x7D7D<br>
 * 0x7D7D + 0x2020 XOR (CRLF, 0x7D7D)<br>
 * <br>
 * Destination:<br>
 * 0x00 : DestinationAll<br>
 * 0x?? : 0x01-0x0F<br>
 * <br>
 * Source:<br>
 * 0x?? : 0x01-0x0F<br>
 * <br>
 * DataType:<br>
 * 0x01 : Reuest<br>
 * 0x02 : Response<br>
 * 0x82 : ExceptionResponse<br>
 * <br>
 * Command:<br>
 * 0x5A : Synchronize<br>
 * 0xA5 : Status<br>
 * 0x01 : ReadRelay<br>
 * 0x02 : ReadRegister<br>
 * 0x11 : WriteRelay<br>
 * 0x12 : WriteRegister<br>
 * <br>
 * Data:<br>
 * [Synchronize(0x5A)]<br>
 * -Reuest-<br>
 * #1 : MaxUnitNumber(MSB)<br>
 * #2 : MaxUnitNumber(LSB)<br>
 * #3 : BaseTime(MSB)<br>
 * #4 : BaseTime(LSB)<br>
 * #5 : DelayTime(MSB)<br>
 * #6 : DelayTime(LSB)<br>
 * #7 : RetryNumber(MSB)<br>
 * #8 : RetryNumber(LSB)<br>
 * #9 : MaxRegisterNumber(MSB)<br>
 * #10 : MaxRegisterNumber(LSB)<br>
 * #11 : ConnectionUnits(MSB)<br>
 * #12 : ConnectionUnits(LSB)<br>
 * -Response-<br>
 * None<br>
 * <br>
 * [Status(0xA5)]<br>
 * -Reuest-<br>
 * None<br>
 * -Response-<br>
 * None<br>
 * <br>
 * [ReadRelay(0x01)]<br>
 * [ReadRegister(0x02)]<br>
 * -Reuest-<br>
 * #1 : StartAddress(MSB)<br>
 * #2 : StartAddress(LSB)<br>
 * #3 : RegisterNumber(MSB)<br>
 * #4 : RegisterNumber(LSB)<br>
 * -Response-<br>
 * #1 : StartAddress(MSB)<br>
 * #2 : StartAddress(LSB)<br>
 * #3 : RegisterNumber(MSB)<br>
 * #4 : RegisterNumber(LSB)<br>
 * #5 : Data(MSB)<br>
 * #6 : Data(LSB)<br>
 * .
 * ..<br>
 * <br>
 * [WriteRelay(0x11)]<br>
 * [WriteRegister(0x12)]<br>
 * -Reuest-<br>
 * #1 : StartAddress(MSB)<br>
 * #2 : StartAddress(LSB)<br>
 * #3 : RegisterNumber(MSB)<br>
 * #4 : RegisterNumber(LSB)<br>
 * #5 : Data(MSB)<br>
 * #6 : Data(LSB)<br>
 * .
 * ..<br>
 * -Response-<br>
 * #1 : StartAddress(MSB)<br>
 * #2 : StartAddress(LSB)<br>
 * #3 : RegisterNumber(MSB)<br>
 * #4 : RegisterNumber(LSB)<br>
 *
 * @author mizoguch-ken
 */
public class OnlineArt extends ServiceSupport<Void> implements OnlineArtListener {

    private static final String FUNCTION_NAME = "onlineArt";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(OnlineArt.class);

    /**
     * the link tasks which read the streams and the packets of the unit : the resources are freed
     * only when no task reads them anymore, so a task is not left with a freed stream
     */
    private final AtomicInteger runningTasks_ = new AtomicInteger();

    /**
     * maximum time the cleanup waits a link task which does not end
     */
    private static final int TASK_TERMINATION_MILLIS = 3000;

    private final ScriptNotifier receiveRequestNotifier_;
    private final ScriptNotifier receiveResponseNotifier_;
    private final ScriptNotifier sendRequestNotifier_;
    private final ScriptNotifier sendResponseNotifier_;
    private final ScriptNotifier sendRetryNotifier_;
    private final ScriptNotifier errorNotifier_;
    private final Gson gson_ = new Gson();

    private final EventListenerList eventListenerList_;

    private volatile int linkUnitNumber_, linkMaxUnitNumber_, linkBaseTime_, linkDelayTime_, linkRetryNumber_,
            linkReceiveAddressOffset_, linkSendAddressOffset_, linkMaxRegisterNumber_, linkConnectionUnits_,
            linkTriggerUnitNumber_;
    private volatile long linkSynchronizeTime_, linkRequestWaitTime_, linkSendWaitTime_, linkSendDelayTime_,
            lineOneCycleTime_;
    private volatile int reserveSendRequestDestination_, reserveSendRequestCommand_, reserveSendRequestStartAddress_,
            reserveSendRequestRegisterNumber_, reserveSendRequestReceiveAddressOffset_,
            reserveSendRequestSendAddressOffset_;

    private volatile OnlineArtReceivePacket artReceivePacket_;
    private volatile OnlineArtSendPacket artSendMasterPacket_;
    private volatile OnlineArtSendPacket artSendResponsePacket_;
    private volatile OnlineArtSendPacket artSendRequestPacket_;

    private volatile BufferedInputStream inputStream_;
    private volatile BufferedOutputStream outputStream_;
    private volatile Object serialPortRef_;
    private volatile SerialPort ownedSerialPort_;
    private volatile String lastError_;
    private final JsApi jsApi_ = new JsApi();

    private volatile int[] relay_;
    private volatile int[] register_;

    private volatile boolean isExit_;

    /**
     *
     */
    public OnlineArt() {
        eventListenerList_ = new EventListenerList();
        receiveRequestNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.receiveRequest.dropped"));
        receiveResponseNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.receiveResponse.dropped"));
        sendRequestNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.sendRequest.dropped"));
        sendResponseNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.sendResponse.dropped"));
        sendRetryNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.sendRetry.dropped"));
        errorNotifier_ = new ScriptNotifier(this,
                () -> I18N.get(this, "onlineart.notify.error.dropped"));

        linkUnitNumber_ = 0;
        linkMaxUnitNumber_ = 0;
        linkBaseTime_ = 0;
        linkDelayTime_ = 0;
        linkRetryNumber_ = 0;
        linkReceiveAddressOffset_ = 0;
        linkSendAddressOffset_ = 0;
        linkMaxRegisterNumber_ = 0;
        linkConnectionUnits_ = 0;
        linkTriggerUnitNumber_ = 0;
        linkSynchronizeTime_ = 0;
        linkRequestWaitTime_ = 0;
        linkSendWaitTime_ = 0;
        linkSendDelayTime_ = 0;
        lineOneCycleTime_ = 0;

        reserveSendRequestDestination_ = 0;
        reserveSendRequestCommand_ = 0;
        reserveSendRequestStartAddress_ = 0;
        reserveSendRequestRegisterNumber_ = 0;
        reserveSendRequestReceiveAddressOffset_ = 0;
        reserveSendRequestSendAddressOffset_ = 0;

        artReceivePacket_ = null;
        artSendMasterPacket_ = null;
        artSendResponsePacket_ = null;
        artSendRequestPacket_ = null;

        inputStream_ = null;
        outputStream_ = null;

        relay_ = null;
        register_ = null;

        isExit_ = false;
    }

    /**
     *
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * Returns the most recent error message, or null when none.
     *
     * @return last error message or null
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a compact JSON status snapshot of current OnlineArt link and serial state.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        status.addProperty("linkRunning", isLinkRunning());
        status.addProperty("serialPortSet", isSerialPortSet());
        status.addProperty("ownedSerialOpen", ownedSerialPort_ != null);
        status.addProperty("relayCount", getRelayCount());
        status.addProperty("registerCount", getRegisterCount());
        status.addProperty("commandBusy", isCommandBusy());
        status.addProperty("unitNumber", linkUnitNumber_);
        status.addProperty("connectionUnits", linkConnectionUnits_);
        status.addProperty("lastError", lastError_);
        return gson_.toJson(status);
    }

    /**
     *
     * @param listener
     */
    public void addOnlineArtListener(OnlineArtListener listener) {
        boolean isListener = false;
        for (OnlineArtListener oal : eventListenerList_.getListeners(OnlineArtListener.class)) {
            if (oal == listener) {
                isListener = true;
                break;
            }
        }
        if (!isListener) {
            eventListenerList_.add(OnlineArtListener.class, listener);
        }
    }

    /**
     *
     * @param listener
     */
    public void removeOnlineArtListener(OnlineArtListener listener) {
        eventListenerList_.remove(OnlineArtListener.class, listener);
    }

    /**
     *
     * @param func
     */
    public void setNotifyReceiveRequest(String func) {
        updateNotify(receiveRequestNotifier_, func);
    }

    /**
     *
     * @param func
     */
    public void setNotifyReceiveResponse(String func) {
        updateNotify(receiveResponseNotifier_, func);
    }

    /**
     *
     * @param func
     */
    public void setNotifySendRequest(String func) {
        updateNotify(sendRequestNotifier_, func);
    }

    /**
     *
     * @param func
     */
    public void setNotifySendResponse(String func) {
        updateNotify(sendResponseNotifier_, func);
    }

    /**
     *
     * @param func
     */
    public void setNotifySendRetry(String func) {
        updateNotify(sendRetryNotifier_, func);
    }

    /**
     * register a JS callback for link I/O or protocol exception notifications
     *
     * @param func JS function name receiving one message string, or null to disable
     */
    public void setNotifyError(String func) {
        errorNotifier_.setFunction(scriptFunction(func));
    }

    private void updateNotify(ScriptNotifier notifier, String func) {
        notifier.setFunction(scriptFunction(func));
        if ((receiveRequestNotifier_.function() == null) && (receiveResponseNotifier_.function() == null)
                && (sendRequestNotifier_.function() == null) && (sendResponseNotifier_.function() == null)
                && (sendRetryNotifier_.function() == null)) {
            removeOnlineArtListener(this);
        } else {
            addOnlineArtListener(this);
        }
    }

    /**
     * Lists detected serial port names that are not currently owned as a JSON array.
     *
     * @return JSON array of port names
     */
    public String getPortNames() {
        List<String> names = new ArrayList<>();

        for (Enumeration<?> enm = CommPortIdentifier.getPortIdentifiers(); enm.hasMoreElements();) {
            if ((enm.nextElement() instanceof CommPortIdentifier identifier)
                    && !identifier.isCurrentlyOwned()) {
                names.add(identifier.getName());
            }
        }
        return gson_.toJson(names);
    }

    /**
     * Opens a serial port directly with default 8N1 framing for OnlineArt communication.
     *
     * @param portName port name
     * @param baudRate positive baud rate
     * @return {@code true} on success
     */
    public Boolean openSerial(String portName, int baudRate)
            throws IOException, NoSuchPortException, PortInUseException, UnsupportedCommOperationException {
        return openSerial(portName, baudRate, SerialPort.DATABITS_8, SerialPort.STOPBITS_1, SerialPort.PARITY_NONE);
    }

    /**
     * Opens a serial port directly using OnlineArt's own RXTX/nrjavaserial library.
     *
     * @param portName port name
     * @param baudRate positive baud rate
     * @param dataBits SerialPort data bits constant (5..8)
     * @param stopBits SerialPort stop bits constant (STOPBITS_1 / STOPBITS_2 / STOPBITS_1_5)
     * @param parity SerialPort parity constant (PARITY_NONE..PARITY_SPACE)
     * @return {@code true} on success
     */
    public Boolean openSerial(String portName, int baudRate, int dataBits, int stopBits, int parity)
            throws IOException, NoSuchPortException, PortInUseException, UnsupportedCommOperationException {
        if (ownedSerialPort_ != null) {
            logError(I18N.get(this, "onlineart.serial.alreadyOpen"));
            return false;
        }
        if ((portName == null) || portName.trim().isEmpty() || (baudRate <= 0)
                || ((dataBits != SerialPort.DATABITS_5) && (dataBits != SerialPort.DATABITS_6)
                        && (dataBits != SerialPort.DATABITS_7) && (dataBits != SerialPort.DATABITS_8))
                || ((stopBits != SerialPort.STOPBITS_1) && (stopBits != SerialPort.STOPBITS_2)
                        && (stopBits != SerialPort.STOPBITS_1_5))
                || (parity < SerialPort.PARITY_NONE) || (parity > SerialPort.PARITY_SPACE)) {
            logError(I18N.get(this, "onlineart.serial.arg.incorrect"));
            return false;
        }
        CommPortIdentifier id = CommPortIdentifier.getPortIdentifier(portName.trim());
        CommPort com = id.open("OnlineArt", -1);
        if (!(com instanceof SerialPort port)) {
            if (com != null) {
                com.close();
            }
            logError(I18N.get(this, "onlineart.serial.unsupported"));
            return false;
        }
        boolean ok = false;
        try {
            port.setSerialPortParams(baudRate, dataBits, stopBits, parity);
            port.setFlowControlMode(SerialPort.FLOWCONTROL_NONE);
            setInputStream(port.getInputStream());
            setOutputStream(port.getOutputStream());
            ownedSerialPort_ = port;
            serialPortRef_ = port;
            lastError_ = null;
            ok = true;
            return true;
        } finally {
            if (!ok) {
                setInputStream(null);
                setOutputStream(null);
                serialPortRef_ = null;
                try {
                    port.close();
                } catch (RuntimeException ignore) {
                }
            }
        }
    }

    /**
     * Closes any self-opened serial port and detaches current streams.
     *
     * @return {@code true}
     */
    public Boolean closeSerial() {
        setInputStream(null);
        setOutputStream(null);
        serialPortRef_ = null;
        closeOwnedSerialPortOnly();
        return true;
    }

    private void closeOwnedSerialPortOnly() {
        SerialPort owned = ownedSerialPort_;
        ownedSerialPort_ = null;
        if (owned != null) {
            try {
                owned.close();
            } catch (RuntimeException ex) {
                logException(ex);
            }
        }
    }

    /**
     * Attaches an existing {@link SerialPort} (same classloader) to OnlineArt.
     *
     * @param serial SerialPort instance
     * @return {@code true} on success
     * @throws IOException if opening streams fails
     */
    public Boolean setSerialPort(SerialPort serial) throws IOException {
        if (serial == null) {
            return false;
        }
        closeOwnedSerialPortOnly();
        setInputStream(serial.getInputStream());
        setOutputStream(serial.getOutputStream());
        serialPortRef_ = serial;
        return true;
    }

    /**
     * Attaches a {@link SerialPort} or cross-classloader serial port object exposing public
     * {@code getInputStream()} and {@code getOutputStream()} methods.
     *
     * @param port serial port object (possibly from another plug-in's classloader) or {@code null} to detach
     * @return {@code true} when streams were attached/detached cleanly
     * @throws IOException if retrieving streams throws IOException
     */
    public Boolean setSerialPortObject(Object port) throws IOException {
        if (port == null) {
            return closeSerial();
        }
        if (port instanceof SerialPort sp) {
            return setSerialPort(sp);
        }
        try {
            Method getIn = port.getClass().getMethod("getInputStream");
            Method getOut = port.getClass().getMethod("getOutputStream");
            Object inObj = getIn.invoke(port);
            Object outObj = getOut.invoke(port);
            if (!(inObj instanceof InputStream in) || !(outObj instanceof OutputStream out)) {
                logError(I18N.get(this, "onlineart.serial.invalidPort"));
                return false;
            }
            closeOwnedSerialPortOnly();
            setInputStream(in);
            setOutputStream(out);
            serialPortRef_ = port;
            return true;
        } catch (NoSuchMethodException | IllegalAccessException ex) {
            logError(I18N.get(this, "onlineart.serial.invalidPort"));
            return false;
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException ioEx) {
                throw ioEx;
            }
            logException((cause != null) ? cause : ex);
            return false;
        }
    }

    /**
     *
     * @param relayNumber
     * @param registerNumber
     * @return
     */
    public Boolean linkStart(int relayNumber, int registerNumber) {
        if ((relayNumber < 0) || (registerNumber < 0)) {
            logError(I18N.get(this, "onlineart.data.outOfRange"));
            return false;
        }
        if (!isRunning() && (runningTasks_.get() == 0)) {
            lastError_ = null;
            startUp(relayNumber, registerNumber);
            if (getState() == Worker.State.READY) {
                start();
            } else {
                restart();
            }
            return true;
        } else {
            logError(I18N.get(this, "onlineart.alreadyRunning"));
        }
        return false;
    }

    /**
     * stop the background link task without permanently closing attached serial streams
     *
     * @return true when stopped cleanly, false if not running or termination timed out
     */
    public Boolean linkStop() {
        if (!isRunning()) {
            return false;
        }
        cancel();
        isExit_ = true;
        if (!awaitTermination(TASK_TERMINATION_MILLIS)) {
            logError(I18N.get(this, "onlineart.stillRunning"));
            return false;
        }
        cleanLinkState();
        return true;
    }

    /**
     *
     * @return true while the link loop task is active
     */
    public Boolean isLinkRunning() {
        return (runningTasks_.get() > 0) && !isExit_;
    }

    /**
     *
     * @return true when both serial input and output streams are attached
     */
    public Boolean isSerialPortSet() {
        return (inputStream_ != null) && (outputStream_ != null);
    }

    /**
     *
     * @return allocated relay buffer size (0 when stopped)
     */
    public Integer getRelayCount() {
        int[] relays = relay_;
        return (relays == null) ? 0 : relays.length;
    }

    /**
     *
     * @return allocated register buffer size (0 when stopped)
     */
    public Integer getRegisterCount() {
        int[] registers = register_;
        return (registers == null) ? 0 : registers.length;
    }

    /**
     *
     * @return true when an outgoing master command is queued or divided across packets
     */
    public Boolean isCommandBusy() {
        OnlineArtSendPacket req = artSendRequestPacket_;
        return (reserveSendRequestCommand_ > 0) || ((req != null) && req.isDivided());
    }

    /**
     *
     * @return
     */
    public String getRelayAll() {
        if (isRunning()) {
            return gson_.toJson(getRelay());
        }
        logError(I18N.get(this, "onlineart.notRunning"));
        return null;
    }

    /**
     *
     * @param data
     * @return
     */
    public Boolean setRelayAll(String data) {
        if (isRunning()) {
            try {
                if (setRelay(gson_.fromJson(data, int[].class))) {
                    return true;
                } else {
                    logError(I18N.get(this, "onlineart.data.outOfRange"));
                }
            } catch (JsonSyntaxException ex) {
                logException(ex);
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @param position
     * @param bit
     * @return
     */
    public Boolean getRelayBit(int position, int bit) {
        if (isRunning()) {
            int ret = getRelay(position, bit);
            if (ret >= 0) {
                return (ret == 0x0001);
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return null;
    }

    /**
     *
     * @param data
     * @param position
     * @param bit
     * @return
     */
    public Boolean setRelayBit(boolean data, int position, int bit) {
        if (isRunning()) {
            if (setRelay(data, position, bit)) {
                return true;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @param position
     * @return
     */
    public Integer getRelay(int position) {
        if (isRunning()) {
            int ret = getData(relay_, position);
            if (ret >= 0) {
                return ret;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return null;
    }

    /**
     *
     * @param data
     * @param position
     * @return
     */
    public Boolean setRelay(int data, int position) {
        if (isRunning()) {
            if (setData(data, relay_, position)) {
                return true;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @return
     */
    public String getRegisterAll() {
        if (isRunning()) {
            return gson_.toJson(getRegister());
        }
        logError(I18N.get(this, "onlineart.notRunning"));
        return null;
    }

    /**
     *
     * @param data
     * @return
     */
    public Boolean setRegisterAll(String data) {
        if (isRunning()) {
            try {
                if (setRegister(gson_.fromJson(data, int[].class))) {
                    return true;
                } else {
                    logError(I18N.get(this, "onlineart.data.outOfRange"));
                }
            } catch (JsonSyntaxException ex) {
                logException(ex);
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @param position
     * @param bit
     * @return
     */
    public Boolean getRegisterBit(int position, int bit) {
        if (isRunning()) {
            int ret = getRegister(position, bit);
            if (ret >= 0) {
                return (ret == 0x0001);
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return null;
    }

    /**
     *
     * @param data
     * @param position
     * @param bit
     * @return
     */
    public Boolean setRegisterBit(boolean data, int position, int bit) {
        if (isRunning()) {
            if (setRegister(data, position, bit)) {
                return true;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @param position
     * @return
     */
    public Integer getRegister(int position) {
        if (isRunning()) {
            int ret = getData(register_, position);
            if (ret >= 0) {
                return ret;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return null;
    }

    /**
     *
     * @param data
     * @param position
     * @return
     */
    public Boolean setRegister(int data, int position) {
        if (isRunning()) {
            if (setData(data, register_, position)) {
                return true;
            } else {
                logError(I18N.get(this, "onlineart.data.outOfRange"));
            }
        } else {
            logError(I18N.get(this, "onlineart.notRunning"));
        }
        return false;
    }

    /**
     *
     * @param destination
     * @param startAddress
     * @param receiveAddressOffset
     * @param sendAddressOffset
     * @param registerNumber
     * @return
     */
    public Boolean cmdReadRelay(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        if (setReadRelay(destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber)) {
            return true;
        }
        logError(I18N.get(this, "onlineart.sendDataExists"));
        return false;
    }

    /**
     *
     * @param destination
     * @param startAddress
     * @param receiveAddressOffset
     * @param sendAddressOffset
     * @param registerNumber
     * @return
     */
    public Boolean cmdReadRegister(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        if (setReadRegister(destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber)) {
            return true;
        }
        logError(I18N.get(this, "onlineart.sendDataExists"));
        return false;
    }

    /**
     *
     * @param destination
     * @param startAddress
     * @param receiveAddressOffset
     * @param sendAddressOffset
     * @param registerNumber
     * @return
     */
    public Boolean cmdWriteRelay(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        if (setWriteRelay(destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber)) {
            return true;
        }
        logError(I18N.get(this, "onlineart.sendDataExists"));
        return false;
    }

    /**
     *
     * @param destination
     * @param startAddress
     * @param receiveAddressOffset
     * @param sendAddressOffset
     * @param registerNumber
     * @return
     */
    public Boolean cmdWriteRegister(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        if (setWriteRegister(destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber)) {
            return true;
        }
        logError(I18N.get(this, "onlineart.sendDataExists"));
        return false;
    }

    /**
     *
     * @return
     */
    public int getUnitNumber() {
        return linkUnitNumber_;
    }

    /**
     *
     * @param unitNumber
     */
    public void setUnitNumber(int unitNumber) {
        linkUnitNumber_ = unitNumber;
    }

    /**
     *
     * @return
     */
    public int getMaxUnitNumber() {
        return linkMaxUnitNumber_;
    }

    /**
     *
     * @param maxUnitNumber
     */
    public void setMaxUnitNumber(int maxUnitNumber) {
        linkMaxUnitNumber_ = maxUnitNumber;
    }

    /**
     *
     * @return
     */
    public int getBaseTime() {
        return linkBaseTime_;
    }

    /**
     *
     * @param baseTime
     */
    public void setBaseTime(int baseTime) {
        linkBaseTime_ = baseTime;
    }

    /**
     *
     * @return
     */
    public int getDelayTime() {
        return linkDelayTime_;
    }

    /**
     *
     * @param delayTime
     */
    public void setDelayTime(int delayTime) {
        linkDelayTime_ = delayTime;
    }

    /**
     *
     * @return
     */
    public int getRetryNumber() {
        return linkRetryNumber_;
    }

    /**
     *
     * @param retryNumber
     */
    public void setRetryNumber(int retryNumber) {
        linkRetryNumber_ = retryNumber;
    }

    /**
     *
     * @return
     */
    public int getReceiveAddressOffset() {
        return linkReceiveAddressOffset_;
    }

    /**
     *
     * @param receiveAddressOffset
     */
    public void setReceiveAddressOffset(int receiveAddressOffset) {
        linkReceiveAddressOffset_ = receiveAddressOffset;
    }

    /**
     *
     * @return
     */
    public int getSendAddressOffset() {
        return linkSendAddressOffset_;
    }

    /**
     *
     * @param sendAddressOffset
     */
    public void setSendAddressOffset(int sendAddressOffset) {
        linkSendAddressOffset_ = sendAddressOffset;
    }

    /**
     *
     * @return
     */
    public int getMaxRegisterNumber() {
        return linkMaxRegisterNumber_;
    }

    /**
     *
     * @param maxRegisterNumber
     */
    public void setMaxRegisterNumber(int maxRegisterNumber) {
        linkMaxRegisterNumber_ = maxRegisterNumber;
    }

    /**
     *
     * @return
     */
    public int getConnectionUnits() {
        return linkConnectionUnits_;
    }

    /**
     *
     * @return
     */
    public int getTriggerUnitNumber() {
        return linkTriggerUnitNumber_;
    }

    /**
     *
     * @param triggerUnitNumber
     */
    public void setTriggerUnitNumber(int triggerUnitNumber) {
        linkTriggerUnitNumber_ = triggerUnitNumber;
    }

    /**
     *
     * @return
     */
    public long getSynchronizeTime() {
        return linkSynchronizeTime_;
    }

    /**
     *
     * @return
     */
    public long getRequestWaitTime() {
        return linkRequestWaitTime_;
    }

    /**
     *
     * @return
     */
    public long getSendWaitTime() {
        return linkSendWaitTime_;
    }

    /**
     *
     * @return
     */
    public long getSendDelayTime() {
        return linkSendDelayTime_;
    }

    /**
     *
     * @return
     */
    public long getOneCycleTime() {
        return lineOneCycleTime_;
    }

    private Boolean startUp(int relayNumber, int registerNumber) {
        if ((relayNumber < 0) || (registerNumber < 0)) {
            return false;
        }
        if (!isRunning() && (runningTasks_.get() == 0)) {
            artReceivePacket_ = new OnlineArtReceivePacket();
            artSendMasterPacket_ = new OnlineArtSendPacket();
            artSendResponsePacket_ = new OnlineArtSendPacket();
            artSendRequestPacket_ = new OnlineArtSendPacket();
            relay_ = new int[relayNumber];
            register_ = new int[registerNumber];
            isExit_ = false;
            return true;
        }
        return false;
    }

    private void cleanLinkState() {
        isExit_ = true;
        reserveSendRequestCommand_ = 0;
        relay_ = null;
        register_ = null;

        if (artReceivePacket_ != null) {
            artReceivePacket_.close();
            artReceivePacket_ = null;
        }

        if (artSendMasterPacket_ != null) {
            artSendMasterPacket_.close();
            artSendMasterPacket_ = null;
        }

        if (artSendRequestPacket_ != null) {
            artSendRequestPacket_.close();
            artSendRequestPacket_ = null;
        }

        if (artSendResponsePacket_ != null) {
            artSendResponsePacket_.close();
            artSendResponsePacket_ = null;
        }
    }

    private void cleanUp() {
        cleanLinkState();
        serialPortRef_ = null;

        if (inputStream_ != null) {
            try {
                inputStream_.close();
            } catch (IOException ex) {
            } finally {
                inputStream_ = null;
            }
        }

        if (outputStream_ != null) {
            try {
                outputStream_.close();
            } catch (IOException ex) {
            } finally {
                outputStream_ = null;
            }
        }
        closeOwnedSerialPortOnly();
    }

    private void setInputStream(InputStream inputStream) {
        if (inputStream_ != null) {
            try {
                inputStream_.close();
            } catch (IOException ex) {
            } finally {
                inputStream_ = null;
            }
        }
        if (inputStream != null) {
            inputStream_ = new BufferedInputStream(inputStream);
        }
    }

    private void setOutputStream(OutputStream outputStream) {
        if (outputStream_ != null) {
            try {
                outputStream_.close();
            } catch (IOException ex) {
            } finally {
                outputStream_ = null;
            }
        }
        if (outputStream != null) {
            outputStream_ = new BufferedOutputStream(outputStream);
        }
    }

    private int[] getRelay() {
        return relay_;
    }

    private boolean setRelay(int[] data) {
        if (data == null) {
            return false;
        }
        return setData(data, 0, relay_, 0, data.length);
    }

    private int getRelay(int position, int bit) {
        return getData(relay_, position, bit);
    }

    private boolean setRelay(boolean data, int position, int bit) {
        return setData(data, relay_, position, bit);
    }

    private int[] getRegister() {
        return register_;
    }

    private boolean setRegister(int[] data) {
        if (data == null) {
            return false;
        }
        return setData(data, 0, register_, 0, data.length);
    }

    private int getRegister(int position, int bit) {
        return getData(register_, position, bit);
    }

    private boolean setRegister(boolean data, int position, int bit) {
        return setData(data, register_, position, bit);
    }

    private boolean reserveSendRequest(int command, int destination, int startAddress, int receiveAddressOffset,
            int sendAddressOffset, int registerNumber) {
        OnlineArtSendPacket requestPacket = artSendRequestPacket_;
        if ((requestPacket != null) && (reserveSendRequestCommand_ <= 0) && !requestPacket.isDivided()) {
            reserveSendRequestDestination_ = destination;
            reserveSendRequestStartAddress_ = startAddress;
            reserveSendRequestReceiveAddressOffset_ = receiveAddressOffset;
            reserveSendRequestSendAddressOffset_ = sendAddressOffset;
            reserveSendRequestRegisterNumber_ = registerNumber;
            reserveSendRequestCommand_ = command;
            return true;
        }
        return false;
    }

    private boolean setReadRelay(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        return reserveSendRequest(OnlineArtPacket.COMMAND_READ_RELAY, destination, startAddress, receiveAddressOffset,
                sendAddressOffset, registerNumber);
    }

    private boolean setReadRegister(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        return reserveSendRequest(OnlineArtPacket.COMMAND_READ_REGISTER, destination, startAddress,
                receiveAddressOffset, sendAddressOffset, registerNumber);
    }

    private boolean setWriteRelay(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        return reserveSendRequest(OnlineArtPacket.COMMAND_WRITE_RELAY, destination, startAddress, receiveAddressOffset,
                sendAddressOffset, registerNumber);
    }

    private boolean setWriteRegister(int destination, int startAddress, int receiveAddressOffset, int sendAddressOffset,
            int registerNumber) {
        return reserveSendRequest(OnlineArtPacket.COMMAND_WRITE_REGISTER, destination, startAddress,
                receiveAddressOffset, sendAddressOffset, registerNumber);
    }

    private boolean setData(int[] src, int srcPos, int[] dest, int destPos, int length) {
        if ((src != null) && (dest != null) && (0 <= srcPos) && (0 <= destPos) && (0 < length)
                && ((srcPos + length) <= src.length) && ((destPos + length) <= dest.length)) {
            System.arraycopy(src, srcPos, dest, destPos, length);
            return true;
        }
        return false;
    }

    private int getData(int[] array, int position, int bit) {
        if ((array != null) && (0 <= position) && (position < array.length) && (0 <= bit) && (bit < 16)) {
            return (((array[position]) >>> bit) & 0x0001);
        }
        return -1;
    }

    private boolean setData(boolean data, int[] array, int position, int bit) {
        if ((array != null) && (0 <= position) && (position < array.length) && (0 <= bit) && (bit < 16)) {
            if (data) {
                array[position] |= 0x0001 << bit;
            } else {
                array[position] &= (0x0001 << bit) ^ 0xffff;
            }
            return true;
        }
        return false;
    }

    private int getData(int[] array, int position) {
        if ((array != null) && (0 <= position) && (position < array.length)) {
            return array[position];
        }
        return -1;
    }

    private boolean setData(int data, int[] array, int position) {
        if ((array != null) && (0 <= position) && (position < array.length)) {
            array[position] = data;
            return true;
        }
        return false;
    }

    @Override
    protected Task<Void> createTask() {
        return new Task<Void>() {
            @Override
            protected Void call() {
                // the task of the link reads the streams and the packets of the unit : it is
                // counted, so close() waits it before it frees them
                runningTasks_.incrementAndGet();
                try {
                    return link();
                } finally {
                    runningTasks_.decrementAndGet();
                }
            }

            /**
             * the link loop with the Online Art units
             *
             * @return null
             */
            private Void link() {

                long currentTimeNanos;
                int connectionUnits, connectionUnitsLast, retryNumber, startAddress, registerNumber, i;

                connectionUnits = 0;
                connectionUnitsLast = 0;
                retryNumber = 0;
                String lastIoError = null;

                while (!isExit_) {
                    currentTimeNanos = System.nanoTime();
                    boolean didWork = false;

                    try {
                        // recv
                        BufferedInputStream in = inputStream_;
                        if (in != null) {
                            if (in.available() > 0) {
                                int readByte = in.read();
                                if (readByte >= 0) {
                                    didWork = true;
                                    lastIoError = null;
                                    if (artReceivePacket_.read(readByte)) {
                                    if (linkUnitNumber_ > 0) {
                                        if (linkUnitNumber_ == 1) {
                                            connectionUnits |= 0x0001 << (artReceivePacket_.getSource() - 1);
                                        }
                                        if ((artReceivePacket_.getDestination() == OnlineArtPacket.DESTINATION_ALL)
                                                || (artReceivePacket_.getDestination() == linkUnitNumber_)) {
                                            switch (artReceivePacket_.getDataType()) {
                                                case OnlineArtPacket.DATATYPE_REQUEST:
                                                    switch (artReceivePacket_.getCommand()) {
                                                        case OnlineArtPacket.COMMAND_SYNCHRONIZE:
                                                            if (artReceivePacket_.getDataLength() < 6) {
                                                                break;
                                                            }
                                                            linkMaxUnitNumber_ = artReceivePacket_.getData(0);
                                                            linkBaseTime_ = artReceivePacket_.getData(1);
                                                            linkDelayTime_ = artReceivePacket_.getData(2);
                                                            linkRetryNumber_ = artReceivePacket_.getData(3);
                                                            linkMaxRegisterNumber_ = artReceivePacket_.getData(4);
                                                            linkConnectionUnits_ = artReceivePacket_.getData(5);
                                                            linkSynchronizeTime_ = currentTimeNanos;
                                                            linkRequestWaitTime_ = (long) linkBaseTime_ + linkDelayTime_;
                                                            linkSendWaitTime_ = ((long) linkRetryNumber_ + 1L)
                                                                    * ((long) linkBaseTime_ + linkDelayTime_)
                                                                    * linkUnitNumber_;
                                                            linkSendDelayTime_ = linkDelayTime_;
                                                            lineOneCycleTime_ = ((long) linkRetryNumber_ + 1L)
                                                                    * ((long) linkBaseTime_ + linkDelayTime_)
                                                                    * (linkMaxUnitNumber_ + 2L);
                                                            artSendMasterPacket_
                                                                    .setMaxRegisterNumber(linkMaxRegisterNumber_);
                                                            artSendRequestPacket_
                                                                    .setMaxRegisterNumber(linkMaxRegisterNumber_);
                                                            artSendRequestPacket_.setSendRequest(true);
                                                            artSendResponsePacket_
                                                                    .setMaxRegisterNumber(linkMaxRegisterNumber_);
                                                            artSendResponsePacket_.setSendRequest(false);
                                                            retryNumber = 0;
                                                            break;
                                                        case OnlineArtPacket.COMMAND_STATUS:
                                                            if (linkTriggerUnitNumber_ > 0) {
                                                                if (artReceivePacket_
                                                                        .getSource() == linkTriggerUnitNumber_) {
                                                                    artSendRequestPacket_.setSendRequestTrigger(true);
                                                                }
                                                            }
                                                            break;
                                                        case OnlineArtPacket.COMMAND_READ_RELAY:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            artSendResponsePacket_.makeReadRelayResponse(
                                                                    artReceivePacket_.getSource(), linkUnitNumber_,
                                                                    artReceivePacket_.getData(0),
                                                                    linkSendAddressOffset_,
                                                                    artReceivePacket_.getData(1), relay_);
                                                            artSendResponsePacket_.setSendRequest(true);
                                                            break;
                                                        case OnlineArtPacket.COMMAND_READ_REGISTER:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            artSendResponsePacket_.makeReadRegisterResponse(
                                                                    artReceivePacket_.getSource(), linkUnitNumber_,
                                                                    artReceivePacket_.getData(0),
                                                                    linkSendAddressOffset_,
                                                                    artReceivePacket_.getData(1), register_);
                                                            artSendResponsePacket_.setSendRequest(true);
                                                            break;
                                                        case OnlineArtPacket.COMMAND_WRITE_RELAY:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            startAddress = artReceivePacket_.getData(0)
                                                                    + linkReceiveAddressOffset_;
                                                            registerNumber = Math.min(artReceivePacket_.getData(1),
                                                                    Math.max(0, (artReceivePacket_.getDataLength() - 2)
                                                                            * 16));
                                                            for (i = 0; i < registerNumber; i++) {
                                                                int word = artReceivePacket_.getData((i / 16) + 2);
                                                                if (word >= 0) {
                                                                    setData(((word >>> (i % 16)) & 0x0001) == 0x0001,
                                                                            relay_,
                                                                            (startAddress + i) / 16,
                                                                            (startAddress + i) % 16);
                                                                }
                                                            }
                                                            artSendResponsePacket_.makeWriteRelayResponse(
                                                                    artReceivePacket_.getSource(), linkUnitNumber_,
                                                                    artReceivePacket_.getData(0),
                                                                    linkSendAddressOffset_,
                                                                    artReceivePacket_.getData(1));
                                                            artSendResponsePacket_.setSendRequest(true);
                                                            break;
                                                        case OnlineArtPacket.COMMAND_WRITE_REGISTER:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            startAddress = artReceivePacket_.getData(0)
                                                                    + linkReceiveAddressOffset_;
                                                            registerNumber = Math.min(artReceivePacket_.getData(1),
                                                                    Math.max(0,
                                                                            artReceivePacket_.getDataLength() - 2));
                                                            for (i = 0; i < registerNumber; i++) {
                                                                int word = artReceivePacket_.getData(i + 2);
                                                                if (word >= 0) {
                                                                    setData(word, register_, startAddress + i);
                                                                }
                                                            }
                                                            artSendResponsePacket_.makeWriteRegisterResponse(
                                                                    artReceivePacket_.getSource(), linkUnitNumber_,
                                                                    artReceivePacket_.getData(0),
                                                                    linkSendAddressOffset_,
                                                                    artReceivePacket_.getData(1));
                                                            artSendResponsePacket_.setSendRequest(true);
                                                            break;
                                                        default:
                                                            break;
                                                    }

                                                    // notify
                                                    for (OnlineArtListener listener : eventListenerList_
                                                            .getListeners(OnlineArtListener.class)) {
                                                        listener.receiveRequestOnlineArt(
                                                                artReceivePacket_.getDestination(),
                                                                artReceivePacket_.getSource(),
                                                                artReceivePacket_.getDataType(),
                                                                artReceivePacket_.getCommand());
                                                    }
                                                    break;

                                                case OnlineArtPacket.DATATYPE_RESPONSE:
                                                    switch (artReceivePacket_.getCommand()) {
                                                        case OnlineArtPacket.COMMAND_READ_RELAY:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            startAddress = artReceivePacket_.getData(0)
                                                                    + reserveSendRequestReceiveAddressOffset_;
                                                            registerNumber = Math.min(artReceivePacket_.getData(1),
                                                                    Math.max(0, (artReceivePacket_.getDataLength() - 2)
                                                                            * 16));
                                                            for (i = 0; i < registerNumber; i++) {
                                                                int word = artReceivePacket_.getData((i / 16) + 2);
                                                                if (word >= 0) {
                                                                    setData(((word >>> (i % 16)) & 0x0001) == 0x0001,
                                                                            relay_,
                                                                            (startAddress + i) / 16,
                                                                            (startAddress + i) % 16);
                                                                }
                                                            }
                                                            break;

                                                        case OnlineArtPacket.COMMAND_READ_REGISTER:
                                                            if (artReceivePacket_.getDataLength() < 2) {
                                                                break;
                                                            }
                                                            startAddress = artReceivePacket_.getData(0)
                                                                    + reserveSendRequestReceiveAddressOffset_;
                                                            registerNumber = Math.min(artReceivePacket_.getData(1),
                                                                    Math.max(0,
                                                                            artReceivePacket_.getDataLength() - 2));
                                                            for (i = 0; i < registerNumber; i++) {
                                                                int word = artReceivePacket_.getData(i + 2);
                                                                if (word >= 0) {
                                                                    setData(word, register_, startAddress + i);
                                                                }
                                                            }
                                                            break;

                                                        case OnlineArtPacket.COMMAND_WRITE_RELAY:
                                                            break;

                                                        case OnlineArtPacket.COMMAND_WRITE_REGISTER:
                                                            break;
                                                    }

                                                    // notify
                                                    for (OnlineArtListener listener : eventListenerList_
                                                            .getListeners(OnlineArtListener.class)) {
                                                        listener.receiveResponseOnlineArt(
                                                                artReceivePacket_.getDestination(),
                                                                artReceivePacket_.getSource(),
                                                                artReceivePacket_.getDataType(),
                                                                artReceivePacket_.getCommand());
                                                    }
                                                    break;

                                                case OnlineArtPacket.DATATYPE_EXCEPTION_RESPONSE:
                                                    String exMsg = "Exception response from unit "
                                                            + artReceivePacket_.getSource() + " (command=0x"
                                                            + Integer.toHexString(artReceivePacket_.getCommand()) + ")";
                                                    write(FUNCTION_NAME, exMsg, true);
                                                    notifyError("exception_response", exMsg);
                                                    break;
                                            }
                                        } else if (linkTriggerUnitNumber_ > 0) {
                                            if ((artReceivePacket_.getDestination() == linkTriggerUnitNumber_)
                                                    && (artReceivePacket_
                                                            .getDataType() == OnlineArtPacket.DATATYPE_RESPONSE)) {
                                                artSendRequestPacket_.setSendRequestTrigger(true);
                                            }
                                        }
                                    }
                                }
                                }
                            }
                        }

                        // send
                        BufferedOutputStream out = outputStream_;
                        if (out != null) {
                            if (linkUnitNumber_ > 0) {
                                // synchronize
                                if ((linkUnitNumber_ == 1)
                                        && (artSendRequestPacket_.isSendRequestTrigger()
                                                || ((currentTimeNanos
                                                        - linkSynchronizeTime_) >= (lineOneCycleTime_
                                                                * 100_000_000L)))) {
                                    artSendMasterPacket_.setSentTimeNanos(currentTimeNanos);
                                    artSendMasterPacket_.makeSynchronizeRequest(linkUnitNumber_, linkMaxUnitNumber_,
                                            linkBaseTime_, linkDelayTime_, linkRetryNumber_, linkMaxRegisterNumber_,
                                            linkConnectionUnits_);
                                    for (i = 0; i < artSendMasterPacket_.getIndex(); i++) {
                                        out.write(artSendMasterPacket_.getBuffer(i));
                                    }
                                    out.flush();
                                    lastIoError = null;
                                    linkSynchronizeTime_ = currentTimeNanos;
                                    linkRequestWaitTime_ = (long) linkBaseTime_ + linkDelayTime_;
                                    linkSendWaitTime_ = ((long) linkRetryNumber_ + 1L)
                                            * ((long) linkBaseTime_ + linkDelayTime_) * linkUnitNumber_;
                                    linkSendDelayTime_ = linkDelayTime_;
                                    lineOneCycleTime_ = ((long) linkRetryNumber_ + 1L)
                                            * ((long) linkBaseTime_ + linkDelayTime_) * (linkMaxUnitNumber_ + 2L);
                                    artSendMasterPacket_.setMaxRegisterNumber(linkMaxRegisterNumber_);
                                    artSendRequestPacket_.setMaxRegisterNumber(linkMaxRegisterNumber_);
                                    artSendRequestPacket_.setSendRequest(true);
                                    artSendRequestPacket_.setSendRequestTrigger(true);
                                    artSendResponsePacket_.setMaxRegisterNumber(linkMaxRegisterNumber_);
                                    artSendResponsePacket_.setSendRequest(false);
                                    retryNumber = 0;
                                    if (connectionUnits == connectionUnitsLast) {
                                        linkConnectionUnits_ = connectionUnits;
                                    }
                                    connectionUnitsLast = connectionUnits;
                                    connectionUnits = 0x0001;

                                    // notify
                                    for (OnlineArtListener listener : eventListenerList_
                                            .getListeners(OnlineArtListener.class)) {
                                        listener.sendRequestOnlineArt(artSendMasterPacket_.getDestination(),
                                                artSendMasterPacket_.getSource(), artSendMasterPacket_.getDataType(),
                                                artSendMasterPacket_.getCommand());
                                    }
                                }

                                // response
                                if (artSendResponsePacket_.isSendRequest()) {
                                    artSendResponsePacket_.setSentTimeNanos(currentTimeNanos);
                                    for (i = 0; i < artSendResponsePacket_.getIndex(); i++) {
                                        out.write(artSendResponsePacket_.getBuffer(i));
                                    }
                                    out.flush();
                                    lastIoError = null;
                                    if (linkTriggerUnitNumber_ > 0) {
                                        if (artReceivePacket_.getSource() == linkTriggerUnitNumber_) {
                                            artSendRequestPacket_.setSendRequestTrigger(true);
                                        }
                                    }
                                    artSendResponsePacket_.setSendRequest(false);

                                    // notify
                                    for (OnlineArtListener listener : eventListenerList_
                                            .getListeners(OnlineArtListener.class)) {
                                        listener.sendResponseOnlineArt(artSendResponsePacket_.getDestination(),
                                                artSendResponsePacket_.getSource(),
                                                artSendResponsePacket_.getDataType(),
                                                artSendResponsePacket_.getCommand());
                                    }
                                }

                                // request
                                if (artSendRequestPacket_.isSendRequest()) {
                                    long elapsedSinceSync = currentTimeNanos - linkSynchronizeTime_;
                                    if (artSendRequestPacket_.isSendRequestTrigger()
                                            || ((elapsedSinceSync > (linkSendWaitTime_ * 100_000_000L))
                                                    && (elapsedSinceSync < (lineOneCycleTime_ * 100_000_000L)))) {
                                        artSendRequestPacket_.setSentTimeNanos(currentTimeNanos);
                                        if (artSendRequestPacket_.isDivided()) {
                                            artSendRequestPacket_.makeDivided(relay_, register_);
                                        } else {
                                            switch (reserveSendRequestCommand_) {
                                                case OnlineArtPacket.COMMAND_READ_RELAY:
                                                    artSendRequestPacket_.makeReadRelayRequest(
                                                            reserveSendRequestDestination_, linkUnitNumber_,
                                                            reserveSendRequestStartAddress_,
                                                            reserveSendRequestSendAddressOffset_,
                                                            reserveSendRequestRegisterNumber_);
                                                    reserveSendRequestCommand_ = 0;
                                                    break;

                                                case OnlineArtPacket.COMMAND_READ_REGISTER:
                                                    artSendRequestPacket_.makeReadRegisterRequest(
                                                            reserveSendRequestDestination_, linkUnitNumber_,
                                                            reserveSendRequestStartAddress_,
                                                            reserveSendRequestSendAddressOffset_,
                                                            reserveSendRequestRegisterNumber_);
                                                    reserveSendRequestCommand_ = 0;
                                                    break;

                                                case OnlineArtPacket.COMMAND_WRITE_RELAY:
                                                    artSendRequestPacket_.makeWriteRelayRequest(
                                                            reserveSendRequestDestination_, linkUnitNumber_,
                                                            reserveSendRequestStartAddress_,
                                                            reserveSendRequestSendAddressOffset_,
                                                            reserveSendRequestRegisterNumber_, relay_);
                                                    reserveSendRequestCommand_ = 0;
                                                    break;

                                                case OnlineArtPacket.COMMAND_WRITE_REGISTER:
                                                    artSendRequestPacket_.makeWriteRegisterRequest(
                                                            reserveSendRequestDestination_, linkUnitNumber_,
                                                            reserveSendRequestStartAddress_,
                                                            reserveSendRequestSendAddressOffset_,
                                                            reserveSendRequestRegisterNumber_, register_);
                                                    reserveSendRequestCommand_ = 0;
                                                    break;

                                                default:
                                                    artSendRequestPacket_.makeStatusRequest(linkUnitNumber_);
                                                    break;
                                            }
                                        }
                                        for (i = 0; i < artSendRequestPacket_.getIndex(); i++) {
                                            out.write(artSendRequestPacket_.getBuffer(i));
                                        }
                                        out.flush();
                                        lastIoError = null;
                                        artSendRequestPacket_.setSendRequest(false);
                                        artSendRequestPacket_.setSendRequestTrigger(false);

                                        // notify
                                        for (OnlineArtListener listener : eventListenerList_
                                                .getListeners(OnlineArtListener.class)) {
                                            listener.sendRequestOnlineArt(artSendRequestPacket_.getDestination(),
                                                    artSendRequestPacket_.getSource(),
                                                    artSendRequestPacket_.getDataType(),
                                                    artSendRequestPacket_.getCommand());
                                        }
                                    }
                                }

                                // retry
                                if (retryNumber < linkRetryNumber_) {
                                    if ((currentTimeNanos
                                            - artSendRequestPacket_.getSentTimeNanos()) > (linkRequestWaitTime_
                                                    * 100_000_000L)) {
                                        artSendRequestPacket_.setSentTimeNanos(currentTimeNanos);
                                        for (i = 0; i < artSendRequestPacket_.getIndex(); i++) {
                                            out.write(artSendRequestPacket_.getBuffer(i));
                                        }
                                        out.flush();
                                        lastIoError = null;
                                        retryNumber++;

                                        // notify
                                        for (OnlineArtListener listener : eventListenerList_
                                                .getListeners(OnlineArtListener.class)) {
                                            listener.sendRetryOnlineArt(artSendRequestPacket_.getDestination(),
                                                    artSendRequestPacket_.getSource(),
                                                    artSendRequestPacket_.getDataType(),
                                                    artSendRequestPacket_.getCommand());
                                        }
                                    }
                                }
                            }
                        }
                    } catch (IOException ex) {
                        String msg = (ex.getMessage() != null) ? ex.getMessage() : ex.getClass().getSimpleName();
                        if (!msg.equals(lastIoError)) {
                            lastIoError = msg;
                            logException(ex);
                            notifyError("io", msg);
                        }
                    }
                    if (!didWork) {
                        try {
                            TimeUnit.MILLISECONDS.sleep(1L);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                return null;
            }
        };
    }

    private void notifyError(String code, String message) {
        lastError_ = message;
        errorNotifier_.send(ScriptValue.literal(code) + "," + ScriptValue.literal(message));
    }

    private void logError(String message) {
        lastError_ = message;
        write(FUNCTION_NAME, message, true);
    }

    private void logException(Throwable ex) {
        lastError_ = ((ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        writeStackTrace(FUNCTION_NAME, ex);
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    @Override
    public void receiveRequestOnlineArt(final int destination, final int source, final int dataType,
            final int command) {
        receiveRequestNotifier_.send(destination + "," + source + "," + dataType + "," + command);
    }

    @Override
    public void receiveResponseOnlineArt(int destination, int source, int dataType, int command) {
        receiveResponseNotifier_.send(destination + "," + source + "," + dataType + "," + command);
    }

    @Override
    public void sendRequestOnlineArt(int destination, int source, int dataType, int command) {
        sendRequestNotifier_.send(destination + "," + source + "," + dataType + "," + command);
    }

    @Override
    public void sendResponseOnlineArt(int destination, int source, int dataType, int command) {
        sendResponseNotifier_.send(destination + "," + source + "," + dataType + "," + command);
    }

    @Override
    public void sendRetryOnlineArt(int destination, int source, int dataType, int command) {
        sendRetryNotifier_.send(destination + "," + source + "," + dataType + "," + command);
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        receiveRequestNotifier_.setEngine(webEngine());
        receiveResponseNotifier_.setEngine(webEngine());
        sendRequestNotifier_.setEngine(webEngine());
        sendResponseNotifier_.setEngine(webEngine());
        sendRetryNotifier_.setEngine(webEngine());
        errorNotifier_.setEngine(webEngine());
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    @Override
    public void state(State state) {
        receiveRequestNotifier_.setState(state);
        receiveResponseNotifier_.setState(state);
        sendRequestNotifier_.setState(state);
        sendResponseNotifier_.setState(state);
        sendRetryNotifier_.setState(state);
        errorNotifier_.setState(state);
    }

    @Override
    public void close() {
        try {
            // the link loop ends when isExit_ is set : it is set here and not by cleanUp(), so close()
            // can wait the end of the task before it frees the streams and the packets
            isExit_ = true;
            cancelOnFx();

            // the streams and the packets of the unit are freed only when no link task reads them
            // anymore : a task which never ends keeps them and the WebViewer reports it
            if (!awaitTermination(TASK_TERMINATION_MILLIS)) {
                logError(I18N.get(this, "onlineart.stillRunning"));
                return;
            }
            cleanUp();
            receiveRequestNotifier_.clear();
            receiveResponseNotifier_.clear();
            sendRequestNotifier_.clear();
            sendResponseNotifier_.clear();
            sendRetryNotifier_.clear();
            errorNotifier_.clear();
        } finally {
            super.close();
        }
    }

    private void cancelOnFx() {
        if (Platform.isFxApplicationThread()) {
            cancel();
            return;
        }
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.runLater(() -> {
                try {
                    cancel();
                } finally {
                    latch.countDown();
                }
            });
            latch.await(2, TimeUnit.SECONDS);
        } catch (IllegalStateException ignored) {
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * wait the end of the link tasks with the Online Art units
     *
     * @param millis maximum time to wait in milliseconds
     * @return true when no task runs anymore, false when the time is out
     */
    public boolean awaitTermination(int millis) {
        long deadline = System.currentTimeMillis() + millis;

        while (runningTasks_.get() != 0) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(10L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /**
     * JavaScript-facing facade hiding JavaFX {@code Service}, {@code OnlineArtListener}, and lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            OnlineArt.this.licenses();
        }

        public String lastError() {
            return OnlineArt.this.lastError();
        }

        public String status() {
            return OnlineArt.this.status();
        }

        public void setNotifyReceiveRequest(String func) {
            OnlineArt.this.setNotifyReceiveRequest(func);
        }

        public void setNotifyReceiveResponse(String func) {
            OnlineArt.this.setNotifyReceiveResponse(func);
        }

        public void setNotifySendRequest(String func) {
            OnlineArt.this.setNotifySendRequest(func);
        }

        public void setNotifySendResponse(String func) {
            OnlineArt.this.setNotifySendResponse(func);
        }

        public void setNotifySendRetry(String func) {
            OnlineArt.this.setNotifySendRetry(func);
        }

        public void setNotifyError(String func) {
            OnlineArt.this.setNotifyError(func);
        }

        public String getPortNames() {
            return OnlineArt.this.getPortNames();
        }

        public Boolean openSerial(String portName, int baudRate)
                throws IOException, NoSuchPortException, PortInUseException, UnsupportedCommOperationException {
            return OnlineArt.this.openSerial(portName, baudRate);
        }

        public Boolean openSerial(String portName, int baudRate, int dataBits, int stopBits, int parity)
                throws IOException, NoSuchPortException, PortInUseException, UnsupportedCommOperationException {
            return OnlineArt.this.openSerial(portName, baudRate, dataBits, stopBits, parity);
        }

        public Boolean closeSerial() {
            return OnlineArt.this.closeSerial();
        }

        public Boolean setSerialPort(Object serial) throws IOException {
            return OnlineArt.this.setSerialPortObject(serial);
        }

        public Boolean linkStart(int relayNumber, int registerNumber) {
            return OnlineArt.this.linkStart(relayNumber, registerNumber);
        }

        public Boolean linkStop() {
            return OnlineArt.this.linkStop();
        }

        public Boolean isLinkRunning() {
            return OnlineArt.this.isLinkRunning();
        }

        public Boolean isSerialPortSet() {
            return OnlineArt.this.isSerialPortSet();
        }

        public Integer getRelayCount() {
            return OnlineArt.this.getRelayCount();
        }

        public Integer getRegisterCount() {
            return OnlineArt.this.getRegisterCount();
        }

        public Boolean isCommandBusy() {
            return OnlineArt.this.isCommandBusy();
        }

        public String getRelayAll() {
            return OnlineArt.this.getRelayAll();
        }

        public Boolean setRelayAll(String data) {
            return OnlineArt.this.setRelayAll(data);
        }

        public Boolean getRelayBit(int position, int bit) {
            return OnlineArt.this.getRelayBit(position, bit);
        }

        public Boolean setRelayBit(boolean data, int position, int bit) {
            return OnlineArt.this.setRelayBit(data, position, bit);
        }

        public Integer getRelay(int position) {
            return OnlineArt.this.getRelay(position);
        }

        public Boolean setRelay(int data, int position) {
            return OnlineArt.this.setRelay(data, position);
        }

        public String getRegisterAll() {
            return OnlineArt.this.getRegisterAll();
        }

        public Boolean setRegisterAll(String data) {
            return OnlineArt.this.setRegisterAll(data);
        }

        public Boolean getRegisterBit(int position, int bit) {
            return OnlineArt.this.getRegisterBit(position, bit);
        }

        public Boolean setRegisterBit(boolean data, int position, int bit) {
            return OnlineArt.this.setRegisterBit(data, position, bit);
        }

        public Integer getRegister(int position) {
            return OnlineArt.this.getRegister(position);
        }

        public Boolean setRegister(int data, int position) {
            return OnlineArt.this.setRegister(data, position);
        }

        public Boolean cmdReadRelay(int destination, int startAddress, int receiveAddressOffset,
                int sendAddressOffset, int registerNumber) {
            return OnlineArt.this.cmdReadRelay(
                    destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber);
        }

        public Boolean cmdReadRegister(int destination, int startAddress, int receiveAddressOffset,
                int sendAddressOffset, int registerNumber) {
            return OnlineArt.this.cmdReadRegister(
                    destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber);
        }

        public Boolean cmdWriteRelay(int destination, int startAddress, int receiveAddressOffset,
                int sendAddressOffset, int registerNumber) {
            return OnlineArt.this.cmdWriteRelay(
                    destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber);
        }

        public Boolean cmdWriteRegister(int destination, int startAddress, int receiveAddressOffset,
                int sendAddressOffset, int registerNumber) {
            return OnlineArt.this.cmdWriteRegister(
                    destination, startAddress, receiveAddressOffset, sendAddressOffset, registerNumber);
        }

        public int getUnitNumber() {
            return OnlineArt.this.getUnitNumber();
        }

        public void setUnitNumber(int unitNumber) {
            OnlineArt.this.setUnitNumber(unitNumber);
        }

        public int getMaxUnitNumber() {
            return OnlineArt.this.getMaxUnitNumber();
        }

        public void setMaxUnitNumber(int maxUnitNumber) {
            OnlineArt.this.setMaxUnitNumber(maxUnitNumber);
        }

        public int getBaseTime() {
            return OnlineArt.this.getBaseTime();
        }

        public void setBaseTime(int baseTime) {
            OnlineArt.this.setBaseTime(baseTime);
        }

        public int getDelayTime() {
            return OnlineArt.this.getDelayTime();
        }

        public void setDelayTime(int delayTime) {
            OnlineArt.this.setDelayTime(delayTime);
        }

        public int getRetryNumber() {
            return OnlineArt.this.getRetryNumber();
        }

        public void setRetryNumber(int retryNumber) {
            OnlineArt.this.setRetryNumber(retryNumber);
        }

        public int getReceiveAddressOffset() {
            return OnlineArt.this.getReceiveAddressOffset();
        }

        public void setReceiveAddressOffset(int receiveAddressOffset) {
            OnlineArt.this.setReceiveAddressOffset(receiveAddressOffset);
        }

        public int getSendAddressOffset() {
            return OnlineArt.this.getSendAddressOffset();
        }

        public void setSendAddressOffset(int sendAddressOffset) {
            OnlineArt.this.setSendAddressOffset(sendAddressOffset);
        }

        public int getMaxRegisterNumber() {
            return OnlineArt.this.getMaxRegisterNumber();
        }

        public void setMaxRegisterNumber(int maxRegisterNumber) {
            OnlineArt.this.setMaxRegisterNumber(maxRegisterNumber);
        }

        public int getConnectionUnits() {
            return OnlineArt.this.getConnectionUnits();
        }

        public int getTriggerUnitNumber() {
            return OnlineArt.this.getTriggerUnitNumber();
        }

        public void setTriggerUnitNumber(int triggerUnitNumber) {
            OnlineArt.this.setTriggerUnitNumber(triggerUnitNumber);
        }

        public long getSynchronizeTime() {
            return OnlineArt.this.getSynchronizeTime();
        }

        public long getRequestWaitTime() {
            return OnlineArt.this.getRequestWaitTime();
        }

        public long getSendWaitTime() {
            return OnlineArt.this.getSendWaitTime();
        }

        public long getSendDelayTime() {
            return OnlineArt.this.getSendDelayTime();
        }

        public long getOneCycleTime() {
            return OnlineArt.this.getOneCycleTime();
        }

        public void close() {
            OnlineArt.this.close();
        }
    }

}
