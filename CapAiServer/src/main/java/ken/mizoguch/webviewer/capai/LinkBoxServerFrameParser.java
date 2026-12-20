package ken.mizoguch.webviewer.capai;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import ken.mizoguch.webviewer.capai.common.LinkBoxProtocol;

/**
 * Stateful parser and multi-packet {@code SCANAK} reassembler for Link Box III push frames
 * ({@code AKATT}, {@code t}, {@code SCANAK}).
 *
 * @author mizoguch-ken
 */
final class LinkBoxServerFrameParser {

    private static final int MAX_SESSIONS = 1024;
    private static final long SESSION_TTL_MS = 300_000L;

    private static final class ScanSession {
        final int finalSequence_;
        final int totalLength_;
        final ByteArrayOutputStream data_ = new ByteArrayOutputStream();
        int lastSequence_;
        long lastUpdatedMs_;

        ScanSession(int finalSequence, int totalLength, long nowMs) {
            finalSequence_ = finalSequence;
            totalLength_ = totalLength;
            lastSequence_ = 0;
            lastUpdatedMs_ = nowMs;
        }
    }

    private static final class CompletedScan {
        final int finalSequence_;
        final String lastChunkHex_;
        final long completedAtMs_;

        CompletedScan(int finalSequence, String lastChunkHex, long completedAtMs) {
            finalSequence_ = finalSequence;
            lastChunkHex_ = lastChunkHex;
            completedAtMs_ = completedAtMs;
        }
    }

    private final Map<String, ScanSession> pendingScans_ = new LinkedHashMap<>();
    private final Map<String, CompletedScan> lastCompleted_ = new LinkedHashMap<>();
    private final Map<String, Integer> consecutiveNaks_ = new HashMap<>();
    private volatile int maxNakRetries_;

    int getMaxNakRetries() {
        return maxNakRetries_;
    }

    void setMaxNakRetries(int maxNakRetries) {
        maxNakRetries_ = Math.max(0, maxNakRetries);
    }

    synchronized void clearPendingScans() {
        pendingScans_.clear();
        lastCompleted_.clear();
        consecutiveNaks_.clear();
    }

    synchronized void onPeerDisconnected(String remoteAddress) {
        String peerKey = (remoteAddress != null) ? remoteAddress : "";
        consecutiveNaks_.remove(peerKey);
    }

    synchronized int pendingScanCount() {
        return pendingScans_.size();
    }

    synchronized LinkBoxServerMessage parse(String remoteAddress, byte[] rawBytes) {
        if ((rawBytes == null) || (rawBytes.length == 0)) {
            return null;
        }
        String rawIso = new String(rawBytes, StandardCharsets.ISO_8859_1);
        long nowMs = System.currentTimeMillis();
        evictStaleSessions(nowMs);

        LinkBoxServerMessage message;
        if (startsWithIgnoreCase(rawIso, "AKATT")) {
            message = parseAkatt(remoteAddress, rawIso);
        } else if (startsWithIgnoreCase(rawIso, "SCANAK")) {
            message = parseScanAk(remoteAddress, rawBytes, rawIso, nowMs);
        } else if ((rawBytes[0] == 't') || (rawBytes[0] == 'T')) {
            message = parseSingleBarcode(remoteAddress, rawBytes, rawIso);
        } else {
            return null;
        }

        // Optionally escalate repeated NAKs on the same peer to ACK ("O")
        String peerKey = (remoteAddress != null) ? remoteAddress : "";
        if ("O".equals(message.getReply())) {
            consecutiveNaks_.remove(peerKey);
            return message;
        }
        int limit = maxNakRetries_;
        if (limit > 0) {
            int count = consecutiveNaks_.getOrDefault(peerKey, 0) + 1;
            if (count >= limit) {
                consecutiveNaks_.remove(peerKey);
                return copyWithReply(message, "O");
            }
            consecutiveNaks_.put(peerKey, count);
        }
        return message;
    }

