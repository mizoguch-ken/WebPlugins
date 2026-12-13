package ken.mizoguch.webviewer.file;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 * @author mizoguch-ken
 */
class FileTest {

    @TempDir
    Path tempDir;

    Recorder recorder;
    File plugin;

    @BeforeEach
    void setUp() {
        recorder = new Recorder(tempDir);
        plugin = new File();
        plugin.initialize(recorder);
    }

    @Test
    void aFileOfTheDirectoryIsReadAndWritten() throws IOException {
        Files.writeString(tempDir.resolve("here.txt"), "line");

        assertTrue(plugin.exists("here.txt"));
        assertTrue(plugin.ls().contains("here.txt"));
        assertEquals("line", plugin.readAsText("here.txt", null));

        // the reader is closed by the plug-in at the end of the file, not left open
        assertTrue(plugin.reader("here.txt", null));
        assertEquals("line", plugin.readerReadLine());
        assertNull(plugin.readerReadLine());
        assertNull(plugin.readerReadLine());

        // the writer is closed by the plug-in, not left open
        assertTrue(plugin.writer("written.txt", null));
        assertTrue(plugin.writerWriteLine("text"));
        plugin.close();
        assertEquals("text", Files.readString(tempDir.resolve("written.txt")).trim());
    }

    @Test
    void aPathOutOfTheDirectoryIsRefused() throws IOException {
        Files.writeString(tempDir.resolve("here.txt"), "line");

        assertFalse(plugin.exists("../escape.txt"));
        assertFalse(plugin.exists(tempDir.getParent().resolve("escape.txt").toString()));
        assertFalse(plugin.exists("here.txt/../../escape.txt"));
        assertTrue(recorder.messages.contains("Incorrect file path [../escape.txt]"));

        assertThrows(IOException.class, () -> plugin.readAsText("../escape.txt", null));
        assertThrows(IOException.class, () -> plugin.createNewFile("../escape.txt"));
        assertThrows(IOException.class, () -> plugin.rm("../escape.txt"));
        assertThrows(IOException.class, () -> plugin.mv("here.txt", "../escape.txt"));
        assertThrows(IOException.class, () -> plugin.mkdir("../out"));
        assertThrows(IOException.class, () -> plugin.touch("../escape.txt", 0L));
        assertThrows(IOException.class, () -> plugin.reader("../escape.txt", null));
        assertThrows(IOException.class, () -> plugin.writer("../escape.txt", null));

        // an other escape of the directory is refused, the current directory is kept
        assertEquals(tempDir.toString(), plugin.cd(".."));
        assertFalse(plugin.exists("../escape.txt"));
    }

    @Test
    void aNullPathIsRefused() {
        assertFalse(plugin.exists(null));
        assertEquals("", plugin.name(null));
        assertEquals("", plugin.name("../escape.txt"));
        assertEquals(tempDir.toString(), plugin.cd(null));
        assertThrows(IOException.class, () -> plugin.createNewFile(null));
        assertThrows(IOException.class, () -> plugin.rm(null));
    }

    @Test
    void aPathOfThePageIsReachedWithATilde() throws IOException {
        Files.writeString(tempDir.resolve("page.txt"), "page");

        assertTrue(plugin.exists("~/page.txt"));
        assertEquals("page", plugin.readAsText("~/page.txt", null));
        assertFalse(plugin.exists("~/../escape.txt"));
        assertThrows(IOException.class, () -> plugin.readAsText("~/../escape.txt", null));
    }

    @Test
    void theLinesOfATextAreKept() throws IOException {
        // a text with an empty line inside is written and read with the character of the page :
        // the end of a line is not taken from the readiness of the reader
        plugin.setNewLineCharacter("\r\n");

        assertTrue(plugin.writeAsText("lines.txt", "one\n\ntwo\n", null));
        assertEquals("one\r\n\r\ntwo", Files.readString(tempDir.resolve("lines.txt")));
        assertEquals("one\r\n\r\ntwo", plugin.readAsText("lines.txt", null));

        // the lines given to the writer of the page are written one by one
        assertTrue(plugin.writer("lines2.txt", null));
        assertTrue(plugin.writerWriteLine("one"));
        assertTrue(plugin.writerWriteLine(""));
        assertTrue(plugin.writerWriteLine("two"));
        plugin.close();
        assertEquals("one\r\n\r\ntwo\r\n", Files.readString(tempDir.resolve("lines2.txt")));
    }

