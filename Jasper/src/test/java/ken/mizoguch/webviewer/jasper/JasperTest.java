package ken.mizoguch.webviewer.jasper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
import net.sf.jasperreports.engine.JRException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for Jasper plugin.
 */
public class JasperTest {

    public JasperTest() {
    }

    @TempDir
    Path tempDir;

    private Recorder recorder_;
    private Jasper jasper_;

    @BeforeEach
    void setUp() {
        recorder_ = new Recorder(tempDir);
        jasper_ = new Jasper();
        jasper_.initialize(recorder_);
    }

    @AfterEach
    void clearPolicies() {
        System.clearProperty(Jasper.PROPERTY_ALLOW_REMOTE_ORIGIN);
        System.clearProperty(Jasper.PROPERTY_ALLOW_COMPILE);
    }

    @Test
    public void functionNameIsJasper() {
        assertEquals("jasper", jasper_.functionName());
    }

    @Test
    public void sandboxIsEnforcedEvenWhenWebPathIsNull() throws Exception {
        Jasper uninitialized = new Jasper();
        Recorder noRoot = new Recorder(null);
        uninitialized.initialize(noRoot);

        uninitialized.jrxml("report.jrxml");
        uninitialized.pdf("out.pdf");
        uninitialized.html("out.html");
        uninitialized.xml("out.xml");

        assertEquals(4, noRoot.messages_.size());
        for (String msg : noRoot.messages_) {
            assertTrue(msg.startsWith("Incorrect file path"), msg);
        }
    }

    @Test
    public void pathTraversalIsRejectedBeforeFillingReport() throws Exception {
        jasper_.pdf("../escape.pdf");
        jasper_.html("../escape.html");
        jasper_.xml("../escape.xml");

        assertEquals(3, recorder_.messages_.size());
        for (String msg : recorder_.messages_) {
            assertTrue(msg.startsWith("Incorrect file path"), msg);
        }
        assertFalse(recorder_.messages_.contains("No report"));
    }

    @Test
    public void compilerClasspathAndMissingPdfExtensionAreReportedCleanly() throws Exception {
        String cp = Jasper.buildCompilerClasspath();
        assertFalse(cp.isBlank(), "Compiler classpath must include plugin code source");

        jasper_.pdf("out.pdf");
        assertTrue(recorder_.messages_.contains("No report"));

        String jrxml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jasperReport name=\"pdfcheck\" pageWidth=\"300\" pageHeight=\"200\" "
                + "columnWidth=\"260\" leftMargin=\"20\" rightMargin=\"20\" topMargin=\"20\" bottomMargin=\"20\">\n"
                + "  <field name=\"item\" class=\"java.lang.String\"/>\n"
                + "  <detail><band height=\"20\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"240\" height=\"20\">"
                + "<expression><![CDATA[$F{item}]]></expression></element></band></detail>\n"
                + "</jasperReport>\n";
        Files.writeString(tempDir.resolve("pdfcheck.jrxml"), jrxml);
        jasper_.jrxml("pdfcheck.jrxml");
        jasper_.setCsvDataWithHeader("item\nRow1\n", true);

        JRException ex = assertThrows(JRException.class, () -> jasper_.pdf("out.pdf"));
        assertTrue(ex.getMessage().contains("jasperreports-pdf"), ex.getMessage());
        assertNotNull(jasper_.lastError());
        assertTrue(jasper_.lastError().contains("jasperreports-pdf"), jasper_.lastError());
    }

    @Test
    public void nonReportSerializedObjectThrowsJRException() throws IOException {
        Path badJasper = tempDir.resolve("not-a-report.jasper");
        try (ObjectOutputStream out = new ObjectOutputStream(Files.newOutputStream(badJasper))) {
            out.writeObject("not a report");
        }
        assertThrows(JRException.class, () -> jasper_.jasper("not-a-report.jasper"));
    }

    @Test
    public void parametersAndDataValidateInputs() throws Exception {
        jasper_.setParameters("[{\"title\":\"Report\",\"count\":5,\"enabled\":true}, 123]");
        jasper_.setParameters(null);
        assertEquals(List.of("Incorrect parameter"), recorder_.messages_);

        assertThrows(JsonSyntaxException.class, () -> jasper_.setParameters("{not-an-array"));

        jasper_.setJsonData(null);
        jasper_.setCsvData(null);
        assertEquals(3, recorder_.messages_.size());
        assertEquals("Incorrect data", recorder_.messages_.get(1));
        assertEquals("Incorrect data", recorder_.messages_.get(2));
    }

