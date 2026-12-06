package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Virtual-thread asynchronous task scheduler with bounded history, per-session cancellation
 * (supporting Emergency Stop controls), and cooperative human-in-the-loop confirmation waits.
 */
final class TaskManager implements AutoCloseable {

    static final int MAX_CONCURRENT_TASKS = 16;
    static final int MAX_RESULT_HISTORY = 64;

    record TaskOutcome(String resultJson, boolean cancelled) {
    }

    @FunctionalInterface
    interface TaskBody {
        TaskOutcome run(String taskId, CancellationToken cancel) throws Exception;
    }

    private static final class ActiveTask {
        final String taskId_;
        final String kind_;
        final String sessionId_;
        final long startedAt_;
        final CancellationToken cancel_;

        ActiveTask(String taskId, String kind, String sessionId, long startedAt, CancellationToken cancel) {
            taskId_ = taskId;
            kind_ = kind;
            sessionId_ = sessionId;
            startedAt_ = startedAt;
            cancel_ = cancel;
        }
    }

    private record TaskRecord(
            String taskId,
            String kind,
            String sessionId,
            String status,
            long startedAt,
            long finishedAt,
            String resultJson) {

        static TaskRecord running(ActiveTask task) {
            return new TaskRecord(task.taskId_, task.kind_, task.sessionId_, "running",
                    task.startedAt_, 0L, null);
        }

        static TaskRecord terminal(ActiveTask task, String status, long finishedAt, String payload) {
            return new TaskRecord(task.taskId_, task.kind_, task.sessionId_, status,
                    task.startedAt_, finishedAt, payload);
        }

        JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("taskId", taskId);
            obj.addProperty("kind", kind);
            obj.addProperty("sessionId", sessionId);
            obj.addProperty("status", status);
            obj.addProperty("startedAt", startedAt);
            if (finishedAt > 0L) {
                obj.addProperty("finishedAt", finishedAt);
            }
            return obj;
        }
    }

    private record PendingConfirm(String sessionId, CompletableFuture<Boolean> future) {
    }

    private final EventDispatcher dispatcher_;
    private final Object stateLock_ = new Object();
    private final ExecutorService executor_ = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("webauto-worker-", 0).factory());
    private final Map<String, ActiveTask> activeTasks_ = new LinkedHashMap<>();
    private final Map<String, TaskRecord> history_ = new LinkedHashMap<>(MAX_RESULT_HISTORY, 0.75f, false) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, TaskRecord> eldest) {
            return size() > MAX_RESULT_HISTORY;
        }
    };
    private final ConcurrentHashMap<String, PendingConfirm> pendingConfirmations_ = new ConcurrentHashMap<>();
    private final AtomicLong nextConfirmId_ = new AtomicLong(1L);

    private long nextTaskId_ = 1L;
    private boolean closed_;
    private volatile String latestResult_;

    TaskManager(EventDispatcher dispatcher) {
        dispatcher_ = dispatcher;
    }

    String submit(String kind, String sessionId, TaskBody body) {
        synchronized (stateLock_) {
            if (closed_ || (activeTasks_.size() >= MAX_CONCURRENT_TASKS)) {
                return null;
            }
            String taskId = "task-" + (nextTaskId_++);
            long startedAt = System.currentTimeMillis();
            ActiveTask task = new ActiveTask(taskId, kind, sessionId, startedAt, new CancellationToken());
            activeTasks_.put(taskId, task);
            history_.put(taskId, TaskRecord.running(task));
            try {
                executor_.execute(() -> runTask(task, body));
                return task.taskId_;
            } catch (RejectedExecutionException ex) {
                activeTasks_.remove(task.taskId_);
                history_.remove(task.taskId_);
                return null;
            }
        }
    }

    private void runTask(ActiveTask task, TaskBody body) {
        dispatcher_.emitStarted(task.taskId_, task.kind_, task.sessionId_);
        try {
            if (task.cancel_.isCancelled()) {
                String cancelJson = dispatcher_.buildErrorJson(task.taskId_, task.kind_,
                        new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled")), true);
                recordAndEmitCancelled(task, cancelJson);
                return;
            }
            TaskOutcome outcome = body.run(task.taskId_, task.cancel_);
            String payload = (outcome == null) ? "{}" : outcome.resultJson();
            boolean cancelled = ((outcome != null) && outcome.cancelled()) || task.cancel_.isCancelled();
            if (cancelled) {
                recordAndEmitCancelled(task, payload);
            } else {
                long finishedAt = System.currentTimeMillis();
                synchronized (stateLock_) {
                    history_.put(task.taskId_, TaskRecord.terminal(task, "done", finishedAt, payload));
                    latestResult_ = payload;
                }
                dispatcher_.emitDone(task.taskId_, task.kind_, task.sessionId_, payload);
            }
        } catch (Throwable ex) {
            boolean cancelled = task.cancel_.isCancelled()
                    || ((ex instanceof WebAutoException wae) && "cancelled".equals(wae.code()));
            String errorJson = dispatcher_.buildErrorJson(task.taskId_, task.kind_, ex, cancelled);
            if (cancelled) {
                recordAndEmitCancelled(task, errorJson);
            } else {
                long finishedAt = System.currentTimeMillis();
                synchronized (stateLock_) {
                    history_.put(task.taskId_, TaskRecord.terminal(task, "error", finishedAt, errorJson));
                    latestResult_ = errorJson;
                }
                dispatcher_.emitError(task.taskId_, task.kind_, task.sessionId_, ex, errorJson);
            }
        } finally {
            synchronized (stateLock_) {
                activeTasks_.remove(task.taskId_);
            }
        }
    }

    private void recordAndEmitCancelled(ActiveTask task, String payloadJson) {
        long finishedAt = System.currentTimeMillis();
        synchronized (stateLock_) {
            history_.put(task.taskId_, TaskRecord.terminal(task, "cancelled", finishedAt, payloadJson));
            latestResult_ = payloadJson;
        }
        dispatcher_.emitCancelled(task.taskId_, task.kind_, task.sessionId_, payloadJson);
    }

    boolean awaitConfirmation(
            String taskId,
            String sessionId,
            String action,
            String target,
            String detail,
            long timeoutMs,
            CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        String confirmId = "confirm-" + nextConfirmId_.getAndIncrement();
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        PendingConfirm entry = new PendingConfirm(sessionId, future);
        pendingConfirmations_.put(confirmId, entry);
        dispatcher_.emitConfirmRequired(confirmId, taskId, sessionId, action, target, detail);

        long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : 120_000L;
        CancellationToken.Handle cancelHook = token.onCancel(() -> future.complete(Boolean.FALSE));
        try {
            Boolean approved = future.get(effectiveTimeout, TimeUnit.MILLISECONDS);
            token.checkCancelled();
            return Boolean.TRUE.equals(approved);
        } catch (TimeoutException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            token.cancel();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            return false;
        } finally {
            cancelHook.close();
            pendingConfirmations_.remove(confirmId, entry);
        }
    }

    boolean resolveConfirmation(String confirmId, boolean approved) {
        if ((confirmId == null) || confirmId.isBlank()) {
            return false;
        }
        PendingConfirm entry = pendingConfirmations_.remove(confirmId);
        if (entry == null) {
            return false;
        }
        entry.future().complete(Boolean.valueOf(approved));
        return true;
    }

    boolean isIdle() {
        synchronized (stateLock_) {
            return activeTasks_.isEmpty();
        }
    }

    int activeCount() {
        synchronized (stateLock_) {
            return activeTasks_.size();
        }
    }

    JsonArray activeTasksJsonArray() {
        JsonArray arr = new JsonArray();
        synchronized (stateLock_) {
            for (ActiveTask task : activeTasks_.values()) {
                TaskRecord rec = history_.get(task.taskId_);
                if (rec != null) {
                    arr.add(rec.toJsonObject());
                }
            }
        }
        return arr;
    }

    String listJson() {
        JsonArray arr = new JsonArray();
        synchronized (stateLock_) {
            for (TaskRecord rec : history_.values()) {
                arr.add(rec.toJsonObject());
            }
        }
        return JsonUtil.GSON.toJson(arr);
    }

    String statusJson(String taskId) {
        if ((taskId == null) || taskId.isBlank()) {
            return null;
        }
        synchronized (stateLock_) {
            TaskRecord rec = history_.get(taskId);
            return (rec == null) ? null : JsonUtil.GSON.toJson(rec.toJsonObject());
        }
    }

    String resultJson(String taskId) {
        if ((taskId == null) || taskId.isBlank()) {
            return null;
        }
        synchronized (stateLock_) {
            TaskRecord rec = history_.get(taskId);
            return (rec == null) ? null : rec.resultJson();
        }
    }

    String latestResult() {
        return latestResult_;
    }

    boolean cancel(String taskId) {
        if ((taskId == null) || taskId.isBlank()) {
            return false;
        }
        ActiveTask task;
        synchronized (stateLock_) {
            task = activeTasks_.get(taskId);
        }
        if (task == null) {
            return false;
        }
        task.cancel_.cancel();
        return true;
    }

    int cancelSession(String sessionId) {
        if ((sessionId == null) || sessionId.isBlank()) {
            return 0;
        }
        String trimmed = sessionId.trim();
        List<ActiveTask> matching = new ArrayList<>();
        synchronized (stateLock_) {
            for (ActiveTask task : activeTasks_.values()) {
                if (trimmed.equals(task.sessionId_)) {
                    matching.add(task);
                }
            }
        }
        for (ActiveTask task : matching) {
            task.cancel_.cancel();
        }
        for (Map.Entry<String, PendingConfirm> entry : pendingConfirmations_.entrySet()) {
            PendingConfirm confirm = entry.getValue();
            if (trimmed.equals(confirm.sessionId())) {
                if (pendingConfirmations_.remove(entry.getKey(), confirm)) {
                    confirm.future().complete(Boolean.FALSE);
                }
            }
        }
        return matching.size();
    }

    int cancelAll() {
        List<ActiveTask> snapshot;
        synchronized (stateLock_) {
            snapshot = new ArrayList<>(activeTasks_.values());
        }
        for (ActiveTask task : snapshot) {
            task.cancel_.cancel();
        }
        failAllPendingConfirmations();
        return snapshot.size();
    }

    @Override
    public void close() {
        List<ActiveTask> snapshot;
        synchronized (stateLock_) {
            if (closed_) {
                return;
            }
            closed_ = true;
            snapshot = new ArrayList<>(activeTasks_.values());
        }
        for (ActiveTask task : snapshot) {
            task.cancel_.cancel();
        }
        failAllPendingConfirmations();
        executor_.shutdownNow();
        try {
            executor_.awaitTermination(2L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void failAllPendingConfirmations() {
        for (Map.Entry<String, PendingConfirm> entry : pendingConfirmations_.entrySet()) {
            entry.getValue().future().complete(Boolean.FALSE);
        }
        pendingConfirmations_.clear();
    }
}
