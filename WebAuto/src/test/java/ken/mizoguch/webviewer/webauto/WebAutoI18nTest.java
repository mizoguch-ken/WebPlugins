package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javafx.concurrent.Worker.State;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WebAutoI18nTest {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{(\\d+)}");

    @TempDir
    Path tempDir;

    @AfterEach
    void restoreLocaleState() {
        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        Locale.setDefault(Locale.Category.DISPLAY, Locale.US);
    }

    private static Set<String> placeholders(String text) {
        Set<String> tokens = new HashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group(0));
        }
        return tokens;
    }

    @Test
    void bundleHasKeyAndPlaceholderParity() {
        assertFalse(WebAutoI18n.BUNDLE.englishKeys().isEmpty());
        assertEquals(WebAutoI18n.BUNDLE.englishKeys(), WebAutoI18n.BUNDLE.japaneseKeys());
        for (String key : WebAutoI18n.BUNDLE.englishKeys()) {
            String en = WebAutoI18n.BUNDLE.englishBundle().get(key);
            String ja = WebAutoI18n.BUNDLE.japaneseBundle().get(key);
            assertFalse(en.isBlank(), key);
            assertFalse(ja.isBlank(), key);
            assertEquals(placeholders(en), placeholders(ja), "Placeholder mismatch for " + key);
        }
    }

    @Test
    void runtimeMessagesFollowConfiguredAndHostLocales() {
        AtomicReference<Locale> hostLocale = new AtomicReference<>(Locale.US);
        WebViewerPlugin stub = new HostStub(tempDir, hostLocale);

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, PluginI18n.LANG_EN);
        assertEquals("Notification of an event is dropped", WebAutoI18n.get("webauto.event.dropped"));

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, PluginI18n.LANG_JA);
        assertEquals("イベントの通知が破棄されました", WebAutoI18n.get("webauto.event.dropped"));

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, "fr");
        assertEquals("Notification of an event is dropped", WebAutoI18n.get("webauto.event.dropped"));

        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        hostLocale.set(Locale.JAPAN);
        String jaUrlMsg = WebAutoI18n.get(stub, "webauto.policy.schemeBlocked", "file");
        assertTrue(jaUrlMsg.contains("file"));
        assertEquals(WebAutoI18n.get(Locale.JAPANESE, "webauto.policy.schemeBlocked", "file"), jaUrlMsg);

        hostLocale.set(Locale.US);
        assertEquals("Notification of an event is dropped", WebAutoI18n.get(stub, "webauto.event.dropped"));
    }

    private static final class HostStub implements WebViewerPlugin {

        private final Path webPath_;
        private final AtomicReference<Locale> locale_;

        private HostStub(Path webPath, AtomicReference<Locale> locale) {
            webPath_ = webPath;
            locale_ = locale;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "host";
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

        @Override
        public Locale locale() {
            return locale_.get();
        }
    }
}
