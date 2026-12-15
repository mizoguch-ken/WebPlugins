package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfficeI18nTest {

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
        assertFalse(OfficeI18n.BUNDLE.englishKeys().isEmpty());
        assertEquals(OfficeI18n.BUNDLE.englishKeys(), OfficeI18n.BUNDLE.japaneseKeys());
        for (String key : OfficeI18n.BUNDLE.englishKeys()) {
            String en = OfficeI18n.BUNDLE.englishBundle().get(key);
            String ja = OfficeI18n.BUNDLE.japaneseBundle().get(key);
            assertFalse(en.isBlank(), key);
            assertFalse(ja.isBlank(), key);
            assertEquals(placeholders(en), placeholders(ja), "Placeholder mismatch for " + key);
        }
    }

    @Test
    void runtimeMessagesFollowConfiguredAndHostLocales() {
        AtomicReference<Locale> hostLocale = new AtomicReference<>(Locale.US);
        WebViewerPlugin stub = new OfficeTestSupport.HostStub(tempDir, hostLocale);

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, PluginI18n.LANG_EN);
        assertEquals("Unknown error", OfficeI18n.get("office.error.unknown"));

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, PluginI18n.LANG_JA);
        assertEquals("不明なエラー", OfficeI18n.get("office.error.unknown"));

        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        hostLocale.set(Locale.JAPAN);
        String jaMsg = OfficeI18n.get(stub, "office.excel.sheetNotFound", "Data");
        assertTrue(jaMsg.contains("Data"));
        assertEquals(OfficeI18n.get(Locale.JAPANESE, "office.excel.sheetNotFound", "Data"), jaMsg);

        hostLocale.set(Locale.US);
        assertEquals("Unknown error", OfficeI18n.get(stub, "office.error.unknown"));
    }
}
