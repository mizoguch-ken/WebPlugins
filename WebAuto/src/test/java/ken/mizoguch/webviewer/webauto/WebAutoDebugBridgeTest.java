package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.concurrent.Worker.State;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebAutoDebugBridge;
import ken.mizoguch.webviewer.plugin.WebViewerDebugHost;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests verifying {@link WebAuto} implementing {@link WebAutoDebugBridge}, sibling
 * plug-in DevTools handoff via {@link WebViewerDebugHost}, live {@link WebViewBackend} agent
 * attachment with strict page isolation, and {@link CdpBackend} debugger attachment over CDP.
 */
class WebAutoDebugBridgeTest {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private static void ensureFxToolkit() {
        try {
            Platform.startup(() -> {
            });
        } catch (IllegalStateException ignored) {
        }
    }

    @Test
    void liveWebViewSessionBridgeAttachmentIsolationTestingAndDevToolsHostWork(@TempDir Path tempDir)
            throws Exception {
        ensureFxToolkit();

        String html = """
                <!DOCTYPE html>
                <html>
                <head><title>Studio Bridge Fixture</title></head>
                <body>
                  <label for="userInput">Username</label>
                  <input id="userInput" name="username" type="text">
                  <label for="pwdInput">Password</label>
                  <input id="pwdInput" name="secretPass" type="password">
                  <select id="planSel" name="plan">
                    <option value="free">Free</option>
                    <option value="pro">Pro</option>
                  </select>
                  <input id="agreeChk" type="checkbox">
                  <button id="goBtn" data-testid="submit-btn"
                          onclick="document.getElementById('out').textContent='clicked:'+document.getElementById('userInput').value;">
                    Submit Order
                  </button>
                  <div id="out">initial</div>
                </body>
                </html>
                """;

        FakeDebugHost debugHost = new FakeDebugHost();
        HostStub host = new HostStub(tempDir, "dbg", debugHost);
        WebAuto webAuto = new WebAuto();
        webAuto.initialize(host);

        assertTrue(webAuto instanceof WebAutoDebugBridge);
        WebAutoDebugBridge bridge = webAuto;

        BlockingQueue<JsonObject> workflowEvents = new LinkedBlockingQueue<>();
        AutoCloseable evHandle = bridge.addWorkflowEventListener(json -> {
            JsonObject obj = JsonUtil.tryParseObject(json);
            if (obj != null) {
                workflowEvents.add(obj);
            }
        });

        try (LoopbackHttpServer http = new LoopbackHttpServer(html)) {
            JsonObject validRes = JsonUtil.tryParseObject(bridge.validateWorkflowJson("""
                    {"name":"t","steps":[{"action":"click","target":"#goBtn"}]}
                    """));
            assertTrue(validRes.get("valid").getAsBoolean());
            JsonObject badRes = JsonUtil.tryParseObject(bridge.validateWorkflowJson("{\"steps\":[]}"));
            assertFalse(badRes.get("valid").getAsBoolean());

            String createTask = bridge.createSessionAsync(JsonUtil.GSON.toJson(
                    java.util.Map.of("engine", "webview", "id", "wv_studio", "visible", false, "url", http.url())));
            assertNotNull(createTask);
            JsonObject createDone = awaitTaskEvent(workflowEvents, createTask, "done");
            assertEquals("wv_studio", createDone.getAsJsonObject("result").get("sessionId").getAsString());
            assertTrue(bridge.listSessionsJson().contains("wv_studio"));

            // 1. Sibling WebViewerDebugHost handoff from WebAuto
            assertTrue(webAuto.sessions().openDevTools("wv_studio"));
            assertEquals("wv_studio", debugHost.lastSessionId_);
            assertEquals("webauto", debugHost.lastInitialTab_);

            // 2. Live WebAuto target testing (CSS and text=)
            String cssTestTask = bridge.testTargetAsync("wv_studio", "#goBtn", true);
            JsonObject cssDone = awaitTaskEvent(workflowEvents, cssTestTask, "done");
            JsonObject cssRes = cssDone.getAsJsonObject("result");
            assertTrue(cssRes.get("found").getAsBoolean());
            assertEquals(1, cssRes.get("count").getAsInt());

            String textTestTask = bridge.testTargetAsync("wv_studio", "text=Submit Order", false);
            JsonObject textDone = awaitTaskEvent(workflowEvents, textTestTask, "done");
            JsonObject textRes = textDone.getAsJsonObject("result");
            assertTrue(textRes.get("found").getAsBoolean());
            assertEquals(1, textRes.get("count").getAsInt());

            // 3. Single-step execution with variable substitution & extraction
            String typeTask = bridge.runStepAsync(
                    "wv_studio",
                    "{\"action\":\"type\",\"target\":\"#userInput\",\"text\":\"{{actor}}\"}",
                    "{\"actor\":\"alice\"}");
            JsonObject typeDone = awaitTaskEvent(workflowEvents, typeTask, "done");
            assertTrue(typeDone.getAsJsonObject("result").get("ok").getAsBoolean());

            String clickTask = bridge.runStepAsync("wv_studio", "{\"action\":\"click\",\"target\":\"#goBtn\"}", null);
            awaitTaskEvent(workflowEvents, clickTask, "done");

            String exTask = bridge.runStepAsync(
                    "wv_studio",
                    "{\"action\":\"extract\",\"target\":\"#out\",\"saveAs\":\"status\"}",
                    null);
            JsonObject exDone = awaitTaskEvent(workflowEvents, exTask, "done");
            assertEquals("clicked:alice",
                    exDone.getAsJsonObject("result").getAsJsonObject("extracted").get("status").getAsString());

            // 4. Attach real Dbg agent.js (migrated into DecoTofu) to the isolated WebView session
            Path agentPath = resolveDbgAgentPath();
            String agentSource = Files.readString(agentPath, StandardCharsets.UTF_8);

            List<String> agentMessages = new CopyOnWriteArrayList<>();
            CountDownLatch readyLatch = new CountDownLatch(1);
            CountDownLatch cmd1Latch = new CountDownLatch(1);
            CountDownLatch cmd2Latch = new CountDownLatch(1);
            CountDownLatch recordLatch = new CountDownLatch(2);
            CountDownLatch closedLatch = new CountDownLatch(1);
            AtomicReference<String> closedSid = new AtomicReference<>();

            WebAutoDebugBridge.DebugEventListener dbgListener = new WebAutoDebugBridge.DebugEventListener() {
                @Override
                public void onAgentMessage(String kind, String json) {
                    agentMessages.add(kind + "|" + json);
                    if ("notice".equals(kind) && json.contains("\"ready\"")) {
                        readyLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"cmd-1\"")) {
                        cmd1Latch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"cmd-2\"")) {
                        cmd2Latch.countDown();
                    } else if ("record".equals(kind)) {
                        recordLatch.countDown();
                    }
                }

                @Override
                public void onPageNavigated(String url, String title) {
                }

                @Override
                public void onSessionClosed(String sessionId) {
                    closedSid.set(sessionId);
                    closedLatch.countDown();
                }
            };