    private LinkBoxServerMessage parseAkatt(String remoteAddress, String raw) {
        LinkBoxServerMessage.Builder b = new LinkBoxServerMessage.Builder("AKATT", raw, remoteAddress);
        try {
            if (raw.length() == 13) {
                int err = Integer.parseInt(raw.substring(5, 7), 16);
                int unit = Integer.parseInt(raw.substring(7, 11), 10);
                int status = Integer.parseInt(raw.substring(11, 13), 16);
                pendingScans_.remove(sessionKey(remoteAddress, unit));
                return b.errorCode(err)
                        .unitNumber(unit)
                        .status(status)
                        .statusName(LinkBoxProtocol.workStatusName(status))
                        .abnormal((status != 0x00) && (status != 0x10))
                        .valid(true)
                        .reply("O")
                        .build();
            }
            if ((raw.length() == 20) && (raw.charAt(13) == '<') && (raw.charAt(19) == '>')) {
                int err = Integer.parseInt(raw.substring(5, 7), 16);
                int unit = Integer.parseInt(raw.substring(7, 11), 10);
                int status = Integer.parseInt(raw.substring(11, 13), 16);
                String view = raw.substring(14, 19);
                pendingScans_.remove(sessionKey(remoteAddress, unit));
                return b.errorCode(err)
                        .unitNumber(unit)
                        .status(status)
                        .statusName(LinkBoxProtocol.workStatusName(status))
                        .abnormal((status != 0x00) && (status != 0x10))
                        .view(view)
                        .valid(true)
                        .reply("O")
                        .build();
            }
        } catch (NumberFormatException ex) {
            // fall through to invalid NAK
        }
        return b.valid(false).reply("N").build();
    }

    private LinkBoxServerMessage parseSingleBarcode(String remoteAddress, byte[] rawBytes, String rawIso) {
        LinkBoxServerMessage.Builder b = new LinkBoxServerMessage.Builder("t", rawIso, remoteAddress);
        try {
            if (rawBytes.length == 7) {
                int err = Integer.parseInt(rawIso.substring(1, 3), 16);
                int unit = Integer.parseInt(rawIso.substring(3, 7), 10);
                if (err != 0x00) {
                    return b.errorCode(err)
                            .unitNumber(unit)
                            .abnormal(true)
                            .complete(true)
                            .valid(true)
                            .reply("O")
                            .build();
                }
                return b.valid(false).reply("N").build();
            }
            if (rawBytes.length >= 10) {
                int err = Integer.parseInt(rawIso.substring(1, 3), 16);
                int unit = Integer.parseInt(rawIso.substring(3, 7), 10);
                int len = Integer.parseInt(rawIso.substring(7, 9), 10);
                if ((err == 0x00) && (len >= 1) && (len <= 29) && (rawBytes.length == 9 + len)) {
                    byte[] data = Arrays.copyOfRange(rawBytes, 9, rawBytes.length);
                    String decoded = new String(data, LinkBoxProtocol.MS932);
                    return b.errorCode(err)
                            .unitNumber(unit)
                            .dataLength(len)
                            .barcode(decoded)
                            .assembledBarcode(decoded)
                            .rawDataHex(LinkBoxProtocol.toHex(data))
                            .abnormal(false)
                            .multipart(false)
                            .complete(true)
                            .valid(true)
                            .reply("O")
                            .build();
                }
            }
        } catch (NumberFormatException ex) {
            // fall through to invalid NAK
        }
        return b.valid(false).reply("N").build();
    }