    @Test
    public void invalidPrinterNameIsRejectedBeforeFill() throws Exception {
        jasper_.print(null);
        jasper_.print("");
        jasper_.print("__no_such_printer_device__");

        assertEquals(List.of("Incorrect printer name", "Incorrect printer name", "Incorrect printer name"),
                recorder_.messages_);
        assertNotNull(jasper_.getPrintServices());
    }

    @Test
    public void closeClearsLoadedStateSafely() {
        jasper_.close();
        assertFalse(jasper_.hasReport());
        assertTrue(recorder_.messages_.isEmpty());
    }

    @Test
    public void compilesTemplateReusesDataAcrossExportsAndAcceptsObjectParameters() throws Exception {
        String jrxml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jasperReport name=\"sample\" pageWidth=\"595\" pageHeight=\"842\" "
                + "columnWidth=\"555\" leftMargin=\"20\" rightMargin=\"20\" topMargin=\"20\" bottomMargin=\"20\">\n"
                + "  <parameter name=\"title\" class=\"java.lang.String\"/>\n"
                + "  <parameter name=\"count\" class=\"java.lang.Integer\"/>\n"
                + "  <field name=\"item\" class=\"java.lang.String\"/>\n"
                + "  <title height=\"30\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"300\" height=\"20\">"
                + "<expression><![CDATA[$P{title} + \"#\" + $P{count}]]></expression></element></title>\n"
                + "  <detail><band height=\"20\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"300\" height=\"20\">"
                + "<expression><![CDATA[$F{item}]]></expression></element></band></detail>\n"
                + "</jasperReport>\n";
        Files.writeString(tempDir.resolve("sample.jrxml"), jrxml);

        assertFalse(jasper_.hasReport());
        assertTrue(jasper_.compile("sample.jrxml", "sample.jasper"));
        assertTrue(Files.exists(tempDir.resolve("sample.jasper")));
        assertFalse(jasper_.compile("../escape.jrxml", "sample.jasper"));
        assertFalse(jasper_.compile("sample.jrxml", "../escape.jasper"));

        jasper_.jasper("sample.jasper");
        assertTrue(jasper_.hasReport());

        jasper_.setParameters("{\"title\":\"Summary\",\"count\":7}");
        jasper_.setJsonDataWithSelect("{\"rows\":[{\"item\":\"Alpha\"},{\"item\":\"Beta\"}]}", "rows");

        jasper_.html("out.html");
        jasper_.xml("out.xml");
        jasper_.csv("out.csv");
        jasper_.xlsx("out.xlsx");
        jasper_.docx("out.docx");
        jasper_.text("out.txt");

        assertTrue(Files.size(tempDir.resolve("out.html")) > 0L);
        assertTrue(Files.size(tempDir.resolve("out.xml")) > 0L);
        assertTrue(Files.size(tempDir.resolve("out.csv")) > 0L);
        assertTrue(Files.size(tempDir.resolve("out.xlsx")) > 0L);
        assertTrue(Files.size(tempDir.resolve("out.docx")) > 0L);
        assertTrue(Files.size(tempDir.resolve("out.txt")) > 0L);
        String html = Files.readString(tempDir.resolve("out.html"));
        assertTrue(html.contains("Summary#7"));
        assertTrue(html.contains("Alpha"));
        assertTrue(html.contains("Beta"));

        jasper_.clearCsvData();
        jasper_.setCsvDataWithHeader("item\nGamma\n", true);
        jasper_.csv("out2.csv");
        assertTrue(Files.readString(tempDir.resolve("out2.csv")).contains("Gamma"));

        jasper_.clearData();
        // method should not throw regardless of whether a default printer exists
        jasper_.getDefaultPrintService();
    }

