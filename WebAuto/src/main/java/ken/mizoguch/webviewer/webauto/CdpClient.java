package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Pure JDK 21 {@link WebSocket} JSON-RPC 2.0 client for the Chrome DevTools Protocol (CDP),
 * handling multi-frame text reassembly, serialized sends, request-ID correlation, timeouts,
 * cooperative cancellation, and asynchronous ordered event dispatch.
 */
final class CdpClient implements AutoCloseable {

    static final int MAX_MESSAGE_CHARS = 32 * 1024 * 1024;
    private static final int MAX_RETAINED_BUFFER_CHARS = 65_536;

    private final URI wsUri_;
    private final HttpClient httpClient_;
    private final WebSocket webSocket_;
    private final Object sendLock_ = new Object();
    private final AtomicInteger nextId_ = new AtomicInteger(1);
    private final AtomicBoolean closed_ = new AtomicBoolean(false);
    private final ConcurrentHashMap<Integer, CompletableFuture<JsonObject>> pending_ = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<Consumer<JsonObject>>> eventListeners_ = new ConcurrentHashMap<>();
    private final ExecutorService eventExecutor_;

    private CdpClient(URI wsUri, HttpClient httpClient, WebSocket webSocket) {
        wsUri_ = wsUri;
        httpClient_ = httpClient;
        webSocket_ = webSocket;
        eventExecutor_ = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "webauto-cdp-events");
            t.setDaemon(true);
            return t;
        });
    }

    static CdpClient connect(URI wsUri, long timeoutMs, CancellationToken cancel) {
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;

        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(effectiveTimeout, 15_000L)));
        if (WebAutoPolicy.isLoopbackHost(WebAutoPolicy.normalizeHostForLookup(wsUri.getHost()))) {
            clientBuilder.proxy(HttpClient.Builder.NO_PROXY);
        }
        HttpClient httpClient = clientBuilder.build();

        AtomicReference<CdpClient> clientRef = new AtomicReference<>();
        AtomicBoolean abortedBeforeAttach = new AtomicBoolean(false);
        StringBuilder[] frameBufferHolder = new StringBuilder[] { new StringBuilder() };

        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket webSocket) {
                // Defer request(1) until clientRef publishes CdpClient so no frames arrive early.
            }

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                StringBuilder frameBuffer = frameBufferHolder[0];
                if ((frameBuffer.length() + data.length()) > MAX_MESSAGE_CHARS) {
                    frameBuffer.setLength(0);
                    if (frameBuffer.capacity() > MAX_RETAINED_BUFFER_CHARS) {
                        frameBufferHolder[0] = new StringBuilder();
                    }
                    CdpClient owner = clientRef.get();
                    if (owner != null) {
                        owner.failAllPending(new WebAutoException("cdp",
                                WebAutoI18n.get("webauto.cdp.messageTooLarge", MAX_MESSAGE_CHARS)));
                    }
                    webSocket.abort();
                    return null;
                }
                frameBuffer.append(data);
                if (last) {
                    String payload = frameBuffer.toString();
                    frameBuffer.setLength(0);
                    if (frameBuffer.capacity() > MAX_RETAINED_BUFFER_CHARS) {
                        frameBufferHolder[0] = new StringBuilder();
                    }
                    CdpClient owner = clientRef.get();
                    if (owner != null) {
                        owner.handleIncomingMessage(payload);
                    }
                }
                webSocket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                CdpClient owner = clientRef.get();
                if (owner != null) {
                    owner.handleDisconnected();
                }
                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                CdpClient owner = clientRef.get();
                if (owner != null) {
                    owner.failAllPending(new WebAutoException("cdp",
                            (error != null) ? error.getMessage() : WebAutoI18n.get("webauto.cdp.connectionClosed"),
                            error));
                    owner.handleDisconnected();
                }
            }

            @Override
            public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
                byte[] copyBytes = new byte[message.remaining()];
                message.get(copyBytes);
                ByteBuffer copy = ByteBuffer.wrap(copyBytes);
                CdpClient owner = clientRef.get();
                if ((owner != null) && !owner.closed_.get()) {
                    try {
                        owner.eventExecutor_.execute(() -> {
                            try {
                                if (!owner.closed_.get()) {
                                    synchronized (owner.sendLock_) {
                                        if (!owner.closed_.get()) {
                                            webSocket.sendPong(copy).get(2000L, TimeUnit.MILLISECONDS);
                                        }
                                    }
                                }
                            } catch (Exception ignored) {
                            } finally {
                                if (!owner.closed_.get()) {
                                    webSocket.request(1);
                                }
                            }
                        });
                        return null;
                    } catch (RejectedExecutionException ignored) {
                    }
                }
                webSocket.request(1);
                return null;
            }
        };

        CompletableFuture<WebSocket> connectFuture = httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(effectiveTimeout, 15_000L)))
                .buildAsync(wsUri, listener);
        connectFuture.whenComplete((ws, err) -> {
            if ((ws != null) && abortedBeforeAttach.get()) {
                try {
                    ws.abort();
                } catch (RuntimeException ignored) {
                }
            }
        });
        CancellationToken.Handle cancelHook = token.onCancel(() -> connectFuture.cancel(true));
        try {
            WebSocket ws = connectFuture.get(effectiveTimeout, TimeUnit.MILLISECONDS);
            CdpClient client = new CdpClient(wsUri, httpClient, ws);
            clientRef.set(client);
            ws.request(1);
            return client;
        } catch (TimeoutException ex) {
            abortedBeforeAttach.set(true);
            connectFuture.cancel(true);
            abortCompletedSocketQuietly(connectFuture);
            httpClient.close();
            throw new WebAutoException("timeout", WebAutoI18n.get("webauto.error.timeout", effectiveTimeout), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            abortedBeforeAttach.set(true);
            connectFuture.cancel(true);
            abortCompletedSocketQuietly(connectFuture);
            httpClient.close();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            abortedBeforeAttach.set(true);
            abortCompletedSocketQuietly(connectFuture);
            httpClient.close();
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            abortedBeforeAttach.set(true);
            abortCompletedSocketQuietly(connectFuture);
            httpClient.close();
            Throwable cause = ex.getCause();
            throw new WebAutoException("cdp",
                    (cause != null) ? cause.getMessage() : WebAutoI18n.get("webauto.cdp.connectionClosed"),
                    cause);
        } finally {
            cancelHook.close();
        }
    }

    private static void abortCompletedSocketQuietly(CompletableFuture<WebSocket> future) {
        if (future.isDone() && !future.isCancelled() && !future.isCompletedExceptionally()) {
            try {
                WebSocket ws = future.getNow(null);
                if (ws != null) {
                    ws.abort();
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    URI wsUri() {
        return wsUri_;
    }

    boolean isOpen() {
        return !closed_.get();
    }

    JsonObject sendCommand(String method, JsonObject params, long timeoutMs, CancellationToken cancel) {
        if (closed_.get()) {
            throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.connectionClosed"));
        }
        CancellationToken token = (cancel != null) ? cancel : CancellationToken.NONE;
        token.checkCancelled();
        long effectiveTimeout = (timeoutMs > 0L) ? timeoutMs : WebAutoPolicy.DEFAULT_TIMEOUT_MS;

        int id = nextId_.getAndIncrement();
        JsonObject req = new JsonObject();
        req.addProperty("id", id);
        req.addProperty("method", method);
        if (params != null) {
            req.add("params", params);
        }
        String payload = JsonUtil.GSON_COMPACT.toJson(req);

        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending_.put(id, future);
        CancellationToken.Handle cancelHook = token.onCancel(() -> future.cancel(true));
        boolean sendInterruptedOrFailed = false;
        try {
            synchronized (sendLock_) {
                if (closed_.get()) {
                    throw new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.connectionClosed"));
                }
                try {
                    webSocket_.sendText(payload, true).get(Math.min(effectiveTimeout, 10_000L), TimeUnit.MILLISECONDS);
                } catch (TimeoutException | InterruptedException | java.util.concurrent.CancellationException ex) {
                    sendInterruptedOrFailed = true;
                    throw ex;
                } catch (ExecutionException ex) {
                    sendInterruptedOrFailed = true;
                    throw ex;
                }
            }
            return future.get(effectiveTimeout, TimeUnit.MILLISECONDS);
        } catch (WebAutoException ex) {
            throw ex;
        } catch (TimeoutException ex) {
            if (sendInterruptedOrFailed) {
                close();
            }
            throw new WebAutoException("timeout", WebAutoI18n.get("webauto.error.timeout", effectiveTimeout), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (sendInterruptedOrFailed) {
                close();
            }
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (java.util.concurrent.CancellationException ex) {
            if (sendInterruptedOrFailed) {
                close();
            }
            throw new WebAutoException("cancelled", WebAutoI18n.get("webauto.error.cancelled"), ex);
        } catch (ExecutionException ex) {
            if (sendInterruptedOrFailed) {
                close();
            }
            Throwable cause = ex.getCause();
            if (cause instanceof WebAutoException wae) {
                throw wae;
            }
            throw new WebAutoException("cdp",
                    (cause != null) ? cause.getMessage() : WebAutoI18n.get("webauto.cdp.connectionClosed"),
                    cause);
        } finally {
            cancelHook.close();
            pending_.remove(id, future);
        }
    }

    CancellationToken.Handle addEventListener(String method, Consumer<JsonObject> listener) {
        if ((method == null) || (listener == null)) {
            return () -> {
            };
        }
        List<Consumer<JsonObject>> list = eventListeners_.computeIfAbsent(method, k -> new CopyOnWriteArrayList<>());
        list.add(listener);
        return () -> list.remove(listener);
    }

    private void handleIncomingMessage(String jsonText) {
        try {
            JsonObject msg = JsonUtil.tryParseObject(jsonText);
            if (msg == null) {
                return;
            }
            JsonElement idEl = msg.get("id");
            if ((idEl != null) && idEl.isJsonPrimitive() && idEl.getAsJsonPrimitive().isNumber()) {
                int id;
                try {
                    id = idEl.getAsInt();
                } catch (NumberFormatException ex) {
                    return;
                }
                CompletableFuture<JsonObject> future = pending_.remove(id);
                if (future != null) {
                    JsonObject err = JsonUtil.optObject(msg, "error");
                    if (err != null) {
                        int code = JsonUtil.optInt(err, "code", -1);
                        String errMsg = JsonUtil.optString(err, "message", "");
                        future.completeExceptionally(
                                new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.rpcError", code, errMsg)));
                    } else {
                        JsonObject result = JsonUtil.optObject(msg, "result");
                        future.complete((result != null) ? result : new JsonObject());
                    }
                }
                return;
            }
            String method = JsonUtil.optString(msg, "method");
            if (method != null) {
                List<Consumer<JsonObject>> listeners = eventListeners_.get(method);
                if ((listeners != null) && !listeners.isEmpty()) {
                    JsonObject params = JsonUtil.optObject(msg, "params");
                    JsonObject safeParams = (params != null) ? params : new JsonObject();
                    try {
                        eventExecutor_.execute(() -> {
                            for (Consumer<JsonObject> listener : listeners) {
                                try {
                                    listener.accept(safeParams);
                                } catch (RuntimeException ignored) {
                                }
                            }
                        });
                    } catch (RejectedExecutionException ignored) {
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void handleDisconnected() {
        closed_.set(true);
        failAllPending(new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.connectionClosed")));
    }

    private void failAllPending(Throwable ex) {
        for (Map.Entry<Integer, CompletableFuture<JsonObject>> entry : pending_.entrySet()) {
            entry.getValue().completeExceptionally(ex);
        }
        pending_.clear();
    }

    @Override
    public void close() {
        if (!closed_.compareAndSet(false, true)) {
            return;
        }
        failAllPending(new WebAutoException("cdp", WebAutoI18n.get("webauto.cdp.connectionClosed")));
        eventListeners_.clear();
        eventExecutor_.shutdownNow();
        try {
            synchronized (sendLock_) {
                webSocket_.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
            }
        } catch (RuntimeException ignored) {
        }
        try {
            webSocket_.abort();
        } catch (RuntimeException ignored) {
        }
        httpClient_.close();
    }
}
