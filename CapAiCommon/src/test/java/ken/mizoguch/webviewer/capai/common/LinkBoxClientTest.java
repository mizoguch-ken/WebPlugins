package ken.mizoguch.webviewer.capai.common;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * LinkBoxClient unit and loopback integration tests covering Link Box III commands.
 */
public class LinkBoxClientTest {

    public LinkBoxClientTest() {
    }

    private static final int WORK_ORDER_PORT = 50001;

    static class Recorder implements LinkBoxClientListener {

        private final List<Integer> errors_ = Collections.synchronizedList(new ArrayList<>());
        private final List<String> messages_ = Collections.synchronizedList(new ArrayList<>());
        private int starts_;
        private int stops_;

        List<Integer> errors() {
            return errors_;
        }

        List<String> messages() {
            return messages_;
        }

        int starts() {
            return starts_;
        }

        int stops() {
            return stops_;
        }

        @Override
        public void startLinkBoxClient() {
            starts_++;
        }

        @Override
        public void stopLinkBoxClient() {
            stops_++;
        }

        @Override
        public void requestLinkBoxClient(String command, String request) {
        }

        @Override
        public void responseLinkBoxClient(String command, String response, Integer errorCode, String ipAddress,
                Integer unitNumber, Integer portNumber, Integer ipAddress1, String status) {
        }

        @Override
        public void errorLinkBoxClient(int errorCode, String message) {
            errors_.add(errorCode);
            messages_.add(message);
        }
    }

    static final class MockLinkBox implements AutoCloseable {
        final ServerSocket connectSocket_;
        final ServerSocket adminSocket_;
        final ServerSocket workSocket_;
        final ExecutorService pool_ = Executors.newCachedThreadPool();
        final List<byte[]> receivedWorkFrames_ = Collections.synchronizedList(new ArrayList<>());
        final List<String> receivedAdminFrames_ = Collections.synchronizedList(new ArrayList<>());
        volatile boolean running_ = true;

        MockLinkBox(Function<byte[], byte[]> workResponder) throws IOException {
            InetAddress loopback = InetAddress.getLoopbackAddress();
            connectSocket_ = new ServerSocket(0, 5, loopback);
            adminSocket_ = new ServerSocket(0, 5, loopback);
            workSocket_ = new ServerSocket(0, 5, loopback);

            pool_.execute(() -> {
                while (running_) {
                    try (Socket s = connectSocket_.accept()) {
                        String resp = String.format("Connect00%04X\r", workSocket_.getLocalPort());
                        s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                        s.getOutputStream().flush();
                    } catch (IOException ex) {
                        if (running_) {
                            break;
                        }
                    }
                }
            });

            pool_.execute(() -> {
                while (running_) {
                    try (Socket s = adminSocket_.accept()) {
                        InputStream in = new BufferedInputStream(s.getInputStream());
                        OutputStream out = s.getOutputStream();
                        byte[] frame = readCrFrame(in);
                        if (frame != null) {
                            String text = new String(frame, StandardCharsets.ISO_8859_1);
                            receivedAdminFrames_.add(text);
                            String reply = text.startsWith("PortClose")
                                    ? "PortClose00\r"
                                    : "GetPortInfo00C0A80164\r";
                            out.write(reply.getBytes(StandardCharsets.ISO_8859_1));
                            out.flush();
                        }
                    } catch (IOException ex) {
                        if (running_) {
                            break;
                        }
                    }
                }
            });

            pool_.execute(() -> {
                while (running_) {
                    try (Socket s = workSocket_.accept()) {
                        InputStream in = new BufferedInputStream(s.getInputStream());
                        OutputStream out = s.getOutputStream();
                        while (running_) {
                            byte[] frame = readCrFrame(in);
                            if (frame == null) {
                                break;
                            }
                            receivedWorkFrames_.add(frame);
                            byte[] reply = workResponder.apply(frame);
                            if (reply != null) {
                                out.write(reply);
                                out.write(LinkBoxProtocol.CR);
                                out.flush();
                            }
                        }
                    } catch (IOException ex) {
                        if (running_) {
                            break;
                        }
                    }
                }
            });
        }

        private static byte[] readCrFrame(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1) {
                if (b == LinkBoxProtocol.CR) {
                    return buf.toByteArray();
                }
                buf.write(b);
            }
            return null;
        }

