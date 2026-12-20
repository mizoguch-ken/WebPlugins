package ken.mizoguch.webviewer.capai;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * Immutable parsed representation of an incoming Link Box III push frame
 * ({@code AKATT}, {@code t}, or {@code SCANAK}) received on the server port (default {@code 50021}).
 *
 * @author mizoguch-ken
 */
public final class LinkBoxServerMessage {

    /**
     * Mutable builder for {@link LinkBoxServerMessage}.
     */
    public static final class Builder {

        private final String command_;
        private final String rawRequest_;
        private final String remoteAddress_;
        private String reply_ = "N";
        private boolean valid_;
        private Integer errorCode_;
        private Integer unitNumber_;
        private Integer status_;
        private String statusName_;
        private Boolean abnormal_;
        private String view_;
        private String barcode_;
        private Integer dataLength_;
        private String rawDataHex_;
        private Boolean retry_;
        private Boolean multipart_;
        private Integer sequence_;
        private Integer finalSequence_;
        private Integer totalLength_;
        private String assembledBarcode_;
        private Boolean complete_;

        public Builder(String command, String rawRequest, String remoteAddress) {
            command_ = command;
            rawRequest_ = rawRequest;
            remoteAddress_ = remoteAddress;
        }

        public Builder reply(String reply) {
            reply_ = reply;
            return this;
        }

        public Builder valid(boolean valid) {
            valid_ = valid;
            return this;
        }

        public Builder errorCode(Integer errorCode) {
            errorCode_ = errorCode;
            return this;
        }

        public Builder unitNumber(Integer unitNumber) {
            unitNumber_ = unitNumber;
            return this;
        }

        public Builder status(Integer status) {
            status_ = status;
            return this;
        }

        public Builder statusName(String statusName) {
            statusName_ = statusName;
            return this;
        }

        public Builder abnormal(Boolean abnormal) {
            abnormal_ = abnormal;
            return this;
        }

        public Builder view(String view) {
            view_ = view;
            return this;
        }

        public Builder barcode(String barcode) {
            barcode_ = barcode;
            return this;
        }

        public Builder dataLength(Integer dataLength) {
            dataLength_ = dataLength;
            return this;
        }

        public Builder rawDataHex(String rawDataHex) {
            rawDataHex_ = rawDataHex;
            return this;
        }

        public Builder retry(Boolean retry) {
            retry_ = retry;
            return this;
        }

        public Builder multipart(Boolean multipart) {
            multipart_ = multipart;
            return this;
        }

        public Builder sequence(Integer sequence) {
            sequence_ = sequence;
            return this;
        }

        public Builder finalSequence(Integer finalSequence) {
            finalSequence_ = finalSequence;
            return this;
        }

        public Builder totalLength(Integer totalLength) {
            totalLength_ = totalLength;
            return this;
        }

        public Builder assembledBarcode(String assembledBarcode) {
            assembledBarcode_ = assembledBarcode;
            return this;
        }

        public Builder complete(Boolean complete) {
            complete_ = complete;
            return this;
        }

        public LinkBoxServerMessage build() {
            return new LinkBoxServerMessage(this);
        }
    }

    private final String command_;
    private final String rawRequest_;
    private final String remoteAddress_;
    private final String reply_;
    private final boolean valid_;
    private final Integer errorCode_;
    private final Integer unitNumber_;
    private final Integer status_;
    private final String statusName_;
    private final Boolean abnormal_;
    private final String view_;
    private final String barcode_;
    private final Integer dataLength_;
    private final String rawDataHex_;
    private final Boolean retry_;
    private final Boolean multipart_;
    private final Integer sequence_;
    private final Integer finalSequence_;
    private final Integer totalLength_;
    private final String assembledBarcode_;
    private final Boolean complete_;

    private LinkBoxServerMessage(Builder b) {
        command_ = b.command_;
        rawRequest_ = b.rawRequest_;
        remoteAddress_ = b.remoteAddress_;
        reply_ = b.reply_;
        valid_ = b.valid_;
        errorCode_ = b.errorCode_;
        unitNumber_ = b.unitNumber_;
        status_ = b.status_;
        statusName_ = b.statusName_;
        abnormal_ = b.abnormal_;
        view_ = b.view_;
        barcode_ = b.barcode_;
        dataLength_ = b.dataLength_;
        rawDataHex_ = b.rawDataHex_;
        retry_ = b.retry_;
        multipart_ = b.multipart_;
        sequence_ = b.sequence_;
        finalSequence_ = b.finalSequence_;
        totalLength_ = b.totalLength_;
        assembledBarcode_ = b.assembledBarcode_;
        complete_ = b.complete_;
    }

    public String getCommand() {
        return command_;
    }

    public String getRawRequest() {
        return rawRequest_;
    }

    public String getRemoteAddress() {
        return remoteAddress_;
    }

    public String getReply() {
        return reply_;
    }

    public boolean isValid() {
        return valid_;
    }

    public Integer getErrorCode() {
        return errorCode_;
    }

    public Integer getUnitNumber() {
        return unitNumber_;
    }

    public Integer getStatus() {
        return status_;
    }

    public String getStatusName() {
        return statusName_;
    }

    public Boolean getAbnormal() {
        return abnormal_;
    }

    public String getView() {
        return view_;
    }

    public String getBarcode() {
        return barcode_;
    }

    public Integer getDataLength() {
        return dataLength_;
    }

    public String getRawDataHex() {
        return rawDataHex_;
    }

    public Boolean getRetry() {
        return retry_;
    }

    public Boolean getMultipart() {
        return multipart_;
    }

    public Integer getSequence() {
        return sequence_;
    }

    public Integer getFinalSequence() {
        return finalSequence_;
    }

    public Integer getTotalLength() {
        return totalLength_;
    }

    public String getAssembledBarcode() {
        return assembledBarcode_;
    }

    public Boolean getComplete() {
        return complete_;
    }

    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        if (errorCode_ != null) {
            obj.addProperty("errorCode", errorCode_);
        }
        if (unitNumber_ != null) {
            obj.addProperty("unitNumber", unitNumber_);
        }
        if (status_ != null) {
            obj.addProperty("status", status_);
        }
        if (statusName_ != null) {
            obj.addProperty("statusName", statusName_);
        }
        if (abnormal_ != null) {
            obj.addProperty("abnormal", abnormal_);
        }
        if (view_ != null) {
            obj.addProperty("view", view_);
        }
        if (remoteAddress_ != null) {
            obj.addProperty("remoteAddress", remoteAddress_);
        }
        if (barcode_ != null) {
            obj.addProperty("barcode", barcode_);
        }
        if (dataLength_ != null) {
            obj.addProperty("dataLength", dataLength_);
        }
        if (rawDataHex_ != null) {
            obj.addProperty("rawDataHex", rawDataHex_);
        }
        if (retry_ != null) {
            obj.addProperty("retry", retry_);
        }
        if (multipart_ != null) {
            obj.addProperty("multipart", multipart_);
        }
        if (sequence_ != null) {
            obj.addProperty("sequence", sequence_);
        }
        if (finalSequence_ != null) {
            obj.addProperty("finalSequence", finalSequence_);
        }
        if (totalLength_ != null) {
            obj.addProperty("totalLength", totalLength_);
        }
        if (assembledBarcode_ != null) {
            obj.addProperty("assembledBarcode", assembledBarcode_);
        }
        if (complete_ != null) {
            obj.addProperty("complete", complete_);
        }
        return obj;
    }

    public String toJson(Gson gson) {
        return gson.toJson(toJsonObject());
    }
}
