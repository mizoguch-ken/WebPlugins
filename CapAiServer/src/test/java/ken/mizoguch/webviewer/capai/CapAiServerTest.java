package ken.mizoguch.webviewer.capai;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * test of the names the page of the WebViewer uses on the plug-in : the page writes the names
 * in its javascript, so a name which is renamed or removed breaks the pages which are already
 * written.
 *
 * @author mizoguch-ken
 */
public class CapAiServerTest {

    /**
     * the name of the object of the plug-in in the javascript of the page
     */
    private static final String FUNCTION_NAME = "capaiserver";

    /* explicit constructor so the test compiles cleanly with -Xlint:missing-explicit-ctor */
    public CapAiServerTest() {
    }

    /**
     * the page calls a method of the plug-in with the name it gives to it
     *
     * @param name name of the method of the plug-in
     * @param arguments types of the arguments of the method
     */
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
    }

    @Test
    public void theServerOfTheLinkBoxIsUsedFromThePage() {
        assertCallable("isLinkBoxServerRunning");
        assertCallable("getListenPort");
        assertCallable("setListenPort", int.class);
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

        assertTrue(licenses.text().startsWith("*** Third Party Licenses ***"),
                "the file licenses.txt of the package of the plug-in is read");
        assertTrue(licenses.text().contains("Netty"), "the server of the Link Box ships with netty");
    }

    @Test
    public void fragmentedFramesAreReassembledAcrossTcpChunks() {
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
            channel.writeInbound(Unpooled.copiedBuffer("000101\r", StandardCharsets.US_ASCII));

            io.netty.buffer.ByteBuf out = channel.readOutbound();
            assertNotNull(out);
            try {
                assertEquals("O\n", out.toString(StandardCharsets.US_ASCII));
            } finally {
                out.release();
            }
            assertEquals(List.of("AKATT:AKATT00000101:0:1:1"), requests);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    @DisplayName("tracks lastError, reports status JSON, checks i18n parity, and restricts jsApi()")
    public void testStatusLastErrorI18nAndJsApiFacade() {
        CapAiServer server = new CapAiServer();
        try {
            assertNull(server.lastError());
            server.errorLinkBoxServer(12, "server boom");
            assertEquals("server boom", server.lastError());

            com.google.gson.JsonObject status = com.google.gson.JsonParser.parseString(server.status())
                    .getAsJsonObject();
            assertFalse(status.get("running").getAsBoolean());
            assertEquals(server.isLinkBoxServerRunning(), status.get("running").getAsBoolean());
            assertTrue(status.has("listenPort"));
            assertTrue(status.has("localAddress"));
            assertEquals("server boom", status.get("lastError").getAsString());

            ken.mizoguch.webviewer.plugin.kit.PluginI18n.Bundle bundle = ken.mizoguch.webviewer.plugin.kit.PluginI18n
                    .bundle(CapAiServer.class);
            assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

            Object facade = server.jsApi();
            assertNotNull(facade);
            org.junit.jupiter.api.Assertions.assertNotEquals(server, facade);
            org.junit.jupiter.api.Assertions.assertSame(facade, server.jsApi());
            java.util.Set<String> exposed = java.util.Arrays.stream(facade.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == facade.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(
                    java.util.Set.of("create", "get", "has", "list", "remove", "closeAll",
                            "licenses", "lastError", "status",
                            "setNotifyServerStart", "setNotifyServerStop", "setNotifyServerRequest",
                            "setNotifyServerResponse", "setNotifyServerError",
                            "isLinkBoxServerRunning", "getListenPort", "setListenPort",
                            "openLinkBoxServer", "closeLinkBoxServer", "getLocalAddress", "close"),
                    exposed);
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

            // Invalid IDs return null and record lastError on root
            assertNull(api.create(null));
            assertNotNull(api.lastError());
            assertNull(api.create(""));
            assertNull(api.create("bad\nid"));

            // Independent listen port configuration and status JSON per server
            assertEquals(50021, api.getListenPort());
            assertTrue(s1.setListenPort(50022));
            assertTrue(s2.setListenPort(50023));
            assertEquals(50021, api.getListenPort());
            assertEquals(50022, s1.getListenPort());
            assertEquals(50023, s2.getListenPort());
            assertEquals(50021, auto.getListenPort());

            com.google.gson.JsonObject childStatus = com.google.gson.JsonParser.parseString(s1.status())
                    .getAsJsonObject();
            assertEquals("srv1", childStatus.get("id").getAsString());
            assertEquals(50022, childStatus.get("listenPort").getAsInt());
            assertFalse(childStatus.has("instances"));

            com.google.gson.JsonObject rootStatus = com.google.gson.JsonParser.parseString(api.status())
                    .getAsJsonObject();
            assertFalse(rootStatus.has("id"));
            assertEquals(3, rootStatus.getAsJsonArray("instances").size());

            // InstanceJsApi exposes 16 methods (id + 15 server APIs) and hides factory/host APIs
            java.util.Set<String> childExposed = java.util.Arrays.stream(s1.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() == s1.getClass())
                    .map(java.lang.reflect.Method::getName)
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(
                    java.util.Set.of("id", "licenses", "lastError", "status",
                            "setNotifyServerStart", "setNotifyServerStop", "setNotifyServerRequest",
                            "setNotifyServerResponse", "setNotifyServerError",
                            "isLinkBoxServerRunning", "getListenPort", "setListenPort",
                            "openLinkBoxServer", "closeLinkBoxServer", "getLocalAddress", "close"),
                    childExposed);

            // JsApi.close() leaves registered children intact; remove & closeAll clean them up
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
}
