package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.StringConverter;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginTheme;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 * Interactive JavaFX 2D/3D toolpath viewer and inspector window for {@link NcSim}.
 *
 * <p>Must be constructed and accessed exclusively on the JavaFX Application Thread.
 *
 * @author mizoguch-ken
 */
final class GCodeViewerStage {

    enum ViewMode {
        ISO_3D,
        XY,
        XZ,
        YZ,
        MULTI_ORTHO,
        QUAD;

        static ViewMode parse(String mode) {
            if (mode == null) {
                return null;
            }
            return switch (mode.trim().toUpperCase(Locale.ROOT)) {
                case "3D", "ISO", "ISO_3D" -> ISO_3D;
                case "XY", "TOP" -> XY;
                case "XZ", "ZX", "FRONT" -> XZ;
                case "YZ", "SIDE" -> YZ;
                case "MULTI", "MULTI_ORTHO", "ORTHO", "ORTHO_3", "3VIEW", "TRI", "XY_XZ_YZ" -> MULTI_ORTHO;
                case "QUAD", "4VIEW", "ALL", "QUAD_VIEW", "2X2" -> QUAD;
                default -> null;
            };
        }
    }

    private static final double DEFAULT_WIDTH = 1240.0d;
    private static final double DEFAULT_HEIGHT = 740.0d;
    private static final double MIN_WIDTH = 720.0d;
    private static final double MIN_HEIGHT = 480.0d;

    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(NcSim.class);

    private final WebViewerPlugin host_;
    private final GCodeEngine engine_;
    private final NcSettingsManager settingsManager_;
    private final NcLaddersLink laddersLink_;
    private final Runnable onWindowShownOrHidden_;

    private Stage stage_;
    private Canvas canvas_;
    private StackPane canvasPane_;

    private Button playPauseBtn_;
    private Button stepBackBtn_;
    private Button stepBtn_;
    private Button stopBtn_;
    private Button resetBtn_;
    private MenuButton clearMenuBtn_;
    private MenuItem clearPosItem_;
    private MenuItem clearVarsItem_;
    private MenuItem clearStateItem_;
    private Button fitBtn_;
    private ToggleButton rapidsToggle_;
    private ToggleButton limitsToggle_;
    private ToggleButton stockToggle_;
    private ToggleButton modelsToggle_;
    private ToggleButton toolpathToggle_;
    private ToggleButton onTopToggle_;
    private ComboBox<Double> speedCombo_;
    private ComboBox<ViewMode> viewCombo_;
    private ComboBox<String> templateCombo_;
    private Label speedLabel_;
    private Label viewLabel_;
    private Label templateLabel_;
    private Label coordOriginLabel_;
    private ComboBox<String> coordPresetCombo_;
    private TextField originXField_;
    private TextField originYField_;
    private TextField originZField_;
    private Button coordApplyBtn_;
    private Button xDirBtn_;
    private Button yDirBtn_;
    private Button zDirBtn_;
    private Button coordResetBtn_;
    private Label formatHeaderLabel_;
    private Label formatValueLabel_;
    private Label coordSysHeaderLabel_;
    private Label coordSysValueLabel_;
    private Label optSwitchesHeaderLabel_;
    private Label optSwitchesValueLabel_;
    private Label optSwitchHeaderLabel_;
    private ToggleButton optStopToggle_;
    private ToggleButton blockSkipToggle_;
    private MenuButton blockSkipLevelsMenu_;
    private CheckMenuItem[] blockSkipItems_;
    private ToggleButton singleBlockToggle_;
    private ToggleButton dryRunToggle_;
    private Label dryRunFeedLabel_;
    private TextField dryRunFeedField_;
    private ToggleButton machineLockToggle_;
    private ToggleButton mstLockToggle_;
    private Button optSwitchResetBtn_;
    private ToggleButton hudToggle_;
    private Button zoomInBtn_;
    private Button zoomOutBtn_;
    private Button camResetBtn_;
    private Label gotoLineLabel_;
    private TextField gotoLineField_;
    private Button gotoLineBtn_;
    private ToggleButton followExecToggle_;
    private ComboBox<String> diagFilterCombo_;
    private int lastFollowedLine_ = -1;
    private boolean showHud_ = true;
    private MenuButton settingsMenuBtn_;
    private MenuItem settingsSaveItem_;
    private MenuItem settingsLoadItem_;
    private MenuItem settingsSaveDefaultItem_;
    private MenuItem settingsRestoreSavedItem_;
    private MenuItem settingsRestorePrevItem_;
    private MenuItem settingsRestoreDefaultsItem_;

    private Tab programTab_;
    private Tab statusTab_;
    private Tab variablesTab_;
    private Tab stockTab_;
    private Tab toolsTab_;
    private Tab paramsTab_;
    private Tab laddersTab_;

    private Label laddersConnStatusLabel_;
    private ToggleButton laddersEnableToggle_;
    private Button laddersSyncBtn_;
    private Button laddersPresetBtn_;
    private Button laddersClearBtn_;
    private Button laddersOpenBtn_;
    private Button laddersRunBtn_;
    private Button laddersStopBtn_;
    private Label laddersPollLabel_;
    private TextField laddersPollField_;
    private Button laddersPollApplyBtn_;
    private ListView<NcLaddersLink.SignalMapping> laddersMappingsList_;
    private Label laddersDirLabel_;
    private ComboBox<NcLaddersLink.Direction> laddersDirCombo_;
    private Label laddersSigLabel_;
    private ComboBox<String> laddersSigCombo_;
    private Label laddersAddrLabel_;
    private ComboBox<String> laddersAddrCombo_;
    private Button laddersAddBtn_;
    private Button laddersRemoveBtn_;
    private Button laddersRefreshAddrBtn_;
    private Label laddersStatusLabel_;
    private List<NcLaddersLink.SignalMapping> lastSyncedLaddersMappings_ = List.of();

    private record ParamEntry(int number, int axis, String axisName, double value,
            String name, String category, String kind, String bits,
            List<String> bitNames, String description) {}

    private Label paramsSeriesLabel_;
    private TextField paramsFilterField_;
    private CheckBox paramsKnownOnlyCheck_;
    private ListView<ParamEntry> paramsListView_;
    private Label paramNumLabel_;
    private Label paramAxisLabel_;
    private Label paramValLabel_;
    private Label paramBitsHeaderLabel_;
    private TextField paramNumField_;
    private TextField paramAxisField_;
    private TextField paramValField_;
    private CheckBox[] paramBitBoxes_;
    private Label paramDescLabel_;
    private Button paramApplyBtn_;
    private Button paramResetBtn_;
    private Button paramLoadBtn_;
    private Button paramSaveFanucBtn_;
    private Button paramSaveJsonBtn_;
    private Label paramStatusLabel_;
    private List<ParamEntry> allParamEntries_ = List.of();
    private long lastSyncedParamRevision_ = -1L;
    private boolean syncingParamBits_ = false;

    private record ToolEntry(int number, GCodeTemplate.ToolSpec spec, boolean active) {}
    private record ProgramChoice(String id, String display) {}
    private record DiagnosticItem(int lineNumber, String severity, String code,
            String message, String rawLine, String programId, int programNumber, String source) {
        String display() {
            String prefix = !programId.isEmpty() ? ("[" + programId + "] ") : "";
            return prefix + "L" + lineNumber + " [" + severity + "] " + message;
        }
    }

    private static final Color[] TOOL_PALETTE = {
        Color.web("#38bdf8"),
        Color.web("#34d399"),
        Color.web("#fbbf24"),
        Color.web("#f472b6"),
        Color.web("#a78bfa"),
        Color.web("#fb923c"),
        Color.web("#2dd4bf"),
        Color.web("#818cf8")
    };

    private ComboBox<ToolPresets.ToolPreset> toolPresetCombo_;
    private Button addPresetBtn_;
    private ListView<ToolEntry> toolListView_;
    private Label toolPresetLabel_;
    private Label toolNumLabel_;
    private Label toolTypeLabel_;
    private Label toolDescLabel_;
    private Label toolDiaLabel_;
    private Label toolLenOffLabel_;
    private Label toolFluteLenLabel_;
    private Label toolTipAngleLabel_;
    private Label toolCornerRLabel_;
    private Label toolFlutesLabel_;
    private Label toolShankLabel_;
    private Label toolOverallLabel_;
    private Label toolColorLabel_;
    private TextField toolNumField_;
    private ComboBox<GCodeTemplate.ToolType> toolTypeCombo_;
    private TextField toolDescField_;
    private TextField toolDiaField_;
    private TextField toolLenOffField_;
    private TextField toolFluteLenField_;
    private TextField toolTipAngleField_;
    private TextField toolCornerRField_;
    private TextField toolFlutesField_;
    private TextField toolShankField_;
    private TextField toolOverallField_;
    private ColorPicker toolColorPicker_;
    private Button toolSaveBtn_;
    private Button toolRemoveBtn_;
    private Button toolActivateBtn_;
    private Button toolLoadJsonBtn_;
    private Button toolSaveJsonBtn_;
    private Label toolStatusLabel_;
    private List<ToolEntry> lastSyncedTools_ = List.of();

    private Button openFileBtn_;
    private Button saveFileBtn_;
    private Button applyProgramBtn_;
    private Button newProgramBtn_;
    private Button sampleProgramBtn_;
    private Label convertLabel_;
    private ComboBox<NcProgramConverter.NcFormat> convertFormatCombo_;
    private Button convertApplyBtn_;
    private Button convertSaveBtn_;
    private Label editorStatusLabel_;
    private TextArea programEditorArea_;
    private TextArea programLineNumbersArea_;
    private int lastEditorLineCount_ = -1;
    private TabPane inspectorTabs_;
    private Label diagnosticsHeaderLabel_;
    private Button diagCopyBtn_;
    private Button diagExportBtn_;
    private ListView<DiagnosticItem> diagnosticsListView_;
    private Label diagnosticsEmptyLabel_;
    private List<DiagnosticItem> lastDiagnostics_ = List.of();
    private DiagnosticItem memoryDiagnosticPreview_;
    private TextField mdiInput_;
    private Button mdiSendBtn_;
    private Label mdiResponseLabel_;

    private Button autoStockBtn_;
    private Button load3dBtn_;
    private Button cutAllBtn_;
    private Button exportStlBtn_;
    private Button resetStockBtn_;

    private Path currentProgramFile_ = null;
    private boolean programDirty_ = false;
    private long lastSyncedProgramRevision_ = -1L;
    private String editorNotice_ = null;
    private Label tplHeaderLabel_;
    private Label tplValueLabel_;
    private Label statusHeaderLabel_;
    private Label statusBadgeLabel_;
    private Label wposHeaderLabel_;
    private Label wposValueLabel_;
    private Label mposHeaderLabel_;
    private Label mposValueLabel_;
    private Label modalHeaderLabel_;
    private Label modalValueLabel_;
    private Label thermalHeaderLabel_;
    private Label thermalValueLabel_;
    private Label codeHeaderLabel_;
    private TextArea codePreviewArea_;
    private Label varsProfileLabel_;
    private Label varsDepthLabel_;
    private Button varsLoadBtn_;
    private Button varsClearBtn_;
    private Label varsStatusLabel_;
    private String lastVarsText_ = "";
    private String lastStockText_ = "";
    private final IdentityHashMap<TextArea, double[]> pendingScrollRestore_ = new IdentityHashMap<>();
    private Label runProgramLabel_;
    private ComboBox<ProgramChoice> runProgramCombo_;
    private Button runSelectedProgramBtn_;
    private Button addMemoryBtn_;
    private Button loadMemoryFilesBtn_;
    private List<ProgramChoice> lastProgramChoices_ = List.of();
    private TextArea varsArea_;
    private TextArea stockInfoArea_;
    private Label hudHintLabel_;

    private Slider progressSlider_;
    private Label lineCounterLabel_;
    private Label timeCounterLabel_;

    private ViewMode viewMode_ = ViewMode.ISO_3D;
    private boolean showRapids_ = true;
    private boolean showLimits_ = true;
    private boolean showStock_ = true;
    private boolean showModels_ = true;
    private boolean showToolpath_ = true;
    private boolean darkTheme_ = false;
    private boolean updatingUi_ = false;

    private double yawDeg_ = -45.0d;
    private double pitchDeg_ = 32.0d;
    private double zoom_ = 2.0d;
    private double panX_ = 0.0d;
    private double panY_ = 0.0d;
    private double centerX_ = 0.0d;
    private double centerY_ = 0.0d;
    private double centerZ_ = 0.0d;

    private double lastMouseX_;
    private double lastMouseY_;
    private ViewMode renderViewMode_ = ViewMode.ISO_3D;
    private double renderZoomScale_ = 1.0d;

    GCodeViewerStage(WebViewerPlugin host, GCodeEngine engine,
            NcSettingsManager settingsManager, NcLaddersLink laddersLink,
            Runnable onWindowShownOrHidden) {
        host_ = host;
        engine_ = engine;
        settingsManager_ = settingsManager;
        laddersLink_ = laddersLink;
        onWindowShownOrHidden_ = onWindowShownOrHidden;
    }

    Stage ensureStage() {
        if (stage_ != null) {
            return stage_;
        }
        stage_ = new Stage();
        stage_.setMinWidth(MIN_WIDTH);
        stage_.setMinHeight(MIN_HEIGHT);
        List<javafx.scene.image.Image> icons = (host_ != null) ? host_.icons() : List.of();
        if ((icons != null) && !icons.isEmpty()) {
            stage_.getIcons().setAll(icons);
        }

        BorderPane root = new BorderPane();
        root.setTop(createToolBars());
        StackPane canvasPane = createCanvasPane();
        VBox.setVgrow(canvasPane, Priority.ALWAYS);
        VBox viewportBox = new VBox(0.0d, createCoordSystemBar(), canvasPane, createViewportHintBar());
        SplitPane split = new SplitPane(viewportBox, createInspectorPane());
        split.setOrientation(Orientation.HORIZONTAL);
        split.setDividerPositions(0.57d);
        root.setCenter(split);
        root.setBottom(createTimelineBar());

        Scene scene = new Scene(root, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        darkTheme_ = PluginTheme.isDark(host_);
        PluginTheme.applyToScene(scene, host_);
        configureShortcutsAndDragDrop(scene);
        stage_.setScene(scene);

        stage_.setOnShown(e -> {
            fitView();
            refresh();
            if (onWindowShownOrHidden_ != null) {
                onWindowShownOrHidden_.run();
            }
        });
        stage_.setOnHidden(e -> {
            if (onWindowShownOrHidden_ != null) {
                onWindowShownOrHidden_.run();
            }
        });

        applyLocale(PluginI18n.resolveLocale(host_));
        if (settingsManager_ != null) {
            settingsManager_.bindViewer(this::exportViewerSettingsJson, this::applyViewerSettingsJson);
        }
        fitView();
        refresh();
        return stage_;
    }

    private VBox createToolBars() {
        playPauseBtn_ = new Button();
        playPauseBtn_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            if (engine_.isPlaying()) {
                engine_.pause();
            } else {
                engine_.play();
            }
            refresh();
        });

