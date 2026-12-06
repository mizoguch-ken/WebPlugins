package ken.mizoguch.webviewer.printer;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 * @author mizoguch-ken
 */
class PrinterTest {

    @TempDir
    Path tempDir;

    Recorder recorder;
    Printer plugin;

    @BeforeEach
    void setUp() {
        recorder = new Recorder(tempDir);
        plugin = new Printer();
        plugin.initialize(recorder);
    }

    @Test
    void thePrintersOfTheComputerAreAnsweredAsJson() {
        String names = plugin.printers();
        String[] printers = new Gson().fromJson(names, String[].class);

        assertNotNull(printers);
        for (String name : printers) {
            assertTrue(name.length() > 0);
        }
        if (printers.length > 0) {
            // a printer of the computer is chosen by its name
            assertTrue(plugin.setPrinter(printers[0]));
            assertEquals(printers[0], plugin.printer());
        } else {
            assertNull(plugin.printer());
            assertEquals("[]", names);
        }
    }

    @Test
    void anUnknownPrinterIsRefused() {
        assertFalse(plugin.setPrinter("no such printer of the computer"));
        assertEquals(List.of("Incorrect printer name [no such printer of the computer]"),
                recorder.messages);
    }

    @Test
    void aPrinterOfAnOtherDirectoryIsRefused() {
        // the page reads the printers by their name only : a name which is not a printer of the
        // computer is refused, whatever it holds
        assertFalse(plugin.setPrinter(""));
        assertTrue(plugin.setPrinter(null));
        assertTrue(recorder.messages.contains("Incorrect printer name []"));
    }

    @Test
    void aPaperOfThePrinterIsChosenByName() {
        String[] papers = new Gson().fromJson(plugin.papers(), String[].class);

        if ((papers == null) || (papers.length == 0)) {
            // the computer holds no printer, or the printer answers no paper
            assertFalse(plugin.setPaper("A4"));
            assertTrue(recorder.messages.contains("Printer not found"));
            return;
        }
        assertTrue(plugin.setPaper(papers[0]));
        assertEquals(papers[0], plugin.paper());
    }

    @Test
    void anUnknownPaperIsRefused() {
        String[] papers = new Gson().fromJson(plugin.papers(), String[].class);
        int before = recorder.messages.size();

        assertFalse(plugin.setPaper("NO_SUCH_PAPER_AT_ALL"));
        assertEquals(before + 1, recorder.messages.size());
        if ((papers != null) && (papers.length > 0)) {
            assertTrue(recorder.messages.contains("Incorrect paper name [NO_SUCH_PAPER_AT_ALL]"));
        }
    }

    @Test
    void theWayOfThePaperIsReadByName() {
        assertTrue(plugin.setOrientation("landscape"));
        assertEquals("landscape", plugin.orientation());
        assertTrue(plugin.setOrientation("REVERSE_PORTRAIT"));
        assertEquals("reverse_portrait", plugin.orientation());

        assertFalse(plugin.setOrientation("sideways"));
        assertTrue(recorder.messages.contains("Incorrect orientation [sideways]"));

        // the page leaves the way of the paper to the printer
        assertTrue(plugin.setOrientation(null));
    }

    @Test
    void theSidesAndTheColorAreRefusedByName() {
        assertFalse(plugin.setSides("no_sides_at_all"));
        assertTrue(recorder.messages.contains("Incorrect sides [no_sides_at_all]"));

        String sides = plugin.sides();

        if (sides != null) {
            // the printer of the computer answers its own sides : the page may keep them
            assertTrue(plugin.setSides(sides));
        }
        if (plugin.setColor(Boolean.FALSE).booleanValue()) {
            assertEquals("monochrome", plugin.color());
        }
        if (plugin.setColor(Boolean.TRUE).booleanValue()) {
            assertEquals("color", plugin.color());
        }
        assertTrue(plugin.setColor(null));
    }

