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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    @Test
    void advancedCdpFeaturesMouseKeysCookiesDialogsNetworkPdfDownloadsAndMultiTabWork(@TempDir Path tempDir)
            throws Exception {
        byte[] samplePng = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 9, 8 };
        String screenshotB64 = Base64.getEncoder().encodeToString(samplePng);
        List<String> receivedMethods = new CopyOnWriteArrayList<>();
        List<String> receivedPayloads = new CopyOnWriteArrayList<>();

        try (MockCdpServer server = new MockCdpServer(receivedMethods, receivedPayloads, screenshotB64)) {
            WebAutoPolicy policy = new WebAutoPolicy();
            Path dlDir = tempDir.resolve("downloads");
            BrowserBackend.SessionConfig config = new BrowserBackend.SessionConfig(
                    "cdp", "cdp-adv", false, 1280, 720,
                    server.httpBaseUrl(), null, null, true, null, dlDir);

            try (CdpBackend backend = new CdpBackend(config, policy, 5000L, CancellationToken.NONE)) {
                backend.navigate("https://example.local/main", 5000L, CancellationToken.NONE);

                // Mouse hover, double click, right click, drag, and keyboard chords + UTF-8 typing
                backend.hoverPoint(50, 60, 5000L, CancellationToken.NONE);
                backend.clickPoint(100, 120, "right", 1, 2, 5000L, CancellationToken.NONE);
                backend.clickPoint(110, 130, "left", 2, 0, 5000L, CancellationToken.NONE);
                backend.dragPoints(10, 10, 90, 100, 3, 5000L, CancellationToken.NONE);
                backend.pressKey("Control+a", 5000L, CancellationToken.NONE);
                backend.pressKey("F5", 5000L, CancellationToken.NONE);
                backend.typeTextNative("Hiあ", 0L, 5000L, CancellationToken.NONE);

                // Element screenshot with clip & Print to PDF
                byte[] elemPng = backend.captureElementScreenshotPng(10, 20, 40, 50, 5000L, CancellationToken.NONE);
                assertArrayEquals(samplePng, elemPng);
                byte[] pdfBytes = backend.printToPdf(new JsonObject(), 5000L, CancellationToken.NONE);
                assertTrue(new String(pdfBytes, StandardCharsets.US_ASCII).startsWith("%PDF-"));

                // Cookies & Extra HTTP headers
                JsonArray newCookies = new JsonArray();
                JsonObject ck = new JsonObject();
                ck.addProperty("name", "token");
                ck.addProperty("value", "abc");
                ck.addProperty("url", "https://example.local/main");
                newCookies.add(ck);
                backend.setCookies(newCookies, 5000L, CancellationToken.NONE);
                backend.deleteCookie("token", "https://example.local/main", null, "/", 5000L, CancellationToken.NONE);
                backend.setExtraHeaders(Map.of("Authorization", "Bearer mock"), 5000L, CancellationToken.NONE);
                assertThrows(WebAutoException.class,
                        () -> backend.setExtraHeaders(Map.of("Bad", "line\r\ninject"), 5000L, CancellationToken.NONE));

                // Dialog policy + event capture + history
                backend.setDialogPolicy("accept", "prompt-val", true);
                server.emitToActive("""
                        {"method":"Page.javascriptDialogOpening","params":{"type":"prompt","message":"Enter code","defaultPrompt":"0"}}
                        """);
                long dlDlg = System.currentTimeMillis() + 3000L;
                while ((backend.getDialogsJson().isEmpty()
                        || receivedPayloads.stream().noneMatch(p -> p.contains("Page.handleJavaScriptDialog") && p.contains("prompt-val")))
                        && (System.currentTimeMillis() < dlDlg)) {
                    Thread.sleep(20L);
                }
                assertEquals("prompt-val",
                        backend.getDialogsJson().get(0).getAsJsonObject().get("promptText").getAsString());

                // WaitForResponse with body
                Thread emitNet = new Thread(() -> {
                    try {
                        Thread.sleep(40L);
                        server.emitToActive("""
                                {"method":"Network.requestWillBeSent","params":{"requestId":"r-9","request":{"url":"https://example.local/api/items","method":"POST"}}}
                                """);
                        server.emitToActive("""
                                {"method":"Network.responseReceived","params":{"requestId":"r-9","response":{"url":"https://example.local/api/items","status":201,"statusText":"Created","mimeType":"application/json","headers":{"X-Id":"9"}}}}
                                """);
                        server.emitToActive("""
                                {"method":"Network.loadingFinished","params":{"requestId":"r-9"}}
                                """);
                    } catch (Exception ignored) {
                    }
                });
                emitNet.start();
                JsonObject waitRespCond = new JsonObject();
                waitRespCond.addProperty("urlContains", "/api/items");
                waitRespCond.addProperty("status", 201);
                waitRespCond.addProperty("includeBody", true);
                JsonObject respObj = backend.waitForResponse(waitRespCond, 5000L, CancellationToken.NONE);
                assertEquals(201, respObj.get("status").getAsInt());
                assertEquals("POST", respObj.get("method").getAsString());
                assertEquals("{\"items\":[1,2]}", respObj.get("body").getAsString());
                assertTrue(backend.supportsNetworkIdleTracking());
                assertEquals(0, backend.inFlightRequestCount());

                // WaitForDownload
                Path downloadedFile = dlDir.resolve("report.pdf");
                Files.writeString(downloadedFile, "PDFDATA");
                Thread emitDl = new Thread(() -> {
                    try {
                        Thread.sleep(40L);
                        server.emitToActive("""
                                {"method":"Browser.downloadWillBegin","params":{"guid":"dl-1","url":"https://example.local/report.pdf","suggestedFilename":"report.pdf"}}
                                """);
                        server.emitToActive("""
                                {"method":"Browser.downloadProgress","params":{"guid":"dl-1","state":"completed","totalBytes":7,"receivedBytes":7}}
                                """);
                    } catch (Exception ignored) {
                    }
                });
                emitDl.start();
                JsonObject dlOpt = new JsonObject();
                dlOpt.addProperty("filenameContains", "report");
                JsonObject dlRes = backend.waitForDownload(dlOpt, 5000L, CancellationToken.NONE);
                assertEquals("report.pdf", dlRes.get("filename").getAsString());
                assertEquals(downloadedFile.toString(), dlRes.get("path").getAsString());

                // Multi-tab lifecycle (list, new, switch, close)
                JsonArray initialTabs = backend.listTabs(5000L, CancellationToken.NONE);
                assertEquals(1, initialTabs.size());
                JsonObject createdTab = backend.newTab("https://example.local/second", true, 5000L, CancellationToken.NONE);
                String tab2Id = createdTab.get("tabId").getAsString();
                assertEquals(2, backend.listTabs(5000L, CancellationToken.NONE).size());
                backend.switchTab("1", 5000L, CancellationToken.NONE);
                JsonObject closedTab = backend.closeTab(tab2Id, 5000L, CancellationToken.NONE);
                assertEquals(tab2Id, closedTab.get("closedTabId").getAsString());
                assertThrows(WebAutoException.class,
                        () -> backend.closeTab("1", 5000L, CancellationToken.NONE));
            }

            assertTrue(receivedMethods.contains("Browser.setDownloadBehavior"));
            assertTrue(receivedMethods.contains("Network.setCookies"));
            assertTrue(receivedMethods.contains("Network.deleteCookies"));
            assertTrue(receivedMethods.contains("Network.setExtraHTTPHeaders"));
            assertTrue(receivedMethods.contains("Input.insertText"));
            assertTrue(receivedMethods.contains("Page.printToPDF"));
            assertTrue(receivedMethods.contains("Target.createTarget"));
            assertTrue(receivedMethods.contains("Target.activateTarget"));
            assertTrue(receivedMethods.contains("Target.closeTarget"));
            assertTrue(receivedPayloads.stream().anyMatch(p -> p.contains("\"windowsVirtualKeyCode\":116")));
            assertTrue(receivedPayloads.stream().anyMatch(p -> p.contains("\"button\":\"right\"")));
            assertTrue(receivedPayloads.stream().anyMatch(p -> p.contains("\"clip\"")));
        }
    }

    private static final class MockCdpServer implements AutoCloseable {

        private final ServerSocket server_;
        private final Thread acceptThread_;
        private final List<String> receivedMethods_;
        private final List<String> receivedPayloads_;
        private final String screenshotB64_;
        private final List<OutputStream> activeOuts_ = new CopyOnWriteArrayList<>();
        private final List<JsonObject> targets_ = new ArrayList<>();
        private int nextTargetSeq_ = 2;
        private volatile boolean closed_;
        private volatile String currentUrl_ = "about:blank";

        MockCdpServer(List<String> receivedMethods, String screenshotB64) throws IOException {
            this(receivedMethods, new CopyOnWriteArrayList<>(), screenshotB64);
        }

        MockCdpServer(List<String> receivedMethods, List<String> receivedPayloads, String screenshotB64)
                throws IOException {
            receivedMethods_ = receivedMethods;
            receivedPayloads_ = receivedPayloads;
            screenshotB64_ = screenshotB64;
            JsonObject t1 = new JsonObject();
            t1.addProperty("targetId", "1");
            t1.addProperty("type", "page");
            t1.addProperty("url", "about:blank");
            t1.addProperty("title", "Mock Title");
            targets_.add(t1);
            server_ = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            acceptThread_ = new Thread(this::acceptLoop, "mock-cdp-server");
            acceptThread_.setDaemon(true);
            acceptThread_.start();
        }

        void emitToActive(String jsonText) {
            for (OutputStream os : activeOuts_) {
                try {
                    synchronized (os) {
                        sendUnmaskedText(os, jsonText);
                    }
                } catch (IOException ignored) {
                }
            }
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
            OutputStream out = null;
            try (sock) {
                InputStream in = sock.getInputStream();
                out = sock.getOutputStream();
                String headerBlock = readHttpHeaders(in);
                if (headerBlock == null) {
                    return;
                }
                String firstLine = headerBlock.split("\r\n")[0];
                if (firstLine.contains("/json/list")) {
                    JsonArray listArr = new JsonArray();
                    synchronized (targets_) {
                        for (JsonObject t : targets_) {
                            String id = JsonUtil.optString(t, "targetId", "1");
                            JsonObject item = new JsonObject();
                            item.addProperty("id", id);
                            item.addProperty("type", "page");
                            item.addProperty("webSocketDebuggerUrl", "ws://127.0.0.1:" + port() + "/devtools/page/" + id);
                            listArr.add(item);
                        }
                    }
                    byte[] body = JsonUtil.GSON_COMPACT.toJson(listArr).getBytes(StandardCharsets.UTF_8);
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
                activeOuts_.add(out);

                while (!closed_) {
                    String msgText = readClientTextFrame(in);
                    if (msgText == null) {
                        return;
                    }
                    receivedPayloads_.add(msgText);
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
                    } else if ("Page.printToPDF".equals(method)) {
                        result.addProperty("data", Base64.getEncoder().encodeToString(
                                "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII)));
                    } else if ("Network.getCookies".equals(method)) {
                        JsonObject cookie = new JsonObject();
                        cookie.addProperty("name", "sid");
                        cookie.addProperty("value", "xyz");
                        JsonArray arr = new JsonArray();
                        arr.add(cookie);
                        result.add("cookies", arr);
                    } else if ("Network.setCookies".equals(method)) {
                        result.addProperty("success", true);
                    } else if ("Network.getResponseBody".equals(method)) {
                        result.addProperty("body", "{\"items\":[1,2]}");
                        result.addProperty("base64Encoded", false);
                    } else if ("Target.getTargets".equals(method)) {
                        JsonArray arr = new JsonArray();
                        synchronized (targets_) {
                            for (JsonObject t : targets_) {
                                arr.add(t.deepCopy());
                            }
                        }
                        result.add("targetInfos", arr);
                    } else if ("Target.createTarget".equals(method)) {
                        String newId = String.valueOf(nextTargetSeq_++);
                        synchronized (targets_) {
                            JsonObject t = new JsonObject();
                            t.addProperty("targetId", newId);
                            t.addProperty("type", "page");
                            t.addProperty("url", JsonUtil.optString(params, "url", "about:blank"));
                            t.addProperty("title", "Tab " + newId);
                            targets_.add(t);
                        }
                        result.addProperty("targetId", newId);
                    } else if ("Target.closeTarget".equals(method)) {
                        String cid = JsonUtil.optString(params, "targetId", "");
                        synchronized (targets_) {
                            targets_.removeIf(t -> cid.equals(JsonUtil.optString(t, "targetId")));
                        }
                        result.addProperty("success", true);
                    }

                    JsonObject resp = new JsonObject();
                    resp.addProperty("id", id);
                    resp.add("result", result);
                    String payload = JsonUtil.GSON_COMPACT.toJson(resp);
                    synchronized (out) {
                        if (sendMultiFrame && (payload.length() > 8)) {
                            int mid = payload.length() / 2;
                            sendFrame(out, false, 0x1, payload.substring(0, mid));
                            sendFrame(out, true, 0x0, payload.substring(mid));
                        } else {
                            sendUnmaskedText(out, payload);
                        }
                    }

                    if (emitLoadEvent) {
                        JsonObject ev = new JsonObject();
                        ev.addProperty("method", "Page.loadEventFired");
                        ev.add("params", new JsonObject());
                        synchronized (out) {
                            sendUnmaskedText(out, JsonUtil.GSON_COMPACT.toJson(ev));
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (out != null) {
                    activeOuts_.remove(out);
                }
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

    @Test
    void resolveDownloadedFileRejectsPathTraversalFallbacks(@TempDir Path dir) {
        Path norm = dir.toAbsolutePath().normalize();
        for (String bad : List.of("../escape.txt", "/etc/passwd", "C:\\evil.txt", "sub/../../escape.txt", "..")) {
            CdpBackend.DownloadEntry e1 = new CdpBackend.DownloadEntry(bad);
            e1.suggestedFilename = bad;
            Path resolved = CdpBackend.resolveDownloadedFile(norm, e1);
            assertTrue(resolved.startsWith(norm), "Escaped dir for " + bad + ": " + resolved);
            assertEquals(norm.resolve("download.bin"), resolved);
        }
        CdpBackend.DownloadEntry safeGuid = new CdpBackend.DownloadEntry("safe-id");
        safeGuid.suggestedFilename = "../evil.txt";
        assertEquals(norm.resolve("safe-id"), CdpBackend.resolveDownloadedFile(norm, safeGuid));
    }
}