    private LinkBoxServerMessage parseScanAk(String remoteAddress, byte[] rawBytes, String rawIso, long nowMs) {
        LinkBoxServerMessage.Builder b = new LinkBoxServerMessage.Builder("SCANAK", rawIso, remoteAddress);
        try {
            // SCANAK(6) + retry(1) + ERR(2 hex) + unit(4 dec) = 13 bytes minimum
            if (rawBytes.length < 13) {
                return b.valid(false).reply("N").build();
            }
            char retryChar = rawIso.charAt(6);
            if ((retryChar != '0') && (retryChar != '1')) {
                return b.valid(false).reply("N").build();
            }
            boolean retry = (retryChar == '1');
            int err = Integer.parseInt(rawIso.substring(7, 9), 16);
            int unit = Integer.parseInt(rawIso.substring(9, 13), 10);
            String key = sessionKey(remoteAddress, unit);

            if (rawBytes.length == 13) {
                if (err != 0x00) {
                    pendingScans_.remove(key);
                    return b.retry(retry)
                            .errorCode(err)
                            .unitNumber(unit)
                            .abnormal(true)
                            .complete(true)
                            .valid(true)
                            .reply("O")
                            .build();
                }
                return b.valid(false).reply("N").build();
            }

            if ((err != 0x00) || (rawBytes.length < 16)) {
                return b.valid(false).reply("N").build();
            }

            int dataLen = Integer.parseInt(rawIso.substring(13, 15), 10);
            if ((dataLen < 1) || (dataLen > 30)) {
                return b.valid(false).reply("N").build();
            }
            byte[] payload = Arrays.copyOfRange(rawBytes, 15, rawBytes.length);
            String payloadIso = rawIso.substring(15);

            ScanSession session = pendingScans_.get(key);

            // Multi-packet header frame: seq "00" + finalSeq(2 digits) + totalLen(digits > 30)
            // Always accept a fresh seq "00" header so an abandoned session never blocks a new scan.
            if (looksLikeScanHeader(payloadIso, dataLen)) {
                int finalSeq = Integer.parseInt(payloadIso.substring(2, 4), 10);
                int totalLen = Integer.parseInt(payloadIso.substring(4), 10);
                lastCompleted_.remove(key);
                if (!pendingScans_.containsKey(key) && (pendingScans_.size() >= MAX_SESSIONS)) {
                    Iterator<String> oldest = pendingScans_.keySet().iterator();
                    if (oldest.hasNext()) {
                        oldest.next();
                        oldest.remove();
                    }
                }
                pendingScans_.put(key, new ScanSession(finalSeq, totalLen, nowMs));
                return b.retry(retry)
                        .errorCode(err)
                        .unitNumber(unit)
                        .dataLength(dataLen)
                        .rawDataHex(LinkBoxProtocol.toHex(payload))
                        .abnormal(false)
                        .multipart(true)
                        .sequence(0)
                        .finalSequence(finalSeq)
                        .totalLength(totalLen)
                        .complete(false)
                        .valid(true)
                        .reply("O")
                        .build();
            }

            // Multi-packet data chunk frame: seq(2 digits, 01..99) + finalSeq(2 digits) + chunk bytes
            if ((session != null) && (payload.length >= 4)
                    && allDigits(payloadIso.substring(0, 4))
                    && ((payload.length == dataLen) || (payload.length == dataLen + 4))) {
                int seq = Integer.parseInt(payloadIso.substring(0, 2), 10);
                int finalSeq = Integer.parseInt(payloadIso.substring(2, 4), 10);
                if ((seq < 1) || (seq > 99) || (finalSeq != session.finalSequence_)) {
                    return b.valid(false).reply("N").build();
                }
                byte[] chunk = Arrays.copyOfRange(payload, 4, payload.length);
                String chunkHex = LinkBoxProtocol.toHex(chunk);
                String chunkText = new String(chunk, LinkBoxProtocol.MS932);
                // Deduplicate any retransmission of the last accepted sequence regardless of the retry flag.
                if (seq == session.lastSequence_) {
                    session.lastUpdatedMs_ = nowMs;
                    return b.retry(retry)
                            .errorCode(err)
                            .unitNumber(unit)
                            .dataLength(dataLen)
                            .barcode(chunkText)
                            .rawDataHex(chunkHex)
                            .abnormal(false)
                            .multipart(true)
                            .sequence(seq)
                            .finalSequence(finalSeq)
                            .totalLength(session.totalLength_)
                            .complete(false)
                            .valid(true)
                            .reply("O")
                            .build();
                }
                if (seq != session.lastSequence_ + 1) {
                    return b.valid(false).reply("N").build();
                }
                session.data_.write(chunk, 0, chunk.length);
                session.lastSequence_ = seq;
                session.lastUpdatedMs_ = nowMs;

                boolean complete = (seq == session.finalSequence_);
                String assembled = null;
                if (complete) {
                    assembled = new String(session.data_.toByteArray(), LinkBoxProtocol.MS932);
                    pendingScans_.remove(key);
                    if (lastCompleted_.size() >= MAX_SESSIONS) {
                        Iterator<String> oldest = lastCompleted_.keySet().iterator();
                        if (oldest.hasNext()) {
                            oldest.next();
                            oldest.remove();
                        }
                    }
                    lastCompleted_.put(key, new CompletedScan(finalSeq, chunkHex, nowMs));
                }
                return b.retry(retry)
                        .errorCode(err)
                        .unitNumber(unit)
                        .dataLength(dataLen)
                        .barcode(chunkText)
                        .rawDataHex(chunkHex)
                        .abnormal(false)
                        .multipart(true)
                        .sequence(seq)
                        .finalSequence(finalSeq)
                        .totalLength(session.totalLength_)
                        .assembledBarcode(assembled)
                        .complete(complete)
                        .valid(true)
                        .reply("O")
                        .build();
            }

            // Duplicate retry of the final chunk after session completion: ACK without re-emitting barcode
            if ((session == null) && retry && (payload.length >= 4)
                    && allDigits(payloadIso.substring(0, 4))
                    && ((payload.length == dataLen) || (payload.length == dataLen + 4))) {
                CompletedScan done = lastCompleted_.get(key);
                if (done != null) {
                    int seq = Integer.parseInt(payloadIso.substring(0, 2), 10);
                    int finalSeq = Integer.parseInt(payloadIso.substring(2, 4), 10);
                    String chunkHex = LinkBoxProtocol.toHex(Arrays.copyOfRange(payload, 4, payload.length));
                    if ((seq == done.finalSequence_) && (finalSeq == done.finalSequence_)
                            && done.lastChunkHex_.equals(chunkHex)) {
                        return b.retry(true)
                                .errorCode(err)
                                .unitNumber(unit)
                                .dataLength(dataLen)
                                .rawDataHex(chunkHex)
                                .abnormal(false)
                                .multipart(true)
                                .sequence(seq)
                                .finalSequence(finalSeq)
                                .complete(false)
                                .valid(true)
                                .reply("O")
                                .build();
                    }
                }
            }

            // Single-packet SCANAK frame (<= 30 bytes)
            if (payload.length == dataLen) {
                String decoded = new String(payload, LinkBoxProtocol.MS932);
                return b.retry(retry)
                        .errorCode(err)
                        .unitNumber(unit)
                        .dataLength(dataLen)
                        .barcode(decoded)
                        .assembledBarcode(decoded)
                        .rawDataHex(LinkBoxProtocol.toHex(payload))
                        .abnormal(false)
                        .multipart(false)
                        .complete(true)
                        .valid(true)
                        .reply("O")
                        .build();
            }
        } catch (NumberFormatException ex) {
            // fall through to invalid NAK
        }
        return b.valid(false).reply("N").build();
    }

