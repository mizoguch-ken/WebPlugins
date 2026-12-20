package ken.mizoguch.webviewer.capai.common;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shared protocol constants, error-code lookup, validators, and encoders for
 * Link Box III TCP communication.
 *
 * @author mizoguch-ken
 */
public final class LinkBoxProtocol {

    /** Default Link Box III IPv4 address. */
    public static final String DEFAULT_HOST = "192.168.10.51";
    /** Default initial handshake port (Connect). */
    public static final int DEFAULT_CONNECT_PORT = 50001;
    /** Default port-administration port (PortClose, GetPortInfo). */
    public static final int DEFAULT_ADMIN_PORT = 50099;
    /** Default server listen port for Link Box III push frames (AKATT, t, SCANAK). */
    public static final int DEFAULT_SERVER_PORT = 50021;
    /** Minimum work-order port assigned by Link Box III. */
    public static final int WORK_PORT_MIN = 50011;
    /** Maximum work-order port assigned by Link Box III. */
    public static final int WORK_PORT_MAX = 50014;
    /** Maximum number of items in a single work-order or ClearAK command. */
    public static final int MAX_WORK_ORDER_ITEMS = 128;
    /** Maximum number of unit addresses registered via StartDev. */
    public static final int MAX_START_DEV_ITEMS = 400;
    /** Maximum number of host PC IP addresses registered via SetHostAddr. */
    public static final int MAX_HOST_ADDRESSES = 15;
    /** Maximum payload byte length for InitIF. */
    public static final int MAX_INIT_IF_BYTES = 30;
    /** Protocol frame delimiter (CR). */
    public static final byte CR = 0x0d;
    /** Protocol line feed byte (LF). */
    public static final byte LF = 0x0a;
    /** Fixed reboot confirmation password. */
    public static final String REBOOT_PASSWORD = "R5F70855";
    /** MS932 / Shift_JIS charset used for half-width katakana and batch display text. */
    public static final Charset MS932 = Charset.forName("MS932");

    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();
    private static final Map<Integer, CapAiSystemEnums> ERROR_MESSAGES;