    @Test
    void theCopiesOfAPrintAreRefused() {
        assertEquals(1, plugin.copies());

        assertFalse(plugin.setCopies(0));
        assertFalse(plugin.setCopies(-2));
        assertFalse(plugin.setCopies(100000));
        assertEquals(1, plugin.copies());
        assertTrue(recorder.messages.contains("Incorrect copies [0]"));
    }

    @Test
    void aRangeOfPagesOfAnIncorrectNumberIsRefused() {
        assertFalse(plugin.setPageRange(0, 5));
        assertFalse(plugin.setPageRange(5, 1));
        assertTrue(plugin.setPageRange(null, null));
        assertTrue(recorder.messages.contains("Incorrect page range [0-5]"));
    }

    @Test
    void anIncorrectMarginIsRefused() {
        assertFalse(plugin.setMargin(Double.valueOf(-1d), Double.valueOf(10d),
                Double.valueOf(10d), Double.valueOf(10d)));
        assertFalse(plugin.setMargin(Double.valueOf(1000d), Double.valueOf(10d),
                Double.valueOf(10d), Double.valueOf(10d)));
        assertTrue(plugin.setMargin(Double.valueOf(20d), Double.valueOf(15d),
                Double.valueOf(20d), Double.valueOf(15d)));

        String info = plugin.info();

        assertTrue(info.contains("\"margin\""));
        assertTrue(info.contains("\"top\":20.0"));
        assertTrue(recorder.messages.contains("Incorrect margin [-1.0]"));
    }

    @Test
    void theInfoOfThePlugInIsJson() {
        String info = plugin.info();

        assertTrue(info.startsWith("{"));
        assertTrue(info.endsWith("}"));
        assertTrue(info.contains("\"work\":\"idle\""));
        assertTrue(info.contains("\"copies\":1"));
        assertTrue(info.contains("\"chosen\":null"));
    }

