package ken.mizoguch.webviewer.capai.common;

import java.util.Arrays;
import java.util.Locale;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class LinkBoxProtocolTest {

    public LinkBoxProtocolTest() {
    }

    @AfterEach
    void restoreLocale() {
        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        Locale.setDefault(Locale.Category.DISPLAY, Locale.US);
        for (CapAiSystemEnums entry : CapAiSystemEnums.values()) {
            entry.resetLang();
        }
    }

    @Test
    @DisplayName("errorMessage resolves legacy and Link Box III error codes in EN and JA")
    void testErrorMessages() {
        assertEquals("ACCNo Sync Management Mismatch",
                LinkBoxProtocol.errorMessage(LinkBoxEnums.ERROR_ACC_SYNC_MISMATCH.getNumber()));
        assertEquals("Local Communication: 5-pin Terminal 1 Overcurrent",
                LinkBoxProtocol.errorMessage(LinkBoxEnums.ERROR_LOCAL_5PIN_1_OVERCURRENT.getNumber()));
        assertEquals("Local Communication: 5-pin Terminal 2 Overcurrent",
                LinkBoxProtocol.errorMessage(LinkBoxEnums.ERROR_LOCAL_5PIN_2_OVERCURRENT.getNumber()));
        assertEquals("Local Communication: CapLight ch1 Overcurrent",
                LinkBoxProtocol.errorMessage(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH1_OVERCURRENT.getNumber()));
        assertEquals("Local Communication: CapLight ch6 Overcurrent",
                LinkBoxProtocol.errorMessage(LinkBoxEnums.ERROR_LOCAL_CAPLIGHT_CH6_OVERCURRENT.getNumber()));
        assertEquals("???", LinkBoxProtocol.errorMessage(0xEE));

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, "ja");
        assertTrue(LinkBoxProtocol.errorMessage(0x01).contains("ACCNo"));
        assertTrue(LinkBoxProtocol.errorMessage(0x77).contains("過電流"));
        assertTrue(LinkBoxProtocol.errorMessage(0x7E).contains("キャップライト"));
    }

    @Test
    @DisplayName("address, unit, accNo, channel, and view validators enforce protocol bounds")
    void testValidators() {
        assertEquals("0000", LinkBoxProtocol.formatUnit(0));
        assertEquals("9999", LinkBoxProtocol.formatUnit(9999));
        assertNull(LinkBoxProtocol.formatUnit(-1));
        assertNull(LinkBoxProtocol.formatUnit(10000));

        assertEquals("1001", LinkBoxProtocol.validateAddress("1001", false, 1, 7999));
        assertNull(LinkBoxProtocol.validateAddress("10??", false, 1, 7999));
        assertEquals("10??", LinkBoxProtocol.validateAddress("10??", true, 1, 7999));
        assertEquals("????", LinkBoxProtocol.validateAddress("????", true, 1, 9999));
        assertNull(LinkBoxProtocol.validateAddress("0000", true, 1, 9999));
        assertNull(LinkBoxProtocol.validateAddress("8000", true, 8001, 8099));
        assertEquals("80??", LinkBoxProtocol.validateAddress("80??", true, 8001, 8099));
        assertNull(LinkBoxProtocol.validateAddress("7???", true, 8001, 8099));
        assertEquals("91??", LinkBoxProtocol.validateAddress("91??", true, 9101, 9199));
        assertNull(LinkBoxProtocol.validateAddress("123", true, 0, 9999));

        assertEquals("00", LinkBoxProtocol.formatAccNo(0));
        assertEquals("99", LinkBoxProtocol.formatAccNo(99));
        assertNull(LinkBoxProtocol.formatAccNo(-1));
        assertNull(LinkBoxProtocol.formatAccNo(100));

        assertTrue(LinkBoxProtocol.isValidView(""));
        assertTrue(LinkBoxProtocol.isValidView("12345"));
        assertFalse(LinkBoxProtocol.isValidView(null));
        assertFalse(LinkBoxProtocol.isValidView("123456"));
        assertFalse(LinkBoxProtocol.isValidView("A\rB"));
        assertFalse(LinkBoxProtocol.isValidView("A\u007FB"));
        assertEquals("   OK", LinkBoxProtocol.formatView5("OK"));
        assertNull(LinkBoxProtocol.formatView5("TOOLONG"));

        assertEquals("0", LinkBoxProtocol.validateChannel("0", true));
        assertNull(LinkBoxProtocol.validateChannel("0", false));
        assertEquals("7", LinkBoxProtocol.validateChannel("7", false));
        assertEquals("F", LinkBoxProtocol.validateChannel("f", false));
        assertNull(LinkBoxProtocol.validateChannel("8", true));
        assertNull(LinkBoxProtocol.validateChannel("FF", true));
    }

    @Test
    @DisplayName("encodeFixedShiftJis handles ASCII, half-width katakana, padding, and invalid input")
    void testEncodeFixedShiftJis() {
        byte[] ascii = LinkBoxProtocol.encodeFixedShiftJis("1234", 12);
        assertNotNull(ascii);
        assertEquals(12, ascii.length);
        assertEquals("        1234", new String(ascii, LinkBoxProtocol.MS932));

        byte[] kana = LinkBoxProtocol.encodeFixedShiftJis("ﾋﾟｯｸ12", 12);
        assertNotNull(kana);
        assertEquals(12, kana.length);
        assertEquals("      ﾋﾟｯｸ12", new String(kana, LinkBoxProtocol.MS932));

        assertNull(LinkBoxProtocol.encodeFixedShiftJis(null, 12));
        assertNull(LinkBoxProtocol.encodeFixedShiftJis("1234567890123", 12));
        assertNull(LinkBoxProtocol.encodeFixedShiftJis("A\rB", 12));
    }

    @Test
    @DisplayName("hex helpers, IP conversion, binary/ASCII mode encoders, and Set2AK9 validation")
    void testEncodersAndHelpers() {
        byte[] parsed = LinkBoxProtocol.parseHexBytes("0aFF1b");
        assertArrayEquals(new byte[] { 0x0A, (byte) 0xFF, 0x1B }, parsed);
        assertEquals("0AFF1B", LinkBoxProtocol.toHex(parsed));
        assertArrayEquals(new byte[0], LinkBoxProtocol.parseHexBytes(""));
        assertNull(LinkBoxProtocol.parseHexBytes("ABC"));
        assertNull(LinkBoxProtocol.parseHexBytes("ZZZZ"));
        assertNull(LinkBoxProtocol.parseHexBytes(null));

        assertEquals("192.168.1.100", LinkBoxProtocol.hexIpToDotted("C0A80164"));
        assertNull(LinkBoxProtocol.hexIpToDotted("FFFFFFFF"));
        assertNull(LinkBoxProtocol.hexIpToDotted("C0A8"));

        byte[] mode3 = LinkBoxProtocol.encodeBinaryMode3(
                LinkBoxEnums.DIRECTION_UP,
                LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_BLINK,
                LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_FAST_BLINK);
        assertArrayEquals(new byte[] { 0x22, 0x13, 0x24 }, mode3);
        assertNull(LinkBoxProtocol.encodeBinaryMode3(null,
                LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_OFF,
                LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF));

        assertEquals("221324", LinkBoxProtocol.encodeAsciiMode6(
                LinkBoxEnums.DIRECTION_UP,
                LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_BLINK,
                LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_FAST_BLINK));

        assertEquals(0x40, LinkBoxProtocol.encodeKeyByte(0, 0, 0));
        assertEquals(0x55, LinkBoxProtocol.encodeKeyByte(1, 1, 1));
        assertEquals(0x7F, LinkBoxProtocol.encodeKeyByte(3, 3, 3));
        assertEquals(-1, LinkBoxProtocol.encodeKeyByte(2, 0, 0));
        assertEquals("01000111", LinkBoxProtocol.encodeKeyAscii8(0, 1, 3));
        assertNull(LinkBoxProtocol.encodeKeyAscii8(2, 0, 0));

        assertEquals(0x09, LinkBoxProtocol.encodeSet1AKDisplayByte(0, 0, 2, 1));
        assertEquals(-1, LinkBoxProtocol.encodeSet1AKDisplayByte(0, 0, 3, 1)); // 0x0D == CR rejected
        assertEquals(0x40, LinkBoxProtocol.encodeSet1AKSpeedByte(false, false, false));
        assertEquals(0x66, LinkBoxProtocol.encodeSet1AKSpeedByte(true, true, true));

        assertTrue(LinkBoxProtocol.validateSet2AK9Pattern("222000111"));
        assertTrue(LinkBoxProtocol.validateSet2AK9Pattern("012344321"));
        assertFalse(LinkBoxProtocol.validateSet2AK9Pattern("22200011"));
        assertFalse(LinkBoxProtocol.validateSet2AK9Pattern("222000115"));
        assertFalse(LinkBoxProtocol.validateSet2AK9Pattern(null));

        assertEquals("POWER_ON", LinkBoxProtocol.unitStateName('0'));
        assertEquals("IDLE", LinkBoxProtocol.unitStateName('1'));
        assertEquals("PICKING", LinkBoxProtocol.unitStateName('2'));
        assertEquals("PICKING_CAN_PRESSED", LinkBoxProtocol.unitStateName('3'));
        assertEquals("COMPLETED", LinkBoxProtocol.unitStateName('4'));
        assertEquals("SHORTAGE", LinkBoxProtocol.unitStateName('5'));
        assertEquals("MAINTENANCE", LinkBoxProtocol.unitStateName('6'));
        assertEquals("ABNORMAL", LinkBoxProtocol.unitStateName('?'));
        assertEquals("UNKNOWN", LinkBoxProtocol.unitStateName('9'));

        assertEquals("NORMAL", LinkBoxProtocol.workStatusName(0x00));
        assertEquals("CAN", LinkBoxProtocol.workStatusName(0x10));
        assertEquals("ERROR", LinkBoxProtocol.workStatusName(0x5F));

        byte[] fullDots = new byte[12];
        Arrays.fill(fullDots, (byte) 0xFF);
        assertEquals("FFFFFFFFFFFFFFFFFFFFFFFF", LinkBoxProtocol.toHex(fullDots));
    }
}
