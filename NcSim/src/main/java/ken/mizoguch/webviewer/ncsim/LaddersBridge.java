package ken.mizoguch.webviewer.ncsim;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

/**
 * Reflection-based bridge to DecoTofu's built-in {@code LaddersPlugin} ({@code window.ladders})
 * discovered at runtime through {@link WebViewerPlugin#findPlugin(String)}.
 *
 * <p>Requires zero compile-time dependency on DecoTofu. All calls fail safely when {@code ladders}
 * is absent or unavailable.
 *
 * @author mizoguch-ken
 */
public final class LaddersBridge {

    private static final class CachedMethods {
        final Class<?> targetClass;
        final Method getValue;
        final Method setValue;
        final Method isRunning;
        final Method connect;
        final Method run;
        final Method stop;
        final Method show;
        final Method hide;
        final Method isShowing;
        final Method snapshot;
        final Method snapshotFilter;
        final Method addresses;

        CachedMethods(Class<?> cls) {
            targetClass = cls;
            getValue = findMethod(cls, "getValue", String.class);
            setValue = findMethod(cls, "setValue", String.class, double.class);
            isRunning = findMethod(cls, "isRunning");
            connect = findMethod(cls, "connect");
            run = findMethod(cls, "run");
            stop = findMethod(cls, "stop");
            show = findMethod(cls, "show");
            hide = findMethod(cls, "hide");
            isShowing = findMethod(cls, "isShowing");
            snapshot = findMethod(cls, "snapshot");
            snapshotFilter = findMethod(cls, "snapshot", String.class);
            addresses = findMethod(cls, "addresses");
        }

        private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
            try {
                return cls.getMethod(name, params);
            } catch (NoSuchMethodException | SecurityException ex) {
                return null;
            }
        }
    }

    private record Resolved(Object target, CachedMethods methods) {
    }

    private final Supplier<WebViewerPlugin> pluginSupplier_;
    private volatile CachedMethods cache_;
    private volatile String lastError_ = "";

    public LaddersBridge(Supplier<WebViewerPlugin> pluginSupplier) {
        pluginSupplier_ = (pluginSupplier != null) ? pluginSupplier : () -> null;
    }

    private Resolved resolve() {
        WebViewerPlugin plugin;
        try {
            plugin = pluginSupplier_.get();
        } catch (RuntimeException ex) {
            lastError_ = safeMessage(ex);
            return null;
        }
        if (plugin == null) {
            return null;
        }
        Object target = null;
        try {
            target = plugin.jsApi();
        } catch (RuntimeException ignored) {
        }
        if (target == null) {
            target = plugin;
        }
        Class<?> cls = target.getClass();
        CachedMethods methods = cache_;
        if ((methods == null) || (methods.targetClass != cls)) {
            methods = new CachedMethods(cls);
            cache_ = methods;
        }
        return new Resolved(target, methods);
    }

    public static boolean isValidGlobalAddress(String address) {
        if (address == null) {
            return false;
        }
        String trimmed = address.trim();
        if (trimmed.isEmpty() || trimmed.startsWith(".")) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public String lastError() {
        return lastError_;
    }

    public boolean isAvailable() {
        Resolved r = resolve();
        return (r != null) && (r.methods.getValue != null) && (r.methods.setValue != null);
    }

    public boolean isRunning() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.isRunning == null)) {
            return false;
        }
        Object res = invoke(r.target, r.methods.isRunning);
        return Boolean.TRUE.equals(res);
    }

    public boolean isShowing() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.isShowing == null)) {
            return false;
        }
        Object res = invoke(r.target, r.methods.isShowing);
        return Boolean.TRUE.equals(res);
    }

    public boolean show() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.show == null)) {
            return false;
        }
        return invokeVoid(r.target, r.methods.show);
    }

    public boolean hide() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.hide == null)) {
            return false;
        }
        return invokeVoid(r.target, r.methods.hide);
    }

    public boolean start() {
        Resolved r = resolve();
        if (r == null) {
            return false;
        }
        if ((r.methods.isRunning != null) && Boolean.TRUE.equals(invoke(r.target, r.methods.isRunning))) {
            return true;
        }
        if (r.methods.connect != null) {
            Object connected = invoke(r.target, r.methods.connect);
            if (!Boolean.TRUE.equals(connected)) {
                return false;
            }
        }
        if (r.methods.run == null) {
            return false;
        }
        Object started = invoke(r.target, r.methods.run);
        return Boolean.TRUE.equals(started);
    }

    public boolean stop() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.stop == null)) {
            return false;
        }
        return invokeVoid(r.target, r.methods.stop);
    }

    public Double getValue(String address) {
        if (!isValidGlobalAddress(address)) {
            return null;
        }
        Resolved r = resolve();
        if ((r == null) || (r.methods.getValue == null)) {
            return null;
        }
        Object res = invoke(r.target, r.methods.getValue, address.trim());
        if (res instanceof Number n) {
            double v = n.doubleValue();
            return Double.isFinite(v) ? v : null;
        }
        return null;
    }

    public boolean setValue(String address, double value) {
        if (!isValidGlobalAddress(address) || !Double.isFinite(value)) {
            return false;
        }
        Resolved r = resolve();
        if ((r == null) || (r.methods.setValue == null)) {
            return false;
        }
        return invokeVoid(r.target, r.methods.setValue, address.trim(), value);
    }

    public String addressesJson() {
        Resolved r = resolve();
        if ((r == null) || (r.methods.addresses == null)) {
            return "[]";
        }
        Object res = invoke(r.target, r.methods.addresses);
        return (res instanceof String s) ? s : "[]";
    }

    public String snapshotJson(String filterJson) {
        Resolved r = resolve();
        if (r == null) {
            return "{}";
        }
        Object res;
        if ((filterJson != null) && !filterJson.isBlank() && (r.methods.snapshotFilter != null)) {
            res = invoke(r.target, r.methods.snapshotFilter, filterJson);
        } else if (r.methods.snapshot != null) {
            res = invoke(r.target, r.methods.snapshot);
        } else {
            return "{}";
        }
        return (res instanceof String s) ? s : "{}";
    }

    private Object invoke(Object target, Method method, Object... args) {
        try {
            lastError_ = "";
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            Throwable cause = (ex.getCause() != null) ? ex.getCause() : ex;
            lastError_ = safeMessage(cause);
            return null;
        } catch (IllegalAccessException | RuntimeException ex) {
            lastError_ = safeMessage(ex);
            return null;
        }
    }

    private boolean invokeVoid(Object target, Method method, Object... args) {
        try {
            lastError_ = "";
            method.invoke(target, args);
            return true;
        } catch (InvocationTargetException ex) {
            Throwable cause = (ex.getCause() != null) ? ex.getCause() : ex;
            lastError_ = safeMessage(cause);
            return false;
        } catch (IllegalAccessException | RuntimeException ex) {
            lastError_ = safeMessage(ex);
            return false;
        }
    }

    private static String safeMessage(Throwable ex) {
        String msg = ex.getMessage();
        return ((msg != null) && !msg.isBlank()) ? msg : ex.getClass().getSimpleName();
    }
}
