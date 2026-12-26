package ken.mizoguch.webviewer.capai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javafx.application.Platform;
import ken.mizoguch.webviewer.capai.common.LinkBoxProtocol;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class CapAiServerTest {

    private static final String FUNCTION_NAME = "capaiserver";

    private static final Set<String> EXPECTED_SERVER_METHODS = Set.of(
            "licenses", "lastError", "lastRequest", "status",
            "getConnectedPeers", "getStats", "resetStats", "clearPendingScans",
            "setNotifyServerStart", "setNotifyServerStop", "setNotifyServerRequest",
            "setNotifyServerResponse", "setNotifyServerError",
            "setNotifyBarcode", "setNotifyAkatt", "setNotifyClientConnect", "setNotifyClientDisconnect",
            "isLinkBoxServerRunning", "getListenPort", "setListenPort",
            "getBindAddress", "setBindAddress", "getMaxNakRetries", "setMaxNakRetries",
            "openLinkBoxServer", "closeLinkBoxServer", "getLocalAddress", "close");

    public CapAiServerTest() {
    }

    @BeforeAll
    static void startToolkit() {
        try {
            Platform.startup(() -> {
            });
        } catch (IllegalStateException ex) {
            // already running
        }
    }

    private static void assertCallable(String name, Class<?>... arguments) {
        try {
            assertNotNull(CapAiServer.class.getMethod(name, arguments));
        } catch (NoSuchMethodException ex) {
            fail("the page calls [" + name + "] of the plug-in", ex);
        }
    }

    @Test
    public void theNameOfTheObjectOfThePageIsKept() throws Exception {
        Field field = CapAiServer.class.getDeclaredField("FUNCTION_NAME");
        field.setAccessible(true);
        assertEquals(FUNCTION_NAME, field.get(null));
    }

    @Test
    public void theFunctionsOfThePageAreCallable() {
        assertCallable("licenses");
        assertCallable("functionName");
        assertCallable("setNotifyServerStart", String.class);
        assertCallable("setNotifyServerStop", String.class);
        assertCallable("setNotifyServerRequest", String.class);
        assertCallable("setNotifyServerResponse", String.class);
        assertCallable("setNotifyServerError", String.class);
        assertCallable("setNotifyBarcode", String.class);
        assertCallable("setNotifyAkatt", String.class);
        assertCallable("setNotifyClientConnect", String.class);
        assertCallable("setNotifyClientDisconnect", String.class);
    }

    @Test
    public void theServerOfTheLinkBoxIsUsedFromThePage() {
        assertCallable("isLinkBoxServerRunning");
        assertCallable("getListenPort");
        assertCallable("setListenPort", int.class);
        assertCallable("getBindAddress");
        assertCallable("setBindAddress", String.class);
        assertCallable("getMaxNakRetries");
        assertCallable("setMaxNakRetries", int.class);
        assertCallable("openLinkBoxServer");
        assertCallable("closeLinkBoxServer");
        assertCallable("getLocalAddress");
        assertCallable("initialize", ken.mizoguch.webviewer.plugin.WebViewerPlugin.class);
        assertCallable("close");

        CapAiServer server = new CapAiServer();
        assertEquals(50021, server.getListenPort());
        assertFalse(server.setListenPort(50000));
        assertFalse(server.setListenPort(65536));
        assertEquals(50021, server.getListenPort());
        assertTrue(server.setListenPort(50022));
        assertEquals(50022, server.getListenPort());
        assertTrue(server.setBindAddress("127.0.0.1"));
        assertEquals("127.0.0.1", server.getBindAddress());
        assertTrue(server.setBindAddress(null));
        assertNull(server.getBindAddress());
        assertFalse(server.setMaxNakRetries(-1));
        assertTrue(server.setMaxNakRetries(3));
        assertEquals(3, server.getMaxNakRetries());
    }

    @Test
    public void thePageIsNotifiedByTheServer() {
        assertCallable("startLinkBoxServer");
        assertCallable("stopLinkBoxServer");
        assertCallable("requestLinkBoxServer", String.class, String.class, Integer.class, Integer.class,
                Integer.class, String.class);
        assertCallable("responseLinkBoxServer", String.class, String.class);
        assertCallable("errorLinkBoxServer", int.class, String.class);
    }

    @Test
    public void theTextOfTheLicensesIsInTheJarOfThePlugIn() {
        Licenses licenses = new Licenses();
        assertTrue(licenses.text().startsWith("*** Third Party Licenses ***"));
        assertTrue(licenses.text().contains("Netty"));
    }

    @Test
    public void fragmentedFramesAreReassembledAcrossTcpChunksAndReplyWithCR() {
        LinkBoxServer server = new LinkBoxServer();
        List<String> requests = new ArrayList<>();
        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
            }

            @Override
            public void stopLinkBoxServer() {
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
                requests.add(command + ":" + request + ":" + errorCode + ":" + unitNumber + ":" + status);
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
            }
        });

        EmbeddedChannel channel = new EmbeddedChannel(new LinkBoxServerHandler(server));
        try {
            channel.writeInbound(Unpooled.copiedBuffer("AKATT00", StandardCharsets.US_ASCII));
            assertNull(channel.readOutbound());
            channel.writeInbound(Unpooled.copiedBuffer("000101\r\n", StandardCharsets.US_ASCII));

            ByteBuf out = channel.readOutbound();
            assertNotNull(out);
            try {
                assertEquals("O\r", out.toString(StandardCharsets.US_ASCII));
            } finally {
                out.release();
            }
            assertEquals(List.of("AKATT:AKATT00000101:0:1:1"), requests);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    @DisplayName("parses AKATT 13-char, 20-char <view>, abnormal, and malformed frames")
    public void testAkattVariants() {
        LinkBoxServer server = new LinkBoxServer();
        assertEquals("O\r", server.createResponse("AKATT00100100"));
        LinkBoxServerMessage normal = server.getLastMessage();
        assertEquals("NORMAL", normal.getStatusName());
        assertEquals(Boolean.FALSE, normal.getAbnormal());
        assertNull(normal.getView());

        assertEquals("O\r", server.createResponse("AKATT00100210"));
        assertEquals("CAN", server.getLastMessage().getStatusName());
        assertEquals(Boolean.FALSE, server.getLastMessage().getAbnormal());

        assertEquals("O\r", server.createResponse("AKATT0010035F"));
        assertEquals("ERROR", server.getLastMessage().getStatusName());
        assertEquals(Boolean.TRUE, server.getLastMessage().getAbnormal());

        assertEquals("O\r", server.createResponse("AKATT00100400<  012>"));
        assertEquals("  012", server.getLastMessage().getView());
        assertEquals(1004, server.getLastMessage().getUnitNumber());

        // Missing angle brackets or bad length -> N\r
        assertEquals("N\r", server.createResponse("AKATT00100400[  012]"));
        assertFalse(server.getLastMessage().isValid());
        assertEquals("N\r", server.createResponse("AKATT00100"));
        assertEquals("N\r", server.createResponse("AKATTZZ100100"));

        // Unrecognized frame ignored
        assertNull(server.createResponse("UNKNOWN123"));
    }

    @Test
    @DisplayName("parses single barcode (t) ASCII, MS932 katakana, embedded LF, error, and malformed frames")
    public void testSingleBarcodeFrames() {
        LinkBoxServer server = new LinkBoxServer();
        List<String> barcodes = new ArrayList<>();
        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
            }

            @Override
            public void stopLinkBoxServer() {
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
            }

            @Override
            public boolean prefersRichMessage() {
                return true;
            }

            @Override
            public void barcodeLinkBoxServer(LinkBoxServerMessage message) {
                barcodes.add(message.getUnitNumber() + ":" + message.getBarcode());
            }
        });

        // ASCII barcode
        String asciiReply = server.handleFrame("192.168.10.51",
                "t009101134913000000009".getBytes(StandardCharsets.US_ASCII));
        assertEquals("O\r", asciiReply);
        assertEquals("192.168.10.51", server.getLastMessage().getRemoteAddress());

        // MS932 half-width katakana (*4Kﾀ)
        byte[] kanaFrame = new byte[] {
            't', '0', '0', '9', '1', '0', '1', '0', '4',
            0x2A, 0x34, 0x4B, (byte) 0xC0
        };
        assertEquals("O\r", server.handleFrame("192.168.10.51", kanaFrame));
        assertEquals(List.of("9101:4913000000009", "9101:*4Kﾀ"), barcodes);

        // Embedded LF (0x0A) preserved inside barcode payload via LinkBoxServerHandler
        EmbeddedChannel ch = new EmbeddedChannel(new LinkBoxServerHandler(server));
        try {
            byte[] lfPayload = "t00910104A\nBC\r".getBytes(StandardCharsets.US_ASCII);
            ch.writeInbound(Unpooled.copiedBuffer(lfPayload));
            ByteBuf out = ch.readOutbound();
            assertNotNull(out);
            try {
                assertEquals("O\r", out.toString(StandardCharsets.US_ASCII));
            } finally {
                out.release();
            }
            assertEquals("A\nBC", server.getLastMessage().getBarcode());
        } finally {
            ch.finishAndReleaseAll();
        }

        // Error frame (7 bytes, ERR != 00) -> O\r, abnormal=true, no barcode callback
        assertEquals("O\r", server.handleFrame("192.168.10.51",
                "t369101".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.TRUE, server.getLastMessage().getAbnormal());
        assertEquals(3, barcodes.size());

        // Malformed length mismatch -> N\r
        assertEquals("N\r", server.handleFrame("192.168.10.51",
                "t00910110ABC".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    @DisplayName("parses SCANAK single, multi-packet reassembly with retry deduplication, and error frames")
    public void testScanAkSingleAndMultiPacket() {
        LinkBoxServer server = new LinkBoxServer();
        List<String> completed = new ArrayList<>();
        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
            }

            @Override
            public void stopLinkBoxServer() {
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
            }

            @Override
            public boolean prefersRichMessage() {
                return true;
            }

            @Override
            public void barcodeLinkBoxServer(LinkBoxServerMessage message) {
                completed.add(message.getUnitNumber() + ":" + message.getAssembledBarcode());
            }
        });

        // Single-packet SCANAK (<= 30 bytes)
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK000100107ABCDEFG".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.FALSE, server.getLastMessage().getMultipart());
        assertEquals(Boolean.TRUE, server.getLastMessage().getComplete());

        // Multi-packet: header + chunk 01 + duplicate retry 01 + chunk 02 -> reassembled
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK000100106000236".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.TRUE, server.getLastMessage().getMultipart());
        assertEquals(Boolean.FALSE, server.getLastMessage().getComplete());
        assertEquals(1, server.getStats().get("pendingScans").getAsInt());

        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK0001001250102ABCDEFGHIJKLMNOPQRSTUVWXY".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.FALSE, server.getLastMessage().getComplete());

        // Duplicate retry for sequence 01 should be deduplicated
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK1001001250102ABCDEFGHIJKLMNOPQRSTUVWXY".getBytes(StandardCharsets.US_ASCII)));

        // Final chunk 02 completes assembly
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK0001001110202Z0123456789".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.TRUE, server.getLastMessage().getComplete());
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789", server.getLastMessage().getAssembledBarcode());
        assertEquals(0, server.getStats().get("pendingScans").getAsInt());
        assertEquals(List.of("1001:ABCDEFG", "1001:ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"), completed);

        // Following AKATT clears nothing extra and returns O\r
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "AKATT00100100".getBytes(StandardCharsets.US_ASCII)));

        // Error frame clears any pending session
        server.handleFrame("192.168.10.52", "SCANAK000100206000236".getBytes(StandardCharsets.US_ASCII));
        assertEquals(1, server.getStats().get("pendingScans").getAsInt());
        assertEquals("O\r", server.handleFrame("192.168.10.52",
                "SCANAK0361002".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(0, server.getStats().get("pendingScans").getAsInt());
    }

    @Test
    @DisplayName("maxNakRetries escalates repeated malformed NAKs to O\\r")
    public void testMaxNakRetriesEscalation() {
        LinkBoxServer server = new LinkBoxServer();
        server.setMaxNakRetries(3);
        assertEquals("N\r", server.handleFrame("10.0.0.1", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("N\r", server.handleFrame("10.0.0.1", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("O\r", server.handleFrame("10.0.0.1", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        // Counter resets after escalation
        assertEquals("N\r", server.handleFrame("10.0.0.1", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    @DisplayName("oversized frames close channel and record error")
    public void testOversizedFrameRejected() {
        LinkBoxServer server = new LinkBoxServer();
        List<String> errors = new ArrayList<>();
        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
            }

            @Override
            public void stopLinkBoxServer() {
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
                errors.add(message);
            }
        });
        EmbeddedChannel channel = new EmbeddedChannel(new LinkBoxServerHandler(server));
        byte[] huge = new byte[4100];
        Arrays.fill(huge, (byte) 'A');
        channel.writeInbound(Unpooled.copiedBuffer(huge));
        assertFalse(channel.isActive());
        assertEquals(1, errors.size());
        channel.finishAndReleaseAll();
    }

    @Test
    @DisplayName("live loopback TCP test against Netty LinkBoxServer")
    public void testLiveLoopbackServer() throws Exception {
        LinkBoxServer server = new LinkBoxServer();
        int port = 55021;
        assertTrue(server.setBindAddress("127.0.0.1"));
        assertTrue(server.setListenPort(port));

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);

        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
                started.countDown();
            }

            @Override
            public void stopLinkBoxServer() {
                stopped.countDown();
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
            }

            @Override
            public void clientConnectedLinkBoxServer(String remoteAddress) {
                connected.countDown();
            }
        });

        Platform.runLater(server::start);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS), "server failed to start");
            try (Socket client = new Socket("127.0.0.1", port)) {
                client.setSoTimeout(3000);
                assertTrue(connected.await(3, TimeUnit.SECONDS), "connect callback not fired");
                assertTrue(server.getConnectedPeers().contains("127.0.0.1"));

                OutputStream out = client.getOutputStream();
                InputStream in = client.getInputStream();
                out.write("AKATT00100100\r".getBytes(StandardCharsets.US_ASCII));
                out.flush();

                ByteArrayOutputStream reply = new ByteArrayOutputStream();
                int b;
                while ((b = in.read()) != -1) {
                    reply.write(b);
                    if (b == LinkBoxProtocol.CR) {
                        break;
                    }
                }
                assertEquals("O\r", reply.toString(StandardCharsets.US_ASCII));
                assertEquals(1, server.getStats().get("akattCount").getAsLong());
                assertEquals(1, server.getStats().get("ackCount").getAsLong());
            }
            server.resetStats();
            assertEquals(0, server.getStats().get("akattCount").getAsLong());
        } finally {
            server.stop();
            assertTrue(stopped.await(5, TimeUnit.SECONDS), "server failed to stop");
        }
    }

    @Test
    @DisplayName("tracks lastError, lastRequest, stats, status JSON, i18n parity, and restricts jsApi()")
    public void testStatusLastErrorI18nAndJsApiFacade() {
        CapAiServer server = new CapAiServer();
        try {
            assertNull(server.lastError());
            assertNull(server.lastRequest());
            server.errorLinkBoxServer(12, "server boom");
            assertEquals("server boom", server.lastError());

            JsonObject status = JsonParser.parseString(server.status()).getAsJsonObject();
            assertFalse(status.get("running").getAsBoolean());
            assertTrue(status.has("listenPort"));
            assertTrue(status.has("maxNakRetries"));
            assertTrue(status.has("connectedPeers"));
            assertTrue(status.has("stats"));
            assertTrue(status.has("localAddress"));
            assertEquals("server boom", status.get("lastError").getAsString());

            ken.mizoguch.webviewer.plugin.kit.PluginI18n.Bundle bundle = ken.mizoguch.webviewer.plugin.kit.PluginI18n
                    .bundle(CapAiServer.class);
            assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

            Object facade = server.jsApi();
            assertNotNull(facade);
            assertNotEquals(server, facade);
            assertSame(facade, server.jsApi());

            Set<String> expectedRoot = new java.util.HashSet<>(EXPECTED_SERVER_METHODS);
            expectedRoot.addAll(Set.of("create", "get", "has", "list", "remove", "closeAll"));
            Set<String> exposed = Arrays.stream(facade.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == facade.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(Collectors.toSet());
            assertEquals(expectedRoot, exposed);
            assertEquals("server boom", ((CapAiServer.JsApi) facade).lastError());
        } finally {
            server.close();
        }
        assertNull(server.stage());
    }

    @Test
    @DisplayName("multi-instance create/get/has/list/remove/closeAll manages isolated child servers")
    public void testMultiInstanceServers() {
        CapAiServer root = new CapAiServer();
        CapAiServer.JsApi api = (CapAiServer.JsApi) root.jsApi();

        try {
            CapAiServer.InstanceJsApi s1 = api.create("srv1");
            CapAiServer.InstanceJsApi s2 = api.create("srv2");
            CapAiServer.InstanceJsApi auto = api.create();
            assertNotNull(s1);
            assertNotNull(s2);
            assertNotNull(auto);
            assertEquals("srv1", s1.id());
            assertEquals("srv2", s2.id());
            assertEquals("server-1", auto.id());
            assertSame(s1, api.create("  srv1 "));
            assertSame(s1, api.get("srv1"));
            assertTrue(api.has("srv1"));
            assertNotSame(s1, s2);
            assertEquals("[\"srv1\",\"srv2\",\"server-1\"]", api.list());

            assertNull(api.create(null));
            assertNotNull(api.lastError());
            assertNull(api.create(""));
            assertNull(api.create("bad\nid"));

            assertEquals(50021, api.getListenPort());
            assertTrue(s1.setListenPort(50022));
            assertTrue(s2.setListenPort(50023));
            assertEquals(50021, api.getListenPort());
            assertEquals(50022, s1.getListenPort());
            assertEquals(50023, s2.getListenPort());

            JsonObject childStatus = JsonParser.parseString(s1.status()).getAsJsonObject();
            assertEquals("srv1", childStatus.get("id").getAsString());
            assertEquals(50022, childStatus.get("listenPort").getAsInt());
            assertFalse(childStatus.has("instances"));

            JsonObject rootStatus = JsonParser.parseString(api.status()).getAsJsonObject();
            assertFalse(rootStatus.has("id"));
            assertEquals(3, rootStatus.getAsJsonArray("instances").size());

            Set<String> expectedChild = new java.util.HashSet<>(EXPECTED_SERVER_METHODS);
            expectedChild.add("id");
            Set<String> childExposed = Arrays.stream(s1.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == s1.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(Collectors.toSet());
            assertEquals(expectedChild, childExposed);

            api.close();
            assertTrue(api.has("srv1"));
            assertTrue(api.has("srv2"));
            assertTrue(api.remove("srv1"));
            assertFalse(api.has("srv1"));
            assertFalse(api.remove("srv1"));

            api.closeAll();
            assertFalse(api.has("srv2"));
            assertFalse(api.has("server-1"));
            assertEquals("[]", api.list());
        } finally {
            root.close();
        }
    }

    @Test
    @DisplayName("lastError is captured even when no JS notification callbacks are registered")
    public void testLastErrorCapturedWithoutJsNotifyCallbacks() {
        CapAiServer server = new CapAiServer();
        try {
            assertNull(server.lastError());
            assertFalse(server.setBindAddress("300.1.1.1"));
            assertNotNull(server.lastError());
            JsonObject status = JsonParser.parseString(server.status()).getAsJsonObject();
            assertEquals(server.lastError(), status.get("lastError").getAsString());
        } finally {
            server.close();
        }
    }

    @Test
    @DisplayName("bind failure notifies error without start/stop and recovers on another port")
    public void testBindFailureNotifiesErrorAndRecoversOnAnotherPort() throws Exception {
        int busyPort = 55031;
        int freePort = 55032;
        LinkBoxServer server = new LinkBoxServer();
        server.setBindAddress("127.0.0.1");
        server.setListenPort(busyPort);

        CountDownLatch errored = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger startCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger stopCount = new java.util.concurrent.atomic.AtomicInteger();

        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
                startCount.incrementAndGet();
                started.countDown();
            }

            @Override
            public void stopLinkBoxServer() {
                stopCount.incrementAndGet();
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
                errored.countDown();
            }
        });

        try (java.net.ServerSocket blocker = new java.net.ServerSocket(busyPort, 1,
                java.net.InetAddress.getLoopbackAddress())) {
            assertTrue(blocker.isBound());
            Platform.runLater(server::start);
            assertTrue(errored.await(5, TimeUnit.SECONDS), "bind failure error was not reported");
            Thread.sleep(200);
            assertEquals(0, startCount.get());
            assertEquals(0, stopCount.get());
            assertFalse(server.isServerRunning());
        }

        try {
            assertTrue(server.setListenPort(freePort));
            Platform.runLater(server::restart);
            assertTrue(started.await(5, TimeUnit.SECONDS), "server failed to recover on free port");
            assertTrue(server.isServerRunning());
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("rapid stop and immediate restart isolates sessions cleanly")
    public void testRapidStopAndRestartCycle() throws Exception {
        int port = 55033;
        LinkBoxServer server = new LinkBoxServer();
        server.setBindAddress("127.0.0.1");
        server.setListenPort(port);

        java.util.concurrent.atomic.AtomicInteger startCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger stopCount = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch firstStart = new CountDownLatch(1);
        CountDownLatch secondStart = new CountDownLatch(2);
        List<String> errors = java.util.Collections.synchronizedList(new ArrayList<>());

        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
                startCount.incrementAndGet();
                firstStart.countDown();
                secondStart.countDown();
            }

            @Override
            public void stopLinkBoxServer() {
                stopCount.incrementAndGet();
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
                errors.add(message);
            }
        });

        try {
            Platform.runLater(server::start);
            assertTrue(firstStart.await(5, TimeUnit.SECONDS));
            try (Socket c1 = new Socket("127.0.0.1", port)) {
                c1.setSoTimeout(3000);
                c1.getOutputStream().write("AKATT00100100\r".getBytes(StandardCharsets.US_ASCII));
                c1.getOutputStream().flush();
                byte[] buf = new byte[2];
                assertEquals(2, c1.getInputStream().read(buf));
                assertEquals("O\r", new String(buf, StandardCharsets.US_ASCII));
            }

            server.stop();
            assertEquals(1, stopCount.get());
            Platform.runLater(server::restart);
            assertTrue(secondStart.await(5, TimeUnit.SECONDS));

            try (Socket c2 = new Socket("127.0.0.1", port)) {
                c2.setSoTimeout(3000);
                c2.getOutputStream().write("AKATT00100200\r".getBytes(StandardCharsets.US_ASCII));
                c2.getOutputStream().flush();
                byte[] buf = new byte[2];
                assertEquals(2, c2.getInputStream().read(buf));
                assertEquals("O\r", new String(buf, StandardCharsets.US_ASCII));
            }
            assertEquals(2, startCount.get());
            assertTrue(errors.isEmpty(), "unexpected errors: " + errors);
        } finally {
            server.stop();
        }
        assertEquals(2, stopCount.get());
    }

    @Test
    @DisplayName("SCANAK recovers from abandoned sessions, guards single-packet barcodes, deduplicates retries, and clears NAK counter on disconnect")
    public void testScanAkRecoveryEdgeCases() {
        LinkBoxServer server = new LinkBoxServer();
        List<String> barcodes = new ArrayList<>();
        server.addLinkBoxServerListener(new LinkBoxServerListener() {
            @Override
            public void startLinkBoxServer() {
            }

            @Override
            public void stopLinkBoxServer() {
            }

            @Override
            public void requestLinkBoxServer(String command, String request, Integer errorCode, Integer unitNumber,
                    Integer status, String view) {
            }

            @Override
            public void responseLinkBoxServer(String command, String response) {
            }

            @Override
            public void errorLinkBoxServer(int errorCode, String message) {
            }

            @Override
            public boolean prefersRichMessage() {
                return true;
            }

            @Override
            public void barcodeLinkBoxServer(LinkBoxServerMessage message) {
                barcodes.add(message.getUnitNumber() + ":" + message.getAssembledBarcode());
            }
        });

        // 1. Single-packet 6-digit barcodes starting with "00" must NOT be treated as multi-packet headers
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK000100106000199".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.FALSE, server.getLastMessage().getMultipart());
        assertEquals(Boolean.TRUE, server.getLastMessage().getComplete());
        assertEquals("000199", server.getLastMessage().getBarcode());
        assertEquals(0, server.getStats().get("pendingScans").getAsInt());

        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK000100106000299".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Boolean.FALSE, server.getLastMessage().getMultipart());
        assertEquals("000299", server.getLastMessage().getBarcode());
        assertEquals(0, server.getStats().get("pendingScans").getAsInt());

        // 2. Abandoned multi-packet session replaced cleanly when fresh seq "00" header arrives
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK000100506000390".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(1, server.getStats().get("pendingScans").getAsInt());
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK000100506000236".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(1, server.getStats().get("pendingScans").getAsInt());

        // 3. Chunk 01 + duplicate chunk 01 with retry=0 (deduplicated) + out-of-order chunk 03 (N\r)
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK0001005250102ABCDEFGHIJKLMNOPQRSTUVWXY".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK0001005250102ABCDEFGHIJKLMNOPQRSTUVWXY".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("N\r", server.handleFrame("10.0.0.2",
                "SCANAK0001005110302Z0123456789".getBytes(StandardCharsets.US_ASCII)));

        // 4. Final chunk 02 completes assembly; retried final chunk (retry=1) gets O\r without duplicate barcode event
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK0001005110202Z0123456789".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("O\r", server.handleFrame("10.0.0.2",
                "SCANAK1001005110202Z0123456789".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(List.of(
                "1001:000199",
                "1001:000299",
                "1005:ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"), barcodes);

        // 5. Peer disconnect resets consecutive NAK counter
        server.setMaxNakRetries(3);
        assertEquals("N\r", server.handleFrame("10.0.0.9", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("N\r", server.handleFrame("10.0.0.9", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        server.onChannelInactive(null, "10.0.0.9");
        assertEquals("N\r", server.handleFrame("10.0.0.9", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("N\r", server.handleFrame("10.0.0.9", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("O\r", server.handleFrame("10.0.0.9", "AKATTBAD".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    @DisplayName("remote origin is blocked from opening LinkBox server unless opted in")
    public void testRemoteOriginBlockedUnlessOptedIn() {
        CapAiServer detached = new CapAiServer();
        try {
            assertFalse(detached.isLocalOrigin());
            assertEquals(Boolean.FALSE, detached.openLinkBoxServer());
            assertNotNull(detached.lastError());
        } finally {
            detached.close();
        }
    }
}
