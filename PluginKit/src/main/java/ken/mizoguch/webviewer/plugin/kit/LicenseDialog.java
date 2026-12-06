package ken.mizoguch.webviewer.plugin.kit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * the licenses of the libraries a plug-in ships with : the WebViewer shows them when the page
 * asks the plug-in for them.<br>
 *
 * The text of the licenses belongs to the plug-in, because it is the plug-in which knows the
 * libraries its jar holds. The plug-in gives the text to this class, which only shows it, so the
 * plug-in does not write the window of the dialog again.<br>
 *
 * A plug-in which keeps its licenses in a class of its own extends this class and gives the text
 * to the constructor, so the page keeps calling the class of the plug-in.
 *
 * @author mizoguch-ken
 */
public class LicenseDialog {

    /**
     * the name of the file of the package of a plug-in which holds the text of its licenses
     */
    private static final String LICENSES_FILE = "licenses.txt";
    private static final double DEFAULT_WIDTH = 680.0;
    private static final double DEFAULT_HEIGHT = 460.0;
    private static final double MIN_WIDTH = 440.0;
    private static final double MIN_HEIGHT = 320.0;

    private static final Map<Object, DialogEntry> OPEN_DIALOGS = new LinkedHashMap<>();

    private final String licenses_;

    private static final class DialogEntry {

        private final Stage stage;
        private WebViewerPlugin host;
        private final Runnable refreshLocale;
        private final Consumer<String> applyTheme;
        private List<int[]> matches = List.of();
        private int matchIndex = -1;
        private boolean copied;

        private DialogEntry(Stage stage, WebViewerPlugin host,
                Runnable refreshLocale, Consumer<String> applyTheme) {
            this.stage = stage;
            this.host = host;
            this.refreshLocale = refreshLocale;
            this.applyTheme = applyTheme;
        }
    }

    /**
     * the licenses of a plug-in kept in the jar of the plug-in : the text is read in the file
     * licenses.txt of the package of the class of the plug-in.<br>
     * The WebViewer loads a plug-in jar with a loader of its own, so a plug-in reads the file of
     * its own jar and not the file of an other plug-in of the same package.
     */
    protected LicenseDialog() {
        licenses_ = licensesText(getClass());
    }

    /**
     * the licenses to show
     *
     * @param licenses the text of the licenses
     */
    public LicenseDialog(String licenses) {
        licenses_ = (licenses == null) ? "" : licenses;
    }