    @Test
    public void renderPageNestedParametersStatusAndJsApiWork() throws Exception {
        assertNull(jasper_.pageCount());
        assertNotNull(jasper_.lastError());

        String jrxml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jasperReport name=\"render\" pageWidth=\"300\" pageHeight=\"200\" "
                + "columnWidth=\"260\" leftMargin=\"20\" rightMargin=\"20\" topMargin=\"20\" bottomMargin=\"20\">\n"
                + "  <parameter name=\"meta\" class=\"java.util.Map\"/>\n"
                + "  <field name=\"item\" class=\"java.lang.String\"/>\n"
                + "  <title height=\"30\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"240\" height=\"20\">"
                + "<expression><![CDATA[$P{meta}.get(\"label\")]]></expression></element></title>\n"
                + "  <detail><band height=\"20\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"240\" height=\"20\">"
                + "<expression><![CDATA[$F{item}]]></expression></element></band></detail>\n"
                + "</jasperReport>\n";
        Files.writeString(tempDir.resolve("render.jrxml"), jrxml);
        jasper_.jrxml("render.jrxml");
        assertTrue(jasper_.hasReport());

        jasper_.setParameters("{\"meta\":{\"label\":\"Nested\",\"tags\":[\"a\",\"b\"]}}");
        jasper_.setCsvDataWithHeader("item\nRow1\n", true);

        Integer pages = jasper_.pageCount();
        assertEquals(1, pages);

        String base64 = jasper_.renderPageBase64(0, 1.0d);
        assertNotNull(base64);
        byte[] decoded = Base64.getDecoder().decode(base64);
        assertTrue(decoded.length > 8);
        assertEquals((byte) 0x89, decoded[0]);
        assertEquals((byte) 'P', decoded[1]);

        String dataUrl = jasper_.renderPageDataUrl(0, 1.0d);
        assertNotNull(dataUrl);
        assertTrue(dataUrl.startsWith("data:image/png;base64,"));

        assertNull(jasper_.renderPageBase64(-1, 1.0d));
        assertNull(jasper_.renderPageBase64(5, 1.0d));
        assertNull(jasper_.renderPageBase64(0, 0.0d));
        assertNull(jasper_.renderPageBase64(0, Double.NaN));
        assertNull(jasper_.renderPageBase64(0, 5.0d));
        assertNotNull(jasper_.lastError());

        JsonObject status = JsonParser.parseString(jasper_.status()).getAsJsonObject();
        assertTrue(status.get("reportLoaded").getAsBoolean());
        assertEquals(1, status.get("parameterCount").getAsInt());
        assertTrue(status.get("hasData").getAsBoolean());
        assertEquals("csv", status.get("dataKind").getAsString());

        PluginI18n.Bundle bundle = PluginI18n.bundle(Jasper.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

        Object api = jasper_.jsApi();
        assertNotNull(api);
        Set<String> exposed = Arrays.stream(api.getClass().getMethods())
                .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertTrue(exposed.contains("pageCount"));
        assertTrue(exposed.contains("renderPageBase64"));
        assertTrue(exposed.contains("renderPageDataUrl"));
        assertTrue(exposed.contains("status"));
        assertTrue(exposed.contains("lastError"));
        assertTrue(exposed.contains("close"));
        for (String hidden : List.of("initialize", "functionName", "state", "onLanguageChanged",
                "onThemeChanged", "jsApi", "popupPolicy", "createPopupInstance", "isLocalOrigin")) {
            assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
        }

        // plugins/ path isolation
        Files.createDirectories(tempDir.resolve("plugins"));
        Files.writeString(tempDir.resolve("plugins").resolve("secret.jrxml"), jrxml);
        assertFalse(jasper_.compile("plugins/secret.jrxml", "out.jasper"));
        jasper_.jasper("plugins/secret.jasper");
        assertTrue(recorder_.messages_.stream().anyMatch(m -> m.startsWith("Incorrect file path")));

        // ObjectInputFilter rejects unsafe gadget class
        Path badGadget = tempDir.resolve("gadget.jasper");
        try (ObjectOutputStream out = new ObjectOutputStream(Files.newOutputStream(badGadget))) {
            out.writeObject(new java.io.File("secret.txt"));
        }
        assertThrows(JRException.class, () -> jasper_.jasper("gadget.jasper"));

        // Navigation reset clears report, parameters, and data
        assertTrue(jasper_.hasReport());
        jasper_.state(Worker.State.SCHEDULED);
        assertFalse(jasper_.hasReport());
        JsonObject cleared = JsonParser.parseString(jasper_.status()).getAsJsonObject();
        assertFalse(cleared.get("reportLoaded").getAsBoolean());
        assertEquals(0, cleared.get("parameterCount").getAsInt());
        assertFalse(cleared.get("hasData").getAsBoolean());
    }

    @Test
    public void originCompilePolicyXxeRejectionStateResetAndPopupPolicyWork() throws Exception {
        assertEquals(WebViewerPlugin.PopupPolicy.ISOLATED, jasper_.popupPolicy());

        String validJrxml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jasperReport name=\"policycheck\" pageWidth=\"300\" pageHeight=\"200\" "
                + "columnWidth=\"260\" leftMargin=\"20\" rightMargin=\"20\" topMargin=\"20\" bottomMargin=\"20\" "
                + "whenNoDataType=\"AllSectionsNoDetail\">\n"
                + "  <property name=\"com.example.label\" value=\"A &amp; B &lt; C &gt; D\"/>\n"
                + "  <title height=\"30\">"
                + "<element kind=\"staticText\" x=\"0\" y=\"0\" width=\"240\" height=\"20\">"
                + "<text>A &amp; B &lt; C &gt; D</text></element>"
                + "</title>\n"
                + "</jasperReport>\n";
        Files.writeString(tempDir.resolve("valid.jrxml"), validJrxml);
        assertTrue(jasper_.compile("valid.jrxml", "valid.jasper"));
        jasper_.jrxml("valid.jrxml");
        assertTrue(jasper_.hasReport());
        jasper_.html("entities.html");
        String entitiesHtml = Files.readString(tempDir.resolve("entities.html"));
        assertTrue(entitiesHtml.contains("A &amp; B &lt; C &gt; D"), entitiesHtml);
        jasper_.xml("entities.xml");
        String entitiesXml = Files.readString(tempDir.resolve("entities.xml"));
        assertTrue(entitiesXml.contains("A & B < C > D"), entitiesXml);

        // Detached Jasper fails closed for local-origin check
        Jasper detached = new Jasper();
        assertFalse(detached.isLocalOrigin());
        assertThrows(JRException.class, () -> detached.jrxml("valid.jrxml"));
        assertThrows(JRException.class, () -> detached.jasper("valid.jasper"));
        assertFalse(detached.compile("valid.jrxml", "detached.jasper"));

        // Remote origin is blocked by default for jasper, jrxml, and compile
        recorder_.localOrigin_ = false;
        assertThrows(JRException.class, () -> jasper_.jrxml("valid.jrxml"));
        assertNotNull(jasper_.lastError());
        assertThrows(JRException.class, () -> jasper_.jasper("valid.jasper"));
        assertFalse(jasper_.compile("valid.jrxml", "blocked-remote.jasper"));

        System.setProperty(Jasper.PROPERTY_ALLOW_REMOTE_ORIGIN, "true");
        jasper_.jasper("valid.jasper");
        assertTrue(jasper_.hasReport());
        System.clearProperty(Jasper.PROPERTY_ALLOW_REMOTE_ORIGIN);
        recorder_.localOrigin_ = true;

        // Disabling compile blocks .jrxml/.compile while precompiled .jasper still works
        System.setProperty(Jasper.PROPERTY_ALLOW_COMPILE, "false");
        assertThrows(JRException.class, () -> jasper_.jrxml("valid.jrxml"));
        assertFalse(jasper_.compile("valid.jrxml", "blocked-compile.jasper"));
        jasper_.jasper("valid.jasper");
        assertTrue(jasper_.hasReport());
        System.clearProperty(Jasper.PROPERTY_ALLOW_COMPILE);

        // DTD / XXE payload in JRXML is rejected by StAX pre-validation before JRXmlLoader
        String xxeJrxml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<jasperReport name=\"xxe\" pageWidth=\"300\" pageHeight=\"200\" "
                + "columnWidth=\"260\" leftMargin=\"20\" rightMargin=\"20\" topMargin=\"20\" bottomMargin=\"20\">\n"
                + "  <detail><band height=\"20\"><element kind=\"textField\" x=\"0\" y=\"0\" width=\"240\" height=\"20\">"
                + "<expression><![CDATA[\"&xxe;\"]]></expression></element></band></detail>\n"
                + "</jasperReport>\n";
        Files.writeString(tempDir.resolve("xxe.jrxml"), xxeJrxml);
        assertThrows(JRException.class, () -> jasper_.jrxml("xxe.jrxml"));
        assertThrows(JRException.class, () -> jasper_.compile("xxe.jrxml", "xxe.jasper"));

        // CANCELLED worker state clears report, parameters, and data
        jasper_.setParameters("{\"p\":\"v\"}");
        jasper_.state(Worker.State.CANCELLED);
        assertFalse(jasper_.hasReport());
        assertEquals(0, JsonParser.parseString(jasper_.status()).getAsJsonObject().get("parameterCount").getAsInt());
    }

    private static final class Recorder implements WebViewerPlugin {

        private final Path webPath_;
        private final List<String> messages_ = new ArrayList<>();
        private boolean localOrigin_ = true;

        private Recorder(Path webPath) {
            webPath_ = webPath;
        }

        @Override
        public boolean isLocalOrigin() {
            return localOrigin_;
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
            return webPath_;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
        }

        @Override
        public void write(String name, String msg, boolean err) {
            messages_.add(msg);
        }
    }
}
