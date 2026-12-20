package ken.mizoguch.webviewer.capai.common;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structured representation of a parsed Link Box III response frame.
 *
 * @author mizoguch-ken
 */
public final class LinkBoxResponse {

    /**
     * A single completed/abnormal work item returned by {@code GetAK}.
     */
    public static final class WorkItem {

        private final int unitNumber_;
        private final int status_;
        private final String statusName_;
        private final boolean abnormal_;
        private final String view_;

        public WorkItem(int unitNumber, int status, String statusName, boolean abnormal, String view) {
            unitNumber_ = unitNumber;
            status_ = status;
            statusName_ = statusName;
            abnormal_ = abnormal;
            view_ = view;
        }

        public int getUnitNumber() {
            return unitNumber_;
        }

        public int getStatus() {
            return status_;
        }

        public String getStatusName() {
            return statusName_;
        }

        public boolean isAbnormal() {
            return abnormal_;
        }

        public String getView() {
            return view_;
        }

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("unitNumber", unitNumber_);
            obj.addProperty("status", status_);
            if (statusName_ != null) {
                obj.addProperty("statusName", statusName_);
            }
            obj.addProperty("abnormal", abnormal_);
            if (view_ != null) {
                obj.addProperty("view", view_);
            }
            return obj;
        }
    }

    /**
     * A single exclusive-lock entry returned by {@code GetLock}.
     */
    public static final class LockInfo {

        private final int unitNumber_;
        private final String ipAddress_;
        private final String ipAddressFormatted_;
        private final int portNumber_;

        public LockInfo(int unitNumber, String ipAddress, String ipAddressFormatted, int portNumber) {
            unitNumber_ = unitNumber;
            ipAddress_ = ipAddress;
            ipAddressFormatted_ = ipAddressFormatted;
            portNumber_ = portNumber;
        }

        public int getUnitNumber() {
            return unitNumber_;
        }

        public String getIpAddress() {
            return ipAddress_;
        }

        public String getIpAddressFormatted() {
            return ipAddressFormatted_;
        }

        public int getPortNumber() {
            return portNumber_;
        }

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("unitNumber", unitNumber_);
            if (ipAddress_ != null) {
                obj.addProperty("ipAddress", ipAddress_);
            }
            if (ipAddressFormatted_ != null) {
                obj.addProperty("ipAddressFormatted", ipAddressFormatted_);
            }
            obj.addProperty("portNumber", portNumber_);
            return obj;
        }
    }

    /**
     * A registered device record returned by {@code GetDev} or {@code GetDev2}.
     */
    public static final class DeviceInfo {

        private final int address_;
        private final String serialPort_;
        private final String capLightChannel_;
        private final boolean locked_;
        private final String lockHostIp_;
        private final String lockHostIpFormatted_;
        private final String unitState_;
        private final String unitStateName_;
        private final String orderHostIp_;
        private final String orderHostIpFormatted_;
        private final String bcrState_;
        private final String bcrStateName_;
        private final String bcrHostIp_;
        private final String bcrHostIpFormatted_;

        public DeviceInfo(int address, String serialPort, String capLightChannel, boolean locked,
                String lockHostIp, String lockHostIpFormatted, String unitState, String unitStateName,
                String orderHostIp, String orderHostIpFormatted, String bcrState, String bcrStateName,
                String bcrHostIp, String bcrHostIpFormatted) {
            address_ = address;
            serialPort_ = serialPort;
            capLightChannel_ = capLightChannel;
            locked_ = locked;
            lockHostIp_ = lockHostIp;
            lockHostIpFormatted_ = lockHostIpFormatted;
            unitState_ = unitState;
            unitStateName_ = unitStateName;
            orderHostIp_ = orderHostIp;
            orderHostIpFormatted_ = orderHostIpFormatted;
            bcrState_ = bcrState;
            bcrStateName_ = bcrStateName;
            bcrHostIp_ = bcrHostIp;
            bcrHostIpFormatted_ = bcrHostIpFormatted;
        }

        public int getAddress() {
            return address_;
        }

        public String getSerialPort() {
            return serialPort_;
        }

        public String getCapLightChannel() {
            return capLightChannel_;
        }

        public boolean isLocked() {
            return locked_;
        }

        public String getLockHostIp() {
            return lockHostIp_;
        }

        public String getLockHostIpFormatted() {
            return lockHostIpFormatted_;
        }

        public String getUnitState() {
            return unitState_;
        }

        public String getUnitStateName() {
            return unitStateName_;
        }

        public String getOrderHostIp() {
            return orderHostIp_;
        }

        public String getOrderHostIpFormatted() {
            return orderHostIpFormatted_;
        }

        public String getBcrState() {
            return bcrState_;
        }

        public String getBcrStateName() {
            return bcrStateName_;
        }

        public String getBcrHostIp() {
            return bcrHostIp_;
        }

        public String getBcrHostIpFormatted() {
            return bcrHostIpFormatted_;
        }

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("address", address_);
            if (serialPort_ != null) {
                obj.addProperty("serialPort", serialPort_);
            }
            if (capLightChannel_ != null) {
                obj.addProperty("capLightChannel", capLightChannel_);
            }
            obj.addProperty("locked", locked_);
            if (lockHostIp_ != null) {
                obj.addProperty("lockHostIp", lockHostIp_);
            }
            if (lockHostIpFormatted_ != null) {
                obj.addProperty("lockHostIpFormatted", lockHostIpFormatted_);
            }
            if (unitState_ != null) {
                obj.addProperty("unitState", unitState_);
            }
            if (unitStateName_ != null) {
                obj.addProperty("unitStateName", unitStateName_);
            }
            if (orderHostIp_ != null) {
                obj.addProperty("orderHostIp", orderHostIp_);
            }
            if (orderHostIpFormatted_ != null) {
                obj.addProperty("orderHostIpFormatted", orderHostIpFormatted_);
            }
            if (bcrState_ != null) {
                obj.addProperty("bcrState", bcrState_);
            }
            if (bcrStateName_ != null) {
                obj.addProperty("bcrStateName", bcrStateName_);
            }
            if (bcrHostIp_ != null) {
                obj.addProperty("bcrHostIp", bcrHostIp_);
            }
            if (bcrHostIpFormatted_ != null) {
                obj.addProperty("bcrHostIpFormatted", bcrHostIpFormatted_);
            }
            return obj;
        }
    }

    /**
     * Mutable builder for {@link LinkBoxResponse}.
     */
    public static final class Builder {

        private static final Gson GSON = new Gson();

    private final String command_;
        private final String rawResponse_;
        private int errorCode_;
        private String ipAddress_;
        private String ipAddressFormatted_;
        private Integer unitNumber_;
        private Integer portNumber_;
        private Integer ipAddress1_;
        private String status_;
        private String version_;
        private String unitState_;
        private String unitStateName_;
        private String date_;
        private String time_;
        private Integer switchState_;
        private Boolean ready_;
        private List<WorkItem> workItems_;
        private List<LockInfo> locks_;
        private List<String> hostAddresses_;
        private List<String> hostAddressesFormatted_;
        private String capLightBaseAddress_;
        private List<DeviceInfo> devices_;
        private Map<String, Integer> channelCounts_;

        public Builder(String command, String rawResponse) {
            command_ = command;
            rawResponse_ = rawResponse;
        }

        public Builder errorCode(int errorCode) {
            errorCode_ = errorCode;
            return this;
        }

        public Builder ipAddress(String ipAddress) {
            ipAddress_ = ipAddress;
            return this;
        }

        public Builder ipAddressFormatted(String ipAddressFormatted) {
            ipAddressFormatted_ = ipAddressFormatted;
            return this;
        }

        public Builder unitNumber(Integer unitNumber) {
            unitNumber_ = unitNumber;
            return this;
        }

        public Builder portNumber(Integer portNumber) {
            portNumber_ = portNumber;
            return this;
        }

        public Builder ipAddress1(Integer ipAddress1) {
            ipAddress1_ = ipAddress1;
            return this;
        }

        public Builder status(String status) {
            status_ = status;
            return this;
        }

        public Builder version(String version) {
            version_ = version;
            return this;
        }

        public Builder unitState(String unitState) {
            unitState_ = unitState;
            return this;
        }

        public Builder unitStateName(String unitStateName) {
            unitStateName_ = unitStateName;
            return this;
        }

        public Builder date(String date) {
            date_ = date;
            return this;
        }

        public Builder time(String time) {
            time_ = time;
            return this;
        }

        public Builder switchState(Integer switchState) {
            switchState_ = switchState;
            return this;
        }

        public Builder ready(Boolean ready) {
            ready_ = ready;
            return this;
        }

        public Builder workItems(List<WorkItem> workItems) {
            workItems_ = (workItems == null) ? null : List.copyOf(workItems);
            return this;
        }

        public Builder locks(List<LockInfo> locks) {
            locks_ = (locks == null) ? null : List.copyOf(locks);
            return this;
        }

        public Builder hostAddresses(List<String> hostAddresses) {
            hostAddresses_ = (hostAddresses == null) ? null : List.copyOf(hostAddresses);
            return this;
        }

        public Builder hostAddressesFormatted(List<String> hostAddressesFormatted) {
            hostAddressesFormatted_ = (hostAddressesFormatted == null) ? null : List.copyOf(hostAddressesFormatted);
            return this;
        }

        public Builder capLightBaseAddress(String capLightBaseAddress) {
            capLightBaseAddress_ = capLightBaseAddress;
            return this;
        }

        public Builder devices(List<DeviceInfo> devices) {
            devices_ = (devices == null) ? null : List.copyOf(devices);
            return this;
        }

        public Builder channelCounts(Map<String, Integer> channelCounts) {
            channelCounts_ = (channelCounts == null) ? null
                    : Collections.unmodifiableMap(new LinkedHashMap<>(channelCounts));
            return this;
        }

        public LinkBoxResponse build() {
            return new LinkBoxResponse(this);
        }
    }

    private static final Gson GSON = new Gson();

    private final String command_;
    private final String rawResponse_;
    private final int errorCode_;
    private final String ipAddress_;
    private final String ipAddressFormatted_;
    private final Integer unitNumber_;
    private final Integer portNumber_;
    private final Integer ipAddress1_;
    private final String status_;
    private final String version_;
    private final String unitState_;
    private final String unitStateName_;
    private final String date_;
    private final String time_;
    private final Integer switchState_;
    private final Boolean ready_;
    private final List<WorkItem> workItems_;
    private final List<LockInfo> locks_;
    private final List<String> hostAddresses_;
    private final List<String> hostAddressesFormatted_;
    private final String capLightBaseAddress_;
    private final List<DeviceInfo> devices_;
    private final Map<String, Integer> channelCounts_;

    private LinkBoxResponse(Builder b) {
        command_ = b.command_;
        rawResponse_ = b.rawResponse_;
        errorCode_ = b.errorCode_;
        ipAddress_ = b.ipAddress_;
        ipAddressFormatted_ = b.ipAddressFormatted_;
        unitNumber_ = b.unitNumber_;
        portNumber_ = b.portNumber_;
        ipAddress1_ = b.ipAddress1_;
        status_ = b.status_;
        version_ = b.version_;
        unitState_ = b.unitState_;
        unitStateName_ = b.unitStateName_;
        date_ = b.date_;
        time_ = b.time_;
        switchState_ = b.switchState_;
        ready_ = b.ready_;
        workItems_ = b.workItems_;
        locks_ = b.locks_;
        hostAddresses_ = b.hostAddresses_;
        hostAddressesFormatted_ = b.hostAddressesFormatted_;
        capLightBaseAddress_ = b.capLightBaseAddress_;
        devices_ = b.devices_;
        channelCounts_ = b.channelCounts_;
    }

    public String getCommand() {
        return command_;
    }

    public String getRawResponse() {
        return rawResponse_;
    }

    public int getErrorCode() {
        return errorCode_;
    }

    public String getIpAddress() {
        return ipAddress_;
    }

    public String getIpAddressFormatted() {
        return ipAddressFormatted_;
    }

    public Integer getUnitNumber() {
        return unitNumber_;
    }

    public Integer getPortNumber() {
        return portNumber_;
    }

    public Integer getIpAddress1() {
        return ipAddress1_;
    }

    public String getStatus() {
        return status_;
    }

    public String getVersion() {
        return version_;
    }

    public String getUnitState() {
        return unitState_;
    }

    public String getUnitStateName() {
        return unitStateName_;
    }

    public String getDate() {
        return date_;
    }

    public String getTime() {
        return time_;
    }

    public Integer getSwitchState() {
        return switchState_;
    }

    public Boolean getReady() {
        return ready_;
    }

    public List<WorkItem> getWorkItems() {
        return workItems_;
    }

    public List<LockInfo> getLocks() {
        return locks_;
    }

    public List<String> getHostAddresses() {
        return hostAddresses_;
    }

    public List<String> getHostAddressesFormatted() {
        return hostAddressesFormatted_;
    }

    public String getCapLightBaseAddress() {
        return capLightBaseAddress_;
    }

    public List<DeviceInfo> getDevices() {
        return devices_;
    }

    public Map<String, Integer> getChannelCounts() {
        return channelCounts_;
    }

    /**
     * Converts this response to a {@link JsonObject}, always including {@code "errorCode"}
     * and omitting {@code null} or empty optional fields.
     *
     * @return JSON object representation
     */
    JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("errorCode", errorCode_);
        if (ipAddress_ != null) {
            obj.addProperty("ipAddress", ipAddress_);
        }
        if (ipAddressFormatted_ != null) {
            obj.addProperty("ipAddressFormatted", ipAddressFormatted_);
        }
        if (unitNumber_ != null) {
            obj.addProperty("unitNumber", unitNumber_);
        }
        if (portNumber_ != null) {
            obj.addProperty("portNumber", portNumber_);
        }
        if (ipAddress1_ != null) {
            obj.addProperty("ipAddress1", ipAddress1_);
        }
        if (status_ != null) {
            obj.addProperty("status", status_);
        }
        if (version_ != null) {
            obj.addProperty("version", version_);
        }
        if (unitState_ != null) {
            obj.addProperty("unitState", unitState_);
        }
        if (unitStateName_ != null) {
            obj.addProperty("unitStateName", unitStateName_);
        }
        if (date_ != null) {
            obj.addProperty("date", date_);
        }
        if (time_ != null) {
            obj.addProperty("time", time_);
        }
        if (switchState_ != null) {
            obj.addProperty("switchState", switchState_);
        }
        if (ready_ != null) {
            obj.addProperty("ready", ready_);
        }
        if ((workItems_ != null) && !workItems_.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (WorkItem item : workItems_) {
                arr.add(item.toJsonObject());
            }
            obj.add("workItems", arr);
        }
        if ((locks_ != null) && !locks_.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (LockInfo lock : locks_) {
                arr.add(lock.toJsonObject());
            }
            obj.add("locks", arr);
        }
        if ((hostAddresses_ != null) && !hostAddresses_.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (String ip : hostAddresses_) {
                arr.add(ip);
            }
            obj.add("hostAddresses", arr);
        }
        if ((hostAddressesFormatted_ != null) && !hostAddressesFormatted_.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (String ip : hostAddressesFormatted_) {
                arr.add(ip);
            }
            obj.add("hostAddressesFormatted", arr);
        }
        if (capLightBaseAddress_ != null) {
            obj.addProperty("capLightBaseAddress", capLightBaseAddress_);
        }
        if ((devices_ != null) && !devices_.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (DeviceInfo dev : devices_) {
                arr.add(dev.toJsonObject());
            }
            obj.add("devices", arr);
        }
        if ((channelCounts_ != null) && !channelCounts_.isEmpty()) {
            JsonObject counts = new JsonObject();
            for (Map.Entry<String, Integer> entry : channelCounts_.entrySet()) {
                counts.addProperty(entry.getKey(), entry.getValue());
            }
            obj.add("channelCounts", counts);
        }
        return obj;
    }

    /**
     * Serializes this response to a compact JSON string.
     *
     * @return JSON string
     */
    public String toJson() {
        return GSON.toJson(toJsonObject());
    }
}