    static {
        Map<Integer, CapAiSystemEnums> map = new HashMap<>();
        map.put(LinkBoxEnums.ERROR_ACC_SYNC_MISMATCH.getNumber(), CapAiSystemEnums.ACC_SYNC_MISMATCH);
        map.put(LinkBoxEnums.ERROR_DEVICE_REGISTER.getNumber(), CapAiSystemEnums.DEVICE_REGISTRATION_EXECUTION);
        map.put(LinkBoxEnums.ERROR_ZERO_ADDRESS.getNumber(), CapAiSystemEnums.NO_0_ADDRESSING);
        map.put(LinkBoxEnums.ERROR_WILDCARD_ADDRESS.getNumber(), CapAiSystemEnums.WILD_CARD_ADDRESSING);
        map.put(LinkBoxEnums.ERROR_DEVICE_LOCKED.getNumber(), CapAiSystemEnums.SPECIFY_LOCKED_EQUIPMENT);
        map.put(LinkBoxEnums.ERROR_DEVICE_PARTLY_LOCKED.getNumber(), CapAiSystemEnums.SPECIFY_PART_LOCKED_EQUIPMENT);
        map.put(LinkBoxEnums.ERROR_NOT_CONNECTED.getNumber(), CapAiSystemEnums.DISCONNECTED);
        map.put(LinkBoxEnums.ERROR_DUPLICATE_CONNECTION.getNumber(), CapAiSystemEnums.OVERLAPPING_CONNECTION);
        map.put(LinkBoxEnums.ERROR_CONNECTIONS_OVER.getNumber(), CapAiSystemEnums.OVER_CONNECTIONS);
        map.put(LinkBoxEnums.ERROR_DEVICE_ADDRESS.getNumber(), CapAiSystemEnums.ABNORMAL_EQUIPMENT_ADDRESS);
        map.put(LinkBoxEnums.ERROR_DEVICE_MAINTENANCE.getNumber(), CapAiSystemEnums.SPECIFY_DURING_MAINTENANCE_EQUIPMENT);
        map.put(LinkBoxEnums.ERROR_DEVICE_WORKING.getNumber(), CapAiSystemEnums.SPECIFY_WORK_ORDERS_EQUIPMENT);
        map.put(LinkBoxEnums.ERROR_DEVICE_OPENING.getNumber(), CapAiSystemEnums.SPECIFY_OPEN_EQUIPMENT);
        map.put(LinkBoxEnums.ERROR_POLLING_ADDRESS.getNumber(), CapAiSystemEnums.ABNORMAL_POLLING_RESPONSE_ADDRESS);
        map.put(LinkBoxEnums.ERROR_BARCODE_READER.getNumber(), CapAiSystemEnums.ABNORMAL_BARCODE_READER_INTERFACE);
        map.put(LinkBoxEnums.ERROR_STATUS.getNumber(), CapAiSystemEnums.STATUS_ERROR);
        map.put(LinkBoxEnums.ERROR_ADDRESSING.getNumber(), CapAiSystemEnums.ABNORMAL_ADDRESSING);
        map.put(LinkBoxEnums.ERROR_LOCAL_TIMEOUT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_RECEIVE_TIMEOUT);
        map.put(LinkBoxEnums.ERROR_LOCAL_INTERRUPT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_ERROR_INTERRUPT_OCCURS);
        map.put(LinkBoxEnums.ERROR_LOCAL_BCC.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_ABNORMAL_BCC);
        map.put(LinkBoxEnums.ERROR_LOCAL_FORMAT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_ABNORMAL_RECEPTION_DENBUN_FORMAT);
        map.put(LinkBoxEnums.ERROR_LOCAL_STATUS.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_ANN_CIRCUIT_STATUS_ERROR);
        map.put(LinkBoxEnums.ERROR_HOST_NO_FREE_PORT.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_NO_FREE_CONNECTION_PORT);
        map.put(LinkBoxEnums.ERROR_HOST_INVALID_COMMAND.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_DISABLE_COMMAND);
        map.put(LinkBoxEnums.ERROR_HOST_COMMAND_PARAMETER.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_COMMAND_PARAMETER_ERROR);
        map.put(LinkBoxEnums.ERROR_HOST_INVALID_IP.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_INVALID_HOST_IP);
        map.put(LinkBoxEnums.ERROR_NOT_HOST_COMMAND.getNumber(), CapAiSystemEnums.HOST_COMMAND_NOT_EXECUTABLE);
        map.put(LinkBoxEnums.ERROR_HOST_NOT_AKATT.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_AKATT_NOT_ACCEPTED);
        map.put(LinkBoxEnums.ERROR_HOST_SOCKET.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_SOCKET_CONNECTION_ERROR);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH1_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH1_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH2_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH2_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH3_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH3_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH4_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH4_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH5_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH5_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CH6_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CH6_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_5PIN_1_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_5PIN_1_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_5PIN_2_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_5PIN_2_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH1_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH1_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH2_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH2_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH3_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH3_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH4_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH4_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH5_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH5_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH6_OVERCURRENT.getNumber(), CapAiSystemEnums.LOCAL_COMMUNICATION_CAPLIGHT_CH6_OVERCURRENT);
        map.put(LinkBoxEnums.ERROR_AUTO_MODE_OPERATION.getNumber(), CapAiSystemEnums.OPERATION_AUTOMATIC_COMMUNICATION_MODE);
        map.put(LinkBoxEnums.ERROR_DUPLICATE_CONTROL1.getNumber(), CapAiSystemEnums.DUPLICATION_CONTROL_1);
        map.put(LinkBoxEnums.ERROR_DUPLICATE_CONTROL2.getNumber(), CapAiSystemEnums.DUPLICATION_CONTROL_2);
        map.put(LinkBoxEnums.ERROR_CONTROL_DISABLED1.getNumber(), CapAiSystemEnums.INVALID_CONTROL_1);
        map.put(LinkBoxEnums.ERROR_CONTROL_DISABLED2.getNumber(), CapAiSystemEnums.INVALID_CONTROL_2);
        map.put(LinkBoxEnums.ERROR_HOST_DISCONNECTION.getNumber(), CapAiSystemEnums.HOST_COMMUNICATION_FORCED_DISCONNECTION);
        map.put(LinkBoxEnums.ERROR_REQUEST.getNumber(), CapAiSystemEnums.ABNORMAL_REQUEST_RECEIVING);
        map.put(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber(), CapAiSystemEnums.REQUEST_SENDING_RECEIVING_DATA_ERROR);
        map.put(LinkBoxEnums.ERROR_NO_RESPONSE.getNumber(), CapAiSystemEnums.NO_RESPONSE);
        ERROR_MESSAGES = Collections.unmodifiableMap(map);
    }

    private LinkBoxProtocol() {
    }

    /**
     * Resolves a localized error description for the given protocol or client error code.
     *
     * @param errorCode error code
     * @return localized message, or {@code "???"} if unknown
     */
    public static String errorMessage(int errorCode) {
        CapAiSystemEnums entry = ERROR_MESSAGES.get(errorCode);
        return (entry != null) ? entry.toString() : "???";
    }

    /**
     * Formats a numeric unit address in {@code 0..9999} as a 4-digit zero-padded string.
     *
     * @param unit unit address
     * @return 4-digit string, or {@code null} if out of range
     */
    public static String formatUnit(int unit) {
        if ((unit < 0) || (unit > 9999)) {
            return null;
        }
        return String.format("%04d", unit);
    }

    /**
     * Validates a 4-character device address (with optional {@code '?'} wildcard digits).
     *
     * @param addr address string
     * @param allowWildcard whether {@code '?'} is permitted
     * @param min inclusive numeric minimum
     * @param max inclusive numeric maximum
     * @return normalized 4-character address, or {@code null} if invalid
     */
    public static String validateAddress(String addr, boolean allowWildcard, int min, int max) {
        if ((addr == null) || (addr.length() != 4)) {
            return null;
        }
        boolean hasWildcard = false;
        for (int i = 0; i < 4; i++) {
            char c = addr.charAt(i);
            if (c == '?') {
                if (!allowWildcard) {
                    return null;
                }
                hasWildcard = true;
            } else if ((c < '0') || (c > '9')) {
                return null;
            }
        }
        if (!hasWildcard) {
            int value = Integer.parseInt(addr, 10);
            if ((value < min) || (value > max)) {
                return null;
            }
            return addr;
        }
        if (addr.equals("0000") && (min > 0)) {
            return null;
        }
        // Check concrete range bounds when substituting 0/9 for wildcards intersects [min, max]
        int low = Integer.parseInt(addr.replace('?', '0'), 10);
        int high = Integer.parseInt(addr.replace('?', '9'), 10);
        if ((high < min) || (low > max)) {
            return null;
        }
        return addr;
    }

    /**
     * Formats an ACC-No. in {@code 0..99} as a 2-digit zero-padded string.
     *
     * @param accNumber ACC block number
     * @return 2-digit string, or {@code null} if out of range
     */
    public static String formatAccNo(int accNumber) {
        if ((accNumber < 0) || (accNumber > 99)) {
            return null;
        }
        return String.format("%02d", accNumber);
    }

    /**
     * Checks whether a 5-character display string is valid (non-null, length &lt;= 5, printable ASCII {@code 0x20..0x7E}).
     *
     * @param view display text
     * @return {@code true} if valid
     */
    public static boolean isValidView(String view) {
        if ((view == null) || (view.length() > 5)) {
            return false;
        }
        for (int i = 0; i < view.length(); i++) {
            char c = view.charAt(i);
            if ((c < 0x20) || (c == 0x7f)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Formats a valid display string as 5 characters, right-aligned with spaces.
     *
     * @param view display text
     * @return 5-character string, or {@code null} if invalid
     */
    public static String formatView5(String view) {
        if (!isValidView(view)) {
            return null;
        }
        return String.format("%5s", view);
    }

    /**
     * Encodes text in MS932 (JIS X 0201 / Shift_JIS) right-aligned with {@code 0x20} spaces to an exact byte length.
     * Rejects control characters (&lt; {@code 0x20} or {@code 0x7F}), {@code 0x0D}, and text exceeding {@code byteLen}.
     *
     * @param text input text
     * @param byteLen required fixed byte length
     * @return encoded fixed-length byte array, or {@code null} if invalid
     */
    public static byte[] encodeFixedShiftJis(String text, int byteLen) {
        if ((text == null) || (byteLen <= 0)) {
            return null;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 0x20) || (c == 0x7f)) {
                return null;
            }
        }
        CharsetEncoder encoder = MS932.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] encoded;
        try {
            ByteBuffer bb = encoder.encode(CharBuffer.wrap(text));
            encoded = new byte[bb.remaining()];
            bb.get(encoded);
        } catch (CharacterCodingException ex) {
            return null;
        }
        if (encoded.length > byteLen) {
            return null;
        }
        for (byte b : encoded) {
            if (b == CR) {
                return null;
            }
        }
        byte[] result = new byte[byteLen];
        Arrays.fill(result, (byte) 0x20);
        System.arraycopy(encoded, 0, result, byteLen - encoded.length, encoded.length);
        return result;
    }

    /**
     * Parses an even-length hexadecimal string into a byte array.
     *
     * @param hex hexadecimal string (empty string yields empty array)
     * @return decoded byte array, or {@code null} if invalid
     */
    public static byte[] parseHexBytes(String hex) {
        if (hex == null) {
            return null;
        }
        if ((hex.length() % 2) != 0) {
            return null;
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if ((hi < 0) || (lo < 0)) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /**
     * Encodes bytes as an uppercase hexadecimal string.
     *
     * @param bytes byte array
     * @return uppercase hex string, or {@code null} if {@code bytes} is {@code null}
     */
    public static String toHex(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_UPPER[v >>> 4];
            out[i * 2 + 1] = HEX_UPPER[v & 0x0F];
        }
        return new String(out);
    }

    /**
     * Converts an 8-character hex IPv4 representation (e.g. {@code "C0A80164"}) to dotted decimal
     * (e.g. {@code "192.168.1.100"}). Returns {@code null} for {@code "FFFFFFFF"} (unassigned) or invalid input.
     *
     * @param hex8 8-char hex IPv4 string
     * @return dotted IPv4 string, or {@code null} if unassigned/invalid
     */
    public static String hexIpToDotted(String hex8) {
        if ((hex8 == null) || (hex8.length() != 8) || "FFFFFFFF".equalsIgnoreCase(hex8)) {
            return null;
        }
        byte[] bytes = parseHexBytes(hex8);
        if ((bytes == null) || (bytes.length != 4)) {
            return null;
        }
        return Byte.toUnsignedInt(bytes[0]) + "."
                + Byte.toUnsignedInt(bytes[1]) + "."
                + Byte.toUnsignedInt(bytes[2]) + "."
                + Byte.toUnsignedInt(bytes[3]);
    }

    /**
     * Resolves an IPv4 hostname or address string to the 12-digit zero-padded Link Box format.
     *
     * @param host IPv4 address or hostname
     * @return 12-digit string, or {@code null} if not a valid IPv4 address
     * @throws UnknownHostException if DNS resolution fails
     */
    public static String ipv4To12Digits(String host) throws UnknownHostException {
        if (host == null) {
            return null;
        }
        byte[] adr = InetAddress.getByName(host).getAddress();
        if (adr.length != 4) {
            return null;
        }
        return String.format("%03d%03d%03d%03d",
                Byte.toUnsignedInt(adr[0]),
                Byte.toUnsignedInt(adr[1]),
                Byte.toUnsignedInt(adr[2]),
                Byte.toUnsignedInt(adr[3]));
    }

    /**
     * Maps a composite {@code LED_*} enum value to its independent {@code [LEDR, LEDG, LEDB]} triple.
     *
     * @param led composite LED enum (or {@code null} for no change)
     * @return 3-element array {@code [R, G, B]}
     */
    public static LinkBoxEnums[] ledToRgb(LinkBoxEnums led) {
        if (led == null) {
            return new LinkBoxEnums[] {
                LinkBoxEnums.LEDR_NO_CHANGE, LinkBoxEnums.LEDG_NO_CHANGE, LinkBoxEnums.LEDB_NO_CHANGE
            };
        }
        switch (led) {
            case LED_OFF:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_OFF
                };
            case LED_RED:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_OFF
                };
            case LED_GREEN:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_LIGHT, LinkBoxEnums.LEDB_OFF
                };
            case LED_BLUE:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_LIGHT
                };
            case LED_YELLOW:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_LIGHT, LinkBoxEnums.LEDB_OFF
                };
            case LED_CYAN:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_LIGHT, LinkBoxEnums.LEDB_LIGHT
                };
            case LED_MAGENTA:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_LIGHT
                };
            case LED_WHITE:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_LIGHT, LinkBoxEnums.LEDB_LIGHT
                };
            case LED_RED_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_BLINK, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_OFF
                };
            case LED_GREEN_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_BLINK, LinkBoxEnums.LEDB_OFF
                };
            case LED_BLUE_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_BLINK
                };
            case LED_YELLOW_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_BLINK, LinkBoxEnums.LEDG_BLINK, LinkBoxEnums.LEDB_OFF
                };
            case LED_CYAN_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_BLINK, LinkBoxEnums.LEDB_BLINK
                };
            case LED_MAGENTA_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_BLINK, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_BLINK
                };
            case LED_WHITE_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_BLINK, LinkBoxEnums.LEDG_BLINK, LinkBoxEnums.LEDB_BLINK
                };
            case LED_RED_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_OFF
                };
            case LED_GREEN_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_FAST_BLINK, LinkBoxEnums.LEDB_OFF
                };
            case LED_BLUE_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_FAST_BLINK
                };
            case LED_YELLOW_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDG_FAST_BLINK, LinkBoxEnums.LEDB_OFF
                };
            case LED_CYAN_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_FAST_BLINK, LinkBoxEnums.LEDB_FAST_BLINK
                };
            case LED_MAGENTA_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_FAST_BLINK
                };
            case LED_WHITE_FAST_BLINK:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDG_FAST_BLINK, LinkBoxEnums.LEDB_FAST_BLINK
                };
            case LED_NO_CHANGE:
            default:
                return new LinkBoxEnums[] {
                    LinkBoxEnums.LEDR_NO_CHANGE, LinkBoxEnums.LEDG_NO_CHANGE, LinkBoxEnums.LEDB_NO_CHANGE
                };
        }
    }

    /**
     * Encodes a binary 3-byte display mode ({@code Set2AK1..3}, {@code SetLightAK1}).
     * Rejects {@code null} arguments and any byte equal to {@code 0x0D} (CR).
     *
     * @param dir direction nibble
     * @param ledR red LED (LED2) nibble
     * @param ledG green LED (LED1) nibble
     * @param ledB blue LED (LED0) nibble
     * @param seg segment nibble
     * @param buz buzzer nibble
     * @return 3-byte mode array, or {@code null} if invalid or contains {@code 0x0D}
     */
    public static byte[] encodeBinaryMode3(LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        if ((dir == null) || (ledR == null) || (ledG == null) || (ledB == null)
                || (seg == null) || (buz == null)) {
            return null;
        }
        int b0 = ((dir.getNumber() & 0x0F) << 4) | (ledR.getNumber() & 0x0F);
        int b1 = ((ledG.getNumber() & 0x0F) << 4) | (ledB.getNumber() & 0x0F);
        int b2 = ((seg.getNumber() & 0x0F) << 4) | (buz.getNumber() & 0x0F);
        if ((b0 == CR) || (b1 == CR) || (b2 == CR)) {
            return null;
        }
        return new byte[] { (byte) b0, (byte) b1, (byte) b2 };
    }

    /**
     * Encodes an ASCII 6-character display mode ({@code SetM}, {@code SetAm1..3}, {@code SetL1}).
     *
     * @param dir direction nibble
     * @param ledR red LED (LED2) nibble
     * @param ledG green LED (LED1) nibble
     * @param ledB blue LED (LED0) nibble
     * @param seg segment nibble
     * @param buz buzzer nibble
     * @return 6-char hex string, or {@code null} if any argument is {@code null}
     */
    public static String encodeAsciiMode6(LinkBoxEnums dir, LinkBoxEnums ledR, LinkBoxEnums ledG,
            LinkBoxEnums ledB, LinkBoxEnums seg, LinkBoxEnums buz) {
        if ((dir == null) || (ledR == null) || (ledG == null) || (ledB == null)
                || (seg == null) || (buz == null)) {
            return null;
        }
        return dir.getString() + ledR.getString() + ledG.getString()
                + ledB.getString() + seg.getString() + buz.getString();
    }

    /**
     * Encodes the ANS/CAN key configuration byte for {@code Set1AK} parameter 3 and {@code Set2AK4}.
     * Each 2-bit field must be {@code 0} (00), {@code 1} (01), or {@code 3} (11 = no change).
     * Bits 7..6 are fixed to {@code 01}.
     *
     * @param canRedisplay CAN re-display after completion (0: no, 1: yes, 3: no change)
     * @param canKey CAN key setting (0: enabled, 1: disabled, 3: no change)
     * @param ansKey ANS key setting (0: enabled, 1: disabled, 3: no change)
     * @return unsigned byte value {@code 0..255}, or {@code -1} if invalid or equal to {@code 0x0D}
     */
    public static int encodeKeyByte(int canRedisplay, int canKey, int ansKey) {
        if (!isValidKeyField(canRedisplay) || !isValidKeyField(canKey) || !isValidKeyField(ansKey)) {
            return -1;
        }
        // Layout: [01][canRedisplay:2][canKey:2][ansKey:2]
        int value = 0x40 | (canRedisplay << 4) | (canKey << 2) | ansKey;
        return (value == CR) ? -1 : value;
    }

    /**
     * Encodes the ANS/CAN key configuration as an 8-character binary ASCII string for {@code SetM} and {@code SetAm4}.
     *
     * @param canRedisplay CAN re-display after completion (0, 1, or 3)
     * @param canKey CAN key setting (0, 1, or 3)
     * @param ansKey ANS key setting (0, 1, or 3)
     * @return 8-char binary string (e.g. {@code "01000000"}), or {@code null} if invalid
     */
    public static String encodeKeyAscii8(int canRedisplay, int canKey, int ansKey) {
        if (!isValidKeyField(canRedisplay) || !isValidKeyField(canKey) || !isValidKeyField(ansKey)) {
            return null;
        }
        return "01" + keyBits(canRedisplay) + keyBits(canKey) + keyBits(ansKey);
    }

    private static boolean isValidKeyField(int v) {
        return (v == 0) || (v == 1) || (v == 3);
    }

    private static String keyBits(int v) {
        if (v == 1) {
            return "01";
        }
        if (v == 3) {
            return "11";
        }
        return "00";
    }

    /**
     * Encodes a display-condition byte for {@code Set1AK} parameters 1, 2, or 5.
     * Each 2-bit field must be {@code 0..3}.
     *
     * @param colorBits bits 7..6
     * @param buzBits bits 5..4
     * @param ledBits bits 3..2
     * @param segBits bits 1..0
     * @return unsigned byte value, or {@code -1} if invalid or equal to {@code 0x0D}
     */
    public static int encodeSet1AKDisplayByte(int colorBits, int buzBits, int ledBits, int segBits) {
        if ((colorBits < 0) || (colorBits > 3) || (buzBits < 0) || (buzBits > 3)
                || (ledBits < 0) || (ledBits > 3) || (segBits < 0) || (segBits > 3)) {
            return -1;
        }
        int value = (colorBits << 6) | (buzBits << 4) | (ledBits << 2) | segBits;
        return (value == CR) ? -1 : value;
    }

    /**
     * Encodes the blink-speed byte for {@code Set1AK} parameter 4.
     *
     * @param canFast {@code true} for fast blink after CAN press
     * @param normalFast {@code true} for fast blink in normal display
     * @param ansFast {@code true} for fast blink after ANS press
     * @return unsigned byte value
     */
    public static int encodeSet1AKSpeedByte(boolean canFast, boolean normalFast, boolean ansFast) {
        // Fixed bits: 7..6 = 01, 4..3 = 00, 0 = 0
        return 0x40 | (canFast ? 0x20 : 0) | (normalFast ? 0x04 : 0) | (ansFast ? 0x02 : 0);
    }

    /**
     * Validates a 9-character LED pattern for {@code Set2AK9} / {@code SetAm9} (each digit {@code '0'..'4'}).
     *
     * @param pattern 9-digit pattern string
     * @return {@code true} if valid
     */
    public static boolean validateSet2AK9Pattern(String pattern) {
        if ((pattern == null) || (pattern.length() != 9)) {
            return false;
        }
        for (int i = 0; i < 9; i++) {
            char c = pattern.charAt(i);
            if ((c < '0') || (c > '4')) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates and normalizes a Link Box III logical channel code ({@code "0"} if allowed, {@code "1".."7"}, or {@code "F"}).
     *
     * @param ch channel string
     * @param allowZero whether {@code "0"} (all channels) is permitted
     * @return uppercase channel character string, or {@code null} if invalid
     */
    public static String validateChannel(String ch, boolean allowZero) {
        if (ch == null) {
            return null;
        }
        String upper = ch.trim().toUpperCase(Locale.ROOT);
        if (upper.length() != 1) {
            return null;
        }
        char c = upper.charAt(0);
        if (c == '0') {
            return allowZero ? "0" : null;
        }
        if (((c >= '1') && (c <= '7')) || (c == 'F')) {
            return upper;
        }
        return null;
    }

    /**
     * Maps a single-character unit state code from {@code ChkAK}/{@code #ChkAK}/{@code GetDev}/{@code GetDev2}
     * to its symbolic name.
     *
     * @param stateCode state character ({@code '0'..'6'} or {@code '?'})
     * @return symbolic state name
     */
    public static String unitStateName(char stateCode) {
        switch (stateCode) {
            case '0':
                return "POWER_ON";
            case '1':
                return "IDLE";
            case '2':
                return "PICKING";
            case '3':
                return "PICKING_CAN_PRESSED";
            case '4':
                return "COMPLETED";
            case '5':
                return "SHORTAGE";
            case '6':
                return "MAINTENANCE";
            case '?':
                return "ABNORMAL";
            default:
                return "UNKNOWN";
        }
    }

    /**
     * Maps a work-completion status byte from {@code GetAK}/{@code AKATT} to its symbolic name.
     *
     * @param status status byte value
     * @return {@code "NORMAL"}, {@code "CAN"}, or {@code "ERROR"}
     */
    public static String workStatusName(int status) {
        if (status == 0x00) {
            return "NORMAL";
        }
        if (status == 0x10) {
            return "CAN";
        }
        return "ERROR";
    }
}
