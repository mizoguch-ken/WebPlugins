package ken.mizoguch.webviewer.serial;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import ken.mizoguch.webviewer.plugin.kit.InstanceRegistry;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 * @author mizoguch-ken
 */
class SerialTest {

    @Test
    void aNameOfThePageIsUsedInItsFunction() {
        assertTrue(Serial.isScriptFunction("onData"));
        assertTrue(Serial.isScriptFunction("onDataAvail"));
        assertTrue(Serial.isScriptFunction("serial.onData"));
        assertTrue(Serial.isScriptFunction("_data$1"));
    }

    @Test
    void anOtherNameIsNotUsedInAFunction() {
        assertFalse(Serial.isScriptFunction(null));
        assertFalse(Serial.isScriptFunction(""));
        assertFalse(Serial.isScriptFunction("1data"));
        assertFalse(Serial.isScriptFunction("on data"));
        assertFalse(Serial.isScriptFunction("on-data"));
        assertFalse(Serial.isScriptFunction("alert(1)"));
        assertFalse(Serial.isScriptFunction("a;alert(1)"));
        assertFalse(Serial.isScriptFunction("onData;"));
        assertFalse(Serial.isScriptFunction("onData\nalert(1)"));
        assertFalse(Serial.isScriptFunction("onError."));
        // the end of the pattern is the end of the name, not the end of a line
        assertFalse(Serial.isScriptFunction("onData\n"));
        assertFalse(Serial.isScriptFunction("onData\r\n"));
    }

    private static ken.mizoguch.webviewer.plugin.WebViewerPlugin localHost() {
        return new ken.mizoguch.webviewer.plugin.WebViewerPlugin() {
            @Override
            public void initialize(ken.mizoguch.webviewer.plugin.WebViewerPlugin webViewer) {
            }

            @Override
            public String functionName() {
                return "host";
            }

            @Override
            public void state(javafx.concurrent.Worker.State state) {
            }

            @Override
            public void close() {
            }

            @Override
            public javafx.stage.Stage stage() {
                return null;
            }

            @Override
            public java.util.List<javafx.scene.image.Image> icons() {
                return java.util.List.of();
            }

            @Override
            public javafx.scene.web.WebEngine webEngine() {
                return null;
            }

            @Override
            public java.nio.file.Path webPath() {
                return null;
            }

            @Override
            public void writeStackTrace(String name, Throwable throwable) {
            }

            @Override
            public void write(String name, String msg, boolean err) {
            }
        };
    }

    @Test
    void closedPortOperationsAreSafeAndIdempotent() throws Exception {
        Serial serial = new Serial();
        serial.initialize(localHost());
        try {
            assertFalse(serial.isOwned());
            assertFalse(serial.isOpen());
            assertTrue(serial.getSerialPort() == null);
            assertTrue(serial.available() == null);
            assertTrue(serial.read() == null);
            assertNull(serial.readBytes(null));
            assertNull(serial.readHex(null));
            assertNull(serial.readString(null));
            assertNull(serial.readLine());
            serial.clear();
            assertFalse(serial.write("abc"));
            assertFalse(serial.writeLine("abc"));
            assertFalse(serial.writeBytes("[1,2]"));
            assertFalse(serial.writeHex("0102"));

            assertFalse(serial.open(null, 9600, 8, 1.0, "NONE"));
            assertFalse(serial.open("", 9600, 8, 1.0, "NONE"));
            assertFalse(serial.open("COM1", 9600, 8, 1.0, null));
            assertFalse(serial.open("COM1", 0, 8, 1.0, "NONE"));
            assertFalse(serial.open("COM1", 9600, 9, 1.0, "NONE"));
            assertFalse(serial.open("COM1", 9600, 8, 1.2, "NONE"));
            assertFalse(serial.open("COM1", 9600, 8, 3.0, "NONE"));
            assertFalse(serial.open("COM1", 9600, 8, 1.0, "BOGUS"));

            serial.close();
            serial.close();
            assertFalse(serial.isOwned());
            assertFalse(serial.isOpen());
        } finally {
            serial.close();
        }
        assertNull(serial.stage());
    }