    /**
     * the text of the licenses of the jar which loaded a class of the plug-in
     *
     * @param owner the class of the plug-in, the class of its licenses
     * @return the text of the file of the package of the class, an empty text when the jar holds
     * no such file
     */
    private static String licensesText(Class<?> owner) {
        try (InputStream in = owner.getResourceAsStream(LICENSES_FILE)) {
            if (in == null) {
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        }
    }

    /**
     * the text of the licenses
     *
     * @return the text given to the dialog
     */
    public String text() {
        return licenses_;
    }

    /**
     * show the licenses of the libraries of the plug-in : the dialog is not modal, so the page
     * keeps working while the licenses are read
     */
    public void show() {
        show(null);
    }

    /**
     * show the licenses of the libraries of the plug-in owned by the given host stage and styled
     * with the host theme and display locale
     *
     * @param host host {@link WebViewerPlugin}, may be {@code null}
     */
    public void show(WebViewerPlugin host) {
        runOnFx(() -> showStage(host));
    }

    /**
     * updates all currently open license dialogs to match a newly selected theme
     *
     * @param theme theme id ({@code "light"} or {@code "dark"})
     */
    public static void applyThemeToOpenDialogs(String theme) {
        String normalized = PluginTheme.normalize(theme);
        runOnFx(() -> {
            for (DialogEntry entry : OPEN_DIALOGS.values()) {
                entry.applyTheme.accept(normalized);
            }
        });
    }

    /**
     * refreshes localized labels and titles across all currently open license dialogs
     */
    public static void refreshOpenDialogsLocale() {
        runOnFx(() -> {
            for (DialogEntry entry : OPEN_DIALOGS.values()) {
                entry.refreshLocale.run();
            }
        });
    }

    /**
     * closes all currently open license dialogs owned by the specified host plugin
     *
     * @param host host {@link WebViewerPlugin}, ignored when {@code null}
     */
    public static void closeOpenDialogs(WebViewerPlugin host) {
        if (host == null) {
            return;
        }
        runOnFx(() -> {
            List<Map.Entry<Object, DialogEntry>> matches = new ArrayList<>();
            for (Map.Entry<Object, DialogEntry> entry : OPEN_DIALOGS.entrySet()) {
                if (entry.getValue().host == host) {
                    matches.add(entry);
                }
            }
            for (Map.Entry<Object, DialogEntry> entry : matches) {
                OPEN_DIALOGS.remove(entry.getKey());
                entry.getValue().stage.close();
            }
        });
    }

    private static final class DialogKey {

        private final Object baseKey;
        private final WebViewerPlugin host;

        private DialogKey(Object baseKey, WebViewerPlugin host) {
            this.baseKey = baseKey;
            this.host = host;
        }

        @Override
        public int hashCode() {
            return (31 * Objects.hashCode(baseKey)) + System.identityHashCode(host);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof DialogKey other)) {
                return false;
            }
            return Objects.equals(baseKey, other.baseKey) && (host == other.host);
        }
    }

    private Object dialogKey() {
        if (getClass() == LicenseDialog.class) {
            return "text:" + licenses_.length() + ":" + licenses_.hashCode() + ":" + licenses_;
        }
        return getClass();
    }

    static Object dialogKeyForHost(Object baseKey, WebViewerPlugin host) {
        return new DialogKey(baseKey, host);
    }

    private void showStage(WebViewerPlugin host) {
        Object key = dialogKeyForHost(dialogKey(), host);
        DialogEntry existing = OPEN_DIALOGS.get(key);
        if ((existing != null) && existing.stage.isShowing()) {
            if (host != null) {
                existing.host = host;
            }
            existing.applyTheme.accept(PluginTheme.resolve(existing.host));
            existing.refreshLocale.run();
            existing.stage.toFront();
            existing.stage.requestFocus();
            return;
        }

        Stage stage = new Stage(StageStyle.DECORATED);
        if ((host != null) && (host.stage() != null)) {
            stage.initOwner(host.stage());
        }
        if (host != null) {
            List<Image> icons = host.icons();
            if ((icons != null) && !icons.isEmpty()) {
                stage.getIcons().addAll(icons);
            }
        }
        stage.setResizable(true);
        stage.setMinWidth(MIN_WIDTH);
        stage.setMinHeight(MIN_HEIGHT);

        TextField searchField = new TextField();
        HBox.setHgrow(searchField, Priority.ALWAYS);

        Button prevBtn = new Button();
        Button nextBtn = new Button();
        Label matchLabel = new Label();
        matchLabel.getStyleClass().add("plugin-muted-label");
        Button copyBtn = new Button();

        HBox toolBar = new HBox(6.0, searchField, prevBtn, nextBtn, matchLabel, copyBtn);
        toolBar.setAlignment(Pos.CENTER_LEFT);
        toolBar.getStyleClass().add("tool-bar");

        TextArea textArea = new TextArea(licenses_);
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.getStyleClass().add("plugin-license-text");
        VBox.setVgrow(textArea, Priority.ALWAYS);

        Label summaryLabel = new Label();
        summaryLabel.getStyleClass().add("plugin-muted-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button closeBtn = new Button();
        closeBtn.setOnAction(e -> stage.close());

        HBox footer = new HBox(8.0, summaryLabel, spacer, closeBtn);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("status-bar");

        VBox root = new VBox(toolBar, textArea, footer);
        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        stage.setScene(scene);

        final DialogEntry[] holder = new DialogEntry[1];
        Runnable updateMatchesLabel = () -> {
            DialogEntry entry = holder[0];
            if (entry == null) {
                return;
            }
            String q = searchField.getText();
            if ((q == null) || q.isEmpty()) {
                matchLabel.setText("");
                prevBtn.setDisable(true);
                nextBtn.setDisable(true);
                return;
            }
            if (entry.matches.isEmpty()) {
                matchLabel.setText(PluginI18n.kit(entry.host, "kit.licenses.noMatches"));
                prevBtn.setDisable(true);
                nextBtn.setDisable(true);
            } else {
                matchLabel.setText(PluginI18n.kit(
                        entry.host, "kit.licenses.matches", entry.matchIndex + 1, entry.matches.size()));
                prevBtn.setDisable(false);
                nextBtn.setDisable(false);
            }
        };

        Runnable refreshLocale = () -> {
            DialogEntry entry = holder[0];
            if (entry == null) {
                return;
            }
            WebViewerPlugin currentHost = entry.host;
            String baseTitle = PluginI18n.kit(currentHost, "kit.licenses.title");
            String fn = (currentHost != null) ? currentHost.functionName() : null;
            stage.setTitle(((fn != null) && !fn.isEmpty()) ? (baseTitle + " - " + fn) : baseTitle);
            searchField.setPromptText(PluginI18n.kit(currentHost, "kit.licenses.searchPrompt"));
            prevBtn.setText(PluginI18n.kit(currentHost, "kit.licenses.prev"));
            nextBtn.setText(PluginI18n.kit(currentHost, "kit.licenses.next"));
            copyBtn.setText(PluginI18n.kit(
                    currentHost, entry.copied ? "kit.licenses.copied" : "kit.licenses.copyAll"));
            closeBtn.setText(PluginI18n.kit(currentHost, "kit.licenses.close"));
            summaryLabel.setText(PluginI18n.kit(
                    currentHost, "kit.licenses.summary", countLines(licenses_), licenses_.length()));
            updateMatchesLabel.run();
        };

        Consumer<String> applyTheme = theme -> {
            DialogEntry entry = holder[0];
            WebViewerPlugin currentHost = (entry != null) ? entry.host : host;
            PluginTheme.applyToScene(scene, currentHost, theme);
        };

        DialogEntry entry = new DialogEntry(stage, host, refreshLocale, applyTheme);
        holder[0] = entry;

        searchField.textProperty().addListener((obs, oldVal, newVal) -> {
            entry.matches = findMatches(licenses_, newVal);
            entry.matchIndex = entry.matches.isEmpty() ? -1 : 0;
            applySelection(textArea, entry);
            updateMatchesLabel.run();
        });
        searchField.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ENTER) {
                stepMatch(textArea, entry, ev.isShiftDown() ? -1 : 1);
                updateMatchesLabel.run();
                ev.consume();
            } else if (ev.getCode() == KeyCode.ESCAPE) {
                if (!searchField.getText().isEmpty()) {
                    searchField.clear();
                } else {
                    stage.close();
                }
                ev.consume();
            }
        });
        prevBtn.setOnAction(e -> {
            stepMatch(textArea, entry, -1);
            updateMatchesLabel.run();
        });
        nextBtn.setOnAction(e -> {
            stepMatch(textArea, entry, 1);
            updateMatchesLabel.run();
        });
        copyBtn.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(licenses_);
            Clipboard.getSystemClipboard().setContent(content);
            entry.copied = true;
            copyBtn.setText(PluginI18n.kit(entry.host, "kit.licenses.copied"));
        });

        applyTheme.accept(null);
        refreshLocale.run();

        stage.setOnHidden(e -> OPEN_DIALOGS.remove(key));
        OPEN_DIALOGS.put(key, entry);
        stage.show();
        stage.toFront();
    }

    private static void stepMatch(TextArea textArea, DialogEntry entry, int delta) {
        if (entry.matches.isEmpty()) {
            return;
        }
        int size = entry.matches.size();
        entry.matchIndex = ((entry.matchIndex + delta) % size + size) % size;
        applySelection(textArea, entry);
    }

    private static void applySelection(TextArea textArea, DialogEntry entry) {
        if (entry.matches.isEmpty() || (entry.matchIndex < 0) || (entry.matchIndex >= entry.matches.size())) {
            textArea.deselect();
            return;
        }
        int[] span = entry.matches.get(entry.matchIndex);
        textArea.selectRange(span[0], span[1]);
    }

    static List<int[]> findMatches(String text, String query) {
        if ((text == null) || text.isEmpty() || (query == null) || query.isEmpty()) {
            return List.of();
        }
        List<int[]> matches = new ArrayList<>();
        int qLen = query.length();
        int maxStart = text.length() - qLen;
        int i = 0;
        while (i <= maxStart) {
            if (text.regionMatches(true, i, query, 0, qLen)) {
                matches.add(new int[]{i, i + qLen});
                i += qLen;
            } else {
                i++;
            }
        }
        return matches;
    }

    static int countLines(String text) {
        if ((text == null) || text.isEmpty()) {
            return 0;
        }
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    private static void runOnFx(Runnable task) {
        if (Platform.isFxApplicationThread()) {
            task.run();
        } else {
            try {
                Platform.runLater(task);
            } catch (IllegalStateException ignored) {
            }
        }
    }
}
