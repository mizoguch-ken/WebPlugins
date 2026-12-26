package ken.mizoguch.webviewer.serial;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import gnu.io.CommPort;
import gnu.io.CommPortIdentifier;
import gnu.io.NoSuchPortException;
import gnu.io.PortInUseException;
import gnu.io.SerialPort;
import gnu.io.SerialPortEvent;
import gnu.io.SerialPortEventListener;
import gnu.io.UnsupportedCommOperationException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TooManyListenersException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import javafx.concurrent.Worker;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.ScriptFunction;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;

/**
 * Serial communication plug-in exposed to the page under {@code "serial"}.
 *
 * <p>Provides a default serial instance directly on {@code serial} as well as named child serial
 * instances managed via {@code serial.create(id)} / {@code serial.create()}.
 *
 * @author mizoguch-ken
 */
public class Serial extends PluginSupport implements SerialPortEventListener {

    private static final String FUNCTION_NAME = "serial";
    public static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.serial.allowRemoteOrigin";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Serial.class);
    private static final int MAX_BUFFER_SIZE = 65536;
    private static final char[] HEX_CHARS = "0123456789ABCDEF".toCharArray();

    private final Object lifecycleLock_ = new Object();
    private final Object readLock_ = new Object();
    private final Object writeLock_ = new Object();

    private volatile SerialPort port_;
    private volatile boolean owner_;
    private volatile BlockingQueue<Integer> data_;
    private volatile InputStream inputStream_;
    private volatile OutputStream outputStream_;
    private volatile Charset charset_;
    private volatile String newLineCharacter_;

    private final String instanceId_;
    private final Serial root_;
    private final InstanceRegistry<Serial> registry_;

    private final ScriptNotifier notifyDataAvailable_;
    private final ScriptNotifier notifyOutputEmpty_;
    private final ScriptNotifier notifyBreakInterrupt_;
    private final ScriptNotifier notifyCarrierDetect_;
    private final ScriptNotifier notifyCTS_;
    private final ScriptNotifier notifyDSR_;
    private final ScriptNotifier notifyFramingError_;
    private final ScriptNotifier notifyOverrunError_;
    private final ScriptNotifier notifyParityError_;
    private final ScriptNotifier notifyRingIndicator_;
    private final ScriptNotifier[] notifiers_;

    private final Gson gson_ = new Gson();
    private volatile String lastError_;
    private final JsApi jsApi_;
    private final InstanceJsApi instanceJsApi_;

    /**
     * Creates the root {@link Serial} plug-in instance.
     */
    public Serial() {
        this(null, null);
    }

    @SuppressWarnings("this-escape")
    private Serial(Serial root, String instanceId) {
        root_ = root;
        instanceId_ = instanceId;
        registry_ = (root == null)
                ? new InstanceRegistry<>(this, "serial-", id -> new Serial(this, id), this::logError)
                : null;
        jsApi_ = (root == null) ? new JsApi() : null;
        instanceJsApi_ = (root == null) ? null : new InstanceJsApi();

        port_ = null;
        owner_ = false;
        data_ = null;
        inputStream_ = null;
        outputStream_ = null;
        charset_ = StandardCharsets.UTF_8;
        newLineCharacter_ = "\n";

        notifyDataAvailable_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.dataAvailable.dropped"));
        notifyOutputEmpty_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.outputEmpty.dropped"));
        notifyBreakInterrupt_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.breakInterrupt.dropped"));
        notifyCarrierDetect_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.carrierDetect.dropped"));
        notifyCTS_ = new ScriptNotifier(this, () -> I18N.get(this, "serial.notify.cts.dropped"));
        notifyDSR_ = new ScriptNotifier(this, () -> I18N.get(this, "serial.notify.dsr.dropped"));
        notifyFramingError_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.framingError.dropped"));
        notifyOverrunError_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.overrunError.dropped"));
        notifyParityError_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.parityError.dropped"));
        notifyRingIndicator_ = new ScriptNotifier(this,
                () -> I18N.get(this, "serial.notify.ringIndicator.dropped"));
        notifiers_ = new ScriptNotifier[]{
            notifyDataAvailable_, notifyOutputEmpty_, notifyBreakInterrupt_,
            notifyCarrierDetect_, notifyCTS_, notifyDSR_,
            notifyFramingError_, notifyOverrunError_, notifyParityError_,
            notifyRingIndicator_
        };
    }

