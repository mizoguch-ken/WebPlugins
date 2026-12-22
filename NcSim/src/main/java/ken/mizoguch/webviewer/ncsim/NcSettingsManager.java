package ken.mizoguch.webviewer.ncsim;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Manages saving, loading, caching, undo-restoring, and factory-resetting all
 * simulator settings (machine template, custom templates, coordinate system,
 * speed/overrides, work offsets, tool table, Fanuc parameters, stock box, and
 * viewer preferences) as a single versioned JSON document.
 */
public final class NcSettingsManager {

    public static final String FORMAT_ID = "ncsim-settings";
    public static final int SCHEMA_VERSION = 1;
    public static final String DEFAULT_SETTINGS_FILENAME = "ncsim-settings.json";

    private final TemplateRegistry registry_;
    private final GCodeEngine engine_;
    private final Gson prettyGson_ = new GsonBuilder().setPrettyPrinting().create();
    private final Object lock_ = new Object();

    private volatile Supplier<JsonObject> viewerExporter_;
    private volatile Consumer<JsonObject> viewerImporter_;
    private volatile Supplier<JsonObject> laddersExporter_;
    private volatile Consumer<JsonObject> laddersImporter_;
    private volatile Runnable laddersResetter_;
    private JsonObject cachedViewerSettings_ = null;
    private JsonObject previousSnapshot_ = null;
    private JsonObject lastSavedSnapshot_ = null;

    public NcSettingsManager(TemplateRegistry registry, GCodeEngine engine) {
        registry_ = registry;
        engine_ = engine;
    }

    public void bindViewer(Supplier<JsonObject> exporter, Consumer<JsonObject> importer) {
        viewerExporter_ = exporter;
        viewerImporter_ = importer;
        JsonObject cached;
        synchronized (lock_) {
            cached = (cachedViewerSettings_ != null) ? cachedViewerSettings_.deepCopy() : null;
        }
        if ((cached != null) && (importer != null)) {
            importer.accept(cached);
        }
    }

    public void bindLaddersLink(Supplier<JsonObject> exporter, Consumer<JsonObject> importer, Runnable resetter) {
        laddersExporter_ = exporter;
        laddersImporter_ = importer;
        laddersResetter_ = resetter;
    }

    public JsonObject exportSettingsJson() {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT_ID);
        root.addProperty("version", SCHEMA_VERSION);
        root.addProperty("templateId", engine_.currentTemplate().id());

        JsonArray customTpls = new JsonArray();
        for (GCodeTemplate tpl : registry_.listAll()) {
            if (!tpl.builtIn()) {
                customTpls.add(tpl.toJsonObject());
            }
        }
        if (!customTpls.isEmpty()) {
            root.add("customTemplates", customTpls);
        }

        root.add("coordinateSystem", engine_.getCoordinateSystem().toJsonObject());
        root.add("optionalSwitches", engine_.getOptionalSwitches().toJsonObject());
        root.addProperty("speedMultiplier", engine_.speedMultiplier());
        root.add("overrides", engine_.getOverridesJson());

        JsonObject workOffsets = engine_.getWorkOffsetsJson();
        if (!workOffsets.isEmpty()) {
            root.add("workOffsets", workOffsets);
        }

        root.add("tools", engine_.getToolTableJsonObject());
        root.addProperty("activeTool", engine_.getStateSnapshot().activeTool());

        if (engine_.hasCustomParameterOverrides()) {
            root.add("parameters", JsonParser.parseString(engine_.exportParametersJson()).getAsJsonObject());
        }

        JsonObject stock = engine_.getStockConfigJson();
        if (stock != null) {
            root.add("stock", stock);
        }

