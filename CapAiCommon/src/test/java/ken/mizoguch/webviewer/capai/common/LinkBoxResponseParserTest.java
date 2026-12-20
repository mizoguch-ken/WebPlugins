package ken.mizoguch.webviewer.capai.common;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class LinkBoxResponseParserTest {

    public LinkBoxResponseParserTest() {
    }

    @Test
    @DisplayName("parses simple ACK/NAK responses across all command headers")
    void testSimpleHeaders() {
        String[] headers = {
            "PortClose", "Disconnect", "InitAK", "#InitAK", "Mnt", "AddrAK",
            "SetAutoATT", "ClearAutoATT", "Set1AK", "Set2AK1", "Set2AK2", "Set2AK3",
            "Set2AK4", "Set2AK7", "Set2AK9", "SetM", "SetAm1", "SetAm2", "SetAm3",
            "SetAm4", "SetAm7", "SetAm9", "LightAK", "#LightAK", "SetLightAK1", "SetL1",
            "DemoAK", "ClearAK", "BD", "LightAN", "DT", "OpenIF", "CloseIF", "WatchIF",
            "InitIF", "StartDev", "Lock", "UnLock", "ClearLock", "ClearErrCode",
            "LogControl", "SetDate", "SetTime", "SetIPAddr", "SetHostAddr"
        };
        for (String h : headers) {
            LinkBoxResponse ok = LinkBoxResponseParser.parse(h, h + "00");
            assertEquals(0x00, ok.getErrorCode(), "failed for " + h);
            LinkBoxResponse err = LinkBoxResponseParser.parse(h, h + "27");
            assertEquals(0x27, err.getErrorCode(), "failed error parse for " + h);
        }
        // SetTime responds with "GetTime<ERR:2>"
        LinkBoxResponse setTimeQuirk = LinkBoxResponseParser.parse("SetTime", "GetTime00");
        assertEquals(0x00, setTimeQuirk.getErrorCode());
    }

    @Test
    @DisplayName("parses GetPortInfo, Connect, @, ChkAK, #ChkAK, BayLamp, and GetErrCode")
    void testAdminAndDeviceStateResponses() {
        LinkBoxResponse portEmpty = LinkBoxResponseParser.parse("GetPortInfo", "GetPortInfo00");
        assertEquals(0, portEmpty.getErrorCode());
        assertNull(portEmpty.getIpAddress());

        LinkBoxResponse portBusy = LinkBoxResponseParser.parse("GetPortInfo", "GetPortInfo00C0A80164");
        assertEquals(0, portBusy.getErrorCode());
        assertEquals("C0A80164", portBusy.getIpAddress());
        assertEquals("192.168.1.100", portBusy.getIpAddressFormatted());

        LinkBoxResponse conn = LinkBoxResponseParser.parse("Connect", "Connect00C35B");
        assertEquals(0, conn.getErrorCode());
        assertEquals(50011, conn.getPortNumber());

        LinkBoxResponse connErr = LinkBoxResponseParser.parse("Connect", "Connect64");
        assertEquals(0x64, connErr.getErrorCode());
        assertNull(connErr.getPortNumber());

        LinkBoxResponse at = LinkBoxResponseParser.parse("@", "@0012");
        assertEquals(0, at.getErrorCode());
        assertEquals("12", at.getVersion());

        LinkBoxResponse chk = LinkBoxResponseParser.parse("ChkAK", "ChkAK0010012");
        assertEquals(0, chk.getErrorCode());
        assertEquals(1001, chk.getUnitNumber());
        assertEquals("2", chk.getUnitState());
        assertEquals("PICKING", chk.getUnitStateName());

        LinkBoxResponse fchk = LinkBoxResponseParser.parse("#ChkAK", "#ChkAK001002?");
        assertEquals(0, fchk.getErrorCode());
        assertEquals(1002, fchk.getUnitNumber());
        assertEquals("ABNORMAL", fchk.getUnitStateName());

        LinkBoxResponse lamp = LinkBoxResponseParser.parse("BayLamp", "BayLamp100");
        assertEquals(0, lamp.getErrorCode());
        assertEquals(1, lamp.getSwitchState());

        LinkBoxResponse errCode = LinkBoxResponseParser.parse("GetErrCode", "GetErrCode553");
        assertEquals(5, errCode.getIpAddress1());
        assertEquals(0x53, errCode.getErrorCode());
    }

    @Test
    @DisplayName("parses GetAK for session check (0x80), idle (0x00), single, <view>, and multi-item blocks")
    void testGetAKResponses() {
        LinkBoxResponse autoIdle = LinkBoxResponseParser.parse("GetAK", "GetAK80n");
        assertEquals(0x80, autoIdle.getErrorCode());
        assertEquals("n", autoIdle.getStatus());

        LinkBoxResponse autoBusy = LinkBoxResponseParser.parse("GetAK", "GetAK00b");
        assertEquals(0x00, autoBusy.getErrorCode());
        assertEquals("b", autoBusy.getStatus());

        LinkBoxResponse single = LinkBoxResponseParser.parse("GetAK", "GetAK00100100");
        assertEquals(0, single.getErrorCode());
        assertEquals(1, single.getWorkItems().size());
        assertEquals(1001, single.getWorkItems().get(0).getUnitNumber());
        assertEquals("NORMAL", single.getWorkItems().get(0).getStatusName());
        assertFalse(single.getWorkItems().get(0).isAbnormal());
        assertEquals(1001, single.getUnitNumber());
        assertEquals("00", single.getStatus());

        LinkBoxResponse withView = LinkBoxResponseParser.parse("GetAK", "GetAK00100200<  012>");
        assertEquals(0, withView.getErrorCode());
        assertEquals(1, withView.getWorkItems().size());
        assertEquals("  012", withView.getWorkItems().get(0).getView());

        LinkBoxResponse multi = LinkBoxResponseParser.parse("GetAK", "GetAK8010010010021010035F100400<   99>");
        assertEquals(0x80, multi.getErrorCode());
        assertEquals(4, multi.getWorkItems().size());
        assertEquals("CAN", multi.getWorkItems().get(1).getStatusName());
        assertFalse(multi.getWorkItems().get(1).isAbnormal());
        assertEquals("ERROR", multi.getWorkItems().get(2).getStatusName());
        assertTrue(multi.getWorkItems().get(2).isAbnormal());
        assertEquals("   99", multi.getWorkItems().get(3).getView());
    }

    @Test
    @DisplayName("parses GetLock with zero, one, and multiple lock entries")
    void testGetLockResponses() {
        LinkBoxResponse none = LinkBoxResponseParser.parse("GetLock", "GetLock00");
        assertEquals(0, none.getErrorCode());
        assertNull(none.getLocks());

        LinkBoxResponse multi = LinkBoxResponseParser.parse("GetLock",
                "GetLock001001C0A80164C35B1002C0A80165C35C");
        assertEquals(0, multi.getErrorCode());
        assertEquals(2, multi.getLocks().size());
        assertEquals(1001, multi.getUnitNumber());
        assertEquals("C0A80164", multi.getIpAddress());
        assertEquals("192.168.1.100", multi.getIpAddressFormatted());
        assertEquals(50011, multi.getPortNumber());
        assertEquals(1002, multi.getLocks().get(1).getUnitNumber());
        assertEquals("192.168.1.101", multi.getLocks().get(1).getIpAddressFormatted());
        assertEquals(50012, multi.getLocks().get(1).getPortNumber());
    }

    @Test
    @DisplayName("parses GetDev, GetDev2, GetNum, GetDate, GetTime, and Reboot<READY> bug fix")
    void testInfoAndRebootResponses() {
        String hostIpsComma = "C0A80A65,FFFFFFFF,FFFFFFFF,FFFFFFFF";
        String dev1 = "10011F1C0A80A652C0A80A651FFFFFFFF";
        String dev2 = "91017F0FFFFFFFF1FFFFFFFF2C0A80A65";
        LinkBoxResponse getDev2 = LinkBoxResponseParser.parse("GetDev2", "GetDev200" + hostIpsComma + "8001" + dev1 + dev2);
        assertEquals(0, getDev2.getErrorCode());
        assertEquals("8001", getDev2.getCapLightBaseAddress());
        assertEquals(4, getDev2.getHostAddresses().size());
        assertEquals(1, getDev2.getHostAddressesFormatted().size());
        assertEquals("192.168.10.101", getDev2.getHostAddressesFormatted().get(0));
        assertEquals(2, getDev2.getDevices().size());
        assertEquals(1001, getDev2.getDevices().get(0).getAddress());
        assertTrue(getDev2.getDevices().get(0).isLocked());
        assertEquals("PICKING", getDev2.getDevices().get(0).getUnitStateName());
        assertEquals(9101, getDev2.getDevices().get(1).getAddress());
        assertEquals("7", getDev2.getDevices().get(1).getSerialPort());
        assertEquals("PICKING", getDev2.getDevices().get(1).getBcrStateName());

        // Contiguous host IPs without commas
        LinkBoxResponse getDev = LinkBoxResponseParser.parse("GetDev",
                "GetDev00C0A80A65FFFFFFFFFFFFFFFFFFFFFFFF8000" + dev1);
        assertEquals(0, getDev.getErrorCode());
        assertEquals(1, getDev.getDevices().size());

        // GetNum both with GetNum header and GetDev header quirk
        LinkBoxResponse numAll = LinkBoxResponseParser.parse("GetNum", "GetDev001<10>2<5>7<2>F<1>");
        assertEquals(0, numAll.getErrorCode());
        assertEquals(10, numAll.getChannelCounts().get("1"));
        assertEquals(5, numAll.getChannelCounts().get("2"));
        assertEquals(2, numAll.getChannelCounts().get("7"));
        assertEquals(1, numAll.getChannelCounts().get("F"));

        LinkBoxResponse numOne = LinkBoxResponseParser.parse("GetNum", "GetNum003<42>");
        assertEquals(0, numOne.getErrorCode());
        assertEquals(42, numOne.getChannelCounts().get("3"));

        LinkBoxResponse date = LinkBoxResponseParser.parse("GetDate", "GetDate0020261220");
        assertEquals(0, date.getErrorCode());
        assertEquals("20261220", date.getDate());

        LinkBoxResponse time = LinkBoxResponseParser.parse("GetTime", "GetTime00163045");
        assertEquals(0, time.getErrorCode());
        assertEquals("163045", time.getTime());

        // Fixed bug: Reboot00<READY> previously parsed substring(13,15) = "Y>" -> NumberFormatException
        LinkBoxResponse reboot1 = LinkBoxResponseParser.parse("Reboot", "Reboot00<READY>");
        assertEquals(0x00, reboot1.getErrorCode());
        assertEquals(Boolean.TRUE, reboot1.getReady());

        LinkBoxResponse rebootErr = LinkBoxResponseParser.parse("Reboot", "Reboot69");
        assertEquals(0x69, rebootErr.getErrorCode());
        assertNull(rebootErr.getReady());

        JsonObject json = getDev2.toJsonObject();
        assertEquals(0, json.get("errorCode").getAsInt());
        assertEquals(2, json.getAsJsonArray("devices").size());
    }

    @Test
    @DisplayName("handles malformed and unknown responses safely")
    void testMalformedAndUnknown() {
        assertEquals(LinkBoxEnums.ERROR_NO_RESPONSE.getNumber(), LinkBoxResponseParser.parse("InitAK", "").getErrorCode());
        assertEquals(LinkBoxEnums.ERROR_NO_RESPONSE.getNumber(), LinkBoxResponseParser.parse("InitAK", null).getErrorCode());
        assertEquals(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber(), LinkBoxResponseParser.parse("InitAK", "InitAK0").getErrorCode());
        assertEquals(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber(), LinkBoxResponseParser.parse("InitAK", "InitAKZZ").getErrorCode());
        assertEquals(LinkBoxEnums.ERROR_REQUEST_DATA.getNumber(), LinkBoxResponseParser.parse("GetAK", "GetAK00100100<BAD").getErrorCode());
        assertEquals(LinkBoxEnums.ERROR_REQUEST.getNumber(), LinkBoxResponseParser.parse("InitAK", "TotallyUnknown").getErrorCode());
        assertEquals(0x00, LinkBoxResponseParser.parse("CustomCmd", "CustomCmd00").getErrorCode());
    }
}
