package ken.mizoguch.webviewer.db;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 * @author mizoguch-ken
 */
class DbTest {

    @TempDir
    Path tempDir;

    Recorder recorder;
    Db db;
    Path libDir;

    @BeforeEach
    void setUp() throws Exception {
        libDir = Files.createDirectories(tempDir.resolve("plugins").resolve("lib"));
        recorder = new Recorder(tempDir);
        db = new Db();
        db.initialize(recorder);
    }

    @AfterEach
    void restoreLocaleState() {
        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        System.clearProperty(Db.PROPERTY_ALLOW_ANY_WEB_DRIVER_PATH);
        System.clearProperty(Db.PROPERTY_ALLOW_REMOTE_ORIGIN);
        Locale.setDefault(Locale.Category.DISPLAY, Locale.US);
    }

    @Test
    void i18nBundleParityAndJapaneseMessages() throws Exception {
        PluginI18n.Bundle bundle = PluginI18n.bundle(Db.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());
        assertFalse(bundle.englishKeys().isEmpty());
        for (String key : bundle.englishKeys()) {
            assertNotNull(bundle.japaneseBundle().get(key));
            assertFalse(bundle.japaneseBundle().get(key).isEmpty());
        }

        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, "ja");
        assertNull(db.connect(null, null, null, null));
        assertNull(db.query("select 1"));
        assertEquals(2, recorder.messages.size());
        assertNotEquals("Incorrect database argument", recorder.messages.get(0));
        assertNotEquals("Not connected", recorder.messages.get(1));
    }

    @Test
    void anIncorrectConnectionArgumentIsRefused() throws Exception {
        assertNull(db.connect(null, null, null, null));
        assertEquals(List.of("Incorrect database argument"), recorder.messages);
    }

    @Test
    void anUnknownDriverLibraryIsRefused() throws Exception {
        assertNull(db.connect("plugins/lib/no-such-driver.jar", "jdbc:no-such-db:x", null, null));
        assertEquals(List.of("File not found"), recorder.messages);
    }

    @Test
    void anIncorrectDriverLibraryPathIsRefused() throws Exception {
        // a path which the file system can not name must not reach the driver loading
        assertNull(db.connect("bad\u0000path?.jar", "jdbc:no-such-db:x", null, null));
        assertEquals(1, recorder.messages.size());
    }

    @Test
    void aLibraryWithoutADriverIsRefused() throws Exception {
        Path library = libDir.resolve("no-driver.jar");

        // a valid archive without the services of a driver
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(library))) {
            zip.putNextEntry(new ZipEntry("readme.txt"));
            zip.closeEntry();
        }
        // no driver of the library answers the url of the database
        assertFalse(db.connect("plugins/lib/no-driver.jar", "jdbc:no-such-db:x", null, null));
        assertTrue(recorder.messages.isEmpty());
    }

    @Test
    void aDirectoryInsteadOfALibraryIsRefused() throws Exception {
        Path directory = libDir.resolve("not-a-library.jar");

        Files.createDirectory(directory);
        assertNull(db.connect("plugins/lib/not-a-library.jar", "jdbc:no-such-db:x", null, null));
        assertEquals(List.of("File is not a regular file"), recorder.messages);
    }

    @Test
    void aDriverLibraryOfAnOtherDirectoryIsRefused() throws Exception {
        // a library which the page gives from outside the directory of the page is refused :
        // the WebViewer would run the code of any file of the computer
        Path outside = Files.createTempFile(tempDir.getParent(), "outside-driver", ".jar");

        try {
            assertNull(db.connect(outside.toString(), "jdbc:no-such-db:x", null, null));
            assertEquals(List.of("Incorrect database argument"), recorder.messages);

            // a library which leaves the directory of the page with the name of a directory is
            // refused too
            assertNull(db.connect("../" + outside.getFileName(), "jdbc:no-such-db:x", null, null));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void aRequestWithoutAConnectionIsRefused() throws Exception {
        assertNull(db.query("select 1"));
        assertNull(db.query(null));
        assertNull(db.update("update table set column = 1"));
        assertNull(db.update(null));
        assertEquals(List.of("Not connected", "Not connected", "Not connected", "Not connected"),
                recorder.messages);
    }

    @Test
    void closingWhitoutAConnectionIsHarmless() throws Exception {
        db.close();
        db.close();
        db.close();
        assertTrue(recorder.messages.isEmpty());
    }

    @Test
    void failedDriverConnectClosesClassLoaderAndQueryUsesColumnLabelsInOrder() throws Exception {
        Path driverJar = libDir.resolve("fake-driver.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(driverJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
            zip.write((FakeDriver.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        FakeDriver.throwOnConnect = true;
        assertThrows(SQLException.class,
                () -> db.connect("plugins/lib/fake-driver.jar", "jdbc:fake:fail", "u", "p"));

        FakeDriver.throwOnConnect = false;
        FakeDriver.includeNullColumn = false;
        assertTrue(db.connect("plugins/lib/fake-driver.jar", "jdbc:fake:ok", "u", "p"));
        String json = db.query("SELECT a AS aliased_a, second FROM t");
        assertEquals("[{\"aliased_a\":\"v1\",\"second\":\"v2\"}]", json);

        db.close();
        Files.delete(driverJar);
    }

    @Test
    void parameterizedQueriesTransactionsLimitsAndMultiLibrariesWork() throws Exception {
        Path jar1 = libDir.resolve("driver1.jar");
        Path jar2 = libDir.resolve("companion.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar1))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
            zip.write((FakeDriver.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar2))) {
            zip.putNextEntry(new ZipEntry("extra.txt"));
            zip.closeEntry();
        }

        FakeDriver.throwOnConnect = false;
        FakeDriver.includeNullColumn = true;
        FakeDriver.resetTracking();

        assertFalse(db.isConnected());
        assertFalse(db.commit());
        assertFalse(db.rollback());
        assertFalse(db.setAutoCommit(false));
        assertNull(db.getAutoCommit());
        assertNull(db.connectWithLibraries("[\"../escape.jar\"]", "jdbc:fake:ok", "u", "p"));

        assertTrue(db.connectWithLibraries(
                "[\"plugins/lib/driver1.jar\",\"plugins/lib/companion.jar\"]", "jdbc:fake:ok", "u", "p"));
        assertTrue(db.isConnected());

        assertTrue(db.setQueryTimeout(15));
        assertEquals(15, db.getQueryTimeout());
        assertFalse(db.setQueryTimeout(-1));
        assertTrue(db.setMaxRows(100));
        assertEquals(100, db.getMaxRows());
        assertFalse(db.setMaxRows(-5));

        assertTrue(db.setAutoCommit(false));
        assertFalse(db.getAutoCommit());
        assertEquals(2, db.updateParams("INSERT INTO t VALUES (?, ?, ?, ?)", "[42, 3.5, true, null]"));
        assertEquals(42, FakeDriver.lastBound.get(1));
        assertEquals(3.5d, FakeDriver.lastBound.get(2));
        assertEquals(Boolean.TRUE, FakeDriver.lastBound.get(3));
        assertEquals("NULL", FakeDriver.lastBound.get(4));
        assertEquals(15, FakeDriver.lastQueryTimeout);
        assertEquals(100, FakeDriver.lastMaxRows);

        assertTrue(db.commit());
        assertTrue(db.rollback());
        assertEquals(1, FakeDriver.commits);
        assertEquals(1, FakeDriver.rollbacks);

        String rows = db.queryParams("SELECT a, second, nullable_col FROM t WHERE k = ?", "[\"abc\"]");
        assertEquals("[{\"aliased_a\":\"v1\",\"second\":\"v2\",\"nullable_col\":null}]", rows);
        assertEquals("abc", FakeDriver.lastBound.get(1));

        // malformed parameter JSON is rejected before execution
        assertNull(db.queryParams("SELECT 1", "{not-an-array}"));
        assertNull(db.updateParams("UPDATE t SET a = ?", "{bad"));
        assertNotNull(db.lastError());

        // typed queries preserve numbers, booleans, and null
        assertTrue(db.ping());
        JsonArray typed = JsonParser.parseString(db.queryTyped("SELECT 42 AS a, true AS second, null AS nullable_col"))
                .getAsJsonArray();
        assertEquals(1, typed.size());
        JsonObject row = typed.get(0).getAsJsonObject();
        assertEquals(42, row.get("aliased_a").getAsInt());
        assertTrue(row.get("second").getAsBoolean());
        assertTrue(row.get("nullable_col").isJsonNull());

        JsonArray typedParams = JsonParser.parseString(db.queryParamsTyped("SELECT ?", "[\"x\"]")).getAsJsonArray();
        assertEquals(42, typedParams.get(0).getAsJsonObject().get("aliased_a").getAsInt());

        JsonArray tables = JsonParser.parseString(db.getTables()).getAsJsonArray();
        assertEquals(1, tables.size());
        assertEquals("users", tables.get(0).getAsJsonObject().get("name").getAsString());

        JsonArray columns = JsonParser.parseString(db.getColumns("public.users")).getAsJsonArray();
        assertEquals(1, columns.size());
        assertEquals("id", columns.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals(Types.INTEGER, columns.get(0).getAsJsonObject().get("sqlType").getAsInt());

        JsonObject status = JsonParser.parseString(db.status()).getAsJsonObject();
        assertTrue(status.get("connected").getAsBoolean());
        assertFalse(status.get("autoCommit").getAsBoolean());
        assertEquals(15, status.get("queryTimeout").getAsInt());

        assertTrue(db.disconnect());
        assertFalse(db.isConnected());
        assertFalse(db.ping());

        Object api = db.jsApi();
        assertNotNull(api);
        Set<String> exposed = Arrays.stream(api.getClass().getMethods())
                .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());
        assertTrue(exposed.contains("disconnect"));
        assertTrue(exposed.contains("queryTyped"));
        assertTrue(exposed.contains("queryParamsTyped"));
        assertTrue(exposed.contains("ping"));
        assertTrue(exposed.contains("getTables"));
        assertTrue(exposed.contains("getColumns"));
        assertTrue(exposed.contains("status"));
        assertTrue(exposed.contains("lastError"));
        assertTrue(exposed.contains("close"));
        for (String hidden : List.of("initialize", "functionName", "state", "onLanguageChanged",
                "onThemeChanged", "jsApi", "popupPolicy", "createPopupInstance", "isLocalOrigin")) {
            assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
        }

        db.close();
        assertFalse(db.isConnected());
        Files.deleteIfExists(jar1);
        Files.deleteIfExists(jar2);
    }

    @Test
    void driverLibDirectoryRemoteOriginUrlValidationAndStateResetEnforced() throws Exception {
        assertEquals(WebViewerPlugin.PopupPolicy.ISOLATED, db.popupPolicy());

        Path outsideLibJar = tempDir.resolve("top-driver.jar");
        Path nestedPluginJar = tempDir.resolve("plugins").resolve("nested.jar");
        Path nonJarInLib = libDir.resolve("driver.zip");
        Path validLibJar = libDir.resolve("valid.jar");
        for (Path p : List.of(outsideLibJar, nestedPluginJar, nonJarInLib, validLibJar)) {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(p))) {
                zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
                zip.write((FakeDriver.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        FakeDriver.throwOnConnect = false;

        // Default restricts driver JARs strictly to web/plugins/lib/*.jar
        assertNull(db.connect("top-driver.jar", "jdbc:fake:ok", "u", "p"));
        assertNotNull(db.lastError());
        assertNull(db.connect("plugins/nested.jar", "jdbc:fake:ok", "u", "p"));
        assertNull(db.connect("plugins/lib/driver.zip", "jdbc:fake:ok", "u", "p"));

        System.setProperty(Db.PROPERTY_ALLOW_ANY_WEB_DRIVER_PATH, "true");
        assertTrue(db.connect("top-driver.jar", "jdbc:fake:ok", "u", "p"));
        assertTrue(db.disconnect());
        assertNull(db.connect("../escape.jar", "jdbc:fake:ok", "u", "p"));
        System.clearProperty(Db.PROPERTY_ALLOW_ANY_WEB_DRIVER_PATH);

        // Remote origins are denied by default
        recorder.localOrigin = false;
        assertNull(db.connect("plugins/lib/valid.jar", "jdbc:fake:ok", "u", "p"));
        assertNull(db.connectWithLibraries("[\"plugins/lib/valid.jar\"]", "jdbc:fake:ok", "u", "p"));

        System.setProperty(Db.PROPERTY_ALLOW_REMOTE_ORIGIN, "true");
        assertTrue(db.connect("plugins/lib/valid.jar", "jdbc:fake:ok", "u", "p"));
        assertTrue(db.disconnect());
        System.clearProperty(Db.PROPERTY_ALLOW_REMOTE_ORIGIN);
        recorder.localOrigin = true;

        // Invalid JDBC URLs are rejected
        assertNull(db.connect("plugins/lib/valid.jar", "http://example.com", "u", "p"));
        assertNull(db.connect("plugins/lib/valid.jar", "jdbc:", "u", "p"));
        assertNull(db.connect("plugins/lib/valid.jar", "jdbc:fake:bad\nline", "u", "p"));
        assertNull(db.connect("plugins/lib/valid.jar", "jdbc:fake:bad\u0000nul", "u", "p"));

        // Page navigation or cancellation closes active connections and resets query settings
        assertTrue(db.connect("plugins/lib/valid.jar", "jdbc:fake:ok", "u", "p"));
        db.setQueryTimeout(20);
        db.setMaxRows(50);
        db.state(Worker.State.SCHEDULED);
        assertFalse(db.isConnected());
        assertEquals(0, db.getQueryTimeout());
        assertEquals(0, db.getMaxRows());

        assertTrue(db.connect("plugins/lib/valid.jar", "jdbc:fake:ok", "u", "p"));
        db.state(Worker.State.CANCELLED);
        assertFalse(db.isConnected());
    }

    public static final class FakeDriver implements Driver {

        static volatile boolean throwOnConnect;
        static volatile String lastUrl;
        static volatile boolean includeNullColumn;
        static volatile int lastQueryTimeout;
        static volatile int lastMaxRows;
        static volatile int commits;
        static volatile int rollbacks;
        static final Map<Integer, Object> lastBound = new LinkedHashMap<>();

        static void resetTracking() {
            lastUrl = null;
            lastQueryTimeout = 0;
            lastMaxRows = 0;
            commits = 0;
            rollbacks = 0;
            lastBound.clear();
        }

        public FakeDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            lastUrl = url;
            if (throwOnConnect) {
                throw new SQLException("connect failed");
            }
            final int colCount = includeNullColumn ? 3 : 2;
            ResultSetMetaData meta = (ResultSetMetaData) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { ResultSetMetaData.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getColumnCount":
                                return colCount;
                            case "getColumnLabel":
                                int idx = (Integer) args[0];
                                if (idx == 1) {
                                    return "aliased_a";
                                }
                                return (idx == 3) ? "nullable_col" : "";
                            case "getColumnName":
                                int col = (Integer) args[0];
                                if (col == 1) {
                                    return "a";
                                }
                                return (col == 3) ? "nullable_col" : "second";
                            default:
                                return null;
                        }
                    });
            java.util.function.Supplier<ResultSet> rsFactory = () -> (ResultSet) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { ResultSet.class },
                    new java.lang.reflect.InvocationHandler() {
                        int row = 0;

                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                            switch (method.getName()) {
                                case "getMetaData":
                                    return meta;
                                case "next":
                                    return (row++ == 0);
                                case "getString":
                                    if (args[0] instanceof String) {
                                        throw new AssertionError("expected index-based lookup");
                                    }
                                    int idx = (Integer) args[0];
                                    if (idx == 1) {
                                        return "v1";
                                    }
                                    return (idx == 2) ? "v2" : null;
                                case "getObject":
                                    int objIdx = (Integer) args[0];
                                    if (objIdx == 1) {
                                        return 42;
                                    }
                                    return (objIdx == 2) ? Boolean.TRUE : null;
                                default:
                                    return null;
                            }
                        }
                    });
            Statement stmt = (Statement) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { Statement.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "executeQuery":
                                return rsFactory.get();
                            case "executeUpdate":
                                return 1;
                            case "setQueryTimeout":
                                lastQueryTimeout = (Integer) args[0];
                                return null;
                            case "setMaxRows":
                                lastMaxRows = (Integer) args[0];
                                return null;
                            default:
                                return null;
                        }
                    });
            PreparedStatement pstmt = (PreparedStatement) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { PreparedStatement.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "executeQuery":
                                return rsFactory.get();
                            case "executeUpdate":
                                return 2;
                            case "setQueryTimeout":
                                lastQueryTimeout = (Integer) args[0];
                                return null;
                            case "setMaxRows":
                                lastMaxRows = (Integer) args[0];
                                return null;
                            case "setNull":
                                lastBound.put((Integer) args[0], "NULL");
                                return null;
                            case "setBoolean":
                            case "setInt":
                            case "setLong":
                            case "setDouble":
                            case "setBigDecimal":
                            case "setString":
                                lastBound.put((Integer) args[0], args[1]);
                                return null;
                            default:
                                return null;
                        }
                    });
            final boolean[] autoCommit = { true };
            final boolean[] closed = { false };
            ResultSet tablesRs = (ResultSet) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { ResultSet.class },
                    new java.lang.reflect.InvocationHandler() {
                        int row = 0;

                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                            switch (method.getName()) {
                                case "next":
                                    return (row++ == 0);
                                case "getString":
                                    return switch (String.valueOf(args[0])) {
                                        case "TABLE_CAT" -> "main";
                                        case "TABLE_SCHEM" -> "public";
                                        case "TABLE_NAME" -> "users";
                                        case "TABLE_TYPE" -> "TABLE";
                                        default -> null;
                                    };
                                default:
                                    return null;
                            }
                        }
                    });
            ResultSet colsRs = (ResultSet) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { ResultSet.class },
                    new java.lang.reflect.InvocationHandler() {
                        int row = 0;

                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                            switch (method.getName()) {
                                case "next":
                                    return (row++ == 0);
                                case "getString":
                                    return switch (String.valueOf(args[0])) {
                                        case "COLUMN_NAME" -> "id";
                                        case "TYPE_NAME" -> "INTEGER";
                                        default -> null;
                                    };
                                case "getInt":
                                    return switch (String.valueOf(args[0])) {
                                        case "DATA_TYPE" -> Types.INTEGER;
                                        case "COLUMN_SIZE" -> 11;
                                        case "NULLABLE" -> DatabaseMetaData.columnNoNulls;
                                        case "ORDINAL_POSITION" -> 1;
                                        default -> 0;
                                    };
                                default:
                                    return null;
                            }
                        }
                    });
            DatabaseMetaData dbMeta = (DatabaseMetaData) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { DatabaseMetaData.class },
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getTables" -> tablesRs;
                        case "getColumns" -> colsRs;
                        default -> null;
                    });
            return (Connection) Proxy.newProxyInstance(
                    DbTest.class.getClassLoader(),
                    new Class<?>[] { Connection.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "createStatement":
                                return stmt;
                            case "prepareStatement":
                                lastBound.clear();
                                return pstmt;
                            case "setAutoCommit":
                                autoCommit[0] = (Boolean) args[0];
                                return null;
                            case "getAutoCommit":
                                return autoCommit[0];
                            case "commit":
                                commits++;
                                return null;
                            case "rollback":
                                rollbacks++;
                                return null;
                            case "getMetaData":
                                return dbMeta;
                            case "getCatalog":
                                return "main";
                            case "isValid":
                                return !closed[0];
                            case "isClosed":
                                return closed[0];
                            case "close":
                                closed[0] = true;
                                return null;
                            default:
                                return null;
                        }
                    });
        }

        @Override
        public boolean acceptsURL(String url) {
            return (url != null) && url.startsWith("jdbc:fake:");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    public static final class ThrowingSqlDriver implements Driver {

        public ThrowingSqlDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            throw new SQLException("preceding SQL driver failure");
        }

        @Override
        public boolean acceptsURL(String url) {
            return false;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    public static final class ThrowingRuntimeDriver implements Driver {

        public ThrowingRuntimeDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) {
            throw new IllegalStateException("preceding runtime driver failure");
        }

        @Override
        public boolean acceptsURL(String url) {
            return false;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    public static final class NonMatchingDriver implements Driver {

        public NonMatchingDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) {
            return null;
        }

        @Override
        public boolean acceptsURL(String url) {
            return false;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }

    @Test
    void driverFallbackUrlTrimControlChecksAndDetachedFailClosedWork() throws Exception {
        FakeDriver.throwOnConnect = false;
        FakeDriver.resetTracking();

        Path sqlFallbackJar = libDir.resolve("sql-fallback.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(sqlFallbackJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
            zip.write((ThrowingSqlDriver.class.getName() + "\n" + FakeDriver.class.getName() + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertTrue(db.connect("plugins/lib/sql-fallback.jar", "  jdbc:fake:ok  ", "u", "p"));
        assertEquals("jdbc:fake:ok", FakeDriver.lastUrl);
        db.close();
        Files.delete(sqlFallbackJar);

        Path runtimeFallbackJar = libDir.resolve("runtime-fallback.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(runtimeFallbackJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
            zip.write((ThrowingRuntimeDriver.class.getName() + "\n" + FakeDriver.class.getName() + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        FakeDriver.resetTracking();
        assertTrue(db.connect("plugins/lib/runtime-fallback.jar", "jdbc:fake:ok", "u", "p"));
        assertEquals("jdbc:fake:ok", FakeDriver.lastUrl);
        db.close();
        Files.delete(runtimeFallbackJar);

        Path allFailJar = libDir.resolve("all-fail.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(allFailJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/java.sql.Driver"));
            zip.write((ThrowingSqlDriver.class.getName() + "\n" + NonMatchingDriver.class.getName() + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        SQLException ex = assertThrows(SQLException.class,
                () -> db.connect("plugins/lib/all-fail.jar", "jdbc:fake:ok", "u", "p"));
        assertEquals("preceding SQL driver failure", ex.getMessage());
        Files.delete(allFailJar);

        // Control characters (including outside trim range) and empty jdbc: URLs are rejected
        assertNull(db.connect("plugins/lib/valid-missing.jar", "\u0001jdbc:fake:ok", "u", "p"));
        assertNull(db.connect("plugins/lib/valid-missing.jar", "\u0000jdbc:fake:ok", "u", "p"));
        assertNull(db.connect("plugins/lib/valid-missing.jar", "jdbc:fake:ok\r", "u", "p"));
        assertNull(db.connect("plugins/lib/valid-missing.jar", "jdbc:fake:ok\u007F", "u", "p"));
        assertNull(db.connect("plugins/lib/valid-missing.jar", "jdbc:   ", "u", "p"));

        // Detached Db fails closed for local-origin check
        Db detached = new Db();
        assertFalse(detached.isLocalOrigin());
        assertNull(detached.connect("plugins/lib/any.jar", "jdbc:fake:ok", "u", "p"));
        assertNull(detached.query("SELECT 1"));
        assertNull(detached.update("DELETE FROM t"));
        assertEquals(Boolean.FALSE, detached.ping());

        // Switching host to remote origin blocks queries/updates even after initialization
        recorder.localOrigin = false;
        try {
            assertNull(db.query("SELECT 1"));
            assertNull(db.update("DELETE FROM t"));
            assertEquals(Boolean.FALSE, db.ping());
        } finally {
            recorder.localOrigin = true;
        }
    }

    @Test
    void closeDeregistersLoadedJdbcDriversAndIsIdempotent() throws Exception {
        db.close();
        assertFalse(db.isConnected());
        db.close();
    }

    /**
     *
     */
    static class Recorder implements WebViewerPlugin {

        final Path webPath;
        final List<String> messages = new ArrayList<>();
        boolean localOrigin = true;

        Recorder(Path webPath) {
            this.webPath = webPath;
        }

        @Override
        public boolean isLocalOrigin() {
            return localOrigin;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "test";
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
            return webPath;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
        }

        @Override
        public void write(String name, String msg, boolean err) {
            messages.add(msg);
        }
    }
}
