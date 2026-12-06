package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Discovers installed Chromium-based browsers (Edge / Chrome / Chromium / Brave), launches
 * managed CDP instances with isolated ephemeral user profiles, or attaches to an existing
 * CDP endpoint allowed by {@link WebAutoPolicy}.
 */
final class CdpBrowserLauncher {

    record DetectedBrowser(String name, String executablePath) {

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", name);
            obj.addProperty("executablePath", executablePath);
            return obj;
        }
    }

    record LaunchResult(URI wsUri, Process process, Path tempUserDataDir) {
    }

    private record ManagedInstance(Process process, Path tempDir) {
    }

    private static final Set<String> DISALLOWED_SCRIPT_EXTENSIONS = Set.of(
            ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh", ".msc", ".sh");
    private static final Set<String> DISALLOWED_SHELL_NAMES = Set.of(
            "cmd.exe", "powershell.exe", "pwsh.exe", "wscript.exe", "cscript.exe", "sh", "bash", "zsh");
    private static final Set<ManagedInstance> MANAGED_INSTANCES = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (ManagedInstance instance : new ArrayList<>(MANAGED_INSTANCES)) {
                cleanupManagedProcess(instance.process(), instance.tempDir());
            }
        }, "WebAuto-CDP-ShutdownCleanup"));
    }

    private CdpBrowserLauncher() {
    }

    static List<DetectedBrowser> detectBrowsers() {
        Map<String, DetectedBrowser> found = new LinkedHashMap<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            List<String> roots = new ArrayList<>();
            addEnvDir(roots, "PROGRAMFILES");
            addEnvDir(roots, "PROGRAMFILES(X86)");
            addEnvDir(roots, "LOCALAPPDATA");
            String[][] candidates = {
                    { "msedge", "Microsoft\\Edge\\Application\\msedge.exe" },
                    { "chrome", "Google\\Chrome\\Application\\chrome.exe" },
                    { "chromium", "Chromium\\Application\\chrome.exe" },
                    { "brave", "BraveSoftware\\Brave-Browser\\Application\\brave.exe" }
            };
            for (String[] cand : candidates) {
                for (String root : roots) {
                    Path p = Path.of(root, cand[1]);
                    if (Files.isRegularFile(p)) {
                        found.putIfAbsent(cand[0], new DetectedBrowser(cand[0], p.toString()));
                    }
                }
            }
        } else if (os.contains("mac")) {
            String[][] candidates = {
                    { "chrome", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" },
                    { "msedge", "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge" },
                    { "chromium", "/Applications/Chromium.app/Contents/MacOS/Chromium" },
                    { "brave", "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser" }
            };
            for (String[] cand : candidates) {
                Path p = Path.of(cand[1]);
                if (Files.isExecutable(p)) {
                    found.putIfAbsent(cand[0], new DetectedBrowser(cand[0], p.toString()));
                }
            }
        } else {
            String[][] candidates = {
                    { "google-chrome", "/usr/bin/google-chrome" },
                    { "chromium", "/usr/bin/chromium" },
                    { "chromium-browser", "/usr/bin/chromium-browser" },
                    { "msedge", "/usr/bin/microsoft-edge" },
                    { "brave", "/usr/bin/brave-browser" }
            };
            for (String[] cand : candidates) {
                Path p = Path.of(cand[1]);
                if (Files.isExecutable(p)) {
                    found.putIfAbsent(cand[0], new DetectedBrowser(cand[0], p.toString()));
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    static LaunchResult launchOrAttach(
            BrowserBackend.SessionConfig config,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();

        if ((config.cdpUrl() != null) && !config.cdpUrl().isBlank()) {
            URI endpoint = policy.validateCdpUrl(config.cdpUrl());
            String scheme = endpoint.getScheme().toLowerCase(Locale.ROOT);
            if ("ws".equals(scheme) || "wss".equals(scheme)) {
                return new LaunchResult(endpoint, null, null);
            }
            URI wsUri = resolvePageWebSocketUri(endpoint, policy, timeoutMs, token);
            return new LaunchResult(wsUri, null, null);
        }

        Path executable = resolveExecutable(config.executablePath(), policy);
        String userAgent = sanitizeUserAgent(config.userAgent());
        Path tempDir = null;
        Path userDataDir = config.profileDir();
        if (userDataDir == null) {
            try {
                tempDir = Files.createTempDirectory("webauto-cdp-");
                userDataDir = tempDir;
            } catch (IOException ex) {
                throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.launchFailed", ex.getMessage()), ex);
            }
        } else {
            try {
                Files.createDirectories(userDataDir);
            } catch (IOException ex) {
                throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.launchFailed", ex.getMessage()), ex);
            }
        }

        try {
            Files.deleteIfExists(userDataDir.resolve("DevToolsActivePort"));
        } catch (IOException ignored) {
        }

        int safeWidth = Math.clamp(config.width(), 320, 4096);
        int safeHeight = Math.clamp(config.height(), 240, 4096);

        List<String> args = new ArrayList<>();
        args.add(executable.toString());
        args.add("--remote-debugging-port=0");
        args.add("--remote-debugging-address=127.0.0.1");
        args.add("--user-data-dir=" + userDataDir.toAbsolutePath());
        args.add("--no-first-run");
        args.add("--no-default-browser-check");
        args.add("--disable-background-networking");
        args.add("--window-size=" + safeWidth + "," + safeHeight);
        if (userAgent != null) {
            args.add("--user-agent=" + userAgent);
        }
        if (!config.visible()) {
            args.add("--headless=new");
        }
        args.add("about:blank");

        Process process;
        try {
            ProcessBuilder pb = new ProcessBuilder(args);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
        } catch (IOException | RuntimeException ex) {
            deleteDirectoryQuietly(tempDir);
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.launchFailed", ex.getMessage()), ex);
        }

        ManagedInstance managed = new ManagedInstance(process, tempDir);
        MANAGED_INSTANCES.add(managed);
        try {
            URI wsUri = waitForPageWebSocketUri(userDataDir, process, policy, timeoutMs, token);
            return new LaunchResult(wsUri, process, tempDir);
        } catch (RuntimeException ex) {
            cleanupManagedProcess(process, tempDir);
            throw ex;
        }
    }

    private static URI waitForPageWebSocketUri(
            Path userDataDir,
            Process process,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos((timeoutMs > 0L) ? timeoutMs : 15_000L);
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .proxy(HttpClient.Builder.NO_PROXY)
                .build()) {
            while (true) {
                cancel.checkCancelled();
                if (!process.isAlive()) {
                    throw new WebAutoException("cdp",
                            WebAutoI18n.get("webauto.cdp.launchFailed", "exit code " + process.exitValue()));
                }
                int port = readDevToolsActivePort(userDataDir);
                if (port > 0) {
                    URI baseHttpUri = URI.create("http://127.0.0.1:" + port);
                    URI found = tryDiscoverPageWs(client, baseHttpUri, policy);
                    if (found != null) {
                        return found;
                    }
                }
                if (System.nanoTime() >= deadline) {
                    throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.wsUnavailable", userDataDir));
                }
                cancel.awaitMillis(120L);
            }
        }
    }

    private static URI resolvePageWebSocketUri(
            URI baseHttpUri,
            WebAutoPolicy policy,
            long timeoutMs,
            CancellationToken cancel) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos((timeoutMs > 0L) ? timeoutMs : 15_000L);
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3));
        if (WebAutoPolicy.isLoopbackHost(baseHttpUri.getHost())) {
            builder.proxy(HttpClient.Builder.NO_PROXY);
        }
        try (HttpClient client = builder.build()) {
            while (true) {
                cancel.checkCancelled();
                URI found = tryDiscoverPageWs(client, baseHttpUri, policy);
                if (found != null) {
                    return found;
                }
                if (System.nanoTime() >= deadline) {
                    throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.wsUnavailable", baseHttpUri));
                }
                cancel.awaitMillis(150L);
            }
        }
    }

    static URI tryDiscoverPageWs(HttpClient client, URI baseHttpUri, WebAutoPolicy policy) {
        URI listUri = baseHttpUri.resolve("/json/list");
        String listBody = fetchString(client, "GET", listUri);
        URI ws = extractPageWsFromListJson(listBody);
        if (ws == null) {
            URI newUri = baseHttpUri.resolve("/json/new?about:blank");
            String newBody = fetchString(client, "PUT", newUri);
            if (newBody == null) {
                newBody = fetchString(client, "GET", newUri);
            }
            ws = extractPageWsFromTargetJson(newBody);
        }
        return (ws != null) ? policy.validateCdpUrl(ws.toString()) : null;
    }

    static URI extractPageWsFromListJson(String json) {
        if ((json == null) || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if ((parsed == null) || !parsed.isJsonArray()) {
                return null;
            }
            JsonArray arr = parsed.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement el = arr.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();
                String type = JsonUtil.optString(obj, "type", "");
                if ("page".equalsIgnoreCase(type)) {
                    String wsUrl = JsonUtil.optString(obj, "webSocketDebuggerUrl");
                    if ((wsUrl != null) && !wsUrl.isBlank()) {
                        return URI.create(wsUrl.trim());
                    }
                }
            }
        } catch (JsonSyntaxException | IllegalArgumentException ignored) {
        }
        return null;
    }

    private static URI extractPageWsFromTargetJson(String json) {
        JsonObject obj = JsonUtil.tryParseObject(json);
        if (obj == null) {
            return null;
        }
        String wsUrl = JsonUtil.optString(obj, "webSocketDebuggerUrl");
        if ((wsUrl == null) || wsUrl.isBlank()) {
            return null;
        }
        try {
            return URI.create(wsUrl.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String fetchString(HttpClient client, String method, URI uri) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(2));
            if ("PUT".equals(method)) {
                builder.PUT(HttpRequest.BodyPublishers.noBody());
            } else {
                builder.GET();
            }
            HttpResponse<String> resp = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if ((resp.statusCode() >= 200) && (resp.statusCode() < 300)) {
                return resp.body();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
        }
        return null;
    }

    static String sanitizeUserAgent(String rawUserAgent) {
        if ((rawUserAgent == null) || rawUserAgent.isBlank()) {
            return null;
        }
        String trimmed = rawUserAgent.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if ((ch == '\r') || (ch == '\n') || (ch == '\0') || Character.isISOControl(ch)) {
                throw new WebAutoException("validation", WebAutoI18n.get("webauto.policy.invalidUrl", "userAgent"));
            }
        }
        return trimmed;
    }

    static Path resolveExecutable(String configured, WebAutoPolicy policy) {
        if ((configured != null) && !configured.isBlank()) {
            Path candidate = Path.of(configured.trim()).toAbsolutePath().normalize();
            Path realPath;
            try {
                realPath = candidate.toRealPath();
            } catch (IOException ex) {
                throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.browserNotFound"), ex);
            }
            if (!Files.isRegularFile(realPath) || isDisallowedExecutable(candidate) || isDisallowedExecutable(realPath)) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.executableBlocked", configured.trim()));
            }
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (!os.contains("win") && !Files.isExecutable(realPath)) {
                throw new WebAutoException("policy", WebAutoI18n.get("webauto.policy.executableBlocked", configured.trim()));
            }
            if ((policy == null) || !policy.allowCustomExecutable()) {
                boolean knownBrowser = false;
                for (DetectedBrowser browser : detectBrowsers()) {
                    try {
                        Path detectedReal = Path.of(browser.executablePath()).toAbsolutePath().normalize().toRealPath();
                        if (detectedReal.equals(realPath)) {
                            knownBrowser = true;
                            break;
                        }
                    } catch (IOException ignored) {
                    }
                }
                if (!knownBrowser) {
                    throw new WebAutoException("policy",
                            WebAutoI18n.get("webauto.policy.executableBlocked", configured.trim()));
                }
            }
            return realPath;
        }
        List<DetectedBrowser> detected = detectBrowsers();
        if (detected.isEmpty()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.browserNotFound"));
        }
        return Path.of(detected.get(0).executablePath());
    }

    private static boolean isDisallowedExecutable(Path path) {
        Path fileNamePath = (path != null) ? path.getFileName() : null;
        if (fileNamePath == null) {
            return true;
        }
        String name = fileNamePath.toString().toLowerCase(Locale.ROOT);
        if (DISALLOWED_SHELL_NAMES.contains(name)) {
            return true;
        }
        for (String ext : DISALLOWED_SCRIPT_EXTENSIONS) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static int readDevToolsActivePort(Path userDataDir) {
        if (userDataDir == null) {
            return -1;
        }
        Path portFile = userDataDir.resolve("DevToolsActivePort");
        if (!Files.isRegularFile(portFile)) {
            return -1;
        }
        try {
            List<String> lines = Files.readAllLines(portFile, StandardCharsets.UTF_8);
            if (lines.isEmpty()) {
                return -1;
            }
            int port = Integer.parseInt(lines.get(0).trim());
            return ((port >= 1) && (port <= 65535)) ? port : -1;
        } catch (IOException | NumberFormatException ex) {
            return -1;
        }
    }

    static void cleanupManagedProcess(Process process, Path tempUserDataDir) {
        if (process != null) {
            MANAGED_INSTANCES.removeIf(inst -> inst.process() == process);
            destroyProcessTreeQuietly(process);
        }
        deleteDirectoryQuietly(tempUserDataDir);
    }

    private static void destroyProcessTreeQuietly(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.descendants().forEach(ProcessHandle::destroy);
        } catch (RuntimeException ignored) {
        }
        try {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(1500L, TimeUnit.MILLISECONDS)) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                    process.waitFor(500L, TimeUnit.MILLISECONDS);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            try {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
            } catch (RuntimeException ignored) {
            }
            process.destroyForcibly();
        } catch (RuntimeException ignored) {
        }
    }

    private static void addEnvDir(List<String> dirs, String envName) {
        String val = System.getenv(envName);
        if ((val != null) && !val.isBlank()) {
            dirs.add(val);
        }
    }

    static void deleteDirectoryQuietly(Path dir) {
        if ((dir == null) || !Files.exists(dir)) {
            return;
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
            if (!Files.exists(dir) || Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
