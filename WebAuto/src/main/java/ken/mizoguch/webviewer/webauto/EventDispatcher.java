package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javafx.concurrent.Worker.State;
import javafx.scene.web.WebEngine;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * Emits unified JSON event envelopes ({@code started}, {@code step}, {@code agent_step},
 * {@code confirm_required}, {@code log}, {@code done}, {@code cancelled}, {@code error})
 * to the single registered JavaScript callback ({@code webauto.onEvent}) and clears pending
 * events automatically when the controlling page reloads.
 */
final class EventDispatcher {

    static final int REPORT_MAX_LENGTH = 64 * 1024;
    static final int TRANSIENT_QUEUE_WATERMARK = ScriptNotifier.QUEUE_MAX - 128;
    private static final int EVENT_TEXT_PREVIEW_MAX = 16 * 1024;

    @FunctionalInterface
    interface EventSink {
        void onEvent(String eventJson);
    }

    private final WebViewerPlugin host_;
    private final EventSink sink_;
    private final ScriptNotifier eventNotifier_;
    private final CopyOnWriteArrayList<Consumer<String>> internalListeners_ = new CopyOnWriteArrayList<>();
    private final Object stateLock_ = new Object();
    private boolean pageWasReady_;

    EventDispatcher(WebViewerPlugin host, EventSink sink) {
        host_ = host;
        sink_ = sink;
        eventNotifier_ = new ScriptNotifier(host, () -> WebAutoI18n.get(host, "webauto.event.dropped"));
    }

    void setEventFunction(String func) {
        eventNotifier_.setFunction(func);
    }

    void attachEngine(WebEngine engine) {
        eventNotifier_.setEngine(engine);
    }

    void onPageState(State state) {
        synchronized (stateLock_) {
            if (state == State.SUCCEEDED) {
                pageWasReady_ = true;
            } else if (pageWasReady_ && ((state == State.SCHEDULED) || (state == State.RUNNING))) {
                eventNotifier_.setFunction(null);
                eventNotifier_.clear();
                pageWasReady_ = false;
            }
        }
        eventNotifier_.setState(state);
    }

    void clear() {
        synchronized (stateLock_) {
            pageWasReady_ = false;
        }
        eventNotifier_.setFunction(null);
        eventNotifier_.clear();
        internalListeners_.clear();
    }

    AutoCloseable addInternalListener(Consumer<String> listener) {
        if (listener == null) {
            return () -> {
            };
        }
        internalListeners_.add(listener);
        return () -> internalListeners_.remove(listener);
    }