    @Test
    void charsetNewlineBinaryHexAndLineRoundTripsWork() throws Exception {
        Serial serial = new Serial();
        serial.initialize(localHost());
        try {
            assertEquals("UTF-8", serial.getCharset());
            assertTrue(serial.setCharset("Shift_JIS"));
            assertEquals(Charset.forName("Shift_JIS").name(), serial.getCharset());
            assertFalse(serial.setCharset("NO_SUCH_CHARSET_XYZ"));
            assertEquals(Charset.forName("Shift_JIS").name(), serial.getCharset());
            assertTrue(serial.setCharset("UTF-8"));

            assertEquals("\n", serial.getNewLineCharacter());
            assertTrue(serial.setNewLineCharacter("\r\n"));
            assertEquals("\r\n", serial.getNewLineCharacter());
            assertFalse(serial.setNewLineCharacter(""));
            assertFalse(serial.setNewLineCharacter(null));
            assertEquals("\r\n", serial.getNewLineCharacter());

            LinkedBlockingQueue<Integer> rx = new LinkedBlockingQueue<>();
            ByteArrayOutputStream tx = new ByteArrayOutputStream();
            setField(serial, "data_", rx);
            setField(serial, "outputStream_", tx);

            assertTrue(serial.writeBytes("[0,15,255]"));
            assertArrayEquals(new byte[]{0x00, 0x0F, (byte) 0xFF}, tx.toByteArray());
            assertFalse(serial.writeBytes("[256]"));
            assertFalse(serial.writeBytes("[-1]"));
            assertFalse(serial.writeBytes("[1.5]"));
            assertFalse(serial.writeBytes("{\"a\":1}"));
            assertArrayEquals(new byte[]{0x00, 0x0F, (byte) 0xFF}, tx.toByteArray());

            tx.reset();
            assertTrue(serial.writeHex("0A 1b\r\nFF"));
            assertArrayEquals(new byte[]{0x0A, 0x1B, (byte) 0xFF}, tx.toByteArray());
            assertFalse(serial.writeHex("ABC"));
            assertFalse(serial.writeHex("ZZ"));
            assertFalse(serial.writeHex("   "));

            rx.add(0x0A);
            rx.add(0x80);
            rx.add(0xFF);
            assertEquals("[10,128]", serial.readBytes(2));
            assertEquals("FF", serial.readHex(null));
            assertEquals(0, serial.available());

            tx.reset();
            assertTrue(serial.setCharset("Shift_JIS"));
            assertTrue(serial.writeLine("\u3042"));
            byte[] sjisLine = "\u3042\r\n".getBytes(Charset.forName("Shift_JIS"));
            assertArrayEquals(sjisLine, tx.toByteArray());

            // Partial line must stay queued until delimiter arrives
            for (int i = 0; i < sjisLine.length - 1; i++) {
                rx.add(sjisLine[i] & 0xFF);
            }
            assertNull(serial.readLine());
            assertEquals(sjisLine.length - 1, serial.available());

            rx.add(sjisLine[sjisLine.length - 1] & 0xFF);
            rx.add((int) 'O');
            rx.add((int) 'K');
            assertEquals("\u3042", serial.readLine());
            assertEquals("OK", serial.readString(null));
            assertEquals(0, serial.available());

            byte[] streamed = "hello".getBytes(StandardCharsets.UTF_8);
            setField(serial, "inputStream_", new ByteArrayInputStream(streamed));
            serial.dataAvailable(null);
            assertTrue(serial.setCharset("UTF-8"));
            assertEquals("hello", serial.readString(5));
        } finally {
            serial.close();
        }
        assertNull(serial.stage());
    }