    @Test
    void anOperationWithoutADirectoryIsRefused() throws IOException {
        File empty = new File();

        assertEquals("[]", empty.ls());
        assertFalse(empty.exists("any.txt"));
        assertNull(empty.cd("any"));
    }

    @Test
    void anIncorrectPathCharacterIsRefused() {
        assertFalse(plugin.exists("bad\0path?.txt"));
    }

    @Test
    void invalidCharsetAndRootDeleteAndNullNewLineAreHandledSafely() throws IOException {
        assertThrows(UnsupportedEncodingException.class,
                () -> plugin.writeAsText("should-not-exist.txt", "abc", "NO-SUCH-CHARSET"));
        assertFalse(Files.exists(tempDir.resolve("should-not-exist.txt")));

        assertFalse(plugin.rm("~"));
        assertTrue(Files.exists(tempDir));

        plugin.mkdir("sub");
        plugin.cd("sub");
        assertTrue(plugin.rm("~/sub"));
        assertEquals(tempDir.toString(), plugin.cd("."));

        plugin.setNewLineCharacter(null);
        assertEquals("\n", plugin.getNewLineCharacter());
        assertTrue(plugin.writeAsText("nl.txt", "a\nb", null));
        assertNull(plugin.type(null));
    }

    @Test
    void extendedFileOperationsAndDialogAllowlistWork() throws IOException {
        assertEquals(tempDir.toString(), plugin.pwd());
        assertTrue(plugin.isDirectory("."));
        assertFalse(plugin.isFile("."));

        Files.writeString(tempDir.resolve("root.txt"), "hello", StandardCharsets.UTF_8);
        assertTrue(plugin.isFile("root.txt"));
        assertFalse(plugin.isDirectory("root.txt"));

        // cd into regular file is refused; cd("sub") + cd("..") returns to webPath
        assertEquals(tempDir.toString(), plugin.cd("root.txt"));
        plugin.mkdir("sub");
        Files.writeString(tempDir.resolve("sub/nested.txt"), "nested", StandardCharsets.UTF_8);
        assertEquals(tempDir.resolve("sub").toString(), plugin.cd("sub"));
        assertEquals(tempDir.resolve("sub").toString(), plugin.pwd());
        assertTrue(plugin.lsDir(".").contains("nested.txt"));
        assertTrue(plugin.exists("../root.txt"));
        assertEquals(tempDir.toString(), plugin.cd(".."));
        assertEquals(tempDir.toString(), plugin.pwd());

        // cp & appendAsText
        assertEquals(tempDir.resolve("copy.txt").toString(), plugin.cp("root.txt", "copy.txt"));
        assertEquals("hello", plugin.readAsText("copy.txt", null));
        assertTrue(plugin.appendAsText("copy.txt", "world", null));
        assertEquals("helloworld", Files.readString(tempDir.resolve("copy.txt"), StandardCharsets.UTF_8));

        // Base64 binary read/write & validation
        byte[] binary = new byte[] { 0x00, 0x01, (byte) 0x80, (byte) 0xFF };
        String b64 = Base64.getEncoder().encodeToString(binary);
        assertTrue(plugin.writeAsBase64("bin.dat", b64));
        assertEquals(b64, plugin.readAsBase64("bin.dat"));
        assertFalse(plugin.writeAsBase64("bad.dat", "not!valid!b64!"));
        assertNull(plugin.readAsBase64("sub"));

        // writerAppend, writerWrite, writerFlush, readerClose, writerClose
        assertTrue(plugin.writerAppend("stream.txt", null));
        assertTrue(plugin.writerWrite("AB"));
        assertTrue(plugin.writerFlush());
        assertTrue(plugin.writerWriteLine("C"));
        plugin.writerClose();
        assertEquals("ABC\n", Files.readString(tempDir.resolve("stream.txt"), StandardCharsets.UTF_8));

        assertTrue(plugin.reader("stream.txt", null));
        assertEquals("ABC", plugin.readerReadLine());
        plugin.readerClose();
        assertNull(plugin.readerReadLine());

        // User-chosen outside file allowlist works until close()
        Path outside = Files.createTempFile(tempDir.getParent(), "approved-outside", ".txt");
        try {
            Files.writeString(outside, "chosen", StandardCharsets.UTF_8);
            assertFalse(plugin.exists(outside.toString()));
            plugin.approvePath(outside);
            assertTrue(plugin.exists(outside.toString()));
            assertEquals("chosen", plugin.readAsText(outside.toString(), null));
            plugin.close();
            assertFalse(plugin.exists(outside.toString()));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void statLsDetailApprovedDirNavigationClearAndJsApiWork() throws IOException {
        Path sub = Files.createDirectory(tempDir.resolve("sub"));
        Files.writeString(sub.resolve("item.txt"), "hello", StandardCharsets.UTF_8);

        JsonObject fileStat = JsonParser.parseString(plugin.stat("sub/item.txt")).getAsJsonObject();
        assertTrue(fileStat.get("exists").getAsBoolean());
        assertTrue(fileStat.get("isFile").getAsBoolean());
        assertFalse(fileStat.get("isDirectory").getAsBoolean());
        assertEquals(5L, fileStat.get("size").getAsLong());
        assertEquals("item.txt", fileStat.get("name").getAsString());

        assertNull(plugin.stat("../escape.txt"));
        assertTrue(recorder.messages.contains("Incorrect file path [../escape.txt]"));

        JsonArray entries = JsonParser.parseString(plugin.lsDetail("sub")).getAsJsonArray();
        assertEquals(1, entries.size());
        JsonObject entry = entries.get(0).getAsJsonObject();
        assertEquals("item.txt", entry.get("name").getAsString());
        assertTrue(entry.get("isFile").getAsBoolean());
        assertEquals(5L, entry.get("size").getAsLong());

        // Approved outside directory grants scoped subtree access and clears on navigation
        Path outsideDir = Files.createTempDirectory(tempDir.getParent(), "approved-dir");
        Path outsideChild = Files.writeString(outsideDir.resolve("data.txt"), "outside-dir", StandardCharsets.UTF_8);
        try {
            assertFalse(plugin.exists(outsideChild.toString()));
            plugin.approveDirectory(outsideDir);
            assertTrue(plugin.exists(outsideChild.toString()));
            assertEquals("outside-dir", plugin.readAsText(outsideChild.toString(), null));
            assertFalse(plugin.exists(outsideDir.resolve("../escape.txt").toString()));

            assertEquals(outsideDir.toString(), plugin.cd(outsideDir.toString()));
            assertTrue(plugin.exists("data.txt"));
            assertFalse(plugin.exists("../escape.txt"));

            JsonObject status = JsonParser.parseString(plugin.status()).getAsJsonObject();
            assertEquals(1, status.get("approvedDirCount").getAsInt());

            plugin.state(Worker.State.SUCCEEDED);
            plugin.state(Worker.State.RUNNING);
            assertFalse(plugin.exists(outsideChild.toString()));
            assertEquals(tempDir.toString(), plugin.pwd());
        } finally {
            Files.deleteIfExists(outsideChild);
            Files.deleteIfExists(outsideDir);
        }

        PluginI18n.Bundle bundle = PluginI18n.bundle(File.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

        Object api = plugin.jsApi();
        assertTrue(api != null);
        Set<String> exposed = Arrays.stream(api.getClass().getMethods())
                .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertTrue(exposed.contains("stat"));
        assertTrue(exposed.contains("lsDetail"));
        assertTrue(exposed.contains("openMultiDialog"));
        assertTrue(exposed.contains("directoryDialog"));
        assertTrue(exposed.contains("status"));
        assertTrue(exposed.contains("lastError"));
        assertTrue(exposed.contains("close"));
        for (String hidden : List.of("initialize", "functionName", "state", "onLanguageChanged",
                "onThemeChanged", "jsApi")) {
            assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
        }
    }

    /**
     *
     */
    static class Recorder implements WebViewerPlugin {

        final Path webPath;
        final List<String> messages = new ArrayList<>();

        Recorder(Path webPath) {
            this.webPath = webPath;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "test";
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
            return List.of();
        }

        @Override
        public WebEngine webEngine() {
            return null;
        }

        @Override
        public Path webPath() {
            return webPath;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
        }

        @Override
        public void write(String name, String msg, boolean err) {
            messages.add(msg);
        }
    }

    @Test
    void approvedExternalSubdirRelativePathsRmAndReloadCleanupWork() throws IOException {
        Path externalDir = Files.createTempDirectory(tempDir.getParent(), "ext-approved-");
        try {
            Path subDir = Files.createDirectory(externalDir.resolve("sub"));
            Path nested = Files.writeString(subDir.resolve("nested.txt"), "hello-ext\n");
            Files.writeString(subDir.resolve("remove-me.txt"), "bye");

            plugin.approveDirectory(externalDir);
            assertEquals(subDir.toAbsolutePath().normalize().toString(),
                    plugin.cd(subDir.toAbsolutePath().normalize().toString()));
            assertTrue(plugin.exists("nested.txt"));
            assertEquals("hello-ext", plugin.readAsText("nested.txt", null));

            assertTrue(plugin.rm("remove-me.txt"));
            assertEquals(subDir.toAbsolutePath().normalize().toString(), plugin.pwd(),
                    "rm inside approved subdir must preserve current approved dir");

            assertEquals(externalDir.toAbsolutePath().normalize().toString(), plugin.cd(".."));
            assertEquals(subDir.toAbsolutePath().normalize().toString(), plugin.cd("sub"));

            assertTrue(plugin.reader(nested.toString(), null));
            plugin.state(Worker.State.SUCCEEDED);
            plugin.state(Worker.State.RUNNING);
            assertNull(plugin.readerReadLine(), "reload must close active reader");
            assertFalse(plugin.exists(nested.toString()), "reload must revoke external approvals");

            Files.createDirectories(tempDir.resolve("plugins"));
            Files.writeString(tempDir.resolve("plugins").resolve("Secret.jar"), "x");
            assertFalse(plugin.exists("plugins/Secret.jar"));
            assertFalse(plugin.isFile("plugins/Secret.jar"));
            assertFalse(plugin.isDirectory("plugins"));
            assertNull(plugin.stat("plugins/Secret.jar"));
            assertEquals(tempDir.toString(), plugin.cd("plugins"));
            assertFalse(plugin.ls().contains("plugins"));
            assertThrows(IOException.class, () -> plugin.lsDir("plugins"));
            assertThrows(IOException.class, () -> plugin.lsDetail("plugins"));
            assertThrows(IOException.class, () -> plugin.readAsText("plugins/Secret.jar", null));
            assertThrows(IOException.class, () -> plugin.readAsBase64("plugins/Secret.jar"));
            assertThrows(IOException.class, () -> plugin.reader("plugins/Secret.jar", null));
            assertThrows(IOException.class, () -> plugin.cp("plugins/Secret.jar", "copied.jar"));

            plugin.approvePath(tempDir.resolve("plugins").resolve("Secret.jar"));
            assertFalse(plugin.exists(tempDir.resolve("plugins").resolve("Secret.jar").toString()));

            assertThrows(IOException.class, () -> plugin.writeAsText("plugins/Secret.jar", "bad", null));
            assertThrows(IOException.class, () -> plugin.mv("plugins/Secret.jar", "moved.jar"));
            Files.writeString(tempDir.resolve("plain.txt"), "ok");
            assertThrows(IOException.class, () -> plugin.mv("plain.txt", "plugins/Here.jar"));
            assertThrows(IOException.class, () -> plugin.rm("plugins/Secret.jar"));
            String oversizedBase64 = "A".repeat((16 * 1024 * 1024 * 2) + 8);
            assertFalse(plugin.writeAsBase64("too-big.bin", oversizedBase64));
        } finally {
            try (var walk = Files.walk(externalDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @Test
    void symlinkToPluginsDirectoryIsBlocked() throws IOException {
        Path pluginsDir = Files.createDirectories(tempDir.resolve("plugins"));
        Files.writeString(pluginsDir.resolve("Secret.jar"), "x");
        Path pluginsLink = tempDir.resolve("plugins-link");
        try {
            Files.createSymbolicLink(pluginsLink, pluginsDir);
        } catch (UnsupportedOperationException | IOException ex) {
            Assumptions.assumeTrue(false, "symbolic links are not permitted: " + ex.getMessage());
        }
        assertFalse(plugin.ls().contains("plugins-link"));
        assertFalse(plugin.exists("plugins-link/Secret.jar"));
        assertThrows(IOException.class, () -> plugin.readAsText("plugins-link/Secret.jar", null));
        assertThrows(IOException.class, () -> plugin.writeAsText("plugins-link/Secret.jar", "bad", null));
    }
}
