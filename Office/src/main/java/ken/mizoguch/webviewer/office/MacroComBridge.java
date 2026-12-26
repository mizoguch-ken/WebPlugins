package ken.mizoguch.webviewer.office;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Out-of-process Windows Microsoft Office COM bridge (via PowerShell STA) and optional
 * headless LibreOffice ({@code soffice}) fallback for PDF export and format conversion.
 */
final class MacroComBridge {

    static final long DEFAULT_TIMEOUT_MS = 60_000L;
    static final int MAX_PROCESS_OUTPUT_BYTES = 4 * 1024 * 1024;
    private static final String SCRIPT_RESOURCE = "/ken/mizoguch/webviewer/office/office-com.ps1";

    record ProcessResult(int exitCode, String output) {
    }

    static ProcessResult runProcessWithTimeout(Process proc, long timeoutMs, int maxOutputBytes) throws IOException {
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            try (InputStream in = proc.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    int remaining = maxOutputBytes - captured.size();
                    if (remaining > 0) {
                        captured.write(buf, 0, Math.min(remaining, n));
                    }
                }
            } catch (IOException ignored) {
                // Stream closed when process exits or is forcibly terminated.
            }
        }, "office-proc-drain");
        reader.setDaemon(true);
        reader.start();

        boolean finished;
        try {
            finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            proc.destroyForcibly();
            reader.interrupt();
            try {
                reader.join(1000L);
            } catch (InterruptedException suppressed) {
                ex.addSuppressed(suppressed);
            }
            Thread.currentThread().interrupt();
            throw new IOException(ex.getMessage(), ex);
        }
        if (!finished) {
            proc.destroyForcibly();
            try {
                proc.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            reader.interrupt();
            try {
                reader.join(1000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new IOException(OfficeI18n.get("office.macro.timeout", timeoutMs));
        }
        try {
            reader.join(2000L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex.getMessage(), ex);
        }
        return new ProcessResult(proc.exitValue(), captured.toString(StandardCharsets.UTF_8));
    }

    interface ComExecutor {
        JsonObject execute(JsonObject request, long timeoutMs) throws IOException;
    }

    private final ComExecutor executor_;

    MacroComBridge() {
        this(new PowerShellComExecutor());
    }

    MacroComBridge(ComExecutor executor) {
        executor_ = (executor != null) ? executor : new PowerShellComExecutor();
    }

    JsonObject execute(JsonObject request, long timeoutMs) throws IOException {
        return executor_.execute(request, Math.max(5_000L, timeoutMs));
    }

    static boolean isWindows() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win");
    }

    static Path findLibreOfficeExecutable() {
        for (String candidate : List.of(
                "C:\\Program Files\\LibreOffice\\program\\soffice.exe",
                "C:\\Program Files (x86)\\LibreOffice\\program\\soffice.exe",
                "/usr/bin/soffice",
                "/usr/local/bin/soffice",
                "/Applications/LibreOffice.app/Contents/MacOS/soffice")) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            String sep = isWindows() ? ";" : ":";
            String exe = isWindows() ? "soffice.exe" : "soffice";
            for (String dir : pathEnv.split(sep)) {
                if (!dir.isBlank()) {
                    Path candidate = Path.of(dir.trim(), exe);
                    if (Files.isRegularFile(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    static boolean convertWithLibreOffice(Path sourceFile, Path targetFile, String targetExt, long timeoutMs)
            throws IOException {
        Path soffice = findLibreOfficeExecutable();
        if (soffice == null) {
            return false;
        }
        Path tempDir = Files.createTempDirectory("office-lo-");
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    soffice.toString(),
                    "--headless",
                    "--nologo",
                    "--nodefault",
                    "--nofirststartwizard",
                    "--convert-to", targetExt,
                    "--outdir", tempDir.toString(),
                    sourceFile.toAbsolutePath().toString());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            ProcessResult result = runProcessWithTimeout(proc, Math.max(10_000L, timeoutMs), MAX_PROCESS_OUTPUT_BYTES);
            if (result.exitCode() != 0) {
                throw new IOException(OfficeI18n.get("office.macro.comFailed", result.output()));
            }
            String srcName = sourceFile.getFileName().toString();
            int dot = srcName.lastIndexOf('.');
            String base = (dot >= 0) ? srcName.substring(0, dot) : srcName;
            Path produced = tempDir.resolve(base + "." + targetExt);
            if (!Files.isRegularFile(produced)) {
                return false;
            }
            byte[] bytes = Files.readAllBytes(produced);
            OfficeSandbox.atomicWrite(targetFile, out -> out.write(bytes));
            return true;
        } finally {
            deleteDirectoryQuietly(tempDir);
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if ((dir == null) || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    private static final class PowerShellComExecutor implements ComExecutor {

        @Override
        public JsonObject execute(JsonObject request, long timeoutMs) throws IOException {
            if (!isWindows()) {
                throw new IOException(OfficeI18n.get("office.macro.comUnavailable", "Windows COM"));
            }
            Path tempDir = Files.createTempDirectory("office-com-");
            try {
                Path scriptFile = tempDir.resolve("office-com.ps1");
                Path reqFile = tempDir.resolve("request.json");
                Path resFile = tempDir.resolve("response.json");

                try (InputStream in = MacroComBridge.class.getResourceAsStream(SCRIPT_RESOURCE)) {
                    if (in == null) {
                        throw new IOException("Missing bundled COM script: " + SCRIPT_RESOURCE);
                    }
                    Files.copy(in, scriptFile, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.writeString(reqFile, OfficeJson.toCompactJson(request), StandardCharsets.UTF_8);

                ProcessBuilder pb = new ProcessBuilder(
                        "powershell.exe",
                        "-NoProfile",
                        "-NonInteractive",
                        "-STA",
                        "-ExecutionPolicy", "Bypass",
                        "-File", scriptFile.toString(),
                        "-RequestPath", reqFile.toString(),
                        "-ResponsePath", resFile.toString());
                pb.redirectErrorStream(true);
                Process proc = pb.start();
                ProcessResult result = runProcessWithTimeout(proc, timeoutMs, MAX_PROCESS_OUTPUT_BYTES);
                String consoleOutput = result.output();

                if (!Files.isRegularFile(resFile)) {
                    String errDetail = consoleOutput.isBlank()
                            ? ("exitCode=" + result.exitCode())
                            : consoleOutput.trim();
                    throw new IOException(OfficeI18n.get("office.macro.comFailed", errDetail));
                }
                String resText = Files.readString(resFile, StandardCharsets.UTF_8);
                return JsonParser.parseString(resText).getAsJsonObject();
            } finally {
                deleteDirectoryQuietly(tempDir);
            }
        }
    }
}