    private static boolean looksLikeScanHeader(String payloadIso, int dataLen) {
        if ((payloadIso.length() < 6) || (payloadIso.length() > 8) || !payloadIso.startsWith("00")) {
            return false;
        }
        if (!allDigits(payloadIso)) {
            return false;
        }
        int finalSeq = Integer.parseInt(payloadIso.substring(2, 4), 10);
        int totalLen = Integer.parseInt(payloadIso.substring(4), 10);
        if ((finalSeq < 2) || (finalSeq > 99) || (totalLen <= 30) || (totalLen > finalSeq * 30)) {
            return false;
        }
        // dataLen may differ from payloadLen (e.g. dataLen = 16 with "000237": totalLen=37, payloadLen=6)
        return (dataLen >= 1) && (dataLen <= 30);
    }

    private static LinkBoxServerMessage copyWithReply(LinkBoxServerMessage msg, String reply) {
        return new LinkBoxServerMessage.Builder(msg.getCommand(), msg.getRawRequest(), msg.getRemoteAddress())
                .reply(reply)
                .valid(msg.isValid())
                .errorCode(msg.getErrorCode())
                .unitNumber(msg.getUnitNumber())
                .status(msg.getStatus())
                .statusName(msg.getStatusName())
                .abnormal(msg.getAbnormal())
                .view(msg.getView())
                .barcode(msg.getBarcode())
                .dataLength(msg.getDataLength())
                .rawDataHex(msg.getRawDataHex())
                .retry(msg.getRetry())
                .multipart(msg.getMultipart())
                .sequence(msg.getSequence())
                .finalSequence(msg.getFinalSequence())
                .totalLength(msg.getTotalLength())
                .assembledBarcode(msg.getAssembledBarcode())
                .complete(msg.getComplete())
                .build();
    }

    private void evictStaleSessions(long nowMs) {
        Iterator<Map.Entry<String, ScanSession>> it = pendingScans_.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ScanSession> entry = it.next();
            if ((nowMs - entry.getValue().lastUpdatedMs_) > SESSION_TTL_MS) {
                it.remove();
            }
        }
        Iterator<Map.Entry<String, CompletedScan>> doneIt = lastCompleted_.entrySet().iterator();
        while (doneIt.hasNext()) {
            Map.Entry<String, CompletedScan> entry = doneIt.next();
            if ((nowMs - entry.getValue().completedAtMs_) > SESSION_TTL_MS) {
                doneIt.remove();
            }
        }
    }

    private static String sessionKey(String remoteAddress, int unit) {
        return ((remoteAddress != null) ? remoteAddress : "") + "#" + unit;
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static boolean allDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < '0') || (c > '9')) {
                return false;
            }
        }
        return !s.isEmpty();
    }
}
