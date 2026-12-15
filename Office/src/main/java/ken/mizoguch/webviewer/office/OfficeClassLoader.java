package ken.mizoguch.webviewer.office;

import java.io.IOException;

/**
 * Ensures Apache POI and XMLBeans operations execute with the plug-in's {@link ClassLoader}
 * bound as the thread context class loader (TCCL).
 */
final class OfficeClassLoader {

    @FunctionalInterface
    interface IOSupplier<T> {
        T get() throws IOException;
    }

    @FunctionalInterface
    interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    private OfficeClassLoader() {
    }

    static <T> T runIO(IOSupplier<T> action) throws IOException {
        Thread current = Thread.currentThread();
        ClassLoader previous = current.getContextClassLoader();
        ClassLoader pluginLoader = Office.class.getClassLoader();
        if (previous == pluginLoader) {
            return action.get();
        }
        current.setContextClassLoader(pluginLoader);
        try {
            return action.get();
        } finally {
            current.setContextClassLoader(previous);
        }
    }

    static <T> T runWithPluginClassLoader(CheckedSupplier<T> action) throws Exception {
        Thread current = Thread.currentThread();
        ClassLoader previous = current.getContextClassLoader();
        ClassLoader pluginLoader = Office.class.getClassLoader();
        if (previous == pluginLoader) {
            return action.get();
        }
        current.setContextClassLoader(pluginLoader);
        try {
            return action.get();
        } finally {
            current.setContextClassLoader(previous);
        }
    }
}
