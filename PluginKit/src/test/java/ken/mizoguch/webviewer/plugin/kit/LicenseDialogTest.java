package ken.mizoguch.webviewer.plugin.kit;

import java.nio.file.Path;
import java.util.List;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * test of the licenses shown to the page and shared theme helpers
 *
 * @author mizoguch-ken
 */
public class LicenseDialogTest {

    /* the constructor of the test, so the module of the kit gives no default one away */
    public LicenseDialogTest() {
    }

    @AfterEach
    public void cleanupThemeProperty() {
        System.clearProperty(PluginTheme.PROPERTY_THEME);
    }

    @Test
    public void theTextOfTheLicensesIsTheOneGiven() {
        LicenseDialog dialog = new LicenseDialog("the text of the licenses");

        assertEquals("the text of the licenses", dialog.text());
    }

    @Test
    public void noTextIsAnEmptyText() {
        LicenseDialog dialog = new LicenseDialog(null);

        assertEquals("", dialog.text());
    }

    /**
     * the licenses of a plug-in which holds no licenses.txt in its package : the plug-in is read
     * by the loader of the test, so no file of a jar of a plug-in is read here
     */
    private static class NoText extends LicenseDialog {
    }

    @Test
    public void aJarWhichHoldsNoTextOfTheLicensesShowsAnEmptyText() {
        assertEquals("", new NoText().text(), "the file licenses.txt of the package of the plug-in is not found");
    }

    @Test
    public void licenseSearchAndLineCountHelpersWork() {
        String sample = "Apache License\nVersion 2.0\napache commons-net";
        assertEquals(3, LicenseDialog.countLines(sample));
        assertEquals(0, LicenseDialog.countLines(""));
        assertEquals(0, LicenseDialog.countLines(null));

        List<int[]> matches = LicenseDialog.findMatches(sample, "apache");
        assertEquals(2, matches.size());
        assertArrayEquals(new int[]{0, 6}, matches.get(0));
        assertArrayEquals(new int[]{27, 33}, matches.get(1));
        assertTrue(LicenseDialog.findMatches(sample, "").isEmpty());
    }

    @Test
    public void pluginThemeResolvesNormalizedThemeFromHostOrProperty() {
        assertEquals(PluginTheme.THEME_LIGHT, PluginTheme.resolve());
        assertFalse(PluginTheme.isDark((WebViewerPlugin) null));

        System.setProperty(PluginTheme.PROPERTY_THEME, "DARK");
        assertEquals(PluginTheme.THEME_DARK, PluginTheme.resolve());
        assertTrue(PluginTheme.isDark((WebViewerPlugin) null));

        WebViewerPlugin lightHost = new WebViewerPlugin() {
            @Override
            public void initialize(WebViewerPlugin webViewer) {
            }

            @Override
            public String functionName() {
                return "stub";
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
                return null;
            }

            @Override
            public void writeStackTrace(String name, Throwable throwable) {
            }

            @Override
            public void write(String name, String msg, boolean err) {
            }

            @Override
            public String theme() {
                return PluginTheme.THEME_LIGHT;
            }

            @Override
            public String themeStylesheetUrl() {
                return "file:///host-light.css";
            }
        };
        assertEquals(PluginTheme.THEME_LIGHT, PluginTheme.resolve(lightHost));
        assertEquals("file:///host-light.css",
                PluginTheme.resolveHostStylesheetUrl(lightHost, PluginTheme.THEME_LIGHT));
        assertNull(PluginTheme.resolveHostStylesheetUrl(lightHost, PluginTheme.THEME_DARK));
        assertNotNull(PluginTheme.stylesheetUrl(PluginTheme.THEME_LIGHT));
        assertNotNull(PluginTheme.stylesheetUrl(PluginTheme.THEME_DARK));
        assertDoesNotThrow(() -> LicenseDialog.closeOpenDialogs(null));
        assertDoesNotThrow(() -> LicenseDialog.closeOpenDialogs(lightHost));

        WebViewerPlugin secondHost = new WebViewerPlugin() {
            @Override
            public void initialize(WebViewerPlugin webViewer) {
            }

            @Override
            public String functionName() {
                return "stub";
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
                return null;
            }

            @Override
            public void writeStackTrace(String name, Throwable throwable) {
            }

            @Override
            public void write(String name, String msg, boolean err) {
            }
        };
        Object k1 = LicenseDialog.dialogKeyForHost("same-dialog", lightHost);
        Object k2 = LicenseDialog.dialogKeyForHost("same-dialog", secondHost);
        assertEquals(LicenseDialog.dialogKeyForHost("same-dialog", lightHost), k1);
        assertNotEquals(k1, k2, "Popup host dialog key must not collide with parent host dialog key");

        HostRef ref = new HostRef();
        assertTrue(ref.isLocalOrigin(), "Detached HostRef defaults to local origin");
        ref.setWebViewer(secondHost);
        assertTrue(ref.isLocalOrigin());

        WebViewerPlugin remoteHost = new WebViewerPlugin() {
            @Override
            public void initialize(WebViewerPlugin webViewer) {
            }

            @Override
            public String functionName() {
                return "remote";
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
                return null;
            }

            @Override
            public boolean isLocalOrigin() {
                return false;
            }

            @Override
            public void writeStackTrace(String name, Throwable throwable) {
            }

            @Override
            public void write(String name, String msg, boolean err) {
            }
        };
        ref.setWebViewer(remoteHost);
        assertFalse(ref.isLocalOrigin(), "HostRef must forward host remote origin state");
    }
}