    void emitStarted(String taskId, String kind, String sessionId) {
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "started");
        ev.addProperty("taskId", taskId);
        ev.addProperty("kind", kind);
        ev.addProperty("sessionId", sessionId);
        dispatchEventJson(encodeBounded(ev, null), true);
    }

    void emitStep(String taskId, String sessionId, JsonObject stepInfo) {
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "step");
        ev.addProperty("taskId", taskId);
        ev.addProperty("sessionId", sessionId);
        ev.add("step", (stepInfo != null) ? stepInfo : JsonNull.INSTANCE);
        dispatchEventJson(encodeBounded(ev, null), false);
    }

    void emitAgentStep(String taskId, String sessionId, JsonObject agentStepInfo) {
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "agent_step");
        ev.addProperty("taskId", taskId);
        ev.addProperty("sessionId", sessionId);
        ev.add("agentStep", (agentStepInfo != null) ? agentStepInfo : JsonNull.INSTANCE);
        dispatchEventJson(encodeBounded(ev, null), false);
    }

    void emitConfirmRequired(
            String confirmId,
            String taskId,
            String sessionId,
            String action,
            String target,
            String detail) {
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "confirm_required");
        ev.addProperty("confirmId", confirmId);
        ev.addProperty("taskId", taskId);
        ev.addProperty("sessionId", sessionId);
        ev.addProperty("action", action);
        ev.addProperty("target", (target != null) ? JsonUtil.truncate(target, 512) : "");
        ev.addProperty("detail", (detail != null) ? JsonUtil.truncate(detail, 1024) : "");
        dispatchEventJson(encodeBounded(ev, "detail"), true);
    }

    void emitLog(String taskId, String sessionId, String message) {
        if (message == null) {
            return;
        }
        if (host_ != null) {
            host_.write(host_.functionName(), message, false);
        }
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "log");
        ev.addProperty("taskId", taskId);
        ev.addProperty("sessionId", sessionId);
        ev.addProperty("message", JsonUtil.truncate(message, EVENT_TEXT_PREVIEW_MAX));
        dispatchEventJson(encodeBounded(ev, "message"), false);
    }

    void emitDone(String taskId, String kind, String sessionId, String resultJson) {
        emitResultEnvelope("done", taskId, kind, sessionId, resultJson);
    }

    void emitCancelled(String taskId, String kind, String sessionId, String resultJson) {
        emitResultEnvelope("cancelled", taskId, kind, sessionId, resultJson);
    }

    void emitError(String taskId, String kind, String sessionId, Throwable failure, String errorJson) {
        if (host_ != null) {
            host_.writeStackTrace(host_.functionName(), failure);
        }
        JsonObject ev = new JsonObject();
        ev.addProperty("event", "error");
        ev.addProperty("taskId", taskId);
        ev.addProperty("kind", kind);
        ev.addProperty("sessionId", sessionId);
        ev.add("error", JsonUtil.parseElementQuietly(errorJson));
        String encoded = JsonUtil.GSON.toJson(ev);
        if (encoded.length() > REPORT_MAX_LENGTH) {
            ev.add("error", JsonNull.INSTANCE);
            ev.addProperty("truncated", true);
            encoded = encodeBounded(ev, null);
        }
        dispatchEventJson(encoded, true);
    }

    String buildErrorJson(String taskId, String kind, Throwable failure, boolean cancelled) {
        JsonObject err = new JsonObject();
        err.addProperty("kind", kind);
        err.addProperty("taskId", taskId);
        String msg = (failure == null) ? null : failure.getMessage();
        err.addProperty("error", ((msg == null) || msg.isEmpty())
                ? ((failure == null) ? WebAutoI18n.get(host_, "webauto.error.unknown")
                        : failure.getClass().getSimpleName())
                : msg);
        if (failure instanceof WebAutoException wae) {
            err.addProperty("code", wae.code());
        }
        if (cancelled) {
            err.addProperty("cancelled", true);
        }
        return JsonUtil.GSON.toJson(err);
    }

    private void emitResultEnvelope(
            String eventType, String taskId, String kind, String sessionId, String resultJson) {
        JsonObject ev = new JsonObject();
        ev.addProperty("event", eventType);
        ev.addProperty("taskId", taskId);
        ev.addProperty("kind", kind);
        ev.addProperty("sessionId", sessionId);
        String encoded;
        if (isResultOversized(resultJson)) {
            ev.add("result", JsonNull.INSTANCE);
            ev.addProperty("truncated", true);
            ev.addProperty("resultLength", resultJson.length());
            encoded = encodeBounded(ev, null);
        } else {
            ev.add("result", JsonUtil.parseElementQuietly(resultJson));
            encoded = JsonUtil.GSON.toJson(ev);
            if (encoded.length() > REPORT_MAX_LENGTH) {
                ev.add("result", JsonNull.INSTANCE);
                ev.addProperty("truncated", true);
                ev.addProperty("resultLength", (resultJson == null) ? 0 : resultJson.length());
                encoded = encodeBounded(ev, null);
            }
        }
        dispatchEventJson(encoded, true);
    }

    private static boolean isResultOversized(String resultJson) {
        if ((resultJson == null) || (resultJson.length() <= REPORT_MAX_LENGTH * 2)) {
            return false;
        }
        int limit = REPORT_MAX_LENGTH * 2;
        int nonWs = 0;
        int len = resultJson.length();
        for (int i = 0; i < len; i++) {
            char ch = resultJson.charAt(i);
            if ((ch != ' ') && (ch != '\n') && (ch != '\r') && (ch != '\t')) {
                if (++nonWs > limit) {
                    return true;
                }
            }
        }
        return false;
    }

    private void dispatchEventJson(String json, boolean critical) {
        if ((eventNotifier_.function() != null)
                && (critical || (eventNotifier_.pending() < TRANSIENT_QUEUE_WATERMARK))) {
            eventNotifier_.send(ScriptValue.literal(json, REPORT_MAX_LENGTH));
        }
        if (sink_ != null) {
            sink_.onEvent(json);
        }
        for (Consumer<String> listener : internalListeners_) {
            try {
                listener.accept(json);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static String encodeBounded(JsonObject ev, String truncatableField) {
        String encoded = JsonUtil.GSON.toJson(ev);
        if (encoded.length() <= REPORT_MAX_LENGTH) {
            return encoded;
        }
        if (truncatableField != null) {
            JsonElement el = ev.get(truncatableField);
            if ((el != null) && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String original = el.getAsString();
                ev.addProperty("truncated", true);
                int limit = Math.min(original.length(), EVENT_TEXT_PREVIEW_MAX);
                while (limit > 0) {
                    limit /= 2;
                    ev.addProperty(truncatableField, JsonUtil.truncate(original, limit));
                    encoded = JsonUtil.GSON.toJson(ev);
                    if (encoded.length() <= REPORT_MAX_LENGTH) {
                        return encoded;
                    }
                }
                ev.add(truncatableField, JsonNull.INSTANCE);
                encoded = JsonUtil.GSON.toJson(ev);
                if (encoded.length() <= REPORT_MAX_LENGTH) {
                    return encoded;
                }
            }
        }
        JsonObject minimal = new JsonObject();
        for (String key : new String[] { "event", "taskId", "kind", "sessionId", "confirmId" }) {
            if (ev.has(key)) {
                minimal.add(key, ev.get(key));
            }
        }
        minimal.addProperty("truncated", true);
        return JsonUtil.GSON.toJson(minimal);
    }
}
