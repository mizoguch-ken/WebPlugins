package ken.mizoguch.webviewer.capai.common;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class LinkBoxClientPluginTest {

    public LinkBoxClientPluginTest() {
    }

    private static final int NOTIFY_QUEUE_MAX = 1024;
    private static final String INCORRECT_FUNCTION = "Incorrect script function name";
    private static final String DROPPED_RESPONSE = "Notification of a response is dropped";

    private static final Set<String> EXPECTED_CLIENT_METHODS = Set.of(
            "licenses", "lastError", "lastResponse", "status", "isLinkBoxClientRunning",
            "setNotifyClientStart", "setNotifyClientStop", "setNotifyClientRequest",
            "setNotifyClientResponse", "setNotifyClientError",
            "setLinkBoxClientConfig", "setLinkBoxClientTimings", "setLinkBoxClientPorts",
            "openLinkBoxClient", "closeLinkBoxClient", "reconnect",
            "getLocalAddress", "getServerAddress", "getTimeout", "getConnectionPort",
            "portClose", "getPortInfo",
            "initialConfig", "initAK", "forceInitAK", "mnt", "chkAK", "forceChkAK", "addrAK",
            "setAutoATT", "clearAutoATT",
            "set1AK", "set2AK1", "set2AK2", "set2AK3", "set2AK4", "set2AK7", "set2AK9",
            "setM", "setAm1", "setAm2", "setAm3", "setAm4", "setAm7", "setAm9",
            "lightAK", "forceLightAK", "setLightAK1", "setL1",
            "demoAK", "clearAK", "clearAKByAcc",
            "bd", "bdRaw", "lightAN", "bayLamp", "dt",
            "openIF", "closeIF", "watchIF", "initIF",
            "getAK", "getAKByAcc", "startDev", "getDev", "getDev2", "getNum",
            "lock", "lockAddresses", "unLock", "unLockAddresses",
            "getLock", "getLockAddresses", "clearLock", "clearLockAddresses",
            "getErrorCode", "clearErrorCode", "logControl",
            "getDate", "setDate", "getTime", "setTime", "syncDateTime",
            "setIPAddr", "resetIPAddr", "setHostAddr", "resetHostAddr",
            "reboot", "sendRawCommand", "close");

    static class Recorder implements WebViewerPlugin {

        private final List<String> writes_ = Collections.synchronizedList(new ArrayList<>());
        private final List<String> traces_ = Collections.synchronizedList(new ArrayList<>());

        List<String> writes() {
            return writes_;
        }

        List<String> traces() {
            return traces_;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "recorder";
        }

        @Override
        public void state(Worker.State state) {
        }

        @Override
        public void close() {
        }

        @Override
        public Stage stage() {
            return null;
        }

        @Override
        public List<Image> icons() {
            return null;
        }

        @Override
        public WebEngine webEngine() {
            return null;
        }

        @Override
        public Path webPath() {
            return Path.of(System.getProperty("java.io.tmpdir"));
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
            traces_.add(name + " : " + throwable);
        }

        @Override
        public void write(String name, String msg, boolean err) {
            writes_.add(msg);
        }
    }

    static class TestClient extends LinkBoxClientPlugin {

        private static final String FUNCTION_NAME = "testclient";

        @Override
        public String functionName() {
            return FUNCTION_NAME;
        }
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

    @AfterAll
    static void stopToolkit() {
        Platform.exit();
    }

    private TestClient plugin_;
    private Recorder recorder_;

    @BeforeEach
    void setUp() {
        recorder_ = new Recorder();
        plugin_ = new TestClient();
        plugin_.initialize(recorder_);
    }

    @Test
    @DisplayName("the plug-in gives the name the page uses for it")
    public void testFunctionName() {
        assertEquals("testclient", plugin_.functionName());
    }

    @Test
    @DisplayName("a new plug-in holds no running client and guards stopped commands")
    public void testInitialState() {
        assertFalse(plugin_.isLinkBoxClientRunning());
        assertEquals(0, plugin_.getConnectionPort());
        assertNull(plugin_.getServerAddress());
        assertEquals(0, plugin_.getTimeout());
        assertNull(plugin_.lastResponse());
        assertNull(plugin_.closeLinkBoxClient());
        assertFalse(plugin_.portClose());
        assertNull(plugin_.mnt());
        assertNull(plugin_.forceInitAK());
        assertNull(plugin_.chkAK(1));
        assertNull(plugin_.getDev2());
        assertNull(plugin_.getNum());
        assertNull(plugin_.bd("8101", "HELLO"));
        assertNull(plugin_.bayLamp("8001", true));
        assertNull(plugin_.openIF("9101"));
        assertNull(plugin_.syncDateTime());
        assertTrue(plugin_.prefersRichResponse());
    }

    @Test
    @DisplayName("config, timings, and ports validation")
    public void testSetConfigTimingsAndPorts() {
        assertTrue(plugin_.setLinkBoxClientConfig("127.0.0.1", 1000));
        assertEquals("127.0.0.1", plugin_.getServerAddress());
        assertEquals(1000, plugin_.getTimeout());
        assertTrue(plugin_.setLinkBoxClientTimings(100, 200));
        assertFalse(plugin_.setLinkBoxClientTimings(-1, 200));
        assertFalse(plugin_.setLinkBoxClientTimings(100, -1));
        assertTrue(plugin_.setLinkBoxClientPorts(50001, 50099));
        assertFalse(plugin_.setLinkBoxClientPorts(0, 50099));
        assertFalse(plugin_.setLinkBoxClientPorts(50001, 70000));
        assertTrue(recorder_.traces().isEmpty());
    }

    @Test
    @DisplayName("the default address of the Link Box is used when the page gives none")
    public void testSetConfigWithoutAddress() {
        assertTrue(plugin_.setLinkBoxClientConfig(null, 1000));
        assertEquals("192.168.10.51", plugin_.getServerAddress());
        assertTrue(recorder_.traces().isEmpty());
    }

    @Test
    @DisplayName("an address of the Link Box which can not be read is refused")
    public void testRefuseAnUnreadableAddress() {
        assertFalse(plugin_.setLinkBoxClientConfig("300.1.1.1", 1000));
        assertEquals(1, recorder_.traces().size());
    }

    @Test
    @DisplayName("the plug-in refuses to open a client which holds no address")
    public void testOpenWithoutAddress() {
        assertFalse(plugin_.openLinkBoxClient());
        assertFalse(plugin_.isLinkBoxClientRunning());
    }

    @Test
    @DisplayName("the local addresses of the computer are given to the page as a json array")
    public void testLocalAddress() {
        String json = plugin_.getLocalAddress();
        assertNotNull(json);
        assertTrue(json.startsWith("["));
    }

    @Test
    @DisplayName("a name which is not a name of a function of the page is refused")
    public void testRefuseAnIncorrectFunctionName() {
        plugin_.setNotifyClientStart("not a function");
        assertEquals(1, recorder_.writes().size());
        assertTrue(recorder_.writes().contains(INCORRECT_FUNCTION));
    }

    @Test
    @DisplayName("a function of the page whose name is cleared is forgotten")
    public void testClearAFunctionOfThePage() {
        plugin_.setNotifyClientStart("clientStart");
        plugin_.setNotifyClientStart(null);
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("a notification is not written in the page before the page is loaded")
    public void testNoNotificationBeforeThePageIsLoaded() {
        plugin_.setNotifyClientResponse("clientResponse");
        plugin_.responseLinkBoxClient("GetAK", "GetAK0", 0, "192.168.10.51", 1, 50011, 0, "OK");
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("a notification which does not fit the queue is dropped and reported")
    public void testTheQueueDropsANotificationWhichDoesNotFit() {
        plugin_.setNotifyClientResponse("clientResponse");
        for (int index = 0; index < NOTIFY_QUEUE_MAX; index++) {
            plugin_.responseLinkBoxClient("GetAK", "GetAK" + index, 0, "192.168.10.51", 1, 50011, 0, "OK");
        }
        assertTrue(recorder_.writes().isEmpty());
        plugin_.responseLinkBoxClient("GetAK", "over the queue", 0, "192.168.10.51", 1, 50011, 0, "OK");
        assertEquals(1, recorder_.writes().size());
        assertTrue(recorder_.writes().contains(DROPPED_RESPONSE));
    }

    @Test
    @DisplayName("closing a plug-in which never opened its client frees it")
    public void testCloseAFreedPlugIn() {
        plugin_.close();
        assertFalse(plugin_.isLinkBoxClientRunning());
        assertTrue(recorder_.traces().isEmpty());
    }

    @Test
    @DisplayName("enum parsers and independent RGB:R:G:B specs")
    public void testEnumAndRgbParsers() {
        assertEquals(LinkBoxEnums.DIRECTION_NONE, LinkBoxClientPlugin.parseDirection(null));
        assertEquals(LinkBoxEnums.LED_OFF, LinkBoxClientPlugin.parseLed(null));
        assertEquals(LinkBoxEnums.SEG_OFF, LinkBoxClientPlugin.parseSeg(null));
        assertEquals(LinkBoxEnums.BUZ_OFF, LinkBoxClientPlugin.parseBuz(null));
        assertNull(plugin_.setHostAddr("not json"));

        assertArrayEquals(
                new LinkBoxEnums[] { LinkBoxEnums.LEDR_LIGHT, LinkBoxEnums.LEDG_OFF, LinkBoxEnums.LEDB_BLINK },
                LinkBoxClientPlugin.parseRgbLed("RGB:LIGHT:OFF:BLINK"));
        assertArrayEquals(
                new LinkBoxEnums[] { LinkBoxEnums.LEDR_FAST_BLINK, LinkBoxEnums.LEDG_NO_CHANGE, LinkBoxEnums.LEDB_OFF },
                LinkBoxClientPlugin.parseRgbLed("rgb:4:F:1"));
        assertArrayEquals(
                new LinkBoxEnums[] { LinkBoxEnums.LEDR_OFF, LinkBoxEnums.LEDG_LIGHT, LinkBoxEnums.LEDB_OFF },
                LinkBoxClientPlugin.parseRgbLed("GREEN"));
    }

    @Test
    @DisplayName("rejects negative timeout, tracks lastError, emits status JSON with ports, checks i18n parity")
    public void testTimeoutGuardLastErrorStatusAndI18nParity() {
        assertNull(plugin_.lastError());
        assertEquals(Boolean.TRUE, plugin_.setLinkBoxClientConfig("127.0.0.1", 250));
        assertEquals(Boolean.FALSE, plugin_.setLinkBoxClientConfig("127.0.0.1", -1));
        assertNotNull(plugin_.lastError());
        assertFalse(recorder_.writes().isEmpty());

        plugin_.errorLinkBoxClient(7, "client boom");
        assertEquals("client boom", plugin_.lastError());

        com.google.gson.JsonObject status = com.google.gson.JsonParser.parseString(plugin_.status())
                .getAsJsonObject();
        assertFalse(status.get("running").getAsBoolean());
        assertTrue(status.has("localAddress"));
        assertEquals("127.0.0.1", status.get("serverAddress").getAsString());
        assertEquals(50001, status.get("connectPort").getAsInt());
        assertEquals(50099, status.get("adminPort").getAsInt());
        assertEquals(250, status.get("timeout").getAsInt());
        assertEquals("client boom", status.get("lastError").getAsString());

        ken.mizoguch.webviewer.plugin.kit.PluginI18n.Bundle bundle = ken.mizoguch.webviewer.plugin.kit.PluginI18n
                .bundle(LinkBoxClientPlugin.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());
        assertTrue(bundle.englishKeys().contains("capai.arg.timeoutNegative"));
        assertTrue(bundle.japaneseBundle().get("capai.arg.timeoutNegative").contains("{0}"));
    }

    @Test
    @DisplayName("buildJsApi restricts exposed methods to full script-facing APIs")
    public void testBuildJsApiFacade() {
        int[] licenseCalls = { 0 };
        LinkBoxClientPlugin concrete = new LinkBoxClientPlugin() {
            @Override
            public String functionName() {
                return "capaiClient";
            }

            @Override
            public Object jsApi() {
                return buildJsApi(() -> licenseCalls[0]++);
            }
        };
        try {
            Object facade = concrete.jsApi();
            assertNotNull(facade);
            assertNotEquals(concrete, facade);
            assertSame(facade, concrete.jsApi());

            java.util.Set<String> expectedRoot = new java.util.HashSet<>(EXPECTED_CLIENT_METHODS);
            expectedRoot.addAll(Set.of("create", "get", "has", "list", "remove", "closeAll"));

            java.util.Set<String> exposed = java.util.Arrays.stream(facade.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == facade.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(expectedRoot, exposed);

            ((LinkBoxClientPlugin.JsApi) facade).licenses();
            assertEquals(1, licenseCalls[0]);
        } finally {
            concrete.close();
        }
        assertNull(concrete.stage());
    }

    @Test
    @DisplayName("multi-instance create/get/has/list/remove/closeAll manages isolated child clients")
    public void testMultiInstanceClients() {
        int[] licenseCalls = { 0 };
        LinkBoxClientPlugin root = new LinkBoxClientPlugin() {
            @Override
            public String functionName() {
                return "capaiclient";
            }

            @Override
            public Object jsApi() {
                return buildJsApi(() -> licenseCalls[0]++);
            }
        };
        LinkBoxClientPlugin.JsApi api = (LinkBoxClientPlugin.JsApi) root.jsApi();

        try {
            LinkBoxClientPlugin.InstanceJsApi preInit = api.create("box1");
            assertNotNull(preInit);
            assertEquals("box1", preInit.id());
            assertSame(preInit, api.create("  box1 "));
            assertSame(preInit, api.get("box1"));
            assertTrue(api.has("box1"));

            root.initialize(recorder_);
            root.state(Worker.State.SUCCEEDED);

            LinkBoxClientPlugin.InstanceJsApi postInit = api.create("box2");
            assertNotNull(postInit);
            assertEquals("box2", postInit.id());
            assertNotSame(preInit, postInit);

            LinkBoxClientPlugin.InstanceJsApi auto = api.create();
            assertNotNull(auto);
            assertEquals("client-1", auto.id());
            assertEquals(
                    List.of("box1", "box2", "client-1"),
                    com.google.gson.JsonParser.parseString(api.list()).getAsJsonArray().asList().stream()
                            .map(com.google.gson.JsonElement::getAsString).toList());

            assertNull(api.create(null));
            assertNotNull(api.lastError());
            assertNull(api.create(""));
            assertNull(api.create("bad\nid"));

            assertTrue(preInit.setLinkBoxClientConfig("127.0.0.1", 100));
            assertTrue(postInit.setLinkBoxClientConfig("127.0.0.2", 200));
            assertTrue(api.setLinkBoxClientConfig("127.0.0.3", 300));
            assertEquals("127.0.0.1", preInit.getServerAddress());
            assertEquals(100, preInit.getTimeout());
            assertEquals("127.0.0.2", postInit.getServerAddress());
            assertEquals(200, postInit.getTimeout());
            assertEquals("127.0.0.3", api.getServerAddress());
            assertEquals(300, api.getTimeout());

            assertFalse(preInit.setLinkBoxClientConfig("300.1.1.1", 100));
            assertTrue(recorder_.traces().stream().anyMatch(s -> s.startsWith("capaiclient[box1] : ")));

            com.google.gson.JsonObject childStatus = com.google.gson.JsonParser.parseString(postInit.status())
                    .getAsJsonObject();
            assertEquals("box2", childStatus.get("id").getAsString());
            assertEquals("127.0.0.2", childStatus.get("serverAddress").getAsString());
            assertFalse(childStatus.has("instances"));

            com.google.gson.JsonObject rootStatus = com.google.gson.JsonParser.parseString(api.status())
                    .getAsJsonObject();
            assertFalse(rootStatus.has("id"));
            assertEquals(3, rootStatus.getAsJsonArray("instances").size());

            java.util.Set<String> expectedChild = new java.util.HashSet<>(EXPECTED_CLIENT_METHODS);
            expectedChild.add("id");
            java.util.Set<String> childExposed = java.util.Arrays.stream(preInit.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == preInit.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(expectedChild, childExposed);

            preInit.licenses();
            assertEquals(1, licenseCalls[0]);

            api.close();
            assertTrue(api.has("box1"));
            assertTrue(api.has("box2"));

            assertTrue(api.remove("box1"));
            assertFalse(api.has("box1"));
            assertNull(api.get("box1"));
            assertFalse(api.remove("box1"));

            api.closeAll();
            assertFalse(api.has("box2"));
            assertFalse(api.has("client-1"));
            assertEquals("[]", api.list());
        } finally {
            root.close();
        }
    }

    @Test
    @DisplayName("lastError is captured even when no JS notification callbacks are registered")
    public void testLastErrorCapturedWithoutJsNotifyCallbacks() {
        assertNull(plugin_.lastError());
        assertFalse(plugin_.openLinkBoxClient());
        assertNotNull(plugin_.lastError());

        com.google.gson.JsonObject status = com.google.gson.JsonParser.parseString(plugin_.status())
                .getAsJsonObject();
        assertEquals(plugin_.lastError(), status.get("lastError").getAsString());

        assertFalse(plugin_.reconnect());
        assertFalse(plugin_.reconnect(true));
    }

    @Test
    @DisplayName("remote origin is blocked unless opt-in property is enabled")
    public void testRemoteOriginBlockedUnlessOptedIn() {
        TestClient detached = new TestClient();
        try {
            assertFalse(detached.isLocalOrigin());
            assertEquals(Boolean.FALSE, detached.openLinkBoxClient());
            assertEquals(Boolean.FALSE, detached.reboot());
            assertEquals(Boolean.FALSE, detached.sendRawCommand("CMD", ""));
            assertNotNull(detached.lastError());

            System.setProperty(LinkBoxClientPlugin.PROPERTY_ALLOW_REMOTE_ORIGIN, "true");
            try {
                assertNull(detached.reboot());
            } finally {
                System.clearProperty(LinkBoxClientPlugin.PROPERTY_ALLOW_REMOTE_ORIGIN);
            }
        } finally {
            detached.close();
        }
    }
}
