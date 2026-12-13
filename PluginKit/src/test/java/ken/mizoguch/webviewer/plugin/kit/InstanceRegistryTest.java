package ken.mizoguch.webviewer.plugin.kit;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceRegistryTest {

    private static final class StubHost implements WebViewerPlugin {

        private final List<String> traces_ = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "host";
        }

        @Override
        public void state(Worker.State state) {
        }

        @Override
        public void close() {
        }

        @Override
        public Stage stage() {
            return null;
        }

        @Override
        public List<Image> icons() {
            return List.of();
        }

        @Override
        public WebEngine webEngine() {
            return null;
        }

        @Override
        public Path webPath() {
            return null;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
            traces_.add(name + ":" + throwable.getMessage());
        }

        @Override
        public void write(String name, String msg, boolean err) {
        }
    }

    private static class DummyPlugin extends PluginSupport {

        private final String id_;
        private final boolean throwOnClose_;
        private boolean closed_;
        private final List<Worker.State> states_ = new ArrayList<>();
        private int initCount_;

        private DummyPlugin(String id, boolean throwOnClose) {
            id_ = id;
            throwOnClose_ = throwOnClose;
        }

        @Override
        public String functionName() {
            return "dummy[" + id_ + "]";
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
            super.initialize(webViewer);
            initCount_++;
        }

        @Override
        public void state(Worker.State state) {
            super.state(state);
            states_.add(state);
        }

        @Override
        public void close() {
            closed_ = true;
            super.close();
            if (throwOnClose_) {
                throw new RuntimeException("boom-" + id_);
            }
        }
    }

    private static PluginSupport rootOwner(WebViewerPlugin host) {
        PluginSupport owner = new PluginSupport() {
            @Override
            public String functionName() {
                return "dummy";
            }
        };
        owner.initialize(host);
        return owner;
    }

    @Test
    void normalizeIdValidatesLengthWhitespaceAndControlChars() {
        assertNull(InstanceRegistry.normalizeId(null));
        assertNull(InstanceRegistry.normalizeId(""));
        assertNull(InstanceRegistry.normalizeId("   \t  "));
        assertEquals("box1", InstanceRegistry.normalizeId("  box1 "));
        assertNull(InstanceRegistry.normalizeId("bad\nid"));
        assertNull(InstanceRegistry.normalizeId("bad\u0000id"));
        assertNull(InstanceRegistry.normalizeId("bad\u007Fid"));

        String maxLen = "x".repeat(InstanceRegistry.MAX_ID_LENGTH);
        assertEquals(maxLen, InstanceRegistry.normalizeId(maxLen));
        assertNull(InstanceRegistry.normalizeId("x".repeat(InstanceRegistry.MAX_ID_LENGTH + 1)));
    }

    @Test
    void createLookupAutoIdRemoveAndLifecycleForwardingWork() {
        StubHost host = new StubHost();
        PluginSupport owner = rootOwner(host);
        List<String> errors = new ArrayList<>();
        InstanceRegistry<DummyPlugin> registry = new InstanceRegistry<>(
                owner, "client-", id -> new DummyPlugin(id, false), errors::add);

        assertNull(registry.create(""));
        assertEquals(1, errors.size());

        DummyPlugin c1 = registry.create("client-1");
        assertNotNull(c1);
        assertSame(c1, registry.create("  client-1  "));
        assertTrue(registry.has("client-1"));
        assertSame(c1, registry.get("client-1"));

        // Auto ID skips already registered "client-1"
        DummyPlugin c2 = registry.create();
        assertNotNull(c2);
        assertEquals("dummy[client-2]", c2.functionName());
        assertEquals(List.of("client-1", "client-2"), registry.listIds());
        assertEquals(2, registry.size());

        // Forward lifecycle events to existing children
        registry.initialize(host);
        registry.state(Worker.State.SUCCEEDED);
        assertEquals(1, c1.initCount_);
        assertEquals(List.of(Worker.State.SUCCEEDED), c1.states_);

        // New children created after initialize/state inherit both immediately
        DummyPlugin c3 = registry.create("box3");
        assertNotNull(c3);
        assertSame(host, c3.webViewer());
        assertEquals(1, c3.initCount_);
        assertEquals(List.of(Worker.State.SUCCEEDED), c3.states_);

        assertFalse(registry.remove(null));
        assertFalse(registry.remove("missing"));
        assertTrue(registry.remove("client-1"));
        assertTrue(c1.closed_);
        assertFalse(registry.has("client-1"));
        assertFalse(registry.remove("client-1"));

        DummyPlugin recreated = registry.create("client-1");
        assertNotNull(recreated);
        assertNotSame(c1, recreated);
    }

    @Test
    void maxInstancesLimitAndCloseAllExceptionResilienceWork() {
        StubHost host = new StubHost();
        PluginSupport owner = rootOwner(host);
        List<String> errors = new ArrayList<>();
        InstanceRegistry<DummyPlugin> registry = new InstanceRegistry<>(
                owner, "dev-", id -> new DummyPlugin(id, "bad".equals(id)), errors::add, 2);

        DummyPlugin bad = registry.create("bad");
        DummyPlugin good = registry.create();
        assertNotNull(bad);
        assertNotNull(good);
        assertEquals(2, registry.size());

        assertNull(registry.create("third"));
        assertNull(registry.create());
        assertEquals(2, errors.size());

        registry.closeAll();
        assertTrue(bad.closed_);
        assertTrue(good.closed_);
        assertEquals(0, registry.size());
        assertEquals(List.of("dummy:boom-bad"), host.traces_);

        // Capacity recovers once cleared
        assertNotNull(registry.create("after"));
    }

    @Test
    void failedFactoryOrChildLifecycleClosesPartiallyInitializedChildAndDoesNotConsumeCapacity() {
        StubHost host = new StubHost();
        PluginSupport owner = rootOwner(host);
        List<DummyPlugin> created = new ArrayList<>();

        InstanceRegistry<DummyPlugin> factoryFailRegistry = new InstanceRegistry<>(
                owner, "err-", id -> {
                    throw new IllegalStateException("factory-boom-" + id);
                }, null, 1);
        IllegalStateException factoryEx = assertThrows(IllegalStateException.class,
                () -> factoryFailRegistry.create("bad"));
        assertEquals("factory-boom-bad", factoryEx.getMessage());
        assertThrows(IllegalStateException.class, factoryFailRegistry::create);
        assertEquals(0, factoryFailRegistry.size());
        assertFalse(factoryFailRegistry.has("bad"));

        InstanceRegistry<DummyPlugin> initFailRegistry = new InstanceRegistry<>(
                owner, "init-", id -> {
                    DummyPlugin child = new DummyPlugin(id, false) {
                        @Override
                        public void initialize(WebViewerPlugin webViewer) {
                            throw new IllegalStateException("init-boom");
                        }
                    };
                    created.add(child);
                    return child;
                }, null, 1);
        initFailRegistry.initialize(host);
        assertThrows(IllegalStateException.class, () -> initFailRegistry.create("c1"));
        assertEquals(1, created.size());
        assertTrue(created.get(0).closed_, "Partially initialized child must be closed on initialize failure");
        assertEquals(0, initFailRegistry.size());
        assertFalse(initFailRegistry.has("c1"));

        created.clear();
        InstanceRegistry<DummyPlugin> stateFailRegistry = new InstanceRegistry<>(
                owner, "state-", id -> {
                    DummyPlugin child = new DummyPlugin(id, false) {
                        @Override
                        public void state(Worker.State state) {
                            if ("fail".equals(id)) {
                                throw new IllegalStateException("state-boom");
                            }
                            super.state(state);
                        }
                    };
                    created.add(child);
                    return child;
                }, null, 1);
        stateFailRegistry.initialize(host);
        stateFailRegistry.state(Worker.State.SUCCEEDED);
        assertThrows(IllegalStateException.class, () -> stateFailRegistry.create("fail"));
        assertEquals(1, created.size());
        assertTrue(created.get(0).closed_, "Partially initialized child must be closed on state failure");
        assertEquals(0, stateFailRegistry.size());
        assertFalse(stateFailRegistry.has("fail"));
        // Capacity was not consumed by failed creation
        assertNotNull(stateFailRegistry.create("ok"));
        assertEquals(1, stateFailRegistry.size());
    }
}
