package ken.mizoguch.webviewer.ncsim;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.LicenseDialog;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * G-code emulation, path analysis, virtual controller, and 2D/3D viewer plug-in exposed under {@code "ncsim"}.
 *
 * <p>Supports built-in and custom machine/dialect templates, multi-instance management via
 * {@code ncsim.create(id)}, dry-run analysis and timeline seeking, interactive protocol command
 * handling, real-time playback, and a theme/locale-synchronized JavaFX toolpath viewer.
 *
 * @author mizoguch-ken
 */
public class NcSim extends PluginSupport {

    private static final String FUNCTION_NAME = "ncsim";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(NcSim.class);
    private static final long FX_SYNC_TIMEOUT_SECONDS = 5L;
    private static final int MAX_JSON_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_MESH_FILE_BYTES = 32 * 1024 * 1024;

    private final Gson gson_ = new Gson();
    private final String instanceId_;
    private final NcSim root_;
    private final TemplateRegistry templateRegistry_;
    private final InstanceRegistry<NcSim> registry_;

    private final ScriptNotifier notifyState_;
    private final ScriptNotifier notifySegment_;
    private final ScriptNotifier notifyResponse_;
    private final ScriptNotifier notifyComplete_;
    private final ScriptNotifier notifyAlarm_;
    private final ScriptNotifier[] notifiers_;

    private final GCodeEngine engine_;
    private final NcLaddersLink laddersLink_;
    private final NcSettingsManager settingsManager_;
    private final AtomicBoolean viewerRefreshPending_ = new AtomicBoolean(false);
    private volatile GCodeViewerStage viewer_;
    private volatile String lastError_;
    private final JsApi jsApi_;
    private final InstanceJsApi instanceJsApi_;

    /**
     * Creates the root {@link NcSim} plug-in instance.
     */
    public NcSim() {
        this(null, null, new TemplateRegistry());
    }

    @SuppressWarnings("this-escape")
    private NcSim(NcSim root, String instanceId, TemplateRegistry sharedTemplates) {
        root_ = root;
        instanceId_ = instanceId;
        templateRegistry_ = sharedTemplates;
        registry_ = (root == null)
                ? new InstanceRegistry<>(this, "ncsim-",
                        id -> new NcSim(this, id, templateRegistry_), this::logError)
                : null;
        jsApi_ = (root == null) ? new JsApi() : null;
        instanceJsApi_ = (root == null) ? null : new InstanceJsApi();

        notifyState_ = new ScriptNotifier(this,
                () -> I18N.get(this, "gcode.notify.state.dropped"), true);
        notifySegment_ = new ScriptNotifier(this,
                () -> I18N.get(this, "gcode.notify.segment.dropped"), true);
        notifyResponse_ = new ScriptNotifier(this,
                () -> I18N.get(this, "gcode.notify.response.dropped"), true);
        notifyComplete_ = new ScriptNotifier(this,
                () -> I18N.get(this, "gcode.notify.complete.dropped"), true);
        notifyAlarm_ = new ScriptNotifier(this,
                () -> I18N.get(this, "gcode.notify.alarm.dropped"), true);
        notifiers_ = new ScriptNotifier[]{
            notifyState_, notifySegment_, notifyResponse_, notifyComplete_, notifyAlarm_
        };

        engine_ = new GCodeEngine(templateRegistry_, new GCodeEngine.EngineListener() {
            @Override
            public void onStateChanged(MachineState state) {
                if (laddersLink_ != null) {
                    laddersLink_.onNcStateChanged(state);
                }
                scheduleViewerRefresh();
                if (notifyState_.function() != null) {
                    notifyState_.send(ScriptValue.literal(gson_.toJson(state.toJsonObject()), 65536));
                }
            }

            @Override
            public void onSegmentExecuted(ToolpathSegment segment) {
                if (notifySegment_.function() != null) {
                    notifySegment_.send(ScriptValue.literal(
                            gson_.toJson(segment.toJsonObject(false,
                                    engine_.currentTemplate().arcSegmentToleranceMm())), 65536));
                }
            }

            @Override
            public void onResponse(String response) {
                if (notifyResponse_.function() != null) {
                    notifyResponse_.send(ScriptValue.literal(response, 8192));
                }
            }

            @Override
            public void onComplete(JsonObject summary) {
                scheduleViewerRefresh();
                if (notifyComplete_.function() != null) {
                    notifyComplete_.send(ScriptValue.literal(gson_.toJson(summary), 65536));
                }
            }

            @Override
            public void onAlarm(int code, String message) {
                scheduleViewerRefresh();
                if (notifyAlarm_.function() != null) {
                    JsonObject alarm = new JsonObject();
                    alarm.addProperty("code", code);
                    alarm.addProperty("message", (message != null) ? message : "");
                    notifyAlarm_.send(ScriptValue.literal(gson_.toJson(alarm), 8192));
                }
            }
        });
        laddersLink_ = new NcLaddersLink(
                new LaddersBridge(() -> findPlugin("ladders")),
                engine_,
                this::scheduleViewerRefresh);
        settingsManager_ = new NcSettingsManager(templateRegistry_, engine_);
        settingsManager_.bindLaddersLink(
                laddersLink_::toConfigJson,
                laddersLink_::applyConfigJson,
                laddersLink_::reset);
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public Object jsApi() {
        return (jsApi_ != null) ? jsApi_ : instanceJsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.ISOLATED;
    }

    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        WebEngine engine = webEngine();
        for (ScriptNotifier notifier : notifiers_) {
            notifier.setEngine(engine);
        }
        if (registry_ != null) {
            registry_.initialize(webViewer);
        }
        if ((root_ == null) && (webPath() != null)) {
            Path defPath = SandboxPath.resolve(webPath(), NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
            if ((defPath != null) && Files.isRegularFile(defPath)) {
                try {
                    long size = Files.size(defPath);
                    if (size <= MAX_JSON_FILE_BYTES) {
                        String content = Files.readString(defPath, StandardCharsets.UTF_8);
                        settingsManager_.importSettingsString(content);
                        settingsManager_.markSaved(settingsManager_.exportSettingsJson());
                    }
                } catch (IOException | IllegalArgumentException | JsonSyntaxException ex) {
                    logError("Failed to auto-load default settings: " + ex.getMessage());
                }
            }
        }
    }

    @Override
    public void state(Worker.State state) {
        for (ScriptNotifier notifier : notifiers_) {
            notifier.setState(state);
        }
        if (registry_ != null) {
            registry_.state(state);
        }
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        super.onLanguageChanged(locale);
        if (root_ == null) {
            LicenseDialog.refreshOpenDialogsLocale();
        }
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            runFx(() -> viewer.applyLocale(locale));
        }
    }

