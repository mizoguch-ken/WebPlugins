package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
                        },
                        {
                          "action": "while",
                          "condition": { "var": "more" },
                          "steps": [ { "action": "log", "message": "loop" } ]
                        },
                        {
                          "action": "try",
                          "try": [ { "action": "hover", "target": "#menu" } ],
                          "catch": [ { "action": "log", "message": "recovered" } ],
                          "finally": [ { "action": "clear", "target": "#tmp" } ]
                        }
                      ]
                    }
                    """));
            assertTrue(valid.get("valid").getAsBoolean());
            assertEquals(12, valid.get("stepCount").getAsInt());

            JsonObject invalidTry = JsonUtil.tryParseObject(webAuto.workflow().validate("""
                    {"steps":[{"action":"try"}]}
                    """));
            assertFalse(invalidTry.get("valid").getAsBoolean());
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
            assertFalse(varsAfter.has("index"));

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

    @Test
    void dataCodecWhileTrySubWorkflowAssertionsAndNewActionsWork() throws Exception {
        // 1. Direct WorkflowDataCodec RFC-4180 CSV + BOM + append header alignment
        Path csvPath = tempDir.resolve("data").resolve("items.csv");
        JsonArray batch1 = new JsonArray();
        JsonObject r1 = new JsonObject();
        r1.addProperty("id", "A1");
        r1.addProperty("note", "hello, \"world\"\nline2");
        batch1.add(r1);
        WorkflowDataCodec.writeData(csvPath, batch1, "csv", false, true);

        byte[] rawCsv = Files.readAllBytes(csvPath);
        assertEquals((byte) 0xEF, rawCsv[0]);
        assertEquals((byte) 0xBB, rawCsv[1]);
        assertEquals((byte) 0xBF, rawCsv[2]);

        JsonArray batch2 = new JsonArray();
        JsonObject r2 = new JsonObject();
        r2.addProperty("note", "second");
        r2.addProperty("id", "A2");
        batch2.add(r2);
        WorkflowDataCodec.writeData(csvPath, batch2, "csv", true, true);

        JsonArray readBack = WorkflowDataCodec.readData(csvPath, "csv", true).getAsJsonArray();
        assertEquals(2, readBack.size());
        assertEquals("A1", readBack.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("hello, \"world\"\nline2", readBack.get(0).getAsJsonObject().get("note").getAsString());
        assertEquals("A2", readBack.get(1).getAsJsonObject().get("id").getAsString());
        assertEquals("second", readBack.get(1).getAsJsonObject().get("note").getAsString());

        List<String> events = new CopyOnWriteArrayList<>();
        FakeBackend fake = new FakeBackend(new BrowserBackend.SessionConfig(
                "cdp", "ext", false, 1280, 800, null, null, null, true, null));
        WebAuto webAuto = new WebAuto(events::add, (cfg, pol, t, c) -> fake);
        webAuto.initialize(new HostStub(tempDir));
        try {
            String sessTask = webAuto.sessions().create("{\"engine\":\"cdp\",\"id\":\"ext\"}");
            awaitTaskEvent(webAuto, events, sessTask, "done");

            // Write sub-workflow inside sandbox
            Path subFile = tempDir.resolve("sub").resolve("helper.json");
            Files.createDirectories(subFile.getParent());
            Files.writeString(subFile, """
                    {
                      "name": "helper",
                      "vars": { "prefix": "SUB" },
                      "steps": [
                        { "action": "extract", "target": "#item", "saveAs": "subVal" },
                        { "action": "log", "message": "fromSub:{{subVal}}:{{actor}}" }
                      ]
                    }
                    """);

            events.clear();
            String flowTask = webAuto.workflow().run("ext", """
                    {
                      "name": "full-flow",
                      "vars": { "stepNum": 0, "limit": 2, "items": [] },
                      "steps": [
                        {
                          "action": "while",
                          "condition": { "var": "stepNum", "lt": 2 },
                          "steps": [
                            { "action": "appendVar", "name": "items", "value": { "idx": "{{whileIndex}}", "label": "ok, {{stepNum}}" } },
                            { "action": "setVar", "name": "stepNum", "value": 2 }
                          ]
                        },
                        { "action": "assert", "var": "items", "length": 1, "minLength": 1, "maxLength": 2 },
                        { "action": "assert", "var": "stepNum", "equals": 2, "notEquals": 9, "gte": 2, "lte": 2, "gt": 1, "lt": 5, "in": [1, 2, 3] },
                        { "action": "assert", "var": "missingFlag", "not": true },
                        { "action": "writeData", "path": "out/result.csv", "var": "items" },
                        { "action": "readData", "path": "out/result.csv", "saveAs": "loadedCsv" },
                        { "action": "assert", "var": "loadedCsv.0.idx", "regex": "^\\\\d+$", "notContains": "bad" },
                        {
                          "action": "try",
                          "try": [ { "action": "assert", "var": "stepNum", "equals": 999, "message": "boom" } ],
                          "catch": [ { "action": "setVar", "name": "caughtOk", "value": true } ],
                          "finally": [ { "action": "setVar", "name": "finallyRan", "value": true } ]
                        },
                        { "action": "call", "path": "sub/helper.json", "vars": { "actor": "bob" }, "saveAs": "subOut" },
                        { "action": "hover", "target": "#menu" },
                        { "action": "doubleClick", "target": "#row1" },
                        { "action": "rightClick", "target": "#row1" },
                        { "action": "dragAndDrop", "source": "#card", "target": "#bin" },
                        { "action": "focus", "target": "#q" },
                        { "action": "clear", "target": "#q" },
                        { "action": "switchFrame", "target": "#subframe" },
                        { "action": "frames", "saveAs": "frameList" },
                        { "action": "switchFrame", "target": "main" },
                        { "action": "setCookies", "cookies": [{ "name": "auth", "value": "tok1", "url": "https://portal.example" }] },
                        { "action": "deleteCookie", "name": "auth", "url": "https://portal.example" },
                        { "action": "setStorage", "type": "local", "entries": { "k": "v" } },
                        { "action": "getStorage", "type": "local", "saveAs": "st" },
                        { "action": "clearStorage", "type": "local" },
                        { "action": "exportState", "savePath": "state/saved.json", "saveAs": "exportedState" },
                        { "action": "importState", "path": "state/saved.json" },
                        { "action": "dialog", "dialogAction": "accept", "promptText": "yes", "once": true },
                        { "action": "dialogs", "saveAs": "dlgHist" },
                        { "action": "setHeaders", "headers": { "X-Trace": "t-123" } },
                        { "action": "waitForResponse", "urlContains": "/api/ok", "saveAs": "apiResp" },
                        { "action": "printToPdf", "savePath": "out/page.pdf", "landscape": true },
                        { "action": "setDownloadDir", "path": "downloads" },
                        { "action": "waitForDownload", "filenameContains": "report", "saveAs": "dl" },
                        { "action": "newTab", "url": "https://tab2.example", "switch": true, "saveAs": "tab2" },
                        { "action": "tabs", "saveAs": "allTabs" },
                        { "action": "switchTab", "index": 0 },
                        { "action": "closeTab", "tabId": "tab-2" }
                      ]
                    }
                    """, null);
            JsonObject doneEv = awaitTaskEvent(webAuto, events, flowTask, "done");
            JsonObject res = doneEv.getAsJsonObject("result");
            assertTrue(res.get("ok").getAsBoolean());
            assertTrue(res.getAsJsonObject("vars").get("caughtOk").getAsBoolean());
            assertTrue(res.getAsJsonObject("vars").get("finallyRan").getAsBoolean());
            assertEquals("READY", res.getAsJsonObject("extracted").getAsJsonObject("subOut")
                    .get("subVal").getAsString());
            assertTrue(Files.isRegularFile(tempDir.resolve("out").resolve("page.pdf")));
            assertTrue(Files.isRegularFile(tempDir.resolve("state").resolve("saved.json")));
            assertTrue(events.stream().anyMatch(e -> e.contains("\"event\":\"log\"") && e.contains("fromSub:READY:bob")));
            assertTrue(fake.ops_.contains("hover:#menu"));
            assertTrue(fake.ops_.contains("click:right:1"));
            assertTrue(fake.ops_.contains("click:left:2"));
            assertTrue(fake.ops_.contains("drag:5"));
            assertTrue(fake.ops_.contains("headers:1"));
            assertTrue(fake.ops_.contains("switchTab:tab-1"));
            assertTrue(fake.ops_.contains("closeTab:tab-2"));

            // try MUST NOT catch policy errors
            events.clear();
            webAuto.policy().set("{\"blockedHosts\":[\"forbidden.example\"]}");
            String policyTryTask = webAuto.workflow().run("ext", """
                    {
                      "steps": [
                        {
                          "action": "try",
                          "try": [ { "action": "navigate", "url": "https://forbidden.example/" } ],
                          "catch": [ { "action": "setVar", "name": "swallowed", "value": true } ]
                        }
                      ]
                    }
                    """, null);
            JsonObject policyErr = awaitTaskEvent(webAuto, events, policyTryTask, "error");
            assertEquals("policy", policyErr.getAsJsonObject("error").get("code").getAsString());

            // Sub-workflow nesting depth guard
            Path recFile = tempDir.resolve("sub").resolve("recurse.json");
            Files.writeString(recFile, "{\"steps\":[{\"action\":\"call\",\"path\":\"sub/recurse.json\"}]}");
            events.clear();
            String depthTask = webAuto.workflow().run("ext", """
                    {"steps":[{"action":"call","path":"sub/recurse.json"}]}
                    """, null);
            JsonObject depthErr = awaitTaskEvent(webAuto, events, depthTask, "error");
            assertEquals("limit", depthErr.getAsJsonObject("error").get("code").getAsString());
        } finally {
            webAuto.close();
        }
    }

    @Test
    void nativeMouseCdpOrchestrationHandlesAriaCheckAndCustomCombobox() throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        List<String> clickCalls = new ArrayList<>();
        AtomicInteger customPollStep = new AtomicInteger(0);

        BrowserSessionManager.BackendFactory cdpMockFactory = (cfg, pol, t, c) -> new FakeBackend(cfg) {
            @Override
            public void clickPoint(
                    double x, double y, String button, int clickCount, int modifiers, long timeoutMs, CancellationToken cancel) {
                clickCalls.add(Math.round(x) + "," + Math.round(y));
            }

            @Override
            public JsonObject evaluateJson(String script, long timeoutMs, CancellationToken cancel) {
                if (script.contains("APPLY_CLICK")) {
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("checked", false);
                    out.addProperty("kind", "aria");
                    out.addProperty("role", "switch");
                    out.addProperty("needsClick", true);
                    JsonObject r = new JsonObject();
                    r.addProperty("x", 40);
                    r.addProperty("y", 20);
                    r.addProperty("w", 30);
                    r.addProperty("h", 16);
                    out.add("rect", r);
                    return out;
                }
                if (script.contains("__waReadChecked(ctx.doc, ctrl)")) {
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("checked", true);
                    return out;
                }
                if (script.contains("__waClassifyCustomSelect")) {
                    if (script.contains("APPLY_OPT_CLICK")) {
                        JsonObject out = new JsonObject();
                        out.addProperty("ok", true);
                        if (customPollStep.getAndIncrement() == 0) {
                            out.addProperty("status", "not_ready");
                            out.addProperty("optionCount", 0);
                            out.addProperty("hasSearchInput", false);
                        } else {
                            out.addProperty("status", "need_click");
                            out.addProperty("value", "b");
                            out.addProperty("text", "Beta");
                            JsonObject r = new JsonObject();
                            r.addProperty("x", 100);
                            r.addProperty("y", 80);
                            r.addProperty("w", 120);
                            r.addProperty("h", 24);
                            out.add("rect", r);
                        }
                        return out;
                    }
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("mode", "custom");
                    out.addProperty("kind", "combobox");
                    out.addProperty("isOpen", false);
                    out.addProperty("isInput", false);
                    out.addProperty("isMulti", false);
                    JsonObject r = new JsonObject();
                    r.addProperty("x", 100);
                    r.addProperty("y", 30);
                    r.addProperty("w", 120);
                    r.addProperty("h", 28);
                    out.add("rect", r);
                    return out;
                }
                return super.evaluateJson(script, timeoutMs, cancel);
            }
        };

        WebAuto webAuto = new WebAuto(events::add, cdpMockFactory);
        webAuto.initialize(new HostStub(tempDir));
        try {
            String createTask = webAuto.sessions().create("{\"engine\":\"cdp\",\"id\":\"cdp_aria\"}");
            awaitTaskEvent(webAuto, events, createTask, "done");

            String chkTask = webAuto.page().check("cdp_aria", "#ariaSwitch", true);
            JsonObject chkDone = awaitTaskEvent(webAuto, events, chkTask, "done");
            JsonObject chkRes = chkDone.getAsJsonObject("result");
            assertTrue(chkRes.get("checked").getAsBoolean());
            assertFalse(chkRes.has("needsClick"));

            String selTask = webAuto.page().select("cdp_aria", "#combo", "Beta");
            JsonObject selDone = awaitTaskEvent(webAuto, events, selTask, "done");
            JsonObject selRes = selDone.getAsJsonObject("result");
            assertEquals("custom", selRes.get("mode").getAsString());
            assertEquals("b", selRes.get("value").getAsString());
            assertEquals("Beta", selRes.get("text").getAsString());

            assertEquals(List.of("40,20", "100,30", "100,80"), clickCalls);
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

    static class FakeBackend implements BrowserBackend {

        private final SessionConfig config_;
        private String url_ = "about:blank";
        private String title_ = "Initial";
        String snapshotText_ = "Orders READY";
        List<String> recordedClicks_ = new ArrayList<>();
        List<String> ops_ = new ArrayList<>();
        AtomicInteger transientFailsRemaining_ = new AtomicInteger(0);
        private String activeTabId_ = "tab-1";
        private final List<String> tabs_ = new ArrayList<>(List.of("tab-1"));
        private final JsonArray dialogLog_ = new JsonArray();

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
            if (script.contains("DO_HOVER")) {
                String extracted = extractTargetVar(script);
                ops_.add("hover:" + extracted);
                JsonObject rect = rectObj(15, 25, 40, 20);
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.add("rect", rect);
                return res;
            }
            if (script.contains("DO_DOM")) {
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.add("from", rectObj(10, 10, 20, 20));
                res.add("to", rectObj(80, 90, 20, 20));
                return res;
            }
            if (script.contains("DO_CLICK")) {
                // click
                String extracted = extractTargetVar(script);
                recordedClicks_.add(extracted);
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.add("rect", rectObj(10, 20, 50, 20));
                return res;
            }
            if (script.contains("entries[k] = st.getItem(k)")) {
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.addProperty("type", "local");
                res.add("entries", new JsonObject());
                res.addProperty("count", 0);
                return res;
            }
            if (script.contains("sameOrigin")) {
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.addProperty("depth", 1);
                res.add("frames", new JsonArray());
                return res;
            }
            JsonObject res = new JsonObject();
            res.addProperty("ok", true);
            res.addProperty("matched", true);
            return res;
        }

        private static String extractTargetVar(String script) {
            int start = script.indexOf("var TARGET = ");
            if (start < 0) {
                return "";
            }
            int lineEnd = script.indexOf(";\n", start);
            String rawLiteral = script.substring(start + "var TARGET = ".length(), lineEnd);
            return JsonUtil.parseElementQuietly(rawLiteral).getAsString();
        }

        private static JsonObject rectObj(int x, int y, int w, int h) {
            JsonObject rect = new JsonObject();
            rect.addProperty("x", x);
            rect.addProperty("y", y);
            rect.addProperty("left", x);
            rect.addProperty("top", y);
            rect.addProperty("width", w);
            rect.addProperty("height", h);
            rect.addProperty("w", w);
            rect.addProperty("h", h);
            return rect;
        }

        @Override
        public boolean supportsNativeMouseClick() {
            return "cdp".equals(config_.engine());
        }

        @Override
        public void clickPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
            ops_.add("click:left:1");
        }

        @Override
        public void clickPoint(
                double x, double y, String button, int clickCount, int modifiers, long timeoutMs, CancellationToken cancel) {
            ops_.add("click:" + button + ":" + clickCount);
        }

        @Override
        public void hoverPoint(double x, double y, long timeoutMs, CancellationToken cancel) {
        }

        @Override
        public void dragPoints(
                double fromX, double fromY, double toX, double toY, int steps, long timeoutMs, CancellationToken cancel) {
            ops_.add("drag:" + steps);
        }

        @Override
        public void setCookies(JsonArray cookies, long timeoutMs, CancellationToken cancel) {
            ops_.add("setCookies:" + cookies.size());
        }

        @Override
        public void deleteCookie(
                String name, String url, String domain, String path, long timeoutMs, CancellationToken cancel) {
            ops_.add("deleteCookie:" + name);
        }

        @Override
        public void setDialogPolicy(String action, String promptText, boolean once) {
            JsonObject entry = new JsonObject();
            entry.addProperty("type", "policy");
            entry.addProperty("handledAction", action);
            dialogLog_.add(entry);
        }

        @Override
        public JsonArray getDialogsJson() {
            return dialogLog_.deepCopy();
        }

        @Override
        public void setExtraHeaders(Map<String, String> headers, long timeoutMs, CancellationToken cancel) {
            ops_.add("headers:" + headers.size());
        }

        @Override
        public JsonObject waitForResponse(JsonObject condition, long timeoutMs, CancellationToken cancel) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("url", "https://portal.example/api/ok");
            out.addProperty("status", 200);
            return out;
        }

        @Override
        public byte[] printToPdf(JsonObject options, long timeoutMs, CancellationToken cancel) {
            return "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        public void setDownloadDir(Path downloadDir, long timeoutMs, CancellationToken cancel) {
            ops_.add("downloadDir:" + downloadDir.getFileName());
        }

        @Override
        public JsonObject waitForDownload(JsonObject options, long timeoutMs, CancellationToken cancel) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("filename", "report.csv");
            out.addProperty("state", "completed");
            return out;
        }

        @Override
        public JsonArray listTabs(long timeoutMs, CancellationToken cancel) {
            JsonArray arr = new JsonArray();
            for (String id : tabs_) {
                JsonObject t = new JsonObject();
                t.addProperty("tabId", id);
                t.addProperty("url", url_);
                t.addProperty("title", title_);
                t.addProperty("active", id.equals(activeTabId_));
                arr.add(t);
            }
            return arr;
        }

        @Override
        public JsonObject newTab(String url, boolean switchToTab, long timeoutMs, CancellationToken cancel) {
            String nextId = "tab-" + (tabs_.size() + 1);
            tabs_.add(nextId);
            if (switchToTab) {
                activeTabId_ = nextId;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("tabId", nextId);
            out.addProperty("url", url);
            return out;
        }

        @Override
        public JsonObject switchTab(String tabId, long timeoutMs, CancellationToken cancel) {
            activeTabId_ = tabId;
            ops_.add("switchTab:" + tabId);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("tabId", tabId);
            return out;
        }

        @Override
        public JsonObject closeTab(String tabId, long timeoutMs, CancellationToken cancel) {
            tabs_.remove(tabId);
            ops_.add("closeTab:" + tabId);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("closedTabId", tabId);
            return out;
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