        stepBackBtn_ = new Button();
        stepBackBtn_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.stepBack();
            refresh();
        });

        stepBtn_ = new Button();
        stepBtn_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.step();
            refresh();
        });

        stopBtn_ = new Button();
        stopBtn_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.stop();
            refresh();
        });

        resetBtn_ = new Button();
        resetBtn_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.reset();
            refresh();
        });

        clearPosItem_ = new MenuItem("Clear Pos");
        clearPosItem_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.clearPosition();
            fitView();
            refresh();
        });
        clearVarsItem_ = new MenuItem("Clear Variables");
        clearVarsItem_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.clearVariables();
            refresh();
        });
        clearStateItem_ = new MenuItem("Clear All State");
        clearStateItem_.setOnAction(e -> {
            memoryDiagnosticPreview_ = null;
            engine_.clearState();
            fitView();
            refresh();
        });
        clearMenuBtn_ = new MenuButton("Clear");
        clearMenuBtn_.getItems().addAll(clearPosItem_, clearVarsItem_, clearStateItem_);

        speedLabel_ = new Label();
        speedCombo_ = new ComboBox<>();
        speedCombo_.getItems().addAll(0.25d, 0.5d, 1.0d, 2.0d, 5.0d, 10.0d, 50.0d);
        speedCombo_.setValue(engine_.speedMultiplier());
        speedCombo_.setPrefWidth(72.0d);
        speedCombo_.setConverter(new StringConverter<>() {
            @Override
            public String toString(Double val) {
                if (val == null) {
                    return "1x";
                }
                return (val == Math.rint(val)) ? (val.intValue() + "x") : (val + "x");
            }

            @Override
            public Double fromString(String s) {
                return 1.0d;
            }
        });
        speedCombo_.setOnAction(e -> {
            if (!updatingUi_ && (speedCombo_.getValue() != null)) {
                engine_.setSpeedMultiplier(speedCombo_.getValue());
            }
        });

        viewLabel_ = new Label();
        viewCombo_ = new ComboBox<>();
        viewCombo_.getItems().addAll(
                ViewMode.ISO_3D, ViewMode.XY, ViewMode.XZ, ViewMode.YZ,
                ViewMode.MULTI_ORTHO, ViewMode.QUAD);
        viewCombo_.setPrefWidth(195.0d);
        viewCombo_.setValue(viewMode_);
        viewCombo_.setOnAction(e -> {
            if (!updatingUi_ && (viewCombo_.getValue() != null)) {
                setViewMode(viewCombo_.getValue());
            }
        });

        templateLabel_ = new Label();
        templateCombo_ = new ComboBox<>();
        templateCombo_.setPrefWidth(185.0d);
        templateCombo_.setOnAction(e -> {
            String chosen = templateCombo_.getValue();
            if (!updatingUi_ && (chosen != null) && !chosen.equals(engine_.currentTemplate().id())) {
                if (engine_.useTemplate(chosen)) {
                    if (engine_.currentTemplate().machineType() == GCodeTemplate.MachineType.LATHE) {
                        setViewMode(ViewMode.XZ);
                    } else if (viewMode_ == ViewMode.XZ) {
                        setViewMode(ViewMode.ISO_3D);
                    } else {
                        fitView();
                    }
                    refresh();
                }
            }
        });

        fitBtn_ = new Button();
        fitBtn_.setOnAction(e -> fitView());

        zoomOutBtn_ = new Button("-");
        zoomOutBtn_.setOnAction(e -> {
            zoom_ = Math.max(0.05d, zoom_ / 1.25d);
            redraw();
        });
        zoomInBtn_ = new Button("+");
        zoomInBtn_.setOnAction(e -> {
            zoom_ = Math.min(200.0d, zoom_ * 1.25d);
            redraw();
        });
        camResetBtn_ = new Button("Reset Cam");
        camResetBtn_.setOnAction(e -> resetCamera());

        rapidsToggle_ = new ToggleButton();
        rapidsToggle_.setSelected(showRapids_);
        rapidsToggle_.setOnAction(e -> {
            showRapids_ = rapidsToggle_.isSelected();
            redraw();
        });

        limitsToggle_ = new ToggleButton();
        limitsToggle_.setSelected(showLimits_);
        limitsToggle_.setOnAction(e -> {
            showLimits_ = limitsToggle_.isSelected();
            redraw();
        });

        stockToggle_ = new ToggleButton();
        stockToggle_.setSelected(showStock_);
        stockToggle_.setOnAction(e -> {
            showStock_ = stockToggle_.isSelected();
            redraw();
        });

        modelsToggle_ = new ToggleButton();
        modelsToggle_.setSelected(showModels_);
        modelsToggle_.setOnAction(e -> {
            showModels_ = modelsToggle_.isSelected();
            redraw();
        });

        toolpathToggle_ = new ToggleButton();
        toolpathToggle_.setSelected(showToolpath_);
        toolpathToggle_.setOnAction(e -> {
            showToolpath_ = toolpathToggle_.isSelected();
            redraw();
        });

        hudToggle_ = new ToggleButton("HUD");
        hudToggle_.setSelected(showHud_);
        hudToggle_.setOnAction(e -> {
            showHud_ = hudToggle_.isSelected();
            redraw();
        });

        onTopToggle_ = new ToggleButton();
        onTopToggle_.setOnAction(e -> {
            if (stage_ != null) {
                stage_.setAlwaysOnTop(onTopToggle_.isSelected());
            }
        });

        settingsSaveItem_ = new MenuItem("Save Settings...");
        settingsSaveItem_.setOnAction(e -> onSaveSettingsDialog());
        settingsLoadItem_ = new MenuItem("Load Settings...");
        settingsLoadItem_.setOnAction(e -> onLoadSettingsDialog());
        settingsSaveDefaultItem_ = new MenuItem("Save as Default");
        settingsSaveDefaultItem_.setOnAction(e -> onSaveDefaultSettings());
        settingsRestoreSavedItem_ = new MenuItem("Restore Saved");
        settingsRestoreSavedItem_.setOnAction(e -> onRestoreSavedSettings());
        settingsRestorePrevItem_ = new MenuItem("Restore Previous");
        settingsRestorePrevItem_.setOnAction(e -> onRestorePreviousSettings());
        settingsRestoreDefaultsItem_ = new MenuItem("Restore Factory Defaults");
        settingsRestoreDefaultsItem_.setOnAction(e -> onRestoreFactoryDefaults());
        settingsMenuBtn_ = new MenuButton("Settings");
        settingsMenuBtn_.getItems().addAll(
                settingsSaveItem_,
                settingsLoadItem_,
                new SeparatorMenuItem(),
                settingsSaveDefaultItem_,
                settingsRestoreSavedItem_,
                settingsRestorePrevItem_,
                new SeparatorMenuItem(),
                settingsRestoreDefaultsItem_);

        noTruncate(
                playPauseBtn_, stepBackBtn_, stepBtn_, stopBtn_, resetBtn_, clearMenuBtn_,
                speedLabel_, templateLabel_, viewLabel_, fitBtn_,
                zoomOutBtn_, zoomInBtn_, camResetBtn_,
                rapidsToggle_, limitsToggle_, stockToggle_, modelsToggle_, toolpathToggle_, hudToggle_,
                settingsMenuBtn_, onTopToggle_);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        ToolBar primaryBar = new ToolBar(
                playPauseBtn_, stepBackBtn_, stepBtn_, stopBtn_, resetBtn_, clearMenuBtn_,
                new Separator(),
                speedLabel_, speedCombo_,
                new Separator(),
                templateLabel_, templateCombo_,
                spacer,
                settingsMenuBtn_,
                onTopToggle_);

        ToolBar secondaryBar = new ToolBar(
                viewLabel_, viewCombo_, fitBtn_, zoomOutBtn_, zoomInBtn_, camResetBtn_,
                new Separator(),
                rapidsToggle_, limitsToggle_, stockToggle_, modelsToggle_, toolpathToggle_, hudToggle_);

        optSwitchHeaderLabel_ = new Label("Switches:");
        optStopToggle_ = new ToggleButton("M01 Stop");
        optStopToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setOptionalStop(optStopToggle_.isSelected());
                refresh();
            }
        });
        blockSkipToggle_ = new ToggleButton("/ Skip");
        blockSkipToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setBlockSkip(blockSkipToggle_.isSelected());
                fitView();
                refresh();
            }
        });
        blockSkipLevelsMenu_ = new MenuButton("/1-9");
        blockSkipItems_ = new CheckMenuItem[9];
        for (int i = 0; i < 9; i++) {
            final int level = i + 1;
            CheckMenuItem item = new CheckMenuItem("/" + level);
            item.setOnAction(e -> {
                if (!updatingUi_) {
                    engine_.setBlockSkipLevel(level, item.isSelected());
                    fitView();
                    refresh();
                }
            });
            blockSkipItems_[i] = item;
            blockSkipLevelsMenu_.getItems().add(item);
        }
        singleBlockToggle_ = new ToggleButton("SBK");
        singleBlockToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setSingleBlock(singleBlockToggle_.isSelected());
                refresh();
            }
        });
        dryRunToggle_ = new ToggleButton("DRY Run");
        dryRunToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setDryRun(dryRunToggle_.isSelected());
                refresh();
            }
        });
        dryRunFeedLabel_ = new Label("F:");
        dryRunFeedField_ = new TextField("1500");
        dryRunFeedField_.setPrefWidth(58.0d);
        dryRunFeedField_.setOnAction(e -> onApplyDryRunFeed());
        dryRunFeedField_.focusedProperty().addListener((obs, ov, nv) -> {
            if (!nv && !updatingUi_) {
                onApplyDryRunFeed();
            }
        });
        machineLockToggle_ = new ToggleButton("MLK");
        machineLockToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setMachineLock(machineLockToggle_.isSelected());
                refresh();
            }
        });
        mstLockToggle_ = new ToggleButton("MST");
        mstLockToggle_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.setMstLock(mstLockToggle_.isSelected());
                refresh();
            }
        });
        optSwitchResetBtn_ = new Button("Clear");
        optSwitchResetBtn_.setOnAction(e -> {
            if (!updatingUi_) {
                engine_.resetOptionalSwitches();
                fitView();
                refresh();
            }
        });
        noTruncate(
                optSwitchHeaderLabel_, optStopToggle_, blockSkipToggle_, blockSkipLevelsMenu_,
                singleBlockToggle_, dryRunToggle_, dryRunFeedLabel_,
                machineLockToggle_, mstLockToggle_, optSwitchResetBtn_);
        ToolBar switchBar = new ToolBar(
                optSwitchHeaderLabel_, optStopToggle_,
                blockSkipToggle_, blockSkipLevelsMenu_,
                singleBlockToggle_,
                new Separator(),
                dryRunToggle_, dryRunFeedLabel_, dryRunFeedField_,
                new Separator(),
                machineLockToggle_, mstLockToggle_,
                new Separator(),
                optSwitchResetBtn_);

        return new VBox(0.0d, primaryBar, secondaryBar, switchBar);
    }

    private void onApplyDryRunFeed() {
        if (dryRunFeedField_ == null) {
            return;
        }
        try {
            double feed = Double.parseDouble(dryRunFeedField_.getText().trim());
            if (!Double.isFinite(feed) || (feed <= 0.0d) || (feed > OptionalSwitches.MAX_DRY_RUN_FEED_MM_PER_MIN)) {
                reportViewerError(I18N.get(PluginI18n.resolveLocale(host_),
                        "gcode.error.switch.invalid", "Invalid dryRunFeedMmPerMin: " + feed));
                return;
            }
            engine_.setDryRunFeed(feed);
            refresh();
        } catch (IllegalArgumentException ex) {
            reportViewerError(I18N.get(PluginI18n.resolveLocale(host_),
                    "gcode.error.switch.invalid", ex.getMessage()));
        }
    }

    private StackPane createCanvasPane() {
        canvasPane_ = new StackPane();
        canvasPane_.setMinSize(220.0d, 220.0d);
        canvasPane_.getStyleClass().add("plugin-viewport");
        canvas_ = new Canvas(640.0d, 480.0d);
        canvas_.widthProperty().bind(canvasPane_.widthProperty());
        canvas_.heightProperty().bind(canvasPane_.heightProperty());
        canvas_.widthProperty().addListener((o, ov, nv) -> redraw());
        canvas_.heightProperty().addListener((o, ov, nv) -> redraw());

        canvas_.setOnMousePressed(e -> {
            lastMouseX_ = e.getX();
            lastMouseY_ = e.getY();
            if (e.getClickCount() == 2) {
                fitView();
            }
        });
        canvas_.setOnMouseDragged(e -> {
            double dx = e.getX() - lastMouseX_;
            double dy = e.getY() - lastMouseY_;
            lastMouseX_ = e.getX();
            lastMouseY_ = e.getY();
            boolean inQuad3D = (viewMode_ == ViewMode.QUAD)
                    && (lastMouseX_ >= canvas_.getWidth() * 0.5d)
                    && (lastMouseY_ < canvas_.getHeight() * 0.5d);
            boolean canOrbit = (viewMode_ == ViewMode.ISO_3D) || inQuad3D;
            boolean panAction = e.isShiftDown() || (e.getButton() == MouseButton.SECONDARY)
                    || (e.getButton() == MouseButton.MIDDLE) || !canOrbit;
            if (panAction) {
                panX_ += dx;
                panY_ += dy;
            } else {
                yawDeg_ = (yawDeg_ + dx * 0.6d) % 360.0d;
                pitchDeg_ = Math.max(-89.0d, Math.min(89.0d, pitchDeg_ + dy * 0.6d));
            }
            redraw();
        });
        canvas_.setOnScroll(e -> {
            double factor = (e.getDeltaY() > 0.0d) ? 1.15d : (1.0d / 1.15d);
            zoom_ = Math.max(0.05d, Math.min(200.0d, zoom_ * factor));
            redraw();
        });

        canvasPane_.getChildren().add(canvas_);
        return canvasPane_;
    }

    private HBox createViewportHintBar() {
        hudHintLabel_ = new Label();
        hudHintLabel_.getStyleClass().add("plugin-muted-label");
        HBox bar = new HBox(hudHintLabel_);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(3.0d, 10.0d, 4.0d, 10.0d));
        return bar;
    }

    private TabPane createInspectorPane() {
        TabPane tabs = new TabPane();
        inspectorTabs_ = tabs;
        tabs.setPrefWidth(480.0d);
        tabs.setMinWidth(320.0d);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, ov, nv) -> {
            if (!updatingUi_) {
                refresh();
            }
        });

        Font mono = Font.font("Consolas", 12.0d);

        // Tab 0: Program Editor, File I/O, Diagnostics & MDI
        VBox programBox = new VBox(8.0d);
        programBox.setPadding(new Insets(10.0d));

        openFileBtn_ = new Button();
        openFileBtn_.setOnAction(e -> openProgramFileDialog());

        saveFileBtn_ = new Button();
        saveFileBtn_.setOnAction(e -> saveProgramFileDialog());

        applyProgramBtn_ = new Button();
        applyProgramBtn_.setOnAction(e -> applyEditorProgram());

        newProgramBtn_ = new Button();
        newProgramBtn_.setOnAction(e -> clearEditorProgram());

        sampleProgramBtn_ = new Button();
        sampleProgramBtn_.setOnAction(e -> loadSampleProgram());

        FlowPane editorActions = new FlowPane(6.0d, 6.0d,
                openFileBtn_, saveFileBtn_, applyProgramBtn_, newProgramBtn_, sampleProgramBtn_);

        editorStatusLabel_ = headerLabel();
        editorStatusLabel_.setWrapText(true);

        programLineNumbersArea_ = new TextArea("   1");
        programLineNumbersArea_.setEditable(false);
        programLineNumbersArea_.setFocusTraversable(false);
        programLineNumbersArea_.setWrapText(false);
        programLineNumbersArea_.setFont(Font.font("Consolas", 12.0d));
        programLineNumbersArea_.setPrefWidth(54.0d);
        programLineNumbersArea_.setMinWidth(46.0d);
        programLineNumbersArea_.setMaxWidth(76.0d);
        programLineNumbersArea_.setStyle("-fx-opacity: 0.72;");
        lastEditorLineCount_ = 1;

        programEditorArea_ = new TextArea();
        programEditorArea_.setFont(Font.font("Consolas", 12.0d));
        programEditorArea_.setWrapText(false);
        programEditorArea_.textProperty().addListener((o, ov, nv) -> {
            syncProgramLineNumbers(nv);
            if (!updatingUi_) {
                programDirty_ = true;
                editorNotice_ = null;
                updateEditorStatusLabel(PluginI18n.resolveLocale(host_));
            }
        });
        programEditorArea_.scrollTopProperty().addListener((o, ov, nv) -> {
            if (programLineNumbersArea_ != null) {
                programLineNumbersArea_.setScrollTop(nv.doubleValue());
            }
        });
        programEditorArea_.skinProperty().addListener((o, ov, nv) -> Platform.runLater(this::bindLineNumberScroll));
        HBox.setHgrow(programEditorArea_, Priority.ALWAYS);
        HBox editorPane = new HBox(0.0d, programLineNumbersArea_, programEditorArea_);
        VBox.setVgrow(editorPane, Priority.ALWAYS);

        diagnosticsHeaderLabel_ = headerLabel();
        diagFilterCombo_ = new ComboBox<>();
        diagFilterCombo_.getItems().addAll("ALL", "ERROR", "WARNING");
        diagFilterCombo_.setValue("ALL");
        diagFilterCombo_.setOnAction(e -> {
            if (!updatingUi_) {
                lastDiagnostics_ = List.of();
                refreshDiagnosticsArea(PluginI18n.resolveLocale(host_));
            }
        });
        diagCopyBtn_ = new Button("Copy");
        diagCopyBtn_.setOnAction(e -> onCopyDiagnostics());
        diagExportBtn_ = new Button("Export...");
        diagExportBtn_.setOnAction(e -> onExportDiagnostics());
        Region diagSpacer = new Region();
        HBox.setHgrow(diagSpacer, Priority.ALWAYS);
        noTruncate(diagFilterCombo_, diagCopyBtn_, diagExportBtn_);
        HBox diagHeaderBar = new HBox(6.0d, diagnosticsHeaderLabel_, diagSpacer, diagFilterCombo_, diagCopyBtn_, diagExportBtn_);
        diagHeaderBar.setAlignment(Pos.CENTER_LEFT);
        diagnosticsEmptyLabel_ = new Label();
        diagnosticsEmptyLabel_.getStyleClass().add("plugin-muted-label");
        diagnosticsListView_ = new ListView<>();
        diagnosticsListView_.setPrefHeight(105.0d);
        diagnosticsListView_.setMinHeight(75.0d);
        diagnosticsListView_.setPlaceholder(diagnosticsEmptyLabel_);
        diagnosticsListView_.setCellFactory(lv -> new ListCell<>() {
            private final Font cellFont = Font.font("Consolas", 11.0d);

            @Override
            protected void updateItem(DiagnosticItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || (item == null)) {
                    setText(null);
                    setTextFill(null);
                } else {
                    setFont(cellFont);
                    setText(item.display());
                    switch (item.severity()) {
                        case "ERROR" -> setTextFill(Color.web("#ef5350"));
                        case "WARNING" -> setTextFill(Color.web("#ffb74d"));
                        case "INFO" -> setTextFill(Color.web("#64b5f6"));
                        default -> setTextFill(null);
                    }
                }
            }
        });
        diagnosticsListView_.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                DiagnosticItem item = diagnosticsListView_.getSelectionModel().getSelectedItem();
                if (item != null) {
                    jumpToDiagnostic(item);
                }
            }
        });
        diagnosticsListView_.setOnKeyPressed(e -> {
            if ((e.getCode() == KeyCode.ENTER) || (e.getCode() == KeyCode.SPACE)) {
                DiagnosticItem item = diagnosticsListView_.getSelectionModel().getSelectedItem();
                if (item != null) {
                    jumpToDiagnostic(item);
                    e.consume();
                }
            }
        });

        mdiInput_ = new TextField();
        mdiInput_.setFont(Font.font("Consolas", 12.0d));
        HBox.setHgrow(mdiInput_, Priority.ALWAYS);
        mdiInput_.setOnAction(e -> sendMdiCommand());

        mdiSendBtn_ = new Button();
        mdiSendBtn_.setOnAction(e -> sendMdiCommand());
        noTruncate(mdiSendBtn_);

        HBox mdiBar = new HBox(6.0d, mdiInput_, mdiSendBtn_);
        mdiBar.setAlignment(Pos.CENTER_LEFT);

        mdiResponseLabel_ = headerLabel();
        mdiResponseLabel_.setFont(Font.font("Consolas", 11.0d));
        mdiResponseLabel_.setWrapText(true);

        runProgramLabel_ = headerLabel();
        runProgramCombo_ = new ComboBox<>();
        runProgramCombo_.setMinWidth(100.0d);
        runProgramCombo_.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(runProgramCombo_, Priority.ALWAYS);
        runProgramCombo_.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ProgramChoice item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || item == null) ? null : item.display());
            }
        });
        runProgramCombo_.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(ProgramChoice item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || item == null) ? null : item.display());
            }
        });
        runProgramCombo_.setOnAction(e -> {
            if (!updatingUi_) {
                ProgramChoice choice = runProgramCombo_.getValue();
                if (choice != null) {
                    memoryDiagnosticPreview_ = null;
                    if (engine_.selectProgram(choice.id())) {
                        editorNotice_ = I18N.get(PluginI18n.resolveLocale(host_),
                                "gcode.viewer.program.status.selected", choice.display());
                        fitView();
                        refresh();
                    }
                }
            }
        });

        runSelectedProgramBtn_ = new Button();
        runSelectedProgramBtn_.setOnAction(e -> {
            ProgramChoice choice = runProgramCombo_.getValue();
            String target = (choice != null) ? choice.id() : "";
            memoryDiagnosticPreview_ = null;
            if (engine_.runProgram(target)) {
                fitView();
                refresh();
            }
        });

        addMemoryBtn_ = new Button();
        addMemoryBtn_.setOnAction(e -> {
            try {
                String text = programEditorArea_.getText();
                String id = engine_.registerProgram(null, text);
                editorNotice_ = I18N.get(PluginI18n.resolveLocale(host_),
                        "gcode.viewer.program.status.added", id);
                refresh();
            } catch (IllegalArgumentException ex) {
                reportViewerError(I18N.get(PluginI18n.resolveLocale(host_),
                        "gcode.error.program.invalid", ex.getMessage()));
            }
        });

        loadMemoryFilesBtn_ = new Button("Load Mem...");
        loadMemoryFilesBtn_.setOnAction(e -> onLoadMemoryFiles());

        noTruncate(runProgramLabel_, runSelectedProgramBtn_, addMemoryBtn_, loadMemoryFilesBtn_);
        HBox runProgramBar = new HBox(6.0d, runProgramLabel_, runProgramCombo_,
                runSelectedProgramBtn_, addMemoryBtn_, loadMemoryFilesBtn_);
        runProgramBar.setAlignment(Pos.CENTER_LEFT);

        convertLabel_ = new Label("Convert:");
        convertFormatCombo_ = new ComboBox<>();
        convertFormatCombo_.setMinWidth(120.0d);
        convertFormatCombo_.setPrefWidth(190.0d);
        convertFormatCombo_.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(convertFormatCombo_, Priority.ALWAYS);
        convertFormatCombo_.getItems().addAll(NcProgramConverter.NcFormat.values());
        convertFormatCombo_.setValue(NcProgramConverter.NcFormat.FANUC);
        convertFormatCombo_.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(NcProgramConverter.NcFormat item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || (item == null)) ? null : item.displayName() + " (" + item.extension() + ")");
            }
        });
        convertFormatCombo_.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(NcProgramConverter.NcFormat item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || (item == null)) ? null : item.displayName() + " (" + item.extension() + ")");
            }
        });
        convertApplyBtn_ = new Button("Convert");
        convertApplyBtn_.setOnAction(e -> onConvertProgram());
        convertSaveBtn_ = new Button("Export...");
        convertSaveBtn_.setOnAction(e -> onExportConvertedProgram());
        noTruncate(convertLabel_, convertApplyBtn_, convertSaveBtn_);
        HBox convertBar = new HBox(6.0d, convertLabel_, convertFormatCombo_, convertApplyBtn_, convertSaveBtn_);
        convertBar.setAlignment(Pos.CENTER_LEFT);

        gotoLineLabel_ = new Label("Line:");
        gotoLineField_ = new TextField();
        gotoLineField_.setPrefWidth(56.0d);
        gotoLineField_.setOnAction(e -> onGotoEditorLine());
        gotoLineBtn_ = new Button("Go");
        gotoLineBtn_.setOnAction(e -> onGotoEditorLine());
        followExecToggle_ = new ToggleButton("Follow");
        followExecToggle_.setSelected(true);
        noTruncate(gotoLineLabel_, gotoLineBtn_, followExecToggle_);
        HBox gotoBar = new HBox(6.0d, gotoLineLabel_, gotoLineField_, gotoLineBtn_,
                new Separator(Orientation.VERTICAL), followExecToggle_);
        gotoBar.setAlignment(Pos.CENTER_LEFT);

        programBox.getChildren().addAll(
                editorActions,
                runProgramBar,
                convertBar,
                gotoBar,
                editorStatusLabel_,
                editorPane,
                diagHeaderBar,
                diagnosticsListView_,
                mdiBar,
                mdiResponseLabel_);
        programTab_ = new Tab("Program", programBox);

        // Tab 1: Status
        VBox statusBox = new VBox(8.0d);
        statusBox.setPadding(new Insets(10.0d));

        tplHeaderLabel_ = headerLabel();
        tplValueLabel_ = new Label("-");
        tplValueLabel_.setWrapText(true);

        formatHeaderLabel_ = headerLabel();
        formatValueLabel_ = new Label("-");
        formatValueLabel_.setWrapText(true);

        coordSysHeaderLabel_ = headerLabel();
        coordSysValueLabel_ = new Label("-");
        coordSysValueLabel_.setFont(mono);
        coordSysValueLabel_.setWrapText(true);

        optSwitchesHeaderLabel_ = headerLabel();
        optSwitchesValueLabel_ = new Label("OFF");
        optSwitchesValueLabel_.setFont(mono);
        optSwitchesValueLabel_.setWrapText(true);

        statusHeaderLabel_ = headerLabel();
        statusBadgeLabel_ = new Label("IDLE");
        statusBadgeLabel_.getStyleClass().add("plugin-badge");

        wposHeaderLabel_ = headerLabel();
        wposValueLabel_ = new Label();
        wposValueLabel_.setFont(mono);

        mposHeaderLabel_ = headerLabel();
        mposValueLabel_ = new Label();
        mposValueLabel_.setFont(mono);

        modalHeaderLabel_ = headerLabel();
        modalValueLabel_ = new Label();
        modalValueLabel_.setFont(mono);
        modalValueLabel_.setWrapText(true);

        thermalHeaderLabel_ = headerLabel();
        thermalValueLabel_ = new Label();
        thermalValueLabel_.setFont(mono);

        codeHeaderLabel_ = headerLabel();
        codeHeaderLabel_.setWrapText(true);
        codePreviewArea_ = new TextArea();
        codePreviewArea_.setEditable(false);
        codePreviewArea_.setFont(Font.font("Consolas", 11.5d));
        codePreviewArea_.setPrefRowCount(8);
        codePreviewArea_.setMinHeight(150.0d);
        VBox.setVgrow(codePreviewArea_, Priority.ALWAYS);

        statusBox.getChildren().addAll(
                tplHeaderLabel_, tplValueLabel_,
                formatHeaderLabel_, formatValueLabel_,
                coordSysHeaderLabel_, coordSysValueLabel_,
                optSwitchesHeaderLabel_, optSwitchesValueLabel_,
                statusHeaderLabel_, statusBadgeLabel_,
                new Separator(),
                wposHeaderLabel_, wposValueLabel_,
                mposHeaderLabel_, mposValueLabel_,
                new Separator(),
                modalHeaderLabel_, modalValueLabel_,
                thermalHeaderLabel_, thermalValueLabel_,
                new Separator(),
                codeHeaderLabel_, codePreviewArea_);
        ScrollPane statusScroll = new ScrollPane(statusBox);
        statusScroll.setFitToWidth(true);
        statusScroll.setFitToHeight(true);
        statusScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        statusTab_ = new Tab("Status", statusScroll);

        // Tab 2: Variables
        VBox varsBox = new VBox(8.0d);
        varsBox.setPadding(new Insets(10.0d));
        varsProfileLabel_ = headerLabel();
        varsDepthLabel_ = headerLabel();
        varsLoadBtn_ = new Button("Load MACRO.TXT...");
        varsLoadBtn_.setOnAction(e -> onLoadMacroFile());
        varsClearBtn_ = new Button("Clear Vars");
        varsClearBtn_.setOnAction(e -> {
            engine_.clearVariables();
            if (varsStatusLabel_ != null) {
                Locale loc = PluginI18n.resolveLocale(host_);
                varsStatusLabel_.setText(I18N.get(loc, "gcode.viewer.vars.status.cleared"));
                varsStatusLabel_.setVisible(true);
                varsStatusLabel_.setManaged(true);
            }
            refresh();
        });
        varsStatusLabel_ = headerLabel();
        varsStatusLabel_.setWrapText(true);
        varsStatusLabel_.setVisible(false);
        varsStatusLabel_.setManaged(false);
        Region varsSpacer = new Region();
        HBox.setHgrow(varsSpacer, Priority.ALWAYS);
        noTruncate(varsLoadBtn_, varsClearBtn_);
        HBox varsActions = new HBox(8.0d, varsDepthLabel_, varsSpacer, varsClearBtn_, varsLoadBtn_);
        varsActions.setAlignment(Pos.CENTER_LEFT);
        varsArea_ = new TextArea();
        varsArea_.setEditable(false);
        varsArea_.setFont(Font.font("Consolas", 11.5d));
        varsArea_.setMinHeight(160.0d);
        VBox.setVgrow(varsArea_, Priority.ALWAYS);
        varsBox.getChildren().addAll(varsProfileLabel_, varsActions, varsStatusLabel_, varsArea_);
        variablesTab_ = new Tab("Variables", varsBox);

        // Tab 3: Stock & 3D Models
        VBox stockBox = new VBox(8.0d);
        stockBox.setPadding(new Insets(10.0d));

        autoStockBtn_ = new Button();
        autoStockBtn_.setOnAction(e -> {
            engine_.setStock(engine_.buildAutoStockConfig());
            fitView();
            refresh();
        });

        load3dBtn_ = new Button();
        load3dBtn_.setOnAction(e -> open3dModelDialog());

        cutAllBtn_ = new Button();
        cutAllBtn_.setOnAction(e -> {
            if (engine_.getWorkpieceModel() == null) {
                engine_.setStock(engine_.buildAutoStockConfig());
                fitView();
            }
            engine_.simulateCuttingJson();
            refresh();
        });

        exportStlBtn_ = new Button();
        exportStlBtn_.setOnAction(e -> exportCutStlDialog());

        resetStockBtn_ = new Button();
        resetStockBtn_.setOnAction(e -> {
            engine_.resetStock();
            refresh();
        });

        FlowPane stockActions = new FlowPane(6.0d, 6.0d,
                autoStockBtn_, load3dBtn_, cutAllBtn_, exportStlBtn_, resetStockBtn_);

        stockInfoArea_ = new TextArea();
        stockInfoArea_.setEditable(false);
        stockInfoArea_.setFont(Font.font("Consolas", 11.5d));
        VBox.setVgrow(stockInfoArea_, Priority.ALWAYS);
        stockBox.getChildren().addAll(stockActions, stockInfoArea_);
        stockTab_ = new Tab("Stock", stockBox);

        // Tab 4: Tools
        toolsTab_ = createToolsTab();

        // Tab 5: Fanuc Parameters
        paramsTab_ = createParametersTab();

        // Tab 6: DecoTofu Ladders Integration
        laddersTab_ = createLaddersTab();

        tabs.getTabs().addAll(programTab_, statusTab_, variablesTab_, stockTab_, toolsTab_, paramsTab_, laddersTab_);
        return tabs;
    }

    private Tab createLaddersTab() {
        VBox box = new VBox(8.0d);
        box.setPadding(new Insets(10.0d));

        laddersConnStatusLabel_ = headerLabel();
        laddersConnStatusLabel_.setWrapText(true);

        laddersEnableToggle_ = new ToggleButton("Link ON");
        laddersEnableToggle_.setOnAction(e -> {
            if (!updatingUi_ && (laddersLink_ != null)) {
                laddersLink_.setEnabled(laddersEnableToggle_.isSelected());
                refresh();
            }
        });
        laddersSyncBtn_ = new Button("Sync Now");
        laddersSyncBtn_.setOnAction(e -> onLaddersSyncNow());
        laddersPresetBtn_ = new Button("Default Map");
        laddersPresetBtn_.setOnAction(e -> onLaddersApplyPreset());
        laddersClearBtn_ = new Button("Clear");
        laddersClearBtn_.setOnAction(e -> onLaddersClearMappings());
        laddersOpenBtn_ = new Button("Open Ladders");
        laddersOpenBtn_.setOnAction(e -> onLaddersOpen());
        laddersRunBtn_ = new Button("Run PLC");
        laddersRunBtn_.setOnAction(e -> onLaddersStart());
        laddersStopBtn_ = new Button("Stop PLC");
        laddersStopBtn_.setOnAction(e -> onLaddersStop());

        noTruncate(laddersEnableToggle_, laddersSyncBtn_, laddersPresetBtn_, laddersClearBtn_,
                laddersOpenBtn_, laddersRunBtn_, laddersStopBtn_);
        FlowPane actions = new FlowPane(6.0d, 6.0d,
                laddersEnableToggle_, laddersSyncBtn_, laddersPresetBtn_, laddersClearBtn_,
                laddersOpenBtn_, laddersRunBtn_, laddersStopBtn_);

        laddersPollLabel_ = new Label("Poll (ms):");
        laddersPollField_ = new TextField("50");
        laddersPollField_.setPrefWidth(60.0d);
        laddersPollField_.setOnAction(e -> onApplyLaddersPoll());
        laddersPollApplyBtn_ = new Button("Apply");
        laddersPollApplyBtn_.setOnAction(e -> onApplyLaddersPoll());
        noTruncate(laddersPollLabel_, laddersPollApplyBtn_);
        HBox pollBar = new HBox(6.0d, laddersPollLabel_, laddersPollField_, laddersPollApplyBtn_);
        pollBar.setAlignment(Pos.CENTER_LEFT);

        laddersMappingsList_ = new ListView<>();
        laddersMappingsList_.setPrefHeight(170.0d);
        VBox.setVgrow(laddersMappingsList_, Priority.ALWAYS);
        laddersMappingsList_.setCellFactory(lv -> new ListCell<>() {
            private final Font cellFont = Font.font("Consolas", 11.5d);

            @Override
            protected void updateItem(NcLaddersLink.SignalMapping item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || (item == null)) {
                    setText(null);
                    return;
                }
                setFont(cellFont);
                String dirTag = (item.direction() == NcLaddersLink.Direction.LADDERS_TO_NC) ? "PLC->NC" : "NC->PLC";
                Double lastVal = (laddersLink_ != null) ? laddersLink_.lastValueFor(item) : null;
                String valStr = (lastVal != null) ? formatParamVal(lastVal) : "-";
                setText(String.format(Locale.ROOT, "[%s] %-14s <-> %-16s = %s",
                        dirTag, item.address(), item.signal(), valStr));
            }
        });
        laddersMappingsList_.getSelectionModel().selectedItemProperty().addListener((obs, ov, nv) -> {
            if (!updatingUi_ && (nv != null)) {
                updatingUi_ = true;
                try {
                    laddersDirCombo_.setValue(nv.direction());
                    updateLaddersSignalChoices(nv.direction());
                    laddersSigCombo_.getEditor().setText(nv.signal());
                    laddersSigCombo_.setValue(nv.signal());
                    laddersAddrCombo_.getEditor().setText(nv.address());
                    laddersAddrCombo_.setValue(nv.address());
                } finally {
                    updatingUi_ = false;
                }
            }
        });

        GridPane form = new GridPane();
        form.setHgap(6.0d);
        form.setVgap(5.0d);
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setPercentWidth(32.0d);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setPercentWidth(68.0d);
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1);

        laddersDirLabel_ = new Label("Direction:");
        laddersDirCombo_ = new ComboBox<>();
        laddersDirCombo_.getItems().addAll(NcLaddersLink.Direction.LADDERS_TO_NC, NcLaddersLink.Direction.NC_TO_LADDERS);
        laddersDirCombo_.setValue(NcLaddersLink.Direction.LADDERS_TO_NC);
        laddersDirCombo_.setMaxWidth(Double.MAX_VALUE);
        laddersDirCombo_.setConverter(new StringConverter<>() {
            @Override
            public String toString(NcLaddersLink.Direction d) {
                if (d == NcLaddersLink.Direction.NC_TO_LADDERS) {
                    return "NC -> PLC";
                }
                return "PLC -> NC";
            }

            @Override
            public NcLaddersLink.Direction fromString(String s) {
                return NcLaddersLink.Direction.parse(s);
            }
        });
        laddersDirCombo_.setOnAction(e -> {
            if (!updatingUi_ && (laddersDirCombo_.getValue() != null)) {
                updateLaddersSignalChoices(laddersDirCombo_.getValue());
            }
        });

        laddersSigLabel_ = new Label("Signal:");
        laddersSigCombo_ = new ComboBox<>();
        laddersSigCombo_.setEditable(true);
        laddersSigCombo_.setMaxWidth(Double.MAX_VALUE);
        updateLaddersSignalChoices(NcLaddersLink.Direction.LADDERS_TO_NC);

        laddersAddrLabel_ = new Label("Address:");
        laddersAddrCombo_ = new ComboBox<>();
        laddersAddrCombo_.setEditable(true);
        laddersAddrCombo_.setMaxWidth(Double.MAX_VALUE);

        noTruncate(laddersDirLabel_, laddersSigLabel_, laddersAddrLabel_);
        form.add(laddersDirLabel_, 0, 0); form.add(laddersDirCombo_, 1, 0);
        form.add(laddersSigLabel_, 0, 1); form.add(laddersSigCombo_, 1, 1);
        form.add(laddersAddrLabel_, 0, 2); form.add(laddersAddrCombo_, 1, 2);

        laddersAddBtn_ = new Button("Add / Update");
        laddersAddBtn_.setOnAction(e -> onAddLaddersMapping());
        laddersRemoveBtn_ = new Button("Remove");
        laddersRemoveBtn_.setOnAction(e -> onRemoveLaddersMapping());
        laddersRefreshAddrBtn_ = new Button("Refresh Addr");
        laddersRefreshAddrBtn_.setOnAction(e -> onRefreshLaddersAddresses());
        noTruncate(laddersAddBtn_, laddersRemoveBtn_, laddersRefreshAddrBtn_);
        FlowPane formBtns = new FlowPane(6.0d, 6.0d, laddersAddBtn_, laddersRemoveBtn_, laddersRefreshAddrBtn_);

        laddersStatusLabel_ = headerLabel();
        laddersStatusLabel_.setWrapText(true);

        box.getChildren().addAll(
                laddersConnStatusLabel_,
                actions,
                pollBar,
                laddersMappingsList_,
                new Separator(),
                form,
                formBtns,
                laddersStatusLabel_);

        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab("Ladders", scroll);
    }

    private void updateLaddersSignalChoices(NcLaddersLink.Direction dir) {
        if (laddersSigCombo_ == null) {
            return;
        }
        List<String> items = (dir == NcLaddersLink.Direction.NC_TO_LADDERS)
                ? NcLaddersLink.OUTPUT_SIGNALS
                : NcLaddersLink.INPUT_SIGNALS;
        laddersSigCombo_.getItems().setAll(items);
        if (!items.isEmpty()) {
            laddersSigCombo_.setValue(items.get(0));
            laddersSigCombo_.getEditor().setText(items.get(0));
        }
    }

    private void onLaddersSyncNow() {
        if (laddersLink_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        if (!laddersLink_.isAvailable()) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.unavailable"));
            return;
        }
        if (laddersLink_.syncNow()) {
            onRefreshLaddersAddresses();
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.notice.synced"));
        } else {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.invalid", laddersLink_.bridge().lastError()));
        }
        refresh();
    }

    private void onLaddersApplyPreset() {
        if (laddersLink_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        laddersLink_.applyDefaultMappings();
        laddersStatusLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.notice.presetLoaded",
                laddersLink_.listMappings().size()));
        refresh();
    }

    private void onLaddersClearMappings() {
        if (laddersLink_ == null) {
            return;
        }
        laddersLink_.clearMappings();
        refresh();
    }

    private void onLaddersOpen() {
        if (laddersLink_ == null) {
            return;
        }
        if (!laddersLink_.bridge().show()) {
            laddersStatusLabel_.setText(I18N.get(PluginI18n.resolveLocale(host_), "gcode.error.ladders.unavailable"));
        }
    }

    private void onLaddersStart() {
        if (laddersLink_ == null) {
            return;
        }
        if (!laddersLink_.bridge().start()) {
            laddersStatusLabel_.setText(I18N.get(PluginI18n.resolveLocale(host_), "gcode.error.ladders.unavailable"));
        }
        refresh();
    }

    private void onLaddersStop() {
        if (laddersLink_ == null) {
            return;
        }
        laddersLink_.bridge().stop();
        refresh();
    }

    private void onApplyLaddersPoll() {
        if ((laddersLink_ == null) || (laddersPollField_ == null)) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            int ms = Integer.parseInt(laddersPollField_.getText().trim());
            laddersLink_.setPollIntervalMs(ms);
            refresh();
        } catch (IllegalArgumentException ex) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.invalid", ex.getMessage()));
        }
    }

    private void onAddLaddersMapping() {
        if (laddersLink_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            NcLaddersLink.Direction dir = laddersDirCombo_.getValue();
            String sig = laddersSigCombo_.getEditor().getText();
            if ((sig == null) || sig.isBlank()) {
                sig = laddersSigCombo_.getValue();
            }
            String addr = laddersAddrCombo_.getEditor().getText();
            if ((addr == null) || addr.isBlank()) {
                addr = laddersAddrCombo_.getValue();
            }
            laddersLink_.addMapping(dir, sig, addr);
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.notice.added",
                    addr != null ? addr.trim() : "", sig != null ? sig.trim() : ""));
            refresh();
        } catch (IllegalArgumentException ex) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.invalid", ex.getMessage()));
        }
    }

    private void onRemoveLaddersMapping() {
        if (laddersLink_ == null) {
            return;
        }
        NcLaddersLink.SignalMapping sel = laddersMappingsList_.getSelectionModel().getSelectedItem();
        if (sel == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        if (laddersLink_.removeMapping(sel.direction(), sel.signal(), sel.address())) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.notice.removed",
                    sel.address(), sel.signal()));
            refresh();
        }
    }

    private void onRefreshLaddersAddresses() {
        if (laddersLink_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        if (!laddersLink_.isAvailable()) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.unavailable"));
            return;
        }
        try {
            String raw = laddersLink_.bridge().addressesJson();
            JsonElement el = JsonParser.parseString(raw);
            List<String> addrs = new ArrayList<>();
            if (el.isJsonArray()) {
                for (JsonElement item : el.getAsJsonArray()) {
                    if (item.isJsonObject() && item.getAsJsonObject().has("address")) {
                        String a = item.getAsJsonObject().get("address").getAsString();
                        if (LaddersBridge.isValidGlobalAddress(a) && !addrs.contains(a)) {
                            addrs.add(a);
                        }
                    }
                }
            }
            String curText = laddersAddrCombo_.getEditor().getText();
            laddersAddrCombo_.getItems().setAll(addrs);
            if ((curText != null) && !curText.isBlank()) {
                laddersAddrCombo_.getEditor().setText(curText);
            }
        } catch (RuntimeException ex) {
            laddersStatusLabel_.setText(I18N.get(loc, "gcode.error.ladders.invalid", ex.getMessage()));
        }
    }

    private Tab createParametersTab() {
        VBox box = new VBox(8.0d);
        box.setPadding(new Insets(10.0d));

        paramsSeriesLabel_ = headerLabel();
        paramsSeriesLabel_.setWrapText(true);

        paramsFilterField_ = new TextField();
        paramsFilterField_.textProperty().addListener((obs, ov, nv) -> applyParameterFilter());
        HBox.setHgrow(paramsFilterField_, Priority.ALWAYS);

        paramsKnownOnlyCheck_ = new CheckBox();
        paramsKnownOnlyCheck_.setSelected(true);
        paramsKnownOnlyCheck_.setOnAction(e -> applyParameterFilter());
        noTruncate(paramsKnownOnlyCheck_);

        HBox filterBar = new HBox(6.0d, paramsFilterField_, paramsKnownOnlyCheck_);
        filterBar.setAlignment(Pos.CENTER_LEFT);

        paramsListView_ = new ListView<>();
        paramsListView_.setPrefHeight(160.0d);
        VBox.setVgrow(paramsListView_, Priority.ALWAYS);
        paramsListView_.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ParamEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                String axPart = (item.axis() > 0) ? (" A" + item.axis() + "(" + item.axisName() + ")") : "";
                String valPart = "BIT".equals(item.kind())
                        ? item.bits()
                        : formatParamVal(item.value());
                setText(String.format(Locale.ROOT, "N%05d%s = %s  [%s] %s",
                        item.number(), axPart, valPart, item.category(), item.name()));
            }
        });
        paramsListView_.getSelectionModel().selectedItemProperty().addListener((obs, ov, nv) -> {
            if (!updatingUi_ && nv != null) {
                populateParamForm(nv);
            }
        });

        GridPane form = new GridPane();
        form.setHgap(6.0d);
        form.setVgap(5.0d);
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setPercentWidth(36.0d);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setPercentWidth(64.0d);
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1);

        paramNumLabel_ = new Label();
        paramNumField_ = new TextField("3401");
        paramAxisLabel_ = new Label();
        paramAxisField_ = new TextField("0");
        paramValLabel_ = new Label();
        paramValField_ = new TextField("1");
        paramValField_.textProperty().addListener((obs, ov, nv) -> {
            if (!syncingParamBits_) {
                syncBitsFromValueField();
            }
        });

        form.add(paramNumLabel_, 0, 0); form.add(paramNumField_, 1, 0);
        form.add(paramAxisLabel_, 0, 1); form.add(paramAxisField_, 1, 1);
        form.add(paramValLabel_, 0, 2); form.add(paramValField_, 1, 2);

        paramBitsHeaderLabel_ = headerLabel();
        GridPane bitsGrid = new GridPane();
        bitsGrid.setHgap(8.0d);
        bitsGrid.setVgap(4.0d);
        paramBitBoxes_ = new CheckBox[8];
        for (int b = 7; b >= 0; b--) {
            CheckBox cb = new CheckBox("#" + b);
            cb.setOnAction(e -> {
                if (!syncingParamBits_) {
                    syncValueFieldFromBits();
                }
            });
            paramBitBoxes_[b] = cb;
            int col = (7 - b) % 4;
            int row = (7 - b) / 4;
            bitsGrid.add(cb, col, row);
        }

        paramDescLabel_ = headerLabel();
        paramDescLabel_.setWrapText(true);

        paramApplyBtn_ = new Button("Apply");
        paramResetBtn_ = new Button("Reset");
        paramLoadBtn_ = new Button("Load...");
        paramSaveFanucBtn_ = new Button("Save Fanuc...");
        paramSaveJsonBtn_ = new Button("Save JSON...");

        paramApplyBtn_.setOnAction(e -> onApplyParamForm());
        paramResetBtn_.setOnAction(e -> {
            Locale loc = PluginI18n.resolveLocale(host_);
            engine_.resetParameters();
            paramStatusLabel_.setText(I18N.get(loc, "gcode.viewer.params.status.reset"));
            refresh();
        });
        paramLoadBtn_.setOnAction(e -> onLoadParamFile());
        paramSaveFanucBtn_.setOnAction(e -> onSaveParamFile(true));
        paramSaveJsonBtn_.setOnAction(e -> onSaveParamFile(false));

        FlowPane buttons = new FlowPane(6.0d, 6.0d,
                paramApplyBtn_, paramResetBtn_, paramLoadBtn_, paramSaveFanucBtn_, paramSaveJsonBtn_);

        paramStatusLabel_ = headerLabel();
        paramStatusLabel_.setWrapText(true);

        box.getChildren().addAll(
                paramsSeriesLabel_,
                filterBar,
                paramsListView_,
                new Separator(),
                form,
                paramBitsHeaderLabel_,
                bitsGrid,
                paramDescLabel_,
                buttons,
                paramStatusLabel_);

        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab("Parameters", scroll);
    }

    private static String formatParamVal(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9d) {
            return Long.toString(Math.round(v));
        }
        return String.format(Locale.ROOT, "%.4f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private void populateParamForm(ParamEntry entry) {
        syncingParamBits_ = true;
        try {
            paramNumField_.setText(String.valueOf(entry.number()));
            paramAxisField_.setText(String.valueOf(entry.axis()));
            boolean isBit = "BIT".equals(entry.kind());
            paramValField_.setText(isBit ? entry.bits() : formatParamVal(entry.value()));
            paramDescLabel_.setText(entry.description());
            for (int b = 0; b < 8; b++) {
                CheckBox cb = paramBitBoxes_[b];
                if (isBit) {
                    String bn = (entry.bitNames().size() == 8) ? (" " + entry.bitNames().get(b)) : "";
                    cb.setText("#" + b + bn);
                    cb.setSelected(FanucParameters.getBit(entry.value(), b));
                    cb.setDisable(false);
                } else {
                    cb.setText("#" + b);
                    cb.setSelected(false);
                    cb.setDisable(true);
                }
            }
        } finally {
            syncingParamBits_ = false;
        }
    }

    private void syncBitsFromValueField() {
        String txt = paramValField_.getText().trim();
        double val;
        try {
            if (txt.matches("^[01]{8}$")) {
                val = FanucParameters.parseBitString(txt);
            } else {
                val = Double.parseDouble(txt);
            }
        } catch (IllegalArgumentException ex) {
            return;
        }
        syncingParamBits_ = true;
        try {
            for (int b = 0; b < 8; b++) {
                if (!paramBitBoxes_[b].isDisabled()) {
                    paramBitBoxes_[b].setSelected(FanucParameters.getBit(val, b));
                }
            }
        } finally {
            syncingParamBits_ = false;
        }
    }

    private void syncValueFieldFromBits() {
        int mask = 0;
        for (int b = 0; b < 8; b++) {
            if (paramBitBoxes_[b].isSelected()) {
                mask |= (1 << b);
            }
        }
        syncingParamBits_ = true;
        try {
            paramValField_.setText(FanucParameters.formatBits(mask));
        } finally {
            syncingParamBits_ = false;
        }
    }

    private void applyParameterFilter() {
        if (paramsListView_ == null) {
            return;
        }
        String q = (paramsFilterField_ != null && paramsFilterField_.getText() != null)
                ? paramsFilterField_.getText().trim().toLowerCase(Locale.ROOT)
                : "";
        boolean knownOnly = (paramsKnownOnlyCheck_ != null) && paramsKnownOnlyCheck_.isSelected() && q.isEmpty();
        List<ParamEntry> filtered = new ArrayList<>();
        for (ParamEntry pe : allParamEntries_) {
            if (knownOnly && "Custom".equals(pe.category())) {
                continue;
            }
            if (q.isEmpty()
                    || String.valueOf(pe.number()).contains(q)
                    || pe.name().toLowerCase(Locale.ROOT).contains(q)
                    || pe.category().toLowerCase(Locale.ROOT).contains(q)) {
                filtered.add(pe);
            }
        }
        ParamEntry prev = paramsListView_.getSelectionModel().getSelectedItem();
        updatingUi_ = true;
        try {
            paramsListView_.getItems().setAll(filtered);
            if (prev != null) {
                for (ParamEntry pe : filtered) {
                    if ((pe.number() == prev.number()) && (pe.axis() == prev.axis())) {
                        paramsListView_.getSelectionModel().select(pe);
                        break;
                    }
                }
            }
        } finally {
            updatingUi_ = false;
        }
    }

    private void onApplyParamForm() {
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            int num = Integer.parseInt(paramNumField_.getText().trim());
            int ax = Integer.parseInt(paramAxisField_.getText().trim());
            String valTxt = paramValField_.getText().trim();
            FanucParameters.Series s = FanucParameters.Series.fromProfile(
                    engine_.currentTemplate().systemVariableProfile());
            FanucParameters.ParamDef def = FanucParameters.findDefinition(s, num);
            double val = ((def != null && def.isBit()) && valTxt.matches("^[01]{8}$"))
                    ? FanucParameters.parseBitString(valTxt)
                    : Double.parseDouble(valTxt);
            if (!engine_.setParameter(num, ax, val)) {
                paramStatusLabel_.setText(I18N.get(loc, "gcode.error.param.invalid", num));
                return;
            }
            paramStatusLabel_.setText(I18N.get(loc, "gcode.viewer.params.status.saved", num));
            refresh();
        } catch (IllegalArgumentException ex) {
            paramStatusLabel_.setText(I18N.get(loc, "gcode.error.param.invalid", ex.getMessage()));
        }
    }

    private void onLoadParamFile() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(loc, "gcode.viewer.params.load"));
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(
                        "CNC Backup / Parameters (*.txt, *.prm, *.ofs, *.dat, *.var, *.json, *.nc, *.cnc)",
                        "*.txt", "*.prm", "*.ofs", "*.dat", "*.var", "*.json", "*.nc", "*.cnc"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        if (host_ != null && host_.webPath() != null && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        List<File> files = chooser.showOpenMultipleDialog(stage_);
        if ((files == null) || files.isEmpty()) {
            return;
        }
        StringBuilder status = new StringBuilder();
        for (File file : files) {
            try {
                String content = FanucParameters.readTextFileWithFallback(file.toPath());
                GCodeEngine.BackupImportSummary sum = engine_.importFanucBackupText(content, false);
                String line = switch (sum.kind()) {
                    case MACRO_VARIABLES -> I18N.get(loc, "gcode.viewer.params.status.loadedMacro",
                            sum.importedCount(), sum.detailCount());
                    case PITCH_ERROR -> I18N.get(loc, "gcode.viewer.params.status.loadedPitch",
                            sum.importedCount(), sum.detailCount());
                    case TOOL_OFFSETS -> I18N.get(loc, "gcode.viewer.params.status.loadedToolOffsets",
                            sum.importedCount(), sum.detailCount());
                    case CNC_PARAMETERS -> I18N.get(loc, "gcode.viewer.params.status.loaded",
                            sum.importedCount());
                };
                if (!status.isEmpty()) {
                    status.append('\n');
                }
                status.append(file.getName()).append(": ").append(line);
            } catch (IOException | IllegalArgumentException ex) {
                if (!status.isEmpty()) {
                    status.append('\n');
                }
                status.append(file.getName()).append(": ")
                        .append(I18N.get(loc, "gcode.error.param.invalid", ex.getMessage()));
            }
        }
        paramStatusLabel_.setText(status.toString());
        lastSyncedTools_ = List.of();
        lastSyncedParamRevision_ = -1L;
        lastVarsText_ = "";
        refresh();
    }

    private void onLoadMacroFile() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(loc, "gcode.viewer.vars.loadMacro"));
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(
                        "Macro Variable Files (*.txt, *.dat, *.prm, *.var, *.nc, *.cnc, *.json)",
                        "*.txt", "*.dat", "*.prm", "*.var", "*.nc", "*.cnc", "*.json"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        if (host_ != null && host_.webPath() != null && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        File file = chooser.showOpenDialog(stage_);
        if (file == null) {
            return;
        }
        try {
            String content = FanucParameters.readTextFileWithFallback(file.toPath());
            int count = engine_.importMacroVariablesText(content, false);
            if (varsStatusLabel_ != null) {
                varsStatusLabel_.setText(I18N.get(loc, "gcode.viewer.vars.status.loaded", count));
                varsStatusLabel_.setVisible(true);
                varsStatusLabel_.setManaged(true);
            }
            lastVarsText_ = "";
            refresh();
        } catch (IOException | IllegalArgumentException ex) {
            if (varsStatusLabel_ != null) {
                varsStatusLabel_.setText(I18N.get(loc, "gcode.error.param.invalid", ex.getMessage()));
                varsStatusLabel_.setVisible(true);
                varsStatusLabel_.setManaged(true);
            }
        }
    }

    private void onSaveParamFile(boolean fanucText) {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(loc, fanucText ? "gcode.viewer.params.saveFanuc" : "gcode.viewer.params.saveJson"));
        if (fanucText) {
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fanuc Parameter (*.txt, *.prm)", "*.txt", "*.prm"));
            chooser.setInitialFileName("parameters.txt");
        } else {
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON (*.json)", "*.json"));
            chooser.setInitialFileName("parameters.json");
        }
        if (host_ != null && host_.webPath() != null && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        File file = chooser.showSaveDialog(stage_);
        if (file == null) {
            return;
        }
        try {
            String content = fanucText ? engine_.exportParametersFanucText() : engine_.exportParametersJson();
            Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
            paramStatusLabel_.setText(I18N.get(loc, "gcode.viewer.params.status.savedFile", file.getName()));
        } catch (IOException ex) {
            paramStatusLabel_.setText(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private Tab createToolsTab() {
        VBox toolsBox = new VBox(8.0d);
        toolsBox.setPadding(new Insets(10.0d));

        toolPresetLabel_ = headerLabel();
        toolPresetCombo_ = new ComboBox<>();
        toolPresetCombo_.getItems().setAll(ToolPresets.listAll());
        toolPresetCombo_.setMinWidth(120.0d);
        toolPresetCombo_.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(toolPresetCombo_, Priority.ALWAYS);
        toolPresetCombo_.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ToolPresets.ToolPreset item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || item == null) ? null : item.id() + " - " + item.spec().description());
            }
        });
        toolPresetCombo_.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(ToolPresets.ToolPreset item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || item == null) ? null : item.id() + " - " + item.spec().description());
            }
        });
        if (!toolPresetCombo_.getItems().isEmpty()) {
            toolPresetCombo_.getSelectionModel().selectFirst();
        }
        addPresetBtn_ = new Button("Add Preset");
        addPresetBtn_.setOnAction(e -> onAddToolPreset());
        noTruncate(addPresetBtn_);
        HBox presetRow = new HBox(6.0d, toolPresetCombo_, addPresetBtn_);
        presetRow.setAlignment(Pos.CENTER_LEFT);

        toolListView_ = new ListView<>();
        toolListView_.setPrefHeight(130.0d);
        toolListView_.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ToolEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                String mark = item.active() ? "* " : "  ";
                double wear = engine_.getStateSnapshot().lengthWearOffsets().getOrDefault(item.number(), 0.0d);
                String hInfo = ((Math.abs(item.spec().lengthOffset()) > 1e-6d) || (Math.abs(wear) > 1e-6d))
                        ? String.format(Locale.ROOT, " H=%.2f%s",
                                item.spec().lengthOffset(),
                                (Math.abs(wear) > 1e-6d) ? String.format(Locale.ROOT, "(%+.2f)", wear) : "")
                        : "";
                setText(String.format(Locale.ROOT, "%sT%d | %s Ø%.2f%s | %s",
                        mark, item.number(), item.spec().type().name(),
                        item.spec().diameter(), hInfo, item.spec().description()));
                Region swatch = new Region();
                swatch.setPrefSize(10.0d, 10.0d);
                swatch.setMinSize(10.0d, 10.0d);
                Color c = resolveToolColor(item.number(), item.spec());
                String hex = toHexColor(c);
                swatch.setStyle("-fx-background-color: " + hex + "; -fx-border-color: #334155; -fx-border-width: 0.5;");
                setGraphic(swatch);
            }
        });
        toolListView_.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
            if (!updatingUi_ && newVal != null) {
                populateToolForm(newVal.number(), newVal.spec());
            }
        });

        GridPane form = new GridPane();
        form.setHgap(6.0d);
        form.setVgap(5.0d);
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setPercentWidth(42.0d);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setPercentWidth(58.0d);
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1);

        toolNumLabel_ = new Label();
        toolNumField_ = new TextField("1");
        toolTypeLabel_ = new Label();
        toolTypeCombo_ = new ComboBox<>();
        toolTypeCombo_.getItems().setAll(GCodeTemplate.ToolType.values());
        toolTypeCombo_.setValue(GCodeTemplate.ToolType.FLAT);
        toolTypeCombo_.setMaxWidth(Double.MAX_VALUE);
        toolDescLabel_ = new Label();
        toolDescField_ = new TextField();
        toolDiaLabel_ = new Label();
        toolDiaField_ = new TextField("6.0");
        toolLenOffLabel_ = new Label();
        toolLenOffField_ = new TextField("0.0");
        toolFluteLenLabel_ = new Label();
        toolFluteLenField_ = new TextField("18.0");
        toolTipAngleLabel_ = new Label();
        toolTipAngleField_ = new TextField("180.0");
        toolCornerRLabel_ = new Label();
        toolCornerRField_ = new TextField("0.0");
        toolFlutesLabel_ = new Label();
        toolFlutesField_ = new TextField("2");
        toolShankLabel_ = new Label();
        toolShankField_ = new TextField("6.0");
        toolOverallLabel_ = new Label();
        toolOverallField_ = new TextField("57.0");
        toolColorLabel_ = new Label();
        toolColorPicker_ = new ColorPicker(Color.web("#38BDF8"));
        toolColorPicker_.setMaxWidth(Double.MAX_VALUE);

        int r = 0;
        form.add(toolNumLabel_, 0, r); form.add(toolNumField_, 1, r++);
        form.add(toolTypeLabel_, 0, r); form.add(toolTypeCombo_, 1, r++);
        form.add(toolDescLabel_, 0, r); form.add(toolDescField_, 1, r++);
        form.add(toolDiaLabel_, 0, r); form.add(toolDiaField_, 1, r++);
        form.add(toolLenOffLabel_, 0, r); form.add(toolLenOffField_, 1, r++);
        form.add(toolFluteLenLabel_, 0, r); form.add(toolFluteLenField_, 1, r++);
        form.add(toolTipAngleLabel_, 0, r); form.add(toolTipAngleField_, 1, r++);
        form.add(toolCornerRLabel_, 0, r); form.add(toolCornerRField_, 1, r++);
        form.add(toolFlutesLabel_, 0, r); form.add(toolFlutesField_, 1, r++);
        form.add(toolShankLabel_, 0, r); form.add(toolShankField_, 1, r++);
        form.add(toolOverallLabel_, 0, r); form.add(toolOverallField_, 1, r++);
        form.add(toolColorLabel_, 0, r); form.add(toolColorPicker_, 1, r);

        toolSaveBtn_ = new Button("Save");
        toolRemoveBtn_ = new Button("Remove");
        toolActivateBtn_ = new Button("Set Active");
        toolLoadJsonBtn_ = new Button("Load JSON");
        toolSaveJsonBtn_ = new Button("Save JSON");

        toolSaveBtn_.setOnAction(e -> onSaveToolForm());
        toolRemoveBtn_.setOnAction(e -> onRemoveSelectedTool());
        toolActivateBtn_.setOnAction(e -> onActivateSelectedTool());
        toolLoadJsonBtn_.setOnAction(e -> onLoadToolTableJson());
        toolSaveJsonBtn_.setOnAction(e -> onSaveToolTableJson());

        FlowPane actions = new FlowPane(6.0d, 6.0d,
                toolSaveBtn_, toolRemoveBtn_, toolActivateBtn_,
                toolLoadJsonBtn_, toolSaveJsonBtn_);

        toolStatusLabel_ = headerLabel();
        toolStatusLabel_.setWrapText(true);

        toolsBox.getChildren().addAll(
                toolPresetLabel_,
                presetRow,
                toolListView_,
                new Separator(),
                form,
                actions,
                toolStatusLabel_);

        ScrollPane scroll = new ScrollPane(toolsBox);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return new Tab("Tools", scroll);
    }

    private HBox createTimelineBar() {
        HBox bar = new HBox(10.0d);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("status-bar");

        progressSlider_ = new Slider(0.0d, 1.0d, 0.0d);
        HBox.setHgrow(progressSlider_, Priority.ALWAYS);
        progressSlider_.valueProperty().addListener((o, ov, nv) -> {
            if (!updatingUi_ && progressSlider_.isValueChanging()) {
                memoryDiagnosticPreview_ = null;
                engine_.seekProgress(nv.doubleValue());
                refresh();
            }
        });
        progressSlider_.setOnMouseReleased(e -> {
            if (!updatingUi_) {
                memoryDiagnosticPreview_ = null;
                engine_.seekProgress(progressSlider_.getValue());
                refresh();
            }
        });

        lineCounterLabel_ = new Label("Line 0 / 0");
        timeCounterLabel_ = new Label("0.0s / 0.0s");
        lineCounterLabel_.setMinWidth(100.0d);
        timeCounterLabel_.setMinWidth(120.0d);
        timeCounterLabel_.setAlignment(Pos.CENTER_RIGHT);
        noTruncate(lineCounterLabel_, timeCounterLabel_);

        bar.getChildren().addAll(lineCounterLabel_, progressSlider_, timeCounterLabel_);
        return bar;
    }

    private static Label headerLabel() {
        Label l = new Label();
        l.getStyleClass().add("plugin-muted-label");
        return l;
    }

    private static void noTruncate(Region... nodes) {
        for (Region node : nodes) {
            if (node != null) {
                node.setMinWidth(Region.USE_PREF_SIZE);
            }
        }
    }

    void show() {
        Stage s = ensureStage();
        s.show();
        s.toFront();
    }

    void hide() {
        if (stage_ != null) {
            stage_.hide();
        }
    }

    boolean isShowing() {
        return (stage_ != null) && stage_.isShowing();
    }

    void close() {
        if (stage_ != null) {
            stage_.close();
            stage_ = null;
        }
    }

    void setViewMode(ViewMode mode) {
        if (mode == null) {
            return;
        }
        viewMode_ = mode;
        if (viewCombo_ != null) {
            updatingUi_ = true;
            try {
                viewCombo_.setValue(mode);
            } finally {
                updatingUi_ = false;
            }
        }
        fitView();
        redraw();
    }

    ViewMode viewMode() {
        return viewMode_;
    }

    void setShowRapids(boolean show) {
        showRapids_ = show;
        if (rapidsToggle_ != null) {
            rapidsToggle_.setSelected(show);
        }
        redraw();
    }

    void setShowLimits(boolean show) {
        showLimits_ = show;
        if (limitsToggle_ != null) {
            limitsToggle_.setSelected(show);
        }
        redraw();
    }

    void setShowStock(boolean show) {
        showStock_ = show;
        if (stockToggle_ != null) {
            stockToggle_.setSelected(show);
        }
        redraw();
    }

    void setShowModels(boolean show) {
        showModels_ = show;
        if (modelsToggle_ != null) {
            modelsToggle_.setSelected(show);
        }
        redraw();
    }

    void setShowToolpath(boolean show) {
        showToolpath_ = show;
        if (toolpathToggle_ != null) {
            toolpathToggle_.setSelected(show);
        }
        redraw();
    }

    void setShowHud(boolean show) {
        showHud_ = show;
        if (hudToggle_ != null) {
            hudToggle_.setSelected(show);
        }
        redraw();
    }

    void setCameraJson(JsonObject obj) {
        if (obj == null) {
            return;
        }
        if (obj.has("yaw") && !obj.get("yaw").isJsonNull()) {
            double v = obj.get("yaw").getAsDouble();
            if (Double.isFinite(v)) {
                yawDeg_ = v;
            }
        }
        if (obj.has("pitch") && !obj.get("pitch").isJsonNull()) {
            double v = obj.get("pitch").getAsDouble();
            if (Double.isFinite(v)) {
                pitchDeg_ = Math.max(-89.0d, Math.min(89.0d, v));
            }
        }
        if (obj.has("zoom") && !obj.get("zoom").isJsonNull()) {
            double v = obj.get("zoom").getAsDouble();
            if (Double.isFinite(v)) {
                zoom_ = Math.max(0.05d, Math.min(200.0d, v));
            }
        }
        if (obj.has("panX") && !obj.get("panX").isJsonNull()) {
            double v = obj.get("panX").getAsDouble();
            if (Double.isFinite(v)) {
                panX_ = v;
            }
        }
        if (obj.has("panY") && !obj.get("panY").isJsonNull()) {
            double v = obj.get("panY").getAsDouble();
            if (Double.isFinite(v)) {
                panY_ = v;
            }
        }
        if (obj.has("centerX") && !obj.get("centerX").isJsonNull()) {
            double v = obj.get("centerX").getAsDouble();
            if (Double.isFinite(v)) {
                centerX_ = v;
            }
        }
        if (obj.has("centerY") && !obj.get("centerY").isJsonNull()) {
            double v = obj.get("centerY").getAsDouble();
            if (Double.isFinite(v)) {
                centerY_ = v;
            }
        }
        if (obj.has("centerZ") && !obj.get("centerZ").isJsonNull()) {
            double v = obj.get("centerZ").getAsDouble();
            if (Double.isFinite(v)) {
                centerZ_ = v;
            }
        }
        redraw();
    }

    void resetCamera() {
        yawDeg_ = 35.0d;
        pitchDeg_ = 32.0d;
        fitView();
    }

    boolean selectTab(String tabName) {
        if ((inspectorTabs_ == null) || (tabName == null)) {
            return false;
        }
        Tab target = switch (tabName.trim().toUpperCase(Locale.ROOT)) {
            case "PROGRAM", "EDITOR" -> programTab_;
            case "STATUS" -> statusTab_;
            case "VARIABLES", "VARS" -> variablesTab_;
            case "STOCK", "MODEL", "MODELS" -> stockTab_;
            case "TOOLS", "TOOL" -> toolsTab_;
            case "PARAMS", "PARAMETERS" -> paramsTab_;
            case "LADDERS", "LADDER", "PLC" -> laddersTab_;
            default -> null;
        };
        if (target == null) {
            return false;
        }
        inspectorTabs_.getSelectionModel().select(target);
        refresh();
        return true;
    }

    void applyTheme(String theme) {
        darkTheme_ = PluginTheme.isDark(theme);
        if ((stage_ != null) && (stage_.getScene() != null)) {
            PluginTheme.applyToScene(stage_.getScene(), host_, theme);
        }
        redraw();
    }

    void applyLocale(Locale locale) {
        if (stage_ == null) {
            return;
        }
        Locale loc = (locale != null) ? locale : PluginI18n.resolveLocale(host_);
        stage_.setTitle(I18N.get(loc, "gcode.viewer.title"));
        stepBackBtn_.setText(I18N.get(loc, "gcode.viewer.stepBack"));
        stepBtn_.setText(I18N.get(loc, "gcode.viewer.step"));
        stopBtn_.setText(I18N.get(loc, "gcode.viewer.stop"));
        resetBtn_.setText(I18N.get(loc, "gcode.viewer.reset"));
        if (clearMenuBtn_ != null) {
            clearMenuBtn_.setText(I18N.get(loc, "gcode.viewer.clearMenu"));
            clearPosItem_.setText(I18N.get(loc, "gcode.viewer.clearPos"));
            clearVarsItem_.setText(I18N.get(loc, "gcode.viewer.clearVars"));
            clearStateItem_.setText(I18N.get(loc, "gcode.viewer.clearState"));
        }
        fitBtn_.setText(I18N.get(loc, "gcode.viewer.fit"));
        rapidsToggle_.setText(I18N.get(loc, "gcode.viewer.rapids"));
        limitsToggle_.setText(I18N.get(loc, "gcode.viewer.limits"));
        stockToggle_.setText(I18N.get(loc, "gcode.viewer.stock"));
        modelsToggle_.setText(I18N.get(loc, "gcode.viewer.models"));
        toolpathToggle_.setText(I18N.get(loc, "gcode.viewer.path"));
        onTopToggle_.setText(I18N.get(loc, "gcode.viewer.onTop"));
        templateLabel_.setText(I18N.get(loc, "gcode.viewer.template"));
        programTab_.setText(I18N.get(loc, "gcode.viewer.tab.program"));
        statusTab_.setText(I18N.get(loc, "gcode.viewer.tab.status"));
        variablesTab_.setText(I18N.get(loc, "gcode.viewer.tab.variables"));
        stockTab_.setText(I18N.get(loc, "gcode.viewer.tab.stock"));
        toolsTab_.setText(I18N.get(loc, "gcode.viewer.tab.tools"));
        toolPresetLabel_.setText(I18N.get(loc, "gcode.viewer.tools.preset"));
        addPresetBtn_.setText(I18N.get(loc, "gcode.viewer.tools.addPreset"));
        toolNumLabel_.setText(I18N.get(loc, "gcode.viewer.tools.number"));
        toolTypeLabel_.setText(I18N.get(loc, "gcode.viewer.tools.type"));
        toolDescLabel_.setText(I18N.get(loc, "gcode.viewer.tools.description"));
        toolDiaLabel_.setText(I18N.get(loc, "gcode.viewer.tools.diameter"));
        toolLenOffLabel_.setText(I18N.get(loc, "gcode.viewer.tools.lengthOffset"));
        toolFluteLenLabel_.setText(I18N.get(loc, "gcode.viewer.tools.fluteLength"));
        toolTipAngleLabel_.setText(I18N.get(loc, "gcode.viewer.tools.tipAngle"));
        toolCornerRLabel_.setText(I18N.get(loc, "gcode.viewer.tools.cornerRadius"));
        toolFlutesLabel_.setText(I18N.get(loc, "gcode.viewer.tools.flutes"));
        toolShankLabel_.setText(I18N.get(loc, "gcode.viewer.tools.shankDiameter"));
        toolOverallLabel_.setText(I18N.get(loc, "gcode.viewer.tools.overallLength"));
        toolColorLabel_.setText(I18N.get(loc, "gcode.viewer.tools.color"));
        toolSaveBtn_.setText(I18N.get(loc, "gcode.viewer.tools.save"));
        toolRemoveBtn_.setText(I18N.get(loc, "gcode.viewer.tools.remove"));
        toolActivateBtn_.setText(I18N.get(loc, "gcode.viewer.tools.activate"));
        toolLoadJsonBtn_.setText(I18N.get(loc, "gcode.viewer.tools.loadJson"));
        toolSaveJsonBtn_.setText(I18N.get(loc, "gcode.viewer.tools.saveJson"));
        paramsTab_.setText(I18N.get(loc, "gcode.viewer.tab.params"));
        if (laddersTab_ != null) {
            laddersTab_.setText(I18N.get(loc, "gcode.viewer.tab.ladders"));
            laddersEnableToggle_.setText(I18N.get(loc, "gcode.viewer.ladders.enable"));
            laddersSyncBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.syncNow"));
            laddersPresetBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.preset"));
            laddersClearBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.clear"));
            laddersOpenBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.open"));
            laddersRunBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.run"));
            laddersStopBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.stop"));
            laddersPollLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.pollMs"));
            laddersPollApplyBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.apply"));
            laddersDirLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.direction"));
            laddersSigLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.signal"));
            laddersAddrLabel_.setText(I18N.get(loc, "gcode.viewer.ladders.address"));
            laddersAddBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.add"));
            laddersRemoveBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.remove"));
            laddersRefreshAddrBtn_.setText(I18N.get(loc, "gcode.viewer.ladders.refreshAddresses"));
        }
        paramsFilterField_.setPromptText(I18N.get(loc, "gcode.viewer.params.filter"));
        paramsKnownOnlyCheck_.setText(I18N.get(loc, "gcode.viewer.params.knownOnly"));
        paramNumLabel_.setText(I18N.get(loc, "gcode.viewer.params.number"));
        paramAxisLabel_.setText(I18N.get(loc, "gcode.viewer.params.axis"));
        paramValLabel_.setText(I18N.get(loc, "gcode.viewer.params.value"));
        paramBitsHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.params.bits"));
        paramApplyBtn_.setText(I18N.get(loc, "gcode.viewer.params.apply"));
        paramResetBtn_.setText(I18N.get(loc, "gcode.viewer.params.reset"));
        paramLoadBtn_.setText(I18N.get(loc, "gcode.viewer.params.load"));
        paramSaveFanucBtn_.setText(I18N.get(loc, "gcode.viewer.params.saveFanuc"));
        paramSaveJsonBtn_.setText(I18N.get(loc, "gcode.viewer.params.saveJson"));
        if (varsLoadBtn_ != null) {
            varsLoadBtn_.setText(I18N.get(loc, "gcode.viewer.vars.loadMacro"));
        }
        if (varsClearBtn_ != null) {
            varsClearBtn_.setText(I18N.get(loc, "gcode.viewer.vars.clear"));
        }
        openFileBtn_.setText(I18N.get(loc, "gcode.viewer.editor.open"));
        saveFileBtn_.setText(I18N.get(loc, "gcode.viewer.editor.save"));
        applyProgramBtn_.setText(I18N.get(loc, "gcode.viewer.editor.apply"));
        newProgramBtn_.setText(I18N.get(loc, "gcode.viewer.editor.new"));
        sampleProgramBtn_.setText(I18N.get(loc, "gcode.viewer.editor.sample"));
        runProgramLabel_.setText(I18N.get(loc, "gcode.viewer.program.target"));
        runSelectedProgramBtn_.setText(I18N.get(loc, "gcode.viewer.program.run"));
        addMemoryBtn_.setText(I18N.get(loc, "gcode.viewer.program.addMemory"));
        if (loadMemoryFilesBtn_ != null) {
            loadMemoryFilesBtn_.setText(I18N.get(loc, "gcode.viewer.program.loadMemory"));
        }
        if (convertLabel_ != null) {
            convertLabel_.setText(I18N.get(loc, "gcode.viewer.convert.target"));
        }
        if (convertApplyBtn_ != null) {
            convertApplyBtn_.setText(I18N.get(loc, "gcode.viewer.convert.apply"));
        }
        if (convertSaveBtn_ != null) {
            convertSaveBtn_.setText(I18N.get(loc, "gcode.viewer.convert.save"));
        }
        if (coordOriginLabel_ != null) {
            coordOriginLabel_.setText(I18N.get(loc, "gcode.viewer.coord.origin"));
        }
        if (coordApplyBtn_ != null) {
            coordApplyBtn_.setText(I18N.get(loc, "gcode.viewer.coord.apply"));
        }
        if (coordResetBtn_ != null) {
            coordResetBtn_.setText(I18N.get(loc, "gcode.viewer.coord.reset"));
        }
        if (coordPresetCombo_ != null) {
            coordPresetCombo_.setConverter(new StringConverter<>() {
                @Override
                public String toString(String preset) {
                    if (preset == null) {
                        return "";
                    }
                    return switch (preset) {
                        case CoordinateSystemConfig.PRESET_FRONT_LEFT -> I18N.get(loc, "gcode.viewer.coord.preset.frontLeft");
                        case CoordinateSystemConfig.PRESET_REAR_LEFT -> I18N.get(loc, "gcode.viewer.coord.preset.rearLeft");
                        case CoordinateSystemConfig.PRESET_FRONT_RIGHT -> I18N.get(loc, "gcode.viewer.coord.preset.frontRight");
                        case CoordinateSystemConfig.PRESET_REAR_RIGHT -> I18N.get(loc, "gcode.viewer.coord.preset.rearRight");
                        case CoordinateSystemConfig.PRESET_CENTER -> I18N.get(loc, "gcode.viewer.coord.preset.center");
                        default -> I18N.get(loc, "gcode.viewer.coord.preset.custom");
                    };
                }

                @Override
                public String fromString(String s) {
                    return CoordinateSystemConfig.PRESET_CUSTOM;
                }
            });
            String cur = coordPresetCombo_.getValue();
            coordPresetCombo_.setValue(null);
            coordPresetCombo_.setValue(cur);
        }
        if (formatHeaderLabel_ != null) {
            formatHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.status.format"));
        }
        if (coordSysHeaderLabel_ != null) {
            coordSysHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.status.coordSystem"));
        }
        if (optSwitchesHeaderLabel_ != null) {
            optSwitchesHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.status.optionalSwitches"));
        }
        if (optSwitchHeaderLabel_ != null) {
            optSwitchHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.switch.header"));
            optStopToggle_.setText(I18N.get(loc, "gcode.viewer.switch.optStop"));
            blockSkipToggle_.setText(I18N.get(loc, "gcode.viewer.switch.blockSkip"));
            blockSkipLevelsMenu_.setText(I18N.get(loc, "gcode.viewer.switch.blockSkipLevels"));
            singleBlockToggle_.setText(I18N.get(loc, "gcode.viewer.switch.singleBlock"));
            dryRunToggle_.setText(I18N.get(loc, "gcode.viewer.switch.dryRun"));
            machineLockToggle_.setText(I18N.get(loc, "gcode.viewer.switch.machineLock"));
            mstLockToggle_.setText(I18N.get(loc, "gcode.viewer.switch.mstLock"));
            optSwitchResetBtn_.setText(I18N.get(loc, "gcode.viewer.switch.clear"));
        }
        if (settingsMenuBtn_ != null) {
            settingsMenuBtn_.setText(I18N.get(loc, "gcode.viewer.settings.menu"));
            settingsSaveItem_.setText(I18N.get(loc, "gcode.viewer.settings.save"));
            settingsLoadItem_.setText(I18N.get(loc, "gcode.viewer.settings.load"));
            settingsSaveDefaultItem_.setText(I18N.get(loc, "gcode.viewer.settings.saveDefault"));
            settingsRestoreSavedItem_.setText(I18N.get(loc, "gcode.viewer.settings.restoreSaved"));
            settingsRestorePrevItem_.setText(I18N.get(loc, "gcode.viewer.settings.restorePrevious"));
            settingsRestoreDefaultsItem_.setText(I18N.get(loc, "gcode.viewer.settings.restoreDefaults"));
        }
        if (hudToggle_ != null) {
            hudToggle_.setText(I18N.get(loc, "gcode.viewer.hud"));
        }
        if (camResetBtn_ != null) {
            camResetBtn_.setText(I18N.get(loc, "gcode.viewer.cam.reset"));
        }
        if (gotoLineLabel_ != null) {
            gotoLineLabel_.setText(I18N.get(loc, "gcode.viewer.editor.gotoLine"));
        }
        if (gotoLineBtn_ != null) {
            gotoLineBtn_.setText(I18N.get(loc, "gcode.viewer.editor.goto"));
        }
        if (followExecToggle_ != null) {
            followExecToggle_.setText(I18N.get(loc, "gcode.viewer.editor.follow"));
        }
        if (diagFilterCombo_ != null) {
            diagFilterCombo_.setConverter(new StringConverter<>() {
                @Override
                public String toString(String v) {
                    if (v == null) {
                        return "";
                    }
                    return switch (v) {
                        case "ERROR" -> I18N.get(loc, "gcode.viewer.diag.filter.error");
                        case "WARNING" -> I18N.get(loc, "gcode.viewer.diag.filter.warning");
                        default -> I18N.get(loc, "gcode.viewer.diag.filter.all");
                    };
                }

                @Override
                public String fromString(String s) {
                    return "ALL";
                }
            });
            String cur = diagFilterCombo_.getValue();
            diagFilterCombo_.setValue(null);
            diagFilterCombo_.setValue(cur);
        }
        diagnosticsHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.editor.diagnostics"));
        if (diagCopyBtn_ != null) {
            diagCopyBtn_.setText(I18N.get(loc, "gcode.viewer.editor.diagCopy"));
        }
        if (diagExportBtn_ != null) {
            diagExportBtn_.setText(I18N.get(loc, "gcode.viewer.editor.diagExport"));
        }
        mdiInput_.setPromptText(I18N.get(loc, "gcode.viewer.mdi.prompt"));
        mdiSendBtn_.setText(I18N.get(loc, "gcode.viewer.mdi.send"));
        autoStockBtn_.setText(I18N.get(loc, "gcode.viewer.stock.auto"));
        load3dBtn_.setText(I18N.get(loc, "gcode.viewer.stock.load3d"));
        cutAllBtn_.setText(I18N.get(loc, "gcode.viewer.stock.cutAll"));
        exportStlBtn_.setText(I18N.get(loc, "gcode.viewer.stock.exportStl"));
        resetStockBtn_.setText(I18N.get(loc, "gcode.viewer.stock.reset"));
        speedLabel_.setText(I18N.get(loc, "gcode.viewer.speed"));
        viewLabel_.setText(I18N.get(loc, "gcode.viewer.view"));
        viewCombo_.setConverter(new StringConverter<>() {
            @Override
            public String toString(ViewMode mode) {
                if (mode == null) {
                    return "3D";
                }
                return switch (mode) {
                    case ISO_3D -> I18N.get(loc, "gcode.viewer.view.iso");
                    case XY -> I18N.get(loc, "gcode.viewer.view.xy");
                    case XZ -> I18N.get(loc, "gcode.viewer.view.xz");
                    case YZ -> I18N.get(loc, "gcode.viewer.view.yz");
                    case MULTI_ORTHO -> I18N.get(loc, "gcode.viewer.view.multiOrtho");
                    case QUAD -> I18N.get(loc, "gcode.viewer.view.quad");
                };
            }

            @Override
            public ViewMode fromString(String s) {
                return ViewMode.ISO_3D;
            }
        });
        tplHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.template"));
        statusHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.status"));
        wposHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.wpos"));
        mposHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.mpos"));
        modalHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.modal"));
        thermalHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.thermal"));
        codeHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.code"));
        hudHintLabel_.setText(I18N.get(loc, "gcode.viewer.hud.hint"));
        refresh();
    }

    void fitView() {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;

        List<ToolpathSegment> segs = engine_.getActiveSegments();
        for (ToolpathSegment s : segs) {
            minX = Math.min(minX, Math.min(s.x0(), s.x1()));
            minY = Math.min(minY, Math.min(s.y0(), s.y1()));
            minZ = Math.min(minZ, Math.min(s.z0(), s.z1()));
            maxX = Math.max(maxX, Math.max(s.x0(), s.x1()));
            maxY = Math.max(maxY, Math.max(s.y0(), s.y1()));
            maxZ = Math.max(maxZ, Math.max(s.z0(), s.z1()));
        }
        WorkpieceModel wp = engine_.getWorkpieceModel();
        if (wp != null) {
            if (wp.mode() == WorkpieceModel.Mode.HEIGHTFIELD) {
                minX = Math.min(minX, wp.minX());
                maxX = Math.max(maxX, wp.maxX());
                minY = Math.min(minY, wp.minY());
                maxY = Math.max(maxY, wp.maxY());
                float[] zb = wp.zBottom();
                float[] zt = wp.initialZTop();
                for (int i = 0; i < zb.length; i++) {
                    if (wp.mask()[i]) {
                        minZ = Math.min(minZ, zb[i]);
                        maxZ = Math.max(maxZ, zt[i]);
                    }
                }
            } else {
                float maxR = 0.0f;
                for (float r : wp.initialRadius()) {
                    if (r > maxR) maxR = r;
                }
                minX = Math.min(minX, -maxR);
                maxX = Math.max(maxX, maxR);
                minY = Math.min(minY, -maxR);
                maxY = Math.max(maxY, maxR);
                minZ = Math.min(minZ, wp.minZ());
                maxZ = Math.max(maxZ, wp.maxZ());
            }
        }
        for (Mesh3D m : engine_.getSceneModels()) {
            minX = Math.min(minX, m.minX());
            maxX = Math.max(maxX, m.maxX());
            minY = Math.min(minY, m.minY());
            maxY = Math.max(maxY, m.maxY());
            minZ = Math.min(minZ, m.minZ());
            maxZ = Math.max(maxZ, m.maxZ());
        }

        if (!Double.isFinite(minX)) {
            GCodeTemplate tpl = engine_.currentTemplate();
            GCodeTemplate.AxisLimit lx = tpl.limits().get("X");
            GCodeTemplate.AxisLimit ly = tpl.limits().get("Y");
            GCodeTemplate.AxisLimit lz = tpl.limits().get("Z");
            minX = (lx != null) ? lx.min() : -50.0d;
            maxX = (lx != null) ? lx.max() : 50.0d;
            minY = (ly != null) ? ly.min() : -50.0d;
            maxY = (ly != null) ? ly.max() : 50.0d;
            minZ = (lz != null) ? lz.min() : -50.0d;
            maxZ = (lz != null) ? lz.max() : 50.0d;
        }

        CoordinateSystemConfig cs = engine_.getCoordinateSystem();
        double dMinX = Double.POSITIVE_INFINITY, dMaxX = Double.NEGATIVE_INFINITY;
        double dMinY = Double.POSITIVE_INFINITY, dMaxY = Double.NEGATIVE_INFINITY;
        double dMinZ = Double.POSITIVE_INFINITY, dMaxZ = Double.NEGATIVE_INFINITY;
        double[] xs = {minX, maxX};
        double[] ys = {minY, maxY};
        double[] zs = {minZ, maxZ};
        for (double cx : xs) {
            for (double cy : ys) {
                for (double cz : zs) {
                    double[] dp = cs.toDisplay(cx, cy, cz);
                    dMinX = Math.min(dMinX, dp[0]);
                    dMaxX = Math.max(dMaxX, dp[0]);
                    dMinY = Math.min(dMinY, dp[1]);
                    dMaxY = Math.max(dMaxY, dp[1]);
                    dMinZ = Math.min(dMinZ, dp[2]);
                    dMaxZ = Math.max(dMaxZ, dp[2]);
                }
            }
        }

        centerX_ = (dMinX + dMaxX) * 0.5d;
        centerY_ = (dMinY + dMaxY) * 0.5d;
        centerZ_ = (dMinZ + dMaxZ) * 0.5d;
        panX_ = 0.0d;
        panY_ = 0.0d;

        double span = Math.max(20.0d, Math.max(dMaxX - dMinX, Math.max(dMaxY - dMinY, dMaxZ - dMinZ)));
        double w = (canvas_ != null && canvas_.getWidth() > 50.0d) ? canvas_.getWidth() : 640.0d;
        double h = (canvas_ != null && canvas_.getHeight() > 50.0d) ? canvas_.getHeight() : 480.0d;
        if ((viewMode_ == ViewMode.MULTI_ORTHO) || (viewMode_ == ViewMode.QUAD)) {
            zoom_ = (Math.min(w * 0.5d, h * 0.5d) * 0.72d) / span;
        } else {
            zoom_ = (Math.min(w, h) * 0.65d) / span;
        }
        redraw();
    }

    void refresh() {
        if (stage_ == null) {
            return;
        }
        MachineState s = engine_.getStateSnapshot();
        GCodeTemplate tpl = engine_.currentTemplate();
        Locale loc = PluginI18n.resolveLocale(host_);

        updatingUi_ = true;
        try {
            playPauseBtn_.setText(engine_.isPlaying()
                    ? I18N.get(loc, "gcode.viewer.pause")
                    : I18N.get(loc, "gcode.viewer.play"));

            List<String> tplIds = engine_.listTemplates().stream().map(GCodeTemplate::id).toList();
            if (!templateCombo_.getItems().equals(tplIds)) {
                templateCombo_.getItems().setAll(tplIds);
            }
            if (!tpl.id().equals(templateCombo_.getValue())) {
                templateCombo_.setValue(tpl.id());
            }

            long rev = engine_.programRevision();
            if (lastSyncedProgramRevision_ != rev) {
                programEditorArea_.setText(engine_.getProgramText());
                programDirty_ = false;
                lastSyncedProgramRevision_ = rev;
            }
            updateEditorStatusLabel(loc);
            refreshDiagnosticsArea(loc);

            if (runProgramCombo_ != null) {
                List<ProgramChoice> choices = new ArrayList<>();
                choices.add(new ProgramChoice("", I18N.get(loc, "gcode.viewer.program.top")));
                String selectedId = engine_.getSelectedProgram();
                ProgramChoice activeChoice = choices.get(0);
                for (GCodeEngine.ProgramInfo pi : engine_.listPrograms()) {
                    String descPart = pi.description().isEmpty() ? "" : (" (" + pi.description() + ")");
                    String label = pi.id() + descPart + " [" + pi.source() + "]";
                    ProgramChoice pc = new ProgramChoice(pi.id(), label);
                    choices.add(pc);
                    if (pi.selected() || (!selectedId.isEmpty() && pi.id().equalsIgnoreCase(selectedId))) {
                        activeChoice = pc;
                    }
                }
                if (!choices.equals(lastProgramChoices_)) {
                    runProgramCombo_.getItems().setAll(choices);
                    lastProgramChoices_ = choices;
                }
                ProgramChoice curVal = runProgramCombo_.getValue();
                if ((curVal == null) || !curVal.id().equals(activeChoice.id())) {
                    runProgramCombo_.setValue(activeChoice);
                }
            }

            tplValueLabel_.setText(tpl.name() + " (" + tpl.id() + ")");
            NcProgramConverter.NcFormat nativeFmt = engine_.nativeFormat();
            if (formatValueLabel_ != null) {
                formatValueLabel_.setText(nativeFmt.displayName() + " (" + nativeFmt.id() + ")");
            }
            CoordinateSystemConfig csNow = engine_.getCoordinateSystem();
            if (coordSysValueLabel_ != null) {
                coordSysValueLabel_.setText(csNow.summary());
            }
            syncCoordSystemControls(csNow);
            OptionalSwitches swNow = engine_.getOptionalSwitches();
            if (optSwitchesValueLabel_ != null) {
                optSwitchesValueLabel_.setText(swNow.summary());
            }
            if (optStopToggle_ != null) {
                optStopToggle_.setSelected(swNow.optionalStop());
                blockSkipToggle_.setSelected(swNow.blockSkip());
                int activeSkipLevels = 0;
                for (int i = 0; i < 9; i++) {
                    boolean lvOn = swNow.isBlockSkipEnabled(i + 1);
                    blockSkipItems_[i].setSelected(lvOn);
                    if (lvOn) {
                        activeSkipLevels++;
                    }
                }
                String baseLvLabel = I18N.get(loc, "gcode.viewer.switch.blockSkipLevels");
                blockSkipLevelsMenu_.setText((activeSkipLevels > 0)
                        ? (baseLvLabel + " (" + activeSkipLevels + ")")
                        : baseLvLabel);
                singleBlockToggle_.setSelected(swNow.singleBlock());
                dryRunToggle_.setSelected(swNow.dryRun());
                if ((dryRunFeedField_ != null) && !dryRunFeedField_.isFocused()) {
                    double df = swNow.dryRunFeedMmPerMin();
                    dryRunFeedField_.setText((Math.abs(df - Math.rint(df)) < 1e-6d)
                            ? Long.toString(Math.round(df))
                            : String.format(Locale.ROOT, "%.1f", df));
                }
                machineLockToggle_.setSelected(swNow.machineLock());
                mstLockToggle_.setSelected(swNow.mstLock());
            }
            String pauseReason = s.pauseReason();
            String badgeText = ((s.status() == MachineState.ControllerStatus.PAUSE) && !pauseReason.isEmpty())
                    ? ("PAUSE (" + pauseReason + ")")
                    : s.status().name();
            statusBadgeLabel_.setText(badgeText);
            statusBadgeLabel_.getStyleClass().removeAll("plugin-badge-active", "plugin-badge-warn");
            if (s.status() == MachineState.ControllerStatus.RUN) {
                statusBadgeLabel_.getStyleClass().add("plugin-badge-active");
            } else if ((s.status() == MachineState.ControllerStatus.ALARM)
                    || (s.status() == MachineState.ControllerStatus.HOLD)
                    || ((s.status() == MachineState.ControllerStatus.PAUSE) && !pauseReason.isEmpty())) {
                statusBadgeLabel_.getStyleClass().add("plugin-badge-warn");
            }

            StringBuilder wp = new StringBuilder();
            wp.append(String.format(Locale.ROOT, "X: %8.3f  Y: %8.3f%nZ: %8.3f",
                    s.wx(), s.wy(), s.wz()));
            if (tpl.axes().contains("A")) {
                wp.append(String.format(Locale.ROOT, "  A: %8.3f", s.wa()));
            }
            if (tpl.axes().contains("E")) {
                wp.append(String.format(Locale.ROOT, "  E: %8.3f", s.e()));
            }
            wposValueLabel_.setText(wp.toString());

            mposValueLabel_.setText(String.format(Locale.ROOT, "X: %8.3f  Y: %8.3f%nZ: %8.3f",
                    s.mx(), s.my(), s.mz()));

            boolean isNativeNonIso = (nativeFmt == NcProgramConverter.NcFormat.HOMAG_MPR)
                    || (nativeFmt == NcProgramConverter.NcFormat.BIESSE_CIX)
                    || (nativeFmt == NcProgramConverter.NcFormat.SCM_XXL)
                    || (nativeFmt == NcProgramConverter.NcFormat.HEIDENHAIN)
                    || (nativeFmt == NcProgramConverter.NcFormat.SIEMENS_840D)
                    || (nativeFmt == NcProgramConverter.NcFormat.OKUMA_OSP);
            if (isNativeNonIso) {
                String blockStr = s.activeNativeBlock().isEmpty() ? "-" : s.activeNativeBlock();
                modalValueLabel_.setText(String.format(Locale.ROOT,
                        "[%s] %s%n%s %s  F=%.0f (%.0f%%) S=%.0f T%d",
                        nativeFmt.displayName(), blockStr,
                        s.activeWorkCs(), s.units().name(),
                        s.feedMmPerMin(), s.feedOverridePercent(), s.spindleRpm(), s.activeTool()));
            } else {
                modalValueLabel_.setText(String.format(Locale.ROOT,
                        "%s %s %s %s %s%nF=%.0f (%.0f%%) S=%.0f T%d",
                        s.motionMode(), s.activeWorkCs(), s.units().name(), s.plane().name(),
                        s.absoluteMode() ? "G90" : "G91",
                        s.feedMmPerMin(), s.feedOverridePercent(), s.spindleRpm(), s.activeTool()));
            }

            boolean hasThermal = (tpl.machineType() == GCodeTemplate.MachineType.PRINTER_3D);
            thermalHeaderLabel_.setVisible(hasThermal);
            thermalHeaderLabel_.setManaged(hasThermal);
            thermalValueLabel_.setVisible(hasThermal);
            thermalValueLabel_.setManaged(hasThermal);
            if (hasThermal) {
                thermalValueLabel_.setText(String.format(Locale.ROOT,
                        "E: %.1f/%.0f C  B: %.1f/%.0f C%nFan: %d  Fil: %.1f mm",
                        s.hotendTempC(), s.hotendTargetC(),
                        s.bedTempC(), s.bedTargetC(),
                        s.fanSpeed(), s.totalFilamentMm()));
            }

            int curLine = s.currentLine();
            int totalLines = s.totalLines();
            double totalDur = engine_.totalDurationSec();
            String lineText = I18N.get(loc, "gcode.viewer.timeline.line", curLine, totalLines);
            if (!s.activeProgramId().isEmpty() && !s.callStack().isEmpty()) {
                lineText = "[" + s.activeProgramId() + "] " + lineText;
            }
            lineCounterLabel_.setText(lineText);
            timeCounterLabel_.setText(I18N.get(loc, "gcode.viewer.timeline.time",
                    String.format(Locale.ROOT, "%.1fs", s.elapsedTimeSec()),
                    String.format(Locale.ROOT, "%.1fs", totalDur)));

            if (!progressSlider_.isValueChanging()) {
                progressSlider_.setValue(engine_.progress());
            }
            if ((followExecToggle_ != null) && followExecToggle_.isSelected()
                    && !programDirty_ && (curLine > 0) && (curLine != lastFollowedLine_)
                    && s.callStack().isEmpty()) {
                lastFollowedLine_ = curLine;
                highlightEditorLine(curLine, false);
            }

            if (memoryDiagnosticPreview_ != null) {
                int targetLine = Math.max(1, memoryDiagnosticPreview_.lineNumber());
                int start = Math.max(1, targetLine - 3);
                List<String> lines = engine_.getProgramLines(
                        memoryDiagnosticPreview_.programId(),
                        memoryDiagnosticPreview_.programNumber(),
                        memoryDiagnosticPreview_.source(),
                        start, 9);
                StringBuilder codeText = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    int ln = start + i;
                    codeText.append(ln == targetLine ? "> " : "  ")
                            .append(String.format(Locale.ROOT, "%4d: %s%n", ln, lines.get(i)));
                }
                String progLabel = !memoryDiagnosticPreview_.programId().isEmpty()
                        ? memoryDiagnosticPreview_.programId()
                        : (memoryDiagnosticPreview_.programNumber() >= 0
                                ? ("O" + memoryDiagnosticPreview_.programNumber())
                                : "MEMORY");
                codeHeaderLabel_.setText(I18N.get(loc, "gcode.viewer.inspector.codeDiag", progLabel, targetLine));
                setTextPreservingScroll(codePreviewArea_, codeText.toString());
            } else {
                int displayLine = (curLine > 0) ? curLine : ((totalLines > 0) ? 1 : 0);
                int start = Math.max(1, displayLine - 3);
                List<String> lines = engine_.getActiveSourceLines(start, 9);
                StringBuilder codeText = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    int ln = start + i;
                    codeText.append(((curLine > 0) && (ln == curLine)) ? "> " : "  ")
                            .append(String.format(Locale.ROOT, "%4d: %s%n", ln, lines.get(i)));
                }
                String header = I18N.get(loc, "gcode.viewer.inspector.code");
                String activeProg = !s.activeProgramId().isEmpty()
                        ? s.activeProgramId()
                        : ((s.currentProgramNumber() > 0) ? ("O" + s.currentProgramNumber()) : "");
                if (!activeProg.isEmpty()) {
                    header += " — " + activeProg;
                }
                if (!s.callStack().isEmpty()) {
                    header += "  [" + String.join(" -> ", s.callStack())
                            + (activeProg.isEmpty() ? "" : (" -> " + activeProg)) + "]";
                }
                codeHeaderLabel_.setText(header);
                setTextPreservingScroll(codePreviewArea_, codeText.toString());
            }

            // Refresh Variables Inspector Tab
            varsProfileLabel_.setText(I18N.get(loc, "gcode.viewer.vars.profile",
                    s.systemVariableProfile().name(), s.toolOffsetMemory().name()));
            varsDepthLabel_.setText(I18N.get(loc, "gcode.viewer.vars.depth", s.localScopeDepth()));
            boolean varsVisible = (inspectorTabs_ == null)
                    || (inspectorTabs_.getSelectionModel().getSelectedItem() == variablesTab_)
                    || lastVarsText_.isEmpty();
            if (varsVisible) {
                StringBuilder varsText = new StringBuilder();
                Map<String, Double> nativeVars = engine_.getNativeVariables();
                if (!nativeVars.isEmpty()) {
                    varsText.append("=== ").append(I18N.get(loc, "gcode.viewer.vars.native")).append(" ===\n");
                    for (Map.Entry<String, Double> e : nativeVars.entrySet()) {
                        varsText.append(String.format(Locale.ROOT, "%-8s = %.4f%n", e.getKey(), e.getValue()));
                    }
                    varsText.append('\n');
                }
                StepRecord lastRec = engine_.getLastStepRecord();
                if ((lastRec != null) && !lastRec.changedVariables().isEmpty()) {
                    varsText.append("=== ").append(I18N.get(loc, "gcode.viewer.vars.changed")).append(" ===\n");
                    for (Map.Entry<Integer, StepRecord.VarChange> e : lastRec.changedVariables().entrySet()) {
                        String prevStr = (e.getValue().before() != null)
                                ? String.format(Locale.ROOT, "%.4f", e.getValue().before()) : "#0";
                        String nextStr = (e.getValue().after() != null)
                                ? String.format(Locale.ROOT, "%.4f", e.getValue().after()) : "#0";
                        varsText.append(String.format(Locale.ROOT, "#%-4d: %s -> %s%n", e.getKey(), prevStr, nextStr));
                    }
                    varsText.append('\n');
                }
                varsText.append("=== ").append(I18N.get(loc, "gcode.viewer.vars.local")).append(" ===\n");
                Map<Integer, Double> locals = s.currentLocalVariables();
                if (locals.isEmpty()) {
                    varsText.append(I18N.get(loc, "gcode.viewer.vars.vacantAll")).append('\n');
                } else {
                    for (Map.Entry<Integer, Double> e : locals.entrySet()) {
                        varsText.append(String.format(Locale.ROOT, "#%-4d = %.4f%n", e.getKey(), e.getValue()));
                    }
                }
                varsText.append("\n=== ").append(I18N.get(loc, "gcode.viewer.vars.common")).append(" ===\n");
                Map<Integer, Double> commons = s.commonVariables();
                if (commons.isEmpty()) {
                    varsText.append(I18N.get(loc, "gcode.viewer.vars.vacantAll")).append('\n');
                } else {
                    Map<Integer, String> vnames = s.variableNames();
                    for (Map.Entry<Integer, Double> e : commons.entrySet()) {
                        String vname = vnames.get(e.getKey());
                        if ((vname != null) && !vname.isEmpty()) {
                            varsText.append(String.format(Locale.ROOT, "#%-4d [%s] = %.4f%n",
                                    e.getKey(), vname, e.getValue()));
                        } else {
                            varsText.append(String.format(Locale.ROOT, "#%-4d = %.4f%n",
                                    e.getKey(), e.getValue()));
                        }
                    }
                }
                varsText.append("\n=== ").append(I18N.get(loc, "gcode.viewer.vars.system")).append(" ===\n");
                for (Map.Entry<Integer, Double> e : s.getSystemVariables().entrySet()) {
                    varsText.append(String.format(Locale.ROOT, "#%-5d = %10.4f  (%s)%n",
                            e.getKey(), e.getValue(), s.variableName(e.getKey())));
                }
                String nextVarsText = varsText.toString();
                if (!nextVarsText.equals(lastVarsText_)) {
                    setTextPreservingScroll(varsArea_, nextVarsText);
                    lastVarsText_ = varsArea_.getText();
                }
            }

            // Refresh Parameters Tab
            if (paramsListView_ != null) {
                long pRev = engine_.parameterRevision();
                if (lastSyncedParamRevision_ != pRev) {
                    FanucParameters.Series ser = FanucParameters.Series.fromProfile(tpl.systemVariableProfile());
                    String caps = (FanucParameters.supportsG10L52(tpl.systemVariableProfile()) ? "G10 L50/L52" :
                            (FanucParameters.supportsG10L50(tpl.systemVariableProfile()) ? "G10 L50" : "-"))
                            + (FanucParameters.supportsPrmFunction(tpl.systemVariableProfile()) ? " | PRM[]" : "");
                    String seriesText = I18N.get(loc, "gcode.viewer.params.series", ser.name(), caps);
                    int pitchCount = engine_.pitchErrorCount();
                    if (pitchCount > 0) {
                        seriesText += "  |  " + I18N.get(loc, "gcode.viewer.params.pitchSummary",
                                pitchCount, engine_.pitchErrorNonZeroCount());
                    }
                    paramsSeriesLabel_.setText(seriesText);
                    JsonArray arr = engine_.listParametersJson();
                    List<ParamEntry> list = new ArrayList<>(arr.size());
                    for (int i = 0; i < arr.size(); i++) {
                        JsonObject o = arr.get(i).getAsJsonObject();
                        List<String> bitNames = new ArrayList<>();
                        if (o.has("bitNames") && o.get("bitNames").isJsonArray()) {
                            JsonArray bnArr = o.getAsJsonArray("bitNames");
                            for (int j = 0; j < bnArr.size(); j++) {
                                bitNames.add(bnArr.get(j).getAsString());
                            }
                        }
                        list.add(new ParamEntry(
                                o.get("number").getAsInt(),
                                o.get("axis").getAsInt(),
                                o.has("axisName") ? o.get("axisName").getAsString() : "",
                                o.get("value").getAsDouble(),
                                o.has("name") ? o.get("name").getAsString() : "",
                                o.has("category") ? o.get("category").getAsString() : "",
                                o.has("kind") ? o.get("kind").getAsString() : "REAL",
                                o.has("bits") ? o.get("bits").getAsString() : "",
                                bitNames,
                                o.has("description") ? o.get("description").getAsString() : ""));
                    }
                    allParamEntries_ = list;
                    lastSyncedParamRevision_ = pRev;
                    applyParameterFilter();
                }
            }

            // Refresh Tools Tab
            if (toolListView_ != null) {
                Map<Integer, GCodeTemplate.ToolSpec> table = engine_.getToolTableSnapshot();
                int activeTool = s.activeTool();
                List<ToolEntry> entries = new ArrayList<>(table.size());
                for (Map.Entry<Integer, GCodeTemplate.ToolSpec> e : table.entrySet()) {
                    entries.add(new ToolEntry(e.getKey(), e.getValue(), e.getKey() == activeTool));
                }
                if (!entries.equals(lastSyncedTools_)) {
                    ToolEntry prev = toolListView_.getSelectionModel().getSelectedItem();
                    int prevNum = (prev != null) ? prev.number() : -1;
                    toolListView_.getItems().setAll(entries);
                    lastSyncedTools_ = entries;
                    ToolEntry toSelect = null;
                    for (ToolEntry te : entries) {
                        if (te.number() == prevNum) {
                            toSelect = te;
                            break;
                        }
                    }
                    if (toSelect == null && !entries.isEmpty()) {
                        toSelect = entries.get(0);
                    }
                    if (toSelect != null) {
                        toolListView_.getSelectionModel().select(toSelect);
                        if (prev == null) {
                            populateToolForm(toSelect.number(), toSelect.spec());
                        }
                    }
                }
            }

            // Refresh Ladders Tab
            if ((laddersLink_ != null) && (laddersConnStatusLabel_ != null)) {
                boolean avail = laddersLink_.isAvailable();
                boolean plcRun = avail && laddersLink_.isLaddersRunning();
                JsonObject st = laddersLink_.getStatusJson();
                long syncCnt = st.has("syncCount") ? st.get("syncCount").getAsLong() : 0L;
                String availTxt = I18N.get(loc, avail
                        ? "gcode.viewer.ladders.status.available"
                        : "gcode.viewer.ladders.status.unavailable");
                String runTxt = I18N.get(loc, plcRun
                        ? "gcode.viewer.ladders.state.running"
                        : "gcode.viewer.ladders.state.stopped");
                laddersConnStatusLabel_.setText(availTxt + "  |  " + runTxt + "  |  Sync: " + syncCnt);
                laddersEnableToggle_.setSelected(laddersLink_.isEnabled());
                if ((laddersPollField_ != null) && !laddersPollField_.isFocused()) {
                    laddersPollField_.setText(Integer.toString(laddersLink_.pollIntervalMs()));
                }
                List<NcLaddersLink.SignalMapping> maps = laddersLink_.listMappings();
                if (!maps.equals(lastSyncedLaddersMappings_)) {
                    laddersMappingsList_.getItems().setAll(maps);
                    lastSyncedLaddersMappings_ = maps;
                } else {
                    laddersMappingsList_.refresh();
                }
            }

            // Refresh Stock Inspector Tab
            StringBuilder stockText = new StringBuilder();
            WorkpieceModel stockWp = engine_.getWorkpieceModel();
            if (stockWp == null) {
                stockText.append(I18N.get(loc, "gcode.viewer.stock.none")).append('\n');
            } else {
                double remVol = Math.max(0.0d, stockWp.initialVolumeMm3() - stockWp.removedVolumeMm3());
                double pct = (stockWp.initialVolumeMm3() > 1e-9d)
                        ? (stockWp.removedVolumeMm3() / stockWp.initialVolumeMm3()) * 100.0d : 0.0d;
                stockText.append(stockWp.shapeName()).append(" (").append(stockWp.mode().name()).append(")\n");
                stockText.append(I18N.get(loc, "gcode.viewer.stock.volume",
                        String.format(Locale.ROOT, "%.1f", stockWp.initialVolumeMm3()),
                        String.format(Locale.ROOT, "%.1f", remVol),
                        String.format(Locale.ROOT, "%.1f (%.1f%%)", stockWp.removedVolumeMm3(), pct))).append('\n');
                int totalCol = stockWp.rapidCollisionCount()
                        + stockWp.spindleOffCutCount() + stockWp.fixtureCollisionCount();
                stockText.append(I18N.get(loc, "gcode.viewer.stock.collisions",
                        totalCol, stockWp.rapidCollisionCount(),
                        stockWp.spindleOffCutCount(), stockWp.fixtureCollisionCount()))
                        .append("\n");
                for (WorkpieceModel.CollisionEvent ev : stockWp.collisions()) {
                    stockText.append(String.format(Locale.ROOT, "  L%d [%s] %s%n",
                            ev.lineNumber(), ev.type(), ev.message()));
                }
            }
            List<Mesh3D> models = engine_.getSceneModels();
            if (!models.isEmpty()) {
                stockText.append("\n=== ").append(I18N.get(loc, "gcode.viewer.stock.models")).append(" ===\n");
                for (Mesh3D m : models) {
                    stockText.append(String.format(Locale.ROOT, "%s [%s] (%d tris)%n",
                            m.name(), m.role().name(), m.triangleCount()));
                }
            }
            String nextStockText = stockText.toString();
            if (!nextStockText.equals(lastStockText_)) {
                setTextPreservingScroll(stockInfoArea_, nextStockText);
                lastStockText_ = stockInfoArea_.getText();
            }
        } finally {
            updatingUi_ = false;
        }
        redraw();
    }

    private static boolean isAnyScrollBarPressed(TextArea area) {
        for (Node node : area.lookupAll(".scroll-bar")) {
            if ((node instanceof ScrollBar sb) && sb.isPressed()) {
                return true;
            }
        }
        return false;
    }

    private void setTextPreservingScroll(TextArea area, String newText) {
        if (area == null) {
            return;
        }
        String safe = (newText != null) ? newText : "";
        if (safe.equals(area.getText())) {
            return;
        }
        if (isAnyScrollBarPressed(area)) {
            return;
        }
        ScrollPane sp = (area.lookup(".scroll-pane") instanceof ScrollPane found) ? found : null;
        double[] saved = pendingScrollRestore_.get(area);
        if (saved == null) {
            saved = new double[]{
                area.getScrollTop(),
                area.getScrollLeft(),
                (sp != null) ? sp.getVvalue() : -1.0d,
                (sp != null) ? sp.getHvalue() : -1.0d
            };
            pendingScrollRestore_.put(area, saved);
            final double[] target = saved;
            Platform.runLater(() -> {
                pendingScrollRestore_.remove(area);
                area.setScrollTop(target[0]);
                area.setScrollLeft(target[1]);
                if (sp != null) {
                    if (target[2] >= 0.0d) {
                        sp.setVvalue(target[2]);
                    }
                    if (target[3] >= 0.0d) {
                        sp.setHvalue(target[3]);
                    }
                }
            });
        }
        area.setText(safe);
        area.setScrollTop(saved[0]);
        area.setScrollLeft(saved[1]);
        if (sp != null) {
            if (saved[2] >= 0.0d) {
                sp.setVvalue(saved[2]);
            }
            if (saved[3] >= 0.0d) {
                sp.setHvalue(saved[3]);
            }
        }
    }

    void redraw() {
        if (canvas_ == null) {
            return;
        }
        double w = canvas_.getWidth();
        double h = canvas_.getHeight();
        if ((w <= 1.0d) || (h <= 1.0d)) {
            return;
        }
        GraphicsContext gc = canvas_.getGraphicsContext2D();
        Color bg = darkTheme_ ? Color.web("#0f1318") : Color.web("#f8fafc");
        Color dividerColor = darkTheme_ ? Color.web("#334155") : Color.web("#cbd5e1");

        gc.setFill(bg);
        gc.fillRect(0.0d, 0.0d, w, h);

        GCodeTemplate tpl = engine_.currentTemplate();
        MachineState state = engine_.getStateSnapshot();
        List<ToolpathSegment> segs = engine_.getActiveSegments();
        boolean programLoaded = engine_.getProgramInfo().get("loaded").getAsBoolean();

        if (viewMode_ == ViewMode.MULTI_ORTHO) {
            double hw = w * 0.5d;
            double hh = h * 0.5d;
            double subMin = Math.max(1.0d, Math.min(hw, hh));
            double leftScale = Math.min(2.0d, Math.max(1.0d, Math.min(hw, h) / subMin));
            renderSceneViewport(gc, 0.0d, 0.0d, hw, h, ViewMode.XY, "XY (Top)", leftScale, tpl, state, segs, programLoaded);
            renderSceneViewport(gc, hw, 0.0d, hw, hh, ViewMode.XZ, "XZ (Front)", 1.0d, tpl, state, segs, programLoaded);
            renderSceneViewport(gc, hw, hh, hw, hh, ViewMode.YZ, "YZ (Side)", 1.0d, tpl, state, segs, programLoaded);
            gc.setStroke(dividerColor);
            gc.setLineWidth(1.5d);
            gc.setLineDashes((double[]) null);
            gc.strokeLine(hw, 0.0d, hw, h);
            gc.strokeLine(hw, hh, w, hh);
        } else if (viewMode_ == ViewMode.QUAD) {
            double hw = w * 0.5d;
            double hh = h * 0.5d;
            renderSceneViewport(gc, 0.0d, 0.0d, hw, hh, ViewMode.XY, "XY (Top)", 1.0d, tpl, state, segs, programLoaded);
            renderSceneViewport(gc, hw, 0.0d, hw, hh, ViewMode.ISO_3D, "3D", 1.0d, tpl, state, segs, programLoaded);
            renderSceneViewport(gc, 0.0d, hh, hw, hh, ViewMode.XZ, "XZ (Front)", 1.0d, tpl, state, segs, programLoaded);
            renderSceneViewport(gc, hw, hh, hw, hh, ViewMode.YZ, "YZ (Side)", 1.0d, tpl, state, segs, programLoaded);
            gc.setStroke(dividerColor);
            gc.setLineWidth(1.5d);
            gc.setLineDashes((double[]) null);
            gc.strokeLine(hw, 0.0d, hw, h);
            gc.strokeLine(0.0d, hh, w, hh);
        } else {
            renderSceneViewport(gc, 0.0d, 0.0d, w, h, viewMode_, null, 1.0d, tpl, state, segs, programLoaded);
        }

        if (showHud_) {
            drawHudOverlay(gc, w, h, state);
        }
    }

    private void renderSceneViewport(GraphicsContext gc,
            double vx, double vy, double w, double h,
            ViewMode mode, String paneBadge, double zoomScale,
            GCodeTemplate tpl, MachineState state,
            List<ToolpathSegment> segs, boolean programLoaded) {
        Color gridColor = darkTheme_ ? Color.web("#1e293b") : Color.web("#e2e8f0");
        Color limitColor = darkTheme_ ? Color.web("#475569", 0.55) : Color.web("#94a3b8", 0.65);
        Color rapidColor = darkTheme_ ? Color.web("#64748b", 0.65) : Color.web("#94a3b8", 0.75);
        Color cutFutureColor = darkTheme_ ? Color.web("#334155") : Color.web("#cbd5e1");
        Color cutDoneColor = darkTheme_ ? Color.web("#38bdf8") : Color.web("#0284c7");
        Color extrudeDoneColor = darkTheme_ ? Color.web("#fb923c") : Color.web("#ea580c");

        ViewMode prevMode = renderViewMode_;
        double prevScale = renderZoomScale_;
        renderViewMode_ = mode;
        renderZoomScale_ = zoomScale;
        gc.save();
        try {
            gc.beginPath();
            gc.rect(vx, vy, w, h);
            gc.clip();
            gc.translate(vx, vy);

            drawGrid(gc, w, h, gridColor);
            if (showLimits_) {
                drawSoftLimitBox(gc, w, h, limitColor);
            }
            drawOriginTriad(gc, w, h);

            if (showStock_) {
                WorkpieceModel wp = engine_.getWorkpieceModel();
                if (wp != null) {
                    drawWorkpiece(gc, w, h, wp, state.toolTable());
                }
            }
            if (showModels_) {
                drawSceneModels(gc, w, h, engine_.getSceneModels());
            }

            double curTime = state.elapsedTimeSec();
            double tol = Math.max(0.05d, tpl.arcSegmentToleranceMm());

            if (showToolpath_) {
                for (ToolpathSegment seg : segs) {
                    if ((seg.type() == ToolpathSegment.SegmentType.DWELL)
                            || (seg.type() == ToolpathSegment.SegmentType.TOOL_CHANGE)
                            || (seg.type() == ToolpathSegment.SegmentType.SPINDLE)) {
                        continue;
                    }
                    boolean isRapid = (seg.type() == ToolpathSegment.SegmentType.RAPID)
                            || (seg.type() == ToolpathSegment.SegmentType.HOME);
                    if (isRapid && !showRapids_) {
                        continue;
                    }

                    boolean fullyDone = !programLoaded || (seg.endTimeSec() <= curTime + 1e-9d);
                    boolean partial = programLoaded && (seg.startTimeSec() < curTime) && (curTime < seg.endTimeSec());

                    Color doneColor = switch (seg.type()) {
                        case RAPID, HOME -> rapidColor;
                        case EXTRUDE -> extrudeDoneColor;
                        case LASER_CUT -> Color.color(1.0d, 0.25d, 0.25d, Math.max(0.35d, seg.laserPower()));
                        default -> cutDoneColor;
                    };
                    Color futureColor = isRapid ? rapidColor : cutFutureColor;

                    gc.setLineWidth(isRapid ? 1.0d : 1.75d);
                    if (isRapid) {
                        gc.setLineDashes(5.0d, 5.0d);
                    } else {
                        gc.setLineDashes((double[]) null);
                    }

                    double[][] pts = seg.samplePolyline(tol);
                    if (fullyDone) {
                        gc.setStroke(doneColor);
                        strokePolyline(gc, w, h, pts);
                    } else if (!partial) {
                        gc.setStroke(futureColor);
                        strokePolyline(gc, w, h, pts);
                    } else {
                        double dur = seg.durationSec();
                        double ratio = (dur > 1e-9d) ? (curTime - seg.startTimeSec()) / dur : 1.0d;
                        int splitIdx = Math.max(1, Math.min(pts.length - 1, (int) Math.floor(ratio * (pts.length - 1))));
                        double[] head = seg.interpolateAt(ratio);
                        gc.setStroke(doneColor);
                        gc.beginPath();
                        double[] p0 = project(pts[0][0], pts[0][1], pts[0][2], w, h);
                        gc.moveTo(p0[0], p0[1]);
                        for (int i = 1; i < splitIdx; i++) {
                            double[] pi = project(pts[i][0], pts[i][1], pts[i][2], w, h);
                            gc.lineTo(pi[0], pi[1]);
                        }
                        double[] ph = project(head[0], head[1], head[2], w, h);
                        gc.lineTo(ph[0], ph[1]);
                        gc.stroke();

                        gc.setStroke(futureColor);
                        gc.beginPath();
                        gc.moveTo(ph[0], ph[1]);
                        for (int i = splitIdx; i < pts.length; i++) {
                            double[] pi = project(pts[i][0], pts[i][1], pts[i][2], w, h);
                            gc.lineTo(pi[0], pi[1]);
                        }
                        gc.stroke();
                    }
                }
            }
            gc.setLineDashes((double[]) null);

            // Draw live 3D tool / cutter marker
            drawCutter(gc, w, h, state);

            if (paneBadge != null) {
                gc.setFont(Font.font("Consolas", 11.0d));
                double bw = Math.max(46.0d, paneBadge.length() * 7.5d + 14.0d);
                gc.setFill(darkTheme_ ? Color.web("#0b1220", 0.78) : Color.web("#ffffff", 0.85));
                gc.fillRoundRect(8.0d, 8.0d, bw, 20.0d, 4.0d, 4.0d);
                gc.setStroke(darkTheme_ ? Color.web("#334155") : Color.web("#cbd5e1"));
                gc.setLineWidth(1.0d);
                gc.strokeRoundRect(8.0d, 8.0d, bw, 20.0d, 4.0d, 4.0d);
                gc.setFill(darkTheme_ ? Color.web("#e2e8f0") : Color.web("#0f172a"));
                gc.fillText(paneBadge, 15.0d, 22.0d);
            }
        } finally {
            gc.restore();
            renderViewMode_ = prevMode;
            renderZoomScale_ = prevScale;
        }
    }

    private void drawHudOverlay(GraphicsContext gc, double w, double h, MachineState state) {
        CoordinateSystemConfig cs = engine_.getCoordinateSystem();
        NcProgramConverter.NcFormat fmt = engine_.nativeFormat();
        String line1 = String.format(Locale.ROOT, "%s  Zoom: %.2fx  |  %s",
                viewMode_.name(), zoom_, fmt.displayName());
        String line2 = cs.summary();
        String line3 = String.format(Locale.ROOT,
                "WPos X:%.2f Y:%.2f Z:%.2f | T%d S%.0f F%.0f | L%d/%d",
                state.wx(), state.wy(), state.wz(),
                state.activeTool(), state.spindleRpm(), state.feedMmPerMin(),
                state.currentLine(), state.totalLines());

        OptionalSwitches sw = state.optionalSwitches();
        String pr = state.pauseReason();
        boolean laddersOn = (laddersLink_ != null) && laddersLink_.isEnabled();
        boolean showLine4 = sw.anyActive() || !pr.isEmpty() || laddersOn;
        double boxW = Math.min(w - 20.0d, 410.0d);
        double boxH = showLine4 ? 78.0d : 62.0d;
        double x = 10.0d;
        double y = h - boxH - 10.0d;
        if ((boxW < 120.0d) || (y < 8.0d)) {
            return;
        }
        gc.setFill(darkTheme_ ? Color.web("#0b1220", 0.78) : Color.web("#ffffff", 0.84));
        gc.fillRoundRect(x, y, boxW, boxH, 6.0d, 6.0d);
        gc.setStroke(darkTheme_ ? Color.web("#334155", 0.85) : Color.web("#cbd5e1", 0.90));
        gc.setLineWidth(1.0d);
        gc.strokeRoundRect(x, y, boxW, boxH, 6.0d, 6.0d);

        gc.setFont(Font.font("Consolas", 11.0d));
        gc.setFill(darkTheme_ ? Color.web("#e2e8f0") : Color.web("#0f172a"));
        gc.fillText(line1, x + 8.0d, y + 18.0d, boxW - 16.0d);
        gc.setFill(darkTheme_ ? Color.web("#94a3b8") : Color.web("#475569"));
        gc.fillText(line2, x + 8.0d, y + 36.0d, boxW - 16.0d);
        gc.setFill(darkTheme_ ? Color.web("#38bdf8") : Color.web("#0369a1"));
        gc.fillText(line3, x + 8.0d, y + 54.0d, boxW - 16.0d);
        if (showLine4) {
            StringBuilder l4 = new StringBuilder();
            if (sw.anyActive()) {
                l4.append("SW: ").append(sw.summary());
            }
            if (laddersOn) {
                if (!l4.isEmpty()) {
                    l4.append("  |  ");
                }
                l4.append("LADDERS");
            }
            if (!pr.isEmpty()) {
                if (!l4.isEmpty()) {
                    l4.append("  ");
                }
                l4.append("[PAUSE: ").append(pr).append(']');
            }
            gc.setFill(darkTheme_ ? Color.web("#fbbf24") : Color.web("#b45309"));
            gc.fillText(l4.toString(), x + 8.0d, y + 70.0d, boxW - 16.0d);
        }
    }

    private void drawWorkpiece(GraphicsContext gc, double w, double h, WorkpieceModel wp,
            Map<Integer, GCodeTemplate.ToolSpec> toolTable) {
        if (wp.mode() == WorkpieceModel.Mode.LATHE_PROFILE) {
            drawLatheWorkpiece(gc, w, h, wp, toolTable);
            return;
        }
        int nx = wp.nx();
        int ny = wp.ny();
        int step = Math.max(1, (int) Math.ceil(Math.max(nx, ny) / 56.0d));
        int gx = (nx + step - 1) / step;
        int gy = (ny + step - 1) / step;

        CoordinateSystemConfig wpCs = engine_.getCoordinateSystem();
        double yaw = Math.toRadians(yawDeg_);
        int ixStart = (Math.sin(yaw) * wpCs.xDirection() >= 0.0d) ? 0 : (gx - 1);
        int ixEnd = (Math.sin(yaw) * wpCs.xDirection() >= 0.0d) ? gx : -1;
        int ixStep = (Math.sin(yaw) * wpCs.xDirection() >= 0.0d) ? 1 : -1;
        int iyStart = (Math.cos(yaw) * wpCs.yDirection() >= 0.0d) ? 0 : (gy - 1);
        int iyEnd = (Math.cos(yaw) * wpCs.yDirection() >= 0.0d) ? gy : -1;
        int iyStep = (Math.cos(yaw) * wpCs.yDirection() >= 0.0d) ? 1 : -1;

        float[] zTop = wp.currentZTop();
        float[] zInit = wp.initialZTop();
        float[] zBot = wp.zBottom();
        boolean[] mask = wp.mask();
        boolean[] rapidHit = wp.rapidHit();
        double minX = wp.minX(), minY = wp.minY(), dx = wp.dx(), dy = wp.dy();

        double[] qx = new double[4];
        double[] qy = new double[4];
        gc.setLineWidth(0.6d);
        gc.setLineDashes((double[]) null);

        for (int iy = iyStart; iy != iyEnd; iy += iyStep) {
            int sy = Math.min(ny - 1, iy * step);
            int syNext = Math.min(ny - 1, sy + step);
            double y0 = minY + sy * dy;
            double y1 = minY + (syNext + 1) * dy;
            for (int ix = ixStart; ix != ixEnd; ix += ixStep) {
                int sx = Math.min(nx - 1, ix * step);
                int sxNext = Math.min(nx - 1, sx + step);
                int cell = sy * nx + sx;
                if (!mask[cell]) {
                    continue;
                }
                double x0 = minX + sx * dx;
                double x1 = minX + (sxNext + 1) * dx;
                double z = zTop[cell];
                double zb = zBot[cell];
                boolean cut = z < zInit[cell] - 0.02f;
                boolean hit = rapidHit[cell];

                // Estimate surface normal from neighbors for subtle 3D shading
                double zL = (sx > 0 && mask[sy * nx + (sx - 1)]) ? zTop[sy * nx + (sx - 1)] : z;
                double zR = (sx + 1 < nx && mask[sy * nx + (sx + 1)]) ? zTop[sy * nx + (sx + 1)] : z;
                double zD = (sy > 0 && mask[(sy - 1) * nx + sx]) ? zTop[(sy - 1) * nx + sx] : z;
                double zU = (sy + 1 < ny && mask[(sy + 1) * nx + sx]) ? zTop[(sy + 1) * nx + sx] : z;
                double nX = (zL - zR) / Math.max(0.1d, 2.0d * dx);
                double nY = (zD - zU) / Math.max(0.1d, 2.0d * dy);
                double nZ = 1.0d;
                double nLen = Math.sqrt(nX * nX + nY * nY + nZ * nZ);
                double light = Math.max(0.35d, Math.min(1.0d,
                        (0.35d * nX + 0.45d * nY + 0.82d * nZ) / nLen));

                int toolNum = wp.lastToolAt(cell);
                Color cutColor = (toolNum > 0)
                        ? resolveToolColor(toolNum, toolTable.get(toolNum))
                        : Color.web("#38bdf8");
                Color base = hit
                        ? Color.web("#ef4444")
                        : (cut ? cutColor : (darkTheme_ ? Color.web("#64748b") : Color.web("#94a3b8")));
                Color shaded = base.deriveColor(0.0d, 1.0d, light, 0.92d);

                // Draw outer wall skirt on boundary cells
                boolean drawFront = (iy == 0) || !mask[Math.max(0, sy - step) * nx + sx];
                boolean drawBack = (iy == gy - 1) || !mask[Math.min(ny - 1, sy + step) * nx + sx];
                boolean drawLeft = (ix == 0) || !mask[sy * nx + Math.max(0, sx - step)];
                boolean drawRight = (ix == gx - 1) || !mask[sy * nx + Math.min(nx - 1, sx + step)];
                Color wallColor = base.deriveColor(0.0d, 1.0d, 0.55d, 0.92d);
                if (drawFront) {
                    fillQuad3D(gc, w, h, x0, y0, zb, x1, y0, zb, x1, y0, z, x0, y0, z, wallColor, qx, qy);
                }
                if (drawBack) {
                    fillQuad3D(gc, w, h, x1, y1, zb, x0, y1, zb, x0, y1, z, x1, y1, z, wallColor, qx, qy);
                }
                if (drawLeft) {
                    fillQuad3D(gc, w, h, x0, y1, zb, x0, y0, zb, x0, y0, z, x0, y1, z, wallColor, qx, qy);
                }
                if (drawRight) {
                    fillQuad3D(gc, w, h, x1, y0, zb, x1, y1, zb, x1, y1, z, x1, y0, z, wallColor, qx, qy);
                }

                fillQuad3D(gc, w, h, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, shaded, qx, qy);
            }
        }
    }

    private void drawLatheWorkpiece(GraphicsContext gc, double w, double h, WorkpieceModel wp,
            Map<Integer, GCodeTemplate.ToolSpec> toolTable) {
        int nz = wp.nz();
        int step = Math.max(1, nz / 60);
        int radSegs = 20;
        float[] curR = wp.currentRadius();
        float[] initR = wp.initialRadius();
        boolean[] rapidHit = wp.rapidHit();
        double minZ = wp.minZ(), dz = wp.dz();
        double[] qx = new double[4];
        double[] qy = new double[4];

        for (int iz = 0; iz < nz; iz += step) {
            int izEnd = Math.min(nz, iz + step);
            double z0 = minZ + iz * dz;
            double z1 = minZ + izEnd * dz;
            double r = Math.max(0.1d, curR[iz]);
            boolean cut = r < initR[iz] - 0.02f;
            int toolNum = wp.lastToolAt(iz);
            Color cutColor = (toolNum > 0)
                    ? resolveToolColor(toolNum, toolTable.get(toolNum))
                    : Color.web("#38bdf8");
            Color base = rapidHit[iz]
                    ? Color.web("#ef4444")
                    : (cut ? cutColor : (darkTheme_ ? Color.web("#64748b") : Color.web("#94a3b8")));
            for (int k = 0; k < radSegs; k++) {
                double a0 = (2.0d * Math.PI * k) / radSegs;
                double a1 = (2.0d * Math.PI * (k + 1)) / radSegs;
                double x0 = r * Math.cos(a0), y0 = r * Math.sin(a0);
                double x1 = r * Math.cos(a1), y1 = r * Math.sin(a1);
                double light = 0.5d + 0.45d * Math.max(0.0d, Math.cos(a0));
                fillQuad3D(gc, w, h, x0, y0, z0, x1, y1, z0, x1, y1, z1, x0, y0, z1,
                        base.deriveColor(0.0d, 1.0d, light, 0.85d), qx, qy);
            }
        }
    }

    private void drawSceneModels(GraphicsContext gc, double w, double h, List<Mesh3D> models) {
        if (models.isEmpty()) {
            return;
        }
        gc.setLineWidth(1.0d);
        gc.setLineDashes((double[]) null);
        for (Mesh3D m : models) {
            Color stroke;
            try {
                stroke = Color.web(m.colorHex());
            } catch (IllegalArgumentException ex) {
                stroke = (m.role() == Mesh3D.Role.FIXTURE) ? Color.web("#f59e0b") : Color.web("#22c55e");
            }
            Color fill = stroke.deriveColor(0.0d, 1.0d, 1.0d,
                    (m.role() == Mesh3D.Role.FIXTURE) ? 0.25d : 0.10d);
            double[] verts = m.vertices();
            int[] idx = m.indices();
            int triStride = Math.max(1, (idx.length / 3) / 1500);
            double[] tx = new double[3];
            double[] ty = new double[3];
            for (int t = 0; t < idx.length; t += 3 * triStride) {
                for (int k = 0; k < 3; k++) {
                    int vi = idx[t + k] * 3;
                    double[] p = project(verts[vi], verts[vi + 1], verts[vi + 2], w, h);
                    tx[k] = p[0];
                    ty[k] = p[1];
                }
                if (m.role() == Mesh3D.Role.FIXTURE) {
                    gc.setFill(fill);
                    gc.fillPolygon(tx, ty, 3);
                }
                gc.setStroke(stroke.deriveColor(0.0d, 1.0d, 1.0d, 0.7d));
                gc.strokePolygon(tx, ty, 3);
            }
        }
    }

    private void drawCutter(GraphicsContext gc, double w, double h, MachineState state) {
        GCodeTemplate.ToolSpec tool = state.toolTable().get(state.activeTool());
        GCodeTemplate.ToolType type = (tool != null) ? tool.type() : GCodeTemplate.ToolType.FLAT;
        double dia = (tool != null && tool.diameter() > 0.0d) ? tool.diameter() : 6.0d;
        double radius = dia * 0.5d;
        double fluteLen = (tool != null && tool.fluteLength() > 0.0d) ? Math.min(40.0d, tool.fluteLength()) : 20.0d;
        double tx = state.wx(), ty = state.wy(), tz = state.wz();
        Color toolCol = resolveToolColor(state.activeTool(), tool);

        double[] tip = project(tx, ty, tz, w, h);
        double[] top = project(tx, ty, tz + fluteLen, w, h);
        double rPx = Math.max(4.0d, Math.min(48.0d, radius * zoom_));

        gc.setLineDashes((double[]) null);
        gc.setLineWidth(1.8d);
        switch (type) {
            case BALL -> {
                double[] ballCenter = project(tx, ty, tz + radius, w, h);
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.35d));
                gc.fillOval(ballCenter[0] - rPx, ballCenter[1] - rPx, rPx * 2.0d, rPx * 2.0d);
                gc.setStroke(toolCol);
                gc.strokeOval(ballCenter[0] - rPx, ballCenter[1] - rPx, rPx * 2.0d, rPx * 2.0d);
                gc.strokeLine(ballCenter[0] - rPx, ballCenter[1], top[0] - rPx, top[1]);
                gc.strokeLine(ballCenter[0] + rPx, ballCenter[1], top[0] + rPx, top[1]);
                gc.strokeLine(top[0] - rPx, top[1], top[0] + rPx, top[1]);
            }
            case DRILL, V_BIT, CHAMFER -> {
                double halfRad = Math.toRadians(Math.max(10.0d, Math.min(170.0d,
                        (tool != null) ? tool.tipAngleDeg() : 90.0d)) * 0.5d);
                double coneH = Math.min(fluteLen, Math.max(2.0d, radius / Math.tan(halfRad)));
                double[] shoulder = project(tx, ty, tz + coneH, w, h);
                double[] px = {tip[0], shoulder[0] - rPx, top[0] - rPx, top[0] + rPx, shoulder[0] + rPx};
                double[] py = {tip[1], shoulder[1], top[1], top[1], shoulder[1]};
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.35d));
                gc.fillPolygon(px, py, 5);
                gc.setStroke(toolCol);
                gc.strokePolygon(px, py, 5);
            }
            case BULLNOSE -> {
                double crPx = Math.min(rPx * 0.7d,
                        (tool != null && tool.cornerRadius() > 0.0d) ? Math.max(2.0d, tool.cornerRadius() * zoom_) : 3.0d);
                double[] shoulder = project(tx, ty, tz + Math.max(1.0d, (tool != null ? tool.cornerRadius() : 1.0d)), w, h);
                double innerR = Math.max(1.0d, rPx - crPx);
                double[] px = {tip[0] - innerR, tip[0] + innerR, shoulder[0] + rPx, top[0] + rPx, top[0] - rPx, shoulder[0] - rPx};
                double[] py = {tip[1], tip[1], shoulder[1], top[1], top[1], shoulder[1]};
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.35d));
                gc.fillPolygon(px, py, 6);
                gc.setStroke(toolCol);
                gc.strokePolygon(px, py, 6);
            }
            case LASER -> {
                gc.setStroke(Color.web("#ef4444", 0.85d));
                gc.setLineWidth(2.0d);
                gc.strokeLine(tip[0], tip[1], top[0], top[1]);
                gc.setFill(Color.web("#ef4444", 0.45d));
                gc.fillOval(tip[0] - 4.0d, tip[1] - 4.0d, 8.0d, 8.0d);
            }
            case NOZZLE -> {
                double bodyR = Math.max(6.0d, rPx * 3.0d);
                double[] shoulder = project(tx, ty, tz + 4.0d, w, h);
                double[] px = {tip[0] - 2.0d, tip[0] + 2.0d, shoulder[0] + bodyR, top[0] + bodyR, top[0] - bodyR, shoulder[0] - bodyR};
                double[] py = {tip[1], tip[1], shoulder[1], top[1], top[1], shoulder[1]};
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.40d));
                gc.fillPolygon(px, py, 6);
                gc.setStroke(toolCol);
                gc.strokePolygon(px, py, 6);
            }
            case TURNING -> {
                double s = Math.max(7.0d, rPx * 1.4d);
                double[] px = {tip[0], tip[0] + s, tip[0] + s * 1.4d, tip[0] + s * 0.4d};
                double[] py = {tip[1], tip[1] - s * 0.5d, tip[1] + s * 0.5d, tip[1] + s};
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.45d));
                gc.fillPolygon(px, py, 4);
                gc.setStroke(toolCol);
                gc.strokePolygon(px, py, 4);
            }
            default -> {
                gc.setFill(toolCol.deriveColor(0.0d, 1.0d, 1.0d, 0.35d));
                gc.fillOval(tip[0] - rPx, tip[1] - rPx * 0.55d, rPx * 2.0d, rPx * 1.1d);
                gc.setStroke(toolCol);
                gc.strokeOval(tip[0] - rPx, tip[1] - rPx * 0.55d, rPx * 2.0d, rPx * 1.1d);
                gc.strokeLine(tip[0] - rPx, tip[1], top[0] - rPx, top[1]);
                gc.strokeLine(tip[0] + rPx, tip[1], top[0] + rPx, top[1]);
                gc.strokeLine(top[0] - rPx, top[1], top[0] + rPx, top[1]);
            }
        }
        gc.setFill(toolCol);
        gc.fillOval(tip[0] - 3.0d, tip[1] - 3.0d, 6.0d, 6.0d);
    }

    private Color resolveToolColor(int toolNum, GCodeTemplate.ToolSpec spec) {
        if (spec != null && !spec.color().isEmpty()) {
            try {
                return Color.web(spec.color());
            } catch (IllegalArgumentException ignored) {
                // fall through to palette
            }
        }
        int idx = Math.floorMod(toolNum, TOOL_PALETTE.length);
        return TOOL_PALETTE[idx];
    }

    private static String toHexColor(Color c) {
        int r = (int) Math.round(Math.max(0.0d, Math.min(1.0d, c.getRed())) * 255.0d);
        int g = (int) Math.round(Math.max(0.0d, Math.min(1.0d, c.getGreen())) * 255.0d);
        int b = (int) Math.round(Math.max(0.0d, Math.min(1.0d, c.getBlue())) * 255.0d);
        return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b);
    }

    private void populateToolForm(int number, GCodeTemplate.ToolSpec spec) {
        if (spec == null) {
            return;
        }
        toolNumField_.setText(String.valueOf(number));
        toolTypeCombo_.setValue(spec.type());
        toolDescField_.setText(spec.description());
        toolDiaField_.setText(String.format(Locale.ROOT, "%.3f", spec.diameter()));
        toolLenOffField_.setText(String.format(Locale.ROOT, "%.3f", spec.lengthOffset()));
        toolFluteLenField_.setText(String.format(Locale.ROOT, "%.3f", spec.fluteLength()));
        toolTipAngleField_.setText(String.format(Locale.ROOT, "%.1f", spec.tipAngleDeg()));
        toolCornerRField_.setText(String.format(Locale.ROOT, "%.3f", spec.cornerRadius()));
        toolFlutesField_.setText(String.valueOf(spec.flutes()));
        toolShankField_.setText(String.format(Locale.ROOT, "%.3f", spec.shankDiameter()));
        toolOverallField_.setText(String.format(Locale.ROOT, "%.3f", spec.overallLength()));
        toolColorPicker_.setValue(resolveToolColor(number, spec));
    }

    private void onAddToolPreset() {
        Locale loc = PluginI18n.resolveLocale(host_);
        ToolPresets.ToolPreset preset = toolPresetCombo_.getValue();
        if (preset == null) {
            return;
        }
        Map<Integer, GCodeTemplate.ToolSpec> existing = engine_.getToolTableSnapshot();
        int nextNum = 1;
        while (existing.containsKey(nextNum)) {
            nextNum++;
        }
        engine_.applyToolPreset(nextNum, preset.id());
        populateToolForm(nextNum, preset.spec());
        toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.presetAdded", nextNum, preset.id()));
        lastSyncedTools_ = List.of();
        refresh();
    }

    private void onSaveToolForm() {
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            int num = Integer.parseInt(toolNumField_.getText().trim());
            GCodeTemplate.ToolType type = toolTypeCombo_.getValue();
            String desc = toolDescField_.getText().trim();
            double dia = Double.parseDouble(toolDiaField_.getText().trim());
            double lenOff = Double.parseDouble(toolLenOffField_.getText().trim());
            double fluteLen = Double.parseDouble(toolFluteLenField_.getText().trim());
            double tipAngle = Double.parseDouble(toolTipAngleField_.getText().trim());
            double cornerR = Double.parseDouble(toolCornerRField_.getText().trim());
            int flutes = Integer.parseInt(toolFlutesField_.getText().trim());
            double shank = Double.parseDouble(toolShankField_.getText().trim());
            double overall = Double.parseDouble(toolOverallField_.getText().trim());
            String color = toHexColor(toolColorPicker_.getValue());
            GCodeTemplate.ToolSpec spec = new GCodeTemplate.ToolSpec(
                    lenOff, dia, desc, type, tipAngle, fluteLen, cornerR, flutes, shank, overall, color);
            if (!engine_.setTool(num, spec)) {
                toolStatusLabel_.setText(I18N.get(loc, "gcode.error.tool.invalid", num));
                return;
            }
            toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.saved", num));
            lastSyncedTools_ = List.of();
            refresh();
        } catch (IllegalArgumentException ex) {
            toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.invalidInput", ex.getMessage()));
        }
    }

    private void onRemoveSelectedTool() {
        Locale loc = PluginI18n.resolveLocale(host_);
        ToolEntry sel = toolListView_.getSelectionModel().getSelectedItem();
        if (sel == null) {
            return;
        }
        if (engine_.removeTool(sel.number())) {
            toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.removed", sel.number()));
            lastSyncedTools_ = List.of();
            refresh();
        }
    }

    private void onActivateSelectedTool() {
        Locale loc = PluginI18n.resolveLocale(host_);
        ToolEntry sel = toolListView_.getSelectionModel().getSelectedItem();
        if (sel == null) {
            return;
        }
        if (engine_.setActiveTool(sel.number())) {
            toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.activated", sel.number()));
            lastSyncedTools_ = List.of();
            refresh();
        }
    }

    private void onLoadToolTableJson() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(loc, "gcode.viewer.tools.loadJson"));
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(
                        "Tool Table / Fanuc Offset (*.json, *.txt, *.ofs, *.nc)",
                        "*.json", "*.txt", "*.ofs", "*.nc"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        if (host_ != null && host_.webPath() != null && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        File file = chooser.showOpenDialog(stage_);
        if (file == null) {
            return;
        }
        try {
            String content = FanucParameters.readTextFileWithFallback(file.toPath());
            String trimmed = content.trim();
            if (!trimmed.isEmpty() && (trimmed.charAt(0) == '\uFEFF')) {
                trimmed = trimmed.substring(1).trim();
            }
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                int count = engine_.importToolTableJson(trimmed, true);
                toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.loaded", count));
            } else {
                int count = engine_.importToolOffsetsText(trimmed, false);
                toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.loadedOffsets", count));
            }
            lastSyncedTools_ = List.of();
            refresh();
        } catch (IOException | IllegalArgumentException ex) {
            toolStatusLabel_.setText(I18N.get(loc, "gcode.error.tool.tableInvalid", ex.getMessage()));
        }
    }

    private void onSaveToolTableJson() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(loc, "gcode.viewer.tools.saveJson"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON (*.json)", "*.json"));
        chooser.setInitialFileName("tools.json");
        if (host_ != null && host_.webPath() != null && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        File file = chooser.showSaveDialog(stage_);
        if (file == null) {
            return;
        }
        try {
            Files.writeString(file.toPath(), engine_.exportToolTableJson(), StandardCharsets.UTF_8);
            toolStatusLabel_.setText(I18N.get(loc, "gcode.viewer.tools.status.savedFile", file.getName()));
        } catch (IOException ex) {
            toolStatusLabel_.setText(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void fillQuad3D(GraphicsContext gc, double w, double h,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            double x2, double y2, double z2,
            double x3, double y3, double z3,
            Color fill, double[] qx, double[] qy) {
        double[] p0 = project(x0, y0, z0, w, h);
        double[] p1 = project(x1, y1, z1, w, h);
        double[] p2 = project(x2, y2, z2, w, h);
        double[] p3 = project(x3, y3, z3, w, h);
        qx[0] = p0[0]; qy[0] = p0[1];
        qx[1] = p1[0]; qy[1] = p1[1];
        qx[2] = p2[0]; qy[2] = p2[1];
        qx[3] = p3[0]; qy[3] = p3[1];
        gc.setFill(fill);
        gc.fillPolygon(qx, qy, 4);
    }

    private void drawGrid(GraphicsContext gc, double w, double h, Color color) {
        CoordinateSystemConfig cs = engine_.getCoordinateSystem();
        double ox = cs.originX();
        double oy = cs.originY();
        double oz = cs.originZ();
        gc.setStroke(color);
        gc.setLineWidth(1.0d);
        gc.setLineDashes((double[]) null);
        int halfCount = 10;
        double step = 25.0d;
        for (int i = -halfCount; i <= halfCount; i++) {
            double c = i * step;
            if (renderViewMode_ == ViewMode.XZ) {
                double[] a = project(ox + c, oy, oz - halfCount * step, w, h);
                double[] b = project(ox + c, oy, oz + halfCount * step, w, h);
                gc.strokeLine(a[0], a[1], b[0], b[1]);
                double[] c1 = project(ox - halfCount * step, oy, oz + c, w, h);
                double[] c2 = project(ox + halfCount * step, oy, oz + c, w, h);
                gc.strokeLine(c1[0], c1[1], c2[0], c2[1]);
            } else if (renderViewMode_ == ViewMode.YZ) {
                double[] a = project(ox, oy + c, oz - halfCount * step, w, h);
                double[] b = project(ox, oy + c, oz + halfCount * step, w, h);
                gc.strokeLine(a[0], a[1], b[0], b[1]);
                double[] c1 = project(ox, oy - halfCount * step, oz + c, w, h);
                double[] c2 = project(ox, oy + halfCount * step, oz + c, w, h);
                gc.strokeLine(c1[0], c1[1], c2[0], c2[1]);
            } else {
                double[] a = project(ox + c, oy - halfCount * step, oz, w, h);
                double[] b = project(ox + c, oy + halfCount * step, oz, w, h);
                gc.strokeLine(a[0], a[1], b[0], b[1]);
                double[] c1 = project(ox - halfCount * step, oy + c, oz, w, h);
                double[] c2 = project(ox + halfCount * step, oy + c, oz, w, h);
                gc.strokeLine(c1[0], c1[1], c2[0], c2[1]);
            }
        }
    }

    private void drawSoftLimitBox(GraphicsContext gc, double w, double h, Color color) {
        Map<String, GCodeTemplate.AxisLimit> limits = engine_.currentTemplate().limits();
        GCodeTemplate.AxisLimit lx = limits.get("X");
        GCodeTemplate.AxisLimit ly = limits.get("Y");
        GCodeTemplate.AxisLimit lz = limits.get("Z");
        if ((lx == null) || (lz == null)) {
            return;
        }
        double x0 = lx.min(), x1 = lx.max();
        double y0 = (ly != null) ? ly.min() : -10.0d;
        double y1 = (ly != null) ? ly.max() : 10.0d;
        double z0 = lz.min(), z1 = lz.max();

        gc.setStroke(color);
        gc.setLineWidth(1.0d);
        gc.setLineDashes(4.0d, 4.0d);
        drawSeg3D(gc, w, h, x0, y0, z0, x1, y0, z0);
        drawSeg3D(gc, w, h, x1, y0, z0, x1, y1, z0);
        drawSeg3D(gc, w, h, x1, y1, z0, x0, y1, z0);
        drawSeg3D(gc, w, h, x0, y1, z0, x0, y0, z0);
        drawSeg3D(gc, w, h, x0, y0, z1, x1, y0, z1);
        drawSeg3D(gc, w, h, x1, y0, z1, x1, y1, z1);
        drawSeg3D(gc, w, h, x1, y1, z1, x0, y1, z1);
        drawSeg3D(gc, w, h, x0, y1, z1, x0, y0, z1);
        drawSeg3D(gc, w, h, x0, y0, z0, x0, y0, z1);
        drawSeg3D(gc, w, h, x1, y0, z0, x1, y0, z1);
        drawSeg3D(gc, w, h, x1, y1, z0, x1, y1, z1);
        drawSeg3D(gc, w, h, x0, y1, z0, x0, y1, z1);
        gc.setLineDashes((double[]) null);
    }

    private void drawOriginTriad(GraphicsContext gc, double w, double h) {
        CoordinateSystemConfig cs = engine_.getCoordinateSystem();
        double ox = cs.originX();
        double oy = cs.originY();
        double oz = cs.originZ();
        double axisLen = Math.max(10.0d, 38.0d / Math.max(0.25d, zoom_ * renderZoomScale_));
        double negLen = axisLen * 0.45d;
        gc.setFont(Font.font("Consolas", 11.0d));

        // Negative dashed reference tails (X-, Y-)
        gc.setLineWidth(1.0d);
        gc.setLineDashes(3.0d, 3.0d);
        gc.setStroke(Color.web("#ef4444", 0.45));
        drawSeg3D(gc, w, h, ox, oy, oz, ox - negLen, oy, oz);
        gc.setStroke(Color.web("#22c55e", 0.45));
        drawSeg3D(gc, w, h, ox, oy, oz, ox, oy - negLen, oz);

        // Positive solid axes (X+, Y+, Z+)
        gc.setLineWidth(2.2d);
        gc.setLineDashes((double[]) null);
        gc.setStroke(Color.web("#ef4444"));
        drawSeg3D(gc, w, h, ox, oy, oz, ox + axisLen, oy, oz);
        gc.setStroke(Color.web("#22c55e"));
        drawSeg3D(gc, w, h, ox, oy, oz, ox, oy + axisLen, oz);
        gc.setStroke(Color.web("#3b82f6"));
        drawSeg3D(gc, w, h, ox, oy, oz, ox, oy, oz + axisLen);

        // Axis labels
        double[] pxPos = project(ox + axisLen * 1.12d, oy, oz, w, h);
        double[] pxNeg = project(ox - negLen * 1.18d, oy, oz, w, h);
        double[] pyPos = project(ox, oy + axisLen * 1.12d, oz, w, h);
        double[] pyNeg = project(ox, oy - negLen * 1.18d, oz, w, h);
        double[] pzPos = project(ox, oy, oz + axisLen * 1.12d, w, h);

        gc.setFill(Color.web("#ef4444"));
        gc.fillText(cs.xDirection() > 0 ? "X+" : "X-", pxPos[0] - 6.0d, pxPos[1] + 4.0d);
        gc.setFill(Color.web("#ef4444", 0.65));
        gc.fillText(cs.xDirection() > 0 ? "X-" : "X+", pxNeg[0] - 6.0d, pxNeg[1] + 4.0d);

        gc.setFill(Color.web("#22c55e"));
        gc.fillText(cs.yDirection() > 0 ? "Y+" : "Y-", pyPos[0] - 6.0d, pyPos[1] + 4.0d);
        gc.setFill(Color.web("#22c55e", 0.65));
        gc.fillText(cs.yDirection() > 0 ? "Y-" : "Y+", pyNeg[0] - 6.0d, pyNeg[1] + 4.0d);

        gc.setFill(Color.web("#3b82f6"));
        gc.fillText(cs.zDirection() > 0 ? "Z+" : "Z-", pzPos[0] - 6.0d, pzPos[1] + 4.0d);

        // Origin marker dot
        double[] p0 = project(ox, oy, oz, w, h);
        gc.setFill(darkTheme_ ? Color.WHITE : Color.web("#0f172a"));
        gc.fillOval(p0[0] - 3.0d, p0[1] - 3.0d, 6.0d, 6.0d);
    }

    private void drawSeg3D(GraphicsContext gc, double w, double h,
            double x0, double y0, double z0, double x1, double y1, double z1) {
        double[] a = project(x0, y0, z0, w, h);
        double[] b = project(x1, y1, z1, w, h);
        gc.strokeLine(a[0], a[1], b[0], b[1]);
    }

    private void strokePolyline(GraphicsContext gc, double w, double h, double[][] pts) {
        if (pts.length < 2) {
            return;
        }
        gc.beginPath();
        double[] p0 = project(pts[0][0], pts[0][1], pts[0][2], w, h);
        gc.moveTo(p0[0], p0[1]);
        for (int i = 1; i < pts.length; i++) {
            double[] pi = project(pts[i][0], pts[i][1], pts[i][2], w, h);
            gc.lineTo(pi[0], pi[1]);
        }
        gc.stroke();
    }

    private double[] project(double x, double y, double z, double w, double h) {
        CoordinateSystemConfig cs = engine_.getCoordinateSystem();
        double vx = (x - cs.originX()) * cs.xDirection();
        double vy = (y - cs.originY()) * cs.yDirection();
        double vz = (z - cs.originZ()) * cs.zDirection();
        double dx = vx - centerX_;
        double dy = vy - centerY_;
        double dz = vz - centerZ_;

        double px;
        double py;
        switch (renderViewMode_) {
            case XY -> {
                px = dx;
                py = -dy;
            }
            case XZ -> {
                if (engine_.currentTemplate().machineType() == GCodeTemplate.MachineType.LATHE) {
                    px = dz;
                    py = -dx;
                } else {
                    px = dx;
                    py = -dz;
                }
            }
            case YZ -> {
                px = dy;
                py = -dz;
            }
            default -> {
                double yaw = Math.toRadians(yawDeg_);
                double pitch = Math.toRadians(pitchDeg_);
                double x1 = dx * Math.cos(yaw) - dy * Math.sin(yaw);
                double y1 = dx * Math.sin(yaw) + dy * Math.cos(yaw);
                double y2 = y1 * Math.cos(pitch) + dz * Math.sin(pitch);
                double z2 = -y1 * Math.sin(pitch) + dz * Math.cos(pitch);
                px = x1;
                py = -z2 - y2 * 0.0d;
            }
        }
        double effZoom = zoom_ * renderZoomScale_;
        double sx = w * 0.5d + panX_ * renderZoomScale_ + px * effZoom;
        double sy = h * 0.5d + panY_ * renderZoomScale_ + py * effZoom;
        return new double[]{sx, sy};
    }

    JsonObject getViewerStateJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("showing", isShowing());
        obj.addProperty("viewMode", viewMode_.name());
        obj.addProperty("showRapids", showRapids_);
        obj.addProperty("showLimits", showLimits_);
        obj.addProperty("showStock", showStock_);
        obj.addProperty("showModels", showModels_);
        obj.addProperty("showToolpath", showToolpath_);
        obj.addProperty("showHud", showHud_);
        obj.addProperty("zoom", zoom_);
        obj.addProperty("yaw", yawDeg_);
        obj.addProperty("pitch", pitchDeg_);
        obj.addProperty("panX", panX_);
        obj.addProperty("panY", panY_);
        obj.add("coordinateSystem", engine_.getCoordinateSystem().toJsonObject());
        return obj;
    }

    private void configureShortcutsAndDragDrop(Scene scene) {
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.ENTER, KeyCombination.SHORTCUT_DOWN),
                this::applyEditorProgram);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN),
                this::openProgramFileDialog);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN),
                this::saveProgramFileDialog);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (scene.getFocusOwner() instanceof TextInputControl) {
                return;
            }
            if (e.getCode() == KeyCode.SPACE) {
                if (engine_.isPlaying()) {
                    engine_.pause();
                } else {
                    engine_.play();
                }
                refresh();
                e.consume();
            } else if (e.getCode() == KeyCode.F10) {
                memoryDiagnosticPreview_ = null;
                if (e.isShiftDown()) {
                    engine_.stepBack();
                } else {
                    engine_.step(1);
                }
                refresh();
                e.consume();
            } else if ((e.getCode() == KeyCode.F) && !e.isControlDown() && !e.isAltDown() && !e.isShiftDown()) {
                fitView();
                e.consume();
            }
        });

        scene.setOnDragOver(e -> {
            Dragboard db = e.getDragboard();
            if (db.hasFiles()) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        scene.setOnDragDropped(e -> {
            Dragboard db = e.getDragboard();
            boolean success = false;
            if (db.hasFiles() && !db.getFiles().isEmpty()) {
                File f = db.getFiles().get(0);
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (name.endsWith(".stl") || name.endsWith(".obj")) {
                    loadMeshFileAsStock(f.toPath());
                } else {
                    loadProgramFromPath(f.toPath());
                }
                success = true;
            }
            e.setDropCompleted(success);
            e.consume();
        });
    }

    private void openProgramFileDialog() {
        FileChooser chooser = createFileChooser(
                I18N.get(PluginI18n.resolveLocale(host_), "gcode.viewer.editor.open"),
                new FileChooser.ExtensionFilter(
                        "All NC Programs (*.nc, *.gcode, *.tap, *.cnc, *.h, *.mpf, *.spf, *.min, *.mpr, *.mprx, *.cix, *.xxl, *.prg, *.txt, *.ply, *.din)",
                        "*.nc", "*.gcode", "*.tap", "*.cnc", "*.h", "*.mpf", "*.spf", "*.min",
                        "*.mpr", "*.mprx", "*.cix", "*.xxl", "*.prg", "*.txt", "*.ply", "*.din"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        File chosen = chooser.showOpenDialog(stage_);
        if (chosen != null) {
            loadProgramFromPath(chosen.toPath());
        }
    }

    private void saveProgramFileDialog() {
        Locale loc = PluginI18n.resolveLocale(host_);
        Path target = currentProgramFile_;
        if (target == null) {
            FileChooser chooser = createFileChooser(
                    I18N.get(loc, "gcode.viewer.editor.save"),
                    new FileChooser.ExtensionFilter("G-code (*.gcode, *.nc)", "*.gcode", "*.nc"),
                    new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
            File chosen = chooser.showSaveDialog(stage_);
            if (chosen == null) {
                return;
            }
            target = chosen.toPath();
        }
        try {
            String text = programEditorArea_.getText();
            Files.writeString(target, (text != null) ? text : "", StandardCharsets.UTF_8);
            currentProgramFile_ = target;
            programDirty_ = false;
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.saved", target.getFileName().toString());
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void loadProgramFromPath(Path path) {
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            long size = Files.size(path);
            if (size > GCodeEngine.MAX_PROGRAM_BYTES) {
                reportViewerError(I18N.get(loc, "gcode.error.program.tooLarge", GCodeEngine.MAX_PROGRAM_BYTES));
                return;
            }
            String content = FanucParameters.readTextFileWithFallback(path);
            currentProgramFile_ = path;
            programDirty_ = false;
            memoryDiagnosticPreview_ = null;
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.loaded", path.getFileName().toString());
            engine_.load(content);
            fitView();
            refresh();
        } catch (IOException | IllegalArgumentException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void applyEditorProgram() {
        try {
            String text = programEditorArea_.getText();
            editorNotice_ = null;
            memoryDiagnosticPreview_ = null;
            engine_.load((text != null) ? text : "");
            programDirty_ = false;
            lastSyncedProgramRevision_ = engine_.programRevision();
            fitView();
            refresh();
        } catch (IllegalArgumentException ex) {
            reportViewerError(ex.getMessage());
        }
    }

    private void clearEditorProgram() {
        currentProgramFile_ = null;
        programDirty_ = false;
        editorNotice_ = null;
        memoryDiagnosticPreview_ = null;
        engine_.clearProgram();
        fitView();
        refresh();
    }

    private void loadSampleProgram() {
        currentProgramFile_ = null;
        programDirty_ = false;
        editorNotice_ = null;
        memoryDiagnosticPreview_ = null;
        String sample = GCodeEngine.sampleProgramFor(engine_.currentTemplate());
        engine_.load(sample);
        fitView();
        refresh();
    }

    private void sendMdiCommand() {
        String cmd = mdiInput_.getText();
        if ((cmd == null) || cmd.isBlank()) {
            return;
        }
        String resp = engine_.sendCommand(cmd);
        mdiResponseLabel_.setText(cmd.trim() + " -> " + ((resp != null && !resp.isBlank()) ? resp : "(ok)"));
        mdiInput_.clear();
        refresh();
    }

    private void open3dModelDialog() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.stock.load3d"),
                new FileChooser.ExtensionFilter("3D Mesh (*.stl, *.obj)", "*.stl", "*.obj"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        File chosen = chooser.showOpenDialog(stage_);
        if (chosen != null) {
            loadMeshFileAsStock(chosen.toPath());
        }
    }

    private void loadMeshFileAsStock(Path path) {
        Locale loc = PluginI18n.resolveLocale(host_);
        try {
            String name = path.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            Mesh3D raw;
            if (lower.endsWith(".stl")) {
                raw = Mesh3D.parseStl(name, Mesh3D.Role.STOCK, Files.readAllBytes(path), null);
            } else if (lower.endsWith(".obj")) {
                raw = Mesh3D.parseObj(name, Mesh3D.Role.STOCK, Files.readString(path, StandardCharsets.UTF_8), null);
            } else {
                reportViewerError(I18N.get(loc, "gcode.error.model.unsupported", name));
                return;
            }
            Mesh3D aligned = raw.transformed(0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 1.0d, 1.0d, 1.0d, "TOP_AT_Z0");
            engine_.setStockFromMesh(aligned, WorkpieceModel.DEFAULT_MILL_RES);
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.loaded", name);
            fitView();
            refresh();
        } catch (IOException | IllegalArgumentException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.model.invalid", ex.getMessage()));
        }
    }

    private void exportCutStlDialog() {
        Locale loc = PluginI18n.resolveLocale(host_);
        WorkpieceModel wp = engine_.getWorkpieceModel();
        if (wp == null) {
            reportViewerError(I18N.get(loc, "gcode.error.stock.notConfigured"));
            return;
        }
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.stock.exportStl"),
                new FileChooser.ExtensionFilter("STL (*.stl)", "*.stl"));
        chooser.setInitialFileName("cut_result.stl");
        File chosen = chooser.showSaveDialog(stage_);
        if (chosen == null) {
            return;
        }
        try {
            Mesh3D cutMesh = wp.toCutMesh3D();
            Files.writeString(chosen.toPath(), cutMesh.toAsciiStl(wp.shapeName()), StandardCharsets.UTF_8);
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.saved", chosen.getName());
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private FileChooser createFileChooser(String title, FileChooser.ExtensionFilter... filters) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        if (filters != null) {
            chooser.getExtensionFilters().addAll(filters);
        }
        if ((currentProgramFile_ != null) && (currentProgramFile_.getParent() != null)
                && Files.isDirectory(currentProgramFile_.getParent())) {
            chooser.setInitialDirectory(currentProgramFile_.getParent().toFile());
        } else if ((host_ != null) && (host_.webPath() != null) && Files.isDirectory(host_.webPath())) {
            chooser.setInitialDirectory(host_.webPath().toFile());
        }
        return chooser;
    }

    private void updateEditorStatusLabel(Locale loc) {
        if (editorStatusLabel_ == null) {
            return;
        }
        String fileName = (currentProgramFile_ != null)
                ? currentProgramFile_.getFileName().toString()
                : I18N.get(loc, "gcode.viewer.editor.untitled");
        String dirtyMark = programDirty_ ? (" [" + I18N.get(loc, "gcode.viewer.editor.modified") + "]") : "";
        String notice = (editorNotice_ != null) ? ("  -  " + editorNotice_) : "";
        editorStatusLabel_.setText(fileName + dirtyMark + notice);
    }

    static int[] lineCharRange(String text, int lineNumber) {
        if ((text == null) || text.isEmpty()) {
            return new int[]{0, 0};
        }
        int target = Math.max(1, lineNumber);
        int len = text.length();
        int curLine = 1;
        int lineStart = 0;
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if ((ch == '\n') || (ch == '\r')) {
                if (curLine == target) {
                    return new int[]{lineStart, i};
                }
                if ((ch == '\r') && (i + 1 < len) && (text.charAt(i + 1) == '\n')) {
                    i++;
                }
                curLine++;
                lineStart = i + 1;
            }
        }
        return new int[]{lineStart, len};
    }

    private void jumpToDiagnostic(DiagnosticItem item) {
        if (item == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        boolean isMemory = "MEMORY".equalsIgnoreCase(item.source());
        String selectedProg = engine_.getSelectedProgram();
        boolean loadedInEditor = !isMemory
                || (!item.programId().isEmpty() && item.programId().equalsIgnoreCase(selectedProg));
        if (loadedInEditor) {
            memoryDiagnosticPreview_ = null;
            int[] range = lineCharRange(programEditorArea_.getText(), item.lineNumber());
            if ((inspectorTabs_ != null) && (programTab_ != null)) {
                inspectorTabs_.getSelectionModel().select(programTab_);
            }
            programEditorArea_.requestFocus();
            programEditorArea_.positionCaret(range[0]);
            programEditorArea_.selectRange(range[0], range[1]);
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.jumped", item.lineNumber());
            updateEditorStatusLabel(loc);
        } else {
            memoryDiagnosticPreview_ = item;
            String progLabel = !item.programId().isEmpty()
                    ? item.programId()
                    : ((item.programNumber() >= 0) ? ("O" + item.programNumber()) : "MEMORY");
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.jumpedMemory", progLabel, item.lineNumber());
            if ((inspectorTabs_ != null) && (statusTab_ != null)) {
                inspectorTabs_.getSelectionModel().select(statusTab_);
            }
            refresh();
        }
    }

    private void refreshDiagnosticsArea(Locale loc) {
        if (diagnosticsListView_ == null) {
            return;
        }
        JsonArray diags = engine_.getDiagnosticsJson(0, 200);
        String filter = (diagFilterCombo_ != null && diagFilterCombo_.getValue() != null)
                ? diagFilterCombo_.getValue() : "ALL";
        List<DiagnosticItem> items = new ArrayList<>(diags.size());
        for (int i = 0; i < diags.size(); i++) {
            JsonObject d = diags.get(i).getAsJsonObject();
            int line = d.has("line") ? d.get("line").getAsInt() : 0;
            String sev = d.has("severity") ? d.get("severity").getAsString() : "INFO";
            if (!"ALL".equals(filter) && !filter.equalsIgnoreCase(sev)) {
                continue;
            }
            String code = d.has("code") ? d.get("code").getAsString() : "";
            String msg = d.has("message") ? d.get("message").getAsString() : "";
            String raw = d.has("raw") ? d.get("raw").getAsString() : "";
            String pid = d.has("programId") ? d.get("programId").getAsString() : "";
            int pnum = d.has("programNumber") ? d.get("programNumber").getAsInt() : -1;
            String src = d.has("source") ? d.get("source").getAsString() : "BUFFER";
            items.add(new DiagnosticItem(line, sev, code, msg, raw, pid, pnum, src));
        }
        if (diagnosticsEmptyLabel_ != null) {
            diagnosticsEmptyLabel_.setText(I18N.get(loc, "gcode.viewer.editor.noDiagnostics"));
        }
        if (diagnosticsHeaderLabel_ != null) {
            diagnosticsHeaderLabel_.setText(items.isEmpty()
                    ? I18N.get(loc, "gcode.viewer.editor.diagnostics")
                    : I18N.get(loc, "gcode.viewer.editor.diagnosticsCount", items.size()));
        }
        if (!items.equals(lastDiagnostics_)) {
            diagnosticsListView_.getItems().setAll(items);
            lastDiagnostics_ = List.copyOf(items);
        }
        boolean empty = items.isEmpty();
        if (diagCopyBtn_ != null) {
            diagCopyBtn_.setDisable(empty);
        }
        if (diagExportBtn_ != null) {
            diagExportBtn_.setDisable(empty);
        }
    }

    static String buildLineNumbers(String text) {
        int lines = 1;
        if ((text != null) && !text.isEmpty()) {
            int len = text.length();
            for (int i = 0; i < len; i++) {
                char ch = text.charAt(i);
                if (ch == '\n') {
                    lines++;
                } else if (ch == '\r') {
                    lines++;
                    if ((i + 1 < len) && (text.charAt(i + 1) == '\n')) {
                        i++;
                    }
                }
            }
        }
        int width = Math.max(4, Integer.toString(lines).length());
        String fmt = "%" + width + "d";
        StringBuilder sb = new StringBuilder(lines * (width + 1));
        for (int i = 1; i <= lines; i++) {
            if (i > 1) {
                sb.append('\n');
            }
            sb.append(String.format(Locale.ROOT, fmt, i));
        }
        return sb.toString();
    }

    private void syncProgramLineNumbers(String text) {
        if (programLineNumbersArea_ == null) {
            return;
        }
        int count = 1;
        if ((text != null) && !text.isEmpty()) {
            int len = text.length();
            for (int i = 0; i < len; i++) {
                char ch = text.charAt(i);
                if (ch == '\n') {
                    count++;
                } else if (ch == '\r') {
                    count++;
                    if ((i + 1 < len) && (text.charAt(i + 1) == '\n')) {
                        i++;
                    }
                }
            }
        }
        if (count != lastEditorLineCount_) {
            lastEditorLineCount_ = count;
            int width = Math.max(4, Integer.toString(count).length());
            programLineNumbersArea_.setPrefWidth(Math.max(46.0d, width * 8.5d + 16.0d));
            programLineNumbersArea_.setText(buildLineNumbers(text));
            programLineNumbersArea_.setScrollTop(programEditorArea_.getScrollTop());
        }
    }

    private void bindLineNumberScroll() {
        if ((programEditorArea_ == null) || (programLineNumbersArea_ == null)) {
            return;
        }
        Node editorSpNode = programEditorArea_.lookup(".scroll-pane");
        Node gutterSpNode = programLineNumbersArea_.lookup(".scroll-pane");
        if ((editorSpNode instanceof ScrollPane esp) && (gutterSpNode instanceof ScrollPane gsp)) {
            gsp.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            gsp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            gsp.vvalueProperty().bind(esp.vvalueProperty());
        }
    }

    private void onCopyDiagnostics() {
        Locale loc = PluginI18n.resolveLocale(host_);
        String text = engine_.exportDiagnosticsText();
        if (text.isEmpty()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        editorNotice_ = I18N.get(loc, "gcode.viewer.editor.diagCopied", lastDiagnostics_.size());
        updateEditorStatusLabel(loc);
    }

    private void onExportDiagnostics() {
        Locale loc = PluginI18n.resolveLocale(host_);
        if (lastDiagnostics_.isEmpty()) {
            return;
        }
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.editor.diagExport"),
                new FileChooser.ExtensionFilter("Text (*.txt)", "*.txt"),
                new FileChooser.ExtensionFilter("CSV (*.csv)", "*.csv"),
                new FileChooser.ExtensionFilter("JSON (*.json)", "*.json"));
        chooser.setInitialFileName("diagnostics.txt");
        File chosen = chooser.showSaveDialog(stage_);
        if (chosen == null) {
            return;
        }
        String nameLower = chosen.getName().toLowerCase(Locale.ROOT);
        String content;
        if (nameLower.endsWith(".csv")) {
            content = engine_.exportDiagnosticsCsv();
        } else if (nameLower.endsWith(".json")) {
            content = engine_.exportDiagnosticsJson();
        } else {
            content = engine_.exportDiagnosticsText();
        }
        try {
            Files.writeString(chosen.toPath(), content, StandardCharsets.UTF_8);
            editorNotice_ = I18N.get(loc, "gcode.viewer.editor.diagSaved", chosen.getName());
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void onLoadMemoryFiles() {
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.program.loadMemory"),
                new FileChooser.ExtensionFilter(
                        "NC Programs (*.nc, *.txt, *.prg, *.cnc, *.h, *.mpf, *.spf, *.min, *.mpr, *.mprx, *.cix, *.xxl, *.gcode)",
                        "*.nc", "*.txt", "*.prg", "*.cnc", "*.h", "*.mpf", "*.spf", "*.min",
                        "*.mpr", "*.mprx", "*.cix", "*.xxl", "*.gcode"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        List<File> files = chooser.showOpenMultipleDialog(stage_);
        if ((files == null) || files.isEmpty()) {
            return;
        }
        int loaded = 0;
        for (File file : files) {
            try {
                String content = FanucParameters.readTextFileWithFallback(file.toPath());
                String fname = file.getName();
                int dot = fname.lastIndexOf('.');
                String stem = (dot > 0) ? fname.substring(0, dot) : fname;
                String idToUse = null;
                try {
                    engine_.registerProgram(null, content);
                } catch (IllegalArgumentException noOHeader) {
                    idToUse = stem;
                    engine_.registerProgram(idToUse, content);
                }
                loaded++;
            } catch (IOException | IllegalArgumentException ex) {
                reportViewerError(I18N.get(loc, "gcode.error.program.invalid",
                        file.getName() + ": " + ex.getMessage()));
            }
        }
        if (loaded > 0) {
            editorNotice_ = I18N.get(loc, "gcode.viewer.program.status.loadedMem", loaded);
            refresh();
        }
    }

    private void onConvertProgram() {
        Locale loc = PluginI18n.resolveLocale(host_);
        NcProgramConverter.NcFormat target = (convertFormatCombo_ != null)
                ? convertFormatCombo_.getValue() : NcProgramConverter.NcFormat.FANUC;
        if (target == null) {
            return;
        }
        try {
            String src = programEditorArea_.getText();
            NcProgramConverter.ConversionResult res = engine_.convertProgram(src, target.id());
            updatingUi_ = true;
            try {
                programEditorArea_.setText(res.output());
                syncProgramLineNumbers(res.output());
            } finally {
                updatingUi_ = false;
            }
            programDirty_ = true;
            editorNotice_ = I18N.get(loc, "gcode.viewer.convert.status.converted",
                    res.sourceFormat().displayName(), res.targetFormat().displayName());
            updateEditorStatusLabel(loc);
        } catch (IllegalArgumentException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.format.invalid", ex.getMessage()));
        }
    }

    private void onExportConvertedProgram() {
        Locale loc = PluginI18n.resolveLocale(host_);
        NcProgramConverter.NcFormat target = (convertFormatCombo_ != null)
                ? convertFormatCombo_.getValue() : NcProgramConverter.NcFormat.FANUC;
        if (target == null) {
            return;
        }
        String ext = target.extension();
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.convert.save"),
                new FileChooser.ExtensionFilter(target.displayName() + " (*" + ext + ")", "*" + ext),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        chooser.setInitialFileName("converted" + ext);
        File chosen = chooser.showSaveDialog(stage_);
        if (chosen == null) {
            return;
        }
        try {
            String src = programEditorArea_.getText();
            NcProgramConverter.ConversionResult res = engine_.convertProgram(src, target.id());
            Files.writeString(chosen.toPath(), res.output(), StandardCharsets.UTF_8);
            editorNotice_ = I18N.get(loc, "gcode.viewer.convert.status.saved", chosen.getName());
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.format.invalid", ex.getMessage()));
        }
    }

    private FlowPane createCoordSystemBar() {
        coordOriginLabel_ = new Label("Origin:");
        coordPresetCombo_ = new ComboBox<>();
        coordPresetCombo_.getItems().addAll(
                CoordinateSystemConfig.PRESET_FRONT_LEFT,
                CoordinateSystemConfig.PRESET_REAR_LEFT,
                CoordinateSystemConfig.PRESET_FRONT_RIGHT,
                CoordinateSystemConfig.PRESET_REAR_RIGHT,
                CoordinateSystemConfig.PRESET_CENTER,
                CoordinateSystemConfig.PRESET_CUSTOM);
        coordPresetCombo_.setValue(engine_.getCoordinateSystem().preset());
        coordPresetCombo_.setOnAction(e -> {
            if (!updatingUi_ && (coordPresetCombo_.getValue() != null)) {
                onCoordPresetSelected(coordPresetCombo_.getValue());
            }
        });

        originXField_ = new TextField("0");
        originYField_ = new TextField("0");
        originZField_ = new TextField("0");
        originXField_.setPrefWidth(52.0d);
        originYField_.setPrefWidth(52.0d);
        originZField_.setPrefWidth(52.0d);

        coordApplyBtn_ = new Button("Apply");
        coordApplyBtn_.setOnAction(e -> onApplyCoordOrigin());

        xDirBtn_ = new Button("X+");
        yDirBtn_ = new Button("Y+");
        zDirBtn_ = new Button("Z+");
        xDirBtn_.setOnAction(e -> toggleCoordAxisDir("X"));
        yDirBtn_.setOnAction(e -> toggleCoordAxisDir("Y"));
        zDirBtn_.setOnAction(e -> toggleCoordAxisDir("Z"));

        coordResetBtn_ = new Button("Reset");
        coordResetBtn_.setOnAction(e -> {
            engine_.resetCoordinateSystem();
            fitView();
            refresh();
        });

        Label xLbl = new Label("X:");
        Label yLbl = new Label("Y:");
        Label zLbl = new Label("Z:");
        noTruncate(coordOriginLabel_, xLbl, yLbl, zLbl, coordApplyBtn_, xDirBtn_, yDirBtn_, zDirBtn_, coordResetBtn_);

        HBox originPresetGroup = new HBox(4.0d, coordOriginLabel_, coordPresetCombo_);
        originPresetGroup.setAlignment(Pos.CENTER_LEFT);
        HBox originCoordsGroup = new HBox(4.0d, xLbl, originXField_, yLbl, originYField_, zLbl, originZField_, coordApplyBtn_);
        originCoordsGroup.setAlignment(Pos.CENTER_LEFT);
        HBox axisDirGroup = new HBox(4.0d, xDirBtn_, yDirBtn_, zDirBtn_, coordResetBtn_);
        axisDirGroup.setAlignment(Pos.CENTER_LEFT);

        FlowPane bar = new FlowPane(6.0d, 4.0d,
                originPresetGroup,
                originCoordsGroup,
                new Separator(Orientation.VERTICAL),
                axisDirGroup);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(4.0d, 8.0d, 4.0d, 8.0d));
        return bar;
    }

    private void syncCoordSystemControls(CoordinateSystemConfig cs) {
        if (coordPresetCombo_ != null) {
            if (!cs.preset().equals(coordPresetCombo_.getValue())) {
                coordPresetCombo_.setValue(cs.preset());
            }
        }
        if ((originXField_ != null) && !originXField_.isFocused()) {
            originXField_.setText(String.format(Locale.ROOT, "%.1f", cs.originX()));
        }
        if ((originYField_ != null) && !originYField_.isFocused()) {
            originYField_.setText(String.format(Locale.ROOT, "%.1f", cs.originY()));
        }
        if ((originZField_ != null) && !originZField_.isFocused()) {
            originZField_.setText(String.format(Locale.ROOT, "%.1f", cs.originZ()));
        }
        if (xDirBtn_ != null) {
            xDirBtn_.setText(cs.xAxisLabel());
        }
        if (yDirBtn_ != null) {
            yDirBtn_.setText(cs.yAxisLabel());
        }
        if (zDirBtn_ != null) {
            zDirBtn_.setText(cs.zAxisLabel());
        }
    }

    private void onCoordPresetSelected(String preset) {
        CoordinateSystemConfig cur = engine_.getCoordinateSystem();
        CoordinateSystemConfig next = switch (preset) {
            case CoordinateSystemConfig.PRESET_FRONT_LEFT -> cur.withDirections(1, 1, cur.zDirection(), preset);
            case CoordinateSystemConfig.PRESET_REAR_LEFT -> cur.withDirections(1, -1, cur.zDirection(), preset);
            case CoordinateSystemConfig.PRESET_FRONT_RIGHT -> cur.withDirections(-1, 1, cur.zDirection(), preset);
            case CoordinateSystemConfig.PRESET_REAR_RIGHT -> cur.withDirections(-1, -1, cur.zDirection(), preset);
            case CoordinateSystemConfig.PRESET_CENTER -> {
                double[] c = resolveStockCenter();
                yield cur.withOrigin(c[0], c[1], c[2], preset);
            }
            default -> cur;
        };
        engine_.setCoordinateSystem(next);
        fitView();
        refresh();
    }

    private double[] resolveStockCenter() {
        WorkpieceModel wp = engine_.getWorkpieceModel();
        if (wp != null && wp.mode() == WorkpieceModel.Mode.HEIGHTFIELD) {
            return new double[]{(wp.minX() + wp.maxX()) * 0.5d, (wp.minY() + wp.maxY()) * 0.5d, wp.maxZ()};
        }
        JsonObject auto = engine_.buildAutoStockConfig();
        double cx = (auto.has("minX") && auto.has("maxX"))
                ? (auto.get("minX").getAsDouble() + auto.get("maxX").getAsDouble()) * 0.5d : 0.0d;
        double cy = (auto.has("minY") && auto.has("maxY"))
                ? (auto.get("minY").getAsDouble() + auto.get("maxY").getAsDouble()) * 0.5d : 0.0d;
        double cz = auto.has("maxZ") ? auto.get("maxZ").getAsDouble() : 0.0d;
        return new double[]{cx, cy, cz};
    }

    private void onApplyCoordOrigin() {
        try {
            double ox = Double.parseDouble(originXField_.getText().trim());
            double oy = Double.parseDouble(originYField_.getText().trim());
            double oz = Double.parseDouble(originZField_.getText().trim());
            CoordinateSystemConfig next = engine_.getCoordinateSystem()
                    .withOrigin(ox, oy, oz, CoordinateSystemConfig.PRESET_CUSTOM);
            engine_.setCoordinateSystem(next);
            fitView();
            refresh();
        } catch (IllegalArgumentException ex) {
            reportViewerError(I18N.get(PluginI18n.resolveLocale(host_),
                    "gcode.error.coordSystem.invalid", ex.getMessage()));
        }
    }

    private void toggleCoordAxisDir(String axis) {
        CoordinateSystemConfig cur = engine_.getCoordinateSystem();
        int xd = cur.xDirection();
        int yd = cur.yDirection();
        int zd = cur.zDirection();
        switch (axis) {
            case "X" -> xd = -xd;
            case "Y" -> yd = -yd;
            case "Z" -> zd = -zd;
            default -> {
            }
        }
        engine_.setCoordinateSystem(cur.withDirections(xd, yd, zd, CoordinateSystemConfig.PRESET_CUSTOM));
        fitView();
        refresh();
    }

    JsonObject exportViewerSettingsJson() {
        JsonObject o = new JsonObject();
        o.addProperty("viewMode", viewMode_.name());
        o.addProperty("showRapids", showRapids_);
        o.addProperty("showLimits", showLimits_);
        o.addProperty("showStock", showStock_);
        o.addProperty("showModels", showModels_);
        o.addProperty("showToolpath", showToolpath_);
        o.addProperty("showHud", showHud_);
        if ((convertFormatCombo_ != null) && (convertFormatCombo_.getValue() != null)) {
            o.addProperty("convertTarget", convertFormatCombo_.getValue().id());
        }
        if (stage_ != null) {
            o.addProperty("alwaysOnTop", stage_.isAlwaysOnTop());
            o.addProperty("opacity", stage_.getOpacity());
            if (Double.isFinite(stage_.getWidth()) && (stage_.getWidth() >= MIN_WIDTH)) {
                o.addProperty("width", stage_.getWidth());
            }
            if (Double.isFinite(stage_.getHeight()) && (stage_.getHeight() >= MIN_HEIGHT)) {
                o.addProperty("height", stage_.getHeight());
            }
        }
        return o;
    }

    void applyViewerSettingsJson(JsonObject obj) {
        if (obj == null) {
            return;
        }
        Runnable apply = () -> {
            if (obj.has("viewMode") && !obj.get("viewMode").isJsonNull()) {
                ViewMode m = ViewMode.parse(obj.get("viewMode").getAsString());
                if (m != null) {
                    setViewMode(m);
                }
            }
            if (obj.has("showRapids")) {
                setShowRapids(obj.get("showRapids").getAsBoolean());
            }
            if (obj.has("showLimits")) {
                setShowLimits(obj.get("showLimits").getAsBoolean());
            }
            if (obj.has("showStock")) {
                setShowStock(obj.get("showStock").getAsBoolean());
            }
            if (obj.has("showModels")) {
                setShowModels(obj.get("showModels").getAsBoolean());
            }
            if (obj.has("showToolpath")) {
                setShowToolpath(obj.get("showToolpath").getAsBoolean());
            }
            if (obj.has("showHud")) {
                setShowHud(obj.get("showHud").getAsBoolean());
            }
            if (obj.has("convertTarget") && (convertFormatCombo_ != null)) {
                NcProgramConverter.NcFormat fmt = NcProgramConverter.NcFormat.fromId(
                        obj.get("convertTarget").getAsString());
                if (fmt != null) {
                    convertFormatCombo_.setValue(fmt);
                }
            }
            if (stage_ != null) {
                if (obj.has("alwaysOnTop")) {
                    boolean top = obj.get("alwaysOnTop").getAsBoolean();
                    stage_.setAlwaysOnTop(top);
                    if (onTopToggle_ != null) {
                        onTopToggle_.setSelected(top);
                    }
                }
                if (obj.has("opacity")) {
                    double op = obj.get("opacity").getAsDouble();
                    if (Double.isFinite(op) && (op >= 0.2d) && (op <= 1.0d)) {
                        stage_.setOpacity(op);
                    }
                }
                if (obj.has("width") && obj.has("height")) {
                    double w = obj.get("width").getAsDouble();
                    double h = obj.get("height").getAsDouble();
                    if (Double.isFinite(w) && Double.isFinite(h) && (w >= MIN_WIDTH) && (h >= MIN_HEIGHT)) {
                        stage_.setWidth(w);
                        stage_.setHeight(h);
                    }
                }
            }
            fitView();
            refresh();
        };
        if (Platform.isFxApplicationThread()) {
            apply.run();
        } else {
            Platform.runLater(apply);
        }
    }

    private void onSaveSettingsDialog() {
        if (settingsManager_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.settings.save"),
                new FileChooser.ExtensionFilter("NcSim Settings (*.json)", "*.json"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        chooser.setInitialFileName(NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
        File chosen = chooser.showSaveDialog(stage_);
        if (chosen == null) {
            return;
        }
        try {
            JsonObject snap = settingsManager_.exportSettingsJson();
            Files.writeString(chosen.toPath(), settingsManager_.exportSettingsString(), StandardCharsets.UTF_8);
            settingsManager_.markSaved(snap);
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.saved", chosen.getName());
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void onLoadSettingsDialog() {
        if (settingsManager_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        FileChooser chooser = createFileChooser(
                I18N.get(loc, "gcode.viewer.settings.load"),
                new FileChooser.ExtensionFilter("NcSim Settings (*.json)", "*.json"),
                new FileChooser.ExtensionFilter("All Files (*.*)", "*.*"));
        File chosen = chooser.showOpenDialog(stage_);
        if (chosen == null) {
            return;
        }
        try {
            String content = Files.readString(chosen.toPath(), StandardCharsets.UTF_8);
            settingsManager_.importSettingsString(content);
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.loaded", chosen.getName());
            fitView();
            refresh();
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        } catch (RuntimeException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.settings.invalid", ex.getMessage()));
        }
    }

    private void onSaveDefaultSettings() {
        if (settingsManager_ == null) {
            return;
        }
        if ((host_ == null) || (host_.webPath() == null)) {
            onSaveSettingsDialog();
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        Path defPath = SandboxPath.resolve(host_.webPath(), NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
        if (defPath == null) {
            onSaveSettingsDialog();
            return;
        }
        try {
            JsonObject snap = settingsManager_.exportSettingsJson();
            Path parent = defPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(defPath, settingsManager_.exportSettingsString(), StandardCharsets.UTF_8);
            settingsManager_.markSaved(snap);
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.saved",
                    NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
            updateEditorStatusLabel(loc);
        } catch (IOException ex) {
            reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
        }
    }

    private void onRestoreSavedSettings() {
        if (settingsManager_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        if (settingsManager_.restoreLastSaved()) {
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.restoredSaved");
            fitView();
            refresh();
            return;
        }
        if ((host_ != null) && (host_.webPath() != null)) {
            Path defPath = SandboxPath.resolve(host_.webPath(), NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
            if ((defPath != null) && Files.isRegularFile(defPath)) {
                try {
                    String content = Files.readString(defPath, StandardCharsets.UTF_8);
                    settingsManager_.importSettingsString(content);
                    settingsManager_.markSaved(settingsManager_.exportSettingsJson());
                    editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.restoredSaved");
                    fitView();
                    refresh();
                    return;
                } catch (IOException ex) {
                    reportViewerError(I18N.get(loc, "gcode.error.io", ex.getMessage()));
                    return;
                } catch (RuntimeException ex) {
                    reportViewerError(I18N.get(loc, "gcode.error.settings.invalid", ex.getMessage()));
                    return;
                }
            }
        }
        editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.noneToRestore");
        updateEditorStatusLabel(loc);
    }

    private void onRestorePreviousSettings() {
        if (settingsManager_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        if (settingsManager_.restorePrevious()) {
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.restoredPrev");
            fitView();
            refresh();
        } else {
            editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.noneToRestore");
            updateEditorStatusLabel(loc);
        }
    }

    private void onRestoreFactoryDefaults() {
        if (settingsManager_ == null) {
            return;
        }
        Locale loc = PluginI18n.resolveLocale(host_);
        settingsManager_.restoreFactoryDefaults();
        editorNotice_ = I18N.get(loc, "gcode.viewer.settings.status.restoredDefaults");
        fitView();
        refresh();
    }

    private void onGotoEditorLine() {
        if ((gotoLineField_ == null) || (programEditorArea_ == null)) {
            return;
        }
        try {
            int line = Integer.parseInt(gotoLineField_.getText().trim());
            if (line >= 1) {
                highlightEditorLine(line, true);
                editorNotice_ = I18N.get(PluginI18n.resolveLocale(host_), "gcode.viewer.editor.jumped", line);
                updateEditorStatusLabel(PluginI18n.resolveLocale(host_));
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private void highlightEditorLine(int line, boolean requestFocus) {
        if (programEditorArea_ == null) {
            return;
        }
        String text = programEditorArea_.getText();
        int[] range = lineCharRange((text != null) ? text : "", Math.max(1, line));
        programEditorArea_.selectRange(range[0], range[1]);
        if (requestFocus) {
            programEditorArea_.requestFocus();
        }
    }

    private void reportViewerError(String msg) {
        editorNotice_ = msg;
        if (host_ != null) {
            host_.write("ncsim", msg, true);
        }
        updateEditorStatusLabel(PluginI18n.resolveLocale(host_));
    }
}
