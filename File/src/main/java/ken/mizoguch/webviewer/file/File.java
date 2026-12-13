package ken.mizoguch.webviewer.file;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import javafx.concurrent.Worker;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;

/**
 *
 * @author mizoguch-ken
 */
public class File extends PluginSupport {

    private static final String FUNCTION_NAME = "file";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(File.class);
    private static final int BINARY_MAX_BYTES = 16 * 1024 * 1024;

    private Stage stage_;
    private Path webPath_;
    private Path directory_;
    private BufferedReader reader_;
    private OutputStreamWriter writer_;
    private String newLineCharacter_;
    private final Set<Path> approvedPaths_ = ConcurrentHashMap.newKeySet();
    private final Set<Path> approvedDirs_ = ConcurrentHashMap.newKeySet();
    private final Object pageStateLock_ = new Object();
    private boolean pageWasReady_;
    private volatile String lastError_;
    private final Gson gson_ = new Gson();
    private final JsApi jsApi_ = new JsApi();

    /**
     *
     */
    public File() {
        stage_ = null;
        webPath_ = null;
        directory_ = null;
        reader_ = null;
        writer_ = null;
        newLineCharacter_ = "\n";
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
     * Returns a compact JSON status snapshot of current working directory and session approvals.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        status.addProperty("currentDir", (directory_ != null) ? directory_.toString() : null);
        status.addProperty("approvedFileCount", approvedPaths_.size());
        status.addProperty("approvedDirCount", approvedDirs_.size());
        status.addProperty("lastError", lastError_);
        return gson_.toJson(status);
    }

    /**
     *
     * @return
     */
    public String getNewLineCharacter() {
        return newLineCharacter_;
    }

    /**
     *
     * @param c
     */
    public void setNewLineCharacter(String c) {
        newLineCharacter_ = (c != null) ? c : "\n";
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Boolean createNewFile(String path) throws IOException {
        Files.createFile(getWritePath(path, true));
        return true;
    }

    /**
     *
     * @param path
     * @return
     */
    public Boolean exists(String path) {
        Path file = getStringToPath(path);

        return (file != null) && Files.exists(file);
    }

    /**
     *
     * @return current working directory path, or null when uninitialized
     */
    public String pwd() {
        return (directory_ != null) ? directory_.toString() : null;
    }

    /**
     *
     * @param path path to check
     * @return true when path is an existing directory inside allowed paths
     */
    public Boolean isDirectory(String path) {
        Path file = getStringToPath(path);

        return (file != null) && Files.isDirectory(file);
    }

    /**
     *
     * @param path path to check
     * @return true when path is an existing regular file inside allowed paths
     */
    public Boolean isFile(String path) {
        Path file = getStringToPath(path);

        return (file != null) && Files.isRegularFile(file);
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public String ls() throws IOException {
        List<String> files = new ArrayList<>();

        if (directory_ == null) {
            return gson_.toJson(files);
        }
        // the list of the directory is closed when it is read : the handle of the directory is
        // not left open by the plug-in
        try (Stream<Path> list = Files.list(directory_)) {
            list.filter(entry -> !isProtectedPluginsPath(entry))
                    .forEach(file -> files.add(file.getFileName().toString()));
        }
        return gson_.toJson(files);
    }

    /**
     *
     * @param path directory path to list
     * @return JSON array of entry names
     * @throws java.io.IOException
     */
    public String lsDir(String path) throws IOException {
        Path dir = getPath(path);
        if (!Files.isDirectory(dir)) {
            throw new IOException(I18N.get(this, "file.notDirectory", path));
        }
        List<String> files = new ArrayList<>();
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(entry -> !isProtectedPluginsPath(entry))
                    .forEach(file -> files.add(file.getFileName().toString()));
        }
        return gson_.toJson(files);
    }

    /**
     * Lists directory entries with metadata as a JSON array of
     * {@code {name, isFile, isDirectory, size, lastModifiedMillis}}.
     *
     * @param path directory path (null/empty uses current directory)
     * @return JSON array of entry descriptors
     * @throws IOException if directory cannot be listed
     */
    public String lsDetail(String path) throws IOException {
        Path dir = ((path == null) || path.trim().isEmpty()) ? directory_ : getPath(path);
        if ((dir == null) || !Files.isDirectory(dir)) {
            throw new IOException(I18N.get(this, "file.notDirectory", path));
        }
        JsonArray entries = new JsonArray();
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(entry -> !isProtectedPluginsPath(entry)).forEach(entry -> {
                JsonObject obj = new JsonObject();
                boolean isFile = Files.isRegularFile(entry);
                boolean isDirectory = Files.isDirectory(entry);
                long fileSize = 0L;
                long modifiedMillis = 0L;
                try {
                    if (isFile) {
                        fileSize = Files.size(entry);
                    }
                    modifiedMillis = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis();
                } catch (IOException ignore) {
                }
                obj.addProperty("name", entry.getFileName().toString());
                obj.addProperty("isFile", isFile);
                obj.addProperty("isDirectory", isDirectory);
                obj.addProperty("size", fileSize);
                obj.addProperty("lastModifiedMillis", modifiedMillis);
                entries.add(obj);
            });
        }
        return gson_.toJson(entries);
    }

