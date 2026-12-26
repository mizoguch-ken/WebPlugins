package ken.mizoguch.webviewer.plugin.kit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.concurrent.Worker;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * Thread-safe registry managing named child plug-in instances created from a root plug-in.
 *
 * <p>Propagates host lifecycle events ({@link #initialize(WebViewerPlugin)},
 * {@link #state(Worker.State)}, {@link #closeAll()}) to active child instances while keeping
 * existing default plug-in instances independent.
 *
 * @param <T> child plug-in type implementing {@link WebViewerPlugin}
 * @author mizoguch-ken
 */
public final class InstanceRegistry<T extends WebViewerPlugin> {

    /**
     * Maximum number of managed child instances per root plug-in.
     */
    public static final int MAX_INSTANCES = 64;

    /**
     * Maximum normalized instance ID length in characters.
     */
    public static final int MAX_ID_LENGTH = 128;

    private final WebViewerPlugin owner_;
    private final String autoPrefix_;
    private final Function<String, T> factory_;
    private final Consumer<String> errorReporter_;
    private final int maxInstances_;
    private final Object lock_ = new Object();
    private final Map<String, T> instances_ = new LinkedHashMap<>();

    private long autoSequence_;
    private WebViewerPlugin host_;
    private Worker.State state_;

    /**
     * Creates a registry capped at {@link #MAX_INSTANCES} entries.
     *
     * @param owner root plug-in owning this registry
     * @param autoPrefix prefix used when generating IDs for {@link #create()}
     * @param factory factory constructing a child instance for a validated ID
     * @param errorReporter optional consumer notified of validation or limit errors
     */
    public InstanceRegistry(WebViewerPlugin owner, String autoPrefix,
            Function<String, T> factory, Consumer<String> errorReporter) {
        this(owner, autoPrefix, factory, errorReporter, MAX_INSTANCES);
    }

    /**
     * Creates a registry with a custom instance capacity.
     *
     * @param owner root plug-in owning this registry
     * @param autoPrefix prefix used when generating IDs for {@link #create()}
     * @param factory factory constructing a child instance for a validated ID
     * @param errorReporter optional consumer notified of validation or limit errors
     * @param maxInstances maximum active child count (must be positive)
     */
    public InstanceRegistry(WebViewerPlugin owner, String autoPrefix,
            Function<String, T> factory, Consumer<String> errorReporter, int maxInstances) {
        owner_ = Objects.requireNonNull(owner, "owner");
        autoPrefix_ = ((autoPrefix == null) || autoPrefix.isBlank()) ? "instance-" : autoPrefix;
        factory_ = Objects.requireNonNull(factory, "factory");
        errorReporter_ = errorReporter;
        if (maxInstances <= 0) {
            throw new IllegalArgumentException("maxInstances must be positive: " + maxInstances);
        }
        maxInstances_ = maxInstances;
    }

    /**
     * Trims and validates a caller-supplied instance ID.
     *
     * @param id candidate identifier
     * @return normalized ID, or {@code null} if null, blank, over {@value #MAX_ID_LENGTH} chars,
     *         or containing ASCII control characters
     */
    public static String normalizeId(String id) {
        if (id == null) {
            return null;
        }
        String trimmed = id.trim();
        int len = trimmed.length();
        if ((len == 0) || (len > MAX_ID_LENGTH)) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            if ((c < 0x20) || (c == 0x7F)) {
                return null;
            }
        }
        return trimmed;
    }

    /**
     * Creates and registers a new child instance with an automatically generated unique ID.
     *
     * <p>If the factory or child lifecycle propagation ({@code initialize} / {@code state}) throws,
     * any partially initialized child is closed, nothing is registered, and the exception
     * propagates to the caller.
     *
     * @return created child instance, or {@code null} when the instance limit is exceeded or factory returns {@code null}
     */
    public T create() {
        T created = null;
        boolean limitExceeded = false;
        synchronized (lock_) {
            if (instances_.size() >= maxInstances_) {
                limitExceeded = true;
            } else {
                String candidate;
                do {
                    autoSequence_++;
                    candidate = autoPrefix_ + autoSequence_;
                } while (instances_.containsKey(candidate));
                created = createNewLocked(candidate);
            }
        }
        if (limitExceeded) {
            reportError(PluginI18n.kit(owner_, "kit.instance.limitExceeded", maxInstances_));
            return null;
        }
        return created;
    }

    /**
     * Returns an existing child instance for {@code id}, or creates and registers a new one.
     *
     * <p>If the factory or child lifecycle propagation ({@code initialize} / {@code state}) throws,
     * any partially initialized child is closed, nothing is registered, and the exception
     * propagates to the caller.
     *
     * @param id instance identifier
     * @return existing or newly created child instance, or {@code null} on invalid ID, limit overflow, or {@code null} factory result
     */
    public T create(String id) {
        String key = normalizeId(id);
        if (key == null) {
            reportError(PluginI18n.kit(owner_, "kit.instance.invalidId"));
            return null;
        }
        T created = null;
        boolean limitExceeded = false;
        synchronized (lock_) {
            T existing = instances_.get(key);
            if (existing != null) {
                return existing;
            }
            if (instances_.size() >= maxInstances_) {
                limitExceeded = true;
            } else {
                created = createNewLocked(key);
            }
        }
        if (limitExceeded) {
            reportError(PluginI18n.kit(owner_, "kit.instance.limitExceeded", maxInstances_));
            return null;
        }
        return created;
    }

    private T createNewLocked(String key) {
        T child = factory_.apply(key);
        if (child == null) {
            return null;
        }
        try {
            if (host_ != null) {
                child.initialize(host_);
            }
            if (state_ != null) {
                child.state(state_);
            }
        } catch (RuntimeException | Error ex) {
            safeClose(child);
            throw ex;
        }
        instances_.put(key, child);
        return child;
    }

    /**
     * Looks up a registered child instance by ID.
     *
     * @param id instance identifier
     * @return child instance, or {@code null} if invalid or not registered
     */
    public T get(String id) {
        String key = normalizeId(id);
        if (key == null) {
            return null;
        }
        synchronized (lock_) {
            return instances_.get(key);
        }
    }

    /**
     * Checks whether a child instance with {@code id} is currently registered.
     *
     * @param id instance identifier
     * @return {@code true} if registered
     */
    public boolean has(String id) {
        String key = normalizeId(id);
        if (key == null) {
            return false;
        }
        synchronized (lock_) {
            return instances_.containsKey(key);
        }
    }

    /**
     * Returns an immutable snapshot of active child IDs in creation order.
     *
     * @return list of registered IDs
     */
    public List<String> listIds() {
        synchronized (lock_) {
            return List.copyOf(instances_.keySet());
        }
    }

    /**
     * Returns the number of registered child instances.
     *
     * @return active child count
     */
    public int size() {
        synchronized (lock_) {
            return instances_.size();
        }
    }

    /**
     * Unregisters and closes the child instance identified by {@code id}.
     *
     * @param id instance identifier
     * @return {@code true} if an instance was removed and closed
     */
    public boolean remove(String id) {
        String key = normalizeId(id);
        if (key == null) {
            return false;
        }
        T removed;
        synchronized (lock_) {
            removed = instances_.remove(key);
        }
        if (removed == null) {
            return false;
        }
        safeClose(removed);
        return true;
    }

    /**
     * Records the host reference and initializes all currently registered children.
     *
     * @param host host {@link WebViewerPlugin}
     */
    public void initialize(WebViewerPlugin host) {
        List<T> snapshot;
        synchronized (lock_) {
            host_ = host;
            snapshot = List.copyOf(instances_.values());
        }
        for (T child : snapshot) {
            child.initialize(host);
        }
    }

    /**
     * Records the page worker state and forwards it to all currently registered children.
     *
     * @param state JavaFX {@link Worker.State}
     */
    public void state(Worker.State state) {
        List<T> snapshot;
        synchronized (lock_) {
            state_ = state;
            snapshot = List.copyOf(instances_.values());
        }
        for (T child : snapshot) {
            child.state(state);
        }
    }

    /**
     * Clears the registry and closes all previously registered child instances.
     */
    public void closeAll() {
        List<T> toClose;
        synchronized (lock_) {
            if (instances_.isEmpty()) {
                return;
            }
            toClose = List.copyOf(instances_.values());
            instances_.clear();
        }
        for (T child : toClose) {
            safeClose(child);
        }
    }

    private void safeClose(T child) {
        try {
            child.close();
        } catch (RuntimeException ex) {
            owner_.writeStackTrace(owner_.functionName(), ex);
        }
    }

    private void reportError(String message) {
        if (errorReporter_ != null) {
            errorReporter_.accept(message);
        }
    }
}