        Supplier<JsonObject> exporter = viewerExporter_;
        JsonObject viewerJson = null;
        if (exporter != null) {
            try {
                viewerJson = exporter.get();
            } catch (RuntimeException ignored) {
            }
        }
        synchronized (lock_) {
            if (viewerJson != null) {
                cachedViewerSettings_ = viewerJson.deepCopy();
            } else if (cachedViewerSettings_ != null) {
                viewerJson = cachedViewerSettings_.deepCopy();
            }
        }
        if (viewerJson != null) {
            root.add("viewer", viewerJson);
        }
        Supplier<JsonObject> laddersExp = laddersExporter_;
        if (laddersExp != null) {
            try {
                JsonObject lObj = laddersExp.get();
                if (lObj != null) {
                    root.add("laddersLink", lObj);
                }
            } catch (RuntimeException ignored) {
            }
        }
        return root;
    }

    public String exportSettingsString() {
        return prettyGson_.toJson(exportSettingsJson());
    }

    public void importSettingsString(String json) {
        if ((json == null) || json.isBlank()) {
            throw new IllegalArgumentException("Settings JSON is empty");
        }
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("Settings JSON root must be an object");
        }
        importSettingsJson(parsed.getAsJsonObject());
    }

    public void importSettingsJson(JsonObject obj) {
        importSettingsInternal(obj, true);
    }

    private void importSettingsInternal(JsonObject obj, boolean recordPrevious) {
        if (obj == null) {
            throw new IllegalArgumentException("Settings object is null");
        }
        // Pre-validate BEFORE mutating any live state
        if (obj.has("format") && !obj.get("format").isJsonNull()) {
            String fmt = obj.get("format").getAsString().trim();
            if (!FORMAT_ID.equals(fmt)) {
                throw new IllegalArgumentException("Unsupported settings format: " + fmt);
            }
        }
        if (obj.has("version") && !obj.get("version").isJsonNull()) {
            int ver = obj.get("version").getAsInt();
            if ((ver < 1) || (ver > SCHEMA_VERSION)) {
                throw new IllegalArgumentException("Unsupported settings version: " + ver);
            }
        }
        CoordinateSystemConfig nextCs = null;
        if (obj.has("coordinateSystem") && !obj.get("coordinateSystem").isJsonNull()) {
            if (!obj.get("coordinateSystem").isJsonObject()) {
                throw new IllegalArgumentException("coordinateSystem must be an object");
            }
            nextCs = CoordinateSystemConfig.fromJson(
                    obj.getAsJsonObject("coordinateSystem"), CoordinateSystemConfig.DEFAULT);
        }
        OptionalSwitches nextSwitches = null;
        if (obj.has("optionalSwitches") && !obj.get("optionalSwitches").isJsonNull()) {
            if (!obj.get("optionalSwitches").isJsonObject()) {
                throw new IllegalArgumentException("optionalSwitches must be an object");
            }
            nextSwitches = OptionalSwitches.fromJson(
                    obj.getAsJsonObject("optionalSwitches"), OptionalSwitches.DEFAULT);
        }
        JsonObject nextLaddersLink = null;
        if (obj.has("laddersLink") && !obj.get("laddersLink").isJsonNull()) {
            if (!obj.get("laddersLink").isJsonObject()) {
                throw new IllegalArgumentException("laddersLink must be an object");
            }
            nextLaddersLink = obj.getAsJsonObject("laddersLink").deepCopy();
            NcLaddersLink.validateConfigJson(nextLaddersLink);
        }
        Double nextSpeed = null;
        if (obj.has("speedMultiplier") && !obj.get("speedMultiplier").isJsonNull()) {
            nextSpeed = obj.get("speedMultiplier").getAsDouble();
            if (!Double.isFinite(nextSpeed) || (nextSpeed <= 0.0d) || (nextSpeed > 100.0d)) {
                throw new IllegalArgumentException("Invalid speedMultiplier: " + nextSpeed);
            }
        }
        Double ovFeed = null, ovRapid = null, ovSpindle = null, ovFlow = null;
        if (obj.has("overrides") && obj.get("overrides").isJsonObject()) {
            JsonObject ov = obj.getAsJsonObject("overrides");
            if (ov.has("feed") && !ov.get("feed").isJsonNull()) {
                ovFeed = ov.get("feed").getAsDouble();
                if (!Double.isFinite(ovFeed) || (ovFeed < 1.0d) || (ovFeed > 500.0d)) {
                    throw new IllegalArgumentException("Invalid feed override: " + ovFeed);
                }
            }
            if (ov.has("rapid") && !ov.get("rapid").isJsonNull()) {
                ovRapid = ov.get("rapid").getAsDouble();
                if (!Double.isFinite(ovRapid) || (ovRapid < 1.0d) || (ovRapid > 200.0d)) {
                    throw new IllegalArgumentException("Invalid rapid override: " + ovRapid);
                }
            }
            if (ov.has("spindle") && !ov.get("spindle").isJsonNull()) {
                ovSpindle = ov.get("spindle").getAsDouble();
                if (!Double.isFinite(ovSpindle) || (ovSpindle < 1.0d) || (ovSpindle > 500.0d)) {
                    throw new IllegalArgumentException("Invalid spindle override: " + ovSpindle);
                }
            }
            if (ov.has("flow") && !ov.get("flow").isJsonNull()) {
                ovFlow = ov.get("flow").getAsDouble();
                if (!Double.isFinite(ovFlow) || (ovFlow < 1.0d) || (ovFlow > 500.0d)) {
                    throw new IllegalArgumentException("Invalid flow override: " + ovFlow);
                }
            }
        }
        if (obj.has("templateId") && !obj.get("templateId").isJsonNull()) {
            String tid = obj.get("templateId").getAsString().trim();
            boolean known = (registry_.get(tid) != null);
            if (!known && obj.has("customTemplates") && obj.get("customTemplates").isJsonArray()) {
                for (JsonElement el : obj.getAsJsonArray("customTemplates")) {
                    if (el.isJsonObject() && el.getAsJsonObject().has("id")
                            && tid.equals(el.getAsJsonObject().get("id").getAsString().trim())) {
                        known = true;
                        break;
                    }
                }
            }
            if (!known) {
                throw new IllegalArgumentException("Unknown templateId: " + tid);
            }
        }

        // Backup current state for undo/restore
        if (recordPrevious) {
            JsonObject prev = exportSettingsJson();
            synchronized (lock_) {
                previousSnapshot_ = prev;
            }
        }

        // 1. Custom templates
        if (obj.has("customTemplates") && obj.get("customTemplates").isJsonArray()) {
            for (JsonElement el : obj.getAsJsonArray("customTemplates")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject tplObj = el.getAsJsonObject();
                String id = tplObj.has("id") ? tplObj.get("id").getAsString().trim() : "";
                if (id.isEmpty()) {
                    continue;
                }
                GCodeTemplate existing = registry_.get(id);
                if ((existing != null) && existing.builtIn()) {
                    continue;
                }
                if (existing != null) {
                    registry_.removeCustom(id);
                }
                registry_.registerCustom(tplObj);
            }
        }

        // 2. Active template
        if (obj.has("templateId") && !obj.get("templateId").isJsonNull()) {
            String tid = obj.get("templateId").getAsString().trim();
            if (!engine_.useTemplate(tid)) {
                throw new IllegalArgumentException("Failed to apply templateId: " + tid);
            }
        }

        // 3. Parameters (before overrides/workOffsets/tools/activeTool because importing resets live cursor)
        if (obj.has("parameters") && obj.get("parameters").isJsonObject()) {
            engine_.importParametersText(obj.getAsJsonObject("parameters").toString(), true);
        }

        // 3b. Optional switches (before overrides/workOffsets/tools/activeTool because re-analysis resets live cursor)
        if (nextSwitches != null) {
            engine_.setOptionalSwitches(nextSwitches);
        }

        // 4. Coordinate system
        if (nextCs != null) {
            engine_.setCoordinateSystem(nextCs);
        }

        // 5. Speed multiplier & overrides
        if (nextSpeed != null) {
            engine_.setSpeedMultiplier(nextSpeed);
        }
        if ((ovFeed != null) || (ovRapid != null) || (ovSpindle != null) || (ovFlow != null)) {
            engine_.setOverrides(ovFeed, ovRapid, ovSpindle, ovFlow);
        }

        // 6. Work offsets
        if (obj.has("workOffsets") && obj.get("workOffsets").isJsonObject()) {
            engine_.resetWorkOffsets();
            JsonObject wos = obj.getAsJsonObject("workOffsets");
            for (Map.Entry<String, JsonElement> entry : wos.entrySet()) {
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                Map<String, Double> axes = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> ae : entry.getValue().getAsJsonObject().entrySet()) {
                    if (ae.getValue().isJsonPrimitive() && ae.getValue().getAsJsonPrimitive().isNumber()) {
                        axes.put(ae.getKey().toUpperCase(Locale.ROOT), ae.getValue().getAsDouble());
                    }
                }
                if (!axes.isEmpty()) {
                    engine_.setWorkOffset(entry.getKey(), axes);
                }
            }
        }

        // 7. Tools & active tool
        if (obj.has("tools") && obj.get("tools").isJsonObject()) {
            engine_.importToolTableJson(obj.getAsJsonObject("tools").toString(), true);
        }
        if (obj.has("activeTool") && obj.get("activeTool").isJsonPrimitive()) {
            engine_.setActiveTool(obj.get("activeTool").getAsInt());
        }

        // 8. Stock configuration
        if (obj.has("stock")) {
            if (obj.get("stock").isJsonNull()) {
                engine_.clearStock();
            } else if (obj.get("stock").isJsonObject()) {
                engine_.setStock(obj.getAsJsonObject("stock"));
            }
        }

        // 9. Ladders link settings
        if (nextLaddersLink != null) {
            Consumer<JsonObject> lImp = laddersImporter_;
            if (lImp != null) {
                lImp.accept(nextLaddersLink);
            }
        }

        // 10. Viewer settings
        if (obj.has("viewer") && obj.get("viewer").isJsonObject()) {
            JsonObject viewerObj = obj.getAsJsonObject("viewer").deepCopy();
            synchronized (lock_) {
                cachedViewerSettings_ = viewerObj.deepCopy();
            }
            Consumer<JsonObject> importer = viewerImporter_;
            if (importer != null) {
                importer.accept(viewerObj);
            }
        }
    }

    public void markSaved(JsonObject snapshot) {
        synchronized (lock_) {
            lastSavedSnapshot_ = (snapshot != null) ? snapshot.deepCopy() : null;
        }
    }

    public boolean hasPreviousSettings() {
        synchronized (lock_) {
            return previousSnapshot_ != null;
        }
    }

    public boolean hasSavedSettings() {
        synchronized (lock_) {
            return lastSavedSnapshot_ != null;
        }
    }

    public boolean restorePrevious() {
        JsonObject prev;
        JsonObject current = exportSettingsJson();
        synchronized (lock_) {
            if (previousSnapshot_ == null) {
                return false;
            }
            prev = previousSnapshot_.deepCopy();
            previousSnapshot_ = current;
        }
        importSettingsInternal(prev, false);
        return true;
    }

    public boolean restoreLastSaved() {
        JsonObject saved;
        synchronized (lock_) {
            if (lastSavedSnapshot_ == null) {
                return false;
            }
            saved = lastSavedSnapshot_.deepCopy();
        }
        importSettingsInternal(saved, true);
        return true;
    }

    public void restoreFactoryDefaults() {
        JsonObject prev = exportSettingsJson();
        synchronized (lock_) {
            previousSnapshot_ = prev;
        }
        engine_.useTemplate(TemplateRegistry.DEFAULT_TEMPLATE_ID);
        engine_.resetCoordinateSystem();
        engine_.resetOptionalSwitches();
        Runnable lReset = laddersResetter_;
        if (lReset != null) {
            lReset.run();
        }
        engine_.resetParameters();
        engine_.resetWorkOffsets();
        engine_.setOverrides(100.0d, 100.0d, 100.0d, 100.0d);
        engine_.setSpeedMultiplier(1.0d);
        engine_.clearStock();

        JsonObject defViewer = new JsonObject();
        defViewer.addProperty("viewMode", "ISO_3D");
        defViewer.addProperty("showRapids", true);
        defViewer.addProperty("showLimits", true);
        defViewer.addProperty("showStock", true);
        defViewer.addProperty("showModels", true);
        defViewer.addProperty("showToolpath", true);
        defViewer.addProperty("showHud", true);
        defViewer.addProperty("convertTarget", NcProgramConverter.NcFormat.FANUC.id());
        defViewer.addProperty("alwaysOnTop", false);
        defViewer.addProperty("opacity", 1.0d);
        synchronized (lock_) {
            cachedViewerSettings_ = defViewer.deepCopy();
        }
        Consumer<JsonObject> importer = viewerImporter_;
        if (importer != null) {
            importer.accept(defViewer);
        }
    }
}
