package ken.mizoguch.webviewer.capai;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class CapAiClient3Test {

    @Test
    public void smokeInstantiationJsApiAndClose() {
        CapAiClient3 plugin = new CapAiClient3();
        try {
            assertEquals("capaiclient3", plugin.functionName());
            Object api = plugin.jsApi();
            assertNotNull(api);
            assertNotSame(plugin, api);
            assertNotNull(plugin.status());
        } finally {
            plugin.close();
        }
    }
}
