package ken.mizoguch.webviewer.capai;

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
        } finally {
            plugin.close();
        }
    }
}