    @Override
    public void onThemeChanged(String theme) {
        super.onThemeChanged(theme);
        if (root_ == null) {
            LicenseDialog.applyThemeToOpenDialogs(theme);
        }
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            runFx(() -> viewer.applyTheme(theme));
        }
    }

    @Override
    public void close() {
        try {
            laddersLink_.close();
            engine_.close();
            for (ScriptNotifier notifier : notifiers_) {
                notifier.clear();
            }
            GCodeViewerStage viewer = viewer_;
            if (viewer != null) {
                viewer_ = null;
                runFx(viewer::close);
            }
            if (registry_ != null) {
                registry_.closeAll();
            }
            if (root_ == null) {
                LicenseDialog.closeOpenDialogs(this);
            }
        } finally {
            super.close();
        }
    }

    // -------------------------------------------------------------------------
    // Meta & multi-instance API
    // -------------------------------------------------------------------------

    public String id() {
        return instanceId_;
    }

    public void licenses() {
        if (root_ != null) {
            root_.licenses();
            return;
        }
        new Licenses().show(this);
    }

    public String lastError() {
        return lastError_;
    }

    public String status() {
        JsonObject obj = new JsonObject();
        if (instanceId_ != null) {
            obj.addProperty("id", instanceId_);
        }
        obj.addProperty("templateId", engine_.currentTemplate().id());
        obj.addProperty("playing", engine_.isPlaying());
        obj.addProperty("showing", isShowing());
        obj.add("program", engine_.getProgramInfo());
        obj.add("state", engine_.getStateSnapshot().toJsonObject());
        if (registry_ != null) {
            obj.addProperty("instanceCount", registry_.size());
        }
        if (lastError_ != null) {
            obj.addProperty("lastError", lastError_);
        }
        return gson_.toJson(obj);
    }

    public InstanceJsApi create() {
        if (registry_ == null) {
            return null;
        }
        NcSim child = registry_.create();
        return (child != null) ? child.instanceJsApi_ : null;
    }

    public InstanceJsApi create(String id) {
        if (registry_ == null) {
            return null;
        }
        NcSim child = registry_.create(id);
        return (child != null) ? child.instanceJsApi_ : null;
    }

    public InstanceJsApi get(String id) {
        if (registry_ == null) {
            return null;
        }
        NcSim child = registry_.get(id);
        return (child != null) ? child.instanceJsApi_ : null;
    }

    public Boolean has(String id) {
        return (registry_ != null) && registry_.has(id);
    }

    public String list() {
        return gson_.toJson((registry_ != null) ? registry_.listIds() : List.of());
    }

    public Boolean remove(String id) {
        return (registry_ != null) && registry_.remove(id);
    }

    public void closeAll() {
        if (registry_ != null) {
            registry_.closeAll();
        }
    }

    // -------------------------------------------------------------------------
    // Template Management
    // -------------------------------------------------------------------------

    public String listTemplates() {
        JsonArray arr = new JsonArray();
        for (GCodeTemplate tpl : templateRegistry_.listAll()) {
            arr.add(tpl.toSummaryJsonObject());
        }
        return gson_.toJson(arr);
    }

    public String getTemplate(String id) {
        GCodeTemplate tpl = templateRegistry_.get(id);
        if (tpl == null) {
            recordError(I18N.get(this, "gcode.error.template.notFound", id));
            return null;
        }
        return gson_.toJson(tpl.toJsonObject());
    }

    public String getCurrentTemplate() {
        return gson_.toJson(engine_.currentTemplate().toJsonObject());
    }

    public Boolean useTemplate(String id) {
        if (!engine_.useTemplate(id)) {
            recordError(I18N.get(this, "gcode.error.template.notFound", id));
            return false;
        }
        clearError();
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            GCodeTemplate tpl = engine_.currentTemplate();
            runFx(() -> {
                if (tpl.machineType() == GCodeTemplate.MachineType.LATHE) {
                    viewer.setViewMode(GCodeViewerStage.ViewMode.XZ);
                } else {
                    viewer.fitView();
                }
                viewer.refresh();
            });
        }
        return true;
    }

    public Boolean registerTemplate(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            templateRegistry_.registerCustom(obj);
            clearError();
            return true;
        } catch (IllegalArgumentException | IllegalStateException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.template.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean removeTemplate(String id) {
        try {
            boolean removed = templateRegistry_.removeCustom(id);
            if (!removed) {
                recordError(I18N.get(this, "gcode.error.template.notFound", id));
                return false;
            }
            clearError();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.template.builtinProtected", id));
            return false;
        }
    }

    public Boolean loadTemplateFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            return registerTemplate(content);
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean saveTemplateFile(String path, String id) {
        GCodeTemplate tpl = ((id == null) || id.isBlank())
                ? engine_.currentTemplate()
                : templateRegistry_.get(id);
        if (tpl == null) {
            recordError(I18N.get(this, "gcode.error.template.notFound", id));
            return false;
        }
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            atomicWriteString(resolved, gson_.toJson(tpl.toJsonObject()));
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    // -------------------------------------------------------------------------
    // Mode A: Program Loading, Analysis, Seeking & Export
    // -------------------------------------------------------------------------

    public Boolean load(String gcode) {
        try {
            engine_.load(gcode);
            clearError();
            GCodeViewerStage viewer = viewer_;
            if (viewer != null) {
                runFx(() -> {
                    viewer.fitView();
                    viewer.refresh();
                });
            }
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(ex.getMessage());
            return false;
        }
    }

    public Boolean loadProgram(String gcode, String mainProgram) {
        try {
            if (!engine_.loadAndSelect(gcode, mainProgram)) {
                recordError(I18N.get(this, "gcode.error.program.notFound", mainProgram));
                return false;
            }
            clearError();
            GCodeViewerStage viewer = viewer_;
            if (viewer != null) {
                runFx(() -> {
                    viewer.fitView();
                    viewer.refresh();
                });
            }
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(ex.getMessage());
            return false;
        }
    }

    public String registerProgram(String id, String gcode) {
        try {
            String registeredId = engine_.registerProgram(id, gcode);
            clearError();
            refreshViewerIfOpen();
            return registeredId;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.program.invalid", ex.getMessage()));
            return null;
        }
    }

    public String registerProgramFile(String id, String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return null;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return null;
            }
            long size = Files.size(resolved);
            if (size > GCodeEngine.MAX_PROGRAM_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", GCodeEngine.MAX_PROGRAM_BYTES));
                return null;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            return registerProgram(id, content);
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return null;
        }
    }

    public Boolean removeProgram(String id) {
        if (!engine_.removeProgram(id)) {
            recordError(I18N.get(this, "gcode.error.program.notFound", id));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean clearPrograms() {
        engine_.clearPrograms();
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public String listPrograms() {
        return gson_.toJson(engine_.listProgramsJson());
    }

    public Boolean selectProgram(String target) {
        if (!engine_.selectProgram(target)) {
            recordError(I18N.get(this, "gcode.error.program.notFound", target));
            return false;
        }
        clearError();
        refreshViewerAndFit();
        return true;
    }

    public String getSelectedProgram() {
        return engine_.getSelectedProgram();
    }

    public Boolean runProgram(String target) {
        boolean started = engine_.runProgram(target);
        if (!started && (target != null) && !target.isBlank() && engine_.getSelectedProgram().isEmpty()) {
            recordError(I18N.get(this, "gcode.error.program.notFound", target));
            return false;
        }
        clearError();
        refreshViewerAndFit();
        return started;
    }

    public String executeProgram(String target) {
        try {
            JsonObject result = engine_.executeProgram(target);
            clearError();
            refreshViewerAndFit();
            return gson_.toJson(result);
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.program.notFound", target));
            return null;
        }
    }

    public String listSystemVariableProfiles() {
        return gson_.toJson(FanucVariableMap.listProfilesJson());
    }

    public Double getParameter(int number) {
        return engine_.getParameter(number, 0);
    }

    public Double getParameterAxis(int number, int axis) {
        return engine_.getParameter(number, axis);
    }

    public Boolean setParameter(int number, double value) {
        return setParameterAxis(number, 0, value);
    }

    public Boolean setParameterAxis(int number, int axis, double value) {
        if (!engine_.setParameter(number, axis, value)) {
            recordError(I18N.get(this, "gcode.error.param.invalid", number));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean getParameterBit(int number, int bit) {
        return engine_.getParameterBit(number, bit);
    }

    public Boolean setParameterBit(int number, int bit, boolean enabled) {
        if (!engine_.setParameterBit(number, bit, enabled)) {
            recordError(I18N.get(this, "gcode.error.param.invalid", number));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public String listParameters() {
        return gson_.toJson(engine_.listParametersJson());
    }

    public Boolean resetParameters() {
        engine_.resetParameters();
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean loadParameterFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            engine_.importParametersText(content, replace);
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.param.invalid", ex.getMessage()));
            return false;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean saveParameterFile(String path, String format) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            boolean fanucText = (format != null) && (format.equalsIgnoreCase("FANUC")
                    || format.equalsIgnoreCase("TXT") || format.equalsIgnoreCase("PRM"));
            String content = fanucText
                    ? engine_.exportParametersFanucText()
                    : engine_.exportParametersJson();
            Files.writeString(resolved, content, StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    public String listParameterModels() {
        return gson_.toJson(FanucParameters.listModelsJson());
    }

    public String loadBackupFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return "";
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return "";
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return "";
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            GCodeEngine.BackupImportSummary summary = engine_.importFanucBackupText(content, replace);
            clearError();
            refreshViewerIfOpen();
            return gson_.toJson(summary.toJsonObject());
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.param.invalid", ex.getMessage()));
            return "";
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return "";
        }
    }

    public Boolean loadMacroFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            engine_.importMacroVariablesText(content, replace);
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.param.invalid", ex.getMessage()));
            return false;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean loadPitchErrorFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            engine_.importPitchErrorText(content, replace);
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.param.invalid", ex.getMessage()));
            return false;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean loadToolOffsetFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            engine_.importToolOffsetsText(content, replace);
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.param.invalid", ex.getMessage()));
            return false;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public String getPitchErrorTable() {
        return gson_.toJson(engine_.getPitchErrorTableJson());
    }

    public String getToolOffsets() {
        return gson_.toJson(engine_.getToolOffsetsJson());
    }

    public Boolean loadFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > GCodeEngine.MAX_PROGRAM_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", GCodeEngine.MAX_PROGRAM_BYTES));
                return false;
            }
            String content = FanucParameters.readTextFileWithFallback(resolved);
            return load(content);
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public void clear() {
        engine_.clearProgram();
        clearError();
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            runFx(() -> {
                viewer.fitView();
                viewer.refresh();
            });
        }
    }

    public void reset() {
        engine_.reset();
        clearError();
    }

    public void clearPosition() {
        engine_.clearPosition();
        refreshViewerAndFit();
        clearError();
    }

    public void clearVariables() {
        engine_.clearVariables();
        refreshViewerIfOpen();
        clearError();
    }

    public void clearState() {
        engine_.clearState();
        refreshViewerAndFit();
        clearError();
    }

    public String analyze() {
        return gson_.toJson(engine_.analyze());
    }

    public String step() {
        return gson_.toJson(engine_.step().toJsonObject());
    }

    public String step(int count) {
        return gson_.toJson(engine_.step(count).toJsonObject());
    }

    public String stepToLine(int line) {
        return gson_.toJson(engine_.stepToLine(line).toJsonObject());
    }

    public String stepBack() {
        return gson_.toJson(engine_.stepBack().toJsonObject());
    }

    public String seekTime(double seconds) {
        return gson_.toJson(engine_.seekTime(seconds).toJsonObject());
    }

    public String seekProgress(double ratio) {
        return gson_.toJson(engine_.seekProgress(ratio).toJsonObject());
    }

    public String getState() {
        return gson_.toJson(engine_.getStateSnapshot().toJsonObject());
    }

    public String getSummary() {
        return gson_.toJson(engine_.getSummary());
    }

    public String getProgramInfo() {
        return gson_.toJson(engine_.getProgramInfo());
    }

    public String getProgramText() {
        return engine_.getProgramText();
    }

    public String getSourceLines(int startLine, int count) {
        return gson_.toJson(engine_.getSourceLines(startLine, count));
    }

    public String getSegments(int offset, int limit, boolean flattenArcs) {
        return gson_.toJson(engine_.getSegmentsJson(offset, limit, flattenArcs));
    }

    public String getDiagnostics(int offset, int limit) {
        return gson_.toJson(engine_.getDiagnosticsJson(offset, limit));
    }

    public String exportDiagnostics(String format) {
        String fmt = (format != null) ? format.trim().toUpperCase(Locale.ROOT) : "TXT";
        return switch (fmt) {
            case "CSV" -> engine_.exportDiagnosticsCsv();
            case "JSON" -> engine_.exportDiagnosticsJson();
            default -> engine_.exportDiagnosticsText();
        };
    }

    public Boolean saveDiagnosticsFile(String path, String format) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String content = exportDiagnostics(format);
            Files.writeString(resolved, content, StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public String detectFormat(String content) {
        return NcProgramConverter.detectFormat(content).id();
    }

    public String listFormats() {
        return gson_.toJson(NcProgramConverter.NcFormat.listJson());
    }

    public String convertProgram(String source, String targetFormat) {
        NcProgramConverter.NcFormat fmt = NcProgramConverter.NcFormat.fromId(targetFormat);
        if (fmt == null) {
            recordError(I18N.get(this, "gcode.error.format.invalid", targetFormat));
            return null;
        }
        try {
            NcProgramConverter.ConversionResult res = engine_.convertProgram(source, fmt.id());
            clearError();
            return gson_.toJson(res.toJson());
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.format.invalid", ex.getMessage()));
            return null;
        }
    }

    public String convertCurrentProgram(String targetFormat) {
        return convertProgram(engine_.getProgramText(), targetFormat);
    }

    public Boolean exportConvertedFile(String path, String source, String targetFormat) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        NcProgramConverter.NcFormat fmt = NcProgramConverter.NcFormat.fromId(targetFormat);
        if (fmt == null) {
            recordError(I18N.get(this, "gcode.error.format.invalid", targetFormat));
            return false;
        }
        try {
            String text = (source != null) ? source : engine_.getProgramText();
            NcProgramConverter.ConversionResult res = engine_.convertProgram(text, fmt.id());
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, res.output(), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.format.invalid", ex.getMessage()));
            return false;
        }
    }

    public String getProgramFormat() {
        NcProgramConverter.NcFormat fmt = engine_.nativeFormat();
        JsonObject o = new JsonObject();
        o.addProperty("id", fmt.id());
        o.addProperty("name", fmt.displayName());
        o.addProperty("extension", fmt.extension());
        return gson_.toJson(o);
    }

    public String getNativeVariables() {
        return gson_.toJson(engine_.getNativeVariables());
    }

    public String getSampleProgram(String templateId) {
        GCodeTemplate tpl = ((templateId == null) || templateId.isBlank())
                ? engine_.currentTemplate()
                : templateRegistry_.get(templateId.trim());
        if (tpl == null) {
            recordError(I18N.get(this, "gcode.error.template.notFound", templateId));
            return null;
        }
        clearError();
        return GCodeEngine.sampleProgramFor(tpl);
    }

    public Boolean loadSampleProgram() {
        String sample = GCodeEngine.sampleProgramFor(engine_.currentTemplate());
        return load(sample);
    }

    public Boolean exportProgramFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, engine_.getProgramText(), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean exportSvg(String path, String viewMode) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, engine_.exportToolpathSvg(viewMode), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public String getWorkOffsets() {
        return gson_.toJson(engine_.getWorkOffsetsJson());
    }

    public void resetWorkOffsets() {
        engine_.resetWorkOffsets();
        clearError();
    }

    public String getOverrides() {
        return gson_.toJson(engine_.getOverridesJson());
    }

    public void resetOverrides() {
        engine_.resetOverrides();
        clearError();
    }

    public String getViewerState() {
        GCodeViewerStage v = viewer_;
        if (v != null) {
            return callFxSync(() -> gson_.toJson(v.getViewerStateJson()), "{}");
        }
        JsonObject obj = new JsonObject();
        obj.addProperty("showing", false);
        obj.addProperty("viewMode", "ISO_3D");
        obj.addProperty("showHud", true);
        obj.add("coordinateSystem", engine_.getCoordinateSystem().toJsonObject());
        return gson_.toJson(obj);
    }

    public Boolean setCamera(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            return callFxSync(() -> {
                ensureViewer().setCameraJson(obj);
                return true;
            }, false);
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.json.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean resetCamera() {
        return callFxSync(() -> {
            ensureViewer().resetCamera();
            return true;
        }, false);
    }

    public Boolean setViewerTab(String tab) {
        if ((tab == null) || tab.isBlank()) {
            return false;
        }
        return callFxSync(() -> ensureViewer().selectTab(tab), false);
    }

    public Boolean setTheme(String theme) {
        if ((theme == null) || theme.isBlank()) {
            recordError(I18N.get(this, "gcode.error.theme.invalid", String.valueOf(theme)));
            return false;
        }
        String norm = theme.trim().toLowerCase(Locale.ROOT);
        if (!"light".equals(norm) && !"dark".equals(norm)) {
            recordError(I18N.get(this, "gcode.error.theme.invalid", theme));
            return false;
        }
        GCodeViewerStage v = viewer_;
        if (v != null) {
            runFx(() -> v.applyTheme(norm));
        }
        clearError();
        return true;
    }

    public String getVariables() {
        return gson_.toJson(engine_.getVariables());
    }

    public void setVariable(int number, double value) {
        if (Double.isFinite(value)) {
            engine_.setVariable(number, value);
        }
    }

    public String getVariableState() {
        return gson_.toJson(engine_.getVariableStateJson());
    }

    public String getStepTrace(int offset, int limit) {
        return gson_.toJson(engine_.getStepTraceJson(offset, limit));
    }

    public String getStepState(int stepIndex) {
        JsonObject rec = engine_.getStepStateJson(stepIndex);
        return (rec != null) ? gson_.toJson(rec) : null;
    }

    public Boolean setWorkOffset(String cs, String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            Map<String, Double> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                map.put(entry.getKey(), entry.getValue().getAsDouble());
            }
            if (!engine_.setWorkOffset(cs, map)) {
                recordError(I18N.get(this, "gcode.error.workOffset.invalid", cs));
                return false;
            }
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.json.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean setTool(int number, String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            if (!engine_.setTool(number, GCodeTemplate.ToolSpec.fromJson(obj))) {
                recordError(I18N.get(this, "gcode.error.tool.invalid", number));
                return false;
            }
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.tool.invalid", number));
            return false;
        }
    }

    public String getTool(int number) {
        String json = engine_.getToolJson(number);
        if (json == null) {
            return "null";
        }
        return json;
    }

    public String getToolTable() {
        return engine_.getToolTableJson();
    }

    public Boolean removeTool(int number) {
        if (!engine_.removeTool(number)) {
            recordError(I18N.get(this, "gcode.error.tool.invalid", number));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean clearTools() {
        engine_.clearTools();
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean setActiveTool(int number) {
        if (!engine_.setActiveTool(number)) {
            recordError(I18N.get(this, "gcode.error.tool.invalid", number));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public String listToolPresets() {
        return engine_.listToolPresetsJson();
    }

    public Boolean applyToolPreset(int number, String presetId) {
        if (number < 0) {
            recordError(I18N.get(this, "gcode.error.tool.invalid", number));
            return false;
        }
        if (!engine_.applyToolPreset(number, presetId)) {
            recordError(I18N.get(this, "gcode.error.tool.presetNotFound", presetId));
            return false;
        }
        clearError();
        refreshViewerIfOpen();
        return true;
    }

    public Boolean loadToolTableFile(String path, boolean replace) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return false;
            }
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            engine_.importToolTableJson(content, replace);
            clearError();
            refreshViewerIfOpen();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.tool.tableInvalid", ex.getMessage()));
            return false;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    public Boolean saveToolTableFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, engine_.exportToolTableJson(), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    private void refreshViewerIfOpen() {
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            runFx(viewer::refresh);
        }
    }

    // -------------------------------------------------------------------------
    // 3D Stock, Model Placement & Cutting Simulation
    // -------------------------------------------------------------------------

    public Boolean setStock(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            engine_.setStock(obj);
            clearError();
            refreshViewerAndFit();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.stock.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean loadStockFile(String path, String optionsJson) {
        try {
            JsonObject opts = ((optionsJson != null) && !optionsJson.isBlank())
                    ? parseJsonObject(optionsJson) : new JsonObject();
            Mesh3D mesh = loadAndTransformMesh(path, Mesh3D.Role.STOCK, opts);
            if (mesh == null) {
                return false;
            }
            int res = opts.has("resolution") ? opts.get("resolution").getAsInt() : WorkpieceModel.DEFAULT_MILL_RES;
            engine_.setStockFromMesh(mesh, res);
            clearError();
            refreshViewerAndFit();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.stock.invalid", ex.getMessage()));
            return false;
        }
    }

    public void clearStock() {
        engine_.clearStock();
        clearError();
        refreshViewerAndFit();
    }

    public void resetStock() {
        engine_.resetStock();
        clearError();
        scheduleViewerRefresh();
    }

    public Boolean addModel(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            String name = obj.has("name") ? obj.get("name").getAsString() : "model";
            Mesh3D.Role role = obj.has("role")
                    ? Mesh3D.Role.valueOf(obj.get("role").getAsString().trim().toUpperCase(Locale.ROOT))
                    : Mesh3D.Role.FIXTURE;
            String shape = obj.has("shape")
                    ? obj.get("shape").getAsString().trim().toUpperCase(Locale.ROOT) : "BOX";
            String color = obj.has("color") ? obj.get("color").getAsString() : null;

            Mesh3D raw;
            if ("CYLINDER".equals(shape)) {
                double dia = obj.has("diameter") ? obj.get("diameter").getAsDouble() : 20.0d;
                double h = obj.has("height") ? obj.get("height").getAsDouble() : 20.0d;
                String axis = obj.has("axis") ? obj.get("axis").getAsString() : "Z";
                int segs = obj.has("segments") ? obj.get("segments").getAsInt() : 24;
                raw = Mesh3D.createCylinder(name, role, dia, h, segs, axis, color);
            } else {
                double w = obj.has("width") ? obj.get("width").getAsDouble() : 20.0d;
                double d = obj.has("depth") ? obj.get("depth").getAsDouble() : 20.0d;
                double h = obj.has("height") ? obj.get("height").getAsDouble() : 20.0d;
                raw = Mesh3D.createBox(name, role, w, d, h, color);
            }
            Mesh3D placed = applyMeshTransform(raw, obj);
            if (placed.role() == Mesh3D.Role.STOCK) {
                int res = obj.has("resolution") ? obj.get("resolution").getAsInt() : WorkpieceModel.DEFAULT_MILL_RES;
                engine_.setStockFromMesh(placed, res);
            } else {
                engine_.addSceneModel(placed);
            }
            clearError();
            refreshViewerAndFit();
            return true;
        } catch (IllegalArgumentException | IllegalStateException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.model.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean loadModelFile(String path, String optionsJson) {
        try {
            JsonObject opts = ((optionsJson != null) && !optionsJson.isBlank())
                    ? parseJsonObject(optionsJson) : new JsonObject();
            Mesh3D.Role role = opts.has("role")
                    ? Mesh3D.Role.valueOf(opts.get("role").getAsString().trim().toUpperCase(Locale.ROOT))
                    : Mesh3D.Role.TARGET;
            Mesh3D placed = loadAndTransformMesh(path, role, opts);
            if (placed == null) {
                return false;
            }
            if (placed.role() == Mesh3D.Role.STOCK) {
                int res = opts.has("resolution") ? opts.get("resolution").getAsInt() : WorkpieceModel.DEFAULT_MILL_RES;
                engine_.setStockFromMesh(placed, res);
            } else {
                engine_.addSceneModel(placed);
            }
            clearError();
            refreshViewerAndFit();
            return true;
        } catch (IllegalArgumentException | IllegalStateException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.model.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean removeModel(String name) {
        boolean removed = engine_.removeSceneModel(name);
        if (removed) {
            refreshViewerAndFit();
        }
        return removed;
    }

    public void clearModels() {
        engine_.clearSceneModels();
        refreshViewerAndFit();
    }

    public String listModels() {
        return gson_.toJson(engine_.listSceneModelsJson());
    }

    public String simulateCutting() {
        try {
            JsonObject summary = engine_.simulateCuttingJson();
            clearError();
            scheduleViewerRefresh();
            return gson_.toJson(summary);
        } catch (IllegalStateException ex) {
            recordError(I18N.get(this, "gcode.error.stock.notConfigured"));
            return null;
        }
    }

    public String getWorkpieceSummary() {
        return gson_.toJson(engine_.getWorkpieceSummaryJson());
    }

    public String getWorkpieceHeightmap(int maxDim) {
        JsonObject hm = engine_.getWorkpieceHeightmapJson(maxDim);
        return (hm != null) ? gson_.toJson(hm) : null;
    }

    public Boolean exportCutStl(String path) {
        WorkpieceModel wp = engine_.getWorkpieceModel();
        if (wp == null) {
            recordError(I18N.get(this, "gcode.error.stock.notConfigured"));
            return false;
        }
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            Mesh3D cutMesh = wp.toCutMesh3D();
            String stl = cutMesh.toAsciiStl(wp.shapeName());
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, stl, StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    public Boolean setOverrides(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            Double feed = obj.has("feed") ? obj.get("feed").getAsDouble() : null;
            Double rapid = obj.has("rapid") ? obj.get("rapid").getAsDouble() : null;
            Double spindle = obj.has("spindle") ? obj.get("spindle").getAsDouble() : null;
            Double flow = obj.has("flow") ? obj.get("flow").getAsDouble() : null;
            if (!engine_.setOverrides(feed, rapid, spindle, flow)) {
                recordError(I18N.get(this, "gcode.error.override.invalid", json));
                return false;
            }
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.json.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean exportTraceJson(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            JsonObject root = new JsonObject();
            root.add("summary", engine_.getSummary());
            root.add("state", engine_.getStateSnapshot().toJsonObject());
            root.add("segments", engine_.getSegmentsJson(0, -1, true));
            root.add("diagnostics", engine_.getDiagnosticsJson(0, -1));
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, gson_.toJson(root), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    public Boolean exportCsv(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("index,line,type,x0,y0,z0,x1,y1,z1,feed,spindleRpm,laserPower,tool,lengthMm,durationSec,startTimeSec,endTimeSec\n");
            for (ToolpathSegment s : engine_.getActiveSegments()) {
                sb.append(s.index()).append(',')
                        .append(s.lineNumber()).append(',')
                        .append(s.type().name()).append(',')
                        .append(s.x0()).append(',').append(s.y0()).append(',').append(s.z0()).append(',')
                        .append(s.x1()).append(',').append(s.y1()).append(',').append(s.z1()).append(',')
                        .append(s.feedMmPerMin()).append(',')
                        .append(s.spindleRpm()).append(',')
                        .append(s.laserPower()).append(',')
                        .append(s.toolNumber()).append(',')
                        .append(s.lengthMm()).append(',')
                        .append(s.durationSec()).append(',')
                        .append(s.startTimeSec()).append(',')
                        .append(s.endTimeSec()).append('\n');
            }
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(resolved, sb.toString(), StandardCharsets.UTF_8);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }


    // -------------------------------------------------------------------------
    // Mode B: Virtual Controller & Real-Time Playback
    // -------------------------------------------------------------------------

    public String sendCommand(String line) {
        return engine_.sendCommand(line);
    }

    public String send(String text) {
        return gson_.toJson(engine_.sendBatch(text));
    }

    public Integer available() {
        return engine_.availableResponses();
    }

    public String readLine() {
        return engine_.readResponseLine();
    }

    public String readAll() {
        return gson_.toJson(engine_.readAllResponses());
    }

    public void clearBuffer() {
        engine_.clearResponseBuffer();
    }

    public Boolean play() {
        boolean ok = engine_.play();
        if (!ok) {
            recordError(I18N.get(this, "gcode.error.program.empty"));
        } else {
            clearError();
        }
        return ok;
    }

    public void pause() {
        engine_.pause();
    }

    public Boolean resume() {
        return engine_.resume();
    }

    public void stop() {
        engine_.stop();
    }

    public Boolean isPlaying() {
        return engine_.isPlaying();
    }

    public Boolean setSpeedMultiplier(double multiplier) {
        if (!engine_.setSpeedMultiplier(multiplier)) {
            recordError(I18N.get(this, "gcode.error.speed.invalid", multiplier));
            return false;
        }
        clearError();
        return true;
    }

    public Double getSpeedMultiplier() {
        return engine_.speedMultiplier();
    }

    public void feedHold() {
        engine_.feedHold();
    }

    public void cycleStart() {
        engine_.cycleStart();
    }

    public void softReset() {
        engine_.softReset();
    }

    public String home() {
        return engine_.home();
    }

    public String unlock() {
        return engine_.unlock();
    }

    public String queryRealtimeStatus() {
        return engine_.queryRealtimeStatus();
    }

    // -------------------------------------------------------------------------
    // Mode C: JavaFX 2D/3D Viewer Window
    // -------------------------------------------------------------------------

    public Boolean show() {
        return callFxSync(() -> {
            ensureViewer().show();
            return true;
        }, false);
    }

    public Boolean hide() {
        GCodeViewerStage viewer = viewer_;
        if (viewer == null) {
            return true;
        }
        return callFxSync(() -> {
            viewer.hide();
            return true;
        }, false);
    }

    public Boolean isShowing() {
        GCodeViewerStage viewer = viewer_;
        if (viewer == null) {
            return false;
        }
        return callFxSync(viewer::isShowing, false);
    }

    public Boolean setViewMode(String mode) {
        GCodeViewerStage.ViewMode parsed = GCodeViewerStage.ViewMode.parse(mode);
        if (parsed == null) {
            recordError(I18N.get(this, "gcode.error.viewMode.invalid", mode));
            return false;
        }
        clearError();
        return callFxSync(() -> {
            ensureViewer().setViewMode(parsed);
            return true;
        }, false);
    }

    public Boolean fitView() {
        GCodeViewerStage viewer = viewer_;
        if (viewer == null) {
            return false;
        }
        return callFxSync(() -> {
            viewer.fitView();
            return true;
        }, false);
    }

    public String getCoordinateSystem() {
        return gson_.toJson(engine_.getCoordinateSystem().toJsonObject());
    }

    public Boolean setCoordinateSystem(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            CoordinateSystemConfig next = CoordinateSystemConfig.fromJson(obj, engine_.getCoordinateSystem());
            if (CoordinateSystemConfig.PRESET_CENTER.equals(next.preset())
                    && !obj.has("origin") && !obj.has("originX") && !obj.has("originY") && !obj.has("originZ")) {
                double cx = 0.0d, cy = 0.0d, cz = 0.0d;
                WorkpieceModel wp = engine_.getWorkpieceModel();
                if (wp != null && wp.mode() == WorkpieceModel.Mode.HEIGHTFIELD) {
                    cx = (wp.minX() + wp.maxX()) * 0.5d;
                    cy = (wp.minY() + wp.maxY()) * 0.5d;
                    cz = wp.maxZ();
                } else {
                    JsonObject auto = engine_.buildAutoStockConfig();
                    if (auto.has("minX") && auto.has("maxX")) {
                        cx = (auto.get("minX").getAsDouble() + auto.get("maxX").getAsDouble()) * 0.5d;
                    }
                    if (auto.has("minY") && auto.has("maxY")) {
                        cy = (auto.get("minY").getAsDouble() + auto.get("maxY").getAsDouble()) * 0.5d;
                    }
                    if (auto.has("maxZ")) {
                        cz = auto.get("maxZ").getAsDouble();
                    }
                }
                next = next.withOrigin(cx, cy, cz, CoordinateSystemConfig.PRESET_CENTER);
            }
            engine_.setCoordinateSystem(next);
            GCodeViewerStage v = viewer_;
            if ((v != null) && Platform.isFxApplicationThread()) {
                v.fitView();
                v.refresh();
            } else if (v != null) {
                Platform.runLater(() -> {
                    v.fitView();
                    v.refresh();
                });
            }
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.coordSystem.invalid", ex.getMessage()));
            return false;
        }
    }

    public void resetCoordinateSystem() {
        engine_.resetCoordinateSystem();
        GCodeViewerStage v = viewer_;
        if ((v != null) && Platform.isFxApplicationThread()) {
            v.fitView();
            v.refresh();
        } else if (v != null) {
            Platform.runLater(() -> {
                v.fitView();
                v.refresh();
            });
        }
        clearError();
    }

    public String getOptionalSwitches() {
        return gson_.toJson(engine_.getOptionalSwitches().toJsonObject());
    }

    public Boolean setOptionalSwitches(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            OptionalSwitches next = OptionalSwitches.fromJson(obj, engine_.getOptionalSwitches());
            engine_.setOptionalSwitches(next);
            refreshViewerAndFit();
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.switch.invalid", ex.getMessage()));
            return false;
        }
    }

    public void resetOptionalSwitches() {
        engine_.resetOptionalSwitches();
        refreshViewerAndFit();
        clearError();
    }

    public Boolean setOptionalStop(boolean enabled) {
        engine_.setOptionalStop(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setBlockSkip(boolean enabled) {
        engine_.setBlockSkip(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setBlockSkipLevel(int level, boolean enabled) {
        if ((level < 1) || (level > 9)) {
            recordError(I18N.get(this, "gcode.error.switch.invalid",
                    "Block skip level must be between 1 and 9: " + level));
            return false;
        }
        engine_.setBlockSkipLevel(level, enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setSingleBlock(boolean enabled) {
        engine_.setSingleBlock(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setDryRun(boolean enabled) {
        engine_.setDryRun(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setDryRunFeed(double feedMmPerMin) {
        if (!Double.isFinite(feedMmPerMin) || (feedMmPerMin <= 0.0d)
                || (feedMmPerMin > OptionalSwitches.MAX_DRY_RUN_FEED_MM_PER_MIN)) {
            recordError(I18N.get(this, "gcode.error.switch.invalid",
                    "Invalid dryRunFeedMmPerMin: " + feedMmPerMin));
            return false;
        }
        engine_.setDryRunFeed(feedMmPerMin);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setMachineLock(boolean enabled) {
        engine_.setMachineLock(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setMstLock(boolean enabled) {
        engine_.setMstLock(enabled);
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean isLaddersAvailable() {
        return laddersLink_.isAvailable();
    }

    public Boolean isLaddersRunning() {
        return laddersLink_.isLaddersRunning();
    }

    public String getLaddersLinkStatus() {
        return gson_.toJson(laddersLink_.getStatusJson());
    }

    public String getLaddersLinkConfig() {
        return gson_.toJson(laddersLink_.toConfigJson());
    }

    public Boolean setLaddersLinkConfig(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            laddersLink_.applyConfigJson(obj);
            scheduleViewerRefresh();
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean setLaddersLinkEnabled(boolean enabled) {
        laddersLink_.setEnabled(enabled);
        scheduleViewerRefresh();
        clearError();
        return true;
    }

    public Boolean setLaddersPollInterval(int intervalMs) {
        try {
            laddersLink_.setPollIntervalMs(intervalMs);
            scheduleViewerRefresh();
            clearError();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean addLaddersMapping(String direction, String signal, String address) {
        try {
            NcLaddersLink.Direction dir = NcLaddersLink.Direction.parse(direction);
            if (dir == null) {
                throw new IllegalArgumentException("Invalid direction: " + direction);
            }
            laddersLink_.addMapping(dir, signal, address);
            scheduleViewerRefresh();
            clearError();
            return true;
        } catch (IllegalArgumentException ex) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean removeLaddersMapping(String direction, String signal, String address) {
        NcLaddersLink.Direction dir = NcLaddersLink.Direction.parse(direction);
        if (dir == null) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", "Invalid direction: " + direction));
            return false;
        }
        boolean removed = laddersLink_.removeMapping(dir, signal, address);
        if (removed) {
            scheduleViewerRefresh();
        }
        clearError();
        return removed;
    }

    public void clearLaddersMappings() {
        laddersLink_.clearMappings();
        scheduleViewerRefresh();
        clearError();
    }

    public Boolean applyDefaultLaddersMappings() {
        laddersLink_.applyDefaultMappings();
        scheduleViewerRefresh();
        clearError();
        return true;
    }

    public Boolean syncLaddersNow() {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return false;
        }
        boolean ok = laddersLink_.syncNow();
        scheduleViewerRefresh();
        if (ok) {
            clearError();
        } else {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", laddersLink_.bridge().lastError()));
        }
        return ok;
    }

    public Double readLaddersValue(String address) {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return null;
        }
        if (!LaddersBridge.isValidGlobalAddress(address)) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", String.valueOf(address)));
            return null;
        }
        clearError();
        return laddersLink_.bridge().getValue(address);
    }

    public Boolean writeLaddersValue(String address, double value) {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return false;
        }
        if (!LaddersBridge.isValidGlobalAddress(address) || !Double.isFinite(value)) {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", address + "=" + value));
            return false;
        }
        boolean ok = laddersLink_.bridge().setValue(address, value);
        if (ok) {
            clearError();
        } else {
            recordError(I18N.get(this, "gcode.error.ladders.invalid", laddersLink_.bridge().lastError()));
        }
        return ok;
    }

    public String getLaddersAddresses() {
        return laddersLink_.bridge().addressesJson();
    }

    public String getLaddersSnapshot(String filterJson) {
        return laddersLink_.bridge().snapshotJson(filterJson);
    }

    public Boolean showLadders() {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return false;
        }
        boolean ok = laddersLink_.bridge().show();
        if (ok) {
            clearError();
        }
        return ok;
    }

    public Boolean startLadders() {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return false;
        }
        boolean ok = laddersLink_.bridge().start();
        scheduleViewerRefresh();
        if (ok) {
            clearError();
        }
        return ok;
    }

    public Boolean stopLadders() {
        if (!laddersLink_.isAvailable()) {
            recordError(I18N.get(this, "gcode.error.ladders.unavailable"));
            return false;
        }
        boolean ok = laddersLink_.bridge().stop();
        scheduleViewerRefresh();
        if (ok) {
            clearError();
        }
        return ok;
    }

    public String exportSettings() {
        return settingsManager_.exportSettingsString();
    }

    public Boolean importSettings(String json) {
        try {
            settingsManager_.importSettingsString(json);
            refreshViewerAndFit();
            clearError();
            return true;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.settings.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean saveSettingsFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            JsonObject snap = settingsManager_.exportSettingsJson();
            String json = settingsManager_.exportSettingsString();
            Path parent = resolved.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            atomicWriteString(resolved, json);
            settingsManager_.markSaved(snap);
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        }
    }

    static void atomicWriteString(Path target, String content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String baseName = (normalized.getFileName() != null) ? normalized.getFileName().toString() : "ncsim";
        Path temp = Files.createTempFile((parent != null) ? parent : Path.of("."), "." + baseName + ".", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(temp, (content != null) ? content : "", StandardCharsets.UTF_8);
            if (Files.isSymbolicLink(normalized)) {
                throw new IOException("Refusing to overwrite symbolic link: " + normalized);
            }
            try {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public Boolean loadSettingsFile(String path) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return false;
        }
        try {
            long size = Files.size(resolved);
            if (size > MAX_JSON_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_JSON_FILE_BYTES));
                return false;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            settingsManager_.importSettingsString(content);
            if (NcSettingsManager.DEFAULT_SETTINGS_FILENAME.equalsIgnoreCase(resolved.getFileName().toString())) {
                settingsManager_.markSaved(settingsManager_.exportSettingsJson());
            }
            refreshViewerAndFit();
            clearError();
            return true;
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return false;
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.settings.invalid", ex.getMessage()));
            return false;
        }
    }

    public Boolean saveDefaultSettings() {
        return saveSettingsFile(NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
    }

    public Boolean loadDefaultSettings() {
        return loadSettingsFile(NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
    }

    public Boolean restoreSavedSettings() {
        if (settingsManager_.restoreLastSaved()) {
            refreshViewerAndFit();
            clearError();
            return true;
        }
        if (webPath() != null) {
            Path defPath = SandboxPath.resolve(webPath(), NcSettingsManager.DEFAULT_SETTINGS_FILENAME);
            if ((defPath != null) && Files.isRegularFile(defPath)) {
                return loadDefaultSettings();
            }
        }
        return false;
    }

    public Boolean restorePreviousSettings() {
        if (!settingsManager_.restorePrevious()) {
            return false;
        }
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean restoreDefaultSettings() {
        settingsManager_.restoreFactoryDefaults();
        refreshViewerAndFit();
        clearError();
        return true;
    }

    public Boolean setViewerOptions(String json) {
        try {
            JsonObject obj = parseJsonObject(json);
            if (obj.has("coordinateSystem") && obj.get("coordinateSystem").isJsonObject()) {
                CoordinateSystemConfig cs = CoordinateSystemConfig.fromJson(
                        obj.getAsJsonObject("coordinateSystem"), engine_.getCoordinateSystem());
                engine_.setCoordinateSystem(cs);
            }
            return callFxSync(() -> {
                GCodeViewerStage v = ensureViewer();
                if (obj.has("viewMode")) {
                    GCodeViewerStage.ViewMode m = GCodeViewerStage.ViewMode.parse(obj.get("viewMode").getAsString());
                    if (m != null) {
                        v.setViewMode(m);
                    }
                }
                if (obj.has("showRapids")) {
                    v.setShowRapids(obj.get("showRapids").getAsBoolean());
                }
                if (obj.has("showLimits")) {
                    v.setShowLimits(obj.get("showLimits").getAsBoolean());
                }
                if (obj.has("showStock")) {
                    v.setShowStock(obj.get("showStock").getAsBoolean());
                }
                if (obj.has("showModels")) {
                    v.setShowModels(obj.get("showModels").getAsBoolean());
                }
                if (obj.has("showToolpath")) {
                    v.setShowToolpath(obj.get("showToolpath").getAsBoolean());
                }
                if (obj.has("showHud")) {
                    v.setShowHud(obj.get("showHud").getAsBoolean());
                }
                return true;
            }, false);
        } catch (IllegalArgumentException | JsonSyntaxException ex) {
            recordError(I18N.get(this, "gcode.error.json.invalid", ex.getMessage()));
            return false;
        }
    }

    public Double getWidth() {
        return callFxSync(() -> ensureViewer().ensureStage().getWidth(), null);
    }

    public Double getHeight() {
        return callFxSync(() -> ensureViewer().ensureStage().getHeight(), null);
    }

    public Boolean setSize(double width, double height) {
        if (!Double.isFinite(width) || !Double.isFinite(height) || (width <= 0.0d) || (height <= 0.0d)) {
            recordError(I18N.get(this, "gcode.error.viewer.size", width, height));
            return false;
        }
        return callFxSync(() -> {
            Stage stage = ensureViewer().ensureStage();
            stage.setWidth(width);
            stage.setHeight(height);
            return true;
        }, false);
    }

    public Double getX() {
        return callFxSync(() -> ensureViewer().ensureStage().getX(), null);
    }

    public Boolean setX(double x) {
        if (!Double.isFinite(x)) {
            recordError(I18N.get(this, "gcode.error.viewer.coord", x));
            return false;
        }
        return callFxSync(() -> {
            ensureViewer().ensureStage().setX(x);
            return true;
        }, false);
    }

    public Double getY() {
        return callFxSync(() -> ensureViewer().ensureStage().getY(), null);
    }

    public Boolean setY(double y) {
        if (!Double.isFinite(y)) {
            recordError(I18N.get(this, "gcode.error.viewer.coord", y));
            return false;
        }
        return callFxSync(() -> {
            ensureViewer().ensureStage().setY(y);
            return true;
        }, false);
    }

    public Boolean isAlwaysOnTop() {
        GCodeViewerStage viewer = viewer_;
        if (viewer == null) {
            return false;
        }
        return callFxSync(() -> viewer.ensureStage().isAlwaysOnTop(), false);
    }

    public Boolean setAlwaysOnTop(boolean alwaysOnTop) {
        return callFxSync(() -> {
            ensureViewer().ensureStage().setAlwaysOnTop(alwaysOnTop);
            return true;
        }, false);
    }

    public Double getOpacity() {
        return callFxSync(() -> ensureViewer().ensureStage().getOpacity(), null);
    }

    public Boolean setOpacity(double opacity) {
        if (!Double.isFinite(opacity) || (opacity < 0.0d) || (opacity > 1.0d)) {
            recordError(I18N.get(this, "gcode.error.viewer.opacity", opacity));
            return false;
        }
        return callFxSync(() -> {
            ensureViewer().ensureStage().setOpacity(opacity);
            return true;
        }, false);
    }

    public Boolean requestFocus() {
        GCodeViewerStage viewer = viewer_;
        if (viewer == null) {
            return false;
        }
        return callFxSync(() -> {
            viewer.ensureStage().requestFocus();
            return true;
        }, false);
    }

    // -------------------------------------------------------------------------
    // Callback Registrations
    // -------------------------------------------------------------------------

    public void setNotifyState(String func) {
        notifyState_.setFunction(scriptFunction(func));
    }

    public void setNotifySegment(String func) {
        notifySegment_.setFunction(scriptFunction(func));
    }

    public void setNotifyResponse(String func) {
        notifyResponse_.setFunction(scriptFunction(func));
    }

    public void setNotifyComplete(String func) {
        notifyComplete_.setFunction(scriptFunction(func));
    }

    public void setNotifyAlarm(String func) {
        notifyAlarm_.setFunction(scriptFunction(func));
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private void closeSelf() {
        if ((root_ != null) && (instanceId_ != null)) {
            root_.remove(instanceId_);
        } else {
            close();
        }
    }

    private GCodeViewerStage ensureViewer() {
        GCodeViewerStage v = viewer_;
        if (v == null) {
            v = new GCodeViewerStage(this, engine_, settingsManager_, laddersLink_, null);
            if (engine_.currentTemplate().machineType() == GCodeTemplate.MachineType.LATHE) {
                v.setViewMode(GCodeViewerStage.ViewMode.XZ);
            }
            viewer_ = v;
        }
        v.ensureStage();
        return v;
    }

    private void refreshViewerAndFit() {
        GCodeViewerStage viewer = viewer_;
        if (viewer != null) {
            runFx(() -> {
                viewer.fitView();
                viewer.refresh();
            });
        }
    }

    private Mesh3D loadAndTransformMesh(String path, Mesh3D.Role role, JsonObject opts) {
        Path resolved = resolveSafePath(path);
        if (resolved == null) {
            return null;
        }
        try {
            if (!Files.isRegularFile(resolved)) {
                recordError(I18N.get(this, "gcode.error.path.invalid", path));
                return null;
            }
            long size = Files.size(resolved);
            if (size > MAX_MESH_FILE_BYTES) {
                recordError(I18N.get(this, "gcode.error.program.tooLarge", MAX_MESH_FILE_BYTES));
                return null;
            }
            String fileName = resolved.getFileName().toString();
            String lower = fileName.toLowerCase(Locale.ROOT);
            String name = opts.has("name") ? opts.get("name").getAsString() : fileName;
            String color = opts.has("color") ? opts.get("color").getAsString() : null;
            Mesh3D raw;
            if (lower.endsWith(".stl")) {
                raw = Mesh3D.parseStl(name, role, Files.readAllBytes(resolved), color);
            } else if (lower.endsWith(".obj")) {
                raw = Mesh3D.parseObj(name, role, Files.readString(resolved, StandardCharsets.UTF_8), color);
            } else {
                recordError(I18N.get(this, "gcode.error.model.unsupported", fileName));
                return null;
            }
            return applyMeshTransform(raw, opts);
        } catch (IOException ex) {
            recordError(I18N.get(this, "gcode.error.io", ex.getMessage()));
            return null;
        }
    }

    private static Mesh3D applyMeshTransform(Mesh3D raw, JsonObject opts) {
        double[] pos = readVec3(opts, "position", 0.0d);
        double[] rot = readVec3(opts, "rotation", 0.0d);
        double[] scl = readScale(opts);
        String align = opts.has("align") ? opts.get("align").getAsString() : null;
        return raw.transformed(pos[0], pos[1], pos[2], rot[0], rot[1], rot[2], scl[0], scl[1], scl[2], align);
    }

    private static double[] readVec3(JsonObject obj, String key, double def) {
        if ((obj == null) || !obj.has(key) || obj.get(key).isJsonNull()) {
            return new double[]{def, def, def};
        }
        JsonElement elem = obj.get(key);
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            return new double[]{
                (arr.size() > 0) ? arr.get(0).getAsDouble() : def,
                (arr.size() > 1) ? arr.get(1).getAsDouble() : def,
                (arr.size() > 2) ? arr.get(2).getAsDouble() : def
            };
        }
        if (elem.isJsonObject()) {
            JsonObject o = elem.getAsJsonObject();
            return new double[]{
                o.has("x") ? o.get("x").getAsDouble() : def,
                o.has("y") ? o.get("y").getAsDouble() : def,
                o.has("z") ? o.get("z").getAsDouble() : def
            };
        }
        return new double[]{def, def, def};
    }

    private static double[] readScale(JsonObject obj) {
        if ((obj == null) || !obj.has("scale") || obj.get("scale").isJsonNull()) {
            return new double[]{1.0d, 1.0d, 1.0d};
        }
        JsonElement elem = obj.get("scale");
        if (elem.isJsonPrimitive()) {
            double s = elem.getAsDouble();
            return new double[]{s, s, s};
        }
        return readVec3(obj, "scale", 1.0d);
    }

    private void scheduleViewerRefresh() {
        GCodeViewerStage v = viewer_;
        if (v == null) {
            return;
        }
        if (viewerRefreshPending_.compareAndSet(false, true)) {
            runFx(() -> {
                viewerRefreshPending_.set(false);
                GCodeViewerStage cur = viewer_;
                if (cur != null) {
                    cur.refresh();
                }
            });
        }
    }

    private Path resolveSafePath(String path) {
        Path base = webPath();
        Path resolved = SandboxPath.resolve(base, path);
        if (resolved == null) {
            recordError(I18N.get(this, "gcode.error.path.invalid", path));
            return null;
        }
        return resolved;
    }

    private JsonObject parseJsonObject(String json) {
        if ((json == null) || json.isBlank()) {
            throw new IllegalArgumentException("Empty JSON string");
        }
        JsonElement elem = JsonParser.parseString(json);
        if ((elem == null) || !elem.isJsonObject()) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        return elem.getAsJsonObject();
    }

    private void recordError(String message) {
        lastError_ = message;
        logError(message);
    }

    private void clearError() {
        lastError_ = null;
    }

    private void logError(String message) {
        write(FUNCTION_NAME, message, true);
    }

    private void runFx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
            return;
        }
        try {
            Platform.runLater(action);
        } catch (IllegalStateException ignored) {
            // Headless / toolkit not initialized
        }
    }

    private <T> T callFxSync(Supplier<T> supplier, T fallback) {
        if (Platform.isFxApplicationThread()) {
            return supplier.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            Platform.runLater(() -> {
                try {
                    future.complete(supplier.get());
                } catch (RuntimeException | Error ex) {
                    future.completeExceptionally(ex);
                }
            });
        } catch (IllegalStateException ex) {
            return fallback;
        }
        try {
            return future.get(FX_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return fallback;
        } catch (ExecutionException | TimeoutException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
            return fallback;
        }
    }

    // -------------------------------------------------------------------------
    // JavaScript-Facing Facades
    // -------------------------------------------------------------------------

    /**
     * JavaScript-facing facade for a named child NcSim emulator instance.
     */
    public class InstanceJsApi {

        protected InstanceJsApi() {
        }

        public String id() { return NcSim.this.id(); }
        public void licenses() { NcSim.this.licenses(); }
        public String lastError() { return NcSim.this.lastError(); }
        public String status() { return NcSim.this.status(); }

        public String listTemplates() { return NcSim.this.listTemplates(); }
        public String getTemplate(String id) { return NcSim.this.getTemplate(id); }
        public String getCurrentTemplate() { return NcSim.this.getCurrentTemplate(); }
        public Boolean useTemplate(String id) { return NcSim.this.useTemplate(id); }
        public Boolean registerTemplate(String json) { return NcSim.this.registerTemplate(json); }
        public Boolean removeTemplate(String id) { return NcSim.this.removeTemplate(id); }
        public Boolean loadTemplateFile(String path) { return NcSim.this.loadTemplateFile(path); }
        public Boolean saveTemplateFile(String path, String id) { return NcSim.this.saveTemplateFile(path, id); }

        public Boolean load(String gcode) { return NcSim.this.load(gcode); }
        public Boolean loadProgram(String gcode, String mainProgram) { return NcSim.this.loadProgram(gcode, mainProgram); }
        public Boolean loadFile(String path) { return NcSim.this.loadFile(path); }
        public String registerProgram(String id, String gcode) { return NcSim.this.registerProgram(id, gcode); }
        public String registerProgramFile(String id, String path) { return NcSim.this.registerProgramFile(id, path); }
        public Boolean removeProgram(String id) { return NcSim.this.removeProgram(id); }
        public Boolean clearPrograms() { return NcSim.this.clearPrograms(); }
        public String listPrograms() { return NcSim.this.listPrograms(); }
        public Boolean selectProgram(String target) { return NcSim.this.selectProgram(target); }
        public String getSelectedProgram() { return NcSim.this.getSelectedProgram(); }
        public Boolean runProgram(String target) { return NcSim.this.runProgram(target); }
        public String executeProgram(String target) { return NcSim.this.executeProgram(target); }
        public String listSystemVariableProfiles() { return NcSim.this.listSystemVariableProfiles(); }
        public Double getParameter(int number) { return NcSim.this.getParameter(number); }
        public Double getParameterAxis(int number, int axis) { return NcSim.this.getParameterAxis(number, axis); }
        public Boolean setParameter(int number, double value) { return NcSim.this.setParameter(number, value); }
        public Boolean setParameterAxis(int number, int axis, double value) { return NcSim.this.setParameterAxis(number, axis, value); }
        public Boolean getParameterBit(int number, int bit) { return NcSim.this.getParameterBit(number, bit); }
        public Boolean setParameterBit(int number, int bit, boolean enabled) { return NcSim.this.setParameterBit(number, bit, enabled); }
        public String listParameters() { return NcSim.this.listParameters(); }
        public Boolean resetParameters() { return NcSim.this.resetParameters(); }
        public Boolean loadParameterFile(String path, boolean replace) { return NcSim.this.loadParameterFile(path, replace); }
        public Boolean saveParameterFile(String path, String format) { return NcSim.this.saveParameterFile(path, format); }
        public String loadBackupFile(String path, boolean replace) { return NcSim.this.loadBackupFile(path, replace); }
        public Boolean loadMacroFile(String path, boolean replace) { return NcSim.this.loadMacroFile(path, replace); }
        public Boolean loadPitchErrorFile(String path, boolean replace) { return NcSim.this.loadPitchErrorFile(path, replace); }
        public Boolean loadToolOffsetFile(String path, boolean replace) { return NcSim.this.loadToolOffsetFile(path, replace); }
        public String getPitchErrorTable() { return NcSim.this.getPitchErrorTable(); }
        public String getToolOffsets() { return NcSim.this.getToolOffsets(); }
        public String listParameterModels() { return NcSim.this.listParameterModels(); }
        public void clear() { NcSim.this.clear(); }
        public void reset() { NcSim.this.reset(); }
        public void clearPosition() { NcSim.this.clearPosition(); }
        public void clearVariables() { NcSim.this.clearVariables(); }
        public void clearState() { NcSim.this.clearState(); }
        public String analyze() { return NcSim.this.analyze(); }
        public String step() { return NcSim.this.step(); }
        public String step(int count) { return NcSim.this.step(count); }
        public String stepToLine(int line) { return NcSim.this.stepToLine(line); }
        public String stepBack() { return NcSim.this.stepBack(); }
        public String seekTime(double seconds) { return NcSim.this.seekTime(seconds); }
        public String seekProgress(double ratio) { return NcSim.this.seekProgress(ratio); }
        public String getState() { return NcSim.this.getState(); }
        public String getSummary() { return NcSim.this.getSummary(); }
        public String getProgramInfo() { return NcSim.this.getProgramInfo(); }
        public String getProgramText() { return NcSim.this.getProgramText(); }
        public String getSourceLines(int startLine, int count) { return NcSim.this.getSourceLines(startLine, count); }
        public String getSegments(int offset, int limit, boolean flattenArcs) {
            return NcSim.this.getSegments(offset, limit, flattenArcs);
        }
        public String getDiagnostics(int offset, int limit) { return NcSim.this.getDiagnostics(offset, limit); }
        public String exportDiagnostics(String format) { return NcSim.this.exportDiagnostics(format); }
        public Boolean saveDiagnosticsFile(String path, String format) { return NcSim.this.saveDiagnosticsFile(path, format); }
        public String getProgramFormat() { return NcSim.this.getProgramFormat(); }
        public String getNativeVariables() { return NcSim.this.getNativeVariables(); }
        public String getSampleProgram(String templateId) { return NcSim.this.getSampleProgram(templateId); }
        public Boolean loadSampleProgram() { return NcSim.this.loadSampleProgram(); }
        public Boolean exportProgramFile(String path) { return NcSim.this.exportProgramFile(path); }
        public Boolean exportSvg(String path, String viewMode) { return NcSim.this.exportSvg(path, viewMode); }
        public String getWorkOffsets() { return NcSim.this.getWorkOffsets(); }
        public void resetWorkOffsets() { NcSim.this.resetWorkOffsets(); }
        public String getOverrides() { return NcSim.this.getOverrides(); }
        public void resetOverrides() { NcSim.this.resetOverrides(); }
        public String getViewerState() { return NcSim.this.getViewerState(); }
        public Boolean setCamera(String json) { return NcSim.this.setCamera(json); }
        public Boolean resetCamera() { return NcSim.this.resetCamera(); }
        public Boolean setViewerTab(String tab) { return NcSim.this.setViewerTab(tab); }
        public Boolean setTheme(String theme) { return NcSim.this.setTheme(theme); }
        public String detectFormat(String content) { return NcSim.this.detectFormat(content); }
        public String listFormats() { return NcSim.this.listFormats(); }
        public String convertProgram(String source, String targetFormat) {
            return NcSim.this.convertProgram(source, targetFormat);
        }
        public String convertCurrentProgram(String targetFormat) {
            return NcSim.this.convertCurrentProgram(targetFormat);
        }
        public Boolean exportConvertedFile(String path, String source, String targetFormat) {
            return NcSim.this.exportConvertedFile(path, source, targetFormat);
        }
        public String getVariables() { return NcSim.this.getVariables(); }
        public void setVariable(int number, double value) { NcSim.this.setVariable(number, value); }
        public String getVariableState() { return NcSim.this.getVariableState(); }
        public String getStepTrace(int offset, int limit) { return NcSim.this.getStepTrace(offset, limit); }
        public String getStepState(int stepIndex) { return NcSim.this.getStepState(stepIndex); }
        public Boolean setWorkOffset(String cs, String json) { return NcSim.this.setWorkOffset(cs, json); }
        public Boolean setTool(int number, String json) { return NcSim.this.setTool(number, json); }
        public String getTool(int number) { return NcSim.this.getTool(number); }
        public String getToolTable() { return NcSim.this.getToolTable(); }
        public Boolean removeTool(int number) { return NcSim.this.removeTool(number); }
        public Boolean clearTools() { return NcSim.this.clearTools(); }
        public Boolean setActiveTool(int number) { return NcSim.this.setActiveTool(number); }
        public String listToolPresets() { return NcSim.this.listToolPresets(); }
        public Boolean applyToolPreset(int number, String presetId) { return NcSim.this.applyToolPreset(number, presetId); }
        public Boolean loadToolTableFile(String path, boolean replace) { return NcSim.this.loadToolTableFile(path, replace); }
        public Boolean saveToolTableFile(String path) { return NcSim.this.saveToolTableFile(path); }
        public Boolean setOverrides(String json) { return NcSim.this.setOverrides(json); }
        public Boolean setStock(String json) { return NcSim.this.setStock(json); }
        public Boolean loadStockFile(String path, String optionsJson) { return NcSim.this.loadStockFile(path, optionsJson); }
        public void clearStock() { NcSim.this.clearStock(); }
        public void resetStock() { NcSim.this.resetStock(); }
        public Boolean addModel(String json) { return NcSim.this.addModel(json); }
        public Boolean loadModelFile(String path, String optionsJson) { return NcSim.this.loadModelFile(path, optionsJson); }
        public Boolean removeModel(String name) { return NcSim.this.removeModel(name); }
        public void clearModels() { NcSim.this.clearModels(); }
        public String listModels() { return NcSim.this.listModels(); }
        public String simulateCutting() { return NcSim.this.simulateCutting(); }
        public String getWorkpieceSummary() { return NcSim.this.getWorkpieceSummary(); }
        public String getWorkpieceHeightmap(int maxDim) { return NcSim.this.getWorkpieceHeightmap(maxDim); }
        public Boolean exportCutStl(String path) { return NcSim.this.exportCutStl(path); }
        public Boolean exportTraceJson(String path) { return NcSim.this.exportTraceJson(path); }
        public Boolean exportCsv(String path) { return NcSim.this.exportCsv(path); }

        public String sendCommand(String line) { return NcSim.this.sendCommand(line); }
        public String send(String text) { return NcSim.this.send(text); }
        public Integer available() { return NcSim.this.available(); }
        public String readLine() { return NcSim.this.readLine(); }
        public String readAll() { return NcSim.this.readAll(); }
        public void clearBuffer() { NcSim.this.clearBuffer(); }
        public Boolean play() { return NcSim.this.play(); }
        public void pause() { NcSim.this.pause(); }
        public Boolean resume() { return NcSim.this.resume(); }
        public void stop() { NcSim.this.stop(); }
        public Boolean isPlaying() { return NcSim.this.isPlaying(); }
        public Boolean setSpeedMultiplier(double multiplier) { return NcSim.this.setSpeedMultiplier(multiplier); }
        public Double getSpeedMultiplier() { return NcSim.this.getSpeedMultiplier(); }
        public void feedHold() { NcSim.this.feedHold(); }
        public void cycleStart() { NcSim.this.cycleStart(); }
        public void softReset() { NcSim.this.softReset(); }
        public String home() { return NcSim.this.home(); }
        public String unlock() { return NcSim.this.unlock(); }
        public String queryRealtimeStatus() { return NcSim.this.queryRealtimeStatus(); }

        public Boolean show() { return NcSim.this.show(); }
        public Boolean hide() { return NcSim.this.hide(); }
        public Boolean isShowing() { return NcSim.this.isShowing(); }
        public Boolean setViewMode(String mode) { return NcSim.this.setViewMode(mode); }
        public Boolean fitView() { return NcSim.this.fitView(); }
        public String getCoordinateSystem() { return NcSim.this.getCoordinateSystem(); }
        public Boolean setCoordinateSystem(String json) { return NcSim.this.setCoordinateSystem(json); }
        public void resetCoordinateSystem() { NcSim.this.resetCoordinateSystem(); }
        public String getOptionalSwitches() { return NcSim.this.getOptionalSwitches(); }
        public Boolean setOptionalSwitches(String json) { return NcSim.this.setOptionalSwitches(json); }
        public void resetOptionalSwitches() { NcSim.this.resetOptionalSwitches(); }
        public Boolean setOptionalStop(boolean enabled) { return NcSim.this.setOptionalStop(enabled); }
        public Boolean setBlockSkip(boolean enabled) { return NcSim.this.setBlockSkip(enabled); }
        public Boolean setBlockSkipLevel(int level, boolean enabled) {
            return NcSim.this.setBlockSkipLevel(level, enabled);
        }
        public Boolean setSingleBlock(boolean enabled) { return NcSim.this.setSingleBlock(enabled); }
        public Boolean setDryRun(boolean enabled) { return NcSim.this.setDryRun(enabled); }
        public Boolean setDryRunFeed(double feedMmPerMin) { return NcSim.this.setDryRunFeed(feedMmPerMin); }
        public Boolean setMachineLock(boolean enabled) { return NcSim.this.setMachineLock(enabled); }
        public Boolean setMstLock(boolean enabled) { return NcSim.this.setMstLock(enabled); }
        public Boolean isLaddersAvailable() { return NcSim.this.isLaddersAvailable(); }
        public Boolean isLaddersRunning() { return NcSim.this.isLaddersRunning(); }
        public String getLaddersLinkStatus() { return NcSim.this.getLaddersLinkStatus(); }
        public String getLaddersLinkConfig() { return NcSim.this.getLaddersLinkConfig(); }
        public Boolean setLaddersLinkConfig(String json) { return NcSim.this.setLaddersLinkConfig(json); }
        public Boolean setLaddersLinkEnabled(boolean enabled) { return NcSim.this.setLaddersLinkEnabled(enabled); }
        public Boolean setLaddersPollInterval(int intervalMs) { return NcSim.this.setLaddersPollInterval(intervalMs); }
        public Boolean addLaddersMapping(String direction, String signal, String address) {
            return NcSim.this.addLaddersMapping(direction, signal, address);
        }
        public Boolean removeLaddersMapping(String direction, String signal, String address) {
            return NcSim.this.removeLaddersMapping(direction, signal, address);
        }
        public void clearLaddersMappings() { NcSim.this.clearLaddersMappings(); }
        public Boolean applyDefaultLaddersMappings() { return NcSim.this.applyDefaultLaddersMappings(); }
        public Boolean syncLaddersNow() { return NcSim.this.syncLaddersNow(); }
        public Double readLaddersValue(String address) { return NcSim.this.readLaddersValue(address); }
        public Boolean writeLaddersValue(String address, double value) {
            return NcSim.this.writeLaddersValue(address, value);
        }
        public String getLaddersAddresses() { return NcSim.this.getLaddersAddresses(); }
        public String getLaddersSnapshot(String filterJson) { return NcSim.this.getLaddersSnapshot(filterJson); }
        public Boolean showLadders() { return NcSim.this.showLadders(); }
        public Boolean startLadders() { return NcSim.this.startLadders(); }
        public Boolean stopLadders() { return NcSim.this.stopLadders(); }
        public String exportSettings() { return NcSim.this.exportSettings(); }
        public Boolean importSettings(String json) { return NcSim.this.importSettings(json); }
        public Boolean saveSettingsFile(String path) { return NcSim.this.saveSettingsFile(path); }
        static void atomicWriteString(Path target, String content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String baseName = (normalized.getFileName() != null) ? normalized.getFileName().toString() : "ncsim";
        Path temp = Files.createTempFile((parent != null) ? parent : Path.of("."), "." + baseName + ".", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(temp, (content != null) ? content : "", StandardCharsets.UTF_8);
            if (Files.isSymbolicLink(normalized)) {
                throw new IOException("Refusing to overwrite symbolic link: " + normalized);
            }
            try {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public Boolean loadSettingsFile(String path) { return NcSim.this.loadSettingsFile(path); }
        public Boolean saveDefaultSettings() { return NcSim.this.saveDefaultSettings(); }
        public Boolean loadDefaultSettings() { return NcSim.this.loadDefaultSettings(); }
        public Boolean restoreSavedSettings() { return NcSim.this.restoreSavedSettings(); }
        public Boolean restorePreviousSettings() { return NcSim.this.restorePreviousSettings(); }
        public Boolean restoreDefaultSettings() { return NcSim.this.restoreDefaultSettings(); }
        public Boolean setViewerOptions(String json) { return NcSim.this.setViewerOptions(json); }
        public Double getWidth() { return NcSim.this.getWidth(); }
        public Double getHeight() { return NcSim.this.getHeight(); }
        public Boolean setSize(double width, double height) { return NcSim.this.setSize(width, height); }
        public Double getX() { return NcSim.this.getX(); }
        public Boolean setX(double x) { return NcSim.this.setX(x); }
        public Double getY() { return NcSim.this.getY(); }
        public Boolean setY(double y) { return NcSim.this.setY(y); }
        public Boolean isAlwaysOnTop() { return NcSim.this.isAlwaysOnTop(); }
        public Boolean setAlwaysOnTop(boolean alwaysOnTop) { return NcSim.this.setAlwaysOnTop(alwaysOnTop); }
        public Double getOpacity() { return NcSim.this.getOpacity(); }
        public Boolean setOpacity(double opacity) { return NcSim.this.setOpacity(opacity); }
        public Boolean requestFocus() { return NcSim.this.requestFocus(); }

        public void setNotifyState(String func) { NcSim.this.setNotifyState(func); }
        public void setNotifySegment(String func) { NcSim.this.setNotifySegment(func); }
        public void setNotifyResponse(String func) { NcSim.this.setNotifyResponse(func); }
        public void setNotifyComplete(String func) { NcSim.this.setNotifyComplete(func); }
        public void setNotifyAlarm(String func) { NcSim.this.setNotifyAlarm(func); }

        public void close() { NcSim.this.closeSelf(); }
    }

    /**
     * Root JavaScript-facing facade exposed under {@code window.ncsim}.
     */
    public final class JsApi extends InstanceJsApi {

        private JsApi() {
        }

        public InstanceJsApi create() { return NcSim.this.create(); }
        public InstanceJsApi create(String id) { return NcSim.this.create(id); }
        public InstanceJsApi get(String id) { return NcSim.this.get(id); }
        public Boolean has(String id) { return NcSim.this.has(id); }
        public String list() { return NcSim.this.list(); }
        public Boolean remove(String id) { return NcSim.this.remove(id); }
        public void closeAll() { NcSim.this.closeAll(); }
    }
}
