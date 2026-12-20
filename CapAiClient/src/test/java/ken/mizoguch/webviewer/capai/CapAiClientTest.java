package ken.mizoguch.webviewer.capai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

            JsonObject status = JsonParser.parseString(plugin.status()).getAsJsonObject();
            assertFalse(status.get("running").getAsBoolean());
            assertEquals(50001, status.get("connectPort").getAsInt());
            assertEquals(50099, status.get("adminPort").getAsInt());

            LinkBoxClientPlugin.InstanceJsApi box1 = plugin.create("box1");
            LinkBoxClientPlugin.InstanceJsApi box2 = plugin.create("box2");
            assertNotNull(box1);
            assertNotNull(box2);
            assertNotSame(box1, box2);
            assertTrue(box1.setLinkBoxClientPorts(51001, 51099));
            assertTrue(box2.setLinkBoxClientPorts(52001, 52099));
            assertEquals(51001, JsonParser.parseString(box1.status()).getAsJsonObject().get("connectPort").getAsInt());
            assertEquals(52001, JsonParser.parseString(box2.status()).getAsJsonObject().get("connectPort").getAsInt());
            assertEquals("[\"box1\",\"box2\"]", plugin.list());
            assertTrue(plugin.remove("box1"));
            assertEquals("[\"box2\"]", plugin.list());
        } finally {
            plugin.close();
        }
        assertEquals("[]", plugin.list());
    }
}