            AutoCloseable attachHandle = bridge.attachDebugger("wv_studio", agentSource, dbgListener);
            assertNotNull(attachHandle);
            assertTrue(readyLatch.await(15, TimeUnit.SECONDS), "Agent ready notice arrived: " + agentMessages);

            // Command round-trip through agent
            assertTrue(bridge.dispatchAgentCommand("wv_studio", "cmd-1", "page", "{}"));
            assertTrue(bridge.dispatchAgentCommand(
                    "wv_studio", "cmd-2", "testSelector", "{\"target\":\"#goBtn\",\"highlight\":false}"));
            assertTrue(cmd1Latch.await(10, TimeUnit.SECONDS), "page cmd reply: " + agentMessages);
            assertTrue(cmd2Latch.await(10, TimeUnit.SECONDS), "testSelector cmd reply: " + agentMessages);
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("cmd-2") && m.contains("\"count\":1")));

            // Target page MUST NOT see host window.dbg, window.webauto, or temporary __dbg_bridge_init
            String isoTask = bridge.runStepAsync("wv_studio", """
                    {
                      "action": "eval",
                      "script": "(typeof window.dbg) + '|' + (typeof window.__dbg_bridge_init) + '|' + (typeof window.webauto)",
                      "saveAs": "iso"
                    }
                    """, null);
            JsonObject isoDone = awaitTaskEvent(workflowEvents, isoTask, "done");
            assertEquals("undefined|undefined|undefined",
                    isoDone.getAsJsonObject("result").getAsJsonObject("extracted").get("iso").getAsString());

            // Action recording + password redaction via real DOM events on attached WebView
            assertTrue(bridge.setSessionRecording("wv_studio", true));
            String triggerEventsTask = bridge.runStepAsync("wv_studio", """
                    {
                      "action": "eval",
                      "script": "(function(){ var p=document.getElementById('pwdInput'); p.value='TopSecret99!'; p.dispatchEvent(new Event('change',{bubbles:true})); document.getElementById('goBtn').click(); return true; })()"
                    }
                    """, null);
            awaitTaskEvent(workflowEvents, triggerEventsTask, "done");
            assertTrue(recordLatch.await(10, TimeUnit.SECONDS), "Recorded click and type: " + agentMessages);
            assertTrue(agentMessages.stream()
                            .anyMatch(m -> m.startsWith("record|") && m.contains("\"action\":\"type\"")
                                    && m.contains("{{secretPass}}")),
                    "Password must be redacted into {{secretPass}}: " + agentMessages);
            assertFalse(agentMessages.stream().anyMatch(m -> m.contains("TopSecret99!")),
                    "Plaintext password must never leave target page: " + agentMessages);
            assertTrue(agentMessages.stream()
                            .anyMatch(m -> m.startsWith("record|") && m.contains("\"action\":\"click\"")
                                    && m.contains("#goBtn")),
                    "Recorded click on #goBtn: " + agentMessages);

            // Detach cleans up cleanly; re-attaching receives onSessionClosed on session close
            attachHandle.close();
            AutoCloseable attachHandle2 = bridge.attachDebugger("wv_studio", agentSource, dbgListener);
            assertNotNull(attachHandle2);
            assertTrue(bridge.closeSession("wv_studio"));
            assertTrue(closedLatch.await(10, TimeUnit.SECONDS));
            assertEquals("wv_studio", closedSid.get());
            attachHandle2.close();
        } finally {
            evHandle.close();
            webAuto.close();
        }
    }

    @Test
    void liveWebViewFramesInteractionsStorageCookiesDialogsAndSelectorsWork(@TempDir Path tempDir)
            throws Exception {
        ensureFxToolkit();

        String mainHtml = """
                <!DOCTYPE html>
                <html>
                <head><title>Extended Fixture</title></head>
                <body>
                  <div id="hoverBox" style="width:120px;height:30px;"
                       onmouseover="this.textContent='hovered'">Hover Here</div>
                  <button id="dblBtn" ondblclick="this.textContent='dblOk'"
                          oncontextmenu="event.preventDefault(); this.textContent='ctxOk'">Actions</button>
                  <button class="dup">First</button>
                  <button class="dup">Second</button>
                  <div id="hiddenPanel" style="display:none">Hidden Secret</div>
                  <select id="multiSel" multiple size="3">
                    <option value="a">Alpha</option>
                    <option value="b">Beta</option>
                    <option value="c">Gamma</option>
                  </select>
                  <input id="typeBox" type="text" value="old">
                  <button id="promptBtn" onclick="document.getElementById('promptOut').textContent=String(prompt('Your name?','anon'))">Ask</button>
                  <div id="promptOut"></div>
                  <span id="badgeTxt">Click Span</span>
                  <div id="spanOut" onclick="this.textContent='spanClicked'">wait</div>
                  <iframe id="subFrame" name="child" src="/iframe.html" style="width:260px;height:120px;"></iframe>
                </body>
                </html>
                """;
        String iframeHtml = """
                <!DOCTYPE html>
                <html>
                <head><title>Child Frame</title></head>
                <body>
                  <input id="childInput" type="text">
                  <button id="childBtn" onclick="document.getElementById('childRes').textContent=document.getElementById('childInput').value">Inside</button>
                  <div id="childRes">empty</div>
                </body>
                </html>
                """;

        HostStub host = new HostStub(tempDir, "dbg", new FakeDebugHost());
        WebAuto webAuto = new WebAuto();
        webAuto.initialize(host);
        BlockingQueue<JsonObject> events = new LinkedBlockingQueue<>();
        AutoCloseable evHandle = webAuto.addWorkflowEventListener(json -> {
            JsonObject obj = JsonUtil.tryParseObject(json);
            if (obj != null) {
                events.add(obj);
            }
        });

        try (LoopbackHttpServer http = new LoopbackHttpServer(mainHtml, iframeHtml)) {
            String createTask = webAuto.sessions().create(JsonUtil.GSON.toJson(
                    java.util.Map.of("engine", "webview", "id", "wv_adv", "visible", false, "url", http.url())));
            awaitTaskEvent(events, createTask, "done");

            // 1. Snapshot + @eN ref targeting + >> nth disambiguation + broader text= match
            JsonObject snapRes = awaitTaskEvent(events, webAuto.page().snapshot("wv_adv", "{}"), "done")
                    .getAsJsonObject("result");
            String firstRef = null;
            for (var el : snapRes.getAsJsonArray("elements")) {
                JsonObject item = el.getAsJsonObject();
                if ("dblBtn".equals(JsonUtil.optString(item, "id"))) {
                    firstRef = "@" + JsonUtil.optString(item, "ref");
                    break;
                }
            }
            assertNotNull(firstRef);
            assertTrue(awaitTaskEvent(events,
                    webAuto.testTargetAsync("wv_adv", firstRef, false), "done")
                    .getAsJsonObject("result").get("found").getAsBoolean());

            JsonObject nthExtract = awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "{\"target\":\".dup >> nth=1\"}"), "done")
                    .getAsJsonObject("result");
            assertEquals("Second", nthExtract.get("value").getAsString());

            // Broader text= match on <span> and >> nth=-1
            assertTrue(awaitTaskEvent(events,
                    webAuto.testTargetAsync("wv_adv", "text=Click Span", false), "done")
                    .getAsJsonObject("result").get("found").getAsBoolean());
            assertEquals("Second", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "{\"target\":\".dup >> nth=-1\"}"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            // 2. Hover, doubleClick, rightClick, clear, delayed type, select multiple
            awaitTaskEvent(events, webAuto.page().hover("wv_adv", "#hoverBox"), "done");
            assertEquals("hovered", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#hoverBox"), "done").getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().doubleClick("wv_adv", "#dblBtn"), "done");
            assertEquals("dblOk", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#dblBtn"), "done").getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().rightClick("wv_adv", "#dblBtn"), "done");
            assertEquals("ctxOk", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#dblBtn"), "done").getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().clear("wv_adv", "#typeBox"), "done");
            assertEquals("", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#typeBox"), "done").getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().type("wv_adv", "#typeBox", "abc", "{\"delayMs\":5}"), "done");
            assertEquals("abc", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#typeBox"), "done").getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().select("wv_adv", "#multiSel", "[\"a\",\"Gamma\"]"), "done");
            assertEquals(Boolean.TRUE, awaitTaskEvent(events,
                    webAuto.page().eval("wv_adv", "document.getElementById('multiSel').options[0].selected && document.getElementById('multiSel').options[2].selected"),
                    "done").getAsJsonObject("result").get("value").getAsBoolean());

            // 3. Assert hidden / waitFor textGone & networkIdle
            awaitTaskEvent(events, webAuto.runStepAsync("wv_adv",
                    "{\"action\":\"assert\",\"target\":\"#hiddenPanel\",\"exists\":true,\"visible\":false}", null), "done");
            awaitTaskEvent(events, webAuto.page().waitFor("wv_adv",
                    "{\"textGone\":\"NoSuchTextOnPage\",\"networkIdle\":true,\"idleMs\":150}"), "done");

            // 4. Same-origin iframe switch -> interact -> eval -> return to main
            JsonObject fList = awaitTaskEvent(events, webAuto.page().frames("wv_adv"), "done")
                    .getAsJsonObject("result");
            assertEquals(1, fList.getAsJsonArray("frames").size());
            awaitTaskEvent(events, webAuto.page().switchFrame("wv_adv", "#subFrame"), "done");
            assertEquals("Child Frame", awaitTaskEvent(events,
                    webAuto.page().eval("wv_adv", "document.title"), "done").getAsJsonObject("result").get("value").getAsString());
            awaitTaskEvent(events, webAuto.page().type("wv_adv", "#childInput", "inFrame", "{}"), "done");
            awaitTaskEvent(events, webAuto.page().click("wv_adv", "#childBtn"), "done");
            assertEquals("inFrame", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "#childRes"), "done").getAsJsonObject("result").get("value").getAsString());
            awaitTaskEvent(events, webAuto.page().switchFrame("wv_adv", "main"), "done");
            assertEquals("Extended Fixture", awaitTaskEvent(events,
                    webAuto.page().eval("wv_adv", "document.title"), "done").getAsJsonObject("result").get("value").getAsString());

            // 5. Element screenshot PNG (saved to sandboxed file)
            JsonObject elemShot = awaitTaskEvent(events, webAuto.page().screenshot("wv_adv",
                    "{\"target\":\"#hoverBox\",\"savePath\":\"shots/hover.png\"}"), "done").getAsJsonObject("result");
            assertTrue(Files.isRegularFile(tempDir.resolve("shots").resolve("hover.png")));
            assertTrue(elemShot.get("byteLength").getAsInt() > 20);

            // 6. Dialog handling (prompt accept + reply + history; also checks JSON-quoted schema string)
            awaitTaskEvent(events, webAuto.page().handleDialog("wv_adv",
                    "{\"action\":\"accept\",\"promptText\":\"Ken\",\"once\":true}"), "done");
            awaitTaskEvent(events, webAuto.page().click("wv_adv", "#promptBtn"), "done");
            assertEquals("Ken", awaitTaskEvent(events,
                    webAuto.page().extract("wv_adv", "\"#promptOut\""), "done").getAsJsonObject("result").get("value").getAsString());
            assertTrue(awaitTaskEvent(events, webAuto.page().dialogs("wv_adv"), "done")
                    .getAsJsonObject("result").getAsJsonArray("dialogs").size() >= 1);

            // 7. Cookies + Web Storage + exportState/importState round-trip
            awaitTaskEvent(events, webAuto.page().setCookies("wv_adv",
                    "{\"name\":\"wv_tok\",\"value\":\"v123\",\"path\":\"/\"}"), "done");
            assertTrue(awaitTaskEvent(events, webAuto.page().cookies("wv_adv"), "done")
                    .getAsJsonObject("result").getAsJsonArray("cookies").toString().contains("wv_tok"));
            awaitTaskEvent(events, webAuto.page().setStorage("wv_adv", "session", "{\"theme\":\"dark\"}"), "done");
            awaitTaskEvent(events, webAuto.page().exportState("wv_adv", "state/wv_state.json"), "done");
            awaitTaskEvent(events, webAuto.page().deleteCookie("wv_adv", "wv_tok", "{}"), "done");
            awaitTaskEvent(events, webAuto.page().clearStorage("wv_adv", "session"), "done");
            awaitTaskEvent(events, webAuto.page().importState("wv_adv", "state/wv_state.json"), "done");
            assertEquals("dark", awaitTaskEvent(events, webAuto.page().getStorage("wv_adv", "session"), "done")
                    .getAsJsonObject("result").getAsJsonObject("entries").get("theme").getAsString());
        } finally {
            evHandle.close();
            webAuto.close();
        }
    }

    @Test
    void liveWebViewCustomControlsAriaSelectorsAndRecordingWork(@TempDir Path tempDir)
            throws Exception {
        ensureFxToolkit();

        String html = """
                <!DOCTYPE html>
                <html>
                <head><title>Custom Controls Fixture</title></head>
                <body>
                  <label for="ageIn">Age</label>
                  <input id="ageIn" type="number" min="0" max="120">
                  <input id="birthIn" type="date" placeholder="Select birth date">
                  <input id="volIn" type="range" min="0" max="100" value="20" aria-label="Volume Slider">
                  <input id="colIn" type="color" value="#112233" aria-label="Brand Color">
                  <div id="ceIn" role="textbox" aria-label="Notes Box" contenteditable=""
                       style="min-width:80px;min-height:20px;border:1px solid #999;">init</div>

                  <button class="dupChoice" type="button">ChoiceOne</button>
                  <button class="dupChoice" type="button">ChoiceTwo</button>

                  <label for="natChk">Subscribe</label>
                  <input id="natChk" type="checkbox">
                  <label><input id="radA" type="radio" name="plan" value="basic">Basic Plan</label>
                  <label><input id="radB" type="radio" name="plan" value="pro">Pro Plan</label>

                  <div id="ariaChk" role="checkbox" aria-checked="false" aria-label="Accept Terms" tabindex="0"
                       style="display:inline-block;padding:4px 8px;"
                       onclick="this.setAttribute('aria-checked', String(this.getAttribute('aria-checked') !== 'true'))">Accept</div>
                  <button id="ariaSwitch" type="button" role="switch" aria-checked="false" aria-label="Dark Mode"
                          onclick="this.setAttribute('aria-checked', String(this.getAttribute('aria-checked') !== 'true'))">Dark Mode</button>
                  <div id="ariaRadio" role="radio" aria-checked="false" aria-label="Express Ship" tabindex="0"
                       style="display:inline-block;padding:4px 8px;"
                       onclick="this.setAttribute('aria-checked', String(this.getAttribute('aria-checked') !== 'true'))">Express</div>
                  <div id="ariaDis" role="checkbox" aria-checked="false" aria-disabled="true" aria-label="Locked"
                       style="display:inline-block;padding:4px 8px;"
                       onclick="this.setAttribute('aria-checked', 'true')">Locked</div>
                  <a id="jpLink" href="#jp-task" onclick="this.setAttribute('data-clicked', '1'); return false;">12/14( 月 ) じぶんでできること（1年生）生活 12月14日（月）</a>
                  <button id="quoteBtn" type="button" onclick="this.setAttribute('data-clicked', '1')">Say &quot;Hi&quot;</button>
                  <button id="slashBtn" type="button" onclick="this.setAttribute('data-clicked', '1')">C:\\path</button>

                  <label for="cityIn">City</label>
                  <input id="cityIn" list="cities" type="text">
                  <datalist id="cities">
                    <option value="TYO" label="Tokyo">Tokyo</option>
                    <option value="OSA" label="Osaka">Osaka</option>
                  </datalist>

                  <ul id="ariaLb" role="listbox" aria-multiselectable="true" aria-label="Direct Tags">
                    <li role="option" data-value="alpha" aria-selected="false"
                        onclick="this.setAttribute('aria-selected', String(this.getAttribute('aria-selected') !== 'true'))">Alpha</li>
                    <li role="option" data-value="beta" aria-selected="false"
                        onclick="this.setAttribute('aria-selected', String(this.getAttribute('aria-selected') !== 'true'))">Beta</li>
                    <li role="option" data-value="gamma" aria-selected="false"
                        onclick="this.setAttribute('aria-selected', String(this.getAttribute('aria-selected') !== 'true'))">Gamma</li>
                  </ul>

                  <button id="portalCombo" type="button" role="combobox" aria-haspopup="listbox"
                          aria-expanded="false" aria-label="Country" onclick="openPortalCombo()">Choose...</button>

                  <div>
                    <input id="searchCombo" type="text" role="combobox" aria-label="Framework"
                           aria-controls="searchList" placeholder="Search fw" oninput="updateSearchList(this.value)">
                    <ul id="searchList" role="listbox"></ul>
                  </div>

                  <script>
                    function openPortalCombo() {
                      var btn = document.getElementById('portalCombo');
                      var existing = document.getElementById('portalList');
                      if (existing) {
                        existing.parentNode.removeChild(existing);
                        btn.setAttribute('aria-expanded', 'false');
                        return;
                      }
                      window.setTimeout(function () {
                        if (document.getElementById('portalList')) { return; }
                        var ul = document.createElement('ul');
                        ul.id = 'portalList';
                        ul.setAttribute('role', 'listbox');
                        ul.setAttribute('aria-labelledby', 'portalCombo');
                        var opts = [{ val: 'us', txt: 'United States' }, { val: 'jp', txt: 'Japan' }];
                        for (var i = 0; i < opts.length; i++) {
                          (function (o) {
                            var li = document.createElement('li');
                            li.setAttribute('role', 'option');
                            li.setAttribute('data-value', o.val);
                            li.textContent = o.txt;
                            li.onclick = function () {
                              btn.textContent = o.txt;
                              btn.setAttribute('aria-expanded', 'false');
                              if (ul.parentNode) { ul.parentNode.removeChild(ul); }
                            };
                            ul.appendChild(li);
                          })(opts[i]);
                        }
                        document.body.appendChild(ul);
                        btn.setAttribute('aria-expanded', 'true');
                      }, 40);
                    }
                    function updateSearchList(q) {
                      var list = document.getElementById('searchList');
                      while (list.firstChild) { list.removeChild(list.firstChild); }
                      var all = ['React', 'Svelte', 'Vue'];
                      var needle = String(q || '').toLowerCase();
                      for (var i = 0; i < all.length; i++) {
                        if (!needle || all[i].toLowerCase().indexOf(needle) >= 0) {
                          (function (name) {
                            var li = document.createElement('li');
                            li.setAttribute('role', 'option');
                            li.textContent = name;
                            li.onclick = function () {
                              document.getElementById('searchCombo').value = name;
                              while (list.firstChild) { list.removeChild(list.firstChild); }
                            };
                            list.appendChild(li);
                          })(all[i]);
                        }
                      }
                    }
                  </script>
                </body>
                </html>
                """;

        HostStub host = new HostStub(tempDir, "dbg", new FakeDebugHost());
        WebAuto webAuto = new WebAuto();
        webAuto.initialize(host);
        WebAutoDebugBridge bridge = webAuto;
        BlockingQueue<JsonObject> events = new LinkedBlockingQueue<>();
        AutoCloseable evHandle = bridge.addWorkflowEventListener(json -> {
            JsonObject obj = JsonUtil.tryParseObject(json);
            if (obj != null) {
                events.add(obj);
            }
        });

        try (LoopbackHttpServer http = new LoopbackHttpServer(html)) {
            awaitTaskEvent(events, webAuto.sessions().create(JsonUtil.GSON.toJson(
                    java.util.Map.of("engine", "webview", "id", "wv_cust", "visible", false, "url", http.url()))), "done");

            // 1. Semantic selectors + input types (number, date, range, color, contenteditable="")
            awaitTaskEvent(events, webAuto.page().type("wv_cust", "label=Age", "42", "{}"), "done");
            assertEquals("42", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#ageIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().type("wv_cust", "placeholder=Select birth date", "2026-12-15", "{}"), "done");
            assertEquals("2026-12-15", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#birthIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().type("wv_cust", "#volIn", "75", "{}"), "done");
            assertEquals("75", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#volIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().type("wv_cust", "#colIn", "#ff00aa", "{}"), "done");
            assertEquals("#ff00aa", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#colIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().type("wv_cust", "role=textbox[name=\"Notes Box\"]", "edited notes", "{}"), "done");
            assertEquals("edited notes", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#ceIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            // 2. Check native label, native radio, ARIA checkbox/switch/radio, idempotency, aria-disabled
            awaitTaskEvent(events, webAuto.page().check("wv_cust", "label=Subscribe", true), "done");
            awaitTaskEvent(events, bridge.runStepAsync("wv_cust",
                    "{\"action\":\"assert\",\"target\":\"#natChk\",\"checked\":true}", null), "done");

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "label=Pro Plan", true), "done");
            assertTrue(awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#radB\",\"checked\":true}"), "done").getAsJsonObject("result").get("value").getAsBoolean());

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "role=checkbox[name=\"Accept Terms\"]", true), "done");
            awaitTaskEvent(events, bridge.runStepAsync("wv_cust",
                    "{\"action\":\"assert\",\"target\":\"#ariaChk\",\"checked\":true}", null), "done");

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "role=switch[name=\"Dark Mode\"]", true), "done");
            // Idempotent re-check true must stay true
            awaitTaskEvent(events, webAuto.page().check("wv_cust", "role=switch[name=\"Dark Mode\"]", true), "done");
            awaitTaskEvent(events, bridge.runStepAsync("wv_cust",
                    "{\"action\":\"assert\",\"target\":\"#ariaSwitch\",\"checked\":true}", null), "done");

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "role=switch[name=\"Dark Mode\"]", false), "done");
            awaitTaskEvent(events, webAuto.page().waitFor("wv_cust",
                    "{\"target\":\"#ariaSwitch\",\"checked\":false}"), "done");

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "role=radio[name=\"Express Ship\"]", true), "done");
            assertTrue(awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#ariaRadio\",\"checked\":true}"), "done").getAsJsonObject("result").get("value").getAsBoolean());

            awaitTaskEvent(events, webAuto.page().check("wv_cust", "#ariaDis", true), "error");
            assertFalse(awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#ariaDis\",\"checked\":true}"), "done").getAsJsonObject("result").get("value").getAsBoolean());

            awaitTaskEvent(events, webAuto.page().click("wv_cust",
                    "role=link[name=\"12/14( 月 ) じぶんでできること（1年生）生活 12月14日（月）\"]"), "done");
            assertEquals("1", awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#jpLink\",\"attr\":\"data-clicked\"}"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().click("wv_cust",
                    "role=button[name=\"Say \\\"Hi\\\"\"]"), "done");
            assertEquals("1", awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#quoteBtn\",\"attr\":\"data-clicked\"}"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().click("wv_cust",
                    "role=button[name=\"C:\\\\path\"]"), "done");
            assertEquals("1", awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#slashBtn\",\"attr\":\"data-clicked\"}"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            // 3. Select: datalist, direct aria listbox multiselect + idempotency, async portal combobox, searchable combobox
            awaitTaskEvent(events, webAuto.page().select("wv_cust", "label=City", "TYO"), "done");
            assertEquals("TYO", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#cityIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());
            awaitTaskEvent(events, webAuto.page().select("wv_cust", "label=City", "Osaka"), "done");
            assertEquals("OSA", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#cityIn"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().select("wv_cust", "#ariaLb", "[\"Alpha\",\"Gamma\"]"), "done");
            awaitTaskEvent(events, webAuto.page().select("wv_cust", "#ariaLb", "[\"Alpha\",\"Gamma\"]"), "done");
            String selectedLb = awaitTaskEvent(events, webAuto.page().extract("wv_cust",
                    "{\"target\":\"#ariaLb\",\"selected\":true}"), "done").getAsJsonObject("result").get("value").toString();
            assertEquals("[\"Alpha\",\"Gamma\"]", selectedLb);

            awaitTaskEvent(events, webAuto.page().select("wv_cust", "role=combobox[name=\"Country\"]", "Japan"), "done");
            assertEquals("Japan", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#portalCombo"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            awaitTaskEvent(events, webAuto.page().select("wv_cust", "#searchCombo", "Svelte"), "done");
            assertEquals("Svelte", awaitTaskEvent(events, webAuto.page().extract("wv_cust", "#searchCombo"), "done")
                    .getAsJsonObject("result").get("value").getAsString());

            // 4. Live Dbg agent.js: testSelector semantic selectors & recording custom controls
            Path agentPath = resolveDbgAgentPath();
            String agentSource = Files.readString(agentPath, StandardCharsets.UTF_8);

            List<String> agentMessages = new CopyOnWriteArrayList<>();
            CountDownLatch readyLatch = new CountDownLatch(1);
            CountDownLatch selLabelLatch = new CountDownLatch(1);
            CountDownLatch selRoleLatch = new CountDownLatch(1);
            CountDownLatch selNthLatch = new CountDownLatch(1);
            CountDownLatch selJpLinkLatch = new CountDownLatch(1);
            CountDownLatch selQuoteBtnLatch = new CountDownLatch(1);
            CountDownLatch selSlashBtnLatch = new CountDownLatch(1);
            CountDownLatch recSwitchLatch = new CountDownLatch(1);
            CountDownLatch recComboLatch = new CountDownLatch(1);
            CountDownLatch recRangeLatch = new CountDownLatch(1);

            WebAutoDebugBridge.DebugEventListener dbgListener = new WebAutoDebugBridge.DebugEventListener() {
                @Override
                public void onAgentMessage(String kind, String json) {
                    agentMessages.add(kind + "|" + json);
                    if ("notice".equals(kind) && json.contains("\"ready\"")) {
                        readyLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-lbl\"")) {
                        selLabelLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-role\"")) {
                        selRoleLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-nth\"")) {
                        selNthLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-jp\"")) {
                        selJpLinkLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-quote\"")) {
                        selQuoteBtnLatch.countDown();
                    } else if ("result".equals(kind) && json.contains("\"id\":\"s-slash\"")) {
                        selSlashBtnLatch.countDown();
                    } else if ("record".equals(kind) && json.contains("\"action\":\"check\"") && json.contains("#ariaSwitch")) {
                        recSwitchLatch.countDown();
                    } else if ("record".equals(kind) && json.contains("\"action\":\"select\"") && json.contains("\"replacePreviousClick\":true")) {
                        recComboLatch.countDown();
                    } else if ("record".equals(kind) && json.contains("\"action\":\"type\"") && json.contains("#volIn")) {
                        recRangeLatch.countDown();
                    }
                }

                @Override
                public void onPageNavigated(String url, String title) {
                }

                @Override
                public void onSessionClosed(String sessionId) {
                }
            };

            AutoCloseable attachHandle = bridge.attachDebugger("wv_cust", agentSource, dbgListener);
            assertNotNull(attachHandle);
            assertTrue(readyLatch.await(15, TimeUnit.SECONDS));

            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-lbl", "testSelector",
                    "{\"target\":\"label=Age\",\"highlight\":false}"));
            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-role", "testSelector",
                    "{\"target\":\"role=switch[name=\\\"Dark Mode\\\"]\",\"highlight\":false}"));
            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-nth", "testSelector",
                    "{\"target\":\".dupChoice >> nth=1\",\"highlight\":false}"));
            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-jp", "testSelector",
                    "{\"target\":\"role=link[name=\\\"12/14( 月 ) じぶんでできること（1年生）生活 12月14日（月）\\\"]\",\"highlight\":false}"));
            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-quote", "testSelector",
                    "{\"target\":\"role=button[name=\\\"Say \\\\\\\"Hi\\\\\\\"\\\"]\",\"highlight\":false}"));
            assertTrue(bridge.dispatchAgentCommand("wv_cust", "s-slash", "testSelector",
                    "{\"target\":\"role=button[name=\\\"C:\\\\\\\\path\\\"]\",\"highlight\":false}"));
            assertTrue(selLabelLatch.await(10, TimeUnit.SECONDS));
            assertTrue(selRoleLatch.await(10, TimeUnit.SECONDS));
            assertTrue(selNthLatch.await(10, TimeUnit.SECONDS));
            assertTrue(selJpLinkLatch.await(10, TimeUnit.SECONDS));
            assertTrue(selQuoteBtnLatch.await(10, TimeUnit.SECONDS));
            assertTrue(selSlashBtnLatch.await(10, TimeUnit.SECONDS));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-lbl") && m.contains("\"id\":\"ageIn\"")));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-role") && m.contains("\"id\":\"ariaSwitch\"")));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-nth") && m.contains("ChoiceTwo")));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-jp") && m.contains("\"id\":\"jpLink\"")));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-quote") && m.contains("\"id\":\"quoteBtn\"")));
            assertTrue(agentMessages.stream().anyMatch(m -> m.contains("s-slash") && m.contains("\"id\":\"slashBtn\"")));

            assertTrue(bridge.setSessionRecording("wv_cust", true));
            awaitTaskEvent(events, webAuto.page().eval("wv_cust",
                    "(function(){ document.getElementById('ariaSwitch').click(); return true; })()"), "done");
            assertTrue(recSwitchLatch.await(10, TimeUnit.SECONDS), "ARIA switch recorded check: " + agentMessages);
            assertTrue(agentMessages.stream()
                    .anyMatch(m -> m.startsWith("record|") && m.contains("#ariaSwitch") && m.contains("\"checked\":true")));

            awaitTaskEvent(events, webAuto.page().eval("wv_cust",
                    "(function(){ document.getElementById('portalCombo').click(); return true; })()"), "done");
            awaitTaskEvent(events, webAuto.page().waitFor("wv_cust", "{\"target\":\"#portalList li\"}"), "done");
            awaitTaskEvent(events, webAuto.page().eval("wv_cust",
                    "(function(){ document.querySelector('#portalList li[data-value=\"us\"]').click(); return true; })()"), "done");
            assertTrue(recComboLatch.await(10, TimeUnit.SECONDS), "Custom combobox recorded select: " + agentMessages);

            awaitTaskEvent(events, webAuto.page().eval("wv_cust",
                    "(function(){ var r=document.getElementById('volIn'); r.value='90'; r.dispatchEvent(new Event('change',{bubbles:true})); return true; })()"), "done");
            assertTrue(recRangeLatch.await(10, TimeUnit.SECONDS), "Range input recorded type: " + agentMessages);

            attachHandle.close();
        } finally {
            evHandle.close();
            webAuto.close();
        }
    }

    @Test
    void cdpBackendAttachDispatchRecordingAndDetachWorkOverLoopbackCdp() throws Exception {
        List<String> receivedMethods = new CopyOnWriteArrayList<>();
        List<String> sentPayloads = new CopyOnWriteArrayList<>();
        CountDownLatch bindingAdded = new CountDownLatch(1);
        CountDownLatch newDocScriptAdded = new CountDownLatch(1);
        CountDownLatch removeScriptLatch = new CountDownLatch(1);
        CountDownLatch removeBindingLatch = new CountDownLatch(1);

        try (MockDebugCdpServer server = new MockDebugCdpServer(
                receivedMethods, sentPayloads, bindingAdded, newDocScriptAdded,
                removeScriptLatch, removeBindingLatch)) {
            WebAutoPolicy policy = new WebAutoPolicy();
            BrowserBackend.SessionConfig config = new BrowserBackend.SessionConfig(
                    "cdp", "cdp-dbg-test", false, 1280, 720,
                    server.httpBaseUrl(), null, null, true, null);

            try (CdpBackend backend = new CdpBackend(config, policy, 5000L, CancellationToken.NONE)) {
                CountDownLatch resultLatch = new CountDownLatch(1);
                List<String> cdpAgentMsgs = new CopyOnWriteArrayList<>();

                AutoCloseable handle = backend.attachDebugger("/* agent */", new WebAutoDebugBridge.DebugEventListener() {
                    @Override
                    public void onAgentMessage(String kind, String json) {
                        cdpAgentMsgs.add(kind + "|" + json);
                        if ("result".equals(kind) && json.contains("\"id\":\"c1\"")) {
                            resultLatch.countDown();
                        }
                    }

                    @Override
                    public void onPageNavigated(String url, String title) {
                    }

                    @Override
                    public void onSessionClosed(String sessionId) {
                    }
                });

                assertTrue(bindingAdded.await(5, TimeUnit.SECONDS));
                assertTrue(newDocScriptAdded.await(5, TimeUnit.SECONDS));

                assertTrue(backend.dispatchAgentCommand("c1", "page", "{}"));
                assertTrue(resultLatch.await(5, TimeUnit.SECONDS), "CDP Runtime.bindingCalled reply: " + cdpAgentMsgs);
                assertTrue(cdpAgentMsgs.stream().anyMatch(m -> m.equals("result|{\"id\":\"c1\",\"value\":{\"ok\":true}}")));

                assertTrue(backend.setDebuggerRecording(true));
                // Wait briefly for async executor to dispatch setDebuggerRecording commands
                long deadline = System.currentTimeMillis() + 5000L;
                while (System.currentTimeMillis() < deadline) {
                    if (sentPayloads.stream().anyMatch(p -> p.contains("__dbg.record(true)"))) {
                        break;
                    }
                    Thread.sleep(25L);
                }
                assertTrue(sentPayloads.stream().anyMatch(p -> p.contains("__dbg.record(true)")));

                handle.close();
                assertTrue(removeScriptLatch.await(5, TimeUnit.SECONDS));
                assertTrue(removeBindingLatch.await(5, TimeUnit.SECONDS));
            }
        }
    }

    private static Path resolveDbgAgentPath() {
        List<Path> candidates = new ArrayList<>();
        String configuredDir = System.getProperty("decotofu.dir");
        if ((configuredDir != null) && !configuredDir.isBlank()) {
            candidates.add(Path.of(configuredDir.trim(), "src", "main", "resources", "dbg", "agent.js"));
        }
        candidates.add(Path.of("..", "..", "DecoTofu", "src", "main", "resources", "dbg", "agent.js"));
        candidates.add(Path.of("..", "DecoTofu", "src", "main", "resources", "dbg", "agent.js"));
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized)) {
                return normalized;
            }
        }
        throw new AssertionError("Expected DecoTofu agent.js in one of: " + candidates);
    }

    private static JsonObject awaitTaskEvent(BlockingQueue<JsonObject> queue, String taskId, String expectedEvent)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000L;
        List<JsonObject> unmatched = new ArrayList<>();
        try {
            while (System.currentTimeMillis() < deadline) {
                long rem = Math.max(50L, deadline - System.currentTimeMillis());
                JsonObject ev = queue.poll(Math.min(rem, 500L), TimeUnit.MILLISECONDS);
                if (ev == null) {
                    continue;
                }
                if (taskId.equals(JsonUtil.optString(ev, "taskId"))
                        && expectedEvent.equals(JsonUtil.optString(ev, "event"))) {
                    return ev;
                }
                if (taskId.equals(JsonUtil.optString(ev, "taskId"))
                        && "error".equals(JsonUtil.optString(ev, "event"))) {
                    throw new AssertionError("Unexpected error event for task " + taskId + ": " + ev);
                }
                unmatched.add(ev);
            }
            throw new AssertionError("Timed out waiting for event=" + expectedEvent + " taskId=" + taskId);
        } finally {
            queue.addAll(unmatched);
        }
    }

    private static final class FakeDebugHost implements WebViewerPlugin, WebViewerDebugHost {

        volatile String lastSessionId_;
        volatile String lastInitialTab_;

        @Override
        public boolean openForAutomationSession(String sessionId, String initialTab) {
            lastSessionId_ = sessionId;
            lastInitialTab_ = initialTab;
            return true;
        }

        @Override public void initialize(WebViewerPlugin webViewer) {}
        @Override public String functionName() { return "dbg"; }
        @Override public void state(State state) {}
        @Override public void close() {}
        @Override public Stage stage() { return null; }
        @Override public List<Image> icons() { return List.of(); }
        @Override public WebEngine webEngine() { return null; }
        @Override public Path webPath() { return null; }
        @Override public void writeStackTrace(String name, Throwable throwable) {}
        @Override public void write(String name, String msg, boolean err) {}
    }

    private static final class HostStub implements WebViewerPlugin {

        private final Path webPath_;
        private final String siblingName_;
        private final WebViewerPlugin sibling_;

        HostStub(Path webPath, String siblingName, WebViewerPlugin sibling) {
            webPath_ = webPath;
            siblingName_ = siblingName;
            sibling_ = sibling;
        }

        @Override
        public WebViewerPlugin findPlugin(String functionName) {
            return siblingName_.equals(functionName) ? sibling_ : null;
        }

        @Override public void initialize(WebViewerPlugin webViewer) {}
        @Override public String functionName() { return "webauto"; }
        @Override public void state(State state) {}
        @Override public void close() {}
        @Override public Stage stage() { return null; }
        @Override public List<Image> icons() { return List.of(); }
        @Override public WebEngine webEngine() { return null; }
        @Override public Path webPath() { return webPath_; }
        @Override public void writeStackTrace(String name, Throwable throwable) {}
        @Override public void write(String name, String msg, boolean err) {}
    }

    private static final class LoopbackHttpServer implements AutoCloseable {

        private final ServerSocket server_;
        private final byte[] htmlBytes_;
        private final byte[] iframeBytes_;
        private volatile boolean closed_;

        LoopbackHttpServer(String html) throws IOException {
            this(html, null);
        }

        LoopbackHttpServer(String html, String iframeHtml) throws IOException {
            htmlBytes_ = html.getBytes(StandardCharsets.UTF_8);
            iframeBytes_ = (iframeHtml != null) ? iframeHtml.getBytes(StandardCharsets.UTF_8) : null;
            server_ = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(this::serveLoop, "wa-http-fixture");
            t.setDaemon(true);
            t.start();
        }

        String url() {
            return "http://127.0.0.1:" + server_.getLocalPort() + "/fixture.html";
        }

        private void serveLoop() {
            while (!closed_) {
                try {
                    Socket sock = server_.accept();
                    Thread worker = new Thread(() -> handle(sock), "wa-http-conn");
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException ex) {
                    if (!closed_) {
                        break;
                    }
                }
            }
        }

        private void handle(Socket sock) {
            try (sock) {
                InputStream in = sock.getInputStream();
                OutputStream out = sock.getOutputStream();
                String headerBlock = readHttpHeaders(in);
                byte[] body = ((iframeBytes_ != null) && (headerBlock != null)
                        && headerBlock.contains("/iframe.html")) ? iframeBytes_ : htmlBytes_;
                String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            closed_ = true;
            server_.close();
        }
    }

    private static final class MockDebugCdpServer implements AutoCloseable {

        private final ServerSocket server_;
        private final List<String> receivedMethods_;
        private final List<String> sentPayloads_;
        private final CountDownLatch bindingAdded_;
        private final CountDownLatch newDocScriptAdded_;
        private final CountDownLatch removeScriptLatch_;
        private final CountDownLatch removeBindingLatch_;
        private volatile boolean closed_;

        MockDebugCdpServer(
                List<String> receivedMethods,
                List<String> sentPayloads,
                CountDownLatch bindingAdded,
                CountDownLatch newDocScriptAdded,
                CountDownLatch removeScriptLatch,
                CountDownLatch removeBindingLatch) throws IOException {
            receivedMethods_ = receivedMethods;
            sentPayloads_ = sentPayloads;
            bindingAdded_ = bindingAdded;
            newDocScriptAdded_ = newDocScriptAdded;
            removeScriptLatch_ = removeScriptLatch;
            removeBindingLatch_ = removeBindingLatch;
            server_ = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(this::acceptLoop, "mock-cdp-dbg");
            t.setDaemon(true);
            t.start();
        }

        String httpBaseUrl() {
            return "http://127.0.0.1:" + server_.getLocalPort();
        }

        private void acceptLoop() {
            while (!closed_) {
                try {
                    Socket sock = server_.accept();
                    Thread w = new Thread(() -> handleClient(sock), "mock-cdp-dbg-conn");
                    w.setDaemon(true);
                    w.start();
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
                            + server_.getLocalPort() + "/devtools/page/1\"}]";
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
                        + "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                        + accept + "\r\n\r\n";
                out.write(upgrade.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                while (!closed_) {
                    String msg = readClientTextFrame(in);
                    if (msg == null) {
                        return;
                    }
                    sentPayloads_.add(msg);
                    JsonObject req = JsonUtil.tryParseObject(msg);
                    if (req == null) {
                        continue;
                    }
                    int id = JsonUtil.optInt(req, "id", 0);
                    String method = JsonUtil.optString(req, "method", "");
                    JsonObject params = JsonUtil.optObject(req, "params");
                    receivedMethods_.add(method);

                    JsonObject result = new JsonObject();
                    boolean emitBindingReply = false;
                    if ("Runtime.addBinding".equals(method) && params != null
                            && "__dbg_cdp_up".equals(JsonUtil.optString(params, "name"))) {
                        bindingAdded_.countDown();
                    } else if ("Page.addScriptToEvaluateOnNewDocument".equals(method)) {
                        result.addProperty("identifier", "script-1");
                        newDocScriptAdded_.countDown();
                    } else if ("Page.removeScriptToEvaluateOnNewDocument".equals(method)) {
                        removeScriptLatch_.countDown();
                    } else if ("Runtime.removeBinding".equals(method)) {
                        removeBindingLatch_.countDown();
                    } else if ("Runtime.evaluate".equals(method) && params != null) {
                        String expr = JsonUtil.optString(params, "expression", "");
                        if (expr.contains("window.__dbg.exec")) {
                            emitBindingReply = true;
                        }
                        JsonObject r = new JsonObject();
                        r.addProperty("type", "boolean");
                        r.addProperty("value", true);
                        result.add("result", r);
                    }

                    JsonObject resp = new JsonObject();
                    resp.addProperty("id", id);
                    resp.add("result", result);
                    sendUnmaskedText(out, JsonUtil.GSON_COMPACT.toJson(resp));

                    if (emitBindingReply) {
                        JsonObject inner = new JsonObject();
                        inner.addProperty("k", "result");
                        inner.addProperty("p", "{\"id\":\"c1\",\"value\":{\"ok\":true}}");
                        JsonObject evParams = new JsonObject();
                        evParams.addProperty("name", "__dbg_cdp_up");
                        evParams.addProperty("payload", JsonUtil.GSON_COMPACT.toJson(inner));
                        JsonObject ev = new JsonObject();
                        ev.addProperty("method", "Runtime.bindingCalled");
                        ev.add("params", evParams);
                        sendUnmaskedText(out, JsonUtil.GSON_COMPACT.toJson(ev));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            closed_ = true;
            server_.close();
        }
    }

    private static String readHttpHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int p3 = -1;
        int p2 = -1;
        int p1 = -1;
        int cur;
        while ((cur = in.read()) != -1) {
            buf.write(cur);
            if ((p3 == '\r') && (p2 == '\n') && (p1 == '\r') && (cur == '\n')) {
                return buf.toString(StandardCharsets.US_ASCII);
            }
            p3 = p2;
            p2 = p1;
            p1 = cur;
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
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        out.write(0x81);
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
}
