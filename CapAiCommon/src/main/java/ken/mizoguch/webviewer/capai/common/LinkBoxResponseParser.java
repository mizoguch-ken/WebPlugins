package ken.mizoguch.webviewer.capai.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser for Link Box III response frames.
 *
 * @author mizoguch-ken
 */
public final class LinkBoxResponseParser {

    private static final Pattern GET_NUM_PAIR = Pattern.compile("([1-7F])<(\\d+)>");

    private static final String[] SIMPLE_HEADERS = {
        "PortClose",
        "Disconnect",
        "#InitAK",
        "InitAK",
        "Mnt",
        "AddrAK",
        "SetAutoATT",
        "ClearAutoATT",
        "Set1AK",
        "Set2AK1",
        "Set2AK2",
        "Set2AK3",
        "Set2AK4",
        "Set2AK7",
        "Set2AK9",
        "SetM",
        "SetAm1",
        "SetAm2",
        "SetAm3",
        "SetAm4",
        "SetAm7",
        "SetAm9",
        "#LightAK",
        "LightAK",
        "SetLightAK1",
        "SetL1",
        "DemoAK",
        "ClearAK",
        "BD",
        "LightAN",
        "DT",
        "OpenIF",
        "CloseIF",
        "WatchIF",
        "InitIF",
        "StartDev",
        "UnLock",
        "ClearLock",
        "Lock",
        "ClearErrCode",
        "LogControl",
        "SetDate",
        "SetIPAddr",
        "SetHostAddr"
    };

    private LinkBoxResponseParser() {
    }

