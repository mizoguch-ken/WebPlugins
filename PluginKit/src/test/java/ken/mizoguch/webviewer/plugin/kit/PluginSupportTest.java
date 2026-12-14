package ken.mizoguch.webviewer.plugin.kit;

import java.nio.file.Path;
import java.util.List;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * test of the name of a function of the page a plug-in has to execute
 *
 * @author mizoguch-ken
 */
public class PluginSupportTest {

    /* the constructor of the test, so the module of the kit gives no default one away */
    public PluginSupportTest() {
    }

    /**
     * a plug-in which only gives its name : the plug-in is not initialized, so nothing is
     * written in the console of the WebViewer when a name is refused
     */
    private static class Host extends PluginSupport {

        private String refused_;

        @Override
        public String functionName() {
            return "kit";
        }

        @Override
        public void write(String name, String msg, boolean err) {
            refused_ = name;
        }

        private String refused() {
            return refused_;
        }
    }

    @Test
    public void theNameOfTheFunctionIsGivenAsItIs() {
        Host host = new Host();

        assertEquals("onData", host.scriptFunction("onData"));
        assertEquals("page.onData", host.scriptFunction("page.onData"));
        assertEquals("$on1", host.scriptFunction("$on1"));
    }

    @Test
    public void noNameMeansNoNotification() {
        Host host = new Host();

        assertNull(host.scriptFunction(null));
        assertNull(host.refused(), "a page which wants no notification is not an error");
    }

    @Test
    public void aNameWhichCarriesAnOtherScriptIsRefused() {
        Host host = new Host();

        assertNull(host.scriptFunction(""));
        assertNull(host.scriptFunction("1onData"));
        assertNull(host.scriptFunction("on data"));
        assertNull(host.scriptFunction("onData();exit()"));
        assertNull(host.scriptFunction("onData\nexit()"));
        assertEquals("kit", host.refused());
    }

    @Test
    public void nullIconsFromViewerReturnsEmptyList() {
        Host host = new Host();
        host.initialize(new WebViewerPlugin() {
            @Override
            public void initialize(WebViewerPlugin webViewer) {
            }

            @Override
            public String functionName() {
                return "viewer";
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
                return null;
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
            }

            @Override
            public void write(String name, String msg, boolean err) {
            }
        });

        List<Image> icons = host.icons();
        assertNotNull(icons);
        assertTrue(icons.isEmpty());
    }

    @Test
    public void findPluginDelegatesWhenAttachedAndReturnsNullWhenDetached() {
        Host detachedHost = new Host();
        assertNull(detachedHost.findPlugin("peer"));

        HostRef detachedRef = new HostRef();
        assertNull(detachedRef.findPlugin("peer"));

        ServiceSupport<String> service = new ServiceSupport<>() {
            @Override
            public String functionName() {
                return "svc";
            }

            @Override
            protected javafx.concurrent.Task<String> createTask() {
                return null;
            }
        };
        assertNull(service.findPlugin("peer"));

        WebViewerPlugin peerPlugin = new Host() {
            @Override
            public String functionName() {
                return "peer";
            }
        };
        WebViewerPlugin viewer = new Host() {
            @Override
            public String functionName() {
                return "viewer";
            }

            @Override
            public WebViewerPlugin findPlugin(String functionName) {
                return "peer".equals(functionName) ? peerPlugin : null;
            }
        };

        Host attachedHost = new Host();
        attachedHost.initialize(viewer);
        assertSame(peerPlugin, attachedHost.findPlugin("peer"));
        assertNull(attachedHost.findPlugin("missing"));

        service.initialize(viewer);
        assertSame(peerPlugin, service.findPlugin("peer"));
        assertNull(service.findPlugin("missing"));

        HostRef attachedRef = new HostRef();
        attachedRef.setWebViewer(viewer);
        assertSame(peerPlugin, attachedRef.findPlugin("peer"));
        assertNull(attachedRef.findPlugin("missing"));
    }
}
