package ken.mizoguch.webviewer.db;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import javafx.concurrent.Worker;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 *
 * @author mizoguch-ken
 */
public class Db extends PluginSupport {

    private static final String FUNCTION_NAME = "db";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Db.class);
    static final String PROPERTY_ALLOW_ANY_WEB_DRIVER_PATH = "decotofu.db.allowAnyWebDriverPath";
    static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.db.allowRemoteOrigin";

    private final Object connLock_ = new Object();
    private volatile Connection conn_;
    private volatile URLClassLoader loader_;
    private volatile int queryTimeout_;
    private volatile int maxRows_;
    private volatile String lastError_;
    private final Gson gson_ = new GsonBuilder().serializeNulls().create();
    private final JsApi jsApi_ = new JsApi();

    /**
     *
     * @throws java.lang.ClassNotFoundException
     */
    public Db() throws ClassNotFoundException {
        conn_ = null;
        loader_ = null;
        queryTimeout_ = 0;
        maxRows_ = 0;
    }

    /**
     *
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * Returns the most recent error message, or null when none.
     *
     * @return last error message or null
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a compact JSON status snapshot of current JDBC connection and query settings.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        Connection conn = conn_;
        boolean connected = isConnected(conn);
        status.addProperty("connected", connected);
        Boolean autoCommit = null;
        if (connected) {
            try {
                autoCommit = conn.getAutoCommit();
            } catch (SQLException ignored) {
            }
        }
        status.addProperty("autoCommit", autoCommit);
        status.addProperty("queryTimeout", queryTimeout_);
        status.addProperty("maxRows", maxRows_);
        status.addProperty("lastError", lastError_);
        return gson_.toJson(status);
    }

    /**
     *
     * @param libraryPath
     * @param url
     * @param user
     * @param pass
     * @return
     * @throws java.net.MalformedURLException
     * @throws java.lang.ClassNotFoundException
     * @throws java.sql.SQLException
     */
    public Boolean connect(String libraryPath, String url, String user, String pass)
            throws MalformedURLException, ClassNotFoundException, SQLException {
        if (!checkCallerOriginAllowed()) {
            return null;
        }
        if ((libraryPath == null) || (url == null)) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        String normalizedUrl = normalizeAndValidateJdbcUrl(url);
        if (normalizedUrl == null) {
            return null;
        }
        Path path = resolveDriverLibrary(libraryPath);
        if (path == null) {
            return null;
        }
        return connectWithUrls(new URL[] { path.toUri().toURL() }, normalizedUrl, user, pass);
    }

    /**
     * connect using multiple driver/companion JAR paths inside webPath (e.g. ojdbc + orai18n)
     *
     * @param libraryPathsJson JSON array of library paths
     * @param url JDBC URL
     * @param user database user
     * @param pass database password
     * @return true if connected, false if no driver accepted url, null on argument/load error
     * @throws java.net.MalformedURLException
     * @throws java.lang.ClassNotFoundException
     * @throws java.sql.SQLException
     */
    public Boolean connectWithLibraries(String libraryPathsJson, String url, String user, String pass)
            throws MalformedURLException, ClassNotFoundException, SQLException {
        if (!checkCallerOriginAllowed()) {
            return null;
        }
        if ((libraryPathsJson == null) || (url == null)) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        String normalizedUrl = normalizeAndValidateJdbcUrl(url);
        if (normalizedUrl == null) {
            return null;
        }
        JsonArray list;
        try {
            JsonElement parsed = JsonParser.parseString(libraryPathsJson);
            if (!parsed.isJsonArray()) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            list = parsed.getAsJsonArray();
        } catch (JsonSyntaxException ex) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        if (list.isEmpty()) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        URL[] urls = new URL[list.size()];
        for (int i = 0; i < list.size(); i++) {
            JsonElement element = list.get(i);
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            Path resolved = resolveDriverLibrary(element.getAsString());
            if (resolved == null) {
                return null;
            }
            urls[i] = resolved.toUri().toURL();
        }
        return connectWithUrls(urls, normalizedUrl, user, pass);
    }

    /**
     * Disconnects the active JDBC connection and releases its driver classloader.
     *
     * @return {@code true} if an active connection was closed
     */
    public Boolean disconnect() {
        boolean wasConnected = isConnected();
        closeConnection();
        return wasConnected;
    }

    private boolean checkCallerOriginAllowed() {
        if (!isLocalOrigin() && !Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            logError(I18N.get(this, "db.origin.remoteDenied"));
            return false;
        }
        return true;
    }

    private String normalizeAndValidateJdbcUrl(String url) {
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if ((c < 0x20) || (c == 0x7F)) {
                logError(I18N.get(this, "db.url.invalid"));
                return null;
            }
        }
        String trimmed = url.trim();
        if (!trimmed.regionMatches(true, 0, "jdbc:", 0, 5) || (trimmed.length() <= 5)) {
            logError(I18N.get(this, "db.url.invalid"));
            return null;
        }
        return trimmed;
    }

    private Path resolveDriverLibrary(String libraryPath) {
        // the library of the driver is taken from web/plugins/lib/ inside webPath() by default
        // so user-writable web directories cannot stage executable driver JARs
        Path root = webPath();
        Path path = SandboxPath.resolve(root, null, libraryPath);
        if (path == null) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        Path fileName = path.getFileName();
        if ((fileName == null) || !fileName.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        boolean allowAnyWebPath = Boolean.getBoolean(PROPERTY_ALLOW_ANY_WEB_DRIVER_PATH);
        Path libDir = allowAnyWebPath
                ? null
                : root.toAbsolutePath().normalize().resolve("plugins").resolve("lib").normalize();
        if (!allowAnyWebPath) {
            Path normalized = path.toAbsolutePath().normalize();
            if (!normalized.startsWith(libDir) || normalized.equals(libDir)) {
                logError(I18N.get(this, "db.driver.outsideLibDir"));
                return null;
            }
        }
        if (!Files.exists(path)) {
            logError(I18N.get(this, "db.file.notFound"));
            return null;
        }
        if (!Files.isRegularFile(path)) {
            logError(I18N.get(this, "db.file.notRegular"));
            return null;
        }
        if (!allowAnyWebPath) {
            try {
                if (!Files.isDirectory(libDir) || !path.toRealPath().startsWith(libDir.toRealPath())) {
                    logError(I18N.get(this, "db.driver.outsideLibDir"));
                    return null;
                }
            } catch (IOException ex) {
                logError(I18N.get(this, "db.driver.outsideLibDir"));
                return null;
            }
        }
        return path;
    }

    private Boolean connectWithUrls(URL[] urls, String url, String user, String pass)
            throws SQLException {
        synchronized (connLock_) {
            // the connection and the class loader of the previous library are
            // closed before the new connection : the loader is kept while the
            // connection uses the driver it loaded
            closeConnection();
            URLClassLoader loader = URLClassLoader.newInstance(urls, getClass().getClassLoader());
            loader_ = loader;
            ClassLoader previousTccl = Thread.currentThread().getContextClassLoader();
            SQLException firstSqlEx = null;
            RuntimeException firstRuntimeEx = null;
            try {
                Thread.currentThread().setContextClassLoader(loader);
                ServiceLoader<Driver> srvcLoader = ServiceLoader.load(Driver.class, loader);
                for (Driver driver : srvcLoader) {
                    Properties prop = new Properties();
                    if (user != null) {
                        prop.setProperty("user", user);
                    }
                    if (pass != null) {
                        prop.setProperty("password", pass);
                    }
                    try {
                        Connection conn = driver.connect(url, prop);
                        if (conn != null) {
                            conn_ = conn;
                            lastError_ = null;
                            return true;
                        }
                    } catch (SQLException ex) {
                        if (firstSqlEx == null) {
                            firstSqlEx = ex;
                        } else {
                            firstSqlEx.addSuppressed(ex);
                        }
                    } catch (RuntimeException ex) {
                        if (firstRuntimeEx == null) {
                            firstRuntimeEx = ex;
                        } else {
                            firstRuntimeEx.addSuppressed(ex);
                        }
                    }
                }
            } catch (ServiceConfigurationError ex) {
                // the library is not usable as a set of drivers
                logException(ex);
                closeConnection();
                return null;
            } catch (RuntimeException ex) {
                closeConnection();
                throw ex;
            } finally {
                Thread.currentThread().setContextClassLoader(previousTccl);
            }
            // no driver of the library answered the url of the database; report any driver error
            closeConnection();
            if (firstSqlEx != null) {
                if (firstRuntimeEx != null) {
                    firstSqlEx.addSuppressed(firstRuntimeEx);
                }
                throw firstSqlEx;
            }
            if (firstRuntimeEx != null) {
                throw firstRuntimeEx;
            }
            return false;
        }
    }

    /**
     *
     * @return true when a database connection is open
     */
    public Boolean isConnected() {
        return isConnected(conn_);
    }

    private static boolean isConnected(Connection conn) {
        if (conn == null) {
            return false;
        }
        try {
            return !conn.isClosed();
        } catch (SQLException ex) {
            return false;
        }
    }

    /**
     * Checks database connection validity using {@link Connection#isValid(int)}.
     *
     * @return {@code true} when connected and valid
     */
    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        logError(I18N.get(this, "db.origin.remoteDenied"));
        return false;
    }

    public Boolean ping() {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return false;
            }
            try {
                int timeout = Math.max(1, (queryTimeout_ > 0) ? queryTimeout_ : 5);
                return !conn.isClosed() && conn.isValid(timeout);
            } catch (SQLException ex) {
                logException(ex);
                return false;
            }
        }
    }

    /**
     *
     * @param autoCommit whether each statement commits automatically
     * @return true on success, false if invalid argument or not connected
     * @throws java.sql.SQLException
     */
    public Boolean setAutoCommit(Boolean autoCommit) throws SQLException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return false;
            }
            if (autoCommit == null) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return false;
            }
            conn.setAutoCommit(autoCommit);
            return true;
        }
    }

    /**
     *
     * @return current auto-commit mode, or null if not connected
     * @throws java.sql.SQLException
     */
    public Boolean getAutoCommit() throws SQLException {
        if (!requireLocalOrigin()) {
            return null;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return null;
            }
            return conn.getAutoCommit();
        }
    }

    /**
     *
     * @return true on success, false if not connected
     * @throws java.sql.SQLException
     */
    public Boolean commit() throws SQLException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return false;
            }
            conn.commit();
            return true;
        }
    }

    /**
     *
     * @return true on success, false if not connected
     * @throws java.sql.SQLException
     */
    public Boolean rollback() throws SQLException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return false;
            }
            conn.rollback();
            return true;
        }
    }

    /**
     *
     * @param seconds query timeout in seconds, null or 0 for unlimited
     * @return true if valid
     */
    public Boolean setQueryTimeout(Integer seconds) {
        if (seconds == null) {
            queryTimeout_ = 0;
            return true;
        }
        if (seconds < 0) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return false;
        }
        queryTimeout_ = seconds;
        return true;
    }

    /**
     *
     * @return configured query timeout in seconds (0 = unlimited)
     */
    public Integer getQueryTimeout() {
        return queryTimeout_;
    }

    /**
     *
     * @param maxRows maximum rows returned by queries, null or 0 for unlimited
     * @return true if valid
     */
    public Boolean setMaxRows(Integer maxRows) {
        if (maxRows == null) {
            maxRows_ = 0;
            return true;
        }
        if (maxRows < 0) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return false;
        }
        maxRows_ = maxRows;
        return true;
    }

    /**
     *
     * @return configured max rows per query (0 = unlimited)
     */
    public Integer getMaxRows() {
        return maxRows_;
    }

    /**
     * close the connection of the database and the class loader which loaded the driver :
     * the loader is closed only when the connection is closed, because the classes of the
     * driver are loaded by it
     */
    private void closeConnection() {
        synchronized (connLock_) {
            Connection conn = conn_;
            conn_ = null;
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ex) {
                    logException(ex);
                }
            }
            URLClassLoader loader = loader_;
            loader_ = null;
            if (loader != null) {
                Enumeration<Driver> drivers = DriverManager.getDrivers();
                while (drivers.hasMoreElements()) {
                    Driver driver = drivers.nextElement();
                    if (driver.getClass().getClassLoader() == loader) {
                        try {
                            DriverManager.deregisterDriver(driver);
                        } catch (SQLException | SecurityException ex) {
                            logException(ex);
                        }
                    }
                }
                try {
                    loader.close();
                } catch (IOException ex) {
                    logException(ex);
                }
            }
        }
    }

    /**
     *
     * @param sql
     * @return
     * @throws java.sql.SQLException
     */
    public String query(String sql) throws SQLException {
        return executeQuery(sql, false);
    }

    /**
     * Executes an SQL query preserving native JSON value types (numbers, booleans, nulls, strings).
     *
     * @param sql SQL query string
     * @return JSON array of row objects, or {@code null} on invalid state/arguments
     * @throws SQLException on database error
     */
    public String queryTyped(String sql) throws SQLException {
        return executeQuery(sql, true);
    }

    private String executeQuery(String sql, boolean typed) throws SQLException {
        if (!requireLocalOrigin()) {
            return null;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return null;
            }
            if (sql == null) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            try (Statement stmt = conn.createStatement()) {
                configureStatement(stmt);
                try (ResultSet rs = stmt.executeQuery(sql)) {
                    return typed ? resultSetToTypedJson(rs) : resultSetToJson(rs);
                }
            }
        }
    }

    /**
     *
     * @param sql parameterized SQL query
     * @param paramsJson JSON array of parameter values
     * @return query results as JSON array, or null on invalid state/arguments
     * @throws java.sql.SQLException
     */
    public String queryParams(String sql, String paramsJson) throws SQLException {
        return executeQueryParams(sql, paramsJson, false);
    }

    /**
     * Executes a parameterized SQL query preserving native JSON value types.
     *
     * @param sql parameterized SQL query
     * @param paramsJson JSON array of parameter values
     * @return JSON array of row objects, or {@code null} on invalid state/arguments
     * @throws SQLException on database error
     */
    public String queryParamsTyped(String sql, String paramsJson) throws SQLException {
        return executeQueryParams(sql, paramsJson, true);
    }

    private String executeQueryParams(String sql, String paramsJson, boolean typed) throws SQLException {
        if (!requireLocalOrigin()) {
            return null;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return null;
            }
            if (sql == null) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            JsonArray params = parseParameters(paramsJson);
            if (params == null) {
                return null;
            }
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                configureStatement(stmt);
                bindParameters(stmt, params);
                try (ResultSet rs = stmt.executeQuery()) {
                    return typed ? resultSetToTypedJson(rs) : resultSetToJson(rs);
                }
            }
        }
    }

    /**
     *
     * @param sql
     * @return
     * @throws java.sql.SQLException
     */
    public Integer update(String sql) throws SQLException {
        if (!requireLocalOrigin()) {
            return null;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn != null) {
                if (sql != null) {
                    try (Statement stmt = conn.createStatement()) {
                        configureStatement(stmt);
                        return stmt.executeUpdate(sql);
                    }
                } else {
                    logError(I18N.get(this, "db.arg.incorrect"));
                }
            } else {
                logError(I18N.get(this, "db.notConnected"));
            }
            return null;
        }
    }

    /**
     *
     * @param sql parameterized SQL update/insert/delete statement
     * @param paramsJson JSON array of parameter values
     * @return affected row count, or null on invalid state/arguments
     * @throws java.sql.SQLException
     */
    public Integer updateParams(String sql, String paramsJson) throws SQLException {
        if (!requireLocalOrigin()) {
            return null;
        }
        synchronized (connLock_) {
            Connection conn = conn_;
            if (conn == null) {
                logError(I18N.get(this, "db.notConnected"));
                return null;
            }
            if (sql == null) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            JsonArray params = parseParameters(paramsJson);
            if (params == null) {
                return null;
            }
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                configureStatement(stmt);
                bindParameters(stmt, params);
                return stmt.executeUpdate();
            }
        }
    }

    /**
     * Lists tables and views visible to the current connection as a JSON array of
     * {@code {catalog, schema, name, type}}.
     *
     * @return JSON table list or {@code null} if not connected
     * @throws SQLException on metadata query failure
     */
    public String getTables() throws SQLException {
        Connection conn = conn_;
        if (conn == null) {
            logError(I18N.get(this, "db.notConnected"));
            return null;
        }
        DatabaseMetaData meta = conn.getMetaData();
        JsonArray tables = new JsonArray();
        try (ResultSet rs = meta.getTables(conn.getCatalog(), null, "%", new String[]{"TABLE", "VIEW"})) {
            while (rs.next()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("catalog", rs.getString("TABLE_CAT"));
                obj.addProperty("schema", rs.getString("TABLE_SCHEM"));
                obj.addProperty("name", rs.getString("TABLE_NAME"));
                obj.addProperty("type", rs.getString("TABLE_TYPE"));
                tables.add(obj);
            }
        }
        return gson_.toJson(tables);
    }

    /**
     * Lists columns for the specified table (optionally {@code schema.table}) as a JSON array of
     * {@code {name, typeName, sqlType, size, nullable, ordinal}}.
     *
     * @param table table name or {@code schema.table}
     * @return JSON column descriptor array or {@code null} on invalid state/arguments
     * @throws SQLException on metadata query failure
     */
    public String getColumns(String table) throws SQLException {
        Connection conn = conn_;
        if (conn == null) {
            logError(I18N.get(this, "db.notConnected"));
            return null;
        }
        if ((table == null) || table.trim().isEmpty()) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
        String schema = null;
        String tbl = table.trim();
        int dot = tbl.indexOf('.');
        if ((dot > 0) && ((dot + 1) < tbl.length())) {
            schema = tbl.substring(0, dot);
            tbl = tbl.substring(dot + 1);
        }
        DatabaseMetaData meta = conn.getMetaData();
        JsonArray columns = new JsonArray();
        try (ResultSet rs = meta.getColumns(conn.getCatalog(), schema, tbl, "%")) {
            while (rs.next()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("name", rs.getString("COLUMN_NAME"));
                obj.addProperty("typeName", rs.getString("TYPE_NAME"));
                obj.addProperty("sqlType", rs.getInt("DATA_TYPE"));
                obj.addProperty("size", rs.getInt("COLUMN_SIZE"));
                obj.addProperty("nullable", rs.getInt("NULLABLE") == DatabaseMetaData.columnNullable);
                obj.addProperty("ordinal", rs.getInt("ORDINAL_POSITION"));
                columns.add(obj);
            }
        }
        return gson_.toJson(columns);
    }

    private void configureStatement(Statement stmt) throws SQLException {
        if (queryTimeout_ > 0) {
            stmt.setQueryTimeout(queryTimeout_);
        }
        if (maxRows_ > 0) {
            stmt.setMaxRows(maxRows_);
        }
    }

    private JsonArray parseParameters(String paramsJson) {
        if ((paramsJson == null) || paramsJson.trim().isEmpty()) {
            return new JsonArray();
        }
        try {
            JsonElement parsed = JsonParser.parseString(paramsJson);
            if (!parsed.isJsonArray()) {
                logError(I18N.get(this, "db.arg.incorrect"));
                return null;
            }
            return parsed.getAsJsonArray();
        } catch (JsonSyntaxException ex) {
            logError(I18N.get(this, "db.arg.incorrect"));
            return null;
        }
    }

    private void bindParameters(PreparedStatement stmt, JsonArray params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            int index = i + 1;
            JsonElement el = params.get(i);
            if ((el == null) || el.isJsonNull()) {
                stmt.setNull(index, Types.NULL);
            } else if (el.isJsonPrimitive()) {
                JsonPrimitive primitive = el.getAsJsonPrimitive();
                if (primitive.isBoolean()) {
                    stmt.setBoolean(index, primitive.getAsBoolean());
                } else if (primitive.isString()) {
                    stmt.setString(index, primitive.getAsString());
                } else if (primitive.isNumber()) {
                    String raw = primitive.getAsString();
                    if ((raw.indexOf('.') < 0) && (raw.indexOf('e') < 0) && (raw.indexOf('E') < 0)) {
                        try {
                            long value = Long.parseLong(raw);
                            if ((value >= Integer.MIN_VALUE) && (value <= Integer.MAX_VALUE)) {
                                stmt.setInt(index, (int) value);
                            } else {
                                stmt.setLong(index, value);
                            }
                            continue;
                        } catch (NumberFormatException ignore) {
                            // fall through to BigDecimal
                        }
                    } else {
                        double value = primitive.getAsDouble();
                        if (Double.isFinite(value)) {
                            stmt.setDouble(index, value);
                            continue;
                        }
                    }
                    stmt.setBigDecimal(index, primitive.getAsBigDecimal());
                } else {
                    stmt.setString(index, el.toString());
                }
            } else {
                stmt.setString(index, gson_.toJson(el));
            }
        }
    }

    private List<String> columnLabels(ResultSetMetaData rsmd) throws SQLException {
        int columns = rsmd.getColumnCount();
        List<String> columnNames = new ArrayList<>(columns);
        for (int i = 1; i <= columns; i++) {
            String label = rsmd.getColumnLabel(i);
            if ((label == null) || label.isEmpty()) {
                label = rsmd.getColumnName(i);
            }
            columnNames.add(label);
        }
        return columnNames;
    }

    private String resultSetToJson(ResultSet rs) throws SQLException {
        List<Map<String, String>> table = new ArrayList<>();
        List<String> columnNames = columnLabels(rs.getMetaData());
        int columns = columnNames.size();

        while (rs.next()) {
            Map<String, String> recode = new LinkedHashMap<>();
            for (int i = 1; i <= columns; i++) {
                recode.put(columnNames.get(i - 1), rs.getString(i));
            }
            table.add(recode);
        }
        return gson_.toJson(table);
    }

    private String resultSetToTypedJson(ResultSet rs) throws SQLException {
        JsonArray table = new JsonArray();
        List<String> columnNames = columnLabels(rs.getMetaData());
        int columns = columnNames.size();

        while (rs.next()) {
            JsonObject row = new JsonObject();
            for (int i = 1; i <= columns; i++) {
                String label = columnNames.get(i - 1);
                Object val = rs.getObject(i);
                if (val == null) {
                    row.add(label, JsonNull.INSTANCE);
                } else if (val instanceof Boolean b) {
                    row.addProperty(label, b);
                } else if (val instanceof Number num) {
                    if ((num instanceof Double d && !Double.isFinite(d))
                            || (num instanceof Float f && !Float.isFinite(f))) {
                        row.addProperty(label, num.toString());
                    } else {
                        row.addProperty(label, num);
                    }
                } else if (val instanceof String s) {
                    row.addProperty(label, s);
                } else if (val instanceof byte[] bytes) {
                    row.addProperty(label, Base64.getEncoder().encodeToString(bytes));
                } else {
                    row.addProperty(label, val.toString());
                }
            }
            table.add(row);
        }
        return gson_.toJson(table);
    }

    private void logError(String message) {
        lastError_ = message;
        write(FUNCTION_NAME, message, true);
    }

    private void logException(Throwable ex) {
        lastError_ = ((ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        writeStackTrace(FUNCTION_NAME, ex);
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.ISOLATED;
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public void state(Worker.State state) {
        if ((state == Worker.State.SCHEDULED) || (state == Worker.State.CANCELLED)) {
            closeConnection();
            queryTimeout_ = 0;
            maxRows_ = 0;
        }
    }

    @Override
    public void close() {
        closeConnection();
        super.close();
    }

    /**
     * JavaScript-facing facade hiding WebViewer host and lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            Db.this.licenses();
        }

        public String lastError() {
            return Db.this.lastError();
        }

        public String status() {
            return Db.this.status();
        }

        public Boolean connect(String libraryPath, String url, String user, String pass)
                throws MalformedURLException, ClassNotFoundException, SQLException {
            return Db.this.connect(libraryPath, url, user, pass);
        }

        public Boolean connectWithLibraries(String libraryPathsJson, String url, String user, String pass)
                throws MalformedURLException, ClassNotFoundException, SQLException {
            return Db.this.connectWithLibraries(libraryPathsJson, url, user, pass);
        }

        public Boolean disconnect() {
            return Db.this.disconnect();
        }

        public Boolean isConnected() {
            return Db.this.isConnected();
        }

        public Boolean ping() {
            return Db.this.ping();
        }

        public Boolean setAutoCommit(Boolean autoCommit) throws SQLException {
            return Db.this.setAutoCommit(autoCommit);
        }

        public Boolean getAutoCommit() throws SQLException {
            return Db.this.getAutoCommit();
        }

        public Boolean commit() throws SQLException {
            return Db.this.commit();
        }

        public Boolean rollback() throws SQLException {
            return Db.this.rollback();
        }

        public Boolean setQueryTimeout(Integer seconds) {
            return Db.this.setQueryTimeout(seconds);
        }

        public Integer getQueryTimeout() {
            return Db.this.getQueryTimeout();
        }

        public Boolean setMaxRows(Integer maxRows) {
            return Db.this.setMaxRows(maxRows);
        }

        public Integer getMaxRows() {
            return Db.this.getMaxRows();
        }

        public String query(String sql) throws SQLException {
            return Db.this.query(sql);
        }

        public String queryTyped(String sql) throws SQLException {
            return Db.this.queryTyped(sql);
        }

        public String queryParams(String sql, String paramsJson) throws SQLException {
            return Db.this.queryParams(sql, paramsJson);
        }

        public String queryParamsTyped(String sql, String paramsJson) throws SQLException {
            return Db.this.queryParamsTyped(sql, paramsJson);
        }

        public Integer update(String sql) throws SQLException {
            return Db.this.update(sql);
        }

        public Integer updateParams(String sql, String paramsJson) throws SQLException {
            return Db.this.updateParams(sql, paramsJson);
        }

        public String getTables() throws SQLException {
            return Db.this.getTables();
        }

        public String getColumns(String table) throws SQLException {
            return Db.this.getColumns(table);
        }

        public void close() {
            Db.this.close();
        }
    }
}
