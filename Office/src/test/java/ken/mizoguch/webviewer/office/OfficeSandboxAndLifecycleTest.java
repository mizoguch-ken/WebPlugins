package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfficeSandboxAndLifecycleTest {

    @TempDir
    Path tempDir;

    @Test
    void jsApiEncapsulatesHostLifecycleAndIsolatesPopups() {
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            assertEquals("office", office.functionName());
            assertEquals(WebViewerPlugin.PopupPolicy.ISOLATED, office.popupPolicy());

            Object jsApi = office.jsApi();
            Set<String> publicMethods = Stream.of(jsApi.getClass().getDeclaredMethods())
                    .filter(m -> Modifier.isPublic(m.getModifiers()))
                    .map(Method::getName)
                    .collect(Collectors.toSet());

            assertEquals(Set.of(
                    "licenses", "version", "lastError", "status",
                    "inspect", "extractText", "extractImages", "encrypt", "decrypt",
                    "excel", "word", "pptx", "template", "macro", "tools"),
                    publicMethods);
            assertFalse(publicMethods.contains("initialize"));
            assertFalse(publicMethods.contains("state"));
            assertFalse(publicMethods.contains("close"));
            assertFalse(publicMethods.contains("webEngine"));
            assertFalse(publicMethods.contains("webPath"));

            assertEquals("2026.10.11", ((Office.JsApi) jsApi).version());
            JsonObject status = OfficeTestSupport.parse(((Office.JsApi) jsApi).status());
            assertEquals("2026.10.11", status.get("version").getAsString());
            assertTrue(status.get("initialized").getAsBoolean());
            assertTrue(status.get("localOrigin").getAsBoolean());
            assertTrue(status.has("macroAllowed"));
        } finally {
            office.close();
        }
        assertNull(office.lastError());
    }

    @Test
    void blocksDirectoryTraversalPluginsDirAndUnsupportedExtensions() throws Exception {
        Path webRoot = tempDir.resolve("web");
        Path pluginsDir = webRoot.resolve("plugins");
        Files.createDirectories(pluginsDir);
        Files.writeString(pluginsDir.resolve("secret.xlsx"), "not-allowed");

        Office office = OfficeTestSupport.newOffice(webRoot);
        try {
            // 1. Traversal outside webRoot
            JsonObject traversalWrite = OfficeTestSupport.parse(
                    office.excel().create("../escape.xlsx", "{}"));
            assertFalse(traversalWrite.get("ok").getAsBoolean());
            assertNotNull(office.lastError());

            // 2. Access inside web/plugins/
            JsonObject pluginsWrite = OfficeTestSupport.parse(
                    office.excel().create("plugins/hacked.xlsx", "{}"));
            assertFalse(pluginsWrite.get("ok").getAsBoolean());

            JsonObject pluginsRead = OfficeTestSupport.parse(
                    office.excel().info("plugins/secret.xlsx"));
            assertFalse(pluginsRead.get("ok").getAsBoolean());

            // 3. Unsupported extension
            JsonObject badExt = OfficeTestSupport.parse(
                    office.excel().create("out/test.exe", "{}"));
            assertFalse(badExt.get("ok").getAsBoolean());

            // 4. extractImages rejects plugins directory and path traversal output directories
            assertTrue(OfficeTestSupport.parse(
                    office.excel().create("out/src.xlsx", "{\"sheets\":[{\"name\":\"S1\",\"rows\":[[\"Ok\"]]}]}"))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(
                    office.extractImages("out/src.xlsx", "plugins/extracted", null)).get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(
                    office.extractImages("out/src.xlsx", "../escaped_dir", null)).get("ok").getAsBoolean());
        } finally {
            office.close();
        }
    }

    @Test
    void blocksSymlinkEscapeOutsideWebPath() throws Exception {
        Path webRoot = tempDir.resolve("web");
        Path outside = tempDir.resolve("outside.xlsx");
        Files.createDirectories(webRoot);
        Files.writeString(outside, "outside");

        Path link = webRoot.resolve("link.xlsx");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException ex) {
            Assumptions.assumeTrue(false, "Symbolic links require elevated privilege on this OS: " + ex.getMessage());
            return;
        }

        Office office = OfficeTestSupport.newOffice(webRoot);
        try {
            JsonObject res = OfficeTestSupport.parse(office.excel().info("link.xlsx"));
            assertFalse(res.get("ok").getAsBoolean());
        } finally {
            office.close();
        }
    }

    @Test
    void operationsSucceedUnderForeignThreadContextClassLoader() {
        Office office = OfficeTestSupport.newOffice(tempDir);
        Thread current = Thread.currentThread();
        ClassLoader previous = current.getContextClassLoader();
        current.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        try {
            JsonObject xl = OfficeTestSupport.parse(
                    office.excel().create("tccl/book.xlsx",
                            "{\"sheets\":[{\"name\":\"S1\",\"rows\":[[\"A\",1]]}]}"));
            assertTrue(xl.get("ok").getAsBoolean());

            JsonObject doc = OfficeTestSupport.parse(
                    office.word().create("tccl/doc.docx",
                            "{\"blocks\":[{\"type\":\"paragraph\",\"text\":\"Hello\"}]}"));
            assertTrue(doc.get("ok").getAsBoolean());

            JsonObject ppt = OfficeTestSupport.parse(
                    office.pptx().create("tccl/deck.pptx",
                            "{\"slides\":[{\"title\":\"Slide 1\"}]}"));
            assertTrue(ppt.get("ok").getAsBoolean());

            assertTrue(OfficeTestSupport.parse(office.excel().readSheet("tccl/book.xlsx", "S1", null))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(office.word().read("tccl/doc.docx", null))
                    .get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(office.pptx().read("tccl/deck.pptx", null))
                    .get("ok").getAsBoolean());
        } finally {
            current.setContextClassLoader(previous);
            office.close();
        }
    }
}
