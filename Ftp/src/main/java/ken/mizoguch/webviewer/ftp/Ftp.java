package ken.mizoguch.webviewer.ftp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;

/**
 *
 * @author mizoguch-ken
 */
public class Ftp extends PluginSupport {

    private static final String FUNCTION_NAME = "ftp";
    public static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.ftp.allowRemoteOrigin";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Ftp.class);
    private static final int FTP_TIMEOUT_MILLIS = 30000;
    private static final int TEXT_MAX_LENGTH = 16 * 1024 * 1024;
    private static final long BINARY_MAX_BYTES = 128L * 1024L * 1024L;

    private Path webPath_;
    private final Object ftpLock_ = new Object();
    private volatile FTPClient ftpClient_;
    private int timeoutMillis_;
    private String controlEncoding_;
    private String newLineCharacter_;
    private volatile String lastError_;
    private final Gson gson_;
    private final JsApi jsApi_ = new JsApi();

    /**
     *
     */
    public Ftp() {
        webPath_ = null;
        ftpClient_ = new FTPClient();
        timeoutMillis_ = FTP_TIMEOUT_MILLIS;
        controlEncoding_ = null;
        newLineCharacter_ = "\n";
        gson_ = new Gson();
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
     * Returns a compact JSON status snapshot of current FTP connection and client configuration.
     *
     * @return JSON status object
     */
    public String status() {
        synchronized (ftpLock_) {
            JsonObject status = new JsonObject();
            status.addProperty("connected", ftpClient_.isConnected());
            status.addProperty("replyCode", ftpClient_.getReplyCode());
            status.addProperty("passiveMode",
                    ftpClient_.getDataConnectionMode() == FTPClient.PASSIVE_LOCAL_DATA_CONNECTION_MODE);
            status.addProperty("timeoutMillis", timeoutMillis_);
            status.addProperty("controlEncoding", controlEncoding_);
            status.addProperty("tls", ftpClient_ instanceof FTPSClient);
            status.addProperty("lastError", lastError_);
            return gson_.toJson(status);
        }
    }

    /**
     *
     * @param charset
     */
    public void charset(String charset) {
        try {
            if ((charset == null) || charset.isEmpty()) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return;
            }
            resolveCharset(charset);
        } catch (UnsupportedEncodingException ex) {
            logError(I18N.get(this, "ftp.arg.incorrect"));
            return;
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                // the encoding of the control connection is used when the client connects : it can
                // not be changed while the client is connected, the connection has to be opened
                // again
                logError(I18N.get(this, "ftp.charset.failed"));
                return;
            }
            controlEncoding_ = charset;
            ftpClient_.setControlEncoding(charset);
        }
    }

    /**
     *
     * @param millis connection/control/data timeout in milliseconds
     * @return true when valid
     */
    public Boolean setTimeout(int millis) {
        if (millis <= 0) {
            logError(I18N.get(this, "ftp.arg.incorrect"));
            return false;
        }
        synchronized (ftpLock_) {
            timeoutMillis_ = millis;
            applyTimeout();
        }
        return true;
    }

    /**
     *
     * @return configured timeout in milliseconds
     */
    public Integer getTimeout() {
        synchronized (ftpLock_) {
            return timeoutMillis_;
        }
    }

    private void applyTimeout() {
        ftpClient_.setDefaultTimeout(timeoutMillis_);
        ftpClient_.setConnectTimeout(timeoutMillis_);
        ftpClient_.setDataTimeout(Duration.ofMillis(timeoutMillis_));
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public Boolean binary() throws IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return false;
            }
            if (ftpClient_.setFileType(FTP.BINARY_FILE_TYPE)) {
                return true;
            }
            logError(I18N.get(this, "ftp.fileType.failed"));
            return false;
        }
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public Boolean ascii() throws IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return false;
            }
            if (ftpClient_.setFileType(FTP.ASCII_FILE_TYPE)) {
                return true;
            }
            logError(I18N.get(this, "ftp.fileType.failed"));
            return false;
        }
    }

    /**
     * open the FTP connection.<br>
     * A missing host is reported like a null one : open() never fails silently.
     *
     * @param host
     * @param username
     * @param password
     * @return
     * @throws java.io.IOException
     */
    public Boolean open(String host, String username, String password) throws IOException {
        return openConnection(host, -1, username, password, false, false);
    }

    /**
     * open an FTP connection to an explicit port
     *
     * @param host server host
     * @param port server port (1..65535)
     * @param username login username
     * @param password login password
     * @return true on login success
     * @throws java.io.IOException
     */
    public Boolean openWithPort(String host, int port, String username, String password) throws IOException {
        if ((port < 1) || (port > 65535)) {
            logError(I18N.get(this, "ftp.arg.incorrect"));
            return false;
        }
        return openConnection(host, port, username, password, false, false);
    }

    /**
     * open an FTPS (FTP over TLS) connection
     *
     * @param host server host
     * @param port server port (1..65535)
     * @param username login username
     * @param password login password
     * @param implicit true for implicit TLS, false for explicit TLS
     * @return true on login and data-protection setup success
     * @throws java.io.IOException
     */
    public Boolean openFtps(String host, int port, String username, String password, boolean implicit)
            throws IOException {
        if ((port < 1) || (port > 65535)) {
            logError(I18N.get(this, "ftp.arg.incorrect"));
            return false;
        }
        return openConnection(host, port, username, password, true, implicit);
    }

    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        logError(I18N.get(this, "ftp.origin.remoteBlocked"));
        return false;
    }

    private Boolean openConnection(String host, int port, String username, String password,
            boolean useTls, boolean implicit) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        if ((host == null) || host.isEmpty()) {
            logError(I18N.get(this, "ftp.arg.incorrect"));
            return false;
        }

        if (username == null) {
            username = "";
        }
        if (password == null) {
            password = "";
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                ftpClient_.disconnect();
            }
            if (useTls) {
                FTPSClient ftps = new FTPSClient(implicit);
                ftps.setEndpointCheckingEnabled(true);
                ftpClient_ = ftps;
            } else if (ftpClient_ instanceof FTPSClient) {
                ftpClient_ = new FTPClient();
            }
            if (controlEncoding_ != null) {
                ftpClient_.setControlEncoding(controlEncoding_);
            }
            applyTimeout();
            try {
                if (port > 0) {
                    ftpClient_.connect(host, port);
                } else {
                    ftpClient_.connect(host);
                }
                int replay = ftpClient_.getReplyCode();
                if (FTPReply.isPositiveCompletion(replay)) {
                    if (ftpClient_.login(username, password)) {
                        if (useTls && (ftpClient_ instanceof FTPSClient ftps)) {
                            ftps.execPBSZ(0L);
                            ftps.execPROT("P");
                        }
                        ftpClient_.setBufferSize(1024 * 1024);
                        lastError_ = null;
                        return true;
                    } else {
                        ftpClient_.disconnect();
                        logError(I18N.get(this, "ftp.login.failed"));
                    }
                } else {
                    ftpClient_.disconnect();
                    logError(I18N.get(this, "ftp.connect.failed"));
                }
            } catch (IOException ex) {
                // commons-net may leave the socket open when it refuses the greeting or login
                disconnectQuietly();
                logException(ex);
                throw ex;
            }
            return false;
        }
    }

    /**
     * Logs out and disconnects any active FTP connection while keeping client settings.
     *
     * @return {@code true} if an active connection was closed cleanly
     */
    public Boolean disconnect() {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                return false;
            }
            closeConnection();
            return !ftpClient_.isConnected();
        }
    }

    /**
     *
     * @return true when connected to the FTP server
     */
    public Boolean isConnected() {
        synchronized (ftpLock_) {
            return ftpClient_.isConnected();
        }
    }

    /**
     *
     * @return last numeric FTP reply code
     */
    public Integer replyCode() {
        synchronized (ftpLock_) {
            return ftpClient_.getReplyCode();
        }
    }

    /**
     *
     * @return last FTP reply string
     */
    public String replyString() {
        synchronized (ftpLock_) {
            return ftpClient_.getReplyString();
        }
    }

    /**
     *
     * @return
     */
    public String getNewLineCharacter() {
        synchronized (ftpLock_) {
            return newLineCharacter_;
        }
    }

    /**
     *
     * @param c
     */
    public void setNewLineCharacter(String c) {
        synchronized (ftpLock_) {
            newLineCharacter_ = (c != null) ? c : "\n";
        }
    }

    /**
     *
     * @return
     */
    public Boolean passive() {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                ftpClient_.enterLocalPassiveMode();
                return true;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @return true when switched to local active mode
     */
    public Boolean active() {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                ftpClient_.enterLocalActiveMode();
                return true;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @return true when server responds to NOOP
     * @throws java.io.IOException
     */
    public Boolean noop() throws IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return false;
            }
            return ftpClient_.sendNoOp();
        }
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public String ls() throws IOException {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                FTPFile[] files = ftpClient_.listFiles();
                return gson_.toJson(files);
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return null;
    }

    /**
     *
     * @param path remote directory or file pattern
     * @return JSON array of matching FTPFile metadata, or null on invalid state/argument
     * @throws java.io.IOException
     */
    public String lsDir(String path) throws IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return null;
            }
            if ((path == null) || path.isEmpty()) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return null;
            }
            FTPFile[] files = ftpClient_.listFiles(path);
            return gson_.toJson(files);
        }
    }

    /**
     * Lists normalized remote directory entries as a JSON array of
     * {@code {name, type, size, timestampMillis, link}}.
     *
     * @param path remote directory or pattern ({@code null}/empty lists current directory)
     * @return JSON array of entry descriptors, or {@code null} when not connected
     * @throws IOException on transfer/protocol failure
     */
    public String listEntries(String path) throws IOException {
        FTPFile[] files;
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return null;
            }
            files = ((path == null) || path.isEmpty())
                    ? ftpClient_.listFiles()
                    : ftpClient_.listFiles(path);
        }
        JsonArray entries = new JsonArray();
        if (files != null) {
            for (FTPFile file : files) {
                if (file == null) {
                    continue;
                }
                JsonObject obj = new JsonObject();
                obj.addProperty("name", file.getName());
                String type = file.isDirectory() ? "directory"
                        : (file.isSymbolicLink() ? "symlink" : (file.isFile() ? "file" : "unknown"));
                obj.addProperty("type", type);
                obj.addProperty("size", file.getSize());
                Calendar ts = file.getTimestamp();
                obj.addProperty("timestampMillis", (ts != null) ? ts.getTimeInMillis() : 0L);
                if (file.getLink() != null) {
                    obj.addProperty("link", file.getLink());
                }
                entries.add(obj);
            }
        }
        return gson_.toJson(entries);
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public String pwd() throws IOException {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                return ftpClient_.printWorkingDirectory();
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return null;
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Boolean cd(String path) throws IOException {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                if ((path == null) || path.isEmpty()) {
                    logError(I18N.get(this, "ftp.arg.incorrect"));
                    return false;
                }
                if (ftpClient_.changeWorkingDirectory(path)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.cd.failed"));
                return false;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Boolean mkdir(String path) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                if ((path == null) || path.isEmpty()) {
                    logError(I18N.get(this, "ftp.arg.incorrect"));
                    return false;
                }
                if (ftpClient_.makeDirectory(path)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.mkdir.failed"));
                return false;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @param path remote directory path
     * @return true when directory removed
     * @throws java.io.IOException
     */
    public Boolean rmdir(String path) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                if ((path == null) || path.isEmpty()) {
                    logError(I18N.get(this, "ftp.arg.incorrect"));
                    return false;
                }
                if (ftpClient_.removeDirectory(path)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.rmdir.failed"));
                return false;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Boolean delete(String path) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                if ((path == null) || path.isEmpty()) {
                    logError(I18N.get(this, "ftp.arg.incorrect"));
                    return false;
                }
                if (ftpClient_.deleteFile(path)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.delete.failed"));
                return false;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @param from
     * @param to
     * @return
     * @throws java.io.IOException
     */
    public Boolean rename(String from, String to) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                if ((from == null) || from.isEmpty() || (to == null) || to.isEmpty()) {
                    logError(I18N.get(this, "ftp.arg.incorrect"));
                    return false;
                }
                if (ftpClient_.rename(from, to)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.rename.failed"));
                return false;
            }
        }
        logError(I18N.get(this, "ftp.notConnected"));
        return false;
    }

    /**
     *
     * @param from
     * @param to
     * @return
     * @throws java.io.IOException
     */
    public Boolean get(String from, String to) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return null;
            }
            if ((from == null) || from.isEmpty()) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return null;
            }
            // the file of the computer is written in the directory of the page : a path which
            // leaves the directory is refused, so the page can not write an other file
            Path file = SandboxPath.resolve(webPath_, null, to);

            if (file == null) {
                logError(I18N.get(this, "ftp.path.incorrect", to));
                return null;
            }
            Path normalizedTarget = file.toAbsolutePath().normalize();
            if (isProtectedPluginsPath(normalizedTarget)) {
                logError(I18N.get(this, "ftp.path.incorrect", to));
                return null;
            }
            Path parent = normalizedTarget.getParent();
            if ((parent != null) && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            Path tmp = (parent != null)
                    ? Files.createTempFile(parent, ".ftpget-", ".tmp")
                    : Files.createTempFile(".ftpget-", ".tmp");
            try {
                InputStream stream = ftpClient_.retrieveFileStream(from);
                if (stream == null) {
                    logError(I18N.get(this, "ftp.get.failed"));
                    return null;
                }
                boolean aborted = false;
                try (InputStream input = stream;
                        OutputStream outputStream = Files.newOutputStream(tmp)) {
                    byte[] buffer = new byte[8192];
                    long total = 0L;
                    int n;
                    while ((n = input.read(buffer)) != -1) {
                        total += n;
                        if (total > BINARY_MAX_BYTES) {
                            logError(I18N.get(this, "ftp.file.tooLarge", to));
                            aborted = true;
                            break;
                        }
                        outputStream.write(buffer, 0, n);
                    }
                } catch (IOException ex) {
                    try {
                        ftpClient_.abort();
                    } catch (IOException suppressed) {
                        ex.addSuppressed(suppressed);
                    }
                    throw ex;
                }
                if (aborted) {
                    if (!ftpClient_.abort()) {
                        ftpClient_.completePendingCommand();
                    }
                    return null;
                }
                if (ftpClient_.completePendingCommand()) {
                    Files.move(tmp, normalizedTarget, StandardCopyOption.REPLACE_EXISTING);
                    return true;
                }
                logError(I18N.get(this, "ftp.get.failed"));
                return null;
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    /**
     *
     * @param from
     * @param to
     * @return
     * @throws java.io.IOException
     */
    public Boolean put(String from, String to) throws IOException {
        if (!requireLocalOrigin()) {
            return false;
        }
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return null;
            }
            if ((to == null) || to.isEmpty()) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return null;
            }
            // the file of the computer is read in the directory of the page : a path which
            // leaves the directory is refused, so the page can not read an other file
            Path file = SandboxPath.resolve(webPath_, null, from);

            if ((file == null) || isProtectedPluginsPath(file)) {
                logError(I18N.get(this, "ftp.path.incorrect", from));
                return null;
            }
            try (InputStream inputStream = Files.newInputStream(file)) {
                if (ftpClient_.storeFile(to, inputStream)) {
                    return true;
                }
                logError(I18N.get(this, "ftp.put.failed"));
            }
            return null;
        }
    }

    /**
     *
     * @param path
     * @param charset
     * @return
     * @throws java.io.UnsupportedEncodingException
     */
    public String readAsText(String path, String charset) throws UnsupportedEncodingException, IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return null;
            }
            if ((path == null) || path.isEmpty()) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return null;
            }
            Charset resolvedCharset = resolveCharset(charset);
            String newLine = newLineCharacter_;
            InputStream stream = ftpClient_.retrieveFileStream(path);
            if (stream == null) {
                logError(I18N.get(this, "ftp.get.failed"));
                return null;
            }
            String result = null;
            boolean aborted = false;
            try (BufferedReader bufferedReader = new BufferedReader(
                    new InputStreamReader(stream, resolvedCharset))) {
                StringBuilder stringBuilder = new StringBuilder();
                String line;
                boolean first = true;
                while ((line = bufferedReader.readLine()) != null) {
                    int added = (first ? 0 : newLine.length()) + line.length();
                    if ((stringBuilder.length() + added) > TEXT_MAX_LENGTH) {
                        logError(I18N.get(this, "ftp.file.tooLarge", path));
                        aborted = true;
                        break;
                    }
                    if (!first) {
                        // the lines are separated by the character of the page : the reader is
                        // not asked if it is ready, which does not tell where a line ends
                        stringBuilder.append(newLine);
                    }
                    first = false;
                    stringBuilder.append(line);
                }
                if (!aborted) {
                    result = stringBuilder.toString();
                }
            } catch (IOException ex) {
                try {
                    ftpClient_.abort();
                } catch (IOException suppressed) {
                    ex.addSuppressed(suppressed);
                }
                throw ex;
            }
            if (aborted) {
                if (!ftpClient_.abort()) {
                    ftpClient_.completePendingCommand();
                }
                return null;
            }
            if (ftpClient_.completePendingCommand()) {
                return result;
            }
            logError(I18N.get(this, "ftp.get.failed"));
            return null;
        }
    }

    /**
     *
     * @param path
     * @param text
     * @param charset
     * @return
     * @throws java.io.IOException
     */
    public Boolean writeAsText(String path, String text, String charset) throws IOException {
        synchronized (ftpLock_) {
            if (!ftpClient_.isConnected()) {
                logError(I18N.get(this, "ftp.notConnected"));
                return false;
            }
            if ((path == null) || path.isEmpty() || (text == null)) {
                logError(I18N.get(this, "ftp.arg.incorrect"));
                return false;
            }
            String newLine = newLineCharacter_;
            if ((text.length() > TEXT_MAX_LENGTH)
                    || (computeExpandedTextLength(text, newLine, TEXT_MAX_LENGTH) < 0)) {
                logError(I18N.get(this, "ftp.file.tooLarge", path));
                return false;
            }
            Charset resolvedCharset = resolveCharset(charset);
            OutputStream stream = ftpClient_.storeFileStream(path);
            if (stream == null) {
                logError(I18N.get(this, "ftp.put.failed"));
                return false;
            }
            boolean completed = false;
            IOException primaryError = null;
            try {
                try (OutputStreamWriter outputStreamWriter = new OutputStreamWriter(stream,
                        resolvedCharset);
                        BufferedReader bufferedReader = new BufferedReader(new StringReader(text))) {
                    String line;
                    boolean first = true;
                    while ((line = bufferedReader.readLine()) != null) {
                        if (!first) {
                            // the lines are separated by the character of the page : the reader is
                            // not asked if it is ready, which does not tell where a line ends
                            outputStreamWriter.write(newLine);
                        }
                        first = false;
                        outputStreamWriter.write(line);
                    }
                }
            } catch (IOException ex) {
                primaryError = ex;
                throw ex;
            } finally {
                try {
                    completed = ftpClient_.completePendingCommand();
                } catch (IOException ex) {
                    if (primaryError != null) {
                        primaryError.addSuppressed(ex);
                    } else {
                        throw ex;
                    }
                }
            }
            if (completed) {
                return true;
            }
            logError(I18N.get(this, "ftp.put.failed"));
            return false;
        }
    }

    private boolean isProtectedPluginsPath(Path target) {
        if ((target == null) || (webPath_ == null)) {
            return false;
        }
        Path normalizedTarget = target.toAbsolutePath().normalize();
        Path pluginsDir = webPath_.toAbsolutePath().normalize().resolve("plugins").normalize();
        if (normalizedTarget.equals(pluginsDir) || normalizedTarget.startsWith(pluginsDir)) {
            return true;
        }
        if (Files.exists(pluginsDir, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Path realPlugins = pluginsDir.toRealPath();
                Path realTarget = resolveRealAgainstExistingAncestor(normalizedTarget);
                if ((realTarget == null) || realTarget.equals(realPlugins) || realTarget.startsWith(realPlugins)) {
                    return true;
                }
            } catch (IOException ex) {
                return true;
            }
        }
        return false;
    }

    private static Path resolveRealAgainstExistingAncestor(Path target) throws IOException {
        Path current = target;
        List<Path> tail = new ArrayList<>();
        while ((current != null) && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            Path fileName = current.getFileName();
            if (fileName != null) {
                tail.add(fileName);
            }
            current = current.getParent();
        }
        if (current == null) {
            return null;
        }
        Path resolved = current.toRealPath();
        for (int i = tail.size() - 1; i >= 0; i--) {
            resolved = resolved.resolve(tail.get(i));
        }
        return resolved.normalize();
    }

    private static int computeExpandedTextLength(String text, String newLine, int maxLength) throws IOException {
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            int total = 0;
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                int added = (first ? 0 : newLine.length()) + line.length();
                if (added > (maxLength - total)) {
                    return -1;
                }
                total += added;
                first = false;
            }
            return total;
        }
    }

    private static Charset resolveCharset(String charset) throws UnsupportedEncodingException {
        if (charset == null) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(charset);
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ex) {
            UnsupportedEncodingException err = new UnsupportedEncodingException(charset);
            err.initCause(ex);
            throw err;
        }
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
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        webPath_ = webPath();
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    /**
     * free the client without reporting the errors of its own teardown
     */
    private void disconnectQuietly() {
        try {
            ftpClient_.disconnect();
        } catch (IOException ex) {
        }
    }

    private void closeConnection() {
        synchronized (ftpLock_) {
            if (ftpClient_.isConnected()) {
                try {
                    if (!ftpClient_.logout()) {
                        logError(I18N.get(this, "ftp.logout.failed"));
                    }
                } catch (IOException ex) {
                    logException(ex);
                } finally {
                    try {
                        ftpClient_.disconnect();
                    } catch (IOException ex) {
                        logException(ex);
                    }
                }
            }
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
            Ftp.this.licenses();
        }

        public String lastError() {
            return Ftp.this.lastError();
        }

        public String status() {
            return Ftp.this.status();
        }

        public void charset(String charset) {
            Ftp.this.charset(charset);
        }

        public Boolean setTimeout(int millis) {
            return Ftp.this.setTimeout(millis);
        }

        public Integer getTimeout() {
            return Ftp.this.getTimeout();
        }

        public Boolean binary() throws IOException {
            return Ftp.this.binary();
        }

        public Boolean ascii() throws IOException {
            return Ftp.this.ascii();
        }

        public Boolean open(String host, String username, String password) throws IOException {
            return Ftp.this.open(host, username, password);
        }

        public Boolean openWithPort(String host, int port, String username, String password) throws IOException {
            return Ftp.this.openWithPort(host, port, username, password);
        }

        public Boolean openFtps(String host, int port, String username, String password, boolean implicit)
                throws IOException {
            return Ftp.this.openFtps(host, port, username, password, implicit);
        }

        public Boolean disconnect() {
            return Ftp.this.disconnect();
        }

        public Boolean isConnected() {
            return Ftp.this.isConnected();
        }

        public Integer replyCode() {
            return Ftp.this.replyCode();
        }

        public String replyString() {
            return Ftp.this.replyString();
        }

        public String getNewLineCharacter() {
            return Ftp.this.getNewLineCharacter();
        }

        public void setNewLineCharacter(String c) {
            Ftp.this.setNewLineCharacter(c);
        }

        public Boolean passive() {
            return Ftp.this.passive();
        }

        public Boolean active() {
            return Ftp.this.active();
        }

        public Boolean noop() throws IOException {
            return Ftp.this.noop();
        }

        public String ls() throws IOException {
            return Ftp.this.ls();
        }

        public String lsDir(String path) throws IOException {
            return Ftp.this.lsDir(path);
        }

        public String listEntries(String path) throws IOException {
            return Ftp.this.listEntries(path);
        }

        public String pwd() throws IOException {
            return Ftp.this.pwd();
        }

        public Boolean cd(String path) throws IOException {
            return Ftp.this.cd(path);
        }

        public Boolean mkdir(String path) throws IOException {
            return Ftp.this.mkdir(path);
        }

        public Boolean rmdir(String path) throws IOException {
            return Ftp.this.rmdir(path);
        }

        public Boolean delete(String path) throws IOException {
            return Ftp.this.delete(path);
        }

        public Boolean rename(String from, String to) throws IOException {
            return Ftp.this.rename(from, to);
        }

        public Boolean get(String from, String to) throws IOException {
            return Ftp.this.get(from, to);
        }

        public Boolean put(String from, String to) throws IOException {
            return Ftp.this.put(from, to);
        }

        public String readAsText(String path, String charset) throws UnsupportedEncodingException, IOException {
            return Ftp.this.readAsText(path, charset);
        }

        public Boolean writeAsText(String path, String text, String charset) throws IOException {
            return Ftp.this.writeAsText(path, text, charset);
        }

        public void close() {
            Ftp.this.close();
        }
    }
}
