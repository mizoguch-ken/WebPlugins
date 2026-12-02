package ken.mizoguch.webviewer.capai;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class CapAiClient2Test {

    @Test
    public void smokeInstantiationJsApiAndClose() {
        CapAiClient2 plugin = new CapAiClient2();
        try {
            assertEquals("capaiclient2", plugin.functionName());
            Object api = plugin.jsApi();
            assertNotNull(api);
            assertNotSame(plugin, api);
            assertNotNull(plugin.status());
        } finally {
            plugin.close();
        }
    }
}