    @Test
    void portDetailsStatusLastErrorAndJsApiWork() {
        Serial serial = new Serial();
        try {
            JsonArray details = JsonParser.parseString(serial.getPortDetails()).getAsJsonArray();
            for (var el : details) {
                JsonObject obj = el.getAsJsonObject();
                assertTrue(obj.has("name"));
                assertTrue(obj.has("isCurrentlyOwned"));
            }

            assertFalse(serial.setNewLineCharacter(""));
            assertNotNull(serial.lastError());

            JsonObject status = JsonParser.parseString(serial.status()).getAsJsonObject();
            assertFalse(status.get("opened").getAsBoolean());
            assertEquals("UTF-8", status.get("charset").getAsString());
            assertEquals(serial.lastError(), status.get("lastError").getAsString());

            PluginI18n.Bundle bundle = PluginI18n.bundle(Serial.class);
            assertEquals(bundle.englishKeys(), bundle.japaneseKeys());

            Object api = serial.jsApi();
            assertNotNull(api);
            Set<String> exposed = Arrays.stream(api.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                    .map(Method::getName)
                    .collect(Collectors.toSet());
            assertTrue(exposed.contains("open"));
            assertTrue(exposed.contains("close"));
            assertTrue(exposed.contains("create"));
            assertTrue(exposed.contains("get"));
            assertTrue(exposed.contains("has"));
            assertTrue(exposed.contains("list"));
            assertTrue(exposed.contains("remove"));
            assertTrue(exposed.contains("closeAll"));
            assertTrue(exposed.contains("getPortDetails"));
            assertTrue(exposed.contains("status"));
            assertTrue(exposed.contains("lastError"));
            for (String hidden : List.of("serialEvent", "setState", "initialize", "functionName", "state",
                    "onLanguageChanged", "onThemeChanged", "jsApi")) {
                assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
            }
        } finally {
            serial.close();
        }
        assertNull(serial.stage());
    }

    @Test
    void multiInstanceSerialSupportsIndependentStreamsFacadesAndCleanup() throws Exception {
        Serial root = new Serial();
        root.initialize(localHost());
        Serial.JsApi api = (Serial.JsApi) root.jsApi();

        try {
            Serial.InstanceJsApi p1 = api.create("com3");
            Serial.InstanceJsApi p2 = api.create("com4");
            Serial.InstanceJsApi manualAuto = api.create("serial-1");
            Serial.InstanceJsApi auto = api.create();
            assertNotNull(p1);
            assertNotNull(p2);
            assertNotNull(manualAuto);
            assertNotNull(auto);

            assertEquals("com3", p1.id());
            assertEquals("com4", p2.id());
            // Auto ID skips colliding manual "serial-1"
            assertEquals("serial-2", auto.id());
            assertSame(p1, api.create("  com3 "));
            assertSame(p1, api.get("com3"));
            assertNotSame(p1, p2);
            assertTrue(api.has("com3"));
            assertEquals("[\"com3\",\"com4\",\"serial-1\",\"serial-2\"]", api.list());

            // Invalid IDs are rejected safely without breaking registered instances
            assertNull(api.create(null));
            assertNotNull(api.lastError());
            assertNull(api.create(""));
            assertNull(api.create("bad\nid"));

            // Independent charset, newline, RX/TX streams, and error tracking
            assertTrue(p1.setCharset("Shift_JIS"));
            assertTrue(p1.setNewLineCharacter("\r\n"));
            assertEquals("UTF-8", p2.getCharset());
            assertEquals("\n", p2.getNewLineCharacter());
            assertEquals("UTF-8", api.getCharset());

            assertFalse(p2.setNewLineCharacter(""));
            assertNotNull(p2.lastError());

            Serial c1 = getChildSerial(root, "com3");
            Serial c2 = getChildSerial(root, "com4");
            assertEquals("serial[com3]", c1.functionName());
            assertEquals("serial[com4]", c2.functionName());

            LinkedBlockingQueue<Integer> rx1 = new LinkedBlockingQueue<>();
            ByteArrayOutputStream tx1 = new ByteArrayOutputStream();
            setField(c1, "data_", rx1);
            setField(c1, "outputStream_", tx1);

            LinkedBlockingQueue<Integer> rx2 = new LinkedBlockingQueue<>();
            ByteArrayOutputStream tx2 = new ByteArrayOutputStream();
            setField(c2, "data_", rx2);
            setField(c2, "outputStream_", tx2);

            assertTrue(p1.writeLine("A"));
            assertTrue(p2.writeLine("B"));
            assertArrayEquals("A\r\n".getBytes(Charset.forName("Shift_JIS")), tx1.toByteArray());
            assertArrayEquals("B\n".getBytes(StandardCharsets.UTF_8), tx2.toByteArray());

            rx1.add((int) 'X');
            rx2.add((int) 'Y');
            assertEquals("X", p1.readString(null));
            assertEquals("Y", p2.readString(null));

            JsonObject childStatus = JsonParser.parseString(p1.status()).getAsJsonObject();
            assertEquals("com3", childStatus.get("id").getAsString());
            assertEquals("\r\n", childStatus.get("newLine").getAsString());
            assertFalse(childStatus.has("instances"));

            JsonObject rootStatus = JsonParser.parseString(api.status()).getAsJsonObject();
            assertFalse(rootStatus.has("id"));
            assertEquals(4, rootStatus.getAsJsonArray("instances").size());

            // InstanceJsApi exposes id() + serial APIs and hides lifecycle & factory methods
            Set<String> childExposed = Arrays.stream(p1.getClass().getMethods())
                    .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                    .map(Method::getName)
                    .collect(Collectors.toSet());
            for (String required : List.of("id", "open", "getSerialPort", "readLine", "writeLine", "close",
                    "status", "lastError", "licenses")) {
                assertTrue(childExposed.contains(required), "Missing child method: " + required);
            }
            for (String hidden : List.of("serialEvent", "setState", "initialize", "functionName", "state",
                    "onLanguageChanged", "onThemeChanged", "jsApi",
                    "create", "get", "has", "list", "remove", "closeAll")) {
                assertFalse(childExposed.contains(hidden), "Hidden child method exposed: " + hidden);
            }

            // Failed open() or JsApi.close() on default does not close child instances
            assertFalse(api.open(null, 9600, 8, 1.0, "NONE"));
            api.close();
            assertTrue(api.has("com3"));
            assertNotNull(p1.available());
            assertNotNull(p2.available());

            // Closing p1 frees only p1's queue while leaving p2 intact
            p1.close();
            assertNull(p1.available());
            assertNotNull(p2.available());

            assertTrue(api.remove("com3"));
            assertFalse(api.has("com3"));
            assertNull(api.get("com3"));
            assertFalse(api.remove("com3"));

            api.closeAll();
            assertNull(p2.available());
            assertEquals("[]", api.list());
        } finally {
            root.close();
        }
    }

    @Test
    void readLineHandlesOverlappingDelimitersEmptyLinesAndConcurrentProducer() throws Exception {
        Serial serial = new Serial();
        try {
            LinkedBlockingQueue<Integer> rx = new LinkedBlockingQueue<>();
            setField(serial, "data_", rx);

            // Empty line followed by payload with \r\n
            assertTrue(serial.setNewLineCharacter("\r\n"));
            for (byte b : "\r\nhello\r\nrest".getBytes(StandardCharsets.UTF_8)) {
                rx.add(b & 0xFF);
            }
            assertEquals("", serial.readLine());
            assertEquals("hello", serial.readLine());
            assertNull(serial.readLine());
            assertEquals("rest", serial.readString(null));

            // Overlapping multi-byte delimiter "\r\r\n" and "aab"
            assertTrue(serial.setNewLineCharacter("\r\r\n"));
            for (byte b : "\r\r\r\n".getBytes(StandardCharsets.UTF_8)) {
                rx.add(b & 0xFF);
            }
            assertEquals("\r", serial.readLine());
            assertEquals(0, serial.available());

            assertTrue(serial.setNewLineCharacter("aab"));
            for (byte b : "aaabnext".getBytes(StandardCharsets.UTF_8)) {
                rx.add(b & 0xFF);
            }
            assertEquals("a", serial.readLine());
            assertEquals("next", serial.readString(null));

            // Concurrent producer and consumer preserve every line in order
            assertTrue(serial.setNewLineCharacter("\n"));
            int lineCount = 500;
            ExecutorService exec = Executors.newFixedThreadPool(2);
            try {
                CountDownLatch start = new CountDownLatch(1);
                Future<?> producer = exec.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < lineCount; i++) {
                            byte[] line = ("msg-" + i + "\n").getBytes(StandardCharsets.UTF_8);
                            for (byte b : line) {
                                while (!rx.offer(b & 0xFF)) {
                                    Thread.yield();
                                }
                            }
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(ex);
                    }
                });
                Future<List<String>> consumer = exec.submit(() -> {
                    start.await();
                    List<String> lines = new ArrayList<>(lineCount);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while ((lines.size() < lineCount) && (System.nanoTime() < deadline)) {
                        String line = serial.readLine();
                        if (line != null) {
                            lines.add(line);
                        } else {
                            Thread.yield();
                        }
                    }
                    return lines;
                });
                start.countDown();
                producer.get(10, TimeUnit.SECONDS);
                List<String> received = consumer.get(10, TimeUnit.SECONDS);
                assertEquals(lineCount, received.size());
                for (int i = 0; i < lineCount; i++) {
                    assertEquals("msg-" + i, received.get(i));
                }
                assertEquals(0, serial.available());
            } finally {
                exec.shutdownNow();
            }
        } finally {
            serial.close();
        }
    }

    @Test
    void remoteOriginIsBlockedUnlessOptedIn() throws Exception {
        Serial serial = new Serial();
        ByteArrayOutputStream tx = new ByteArrayOutputStream();
        setField(serial, "outputStream_", tx);
        try {
            assertFalse(serial.open("COM1", 9600, 8, 1.0, "NONE"));
            assertTrue(serial.lastError().contains("remote"));
            assertFalse(serial.write("hi"));
            assertEquals(0, tx.size());

            System.setProperty(Serial.PROPERTY_ALLOW_REMOTE_ORIGIN, "true");
            try {
                assertTrue(serial.write("hi"));
                assertEquals(2, tx.size());
            } finally {
                System.clearProperty(Serial.PROPERTY_ALLOW_REMOTE_ORIGIN);
            }
        } finally {
            serial.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static Serial getChildSerial(Serial root, String id) throws Exception {
        Field field = Serial.class.getDeclaredField("registry_");
        field.setAccessible(true);
        return ((InstanceRegistry<Serial>) field.get(root)).get(id);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = Serial.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
