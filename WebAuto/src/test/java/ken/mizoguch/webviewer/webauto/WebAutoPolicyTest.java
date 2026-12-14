package ken.mizoguch.webviewer.webauto;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class WebAutoPolicyTest {

    @Test
    void navigationUrlEnforcesSchemesAllowlistAndBlocklist() {
        WebAutoPolicy policy = new WebAutoPolicy();

        assertDoesNotThrow(() -> policy.validateNavigationUrl("https://example.com/portal"));
        assertDoesNotThrow(() -> policy.validateNavigationUrl("http://127.0.0.1:8080/app"));
        assertDoesNotThrow(() -> policy.validateNavigationUrl("about:blank"));

        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl(null));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl(""));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("file:///C:/secret.txt"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("javascript:alert(1)"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("data:text/html,<h1>hi</h1>"));

        policy.updateFromJson("""
                {
                  "allowedSchemes": ["http", "https", "file"],
                  "allowedHosts": ["example.com", "*.trusted.local"],
                  "blockedHosts": ["evil.trusted.local", "blocked.example.com"]
                }
                """);

        assertDoesNotThrow(() -> policy.validateNavigationUrl("file:///C:/app/test.html"));
        assertDoesNotThrow(() -> policy.validateNavigationUrl("https://example.com/ok"));
        assertDoesNotThrow(() -> policy.validateNavigationUrl("https://portal.trusted.local/login"));

        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("https://sub.example.com/no"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("https://evil.trusted.local/bad"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("https://other.org/"));

        policy.reset();
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("file:///C:/app/test.html"));
        assertDoesNotThrow(() -> policy.validateNavigationUrl("https://other.org/"));
    }

    @Test
    void cdpUrlRestrictsRemoteEndpointsByDefault() {
        WebAutoPolicy policy = new WebAutoPolicy();

        assertDoesNotThrow(() -> policy.validateCdpUrl("http://127.0.0.1:9222"));
        assertDoesNotThrow(() -> policy.validateCdpUrl("ws://localhost:9222/devtools/page/1"));
        assertDoesNotThrow(() -> policy.validateCdpUrl("ws://[::1]:9222/devtools/page/2"));

        WebAutoException blocked = assertThrows(WebAutoException.class,
                () -> policy.validateCdpUrl("ws://192.168.1.25:9222/devtools/page/1"));
        assertEquals("policy", blocked.code());

        policy.updateFromJson("{\"allowRemoteCdp\": true}");
        assertDoesNotThrow(() -> policy.validateCdpUrl("ws://192.168.1.25:9222/devtools/page/1"));
    }

    @Test
    void resourceBoundsPasswordRedactionAndConfirmKeywordsWork() {
        WebAutoPolicy policy = new WebAutoPolicy();
        assertTrue(policy.redactPasswords());
        assertEquals(WebAutoPolicy.DEFAULT_MAX_SESSIONS, policy.maxSessions());

        policy.updateFromJson("""
                {
                  "redactPasswords": false,
                  "maxSessions": 999,
                  "maxWorkflowSteps": 999999,
                  "maxAgentSteps": 500,
                  "defaultTimeoutMs": 50,
                  "confirmKeywords": ["Delete", "承認"]
                }
                """);

        assertFalse(policy.redactPasswords());
        assertEquals(WebAutoPolicy.MAX_MAX_SESSIONS, policy.maxSessions());
        assertEquals(WebAutoPolicy.MAX_WORKFLOW_STEPS, policy.maxWorkflowSteps());
        assertEquals(WebAutoPolicy.MAX_AGENT_STEPS, policy.maxAgentSteps());
        assertEquals(WebAutoPolicy.MIN_TIMEOUT_MS, policy.defaultTimeoutMs());

        assertEquals("delete", policy.matchesConfirmKeyword("btn-delete-order"));
        assertEquals("承認", policy.matchesConfirmKeyword("Click button", "稟議を承認する"));
        assertEquals("承認", policy.matchesConfirmKeyword("\uFF1D承認する"));
        assertNull(policy.matchesConfirmKeyword("Search", "Open next page"));
        assertFalse(policy.allowCustomExecutable());

        assertThrows(WebAutoException.class,
                () -> policy.validateNavigationUrl("https://user:pass@example.com/"));
        assertThrows(WebAutoException.class,
                () -> policy.validateNavigationUrl("http://0177.0.0.1/admin"));
        assertThrows(WebAutoException.class,
                () -> policy.validateNavigationUrl("http://0x7f000001/"));
        assertThrows(WebAutoException.class,
                () -> policy.validateCdpUrl("ws://127.0.0.1:9222/#frag"));
        policy.updateFromJson("{\"allowedSchemes\":[\"http\",\"https\",\"file\"]}");
        assertThrows(WebAutoException.class,
                () -> policy.validateNavigationUrl("file://fileserver/share/x.html"));
        assertNotNull(policy.toJson());
    }

    @Test
    void loopbackSubdomainsAndAbnormalHostFormsFailClosed() {
        WebAutoPolicy policy = new WebAutoPolicy();

        assertFalse(WebAutoPolicy.isLoopbackHost("sub.localhost", host -> {
            throw new UnknownHostException(host);
        }));
        assertFalse(WebAutoPolicy.isLoopbackHost("sub.localhost", host -> new InetAddress[0]));
        assertTrue(WebAutoPolicy.isLoopbackHost("sub.localhost",
                host -> new InetAddress[] { InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }) }));
        assertTrue(WebAutoPolicy.isLoopbackHost("sub.localhost",
                host -> new InetAddress[] {
                    InetAddress.getByAddress(new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1 })
                }));
        assertFalse(WebAutoPolicy.isLoopbackHost("sub.localhost",
                host -> new InetAddress[] {
                    InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }),
                    InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, 1, 10 })
                }));
        assertFalse(WebAutoPolicy.isLoopbackHost("sub.localhost",
                host -> new InetAddress[] { InetAddress.getByAddress(new byte[] { 10, 0, 0, 1 }) }));

        assertFalse(WebAutoPolicy.isLoopbackHost("*.localhost"));
        assertFalse(WebAutoPolicy.isLoopbackHost("*.example.com"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://*.localhost:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://2130706433:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://127.1:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://0177.0.0.1:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://0x7f000001:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateCdpUrl("ws://999.0.0.1:9222/"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("http://2130706433/"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("http://127.1/"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("http://999.0.0.1/"));
        assertThrows(WebAutoException.class, () -> policy.validateNavigationUrl("https://*.example.com/"));
    }

    @Test
    void cookieDomainValidationStripsLeadingDotAndEnforcesHostPolicy() {
        WebAutoPolicy policy = new WebAutoPolicy();
        policy.updateFromJson("""
                {
                  "allowedHosts": ["example.com", "portal.example.org"],
                  "blockedHosts": ["evil.example.com"]
                }
                """);
        assertDoesNotThrow(() -> policy.validateCookieDomain(".example.com"));
        assertDoesNotThrow(() -> policy.validateCookieDomain("portal.example.org"));
        assertThrows(WebAutoException.class, () -> policy.validateCookieDomain(".evil.example.com"));
        assertThrows(WebAutoException.class, () -> policy.validateCookieDomain("other.net"));
        assertThrows(WebAutoException.class, () -> policy.validateCookieDomain(""));
        assertThrows(WebAutoException.class, () -> policy.validateCookieDomain("*"));
    }
}
