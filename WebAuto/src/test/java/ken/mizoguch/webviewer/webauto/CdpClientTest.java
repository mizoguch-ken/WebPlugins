package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class CdpClientTest {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    @Test
    void multiFrameWebSocketDiscoveryAndCdpBackendOperationsWork() throws Exception {
        byte[] samplePng = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4 };
        String screenshotB64 = Base64.getEncoder().encodeToString(samplePng);
        List<String> receivedMethods = new ArrayList<>();

        try (MockCdpServer server = new MockCdpServer(receivedMethods, screenshotB64)) {
            WebAutoPolicy policy = new WebAutoPolicy();
            BrowserBackend.SessionConfig config = new BrowserBackend.SessionConfig(
                    "cdp", "cdp-test", false, 1024, 768,
                    server.httpBaseUrl(), null, null, true, "MockAgent/1.0");

            try (CdpBackend backend = new CdpBackend(config, policy, 5000L, CancellationToken.NONE)) {
                assertEquals("cdp", backend.engine());
                assertEquals("cdp-test", backend.sessionId());
                assertTrue(backend.supportsNativeMouseClick());
                assertTrue(backend.supportsNativeKeyPress());

                backend.navigate("https://example.local/app", 5000L, CancellationToken.NONE);
                BrowserBackend.PageInfo info = backend.pageInfo(5000L, CancellationToken.NONE);
                assertEquals("https://example.local/app", info.url());
                assertEquals("Mock Title", info.title());
                assertEquals("complete", info.readyState());

                backend.clickPoint(120, 240, 5000L, CancellationToken.NONE);
                backend.pressKey("Enter", 5000L, CancellationToken.NONE);

                byte[] captured = backend.captureScreenshotPng(false, 5000L, CancellationToken.NONE);
                assertArrayEquals(samplePng, captured);

                JsonArray cookies = backend.getCookiesJson(5000L, CancellationToken.NONE);
                assertEquals(1, cookies.size());
                assertEquals("sid", cookies.get(0).getAsJsonObject().get("name").getAsString());

                backend.clearCookies(5000L, CancellationToken.NONE);
            }

            assertTrue(receivedMethods.contains("Page.enable"));
            assertTrue(receivedMethods.contains("Page.navigate"));
            assertTrue(receivedMethods.contains("Input.dispatchMouseEvent"));
            assertTrue(receivedMethods.contains("Input.dispatchKeyEvent"));
            assertTrue(receivedMethods.contains("Page.captureScreenshot"));
            assertTrue(receivedMethods.contains("Network.clearBrowserCookies"));
        }
    }

    @Test
    void rpcErrorsAndCancellationArePropagatedCleanly() throws Exception {
        List<String> methods = new ArrayList<>();
        try (MockCdpServer server = new MockCdpServer(methods, "AAAA")) {
            URI wsUri = URI.create("ws://127.0.0.1:" + server.port() + "/devtools/page/1");
            try (CdpClient client = CdpClient.connect(wsUri, 5000L, CancellationToken.NONE)) {
                WebAutoException rpcEx = assertThrows(WebAutoException.class,
                        () -> client.sendCommand("Trigger.Error", new JsonObject(), 5000L, CancellationToken.NONE));
                assertEquals("cdp", rpcEx.code());
                assertTrue(rpcEx.getMessage().contains("-32000"));

                CancellationToken cancel = new CancellationToken();
                cancel.cancel();
                WebAutoException cancelEx = assertThrows(WebAutoException.class,
                        () -> client.sendCommand("Page.enable", new JsonObject(), 5000L, cancel));
                assertEquals("cancelled", cancelEx.code());
                assertFalse(client.sendCommand("Page.enable", new JsonObject(), 5000L, CancellationToken.NONE).has("err"));
            }
        }
    }

    @Test
    void eventCallbackCanSendNestedCommandWithoutDeadlock() throws Exception {
        List<String> methods = new ArrayList<>();
        try (MockCdpServer server = new MockCdpServer(methods, "AAAA")) {
            URI wsUri = URI.create("ws://127.0.0.1:" + server.port() + "/devtools/page/1");
            try (CdpClient client = CdpClient.connect(wsUri, 5000L, CancellationToken.NONE)) {
                java.util.concurrent.CompletableFuture<JsonObject> nestedResult = new java.util.concurrent.CompletableFuture<>();
                CancellationToken.Handle handle = client.addEventListener("Page.loadEventFired", ev -> {
                    try {
                        nestedResult.complete(client.sendCommand("Page.enable", new JsonObject(), 3000L, CancellationToken.NONE));
                    } catch (Throwable ex) {
                        nestedResult.completeExceptionally(ex);
                    }
                });
                try {
                    JsonObject navParams = new JsonObject();
                    navParams.addProperty("url", "https://example.local/next");
                    client.sendCommand("Page.navigate", navParams, 5000L, CancellationToken.NONE);
                    JsonObject nested = nestedResult.get(3, java.util.concurrent.TimeUnit.SECONDS);
                    assertFalse(nested.has("error"));
                } finally {
                    handle.close();
                }
            }
        }
    }

    private static final class MockCdpServer implements AutoCloseable {

        private final ServerSocket server_;
        private final Thread acceptThread_;
        private final List<String> receivedMethods_;
        private final String screenshotB64_;
        private volatile boolean closed_;
        private volatile String currentUrl_ = "about:blank";

        MockCdpServer(List<String> receivedMethods, String screenshotB64) throws IOException {
            receivedMethods_ = receivedMethods;
            screenshotB64_ = screenshotB64;
            server_ = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            acceptThread_ = new Thread(this::acceptLoop, "mock-cdp-server");
            acceptThread_.setDaemon(true);
            acceptThread_.start();
        }

        int port() {
            return server_.getLocalPort();
        }

        String httpBaseUrl() {
            return "http://127.0.0.1:" + port();
        }

        private void acceptLoop() {
            while (!closed_) {
                try {
                    Socket sock = server_.accept();
                    Thread worker = new Thread(() -> handleClient(sock), "mock-cdp-conn");
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException ex) {
                    if (!closed_) {
                        break;
                    }
                }
            }
        }

        private void handleClient(Socket sock) {
            try (sock) {
                InputStream in = sock.getInputStream();
                OutputStream out = sock.getOutputStream();
                String headerBlock = readHttpHeaders(in);
                if (headerBlock == null) {
                    return;
                }
                String firstLine = headerBlock.split("\r\n")[0];
                if (firstLine.contains("/json/list")) {
                    String json = "[{\"id\":\"1\",\"type\":\"page\",\"webSocketDebuggerUrl\":\"ws://127.0.0.1:"
                            + port() + "/devtools/page/1\"}]";
                    byte[] body = json.getBytes(StandardCharsets.UTF_8);
                    String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + body.length + "\r\nConnection: close\r\n\r\n";
                    out.write(headers.getBytes(StandardCharsets.US_ASCII));
                    out.write(body);
                    out.flush();
                    return;
                }

                String wsKey = extractHeader(headerBlock, "Sec-WebSocket-Key");
                if (wsKey == null) {
                    return;
                }
                String accept = computeWebSocketAccept(wsKey);
                String upgrade = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
                out.write(upgrade.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                while (!closed_) {
                    String msgText = readClientTextFrame(in);
                    if (msgText == null) {
                        return;
                    }
                    JsonObject req = JsonUtil.tryParseObject(msgText);
                    if (req == null) {
                        continue;
                    }
                    int id = JsonUtil.optInt(req, "id", 0);
                    String method = JsonUtil.optString(req, "method", "");
                    JsonObject params = JsonUtil.optObject(req, "params");
                    synchronized (receivedMethods_) {
                        receivedMethods_.add(method);
                    }

                    if ("Trigger.Error".equals(method)) {
                        JsonObject err = new JsonObject();
                        err.addProperty("code", -32000);
                        err.addProperty("message", "Simulated failure");
                        JsonObject resp = new JsonObject();
                        resp.addProperty("id", id);
                        resp.add("error", err);
                        sendUnmaskedText(out, JsonUtil.GSON_COMPACT.toJson(resp));
                        continue;
                    }

                    JsonObject result = new JsonObject();
                    boolean sendMultiFrame = false;
                    boolean emitLoadEvent = false;
                    if ("Page.navigate".equals(method)) {
                        currentUrl_ = JsonUtil.optString(params, "url", currentUrl_);
                        result.addProperty("frameId", "F1");
                        result.addProperty("loaderId", "L1");
                        emitLoadEvent = true;
                    } else if ("Runtime.evaluate".equals(method)) {
                        JsonObject inner = new JsonObject();
                        inner.addProperty("url", currentUrl_);
                        inner.addProperty("title", "Mock Title");
                        inner.addProperty("readyState", "complete");
                        JsonObject r = new JsonObject();
                        r.addProperty("type", "string");
                        r.addProperty("value", JsonUtil.GSON_COMPACT.toJson(inner));
                        result.add("result", r);
                    } else if ("Page.captureScreenshot".equals(method)) {
                        result.addProperty("data", screenshotB64_);
                        sendMultiFrame = true;
                    } else if ("Network.getCookies".equals(method)) {
                        JsonObject cookie = new JsonObject();
                        cookie.addProperty("name", "sid");
                        cookie.addProperty("value", "xyz");
                        JsonArray arr = new JsonArray();
                        arr.add(cookie);
                        result.add("cookies", arr);
                    }

                    JsonObject resp = new JsonObject();
                    resp.addProperty("id", id);
                    resp.add("result", result);
                    String payload = JsonUtil.GSON_COMPACT.toJson(resp);
                    if (sendMultiFrame && (payload.length() > 8)) {
                        int mid = payload.length() / 2;
                        sendFrame(out, false, 0x1, payload.substring(0, mid));
                        sendFrame(out, true, 0x0, payload.substring(mid));
                    } else {
                        sendUnmaskedText(out, payload);
                    }

                    if (emitLoadEvent) {
                        JsonObject ev = new JsonObject();
                        ev.addProperty("method", "Page.loadEventFired");
                        ev.add("params", new JsonObject());
                        sendUnmaskedText(out, JsonUtil.GSON_COMPACT.toJson(ev));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        private static String readHttpHeaders(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int prev3 = -1;
            int prev2 = -1;
            int prev1 = -1;
            int cur;
            while ((cur = in.read()) != -1) {
                buf.write(cur);
                if ((prev3 == '\r') && (prev2 == '\n') && (prev1 == '\r') && (cur == '\n')) {
                    return buf.toString(StandardCharsets.US_ASCII);
                }
                prev3 = prev2;
                prev2 = prev1;
                prev1 = cur;
            }
            return null;
        }

        private static String extractHeader(String block, String name) {
            for (String line : block.split("\r\n")) {
                int colon = line.indexOf(':');
                if ((colon > 0) && line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                    return line.substring(colon + 1).trim();
                }
            }
            return null;
        }

        private static String computeWebSocketAccept(String key) throws Exception {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] hash = md.digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(hash);
        }

        private static String readClientTextFrame(InputStream in) throws IOException {
            int b0 = in.read();
            int b1 = in.read();
            if ((b0 == -1) || (b1 == -1)) {
                return null;
            }
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) {
                byte[] ext = in.readNBytes(2);
                len = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
            } else if (len == 127) {
                byte[] ext = in.readNBytes(8);
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | (ext[i] & 0xFF);
                }
            }
            byte[] mask = masked ? in.readNBytes(4) : null;
            byte[] payload = in.readNBytes((int) len);
            if (masked && (mask != null)) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] = (byte) (payload[i] ^ mask[i % 4]);
                }
            }
            if (opcode == 0x8) {
                return null;
            }
            return new String(payload, StandardCharsets.UTF_8);
        }

        private static void sendUnmaskedText(OutputStream out, String text) throws IOException {
            sendFrame(out, true, 0x1, text);
        }

        private static void sendFrame(OutputStream out, boolean fin, int opcode, String text) throws IOException {
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);
            int first = (fin ? 0x80 : 0x00) | (opcode & 0x0F);
            out.write(first);
            if (payload.length <= 125) {
                out.write(payload.length);
            } else if (payload.length <= 65535) {
                out.write(126);
                out.write((payload.length >>> 8) & 0xFF);
                out.write(payload.length & 0xFF);
            } else {
                out.write(127);
                long len = payload.length;
                for (int i = 7; i >= 0; i--) {
                    out.write((int) ((len >>> (i * 8)) & 0xFF));
                }
            }
            out.write(payload);
            out.flush();
        }

        @Override
        public void close() throws IOException {
            closed_ = true;
            server_.close();
        }
    }
}