    /**
     *
     * @param src
     * @param dst
     * @return
     * @throws java.io.IOException
     */
    public String mv(String src, String dst) throws IOException {
        return Files.move(getWritePath(src, true), getWritePath(dst, true)).toString();
    }

    /**
     *
     * @param src source file path
     * @param dst destination file path
     * @return destination path string
     * @throws java.io.IOException
     */
    public String cp(String src, String dst) throws IOException {
        Path source = getPath(src);
        if (!Files.isRegularFile(source)) {
            throw new IOException(I18N.get(this, "file.notRegular", src));
        }
        return Files.copy(source, getWritePath(dst, true), StandardCopyOption.REPLACE_EXISTING).toString();
    }

    /**
     *
     * @param path
     * @return
     */
    public String cd(String path) {
        Path file = getStringToPath(path);

        if (file != null) {
            if (Files.isDirectory(file)) {
                directory_ = file;
            } else {
                logError(I18N.get(this, "file.path.incorrect", path));
            }
        }
        return (directory_ != null) ? directory_.toString() : null;
    }

    /**
     *
     * @param path
     * @param time
     * @return
     * @throws java.io.IOException
     */
    public String touch(String path, long time) throws IOException {
        return Files.setLastModifiedTime(getWritePath(path, true), FileTime.fromMillis(time)).toString();
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public String mkdir(String path) throws IOException {
        return Files.createDirectories(getWritePath(path, true)).toString();
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Boolean rm(String path) throws IOException {
        Path file = getPath(path);
        if (isProtectedWriteTarget(file, true)) {
            logError(I18N.get(this, "file.path.incorrect", path));
            return false;
        }
        Path root = (webPath_ != null) ? webPath_.toAbsolutePath().normalize() : null;
        if (Files.deleteIfExists(file)) {
            // the deleted file can be the current directory of the plug-in
            while ((directory_ != null) && !Files.exists(directory_)) {
                directory_ = directory_.getParent();
            }
            if ((directory_ == null) || !isCurrentDirectoryPermitted(directory_, root)) {
                directory_ = webPath_;
            }
            return true;
        }
        return false;
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Long lastModifiedDate(String path) throws IOException {
        return Files.getLastModifiedTime(getPath(path)).toMillis();
    }

    /**
     *
     * @param path
     * @return
     */
    public String name(String path) {
        Path file = getStringToPath(path);
        Path fileName = (file != null) ? file.getFileName() : null;

        // the name of a path which can not be used is empty for the page
        return (fileName != null) ? fileName.toString() : "";
    }

    /**
     *
     * @param path
     * @return
     */
    public String path(String path) {
        Path file = getStringToPath(path);

        if (file == null) {
            return null;
        }
        return file.toString();
    }

    /**
     *
     * @param path
     * @return
     */
    public String type(String path) {
        Path file = getStringToPath(path);
        Path fileName = (file != null) ? file.getFileName() : null;

        if (fileName == null) {
            return null;
        }
        return URLConnection.guessContentTypeFromName(fileName.toString());
    }

    /**
     *
     * @param path
     * @return
     * @throws java.io.IOException
     */
    public Long size(String path) throws IOException {
        return Files.size(getPath(path));
    }

    /**
     *
     * @param title
     * @param description
     * @param extensions
     * @return
     */
    public String openDialog(String title, String description, String extensions) {
        return showChooser(title, description, extensions, false);
    }

    /**
     *
     * @param title
     * @param description
     * @param extensions
     * @return
     */
    public String saveDialog(String title, String description, String extensions) {
        return showChooser(title, description, extensions, true);
    }

    /**
     * Shows a multi-file open dialog, approving every selected file for the current page session.
     *
     * @param title dialog title
     * @param initialDir initial directory (within sandbox or approved dirs; falls back to current dir)
     * @param extensions comma/semicolon separated glob filters (e.g. {@code "*.txt,*.csv"})
     * @return JSON array of selected absolute file paths, or {@code null} when canceled
     */
    public String openMultiDialog(String title, String initialDir, String extensions) {
        FileChooser fileChooser = new FileChooser();
        if (title != null) {
            fileChooser.setTitle(title);
        }
        applyExtensionFilters(fileChooser, extensions, extensions);
        Path init = resolveInitialDirectory(initialDir);
        if (init != null) {
            fileChooser.setInitialDirectory(init.toFile());
        }
        List<java.io.File> chosen = fileChooser.showOpenMultipleDialog(stage_);
        if ((chosen == null) || chosen.isEmpty()) {
            return null;
        }
        JsonArray results = new JsonArray();
        for (java.io.File entry : chosen) {
            if (entry != null) {
                Path p = entry.toPath().toAbsolutePath().normalize();
                approvePath(p);
                results.add(p.toString());
            }
        }
        return (results.size() == 0) ? null : gson_.toJson(results);
    }

    /**
     * Shows a directory selection dialog, approving the chosen directory tree for the current page session.
     *
     * @param title dialog title
     * @param initialDir initial directory (within sandbox or approved dirs; falls back to current dir)
     * @return selected absolute directory path, or {@code null} when canceled
     */
    public String directoryDialog(String title, String initialDir) {
        DirectoryChooser chooser = new DirectoryChooser();
        if (title != null) {
            chooser.setTitle(title);
        }
        Path init = resolveInitialDirectory(initialDir);
        if (init != null) {
            chooser.setInitialDirectory(init.toFile());
        }
        java.io.File chosen = chooser.showDialog(stage_);
        if (chosen != null) {
            Path dir = chosen.toPath().toAbsolutePath().normalize();
            approveDirectory(dir);
            return dir.toString();
        }
        return null;
    }

    /**
     * Returns file/directory metadata as a JSON object, or {@code null} if invalid or disallowed.
     *
     * @param path file or directory path
     * @return JSON metadata object or {@code null}
     */
    public String stat(String path) {
        Path target = getStringToPath(path);
        if (target == null) {
            return null;
        }
        JsonObject obj = new JsonObject();
        boolean sym = Files.isSymbolicLink(target);
        boolean exists = sym || Files.exists(target);
        boolean isFile = Files.isRegularFile(target);
        boolean isDirectory = Files.isDirectory(target);
        long fileSize = 0L;
        long modifiedMillis = 0L;
        if (exists) {
            try {
                if (isFile) {
                    fileSize = Files.size(target);
                }
                modifiedMillis = Files.getLastModifiedTime(target, LinkOption.NOFOLLOW_LINKS).toMillis();
            } catch (IOException ex) {
                logException(ex);
            }
        }
        obj.addProperty("exists", exists);
        obj.addProperty("isFile", isFile);
        obj.addProperty("isDirectory", isDirectory);
        obj.addProperty("isSymbolicLink", sym);
        obj.addProperty("size", fileSize);
        obj.addProperty("lastModifiedMillis", modifiedMillis);
        obj.addProperty("readable", Files.isReadable(target));
        obj.addProperty("writable", Files.isWritable(target));
        obj.addProperty("name", (target.getFileName() != null) ? target.getFileName().toString() : target.toString());
        return gson_.toJson(obj);
    }

    private String showChooser(String title, String description, String extensions, boolean save) {
        FileChooser fileChooser = new FileChooser();

        if (title != null) {
            fileChooser.setTitle(title);
        }
        applyExtensionFilters(fileChooser, description, extensions);
        Path init = resolveInitialDirectory(null);
        if (init != null) {
            fileChooser.setInitialDirectory(init.toFile());
        }

        java.io.File file = save
                ? fileChooser.showSaveDialog(stage_)
                : fileChooser.showOpenDialog(stage_);
        if (file != null) {
            Path chosen = file.toPath().toAbsolutePath().normalize();
            approvePath(chosen);
            return chosen.toString();
        }
        return null;
    }

    private void applyExtensionFilters(FileChooser fileChooser, String description, String extensions) {
        if ((extensions == null) || extensions.trim().isEmpty()) {
            return;
        }
        List<String> patterns = new ArrayList<>();
        for (String token : extensions.split("[,;]")) {
            String t = token.trim();
            if (!t.isEmpty()) {
                patterns.add(t);
            }
        }
        if (!patterns.isEmpty()) {
            String desc = ((description != null) && !description.trim().isEmpty())
                    ? description
                    : String.join(", ", patterns);
            fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(desc, patterns));
        }
    }

    private Path resolveInitialDirectory(String initialDir) {
        if ((initialDir != null) && !initialDir.trim().isEmpty()) {
            Path candidate = resolveSandboxedPath(initialDir);
            if (candidate == null) {
                candidate = resolveApprovedPath(initialDir);
            }
            if ((candidate != null) && Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return ((directory_ != null) && Files.isDirectory(directory_)) ? directory_ : null;
    }

    /**
     * grant per-session access to a user-selected file path
     *
     * @param path path chosen via file dialog
     */
    void approvePath(Path path) {
        if (path != null) {
            approvedPaths_.add(path.toAbsolutePath().normalize());
        }
    }

    /**
     * grant per-session access to a user-selected directory subtree
     *
     * @param dir directory chosen via directory dialog
     */
    void approveDirectory(Path dir) {
        if (dir != null) {
            approvedDirs_.add(dir.toAbsolutePath().normalize());
        }
    }

    /**
     *
     * @param path
     * @param charset
     * @return
     * @throws java.io.IOException
     */
    public String readAsText(String path, String charset) throws IOException {
        Path file = getPath(path);
        Charset resolvedCharset = resolveCharset(charset);

        try (BufferedReader bufferedReader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(file), resolvedCharset))) {
            StringBuilder stringBuilder = new StringBuilder();
            String line;
            boolean first = true;
            while ((line = bufferedReader.readLine()) != null) {
                int added = (first ? 0 : newLineCharacter_.length()) + line.length();
                if ((stringBuilder.length() + added) > TEXT_MAX_LENGTH) {
                    // the text of a page is used in the javascript of the page : an
                    // abnormal length is refused instead of filling the memory
                    logError(I18N.get(this, "file.text.tooLong", path));
                    return null;
                }
                if (!first) {
                    // the lines of the file are separated by the character of the page : the
                    // reader is not asked if it is ready, which does not tell where a line ends
                    stringBuilder.append(newLineCharacter_);
                }
                first = false;
                stringBuilder.append(line);
            }
            return stringBuilder.toString();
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
        return writeText(path, text, charset, false);
    }

    /**
     *
     * @param path target file path
     * @param text text content to append
     * @param charset character encoding name, or null for UTF-8
     * @return true when appended
     * @throws java.io.IOException
     */
    public Boolean appendAsText(String path, String text, String charset) throws IOException {
        return writeText(path, text, charset, true);
    }

    private Boolean writeText(String path, String text, String charset, boolean append) throws IOException {
        Path file = getWritePath(path, true);

        if (text == null) {
            logError(I18N.get(this, "file.content.incorrect", path));
            return false;
        }
        if (text.length() > TEXT_MAX_LENGTH) {
            logError(I18N.get(this, "file.text.tooLong", path));
            return false;
        }
        Charset resolvedCharset = resolveCharset(charset);
        try (OutputStreamWriter outputStreamWriter = new OutputStreamWriter(
                append
                        ? Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                        : Files.newOutputStream(file),
                resolvedCharset);
                BufferedReader bufferedReader = new BufferedReader(new StringReader(text))) {
            String line;
            boolean first = true;
            while ((line = bufferedReader.readLine()) != null) {
                if (!first) {
                    // the lines of the file are separated by the character of the page : the
                    // reader is not asked if it is ready, which does not tell where a line ends
                    outputStreamWriter.write(newLineCharacter_);
                }
                first = false;
                outputStreamWriter.write(line);
            }
            outputStreamWriter.flush();
            return true;
        }
    }

    /**
     * read a binary file encoded as Base64 string
     *
     * @param path file path
     * @return Base64 encoded contents, or null if not a regular file or exceeds size cap
     * @throws java.io.IOException
     */
    public String readAsBase64(String path) throws IOException {
        Path file = getPath(path);
        if (!Files.isRegularFile(file)) {
            logError(I18N.get(this, "file.path.incorrect", path));
            return null;
        }
        long length = Files.size(file);
        if (length > BINARY_MAX_BYTES) {
            logError(I18N.get(this, "file.tooLarge", path));
            return null;
        }
        return Base64.getEncoder().encodeToString(Files.readAllBytes(file));
    }

    /**
     * write Base64 encoded binary content to a file
     *
     * @param path file path
     * @param base64 Base64 encoded payload
     * @return true when written
     * @throws java.io.IOException
     */
    public Boolean writeAsBase64(String path, String base64) throws IOException {
        Path file = getWritePath(path, true);
        if (base64 == null) {
            logError(I18N.get(this, "file.content.incorrect", path));
            return false;
        }
        if (base64.length() > (BINARY_MAX_BYTES * 2L)) {
            logError(I18N.get(this, "file.tooLarge", path));
            return false;
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException ex) {
            logError(I18N.get(this, "file.content.incorrect", path));
            return false;
        }
        if (bytes.length > BINARY_MAX_BYTES) {
            logError(I18N.get(this, "file.tooLarge", path));
            return false;
        }
        Files.write(file, bytes);
        return true;
    }

    /**
     *
     * @param path
     * @param charset
     * @return
     * @throws java.io.IOException
     */
    public Boolean reader(String path, String charset) throws IOException {
        Path file = getPath(path);
        Charset resolvedCharset = resolveCharset(charset);

        closeReader();
        reader_ = new BufferedReader(new InputStreamReader(Files.newInputStream(file), resolvedCharset));
        return true;
    }

    /**
     *
     * @return @throws java.io.IOException
     */
    public String readerReadLine() throws IOException {
        if (reader_ != null) {
            String line = reader_.readLine();
            if (line == null) {
                closeReader();
            }
            return line;
        }
        return null;
    }

    /**
     * close the active line reader
     */
    public void readerClose() {
        closeReader();
    }

    /**
     *
     * @param path
     * @param charset
     * @return
     * @throws java.io.IOException
     */
    public Boolean writer(String path, String charset) throws IOException {
        return openWriter(path, charset, false);
    }

    /**
     * open the active writer in append mode
     *
     * @param path target file path
     * @param charset character encoding name, or null for UTF-8
     * @return true when opened
     * @throws java.io.IOException
     */
    public Boolean writerAppend(String path, String charset) throws IOException {
        return openWriter(path, charset, true);
    }

    private Boolean openWriter(String path, String charset, boolean append) throws IOException {
        Path file = getWritePath(path, true);
        Charset resolvedCharset = resolveCharset(charset);

        closeWriter();
        writer_ = new OutputStreamWriter(
                append
                        ? Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                        : Files.newOutputStream(file),
                resolvedCharset);
        return true;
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

    /**
     * write raw text without appending a newline
     *
     * @param text text to write
     * @return true when written
     * @throws java.io.IOException
     */
    public Boolean writerWrite(String text) throws IOException {
        if (writer_ != null) {
            writer_.write((text != null) ? text : "");
            writer_.flush();
            return true;
        }
        return false;
    }

    /**
     *
     * @param text
     * @return
     * @throws java.io.IOException
     */
    public Boolean writerWriteLine(String text) throws IOException {
        if (writer_ != null) {
            writer_.write((text != null) ? text : "");
            writer_.write(newLineCharacter_);
            // the page reads what it writes : the buffer is flushed at every line
            writer_.flush();
            return true;
        }
        return false;
    }

    /**
     * flush the active writer buffer
     *
     * @return true when flushed
     * @throws java.io.IOException
     */
    public Boolean writerFlush() throws IOException {
        if (writer_ != null) {
            writer_.flush();
            return true;
        }
        return false;
    }

    /**
     * close the active line writer
     */
    public void writerClose() {
        closeWriter();
    }

    /**
     * maximum length of the text read or written by the page
     */
    private static final int TEXT_MAX_LENGTH = 8 * 1024 * 1024;

    /**
     * path used by a file operation of the page
     *
     * @param path
     * @return the path to use
     * @throws java.io.IOException when the path can not be used
     */
    private Path getPath(String path) throws IOException {
        Path file = getStringToPath(path);

        if (file == null) {
            throw new IOException(I18N.get(this, "file.path.incorrect", path));
        }
        return file;
    }

    private Path getWritePath(String path, boolean rejectProtectedRoots) throws IOException {
        Path file = getPath(path);
        if (isProtectedWriteTarget(file, rejectProtectedRoots)) {
            logError(I18N.get(this, "file.path.incorrect", path));
            throw new IOException(I18N.get(this, "file.path.incorrect", path));
        }
        return file;
    }

    private boolean isProtectedWriteTarget(Path file, boolean rejectProtectedRoots) {
        Path normalized = file.toAbsolutePath().normalize();
        Path webRoot = (webPath_ != null) ? webPath_.toAbsolutePath().normalize() : null;
        if (rejectProtectedRoots
                && (((webRoot != null) && normalized.equals(webRoot)) || approvedDirs_.contains(normalized))) {
            return true;
        }
        return isProtectedPluginsPath(normalized);
    }

    private boolean isProtectedPluginsPath(Path file) {
        if ((file == null) || (webPath_ == null)) {
            return false;
        }
        Path normalized = file.toAbsolutePath().normalize();
        Path pluginsDir = webPath_.toAbsolutePath().normalize().resolve("plugins").normalize();
        if (normalized.equals(pluginsDir) || normalized.startsWith(pluginsDir)) {
            return true;
        }
        if (Files.exists(pluginsDir, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Path realPlugins = pluginsDir.toRealPath();
                Path realTarget = resolveRealAgainstExistingAncestor(normalized);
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

    /**
     * close the reader of a file : the reader is left null when it is closed
     */
    private void closeReader() {
        if (reader_ != null) {
            try {
                reader_.close();
            } catch (IOException ex) {
                logException(ex);
            }
            reader_ = null;
        }
    }

    /**
     * close the writer of a file : the writer is left null when it is closed
     */
    private void closeWriter() {
        if (writer_ != null) {
            try {
                writer_.close();
            } catch (IOException ex) {
                logException(ex);
            }
            writer_ = null;
        }
    }

    /**
     * path of a file given by the javascript of the page : a path which starts with "~" is
     * used from the directory of the web page, an other path is used from the current
     * directory of the plug-in. A path which leaves these directories is refused, so that
     * the page can not reach the other files of the computer
     *
     * @param path
     * @return the path to use, null when the path can not be used
     */
    private Path getStringToPath(String path) {
        Path file = resolveSandboxedPath(path);
        if (file == null) {
            file = resolveApprovedPath(path);
        }
        if (file == null) {
            logError(I18N.get(this, "file.path.incorrect", path));
        }
        return file;
    }

    private Path resolveSandboxedPath(String path) {
        if ((path == null) || path.trim().isEmpty()) {
            return null;
        }
        String trimmed = path.trim();
        if (trimmed.startsWith("~")) {
            Path sandboxed = SandboxPath.resolve(webPath_, webPath_, trimmed);
            return ((sandboxed == null) || isProtectedPluginsPath(sandboxed)) ? null : sandboxed;
        }
        if (directory_ == null) {
            return null;
        }
        Path root = (webPath_ != null) ? webPath_.toAbsolutePath().normalize()
                : directory_.toAbsolutePath().normalize();
        Path currentDir = directory_.toAbsolutePath().normalize();
        Path resolved;
        try {
            Path candidate = Paths.get(trimmed);
            if (candidate.isAbsolute()) {
                Path sandboxed = SandboxPath.resolve(root, webPath_, trimmed);
                return ((sandboxed == null) || isProtectedPluginsPath(sandboxed)) ? null : sandboxed;
            }
            resolved = currentDir.resolve(candidate).normalize();
        } catch (InvalidPathException ex) {
            return null;
        }
        if (!resolved.startsWith(root)) {
            return null;
        }
        String relative = root.equals(resolved) ? "." : root.relativize(resolved).toString();
        Path sandboxed = SandboxPath.resolve(root, webPath_, relative);
        return ((sandboxed == null) || isProtectedPluginsPath(sandboxed)) ? null : sandboxed;
    }

    private Path resolveApprovedPath(String path) {
        if ((path == null) || path.trim().isEmpty()
                || (approvedPaths_.isEmpty() && approvedDirs_.isEmpty())) {
            return null;
        }
        String trimmed = path.trim();
        if (trimmed.startsWith("~")) {
            return null;
        }
        try {
            Path candidate = Paths.get(trimmed);
            if (candidate.isAbsolute()) {
                Path normalized = candidate.toAbsolutePath().normalize();
                if (approvedPaths_.contains(normalized)) {
                    return isProtectedPluginsPath(normalized) ? null : normalized;
                }
                for (Path dir : approvedDirs_) {
                    if (normalized.startsWith(dir)) {
                        String rel = dir.equals(normalized) ? "." : dir.relativize(normalized).toString();
                        Path checked = SandboxPath.resolve(dir, dir, rel);
                        if (checked != null) {
                            return isProtectedPluginsPath(checked) ? null : checked;
                        }
                    }
                }
                return null;
            }
            if (directory_ != null) {
                Path currentDir = directory_.toAbsolutePath().normalize();
                for (Path dir : approvedDirs_) {
                    if (currentDir.startsWith(dir)) {
                        Path target = currentDir.resolve(candidate).normalize();
                        if (target.startsWith(dir)) {
                            String rel = dir.equals(target) ? "." : dir.relativize(target).toString();
                            Path checked = SandboxPath.resolve(dir, dir, rel);
                            if (checked != null) {
                                return isProtectedPluginsPath(checked) ? null : checked;
                            }
                        }
                    }
                }
            }
            return null;
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    private boolean isCurrentDirectoryPermitted(Path dir, Path root) {
        Path normalized = dir.toAbsolutePath().normalize();
        if ((root != null) && normalized.startsWith(root)) {
            return true;
        }
        for (Path approvedDir : approvedDirs_) {
            if (normalized.startsWith(approvedDir)) {
                return true;
            }
        }
        return false;
    }

    private void clearApprovalsAndResetOutsideDir() {
        approvedPaths_.clear();
        approvedDirs_.clear();
        if ((directory_ != null) && (webPath_ != null)) {
            Path webRoot = webPath_.toAbsolutePath().normalize();
            if (!directory_.toAbsolutePath().normalize().startsWith(webRoot)) {
                directory_ = webPath_;
            }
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
        stage_ = stage();
        webPath_ = webPath();
        directory_ = webPath_;
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public void state(Worker.State state) {
        synchronized (pageStateLock_) {
            if (state == Worker.State.SUCCEEDED) {
                pageWasReady_ = true;
            } else if (pageWasReady_
                    && ((state == Worker.State.SCHEDULED) || (state == Worker.State.RUNNING))) {
                closeReader();
                closeWriter();
                clearApprovalsAndResetOutsideDir();
                pageWasReady_ = false;
            }
        }
    }

    @Override
    public void close() {
        closeReader();
        closeWriter();
        clearApprovalsAndResetOutsideDir();
        super.close();
    }

    /**
     * JavaScript-facing facade hiding WebViewer lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            File.this.licenses();
        }

        public String lastError() {
            return File.this.lastError();
        }

        public String status() {
            return File.this.status();
        }

        public String getNewLineCharacter() {
            return File.this.getNewLineCharacter();
        }

        public void setNewLineCharacter(String c) {
            File.this.setNewLineCharacter(c);
        }

        public Boolean createNewFile(String path) throws IOException {
            return File.this.createNewFile(path);
        }

        public Boolean exists(String path) {
            return File.this.exists(path);
        }

        public String pwd() {
            return File.this.pwd();
        }

        public Boolean isDirectory(String path) {
            return File.this.isDirectory(path);
        }

        public Boolean isFile(String path) {
            return File.this.isFile(path);
        }

        public String ls() throws IOException {
            return File.this.ls();
        }

        public String lsDir(String path) throws IOException {
            return File.this.lsDir(path);
        }

        public String lsDetail(String path) throws IOException {
            return File.this.lsDetail(path);
        }

        public String stat(String path) {
            return File.this.stat(path);
        }

        public String mv(String src, String dst) throws IOException {
            return File.this.mv(src, dst);
        }

        public String cp(String src, String dst) throws IOException {
            return File.this.cp(src, dst);
        }

        public String cd(String path) {
            return File.this.cd(path);
        }

        public String touch(String path, long time) throws IOException {
            return File.this.touch(path, time);
        }

        public String mkdir(String path) throws IOException {
            return File.this.mkdir(path);
        }

        public Boolean rm(String path) throws IOException {
            return File.this.rm(path);
        }

        public Long lastModifiedDate(String path) throws IOException {
            return File.this.lastModifiedDate(path);
        }

        public String name(String path) {
            return File.this.name(path);
        }

        public String path(String path) {
            return File.this.path(path);
        }

        public String type(String path) {
            return File.this.type(path);
        }

        public Long size(String path) throws IOException {
            return File.this.size(path);
        }

        public String openDialog(String title, String description, String extensions) {
            return File.this.openDialog(title, description, extensions);
        }

        public String openMultiDialog(String title, String initialDir, String extensions) {
            return File.this.openMultiDialog(title, initialDir, extensions);
        }

        public String saveDialog(String title, String description, String extensions) {
            return File.this.saveDialog(title, description, extensions);
        }

        public String directoryDialog(String title, String initialDir) {
            return File.this.directoryDialog(title, initialDir);
        }

        public String readAsText(String path, String charset) throws IOException {
            return File.this.readAsText(path, charset);
        }

        public Boolean writeAsText(String path, String text, String charset) throws IOException {
            return File.this.writeAsText(path, text, charset);
        }

        public Boolean appendAsText(String path, String text, String charset) throws IOException {
            return File.this.appendAsText(path, text, charset);
        }

        public String readAsBase64(String path) throws IOException {
            return File.this.readAsBase64(path);
        }

        public Boolean writeAsBase64(String path, String base64) throws IOException {
            return File.this.writeAsBase64(path, base64);
        }

        public Boolean reader(String path, String charset) throws IOException {
            return File.this.reader(path, charset);
        }

        public String readerReadLine() throws IOException {
            return File.this.readerReadLine();
        }

        public void readerClose() {
            File.this.readerClose();
        }

        public Boolean writer(String path, String charset) throws IOException {
            return File.this.writer(path, charset);
        }

        public Boolean writerAppend(String path, String charset) throws IOException {
            return File.this.writerAppend(path, charset);
        }

        public Boolean writerWrite(String text) throws IOException {
            return File.this.writerWrite(text);
        }

        public Boolean writerWriteLine(String text) throws IOException {
            return File.this.writerWriteLine(text);
        }

        public Boolean writerFlush() throws IOException {
            return File.this.writerFlush();
        }

        public void writerClose() {
            File.this.writerClose();
        }

        public void close() {
            File.this.close();
        }
    }
}