    @Test
    void aPrintWithoutAWindowIsRefused() throws Exception {
        Files.write(tempDir.resolve("page.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});

        assertFalse(plugin.print());
        assertFalse(plugin.printText("a text of the page"));
        assertFalse(plugin.printImage("page.png"));
        assertFalse(plugin.printDialog());

        // the paper is written in a thread of the page : a plug-in which holds no window of the
        // WebViewer gives no paper to a printer
        assertEquals(List.of("The plug-in holds no window of the page",
                "The plug-in holds no window of the page",
                "The plug-in holds no window of the page",
                "The plug-in holds no window of the page"), recorder.messages);
        assertTrue(plugin.isIdle());
        assertNull(plugin.result());
    }

    @Test
    void anImageOutOfTheDirectoryOfThePageIsRefused() {
        assertFalse(plugin.printImage("../escape.png"));
        assertFalse(plugin.printImage(null));
        assertFalse(plugin.printImage("no-such-image.png"));
        assertTrue(recorder.messages.contains("Incorrect file path [../escape.png]"));
        assertTrue(recorder.messages.contains("File not found [no-such-image.png]"));
    }

    @Test
    void nonFiniteMarginAndDirectoryImageAreRefused() throws Exception {
        assertFalse(plugin.setMargin(Double.NaN, 10d, 10d, 10d));
        assertFalse(plugin.setMargin(Double.POSITIVE_INFINITY, 10d, 10d, 10d));
        assertTrue(recorder.messages.contains("Incorrect margin [NaN]"));

        Files.createDirectory(tempDir.resolve("subdir"));
        assertFalse(plugin.printImage("subdir"));
        assertTrue(recorder.messages.contains("File not found [subdir]"));
    }

    @Test
    void anIncorrectTextIsRefused() {
        assertFalse(plugin.printText(null));
        assertFalse(plugin.printText("   "));
        assertEquals(List.of("The page gives no text to print", "The page gives no text to print"),
                recorder.messages);
    }

    @Test
    void aPrintWhichDoesNotRunIsNotStopped() {
        assertFalse(plugin.stop());
        assertEquals(List.of("The plug-in prints nothing to stop"), recorder.messages);
    }

    @Test
    void closingWithoutAPrintIsHarmless() {
        plugin.close();
        plugin.close();
        assertTrue(recorder.messages.isEmpty());
    }

    @Test
    void aTextOfThePageIsCutIntoLines() {
        assertEquals(List.of("one", "two", "three"), PrintPages.lines("one\ntwo\nthree"));
        assertEquals(List.of("one", "two"), PrintPages.lines("one\r\ntwo"));
        assertEquals(List.of("one", "", "two"), PrintPages.lines("one\n\ntwo"));
        assertTrue(PrintPages.lines("").isEmpty());
        assertTrue(PrintPages.lines(null).isEmpty());

        // a line longer than the paper is cut : a text which goes out of the paper is not printed
        assertEquals(List.of("abcdef", "ghij"), PrintPages.read("abcdefghij", 6));
        assertTrue(PrintPages.read("", 6).isEmpty());
        assertTrue(PrintPages.cut(PrintPages.lines("one"), 0).isEmpty());
    }

    @Test
    void theLinesOfATextAreCutIntoPages() {
        // a paper of 500 points holds the lines of characters of 10 points which fit in it
        assertEquals(31, PrintPages.linesPerPage(500d, 10d));
        assertEquals(0, PrintPages.linesPerPage(0d, 10d));
        assertEquals(0, PrintPages.linesPerPage(500d, 0d));

        List<String> lines = PrintPages.lines("1\n2\n3\n4\n5");
        List<List<String>> pages = PrintPages.pages(lines, 2);

        assertEquals(3, pages.size());
        assertEquals(List.of("1", "2"), pages.get(0));
        assertEquals(List.of("5"), pages.get(2));
        // a paper which holds many lines keeps the text on one page
        assertEquals(1, PrintPages.pages(lines, 96).size());
        assertTrue(PrintPages.pages(lines, 0).isEmpty());
    }

    @Test
    void theEndOfAPrintIsReadAfterTheWorkOfThePage() {
        // a page which reads no notification still reads the state of the plug-in
        plugin.setNotifyDone("done");
        plugin.setNotifyDone("not a name of a function!");
        assertTrue(plugin.isIdle());
        assertEquals(1, recorder.messages.size());
        assertTrue(recorder.messages.contains("Incorrect script function name"));
    }

    @Test
    void capabilityGettersLayoutSettingsResetAndNewPrintGuardsWork() throws Exception {
        assertNull(plugin.margin());
        assertTrue(plugin.setMargin(12d, 10d, 12d, 10d));
        String marginJson = plugin.margin();
        assertNotNull(marginJson);
        assertTrue(marginJson.contains("\"top\":12.0"));

        assertNull(plugin.pageRange());
        Printer pluginNoWindow = new Printer();
        pluginNoWindow.initialize(recorder);
        assertNotNull(pluginNoWindow.supportedSides());
        assertNotNull(pluginNoWindow.supportedColors());
        assertNotNull(pluginNoWindow.supportsPageRanges());

        assertEquals("printer", plugin.jobName());
        assertFalse(plugin.setJobName("  "));
        assertEquals("printer", plugin.jobName());
        assertTrue(plugin.setJobName("Invoice #1"));
        assertEquals("Invoice #1", plugin.jobName());
        assertTrue(plugin.setJobName(null));
        assertEquals("printer", plugin.jobName());

        assertEquals(11d, plugin.fontSize());
        assertFalse(plugin.setFontSize(Double.NaN));
        assertFalse(plugin.setFontSize(0d));
        assertFalse(plugin.setFontSize(200d));
        assertTrue(plugin.setFontSize(14d));
        assertEquals(14d, plugin.fontSize());

        assertEquals(96, plugin.lineWidth());
        assertFalse(plugin.setLineWidth(0));
        assertFalse(plugin.setLineWidth(2000));
        assertTrue(plugin.setLineWidth(72));
        assertEquals(72, plugin.lineWidth());

        assertTrue(plugin.reset());
        assertNull(plugin.margin());
        assertNull(plugin.pageRange());
        assertEquals("printer", plugin.jobName());
        assertEquals(11d, plugin.fontSize());
        assertEquals(96, plugin.lineWidth());

        Files.writeString(tempDir.resolve("doc.txt"), "hello printer");
        Files.createDirectory(tempDir.resolve("folder"));
        assertFalse(plugin.printTextFile("../escape.txt", null));
        assertFalse(plugin.printTextFile("folder", null));
        assertFalse(plugin.printTextFile("doc.txt", "NO-SUCH-CHARSET"));
        // valid file, rejected because test recorder has no window stage
        assertFalse(plugin.printTextFile("doc.txt", null));
        assertFalse(plugin.printWebPage());
        assertFalse(plugin.printWebPageDialog());
        assertFalse(plugin.pageSetupDialog());

        Files.createDirectories(tempDir.resolve("plugins"));
        Files.writeString(tempDir.resolve("plugins").resolve("secret.txt"), "secret");
        Files.write(tempDir.resolve("plugins").resolve("secret.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});
        assertFalse(plugin.printTextFile("plugins/secret.txt", null));
        assertFalse(plugin.printImage("plugins/secret.png"));
        Files.write(tempDir.resolve("too-large.txt"), new byte[(4 * 1024 * 1024) + 1]);
        assertFalse(plugin.printTextFile("too-large.txt", null));
    }

    @Test
    void cjkDisplayWidthWrappingFitScaleFontFamilyAndJsApiWork() {
        assertEquals(2, PrintPages.displayWidth('あ'));
        assertEquals(2, PrintPages.displayWidth('漢'));
        assertEquals(1, PrintPages.displayWidth('A'));
        assertEquals(0, PrintPages.displayWidth('\u0301'));

        List<String> wrapped = PrintPages.readByDisplayWidth("あいうえおABC", 6);
        assertEquals(List.of("あいう", "えおAB", "C"), wrapped);

        assertEquals(0.5d, PrintPages.computeFitScale(1000d, 500d, 500d, 500d), 1.0e-6d);
        assertEquals(1.0d, PrintPages.computeFitScale(200d, 100d, 500d, 500d), 1.0e-6d);
        assertEquals(1.0d, PrintPages.computeFitScale(0d, 100d, 500d, 500d), 1.0e-6d);

        assertNull(plugin.fontFamily());
        assertFalse(plugin.setFontFamily("   "));
        assertNotNull(plugin.lastError());
        assertTrue(plugin.setFontFamily("Monospaced"));
        assertEquals("Monospaced", plugin.fontFamily());

        assertFalse(plugin.fitToPage());
        assertTrue(plugin.setFitToPage(Boolean.TRUE));
        assertTrue(plugin.fitToPage());

        JsonObject info = JsonParser.parseString(plugin.info()).getAsJsonObject();
        assertEquals("Monospaced", info.get("fontFamily").getAsString());
        assertTrue(info.get("fitToPage").getAsBoolean());

        JsonObject status = JsonParser.parseString(plugin.status()).getAsJsonObject();
        assertFalse(status.get("working").getAsBoolean());
        assertEquals("Monospaced", status.get("fontFamily").getAsString());
        assertTrue(status.get("fitToPage").getAsBoolean());

        assertTrue(plugin.reset());
        assertNull(plugin.fontFamily());
        assertFalse(plugin.fitToPage());

        PluginI18n.Bundle bundle = PluginI18n.bundle(Printer.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

        Object api = plugin.jsApi();
        assertNotNull(api);
        Set<String> exposed = Arrays.stream(api.getClass().getMethods())
                .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertTrue(exposed.contains("printWebPageDialog"));
        assertTrue(exposed.contains("setFontFamily"));
        assertTrue(exposed.contains("setFitToPage"));
        assertTrue(exposed.contains("status"));
        assertTrue(exposed.contains("lastError"));
        assertTrue(exposed.contains("close"));
        for (String hidden : List.of("initialize", "functionName", "state", "onLanguageChanged",
                "onThemeChanged", "jsApi")) {
            assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
        }

        plugin.close();
        assertNull(plugin.stage());
        assertTrue(plugin.isIdle());
        plugin.close();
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
}