    /**
     * Returns the identifier of a named child serial instance, or {@code null} on the default instance.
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
     * Creates and registers a new named serial port instance with an auto-generated ID.
     *
     * @return JS API handle for the new serial instance, or {@code null} when the limit is reached
     */
    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        Serial serial = registry_.create();
        return (serial != null) ? serial.instanceJsApi_ : null;
    }

    /**
     * Returns an existing serial port instance for {@code id}, or creates and registers a new one.
     *
     * @param id instance identifier (1..128 characters, trimmed, no control characters)
     * @return JS API handle for the serial instance, or {@code null} on invalid ID or limit overflow
     */
    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        Serial serial = registry_.create(id);
        return (serial != null) ? serial.instanceJsApi_ : null;
    }

    /**
     * Looks up a registered serial port instance by ID.
     *
     * @param id instance identifier
     * @return JS API handle, or {@code null} if not registered or invalid ID
     */
    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        Serial serial = registry_.get(id);
        return (serial != null) ? serial.instanceJsApi_ : null;
    }

    /**
     * Checks whether a named serial port instance with {@code id} exists.
     *
     * @param id instance identifier
     * @return {@code true} if registered
     */
    public Boolean has(String id) {
        return (registry_ != null) && registry_.has(id);
    }

    /**
     * Returns registered serial port instance IDs as a JSON string array.
     *
     * @return JSON array of instance IDs
     */
    public String list() {
        return gson_.toJson((registry_ != null) ? registry_.listIds() : List.of());
    }

    /**
     * Closes and removes the named serial port instance identified by {@code id}.
     *
     * @param id instance identifier
     * @return {@code true} if the instance existed and was closed
     */
    public Boolean remove(String id) {
        return (registry_ != null) && registry_.remove(id);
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
     * Returns a compact JSON status snapshot of current serial state and configuration.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        if (instanceId_ != null) {
            status.addProperty("id", instanceId_);
        }
        status.addProperty("opened", isOpen());
        status.addProperty("portName", getName());
        status.addProperty("baudRate", getBaudRate());
        status.addProperty("charset", getCharset());
        status.addProperty("newLine", getNewLineCharacter());
        status.addProperty("available", available());
        status.addProperty("lastError", lastError_);
        if (registry_ != null) {
            JsonArray instances = new JsonArray();
            for (String id : registry_.listIds()) {
                instances.add(id);
            }
            status.add("instances", instances);
        }
        return gson_.toJson(status);
    }

    /**
     *
     * @param state
     */
    public void setState(Worker.State state) {
        state(state);
    }

    /**
     *
     * @return
     */
    public SerialPort getSerialPort() {
        synchronized (lifecycleLock_) {
            SerialPort port = port_;
            if (port != null) {
                port.notifyOnDataAvailable(false);
                port.notifyOnOutputEmpty(false);
                port.notifyOnBreakInterrupt(false);
                port.notifyOnCarrierDetect(false);
                port.notifyOnCTS(false);
                port.notifyOnDSR(false);
                port.notifyOnFramingError(false);
                port.notifyOnOverrunError(false);
                port.notifyOnParityError(false);
                port.notifyOnRingIndicator(false);
                port.removeEventListener();
            }

            OutputStream writer;
            synchronized (writeLock_) {
                writer = outputStream_;
                outputStream_ = null;
            }
            if (writer != null) {
                try {
                    writer.close();
                } catch (IOException ex) {
                    writeStackTrace(functionName(), ex);
                }
            }

            InputStream reader = inputStream_;
            inputStream_ = null;
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ex) {
                    writeStackTrace(functionName(), ex);
                }
            }

            synchronized (readLock_) {
                BlockingQueue<Integer> data = data_;
                data_ = null;
                if (data != null) {
                    data.clear();
                }
            }
            return port;
        }
    }

    /**
     *
     * @return
     */
    public String getPortNames() {
        List<String> retPortName = new ArrayList<>();

        for (Enumeration<?> enm = CommPortIdentifier.getPortIdentifiers();
                enm.hasMoreElements();) {
            if (enm.nextElement() instanceof CommPortIdentifier identifier) {
                // get port of list
                // true = used / false = unused
                // add port
                if (!identifier.isCurrentlyOwned()) {
                    retPortName.add(identifier.getName());
                }
            }
        }
        return gson_.toJson(retPortName);
    }

    /**
     * Lists detected ports with ownership details as a JSON array of {@code {name, isCurrentlyOwned, owner}}.
     *
     * @return JSON array of port descriptor objects
     */
    public String getPortDetails() {
        JsonArray details = new JsonArray();

        for (Enumeration<?> enm = CommPortIdentifier.getPortIdentifiers(); enm.hasMoreElements();) {
            if (enm.nextElement() instanceof CommPortIdentifier identifier) {
                JsonObject obj = new JsonObject();
                obj.addProperty("name", identifier.getName());
                obj.addProperty("isCurrentlyOwned", identifier.isCurrentlyOwned());
                obj.addProperty("owner", identifier.getCurrentOwner());
                details.add(obj);
            }
        }
        return gson_.toJson(details);
    }

    /**
     *
     * @return
     */
    public String getName() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.getName();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Integer getBaudRate() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.getBaudRate();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Integer getDataBits() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.getDataBits();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Double getStopBits() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            switch (port.getStopBits()) {
                case SerialPort.STOPBITS_1:
                    return 1.0;
                case SerialPort.STOPBITS_2:
                    return 2.0;
                case SerialPort.STOPBITS_1_5:
                    return 1.5;
                default:
                    return null;
            }
        }
        return null;
    }

    /**
     *
     * @return
     */
    public String getParity() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            switch (port.getParity()) {
                case SerialPort.PARITY_NONE:
                    return "NONE";
                case SerialPort.PARITY_ODD:
                    return "ODD";
                case SerialPort.PARITY_EVEN:
                    return "EVEN";
                case SerialPort.PARITY_MARK:
                    return "MARK";
                case SerialPort.PARITY_SPACE:
                    return "SPACE";
                default:
                    return null;
            }
        }
        return null;
    }

    /**
     *
     * @param rtscts_in
     * @param rtscts_out
     * @param xonxoff_in
     * @param xonxoff_out
     * @throws UnsupportedCommOperationException
     */
    public void setFlowControlMode(boolean rtscts_in, boolean rtscts_out, boolean xonxoff_in, boolean xonxoff_out)
            throws UnsupportedCommOperationException {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            int flowcontrol = SerialPort.FLOWCONTROL_NONE;

            if (rtscts_in) {
                flowcontrol += SerialPort.FLOWCONTROL_RTSCTS_IN;
            }
            if (rtscts_out) {
                flowcontrol += SerialPort.FLOWCONTROL_RTSCTS_OUT;
            }
            if (xonxoff_in) {
                flowcontrol += SerialPort.FLOWCONTROL_XONXOFF_IN;
            }
            if (xonxoff_out) {
                flowcontrol += SerialPort.FLOWCONTROL_XONXOFF_OUT;
            }

            port.setFlowControlMode(flowcontrol);
        }
    }

    /**
     *
     * @return
     */
    public String getFlowControlMode() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            int mode = port.getFlowControlMode();
            HashMap<String, Boolean> flowcontrol = new HashMap<>();

            flowcontrol.put("NONE", mode == SerialPort.FLOWCONTROL_NONE);
            flowcontrol.put("RTSCTS_IN", (mode & SerialPort.FLOWCONTROL_RTSCTS_IN) > 0);
            flowcontrol.put("RTSCTS_OUT", (mode & SerialPort.FLOWCONTROL_RTSCTS_OUT) > 0);
            flowcontrol.put("XONXOFF_IN", (mode & SerialPort.FLOWCONTROL_XONXOFF_IN) > 0);
            flowcontrol.put("XONXOFF_OUT", (mode & SerialPort.FLOWCONTROL_XONXOFF_OUT) > 0);

            return gson_.toJson(flowcontrol);
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean isDTR() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isDTR();
        }
        return null;
    }

    /**
     *
     * @param state
     */
    public void setDTR(boolean state) {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.setDTR(state);
        }
    }

    /**
     *
     * @return
     */
    public Boolean isRTS() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isRTS();
        }
        return null;
    }

    /**
     *
     * @param state
     */
    public void setRTS(boolean state) {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.setRTS(state);
        }
    }

    /**
     *
     * @return
     */
    public Boolean isCTS() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isCTS();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean isDSR() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isDSR();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean isCD() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isCD();
        }
        return null;
    }

    /**
     *
     * @return
     */
    public Boolean isRI() {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            return port.isRI();
        }
        return null;
    }

    /**
     *
     * @param duration
     */
    public void sendBreak(int duration) {
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.sendBreak(duration);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyDataAvailable(String func) {
        notifyDataAvailable_.setFunction(scriptFunction(func));
    }

    /**
     *
     * @param func
     */
    public void setNotifyOutputEmpty(String func) {
        notifyOutputEmpty_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnOutputEmpty(notifyOutputEmpty_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyBreakInterrupt(String func) {
        notifyBreakInterrupt_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnBreakInterrupt(notifyBreakInterrupt_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyCarrierDetect(String func) {
        notifyCarrierDetect_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnCarrierDetect(notifyCarrierDetect_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyCTS(String func) {
        notifyCTS_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnCTS(notifyCTS_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyDSR(String func) {
        notifyDSR_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnDSR(notifyDSR_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyFramingError(String func) {
        notifyFramingError_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnFramingError(notifyFramingError_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyOverrunError(String func) {
        notifyOverrunError_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnOverrunError(notifyOverrunError_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyParityError(String func) {
        notifyParityError_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnParityError(notifyParityError_.function() != null);
        }
    }

    /**
     *
     * @param func
     */
    public void setNotifyRingIndicator(String func) {
        notifyRingIndicator_.setFunction(scriptFunction(func));
        SerialPort port = port_;
        if (owner_ && (port != null)) {
            port.notifyOnRingIndicator(notifyRingIndicator_.function() != null);
        }
    }

    /**
     * check the name of a js function : the name is used with the arguments of a
     * notification to build the script of the web page, so a name which comes from a page
     * can not carry an other javascript
     *
     * @param func js function name
     * @return true when the name can be used to build a script
     */
    static boolean isScriptFunction(String func) {
        return (func != null) && ScriptFunction.isValid(func);
    }

    /**
     *
     * @param name
     * @param baud
     * @param databits
     * @param stopbits
     * @param parity
     * @return
     * @throws java.util.TooManyListenersException
     * @throws java.io.IOException
     * @throws gnu.io.NoSuchPortException
     * @throws gnu.io.PortInUseException
     * @throws gnu.io.UnsupportedCommOperationException
     */
    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        logError(I18N.get(this, "serial.origin.remoteBlocked"));
        return false;
    }

    public Boolean open(String name, int baud, int databits, double stopbits, String parity)
            throws TooManyListenersException, IOException, NoSuchPortException, PortInUseException,
            UnsupportedCommOperationException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (lifecycleLock_) {
            if (owner_) {
                logError(I18N.get(this, "serial.alreadyOpen"));
                return false;
            }
            if ((name == null) || name.trim().isEmpty() || (baud <= 0) || !Double.isFinite(stopbits)
                    || (parity == null)) {
                logError(I18N.get(this, "serial.arg.incorrect"));
                return false;
            }

            int dataBitsParam;
            switch (databits) {
                case 5:
                    dataBitsParam = SerialPort.DATABITS_5;
                    break;
                case 6:
                    dataBitsParam = SerialPort.DATABITS_6;
                    break;
                case 7:
                    dataBitsParam = SerialPort.DATABITS_7;
                    break;
                case 8:
                    dataBitsParam = SerialPort.DATABITS_8;
                    break;
                default:
                    logError(I18N.get(this, "serial.arg.incorrect"));
                    return false;
            }

            long scaledStop = Math.round(stopbits * 10.0);
            if (Math.abs((stopbits * 10.0) - scaledStop) >= 1e-6) {
                logError(I18N.get(this, "serial.arg.incorrect"));
                return false;
            }
            int stopBitsParam;
            switch ((int) scaledStop) {
                case 10:
                    stopBitsParam = SerialPort.STOPBITS_1;
                    break;
                case 15:
                    stopBitsParam = SerialPort.STOPBITS_1_5;
                    break;
                case 20:
                    stopBitsParam = SerialPort.STOPBITS_2;
                    break;
                default:
                    logError(I18N.get(this, "serial.arg.incorrect"));
                    return false;
            }

            int parityParam;
            switch (parity.trim().toUpperCase(Locale.ROOT)) {
                case "NONE":
                    parityParam = SerialPort.PARITY_NONE;
                    break;
                case "ODD":
                    parityParam = SerialPort.PARITY_ODD;
                    break;
                case "EVEN":
                    parityParam = SerialPort.PARITY_EVEN;
                    break;
                case "MARK":
                    parityParam = SerialPort.PARITY_MARK;
                    break;
                case "SPACE":
                    parityParam = SerialPort.PARITY_SPACE;
                    break;
                default:
                    logError(I18N.get(this, "serial.arg.incorrect"));
                    return false;
            }

            CommPortIdentifier id = CommPortIdentifier.getPortIdentifier(name.trim());
            CommPort com = id.open(portOwnerName(), -1);
            if (!(com instanceof SerialPort)) {
                if (com != null) {
                    com.close();
                }
                logError(I18N.get(this, "serial.unsupported"));
                return false;
            }
            port_ = (SerialPort) com;

            boolean configured = false;
            try {
                port_.setSerialPortParams(baud, dataBitsParam, stopBitsParam, parityParam);
                port_.setFlowControlMode(SerialPort.FLOWCONTROL_NONE);
                InputStream in = port_.getInputStream();
                OutputStream out = port_.getOutputStream();
                inputStream_ = in;
                synchronized (writeLock_) {
                    outputStream_ = out;
                }

                // input buffer clear
                byte[] drain = new byte[256];
                while (in.available() > 0) {
                    int n = in.read(drain, 0, Math.min(drain.length, in.available()));
                    if (n <= 0) {
                        break;
                    }
                }

                BlockingQueue<Integer> queue = new LinkedBlockingQueue<>(MAX_BUFFER_SIZE);
                synchronized (readLock_) {
                    data_ = queue;
                }

                port_.addEventListener(this);
                port_.notifyOnDataAvailable(true);
                port_.notifyOnOutputEmpty(notifyOutputEmpty_.function() != null);
                port_.notifyOnBreakInterrupt(notifyBreakInterrupt_.function() != null);
                port_.notifyOnCarrierDetect(notifyCarrierDetect_.function() != null);
                port_.notifyOnCTS(notifyCTS_.function() != null);
                port_.notifyOnDSR(notifyDSR_.function() != null);
                port_.notifyOnFramingError(notifyFramingError_.function() != null);
                port_.notifyOnOverrunError(notifyOverrunError_.function() != null);
                port_.notifyOnParityError(notifyParityError_.function() != null);
                port_.notifyOnRingIndicator(notifyRingIndicator_.function() != null);

                owner_ = true;
                configured = true;
                return true;
            } finally {
                if (!configured) {
                    closeSelf();
                }
            }
        }
    }

    private String portOwnerName() {
        return (instanceId_ == null) ? "WebSerial" : ("WebSerial:" + instanceId_);
    }

    /**
     *
     * @return
     */
    public Boolean isOpen() {
        return owner_ && (port_ != null);
    }

    /**
     *
     * @param charsetName
     * @return
     */
    public Boolean setCharset(String charsetName) {
        if ((charsetName == null) || charsetName.trim().isEmpty()) {
            logError(I18N.get(this, "serial.charset.incorrect"));
            return false;
        }
        try {
            charset_ = Charset.forName(charsetName.trim());
            return true;
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ex) {
            logException(ex);
            return false;
        }
    }

    /**
     *
     * @return
     */
    public String getCharset() {
        return charset_.name();
    }

    /**
     *
     * @param nl
     * @return
     */
    public Boolean setNewLineCharacter(String nl) {
        if ((nl == null) || nl.isEmpty()) {
            logError(I18N.get(this, "serial.newLine.incorrect"));
            return false;
        }
        newLineCharacter_ = nl;
        return true;
    }

    /**
     *
     * @return
     */
    public String getNewLineCharacter() {
        return newLineCharacter_;
    }

    /**
     *
     */
    public void clear() {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data != null) {
                data.clear();
            }
        }
    }

    /**
     *
     * @return
     */
    public Integer available() {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data != null) {
                return data.size();
            }
            return null;
        }
    }

    /**
     *
     * @return
     */
    public Integer read() {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data != null) {
                return data.poll();
            }
            return null;
        }
    }

    /**
     *
     * @param maxBytes
     * @return
     */
    public String readBytes(Integer maxBytes) {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data == null) {
                return null;
            }
            if ((maxBytes != null) && (maxBytes <= 0)) {
                return "[]";
            }
            int limit = (maxBytes == null) ? data.size() : maxBytes;
            List<Integer> list = new ArrayList<>();
            while (list.size() < limit) {
                Integer b = data.poll();
                if (b == null) {
                    break;
                }
                list.add(b & 0xFF);
            }
            return gson_.toJson(list);
        }
    }

    /**
     *
     * @param jsonArray
     * @return
     * @throws java.io.IOException
     */
    public Boolean writeBytes(String jsonArray) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        if ((outputStream_ == null) || (jsonArray == null)) {
            return false;
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(jsonArray);
        } catch (JsonSyntaxException ex) {
            logException(ex);
            return false;
        }
        if ((parsed == null) || !parsed.isJsonArray()) {
            logError(I18N.get(this, "serial.byteArray.incorrect"));
            return false;
        }
        JsonArray array = parsed.getAsJsonArray();
        byte[] bytes = new byte[array.size()];
        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if ((el == null) || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                logError(I18N.get(this, "serial.byteValue.incorrect", i));
                return false;
            }
            double d = el.getAsDouble();
            if (!Double.isFinite(d) || (d != Math.rint(d)) || (d < 0) || (d > 255)) {
                logError(I18N.get(this, "serial.byteValue.outOfRange", i));
                return false;
            }
            bytes[i] = (byte) ((int) d);
        }
        synchronized (writeLock_) {
            OutputStream out = outputStream_;
            if (out == null) {
                return false;
            }
            out.write(bytes);
            out.flush();
            return true;
        }
    }

    /**
     *
     * @param maxBytes
     * @return
     */
    public String readHex(Integer maxBytes) {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data == null) {
                return null;
            }
            if ((maxBytes != null) && (maxBytes <= 0)) {
                return "";
            }
            int limit = (maxBytes == null) ? data.size() : maxBytes;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < limit; i++) {
                Integer b = data.poll();
                if (b == null) {
                    break;
                }
                int v = b & 0xFF;
                sb.append(HEX_CHARS[(v >>> 4) & 0x0F]).append(HEX_CHARS[v & 0x0F]);
            }
            return sb.toString();
        }
    }

    /**
     *
     * @param hex
     * @return
     * @throws java.io.IOException
     */
    public Boolean writeHex(String hex) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        if ((outputStream_ == null) || (hex == null)) {
            return false;
        }
        StringBuilder cleaned = new StringBuilder(hex.length());
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            if ((c != ' ') && (c != '\t') && (c != '\r') && (c != '\n')) {
                cleaned.append(c);
            }
        }
        if ((cleaned.length() == 0) || ((cleaned.length() % 2) != 0)) {
            logError(I18N.get(this, "serial.hex.incorrect"));
            return false;
        }
        byte[] bytes = new byte[cleaned.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int hi = Character.digit(cleaned.charAt(i * 2), 16);
            int lo = Character.digit(cleaned.charAt((i * 2) + 1), 16);
            if ((hi < 0) || (lo < 0)) {
                logError(I18N.get(this, "serial.hex.charIncorrect"));
                return false;
            }
            bytes[i] = (byte) ((hi << 4) | lo);
        }
        synchronized (writeLock_) {
            OutputStream out = outputStream_;
            if (out == null) {
                return false;
            }
            out.write(bytes);
            out.flush();
            return true;
        }
    }

    /**
     *
     * @param maxBytes
     * @return
     */
    public String readString(Integer maxBytes) {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data == null) {
                return null;
            }
            if ((maxBytes != null) && (maxBytes <= 0)) {
                return "";
            }
            int limit = (maxBytes == null) ? data.size() : maxBytes;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            for (int i = 0; i < limit; i++) {
                Integer b = data.poll();
                if (b == null) {
                    break;
                }
                baos.write(b & 0xFF);
            }
            return new String(baos.toByteArray(), charset_);
        }
    }

    /**
     *
     * @return
     */
    public String readLine() {
        synchronized (readLock_) {
            BlockingQueue<Integer> data = data_;
            if (data == null) {
                return null;
            }
            Charset cs = charset_;
            byte[] delim = newLineCharacter_.getBytes(cs);
            if (delim.length == 0) {
                return null;
            }
            int[] lps = buildKmpPrefix(delim);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int matched = 0;
            int totalSeen = 0;
            boolean found = false;
            for (Integer b : data) {
                if (b == null) {
                    continue;
                }
                byte val = (byte) (b & 0xFF);
                baos.write(val);
                totalSeen++;
                while ((matched > 0) && (val != delim[matched])) {
                    matched = lps[matched - 1];
                }
                if (val == delim[matched]) {
                    matched++;
                    if (matched == delim.length) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                return null;
            }
            for (int i = 0; i < totalSeen; i++) {
                data.poll();
            }
            return new String(baos.toByteArray(), 0, totalSeen - delim.length, cs);
        }
    }

    private static int[] buildKmpPrefix(byte[] pattern) {
        int[] lps = new int[pattern.length];
        int len = 0;
        for (int i = 1; i < pattern.length; ) {
            if (pattern[i] == pattern[len]) {
                lps[i++] = ++len;
            } else if (len > 0) {
                len = lps[len - 1];
            } else {
                lps[i++] = 0;
            }
        }
        return lps;
    }

    /**
     *
     * @param text
     * @return
     * @throws java.io.IOException
     */
    public Boolean write(String text) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (text == null) {
            return false;
        }
        synchronized (writeLock_) {
            OutputStream out = outputStream_;
            if (out == null) {
                return false;
            }
            out.write(text.getBytes(charset_));
            out.flush();
            return true;
        }
    }

    /**
     *
     * @param text
     * @return
     * @throws java.io.IOException
     */
    public Boolean writeLine(String text) throws IOException {
        if (text == null) {
            return false;
        }
        return write(text + newLineCharacter_);
    }

    /**
     *
     * @return
     */
    public Boolean isOwned() {
        return owner_;
    }

    /**
     *
     * @param spe
     */
    @Override
    public void serialEvent(SerialPortEvent spe) {
        switch (spe.getEventType()) {
            case SerialPortEvent.DATA_AVAILABLE:
                dataAvailable(spe);
                break;
            case SerialPortEvent.OUTPUT_BUFFER_EMPTY:
                outputBufferEmpty(spe);
                break;
            case SerialPortEvent.BI:
                breakInterrupt(spe);
                break;
            case SerialPortEvent.CD:
                carrierDetect(spe);
                break;
            case SerialPortEvent.CTS:
                clearToSend(spe);
                break;
            case SerialPortEvent.DSR:
                dataSetReady(spe);
                break;
            case SerialPortEvent.FE:
                framingError(spe);
                break;
            case SerialPortEvent.OE:
                overrunError(spe);
                break;
            case SerialPortEvent.PE:
                parityError(spe);
                break;
            case SerialPortEvent.RI:
                ringIndicator(spe);
                break;
            default:
                break;
        }
    }

    /**
     * dataAvailable
     *
     * @param spe
     */
    protected void dataAvailable(SerialPortEvent spe) {
        BlockingQueue<Integer> data = data_;
        InputStream in = inputStream_;
        boolean received = false;
        if ((data != null) && (in != null)) {
            try {
                byte[] buf = new byte[4096];
                while (in.available() > 0) {
                    int n = in.read(buf, 0, Math.min(buf.length, in.available()));
                    if (n <= 0) {
                        break;
                    }
                    for (int i = 0; i < n; i++) {
                        data.offer(buf[i] & 0xFF);
                        received = true;
                    }
                }
            } catch (IOException ex) {
                writeStackTrace(functionName(), ex);
            }
        }
        if (received) {
            notifyDataAvailable_.send();
        }
    }

    /**
     * outputBufferEmpty
     *
     * @param spe
     */
    protected void outputBufferEmpty(SerialPortEvent spe) {
        notifyOutputEmpty_.send();
    }

    /**
     * breakInterrupt
     *
     * @param spe
     */
    protected void breakInterrupt(SerialPortEvent spe) {
        notifyBreakInterrupt_.send();
    }

    /**
     * carrierDetect
     *
     * @param spe
     */
    protected void carrierDetect(SerialPortEvent spe) {
        SerialPort port = port_;
        if (port != null) {
            notifyCarrierDetect_.send(String.valueOf(port.isCD()));
        }
    }

    /**
     * clearToSend
     *
     * @param spe
     */
    protected void clearToSend(SerialPortEvent spe) {
        SerialPort port = port_;
        if (port != null) {
            notifyCTS_.send(String.valueOf(port.isCTS()));
        }
    }

    /**
     * dataSetReady
     *
     * @param spe
     */
    protected void dataSetReady(SerialPortEvent spe) {
        SerialPort port = port_;
        if (port != null) {
            notifyDSR_.send(String.valueOf(port.isDSR()));
        }
    }

    /**
     * framingError
     *
     * @param spe
     */
    protected void framingError(SerialPortEvent spe) {
        notifyFramingError_.send();
    }

    /**
     * overrunError
     *
     * @param spe
     */
    protected void overrunError(SerialPortEvent spe) {
        notifyOverrunError_.send();
    }

    /**
     * parityError
     *
     * @param spe
     */
    protected void parityError(SerialPortEvent spe) {
        notifyParityError_.send();
    }

    /**
     * ringIndicator
     *
     * @param spe
     */
    protected void ringIndicator(SerialPortEvent spe) {
        SerialPort port = port_;
        if (port != null) {
            notifyRingIndicator_.send(String.valueOf(port.isRI()));
        }
    }

    /**
     *
     * @param webViewer
     */
    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        for (ScriptNotifier notifier : notifiers_) {
            notifier.setEngine(webEngine());
        }
        if (registry_ != null) {
            registry_.initialize(webViewer);
        }
    }

    private void logError(String message) {
        lastError_ = message;
        write(functionName(), message, true);
    }

    private void logException(Throwable ex) {
        lastError_ = ((ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        writeStackTrace(functionName(), ex);
    }

    @Override
    public Object jsApi() {
        return (jsApi_ != null) ? jsApi_ : instanceJsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    /**
     *
     * @return
     */
    @Override
    public String functionName() {
        return (instanceId_ == null) ? FUNCTION_NAME : (FUNCTION_NAME + "[" + instanceId_ + "]");
    }

    /**
     *
     * @param state
     */
    @Override
    public void state(Worker.State state) {
        for (ScriptNotifier notifier : notifiers_) {
            notifier.setState(state);
        }
        if (registry_ != null) {
            registry_.state(state);
        }
    }

    private void closeSelf() {
        synchronized (lifecycleLock_) {
            owner_ = false;

            synchronized (readLock_) {
                BlockingQueue<Integer> data = data_;
                data_ = null;
                if (data != null) {
                    data.clear();
                }
            }

            SerialPort port = port_;
            port_ = null;
            try {
                if (port != null) {
                    port.setRTS(false);
                    port.setDTR(false);

                    port.notifyOnDataAvailable(false);
                    port.notifyOnOutputEmpty(false);
                    port.notifyOnBreakInterrupt(false);
                    port.notifyOnCarrierDetect(false);
                    port.notifyOnCTS(false);
                    port.notifyOnDSR(false);
                    port.notifyOnFramingError(false);
                    port.notifyOnOverrunError(false);
                    port.notifyOnParityError(false);
                    port.notifyOnRingIndicator(false);
                    port.removeEventListener();
                }

                OutputStream writer;
                synchronized (writeLock_) {
                    writer = outputStream_;
                    outputStream_ = null;
                }
                if (writer != null) {
                    try {
                        writer.close();
                    } catch (IOException ex) {
                        logException(ex);
                    }
                }

                InputStream reader = inputStream_;
                inputStream_ = null;
                if (reader != null) {
                    try {
                        reader.close();
                    } catch (IOException ex) {
                        logException(ex);
                    }
                }

                for (ScriptNotifier notifier : notifiers_) {
                    notifier.clear();
                }
            } finally {
                if (port != null) {
                    port.close();
                }
            }
        }
    }

    /**
     * Closes all named child serial instances as well as the default serial instance.
     */
    public void closeAll() {
        if (registry_ != null) {
            registry_.closeAll();
        }
        closeSelf();
    }

    /**
     *
     */
    @Override
    public void close() {
        try {
            closeAll();
        } finally {
            super.close();
        }
    }

    /**
     * Minimal JavaScript-facing facade hiding {@code SerialPortEventListener} and plug-in lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            Serial.this.licenses();
        }

        public InstanceJsApi create() {
            return Serial.this.create();
        }

        public InstanceJsApi create(String id) {
            return Serial.this.create(id);
        }

        public InstanceJsApi get(String id) {
            return Serial.this.get(id);
        }

        public Boolean has(String id) {
            return Serial.this.has(id);
        }

        public String list() {
            return Serial.this.list();
        }

        public Boolean remove(String id) {
            return Serial.this.remove(id);
        }

        public void closeAll() {
            Serial.this.closeAll();
        }

        public String lastError() {
            return Serial.this.lastError();
        }

        public String status() {
            return Serial.this.status();
        }

        public SerialPort getSerialPort() {
            return Serial.this.getSerialPort();
        }

        public String getPortNames() {
            return Serial.this.getPortNames();
        }

        public String getPortDetails() {
            return Serial.this.getPortDetails();
        }

        public String getName() {
            return Serial.this.getName();
        }

        public Integer getBaudRate() {
            return Serial.this.getBaudRate();
        }

        public Integer getDataBits() {
            return Serial.this.getDataBits();
        }

        public Double getStopBits() {
            return Serial.this.getStopBits();
        }

        public String getParity() {
            return Serial.this.getParity();
        }

        public void setFlowControlMode(boolean rtsctsIn, boolean rtsctsOut, boolean xonxoffIn,
                boolean xonxoffOut) throws UnsupportedCommOperationException {
            Serial.this.setFlowControlMode(rtsctsIn, rtsctsOut, xonxoffIn, xonxoffOut);
        }

        public String getFlowControlMode() {
            return Serial.this.getFlowControlMode();
        }

        public Boolean isDTR() {
            return Serial.this.isDTR();
        }

        public void setDTR(boolean state) {
            Serial.this.setDTR(state);
        }

        public Boolean isRTS() {
            return Serial.this.isRTS();
        }

        public void setRTS(boolean state) {
            Serial.this.setRTS(state);
        }

        public Boolean isCTS() {
            return Serial.this.isCTS();
        }

        public Boolean isDSR() {
            return Serial.this.isDSR();
        }

        public Boolean isCD() {
            return Serial.this.isCD();
        }

        public Boolean isRI() {
            return Serial.this.isRI();
        }

        public void sendBreak(int duration) {
            Serial.this.sendBreak(duration);
        }

        public void setNotifyDataAvailable(String func) {
            Serial.this.setNotifyDataAvailable(func);
        }

        public void setNotifyOutputEmpty(String func) {
            Serial.this.setNotifyOutputEmpty(func);
        }

        public void setNotifyBreakInterrupt(String func) {
            Serial.this.setNotifyBreakInterrupt(func);
        }

        public void setNotifyCarrierDetect(String func) {
            Serial.this.setNotifyCarrierDetect(func);
        }

        public void setNotifyCTS(String func) {
            Serial.this.setNotifyCTS(func);
        }

        public void setNotifyDSR(String func) {
            Serial.this.setNotifyDSR(func);
        }

        public void setNotifyFramingError(String func) {
            Serial.this.setNotifyFramingError(func);
        }

        public void setNotifyOverrunError(String func) {
            Serial.this.setNotifyOverrunError(func);
        }

        public void setNotifyParityError(String func) {
            Serial.this.setNotifyParityError(func);
        }

        public void setNotifyRingIndicator(String func) {
            Serial.this.setNotifyRingIndicator(func);
        }

        public Boolean open(String name, int baud, int databits, double stopbits, String parity)
                throws TooManyListenersException, IOException, NoSuchPortException, PortInUseException,
                UnsupportedCommOperationException {
            return Serial.this.open(name, baud, databits, stopbits, parity);
        }

        public Boolean isOpen() {
            return Serial.this.isOpen();
        }

        public Boolean setCharset(String charsetName) {
            return Serial.this.setCharset(charsetName);
        }

        public String getCharset() {
            return Serial.this.getCharset();
        }

        public Boolean setNewLineCharacter(String nl) {
            return Serial.this.setNewLineCharacter(nl);
        }

        public String getNewLineCharacter() {
            return Serial.this.getNewLineCharacter();
        }

        public void clear() {
            Serial.this.clear();
        }

        public Integer available() {
            return Serial.this.available();
        }

        public Integer read() {
            return Serial.this.read();
        }

        public String readBytes(Integer maxBytes) {
            return Serial.this.readBytes(maxBytes);
        }

        public Boolean writeBytes(String jsonArray) throws IOException {
            return Serial.this.writeBytes(jsonArray);
        }

        public String readHex(Integer maxBytes) {
            return Serial.this.readHex(maxBytes);
        }

        public Boolean writeHex(String hex) throws IOException {
            return Serial.this.writeHex(hex);
        }

        public String readString(Integer maxBytes) {
            return Serial.this.readString(maxBytes);
        }

        public String readLine() {
            return Serial.this.readLine();
        }

        public Boolean write(String text) throws IOException {
            return Serial.this.write(text);
        }

        public Boolean writeLine(String text) throws IOException {
            return Serial.this.writeLine(text);
        }

        public Boolean isOwned() {
            return Serial.this.isOwned();
        }

        public void close() {
            Serial.this.closeSelf();
        }
    }

    /**
     * Minimal JavaScript-facing facade for a named child serial port instance.
     */
    public final class InstanceJsApi {

        private InstanceJsApi() {
        }

        public String id() {
            return Serial.this.id();
        }

        public void licenses() {
            Serial.this.licenses();
        }

        public String lastError() {
            return Serial.this.lastError();
        }

        public String status() {
            return Serial.this.status();
        }

        public SerialPort getSerialPort() {
            return Serial.this.getSerialPort();
        }

        public String getPortNames() {
            return Serial.this.getPortNames();
        }

        public String getPortDetails() {
            return Serial.this.getPortDetails();
        }

        public String getName() {
            return Serial.this.getName();
        }

        public Integer getBaudRate() {
            return Serial.this.getBaudRate();
        }

        public Integer getDataBits() {
            return Serial.this.getDataBits();
        }

        public Double getStopBits() {
            return Serial.this.getStopBits();
        }

        public String getParity() {
            return Serial.this.getParity();
        }

        public void setFlowControlMode(boolean rtsctsIn, boolean rtsctsOut, boolean xonxoffIn,
                boolean xonxoffOut) throws UnsupportedCommOperationException {
            Serial.this.setFlowControlMode(rtsctsIn, rtsctsOut, xonxoffIn, xonxoffOut);
        }

        public String getFlowControlMode() {
            return Serial.this.getFlowControlMode();
        }

        public Boolean isDTR() {
            return Serial.this.isDTR();
        }

        public void setDTR(boolean state) {
            Serial.this.setDTR(state);
        }

        public Boolean isRTS() {
            return Serial.this.isRTS();
        }

        public void setRTS(boolean state) {
            Serial.this.setRTS(state);
        }

        public Boolean isCTS() {
            return Serial.this.isCTS();
        }

        public Boolean isDSR() {
            return Serial.this.isDSR();
        }

        public Boolean isCD() {
            return Serial.this.isCD();
        }

        public Boolean isRI() {
            return Serial.this.isRI();
        }

        public void sendBreak(int duration) {
            Serial.this.sendBreak(duration);
        }

        public void setNotifyDataAvailable(String func) {
            Serial.this.setNotifyDataAvailable(func);
        }

        public void setNotifyOutputEmpty(String func) {
            Serial.this.setNotifyOutputEmpty(func);
        }

        public void setNotifyBreakInterrupt(String func) {
            Serial.this.setNotifyBreakInterrupt(func);
        }

        public void setNotifyCarrierDetect(String func) {
            Serial.this.setNotifyCarrierDetect(func);
        }

        public void setNotifyCTS(String func) {
            Serial.this.setNotifyCTS(func);
        }

        public void setNotifyDSR(String func) {
            Serial.this.setNotifyDSR(func);
        }

        public void setNotifyFramingError(String func) {
            Serial.this.setNotifyFramingError(func);
        }

        public void setNotifyOverrunError(String func) {
            Serial.this.setNotifyOverrunError(func);
        }

        public void setNotifyParityError(String func) {
            Serial.this.setNotifyParityError(func);
        }

        public void setNotifyRingIndicator(String func) {
            Serial.this.setNotifyRingIndicator(func);
        }

        public Boolean open(String name, int baud, int databits, double stopbits, String parity)
                throws TooManyListenersException, IOException, NoSuchPortException, PortInUseException,
                UnsupportedCommOperationException {
            return Serial.this.open(name, baud, databits, stopbits, parity);
        }

        public Boolean isOpen() {
            return Serial.this.isOpen();
        }

        public Boolean setCharset(String charsetName) {
            return Serial.this.setCharset(charsetName);
        }

        public String getCharset() {
            return Serial.this.getCharset();
        }

        public Boolean setNewLineCharacter(String nl) {
            return Serial.this.setNewLineCharacter(nl);
        }

        public String getNewLineCharacter() {
            return Serial.this.getNewLineCharacter();
        }

        public void clear() {
            Serial.this.clear();
        }

        public Integer available() {
            return Serial.this.available();
        }

        public Integer read() {
            return Serial.this.read();
        }

        public String readBytes(Integer maxBytes) {
            return Serial.this.readBytes(maxBytes);
        }

        public Boolean writeBytes(String jsonArray) throws IOException {
            return Serial.this.writeBytes(jsonArray);
        }

        public String readHex(Integer maxBytes) {
            return Serial.this.readHex(maxBytes);
        }

        public Boolean writeHex(String hex) throws IOException {
            return Serial.this.writeHex(hex);
        }

        public String readString(Integer maxBytes) {
            return Serial.this.readString(maxBytes);
        }

        public String readLine() {
            return Serial.this.readLine();
        }

        public Boolean write(String text) throws IOException {
            return Serial.this.write(text);
        }

        public Boolean writeLine(String text) throws IOException {
            return Serial.this.writeLine(text);
        }

        public Boolean isOwned() {
            return Serial.this.isOwned();
        }

        public void close() {
            Serial.this.closeSelf();
        }
    }

}