    /**
     * Parses a raw response string (without trailing CR) for the given command.
     *
     * @param command logical command name
     * @param response raw response frame string (ISO-8859-1 decoded)
     * @return parsed {@link LinkBoxResponse}
     */
    public static LinkBoxResponse parse(String command, String response) {
        LinkBoxResponse.Builder builder = new LinkBoxResponse.Builder(command, response);
        if ((response == null) || response.isEmpty()) {
            return builder.errorCode(LinkBoxEnums.ERROR_NO_RESPONSE.getNumber()).build();
        }

        try {
            if (startsWithIgnoreCase(response, "GetPortInfo")) {
                parseGetPortInfo(response, builder);
            } else if (startsWithIgnoreCase(response, "Connect")) {
                parseConnect(response, builder);
            } else if (response.startsWith("@")) {
                parseInitialConfig(response, builder);
            } else if (startsWithIgnoreCase(response, "#ChkAK")) {
                parseChkAK(response, 6, builder);
            } else if (startsWithIgnoreCase(response, "ChkAK")) {
                parseChkAK(response, 5, builder);
            } else if (startsWithIgnoreCase(response, "BayLamp")) {
                parseBayLamp(response, builder);
            } else if (startsWithIgnoreCase(response, "GetAK")) {
                parseGetAK(response, builder);
            } else if (startsWithIgnoreCase(response, "GetLock")) {
                parseGetLock(response, builder);
            } else if (startsWithIgnoreCase(response, "GetErrCode")) {
                parseGetErrCode(response, builder);
            } else if (startsWithIgnoreCase(response, "GetNum")
                    || ("GetNum".equalsIgnoreCase(command) && startsWithIgnoreCase(response, "GetDev"))) {
                parseGetNum(response, builder);
            } else if (startsWithIgnoreCase(response, "GetDev2")) {
                parseGetDev(response, 7, builder);
            } else if (startsWithIgnoreCase(response, "GetDev")) {
                parseGetDev(response, 6, builder);
            } else if (startsWithIgnoreCase(response, "GetDate")) {
                parseGetDate(response, builder);
            } else if (startsWithIgnoreCase(response, "GetTime")) {
                // SetTime responds with "GetTime<ERR:2>" on Link Box III
                if ("SetTime".equalsIgnoreCase(command) && (response.length() == 9)) {
                    parseSimpleHeader(response, 7, builder);
                } else {
                    parseGetTime(response, builder);
                }
            } else if (startsWithIgnoreCase(response, "SetTime")) {
                parseSimpleHeader(response, 7, builder);
            } else if (startsWithIgnoreCase(response, "Reboot")) {
                parseReboot(response, builder);
            } else {
                String matchedHeader = findSimpleHeader(response);
                if (matchedHeader != null) {
                    parseSimpleHeader(response, matchedHeader.length(), builder);
                } else if ((command != null) && !command.isEmpty()
                        && startsWithIgnoreCase(response, command)
                        && (response.length() >= command.length() + 2)) {
                    builder.errorCode(Integer.parseInt(
                            response.substring(command.length(), command.length() + 2), 16));
                } else {
                    builder.errorCode(LinkBoxEnums.ERROR_REQUEST.getNumber());
                }
            }
        } catch (NumberFormatException | IndexOutOfBoundsException ex) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
        return builder.build();
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static String findSimpleHeader(String response) {
        for (String header : SIMPLE_HEADERS) {
            if (startsWithIgnoreCase(response, header) && (response.length() == header.length() + 2)) {
                return header;
            }
        }
        // Check exact prefix match with wrong length so malformed known headers yield ERROR_REQUEST_DATA
        for (String header : SIMPLE_HEADERS) {
            if (startsWithIgnoreCase(response, header)) {
                return header;
            }
        }
        return null;
    }

    private static void parseSimpleHeader(String response, int headerLen, LinkBoxResponse.Builder builder) {
        if (response.length() != headerLen + 2) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        builder.errorCode(Integer.parseInt(response.substring(headerLen, headerLen + 2), 16));
    }

    private static void parseGetPortInfo(String response, LinkBoxResponse.Builder builder) {
        switch (response.length()) {
            case 13:
                builder.errorCode(Integer.parseInt(response.substring(11, 13), 16));
                break;
            case 21: {
                String ipHex = response.substring(13, 21);
                builder.errorCode(Integer.parseInt(response.substring(11, 13), 16));
                builder.ipAddress(ipHex);
                builder.ipAddressFormatted(LinkBoxProtocol.hexIpToDotted(ipHex));
                break;
            }
            default:
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                break;
        }
    }

    private static void parseConnect(String response, LinkBoxResponse.Builder builder) {
        switch (response.length()) {
            case 9:
                builder.errorCode(Integer.parseInt(response.substring(7, 9), 16));
                break;
            case 13:
                builder.errorCode(Integer.parseInt(response.substring(7, 9), 16));
                builder.portNumber(Integer.parseInt(response.substring(9, 13), 16));
                break;
            default:
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                break;
        }
    }

    private static void parseInitialConfig(String response, LinkBoxResponse.Builder builder) {
        if (response.length() < 3) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        builder.errorCode(Integer.parseInt(response.substring(1, 3), 16));
        if (response.length() > 3) {
            builder.version(response.substring(3));
        }
    }

    private static void parseChkAK(String response, int headerLen, LinkBoxResponse.Builder builder) {
        int errEnd = headerLen + 2;
        if (response.length() == errEnd) {
            builder.errorCode(Integer.parseInt(response.substring(headerLen, errEnd), 16));
        } else if (response.length() == errEnd + 5) {
            int err = Integer.parseInt(response.substring(headerLen, errEnd), 16);
            int unit = Integer.parseInt(response.substring(errEnd, errEnd + 4), 10);
            char state = response.charAt(errEnd + 4);
            String stateStr = String.valueOf(state);
            builder.errorCode(err)
                    .unitNumber(unit)
                    .unitState(stateStr)
                    .unitStateName(LinkBoxProtocol.unitStateName(state))
                    .status(stateStr);
        } else {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
    }

    private static void parseBayLamp(String response, LinkBoxResponse.Builder builder) {
        // BayLamp<SW:1><ERR:2> (10 bytes without CR)
        if (response.length() != 10) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        int sw = Integer.parseInt(response.substring(7, 8), 10);
        int err = Integer.parseInt(response.substring(8, 10), 16);
        builder.switchState(sw).errorCode(err);
    }

    private static void parseGetAK(String response, LinkBoxResponse.Builder builder) {
        if (response.length() == 7) {
            builder.errorCode(Integer.parseInt(response.substring(5, 7), 16));
            return;
        }
        if (response.length() == 8) {
            builder.errorCode(Integer.parseInt(response.substring(5, 7), 16));
            builder.status(response.substring(7, 8));
            return;
        }
        if (response.length() < 13) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        int err = Integer.parseInt(response.substring(5, 7), 16);
        String body = response.substring(7);
        List<LinkBoxResponse.WorkItem> items = new ArrayList<>();
        int pos = 0;
        while (pos < body.length()) {
            if (pos + 6 > body.length()) {
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                return;
            }
            int unit = Integer.parseInt(body.substring(pos, pos + 4), 10);
            int st = Integer.parseInt(body.substring(pos + 4, pos + 6), 16);
            pos += 6;
            String view = null;
            if ((pos < body.length()) && (body.charAt(pos) == '<')) {
                if ((pos + 7 > body.length()) || (body.charAt(pos + 6) != '>')) {
                    builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                    return;
                }
                view = body.substring(pos + 1, pos + 6);
                pos += 7;
            }
            String stName = LinkBoxProtocol.workStatusName(st);
            boolean abnormal = (st != 0x00) && (st != 0x10);
            items.add(new LinkBoxResponse.WorkItem(unit, st, stName, abnormal, view));
        }
        builder.errorCode(err).workItems(items);
        if (!items.isEmpty()) {
            LinkBoxResponse.WorkItem first = items.get(0);
            builder.unitNumber(first.getUnitNumber())
                    .status(String.format("%02X", first.getStatus()));
        }
    }

    private static void parseGetLock(String response, LinkBoxResponse.Builder builder) {
        if (response.length() == 9) {
            builder.errorCode(Integer.parseInt(response.substring(7, 9), 16));
            return;
        }
        int bodyLen = response.length() - 9;
        if ((bodyLen < 16) || ((bodyLen % 16) != 0)) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        int err = Integer.parseInt(response.substring(7, 9), 16);
        List<LinkBoxResponse.LockInfo> locks = new ArrayList<>();
        for (int pos = 9; pos < response.length(); pos += 16) {
            int unit = Integer.parseInt(response.substring(pos, pos + 4), 10);
            String ipHex = response.substring(pos + 4, pos + 12);
            int port = Integer.parseInt(response.substring(pos + 12, pos + 16), 16);
            locks.add(new LinkBoxResponse.LockInfo(unit, ipHex, LinkBoxProtocol.hexIpToDotted(ipHex), port));
        }
        builder.errorCode(err).locks(locks);
        if (!locks.isEmpty()) {
            LinkBoxResponse.LockInfo first = locks.get(0);
            builder.unitNumber(first.getUnitNumber())
                    .ipAddress(first.getIpAddress())
                    .ipAddressFormatted(first.getIpAddressFormatted())
                    .portNumber(first.getPortNumber());
        }
    }

    private static void parseGetErrCode(String response, LinkBoxResponse.Builder builder) {
        if (response.length() != 13) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        builder.ipAddress1(Integer.parseInt(response.substring(10, 11), 10));
        builder.errorCode(Integer.parseInt(response.substring(11, 13), 16));
    }

    private static void parseGetDate(String response, LinkBoxResponse.Builder builder) {
        if (response.length() == 9) {
            builder.errorCode(Integer.parseInt(response.substring(7, 9), 16));
        } else if (response.length() == 17) {
            int err = Integer.parseInt(response.substring(7, 9), 16);
            String date = response.substring(9, 17);
            if (!allDigits(date)) {
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                return;
            }
            builder.errorCode(err).date(date);
        } else {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
    }

    private static void parseGetTime(String response, LinkBoxResponse.Builder builder) {
        if (response.length() == 9) {
            builder.errorCode(Integer.parseInt(response.substring(7, 9), 16));
        } else if (response.length() == 15) {
            int err = Integer.parseInt(response.substring(7, 9), 16);
            String time = response.substring(9, 15);
            if (!allDigits(time)) {
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                return;
            }
            builder.errorCode(err).time(time);
        } else if (response.length() == 17) {
            int err = Integer.parseInt(response.substring(7, 9), 16);
            String value = response.substring(9, 17);
            if (!allDigits(value)) {
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                return;
            }
            builder.errorCode(err).time(value);
        } else {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
        }
    }

    private static void parseGetDev(String response, int headerLen, LinkBoxResponse.Builder builder) {
        int errEnd = headerLen + 2;
        if (response.length() < errEnd) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        int err = Integer.parseInt(response.substring(headerLen, errEnd), 16);
        String body = response.substring(errEnd);
        if (body.isEmpty()) {
            builder.errorCode(err);
            return;
        }

        List<String> hostIps = new ArrayList<>(4);
        List<String> hostIpsFormatted = new ArrayList<>(4);
        int pos = 0;

        // Host IPs: either comma-separated 8,8,8,8 (35 chars) or contiguous 32 chars
        if ((body.length() >= 35) && (body.charAt(8) == ',') && (body.charAt(17) == ',') && (body.charAt(26) == ',')) {
            for (int i = 0; i < 4; i++) {
                String ipHex = body.substring(pos, pos + 8);
                hostIps.add(ipHex);
                String dotted = LinkBoxProtocol.hexIpToDotted(ipHex);
                if (dotted != null) {
                    hostIpsFormatted.add(dotted);
                }
                pos += (i < 3) ? 9 : 8;
            }
        } else if (body.length() >= 32) {
            for (int i = 0; i < 4; i++) {
                String ipHex = body.substring(pos, pos + 8);
                hostIps.add(ipHex);
                String dotted = LinkBoxProtocol.hexIpToDotted(ipHex);
                if (dotted != null) {
                    hostIpsFormatted.add(dotted);
                }
                pos += 8;
            }
        } else {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }

        if ((pos < body.length()) && (body.charAt(pos) == ',')) {
            pos++;
        }
        if (pos + 4 > body.length()) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        String capLightBase = body.substring(pos, pos + 4);
        pos += 4;

        List<LinkBoxResponse.DeviceInfo> devices = new ArrayList<>();
        while (pos < body.length()) {
            if (body.charAt(pos) == ',') {
                pos++;
                continue;
            }
            if (pos + 33 > body.length()) {
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                return;
            }
            int addr = Integer.parseInt(body.substring(pos, pos + 4), 10);
            String serialPort = body.substring(pos + 4, pos + 5);
            String capCh = body.substring(pos + 5, pos + 6);
            boolean locked = body.charAt(pos + 6) == '1';
            String lockIp = body.substring(pos + 7, pos + 15);
            char akStateChar = body.charAt(pos + 15);
            String akState = String.valueOf(akStateChar);
            String orderIp = body.substring(pos + 16, pos + 24);
            char bcrStateChar = body.charAt(pos + 24);
            String bcrState = String.valueOf(bcrStateChar);
            String bcrIp = body.substring(pos + 25, pos + 33);
            pos += 33;

            devices.add(new LinkBoxResponse.DeviceInfo(
                    addr,
                    serialPort,
                    capCh,
                    locked,
                    lockIp,
                    LinkBoxProtocol.hexIpToDotted(lockIp),
                    akState,
                    LinkBoxProtocol.unitStateName(akStateChar),
                    orderIp,
                    LinkBoxProtocol.hexIpToDotted(orderIp),
                    bcrState,
                    LinkBoxProtocol.unitStateName(bcrStateChar),
                    bcrIp,
                    LinkBoxProtocol.hexIpToDotted(bcrIp)));
        }

        builder.errorCode(err)
                .hostAddresses(hostIps)
                .hostAddressesFormatted(hostIpsFormatted)
                .capLightBaseAddress(capLightBase)
                .devices(devices);
    }

    private static void parseGetNum(String response, LinkBoxResponse.Builder builder) {
        if (response.length() < 8) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        int err = Integer.parseInt(response.substring(6, 8), 16);
        String body = response.substring(8);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Matcher matcher = GET_NUM_PAIR.matcher(body);
        while (matcher.find()) {
            counts.put(matcher.group(1), Integer.parseInt(matcher.group(2), 10));
        }
        if (!body.isEmpty() && counts.isEmpty()) {
            builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
            return;
        }
        builder.errorCode(err).channelCounts(counts);
    }

    private static void parseReboot(String response, LinkBoxResponse.Builder builder) {
        switch (response.length()) {
            case 8:
                builder.errorCode(Integer.parseInt(response.substring(6, 8), 16));
                break;
            case 15:
                if ("<READY>".equalsIgnoreCase(response.substring(8, 15))) {
                    builder.errorCode(Integer.parseInt(response.substring(6, 8), 16));
                    builder.ready(true);
                } else {
                    builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                }
                break;
            default:
                builder.errorCode(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber());
                break;
        }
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
