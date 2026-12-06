package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.concurrent.Worker.State;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkflowEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void validateRejectsInvalidAndCountsNestedSteps() {
        WebAuto webAuto = new WebAuto(json -> {
        }, (cfg, pol, t, c) -> new FakeBackend(cfg));
        try {
            JsonObject bad = JsonUtil.tryParseObject(webAuto.workflow().validate("{}"));
            assertFalse(bad.get("valid").getAsBoolean());
            assertTrue(bad.getAsJsonArray("errors").size() > 0);

            JsonObject unknown = JsonUtil.tryParseObject(webAuto.workflow().validate("""
                    {"steps":[{"action":"bogus"}]}
                    """));
            assertFalse(unknown.get("valid").getAsBoolean());

            JsonObject valid = JsonUtil.tryParseObject(webAuto.workflow().validate("""
                    {
                      "name": "valid",
                      "steps": [
                        { "action": "navigate", "url": "https://example.com" },
                        {
                          "action": "if",
                          "condition": { "var": "flag" },
                          "then": [ { "action": "click", "target": "#ok" } ],
                          "else": [ { "action": "click", "target": "#cancel" } ]
                        },
                        {
                          "action": "forEach",
                          "items": ["a", "b"],
                          "steps": [ { "action": "type", "target": "#q", "text": "{{item}}" } ]
                        }
                      ]
                    }
                    """));
            assertTrue(valid.get("valid").getAsBoolean());
            assertEquals(6, valid.get("stepCount").getAsInt());
        } finally {
            webAuto.close();
        }
    }

    @Test
    void businessWorkflowTemplatesRetryBranchForEachConfirmAndSandboxRunFileWork() throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        List<String> recordedClicks = new ArrayList<>();
        AtomicInteger transientFailsRemaining = new AtomicInteger(1);

        BrowserSessionManager.BackendFactory fakeFactory = (cfg, pol, t, c) -> {
            FakeBackend fb = new FakeBackend(cfg);
            fb.recordedClicks_ = recordedClicks;
            fb.transientFailsRemaining_ = transientFailsRemaining;
            return fb;
        };

        WebAuto webAuto = new WebAuto(events::add, fakeFactory);
        webAuto.initialize(new HostStub(tempDir));
        try {
            String createTask = webAuto.sessions().create("{\"engine\":\"cdp\",\"id\":\"wf\"}");
            JsonObject createDone = awaitTaskEvent(webAuto, events, createTask, "done");
            assertEquals("wf", createDone.getAsJsonObject("result").get("sessionId").getAsString());

            // 1. Run full workflow: template + retry + extract + assert + if + forEach + confirm (approved)
            String workflowJson = """
                    {
                      "name": "order-sync",
                      "vars": {
                        "targetUrl": "https://intranet.local/orders",
                        "batchItems": ["ORD-1", "ORD-2"]
                      },
                      "steps": [
                        { "action": "navigate", "url": "{{targetUrl}}" },
                        { "action": "type", "target": "#search", "text": "PENDING", "retries": 1, "retryDelayMs": 10 },
                        { "action": "extract", "selector": "#order-status", "saveAs": "statusText" },
                        { "action": "assert", "var": "statusText", "equals": "READY" },
                        {
                          "action": "if",
                          "condition": { "var": "statusText", "equals": "READY" },
                          "then": [ { "action": "click", "target": "#start-batch" } ],
                          "else": [ { "action": "click", "target": "#abort" } ]
                        },
                        {
                          "action": "forEach",
                          "items": "batchItems",
                          "as": "orderId",
                          "steps": [
                            { "action": "click", "target": "#item-{{orderId}}" }
                          ]
                        },
                        { "action": "confirm", "message": "Commit order batch?" },
                        { "action": "click", "target": "#commit-btn" }
                      ]
                    }
                    """;

            CountDownLatch confirmLatch = new CountDownLatch(1);
            Thread autoConfirmer = new Thread(() -> {
                long deadline = System.currentTimeMillis() + 5000L;
                while (System.currentTimeMillis() < deadline) {
                    for (String evStr : events) {
                        JsonObject ev = JsonUtil.tryParseObject(evStr);
                        if ((ev != null) && "confirm_required".equals(JsonUtil.optString(ev, "event"))) {
                            String cid = JsonUtil.optString(ev, "confirmId");
                            assertTrue(webAuto.tasks().confirm(cid, true));
                            confirmLatch.countDown();
                            return;
                        }
                    }
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ex) {
                        return;
                    }
                }
            });
            autoConfirmer.setDaemon(true);
            autoConfirmer.start();

            String wfTask = webAuto.workflow().run("wf", workflowJson, null);
            JsonObject wfDone = awaitTaskEvent(webAuto, events, wfTask, "done");
            assertTrue(confirmLatch.await(3, TimeUnit.SECONDS));

            JsonObject result = wfDone.getAsJsonObject("result");
            assertTrue(result.get("ok").getAsBoolean());
            assertEquals("READY", result.getAsJsonObject("extracted").get("statusText").getAsString());
            assertEquals(List.of("#start-batch", "#item-ORD-1", "#item-ORD-2", "#commit-btn"), recordedClicks);

            // 2. Denied confirmation aborts cleanly with error event
            events.clear();
            String denyTask = webAuto.workflow().run("wf", """
                    {"steps":[{"action":"confirm","message":"Danger!"},{"action":"click","target":"#never"}]}
                    """, null);
            awaitConfirmAndResolve(webAuto, events, false);
            JsonObject denyErr = awaitTaskEvent(webAuto, events, denyTask, "error");
            assertEquals("confirm_denied", denyErr.getAsJsonObject("error").get("code").getAsString());

            // 3. runFile inside sandbox succeeds, traversal outside sandbox is blocked
            Path wfFile = tempDir.resolve("job.json");
            Files.writeString(wfFile, "{\"steps\":[{\"action\":\"setVar\",\"name\":\"k\",\"value\":\"v\"}]}");
            events.clear();
            String fileTask = webAuto.workflow().runFile("wf", "job.json", null);
            assertNotNull(fileTask);
            JsonObject fileDone = awaitTaskEvent(webAuto, events, fileTask, "done");
            assertEquals("v", fileDone.getAsJsonObject("result").getAsJsonObject("vars").get("k").getAsString());

            assertNull(webAuto.workflow().runFile("wf", "../outside.json", null));
            assertNotNull(webAuto.lastError());

            // 4. forEach restores prior variable value and index variable after loop
            events.clear();
            String loopTask = webAuto.workflow().run("wf", """
                    {
                      "vars": { "item": "outer", "batch": ["x", "y"] },
                      "steps": [
                        { "action": "forEach", "items": "batch", "as": "item", "steps": [
                          { "action": "click", "target": "#{{item}}" }
                        ]}
                      ]
                    }
                    """, null);
            JsonObject loopDone = awaitTaskEvent(webAuto, events, loopTask, "done");
            JsonObject varsAfter = loopDone.getAsJsonObject("result").getAsJsonObject("vars");
            assertEquals("outer", varsAfter.get("item").getAsString());
            assertFalse(varsAfter.has("itemIndex"));

            // 5. extract table schema succeeds and confirmKeywords triggers on select and eval
            events.clear();
            String tableTask = webAuto.workflow().run("wf", """
                    {"steps":[{"action":"extract","table":"#orders","saveAs":"tbl"}]}
                    """, null);
            JsonObject tableDone = awaitTaskEvent(webAuto, events, tableTask, "done");
            assertEquals("READY", tableDone.getAsJsonObject("result")
                    .getAsJsonObject("extracted").get("tbl").getAsString());

            webAuto.policy().set("{\"confirmKeywords\":[\"destroy\"]}");
            events.clear();
            String selDenyTask = webAuto.workflow().run("wf", """
                    {"steps":[{"action":"select","target":"#mode","value":"destroy"}]}
                    """, null);
            awaitConfirmAndResolve(webAuto, events, false);
            JsonObject selErr = awaitTaskEvent(webAuto, events, selDenyTask, "error");
            assertEquals("confirm_denied", selErr.getAsJsonObject("error").get("code").getAsString());

            events.clear();
            String evalDenyTask = webAuto.workflow().run("wf", """
                    {"steps":[{"action":"eval","script":"destroyAll()"}]}
                    """, null);
            awaitConfirmAndResolve(webAuto, events, false);
            JsonObject evalErr = awaitTaskEvent(webAuto, events, evalDenyTask, "error");
            assertEquals("confirm_denied", evalErr.getAsJsonObject("error").get("code").getAsString());
        } finally {
            webAuto.close();
        }
    }

    private static void awaitConfirmAndResolve(WebAuto webAuto, List<String> events, boolean approve)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            for (String evStr : events) {
                JsonObject ev = JsonUtil.tryParseObject(evStr);
                if ((ev != null) && "confirm_required".equals(JsonUtil.optString(ev, "event"))) {
                    webAuto.tasks().confirm(JsonUtil.optString(ev, "confirmId"), approve);
                    return;
                }
            }
            Thread.sleep(15L);
        }
        throw new AssertionError("Timed out waiting for confirm_required");
    }

    static JsonObject awaitTaskEvent(WebAuto webAuto, List<String> events, String taskId, String expectedEvent)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline) {
            for (String evStr : events) {
                JsonObject ev = JsonUtil.tryParseObject(evStr);
                if (ev == null) {
                    continue;
                }
                String evName = JsonUtil.optString(ev, "event");
                String evTask = JsonUtil.optString(ev, "taskId");
                if (taskId.equals(evTask) && ("done".equals(evName) || "error".equals(evName)
                        || "cancelled".equals(evName))) {
                    assertEquals(expectedEvent, evName, "Unexpected terminal event: " + evStr);
                    return ev;
                }
            }
            Thread.sleep(15L);
        }
        throw new AssertionError("Timed out waiting for task " + taskId + " -> " + expectedEvent
                + ", status=" + webAuto.tasks().status(taskId));
    }

    static final class FakeBackend implements BrowserBackend {

        private final SessionConfig config_;
        private String url_ = "about:blank";
        private String title_ = "Initial";
        String snapshotText_ = "Orders READY";
        List<String> recordedClicks_ = new ArrayList<>();
        AtomicInteger transientFailsRemaining_ = new AtomicInteger(0);

        FakeBackend(SessionConfig config) {
            config_ = config;
        }

        @Override
        public String engine() {
            return config_.engine();
        }

        @Override
        public String sessionId() {
            return config_.sessionId();
        }

        @Override
        public boolean visible() {
            return config_.visible();
        }

        @Override
        public void navigate(String url, long timeoutMs, CancellationToken cancel) {
            cancel.checkCancelled();
            url_ = url;
            title_ = "Page " + url;
        }

        @Override
        public void back(long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public void forward(long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public void reload(long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public PageInfo pageInfo(long timeoutMs, CancellationToken cancel) {
            return new PageInfo(url_, title_, "complete");
        }

        @Override
        public JsonObject evaluateJson(String script, long timeoutMs, CancellationToken cancel) {
            cancel.checkCancelled();
            if (script.contains("elementCount: items.length")) {
                // snapshot
                JsonObject snap = new JsonObject();
                snap.addProperty("url", url_);
                snap.addProperty("title", title_);
                snap.addProperty("readyState", "complete");
                snap.addProperty("elementCount", 2);
                snap.add("elements", new JsonArray());
                snap.addProperty("text", snapshotText_);
                return snap;
            }
            if (script.contains("SCHEMA")) {
                // extract
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.add("value", new JsonPrimitive("READY"));
                return res;
            }
            if (script.contains("CLEAR")) {
                // type
                if (transientFailsRemaining_.getAndDecrement() > 0) {
                    JsonObject err = new JsonObject();
                    err.addProperty("ok", false);
                    err.addProperty("error", "not_found");
                    return err;
                }
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                return res;
            }
            if (script.contains("DO_CLICK")) {
                // click
                int start = script.indexOf("var TARGET = ");
                String extracted = "";
                if (start >= 0) {
                    int lineEnd = script.indexOf(";\n", start);
                    String rawLiteral = script.substring(start + "var TARGET = ".length(), lineEnd);
                    extracted = JsonUtil.parseElementQuietly(rawLiteral).getAsString();
                }
                recordedClicks_.add(extracted);
                JsonObject rect = new JsonObject();
                rect.addProperty("x", 10);
                rect.addProperty("y", 20);
                rect.addProperty("w", 50);
                rect.addProperty("h", 20);
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.add("rect", rect);
                return res;
            }
            JsonObject res = new JsonObject();
            res.addProperty("ok", true);
            res.addProperty("matched", true);
            return res;
        }

        @Override
        public byte[] captureScreenshotPng(boolean fullPage, long timeoutMs, CancellationToken cancel) {
            return new byte[] { 1, 2, 3 };
        }

        @Override
        public void setViewport(int width, int height, long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public JsonArray getCookiesJson(long timeoutMs, CancellationToken cancel) {
            return new JsonArray();
        }

        @Override
        public void clearCookies(long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public void show() {
        }

        @Override
        public void hide() {
        }

        @Override
        public void applyTheme(String theme) {
        }

        @Override
        public void updateLocale(Locale locale) {
        }

        @Override
        public void close() {
        }
    }

    private static final class HostStub implements WebViewerPlugin {

        private final Path webPath_;

        private HostStub(Path webPath) {
            webPath_ = webPath;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "webauto";
        }

        @Override
        public void state(State state) {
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
            return webPath_;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
        }

        @Override
        public void write(String name, String msg, boolean err) {
        }
    }
}