        @Override
        public void close() throws IOException {
            running_ = false;
            connectSocket_.close();
            adminSocket_.close();
            workSocket_.close();
            pool_.shutdownNow();
        }
    }

    private LinkBoxClient client_;
    private Recorder recorder_;

    @BeforeEach
    void setUp() {
        recorder_ = new Recorder();
        client_ = new LinkBoxClient();
        client_.addLinkBoxClientListener(recorder_);
    }

    @AfterEach
    void tearDown() {
        client_.removeLinkBoxClientListener(recorder_);
    }

    @Test
    @DisplayName("a new client is not running and holds no port")
    public void testInitialState() {
        assertFalse(client_.isRunning());
        assertEquals(0, client_.getConnectionPort());
        assertEquals(50001, client_.getConnectPort());
        assertEquals(50099, client_.getAdminPort());
        assertNull(client_.getServerAddress());
        assertEquals(0, client_.getTimeout());
        assertNull(client_.getLastResponse());

        client_.setConnectionPort(50011);
        assertEquals(50011, client_.getConnectionPort());
        client_.setTimeout(1500);
        assertEquals(1500, client_.getTimeout());
    }

    @Test
    @DisplayName("the address of the Link Box is kept when it can be read")
    public void testSetServerAddress() throws Exception {
        assertTrue(client_.setServerAddress("127.0.0.1"));
        assertEquals("127.0.0.1", client_.getServerAddress());
        assertTrue(client_.setServerAddress(InetAddress.getByName("127.0.0.1")));
        assertTrue(client_.setServerAddress((byte) 127, (byte) 0, (byte) 0, (byte) 1));
        assertTrue(recorder_.errors().isEmpty());
    }

    @Test
    @DisplayName("an address which can not be read is refused and reported")
    public void testRefuseAnUnreadableAddress() {
        assertFalse(client_.setServerAddress("300.1.1.1"));
        assertEquals(1, recorder_.errors().size());
        assertEquals(LinkBoxEnums.ERROR_EXCEPTION.getNumber(), recorder_.errors().get(0));
    }

    @Test
    @DisplayName("the same listener is not added twice")
    public void testListenerIsAddedOnce() {
        client_.addLinkBoxClientListener(recorder_);
        client_.addLinkBoxClientListener(recorder_);
        client_.exceptionCaught(new IllegalStateException("once"));
        assertEquals(1, recorder_.errors().size());
        assertEquals(LinkBoxEnums.ERROR_EXCEPTION.getNumber(), recorder_.errors().get(0));
    }

    @Test
    @DisplayName("a removed listener is not reported any more")
    public void testRemoveListener() {
        client_.removeLinkBoxClientListener(recorder_);
        client_.exceptionCaught(new IllegalStateException("never"));
        assertTrue(recorder_.errors().isEmpty());
    }

    @Test
    @DisplayName("the client which holds no address refuses to start and reports it")
    public void testStartWithoutAddress() {
        assertFalse(client_.start());
        assertFalse(client_.isRunning());
        assertEquals(1, recorder_.errors().size());
        assertEquals(LinkBoxEnums.ERROR_SET_ADDRESS.getNumber(), recorder_.errors().get(0));
        assertEquals(CapAiSystemEnums.SET_ADDRESS.toString(), recorder_.messages().get(0));
    }

    @Test
    @DisplayName("the client which reaches no Link Box refuses to start and reports it")
    public void testStartWithoutLinkBox() throws Exception {
        try (ServerSocket busy = new ServerSocket(WORK_ORDER_PORT)) {
            assumeTrue(busy.isBound(), "the port " + WORK_ORDER_PORT + " is used by an other process");
        }
        client_.setServerAddress("127.0.0.1");
        client_.setConnectionPort(0);
        client_.setTimeout(1000);
        assertFalse(client_.start());
        assertFalse(client_.isRunning());
        assertEquals(0, recorder_.starts());
        assertTrue(recorder_.errors().contains(LinkBoxEnums.ERROR_WORK_ORDER_PORT_ACQUISITION.getNumber()));
        assertTrue(recorder_.messages().contains(CapAiSystemEnums.FAILED_WORK_ORDER_PORT_ACQUISITION.toString()));
    }

    @Test
    @DisplayName("a client which never started is freed by the close and reports it")
    public void testStopAFreedClient() {
        client_.stop();
        assertFalse(client_.isRunning());
        assertEquals(1, recorder_.stops());
    }

    @Test
    @DisplayName("commands that require a server address refuse null address")
    public void testCommandsWithoutAddressReportSetAddress() {
        assertFalse(client_.cmdPortClose());
        assertFalse(client_.cmdGetPortInfo(50011));
        assertFalse(client_.cmdConnect());
        assertEquals(3, recorder_.errors().size());
        assertTrue(recorder_.errors().stream().allMatch(c -> c == LinkBoxEnums.ERROR_SET_ADDRESS.getNumber()));
    }

    @Test
    @DisplayName("invalid SetL1, ClearAK, SetIPAddr, and SetHostAddr arguments are refused")
    public void testArgumentValidation() {
        assertFalse(client_.cmdSetL1(1, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, null, List.of("1")));
        assertFalse(client_.cmdSetL1(1, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, List.of(1, 2), List.of("1")));
        assertFalse(client_.cmdClearAK((List<Integer>) null));
        assertFalse(client_.cmdClearAK(Collections.singletonList((Integer) null)));
        assertFalse(client_.cmdStartDev(Collections.singletonList((Integer) null)));
        assertFalse(client_.cmdDemoAK(1, null));
        assertFalse(client_.cmdDemoAK(1, "123456"));
        assertFalse(client_.cmdDemoAK(1, "A\r\nB"));
        assertFalse(client_.cmdSetL1(1, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF,
                LinkBoxEnums.BUZ_OFF, 1, "12\n3"));
        assertFalse(client_.cmdSetIPAddr(null, "255.255.255.0", "192.168.10.1"));
        assertFalse(client_.cmdSetIPAddr("::1", "255.255.255.0", "192.168.10.1"));
        assertFalse(client_.cmdSetHostAddr(null));
        assertFalse(client_.cmdSetHostAddr(List.of("::1")));
        assertFalse(client_.cmdSetDate(2000, 1, 1));
        assertFalse(client_.cmdSetDate(2026, 2, 30));
        assertFalse(client_.cmdSetTime(24, 0, 0));
        assertFalse(client_.cmdWatchIF("9101", 0));
        assertFalse(client_.cmdWatchIF("9101", 100));
        assertFalse(client_.cmdInitIF("9101", new byte[31]));
        assertFalse(client_.cmdInitIF("9101", new byte[] { 0x0D }));
        assertFalse(client_.cmdBDRaw("8101", new byte[11]));
        assertFalse(client_.cmdStartDev(List.of(1, 1))); // duplicate rejected
        assertFalse(client_.cmdBayLamp("7999", true));
        assertFalse(client_.cmdOpenIF("9000"));
        assertFalse(recorder_.errors().isEmpty());
    }

    @Test
    @DisplayName("end-to-end loopback exercises all Link Box III commands including binary & MS932")
    public void testAllCommandsLoopback() throws Exception {
        Function<byte[], byte[]> responder = frame -> {
            String s = new String(frame, StandardCharsets.ISO_8859_1);
            String reply;
            if (s.startsWith("@")) {
                reply = "@0012";
            } else if (s.startsWith("#InitAK")) {
                reply = "#InitAK00";
            } else if (s.startsWith("InitAK")) {
                reply = "InitAK00";
            } else if (s.startsWith("Disconnect")) {
                reply = "Disconnect00";
            } else if (s.startsWith("Mnt")) {
                reply = "Mnt00";
            } else if (s.startsWith("#ChkAK")) {
                reply = "#ChkAK0010011";
            } else if (s.startsWith("ChkAK")) {
                reply = "ChkAK0010012";
            } else if (s.startsWith("AddrAK")) {
                reply = "AddrAK00";
            } else if (s.startsWith("SetAutoATT")) {
                reply = "SetAutoATT00";
            } else if (s.startsWith("ClearAutoATT")) {
                reply = "ClearAutoATT00";
            } else if (s.startsWith("Set1AK")) {
                reply = "Set1AK00";
            } else if (s.startsWith("Set2AK1")) {
                reply = "Set2AK100";
            } else if (s.startsWith("Set2AK2")) {
                reply = "Set2AK200";
            } else if (s.startsWith("Set2AK3")) {
                reply = "Set2AK300";
            } else if (s.startsWith("Set2AK4")) {
                reply = "Set2AK400";
            } else if (s.startsWith("Set2AK7")) {
                reply = "Set2AK700";
            } else if (s.startsWith("Set2AK9")) {
                reply = "Set2AK900";
            } else if (s.startsWith("SetM")) {
                reply = "SetM00";
            } else if (s.startsWith("SetAm1")) {
                reply = "SetAm100";
            } else if (s.startsWith("SetAm2")) {
                reply = "SetAm200";
            } else if (s.startsWith("SetAm3")) {
                reply = "SetAm300";
            } else if (s.startsWith("SetAm4")) {
                reply = "SetAm400";
            } else if (s.startsWith("SetAm7")) {
                reply = "SetAm700";
            } else if (s.startsWith("SetAm9")) {
                reply = "SetAm900";
            } else if (s.startsWith("#LightAK")) {
                reply = "#LightAK00";
            } else if (s.startsWith("LightAK")) {
                reply = "LightAK00";
            } else if (s.startsWith("SetLightAK1")) {
                reply = "SetLightAK100";
            } else if (s.startsWith("SetL1")) {
                reply = "SetL100";
            } else if (s.startsWith("DemoAK")) {
                reply = "DemoAK00";
            } else if (s.startsWith("ClearAK")) {
                reply = "ClearAK00";
            } else if (s.startsWith("BD")) {
                reply = "BD00";
            } else if (s.startsWith("LightAN")) {
                reply = "LightAN00";
            } else if (s.startsWith("BayLamp")) {
                reply = "BayLamp100";
            } else if (s.startsWith("DT")) {
                reply = "DT00";
            } else if (s.startsWith("OpenIF")) {
                reply = "OpenIF00";
            } else if (s.startsWith("CloseIF")) {
                reply = "CloseIF00";
            } else if (s.startsWith("WatchIF")) {
                reply = "WatchIF00";
            } else if (s.startsWith("InitIF")) {
                reply = "InitIF00";
            } else if (s.startsWith("GetAK")) {
                reply = s.equals("GetAK") ? "GetAK80n" : "GetAK00100100";
            } else if (s.startsWith("StartDev")) {
                reply = "StartDev00";
            } else if (s.startsWith("GetDev2")) {
                reply = "GetDev200C0A80A65,FFFFFFFF,FFFFFFFF,FFFFFFFF8001"
                        + "10011F0FFFFFFFF1FFFFFFFF1FFFFFFFF";
            } else if (s.startsWith("GetDev")) {
                reply = "GetDev00C0A80A65,FFFFFFFF,FFFFFFFF,FFFFFFFF8000"
                        + "10011F0FFFFFFFF1FFFFFFFF1FFFFFFFF";
            } else if (s.startsWith("GetNum")) {
                reply = s.equals("GetNum") ? "GetDev001<2>7<1>F<1>" : "GetNum001<2>";
            } else if (s.startsWith("Lock")) {
                reply = "Lock00";
            } else if (s.startsWith("UnLock")) {
                reply = "UnLock00";
            } else if (s.startsWith("GetLock")) {
                reply = "GetLock001001C0A80164C35B1002C0A80165C35C";
            } else if (s.startsWith("ClearLock")) {
                reply = "ClearLock00";
            } else if (s.startsWith("GetErrCode")) {
                reply = "GetErrCode100";
            } else if (s.startsWith("ClearErrCode")) {
                reply = "ClearErrCode00";
            } else if (s.startsWith("LogControl")) {
                reply = "LogControl00";
            } else if (s.startsWith("GetDate")) {
                reply = "GetDate0020261220";
            } else if (s.startsWith("SetDate")) {
                reply = "SetDate00";
            } else if (s.startsWith("GetTime")) {
                reply = "GetTime00123456";
            } else if (s.startsWith("SetTime")) {
                // SetTime responds with "GetTime<ERR:2>"
                reply = "GetTime00";
            } else if (s.startsWith("SetIPAddr")) {
                reply = "SetIPAddr00";
            } else if (s.startsWith("SetHostAddr")) {
                reply = "SetHostAddr00";
            } else if (s.equals("Reboot")) {
                reply = "Reboot00<READY>";
            } else if (s.equals("Reboot" + LinkBoxProtocol.REBOOT_PASSWORD)) {
                reply = "Reboot00";
            } else if (s.startsWith("Custom")) {
                reply = "Custom00";
            } else {
                reply = "ERR62";
            }
            return reply.getBytes(StandardCharsets.ISO_8859_1);
        };

        try (MockLinkBox mock = new MockLinkBox(responder)) {
            client_.setServerAddress("127.0.0.1");
            client_.setConnectPort(mock.connectSocket_.getLocalPort());
            client_.setAdminPort(mock.adminSocket_.getLocalPort());
            client_.setConnectCloseDelayMs(0);
            client_.setEcoModeWaitMs(0);
            client_.setInitWaitMs(0);
            client_.setRebootWaitMs(0);
            client_.setGetNumTimeoutMs(1000);
            client_.setTimeout(2000);

            assertTrue(client_.cmdPortClose());
            assertTrue(client_.cmdPortClose(50011));
            assertTrue(client_.cmdGetPortInfo(50011));
            assertEquals("192.168.1.100", client_.getLastResponse().getIpAddressFormatted());

            assertTrue(client_.start());
            assertTrue(client_.isRunning());
            assertEquals(mock.workSocket_.getLocalPort(), client_.getConnectionPort());

            assertTrue(client_.cmdInitialConfig(false, true));
            assertEquals("12", client_.getLastResponse().getVersion());
            assertTrue(client_.cmdInitAK());
            assertTrue(client_.cmdForceInitAK());
            assertTrue(client_.cmdMnt());
            assertTrue(client_.cmdMnt(1));
            assertTrue(client_.cmdMnt("F", false));
            assertTrue(client_.cmdChkAK(1001));
            assertEquals("PICKING", client_.getLastResponse().getUnitStateName());
            assertTrue(client_.cmdForceChkAK(1001));
            assertEquals("IDLE", client_.getLastResponse().getUnitStateName());
            assertTrue(client_.cmdAddrAK(1002));
            assertTrue(client_.cmdSetAutoATT());
            assertTrue(client_.cmdClearAutoATT());

            // Binary Set1AK / Set2AK*
            assertTrue(client_.cmdSet1AK("10??", 0x09, 0x01, 0x40, 0x40, 0x06));
            assertTrue(client_.cmdSet2AK1("1001", LinkBoxEnums.DIRECTION_UP, LinkBoxEnums.LED_GREEN,
                    LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSet2AK2("1001", LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF,
                    LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSet2AK3("1001", LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_RED,
                    LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSet2AK4("1001", 0, 0, 0));
            assertTrue(client_.cmdSet2AK7("1001", "END"));
            assertTrue(client_.cmdSet2AK9("1001", "222000111"));

            // ASCII SetM / SetAm*
            assertTrue(client_.cmdSetM("10??",
                    LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_GREEN, LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_BLINK,
                    LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF,
                    LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_RED, LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF,
                    0, 0, 0));
            assertTrue(client_.cmdSetAm1("1001", LinkBoxEnums.DIRECTION_DOWN, LinkBoxEnums.LED_BLUE,
                    LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSetAm2("1001", LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF,
                    LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSetAm3("1001", LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_YELLOW,
                    LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF));
            assertTrue(client_.cmdSetAm4("1001", 1, 0, 0));
            assertTrue(client_.cmdSetAm7("1001", "----"));
            assertTrue(client_.cmdSetAm9("1001", "111000222"));

            // Work orders & ClearAK
            assertTrue(client_.cmdLightAK(1, 1001, "123"));
            assertTrue(client_.cmdForceLightAK(1, List.of(1001, 1002), List.of("1", "2")));
            assertTrue(client_.cmdSetLightAK1(1,
                    LinkBoxEnums.DIRECTION_DOWN, LinkBoxEnums.LED_GREEN, LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF,
                    LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF,
                    1001, "45"));
            assertTrue(client_.cmdSetL1(1,
                    LinkBoxEnums.DIRECTION_DOWN, LinkBoxEnums.LED_GREEN, LinkBoxEnums.SEG_LIGHT, LinkBoxEnums.BUZ_OFF,
                    LinkBoxEnums.DIRECTION_NONE, LinkBoxEnums.LED_OFF, LinkBoxEnums.SEG_OFF, LinkBoxEnums.BUZ_OFF,
                    1001, "99"));
            assertTrue(client_.cmdDemoAK(1001, "88888"));
            assertTrue(client_.cmdDemoAK("10??", "OK"));
            assertTrue(client_.cmdClearAK(1001));
            assertTrue(client_.cmdClearAK(List.of(1001, 1002)));
            assertTrue(client_.cmdClearAK("10??"));
            assertTrue(client_.cmdClearAKAddresses(List.of("1001", "2???")));
            assertTrue(client_.cmdClearAKByAcc(1));

            // BD (MS932 katakana + raw 0xFF x 12)
            assertTrue(client_.cmdBD("8101", "ﾋﾟｯｸ12"));
            byte[] fullDots = new byte[12];
            Arrays.fill(fullDots, (byte) 0xFF);
            assertTrue(client_.cmdBDRaw("8101", fullDots));
            byte[] sentFullDots = mock.receivedWorkFrames_.get(mock.receivedWorkFrames_.size() - 1);
            assertEquals(18, sentFullDots.length);
            for (int i = 6; i < 18; i++) {
                assertEquals((byte) 0xFF, sentFullDots[i]);
            }

            assertTrue(client_.cmdLightAN(1001, "ABC123"));
            assertTrue(client_.cmdBayLamp("8001", true));
            assertEquals(1, client_.getLastResponse().getSwitchState());
            assertTrue(client_.cmdDT(1001));

            assertTrue(client_.cmdOpenIF("9101"));
            assertTrue(client_.cmdCloseIF("9101"));
            assertTrue(client_.cmdWatchIF("9101", 10));
            assertTrue(client_.cmdInitIF("9101", "1B353702"));
            byte[] initIf4 = mock.receivedWorkFrames_.get(mock.receivedWorkFrames_.size() - 1);
            assertArrayEquals(new byte[] {
                'I', 'n', 'i', 't', 'I', 'F', '9', '1', '0', '1', '0', '4',
                0x1B, 0x35, 0x37, 0x02
            }, initIf4);
            // 13-byte payload must encode length as ASCII "0D", not raw 0x0D (which would prematurely end the CR frame)
            assertTrue(client_.cmdInitIF("9101", "0102030405060708090A0B0C0E"));
            byte[] initIf13 = mock.receivedWorkFrames_.get(mock.receivedWorkFrames_.size() - 1);
            assertEquals(25, initIf13.length);
            assertEquals('0', initIf13[10]);
            assertEquals('D', initIf13[11]);

            assertTrue(client_.cmdGetAK());
            assertEquals(0x80, client_.getLastResponse().getErrorCode());
            assertTrue(client_.cmdGetAK(1001));
            assertEquals(1, client_.getLastResponse().getWorkItems().size());
            assertTrue(client_.cmdGetAKByAcc(1));

            assertTrue(client_.cmdStartDev());
            assertTrue(client_.cmdStartDev(List.of(1001, 1002)));
            assertTrue(client_.cmdGetDev());
            assertTrue(client_.cmdGetDev2());
            assertEquals(1, client_.getLastResponse().getDevices().size());
            assertTrue(client_.cmdGetNum());
            assertEquals(2, client_.getLastResponse().getChannelCounts().get("1"));
            assertTrue(client_.cmdGetNum("1"));

            assertTrue(client_.cmdLock(1001));
            assertTrue(client_.cmdLock("10??"));
            assertTrue(client_.cmdLock(List.of("1001", "1002")));
            assertTrue(client_.cmdUnLock(1001));
            assertTrue(client_.cmdGetLock(1001));
            assertEquals(2, client_.getLastResponse().getLocks().size());
            assertTrue(client_.cmdClearLock(1001));

            assertTrue(client_.cmdGetErrCode());
            assertTrue(client_.cmdClearErrCode());
            assertTrue(client_.cmdLogControl(true));
            assertTrue(client_.cmdGetDate());
            assertEquals("20261220", client_.getLastResponse().getDate());
            assertTrue(client_.cmdSetDate(2026, 12, 20));
            assertTrue(client_.cmdGetTime());
            assertEquals("123456", client_.getLastResponse().getTime());
            assertTrue(client_.cmdSetTime(12, 34, 56));
            assertTrue(client_.cmdSyncDateTime());

            assertTrue(client_.cmdSetIPAddr("192.168.10.51", "255.255.255.0", "192.168.10.1"));
            assertTrue(client_.cmdResetIPAddr());
            assertTrue(client_.cmdSetHostAddr(List.of("192.168.10.101")));
            assertTrue(client_.cmdResetHostAddr());
            assertTrue(client_.cmdRaw("Custom", "Custom123"));
            assertTrue(client_.cmdReboot());
            assertFalse(client_.isRunning());
            assertEquals(0, client_.getConnectionPort());
            assertEquals(1, recorder_.stops());

            assertTrue(recorder_.errors().isEmpty(), "unexpected errors: " + recorder_.errors());
        }
    }

    @Test
    @DisplayName("remote EOF disconnects cleanly, reports once, and recovers on start()")
    public void testUnexpectedEofDisconnectsAndRecovers() throws Exception {
        java.util.concurrent.atomic.AtomicInteger workConns = new java.util.concurrent.atomic.AtomicInteger();
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket connect = new ServerSocket(0, 5, loopback);
                ServerSocket work = new ServerSocket(0, 5, loopback)) {
            ExecutorService pool = Executors.newCachedThreadPool();
            try {
                pool.execute(() -> {
                    while (!connect.isClosed()) {
                        try (Socket s = connect.accept()) {
                            String resp = String.format("Connect00%04X\r", work.getLocalPort());
                            s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                            s.getOutputStream().flush();
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });
                pool.execute(() -> {
                    while (!work.isClosed()) {
                        try (Socket s = work.accept()) {
                            int connIdx = workConns.incrementAndGet();
                            InputStream in = new BufferedInputStream(s.getInputStream());
                            OutputStream out = s.getOutputStream();
                            while (true) {
                                byte[] frame = MockLinkBox.readCrFrame(in);
                                if (frame == null) {
                                    break;
                                }
                                String cmd = new String(frame, StandardCharsets.ISO_8859_1);
                                if (cmd.equals("InitAK") && (connIdx == 1)) {
                                    // Simulate clean TCP EOF (FIN) mid-session after first command succeeds
                                    out.write("InitAK00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                    s.shutdownOutput();
                                    // Keep socket open briefly so the client's 2nd write succeeds and in.read() sees FIN (-1)
                                    try {
                                        Thread.sleep(150);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                    break;
                                }
                                if (cmd.equals("InitAK")) {
                                    out.write("InitAK00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                } else if (cmd.equals("Disconnect")) {
                                    out.write("Disconnect00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                    break;
                                }
                            }
                        } catch (IOException ex) {
                            // expected on close
                        }
                    }
                });

                client_.setServerAddress("127.0.0.1");
                client_.setConnectPort(connect.getLocalPort());
                client_.setConnectCloseDelayMs(0);
                client_.setEcoModeWaitMs(0);
                client_.setInitWaitMs(0);
                client_.setTimeout(1000);

                assertTrue(client_.start());
                assertTrue(client_.cmdInitAK());
                assertFalse(client_.cmdInitAK());
                assertFalse(client_.isRunning());
                assertEquals(0, client_.getConnectionPort());
                assertEquals(1, recorder_.stops());
                assertEquals(List.of(LinkBoxEnums.ERROR_HOST_DISCONNECTION.getNumber()), recorder_.errors());

                assertTrue(client_.start());
                assertTrue(client_.isRunning());
                assertTrue(client_.cmdInitAK());
                client_.stop();
                assertEquals(2, recorder_.stops());
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("abrupt socket reset reports a single real IOException error and reconnects cleanly")
    public void testSocketIoExceptionSingleErrorAndReconnect() throws Exception {
        java.util.concurrent.atomic.AtomicInteger workConns = new java.util.concurrent.atomic.AtomicInteger();
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket connect = new ServerSocket(0, 5, loopback);
                ServerSocket work = new ServerSocket(0, 5, loopback)) {
            ExecutorService pool = Executors.newCachedThreadPool();
            try {
                pool.execute(() -> {
                    while (!connect.isClosed()) {
                        try (Socket s = connect.accept()) {
                            String resp = String.format("Connect00%04X\r", work.getLocalPort());
                            s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                            s.getOutputStream().flush();
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });
                pool.execute(() -> {
                    while (!work.isClosed()) {
                        try (Socket s = work.accept()) {
                            int connIdx = workConns.incrementAndGet();
                            InputStream in = new BufferedInputStream(s.getInputStream());
                            OutputStream out = s.getOutputStream();
                            while (true) {
                                byte[] frame = MockLinkBox.readCrFrame(in);
                                if (frame == null) {
                                    break;
                                }
                                String cmd = new String(frame, StandardCharsets.ISO_8859_1);
                                if (connIdx == 1 && cmd.equals("InitAK")) {
                                    s.setSoLinger(true, 0);
                                    break;
                                }
                                if (cmd.equals("InitAK")) {
                                    out.write("InitAK00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                } else if (cmd.equals("Disconnect")) {
                                    out.write("Disconnect00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                    break;
                                }
                            }
                        } catch (IOException ex) {
                            // expected on reset
                        }
                    }
                });

                client_.setServerAddress("127.0.0.1");
                client_.setConnectPort(connect.getLocalPort());
                client_.setConnectCloseDelayMs(0);
                client_.setEcoModeWaitMs(0);
                client_.setInitWaitMs(0);
                client_.setTimeout(1000);

                assertTrue(client_.start());
                assertFalse(client_.cmdInitAK());
                assertFalse(client_.isRunning());
                assertEquals(0, client_.getConnectionPort());
                assertEquals(1, recorder_.stops());
                assertEquals(1, recorder_.errors().size());
                int code = recorder_.errors().get(0);
                assertTrue(code == LinkBoxEnums.ERROR_EXCEPTION.getNumber()
                        || code == LinkBoxEnums.ERROR_HOST_DISCONNECTION.getNumber(),
                        "expected single disconnect/exception error, got " + code);

                assertTrue(client_.reconnect(false));
                assertTrue(client_.isRunning());
                assertTrue(client_.cmdInitAK());
                client_.stop();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("Connect 64 resets stale port and reconnect(true) recovers via PortClose")
    public void testConnectPortExhaustedAndReconnectWithPortClose() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean portReset = new java.util.concurrent.atomic.AtomicBoolean(false);
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket connect = new ServerSocket(0, 5, loopback);
                ServerSocket admin = new ServerSocket(0, 5, loopback);
                ServerSocket work = new ServerSocket(0, 5, loopback)) {
            ExecutorService pool = Executors.newCachedThreadPool();
            try {
                pool.execute(() -> {
                    while (!connect.isClosed()) {
                        try (Socket s = connect.accept()) {
                            String resp = portReset.get()
                                    ? String.format("Connect00%04X\r", work.getLocalPort())
                                    : "Connect64\r";
                            s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                            s.getOutputStream().flush();
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });
                pool.execute(() -> {
                    while (!admin.isClosed()) {
                        try (Socket s = admin.accept()) {
                            byte[] frame = MockLinkBox.readCrFrame(new BufferedInputStream(s.getInputStream()));
                            if (frame != null) {
                                String text = new String(frame, StandardCharsets.ISO_8859_1);
                                if (text.equals("PortClose")) {
                                    portReset.set(true);
                                    s.getOutputStream().write("PortClose00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    s.getOutputStream().flush();
                                }
                            }
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });
                pool.execute(() -> {
                    while (!work.isClosed()) {
                        try (Socket s = work.accept()) {
                            InputStream in = new BufferedInputStream(s.getInputStream());
                            OutputStream out = s.getOutputStream();
                            while (true) {
                                byte[] frame = MockLinkBox.readCrFrame(in);
                                if (frame == null) {
                                    break;
                                }
                                if (new String(frame, StandardCharsets.ISO_8859_1).equals("Disconnect")) {
                                    out.write("Disconnect00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                    break;
                                }
                            }
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });

                client_.setServerAddress("127.0.0.1");
                client_.setConnectPort(connect.getLocalPort());
                client_.setAdminPort(admin.getLocalPort());
                client_.setConnectionPort(50011);
                client_.setConnectCloseDelayMs(0);
                client_.setEcoModeWaitMs(0);
                client_.setTimeout(1000);

                assertFalse(client_.start());
                assertEquals(0, client_.getConnectionPort());
                assertTrue(recorder_.errors().contains(0x64));

                assertTrue(client_.reconnect(true));
                assertTrue(client_.isRunning());
                assertEquals(work.getLocalPort(), client_.getConnectionPort());
                client_.stop();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("PortClose targeting another port keeps session alive; targeting active or all ports tears it down")
    public void testSelfPortCloseTearsDownLocalSession() throws Exception {
        Function<byte[], byte[]> responder = req -> {
            String s = new String(req, StandardCharsets.ISO_8859_1);
            if (s.equals("Disconnect")) {
                return "Disconnect00".getBytes(StandardCharsets.ISO_8859_1);
            }
            return "InitAK00".getBytes(StandardCharsets.ISO_8859_1);
        };
        try (MockLinkBox mock = new MockLinkBox(responder)) {
            client_.setServerAddress("127.0.0.1");
            client_.setConnectPort(mock.connectSocket_.getLocalPort());
            client_.setAdminPort(mock.adminSocket_.getLocalPort());
            client_.setConnectCloseDelayMs(0);
            client_.setEcoModeWaitMs(0);
            client_.setTimeout(1000);

            assertTrue(client_.start());
            assertTrue(client_.cmdPortClose(59999));
            assertTrue(client_.isRunning());
            assertEquals(0, recorder_.stops());

            assertTrue(client_.cmdPortClose(mock.workSocket_.getLocalPort()));
            assertFalse(client_.isRunning());
            assertEquals(0, client_.getConnectionPort());
            assertEquals(1, recorder_.stops());

            assertTrue(client_.start());
            assertTrue(client_.cmdPortClose());
            assertFalse(client_.isRunning());
            assertEquals(2, recorder_.stops());
        }
    }

    @Test
    @DisplayName("timeout drains stale late response before reading the next command reply")
    public void testTimeoutDrainsStaleLateResponse() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket connect = new ServerSocket(0, 5, loopback);
                ServerSocket work = new ServerSocket(0, 5, loopback)) {
            ExecutorService pool = Executors.newCachedThreadPool();
            try {
                pool.execute(() -> {
                    while (!connect.isClosed()) {
                        try (Socket s = connect.accept()) {
                            String resp = String.format("Connect00%04X\r", work.getLocalPort());
                            s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                            s.getOutputStream().flush();
                        } catch (IOException ex) {
                            break;
                        }
                    }
                });
                pool.execute(() -> {
                    while (!work.isClosed()) {
                        try (Socket s = work.accept()) {
                            InputStream in = new BufferedInputStream(s.getInputStream());
                            OutputStream out = s.getOutputStream();
                            while (true) {
                                byte[] frame = MockLinkBox.readCrFrame(in);
                                if (frame == null) {
                                    break;
                                }
                                String cmd = new String(frame, StandardCharsets.ISO_8859_1);
                                if (cmd.equals("InitAK")) {
                                    // Delay past client timeout so stale response arrives while client is idle
                                    Thread.sleep(300);
                                    out.write("InitAK99\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                } else if (cmd.equals("Mnt")) {
                                    out.write("Mnt00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                } else if (cmd.equals("Disconnect")) {
                                    out.write("Disconnect00\r".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                    break;
                                }
                            }
                        } catch (IOException | InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                });

                client_.setServerAddress("127.0.0.1");
                client_.setConnectPort(connect.getLocalPort());
                client_.setConnectCloseDelayMs(0);
                client_.setEcoModeWaitMs(0);
                client_.setInitWaitMs(0);
                client_.setTimeout(100);

                assertTrue(client_.start());
                assertFalse(client_.cmdInitAK());
                assertTrue(recorder_.errors().contains(LinkBoxEnums.ERROR_NO_RESPONSE.getNumber()));

                // Wait until the delayed stale InitAK99\r has arrived in the OS socket buffer
                Thread.sleep(350);
                assertTrue(client_.cmdMnt());
                assertEquals("Mnt", client_.getLastResponse().getCommand());
                assertEquals(0, client_.getLastResponse().getErrorCode());
                client_.stop();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("commands sent while disconnected report ERROR_NOT_CONNECTED without throwing NullPointerException")
    public void testCommandWhileDisconnectedReportsNotConnectedWithoutNpe() {
        assertFalse(client_.cmdInitAK());
        assertEquals(List.of(LinkBoxEnums.ERROR_NOT_CONNECTED.getNumber()), recorder_.errors());
        assertFalse(recorder_.messages().get(0).contains("NullPointerException"));
    }
}
