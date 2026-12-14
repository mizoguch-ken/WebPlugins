package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Sandboxed CSV, JSON, and UTF-8 text codec for {@link WorkflowEngine} data steps ({@code readData}
 * / {@code writeData}) and workflow file loading.
 */
final class WorkflowDataCodec {

    static final long MAX_READ_BYTES = 8L * 1024L * 1024L;
    static final long MAX_WRITE_BYTES = 16L * 1024L * 1024L;

    private WorkflowDataCodec() {
    }

    static String readUtf8Bounded(Path file, long maxBytes, String label) throws IOException {
        if ((file == null) || !Files.isRegularFile(file)) {
            throw new IOException(WebAutoI18n.get("webauto.sandbox.notRegularFile",
                    label, (file != null) ? file.getFileName() : "null"));
        }
        long fileSize = Files.size(file);
        if (fileSize > maxBytes) {
            throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes", label, maxBytes));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.clamp(fileSize, 64L, Math.max(64L, maxBytes)));
        byte[] buf = new byte[8192];
        long total = 0L;
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes", label, maxBytes));
                }
                out.write(buf, 0, n);
            }
        }
        String text = out.toString(StandardCharsets.UTF_8);
        if (!text.isEmpty() && (text.charAt(0) == '\uFEFF')) {
            return text.substring(1);
        }
        return text;
    }

    static JsonElement readData(Path file, String requestedFormat, boolean hasHeaders) throws IOException {
        String format = resolveFormat(file, requestedFormat);
        String label = WebAutoI18n.get("webauto.ctx.workflowFile");
        String content = readUtf8Bounded(file, MAX_READ_BYTES, label);
        return switch (format) {
            case "json" -> {
                try {
                    JsonElement parsed = com.google.gson.JsonParser.parseString(content);
                    yield (parsed != null) ? parsed : JsonNull.INSTANCE;
                } catch (JsonSyntaxException ex) {
                    throw new IllegalArgumentException(
                            WebAutoI18n.get("webauto.json.invalidJson", String.valueOf(file.getFileName()), ex.getMessage()),
                            ex);
                }
            }
            case "csv" -> csvToJson(content, hasHeaders);
            case "text" -> new JsonPrimitive(content);
            default -> throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.workflow.dataFormatUnsupported", format));
        };
    }

    static long writeData(
            Path file,
            JsonElement data,
            String requestedFormat,
            boolean append,
            boolean bom) throws IOException {
        String format = resolveFormat(file, requestedFormat);
        if (!"json".equals(format) && !"csv".equals(format) && !"text".equals(format)) {
            throw new WebAutoException("validation",
                    WebAutoI18n.get("webauto.workflow.dataFormatUnsupported", format));
        }

        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        long existingSize = (append && Files.isRegularFile(file)) ? Files.size(file) : 0L;
        boolean existingNonEmpty = existingSize > 0L;
        String text;
        if ("json".equals(format)) {
            text = JsonUtil.GSON.toJson((data != null) ? data : JsonNull.INSTANCE) + System.lineSeparator();
        } else if ("csv".equals(format)) {
            List<String> existingHeaders = null;
            boolean skipHeader = false;
            if (existingNonEmpty) {
                existingHeaders = readFirstCsvRecord(file);
                if (existingHeaders != null) {
                    skipHeader = true;
                }
            }
            text = jsonToCsv(data, skipHeader, existingHeaders);
            if (existingNonEmpty && !text.isEmpty() && !fileEndsWithNewline(file, existingSize)) {
                text = System.lineSeparator() + text;
            }
        } else {
            text = formatText(data);
        }

        byte[] contentBytes = text.getBytes(StandardCharsets.UTF_8);
        boolean writeBom = bom && !existingNonEmpty;
        long payloadSize = contentBytes.length + (writeBom ? 3L : 0L);
        if ((existingSize + payloadSize) > MAX_WRITE_BYTES) {
            throw new IOException(WebAutoI18n.get("webauto.sandbox.exceedsMaxBytes",
                    String.valueOf(file.getFileName()), MAX_WRITE_BYTES));
        }

        byte[] finalBytes;
        if (writeBom) {
            finalBytes = new byte[contentBytes.length + 3];
            finalBytes[0] = (byte) 0xEF;
            finalBytes[1] = (byte) 0xBB;
            finalBytes[2] = (byte) 0xBF;
            System.arraycopy(contentBytes, 0, finalBytes, 3, contentBytes.length);
        } else {
            finalBytes = contentBytes;
        }

        if (append) {
            Files.write(file, finalBytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } else {
            Files.write(file, finalBytes,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }
        return finalBytes.length;
    }

    static String resolveFormat(Path file, String requestedFormat) {
        if ((requestedFormat != null) && !requestedFormat.isBlank() && !"auto".equalsIgnoreCase(requestedFormat.trim())) {
            String norm = requestedFormat.trim().toLowerCase(Locale.ROOT);
            if ("txt".equals(norm)) {
                return "text";
            }
            return norm;
        }
        String name = ((file != null) && (file.getFileName() != null))
                ? file.getFileName().toString().toLowerCase(Locale.ROOT)
                : "";
        if (name.endsWith(".json")) {
            return "json";
        }
        if (name.endsWith(".csv")) {
            return "csv";
        }
        return "text";
    }

    static JsonArray csvToJson(String csvText, boolean hasHeaders) {
        List<List<String>> rows = parseCsv(csvText);
        JsonArray result = new JsonArray();
        if (rows.isEmpty()) {
            return result;
        }
        if (!hasHeaders) {
            for (List<String> row : rows) {
                JsonArray rowArr = new JsonArray();
                for (String cell : row) {
                    rowArr.add(cell);
                }
                result.add(rowArr);
            }
            return result;
        }
        List<String> rawHeaders = rows.get(0);
        List<String> headers = new ArrayList<>(rawHeaders.size());
        for (int i = 0; i < rawHeaders.size(); i++) {
            String h = (rawHeaders.get(i) != null) ? rawHeaders.get(i).trim() : "";
            headers.add(h.isEmpty() ? ("col" + i) : h);
        }
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            JsonObject obj = new JsonObject();
            int cols = Math.max(headers.size(), row.size());
            for (int c = 0; c < cols; c++) {
                String key = (c < headers.size()) ? headers.get(c) : ("col" + c);
                String val = (c < row.size()) ? row.get(c) : "";
                obj.addProperty(key, val);
            }
            result.add(obj);
        }
        return result;
    }

    static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        if ((text == null) || text.isEmpty()) {
            return rows;
        }
        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        boolean cellQuoted = false;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (((i + 1) < len) && (text.charAt(i + 1) == '"')) {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else {
                if ((ch == '"') && cell.isEmpty() && !cellQuoted) {
                    inQuotes = true;
                    cellQuoted = true;
                } else if (ch == ',') {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    cellQuoted = false;
                } else if ((ch == '\r') || (ch == '\n')) {
                    if ((ch == '\r') && ((i + 1) < len) && (text.charAt(i + 1) == '\n')) {
                        i++;
                    }
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    cellQuoted = false;
                    if (!isSingleEmptyCell(currentRow)) {
                        rows.add(currentRow);
                    }
                    currentRow = new ArrayList<>();
                } else {
                    cell.append(ch);
                }
            }
        }
        if (!cell.isEmpty() || cellQuoted || !currentRow.isEmpty()) {
            currentRow.add(cell.toString());
            if (!isSingleEmptyCell(currentRow)) {
                rows.add(currentRow);
            }
        }
        return rows;
    }

    static String jsonToCsv(JsonElement data, boolean skipHeader, List<String> existingHeaders) {
        if ((data == null) || data.isJsonNull()) {
            return "";
        }
        List<JsonObject> objects = new ArrayList<>();
        boolean allObjects = false;
        if (data.isJsonObject()) {
            objects.add(data.getAsJsonObject());
            allObjects = true;
        } else if (data.isJsonArray()) {
            JsonArray arr = data.getAsJsonArray();
            if (arr.isEmpty()) {
                return "";
            }
            allObjects = true;
            for (int i = 0; i < arr.size(); i++) {
                JsonElement el = arr.get(i);
                if ((el != null) && el.isJsonObject()) {
                    objects.add(el.getAsJsonObject());
                } else {
                    allObjects = false;
                    break;
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        if (allObjects && !objects.isEmpty()) {
            Set<String> headerSet = new LinkedHashSet<>();
            if (existingHeaders != null) {
                headerSet.addAll(existingHeaders);
            }
            for (JsonObject obj : objects) {
                headerSet.addAll(obj.keySet());
            }
            List<String> headers = new ArrayList<>(headerSet);
            if (!skipHeader) {
                appendCsvRow(sb, headers);
            }
            for (JsonObject obj : objects) {
                List<String> row = new ArrayList<>(headers.size());
                for (String key : headers) {
                    row.add(formatCell(obj.get(key)));
                }
                appendCsvRow(sb, row);
            }
            return sb.toString();
        }

        if (data.isJsonArray()) {
            JsonArray arr = data.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement el = arr.get(i);
                List<String> row = new ArrayList<>();
                if ((el != null) && el.isJsonArray()) {
                    JsonArray inner = el.getAsJsonArray();
                    for (int j = 0; j < inner.size(); j++) {
                        row.add(formatCell(inner.get(j)));
                    }
                } else {
                    row.add(formatCell(el));
                }
                appendCsvRow(sb, row);
            }
            return sb.toString();
        }

        appendCsvRow(sb, List.of(formatCell(data)));
        return sb.toString();
    }

    private static List<String> readFirstCsvRecord(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            int chInt = reader.read();
            if (chInt == '\uFEFF') {
                chInt = reader.read();
            }
            if (chInt == -1) {
                return null;
            }
            List<String> currentRow = new ArrayList<>();
            StringBuilder cell = new StringBuilder();
            boolean inQuotes = false;
            boolean cellQuoted = false;
            while (chInt != -1) {
                char ch = (char) chInt;
                if (inQuotes) {
                    if (ch == '"') {
                        int nextInt = reader.read();
                        if (nextInt == '"') {
                            cell.append('"');
                            chInt = reader.read();
                            continue;
                        }
                        inQuotes = false;
                        chInt = nextInt;
                        continue;
                    }
                    cell.append(ch);
                } else if ((ch == '"') && cell.isEmpty() && !cellQuoted) {
                    inQuotes = true;
                    cellQuoted = true;
                } else if (ch == ',') {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    cellQuoted = false;
                } else if ((ch == '\r') || (ch == '\n')) {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    cellQuoted = false;
                    if (!isSingleEmptyCell(currentRow)) {
                        return currentRow;
                    }
                    currentRow.clear();
                    if (ch == '\r') {
                        int nextInt = reader.read();
                        if (nextInt != '\n') {
                            chInt = nextInt;
                            continue;
                        }
                    }
                } else {
                    cell.append(ch);
                }
                chInt = reader.read();
            }
            if (!cell.isEmpty() || cellQuoted || !currentRow.isEmpty()) {
                currentRow.add(cell.toString());
                if (!isSingleEmptyCell(currentRow)) {
                    return currentRow;
                }
            }
            return null;
        }
    }

    private static boolean fileEndsWithNewline(Path file, long size) throws IOException {
        if (size <= 0L) {
            return true;
        }
        ByteBuffer tail = ByteBuffer.allocate(1);
        try (SeekableByteChannel ch = Files.newByteChannel(file, StandardOpenOption.READ)) {
            if (size > 1L) {
                ch.position(size - 1L);
            }
            int read = ch.read(tail);
            if (read != 1) {
                return false;
            }
            byte b = tail.get(0);
            return (b == '\n') || (b == '\r');
        }
    }

    private static boolean isSingleEmptyCell(List<String> row) {
        return (row.size() == 1) && row.get(0).isEmpty();
    }

    private static void appendCsvRow(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escapeCsvCell(cells.get(i)));
        }
        sb.append(System.lineSeparator());
    }

    private static String escapeCsvCell(String raw) {
        String s = (raw != null) ? raw : "";
        boolean needsQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch == ',') || (ch == '"') || (ch == '\r') || (ch == '\n')) {
                needsQuote = true;
                break;
            }
        }
        if (!needsQuote) {
            return s;
        }
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    private static String formatCell(JsonElement el) {
        if ((el == null) || el.isJsonNull()) {
            return "";
        }
        if (el.isJsonPrimitive()) {
            return el.getAsString();
        }
        return JsonUtil.GSON_COMPACT.toJson(el);
    }

    private static String formatText(JsonElement data) {
        if ((data == null) || data.isJsonNull()) {
            return "";
        }
        if (data.isJsonPrimitive()) {
            return data.getAsString();
        }
        return JsonUtil.GSON.toJson(data) + System.lineSeparator();
    }
}
