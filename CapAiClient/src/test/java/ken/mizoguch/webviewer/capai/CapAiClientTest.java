package ken.mizoguch.webviewer.capai;

import ken.mizoguch.webviewer.capai.common.LinkBoxClientPlugin;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class CapAiClientTest {

    @Test
    public void smokeInstantiationJsApiAndClose() {
        CapAiClient plugin = new CapAiClient();
        try {
            assertEquals("capaiclient", plugin.functionName());
            Object api = plugin.jsApi();
            assertNotNull(api);
            assertNotSame(plugin, api);
            assertNotNull(plugin.status());

            LinkBoxClientPlugin.InstanceJsApi box1 = plugin.create("box1");
            LinkBoxClientPlugin.InstanceJsApi box2 = plugin.create("box2");
            assertNotNull(box1);
            assertNotNull(box2);
            assertNotSame(box1, box2);
            assertEquals("[\"box1\",\"box2\"]", plugin.list());
            assertTrue(plugin.remove("box1"));
            assertEquals("[\"box2\"]", plugin.list());
        } finally {
            plugin.close();
        }
        assertEquals("[]", plugin.list());
    }
}
