package ken.mizoguch.webviewer.jasper;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javafx.concurrent.Worker;
import javax.imageio.ImageIO;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.attribute.HashPrintServiceAttributeSet;
import javax.print.attribute.standard.PrinterName;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import net.sf.jasperreports.engine.DefaultJasperReportsContext;
import net.sf.jasperreports.engine.JRDataSource;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperPrintManager;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.SimpleJasperReportsContext;
import net.sf.jasperreports.engine.data.JRCsvDataSource;
import net.sf.jasperreports.engine.design.JRCompiler;
import net.sf.jasperreports.engine.design.JasperDesign;
import net.sf.jasperreports.engine.export.JRCsvExporter;
import net.sf.jasperreports.engine.export.JRPrintServiceExporter;
import net.sf.jasperreports.engine.export.JRTextExporter;
import net.sf.jasperreports.engine.export.ooxml.JRDocxExporter;
import net.sf.jasperreports.engine.export.ooxml.JRXlsxExporter;
import net.sf.jasperreports.engine.xml.JRXmlLoader;
import net.sf.jasperreports.export.SimpleExporterInput;
import net.sf.jasperreports.export.SimpleOutputStreamExporterOutput;
import net.sf.jasperreports.export.SimplePrintServiceExporterConfiguration;
import net.sf.jasperreports.export.SimpleTextReportConfiguration;
import net.sf.jasperreports.export.SimpleWriterExporterOutput;
import net.sf.jasperreports.jackson.util.JacksonUtil;
import net.sf.jasperreports.json.data.JsonDataSource;

/**
 *
 * @author mizoguch-ken
 */
public class Jasper extends PluginSupport {

    private static final String FUNCTION_NAME = "jasper";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Jasper.class);
    static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.jasper.allowRemoteOrigin";
    static final String PROPERTY_ALLOW_COMPILE = "decotofu.jasper.allowCompile";
    private static final long MAX_JRXML_BYTES = 16L * 1024L * 1024L;

    private enum DataKind {
        NONE,
        JSON,
        CSV
    }

    private JasperReport report_;
    private final Map<String, Object> parameters_;
    private DataKind dataKind_;
    private String dataContent_;
    private String jsonSelectExpression_;
    private boolean csvFirstRowAsHeader_;
    private volatile String lastError_;
    private final Gson gson_ = new Gson();
    private final JsApi jsApi_ = new JsApi();

    /**
     *
     */
    public Jasper() {
        report_ = null;
        parameters_ = new HashMap<>();
        dataKind_ = DataKind.NONE;
        dataContent_ = null;
        jsonSelectExpression_ = null;
        csvFirstRowAsHeader_ = false;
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
     * Returns a compact JSON status snapshot of current report, parameters, and data source state.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        status.addProperty("reportLoaded", report_ != null);
        status.addProperty("parameterCount", parameters_.size());
        status.addProperty("hasData", dataContent_ != null);
        status.addProperty("dataKind", dataKind_.name().toLowerCase(Locale.ROOT));
        status.addProperty("lastError", lastError_);
        return gson_.toJson(status);
    }

    /**
     *
     * @param path
     * @throws JRException
     */
    public void jasper(String path) throws JRException {
        ensureOriginAllowedOrThrow();
        Path file = getPath(path);

        if (file == null) {
            return;
        }
        Object loaded = withPluginClassLoader(() -> loadJasperObjectFiltered(file));
        if (!(loaded instanceof JasperReport)) {
            throw new JRException(I18N.get(this, "jasper.report.invalid", file.getFileName()));
        }
        report_ = (JasperReport) loaded;
    }

    private Object loadJasperObjectFiltered(Path file) throws JRException {
        try (InputStream fis = Files.newInputStream(file);
                InputStream bis = new BufferedInputStream(fis);
                ObjectInputStream ois = new ObjectInputStream(bis) {
                    @Override
                    protected Class<?> resolveClass(ObjectStreamClass desc)
                            throws IOException, ClassNotFoundException {
                        try {
                            return Class.forName(desc.getName(), false, Jasper.class.getClassLoader());
                        } catch (ClassNotFoundException ex) {
                            return super.resolveClass(desc);
                        }
                    }
                }) {
            ois.setObjectInputFilter(Jasper::filterJasperDeserialization);
            return ois.readObject();
        } catch (IOException | ClassNotFoundException | SecurityException ex) {
            throw new JRException(I18N.get(this, "jasper.report.invalid", file.getFileName()), ex);
        }
    }

    private static ObjectInputFilter.Status filterJasperDeserialization(ObjectInputFilter.FilterInfo info) {
        if ((info.depth() > 64L) || (info.references() > 50_000L)
                || (info.arrayLength() > 100_000L) || (info.streamBytes() > (32L * 1024L * 1024L))) {
            return ObjectInputFilter.Status.REJECTED;
        }
        Class<?> serialClass = info.serialClass();
        if (serialClass == null) {
            return ObjectInputFilter.Status.UNDECIDED;
        }
        Class<?> target = serialClass;
        while (target.isArray()) {
            target = target.getComponentType();
        }
        if (target.isPrimitive() || (target == Object.class) || (target == String.class)
                || Enum.class.isAssignableFrom(target)) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        String name = target.getName();
        if (isAllowedJasperClass(name)) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.REJECTED;
    }

    private static boolean isAllowedJasperClass(String name) {
        if (name.startsWith("net.sf.jasperreports.") || name.startsWith("java.awt.geom.")) {
            return true;
        }
        return switch (name) {
            case "java.lang.Boolean",
                    "java.lang.Byte",
                    "java.lang.Character",
                    "java.lang.Double",
                    "java.lang.Float",
                    "java.lang.Integer",
                    "java.lang.Long",
                    "java.lang.Number",
                    "java.lang.Short",
                    "java.lang.StringBuffer",
                    "java.lang.StringBuilder",
                    "java.math.BigDecimal",
                    "java.math.BigInteger",
                    "java.awt.Color",
                    "java.awt.Dimension",
                    "java.awt.Font",
                    "java.awt.Insets",
                    "java.awt.Point",
                    "java.awt.Rectangle",
                    "java.util.ArrayList",
                    "java.util.Arrays$ArrayList",
                    "java.util.Calendar",
                    "java.util.Collections$EmptyList",
                    "java.util.Collections$EmptyMap",
                    "java.util.Collections$EmptySet",
                    "java.util.Collections$SingletonList",
                    "java.util.Collections$SingletonMap",
                    "java.util.Collections$SingletonSet",
                    "java.util.Collections$UnmodifiableCollection",
                    "java.util.Collections$UnmodifiableList",
                    "java.util.Collections$UnmodifiableMap",
                    "java.util.Collections$UnmodifiableRandomAccessList",
                    "java.util.Collections$UnmodifiableSet",
                    "java.util.Date",
                    "java.util.EnumMap",
                    "java.util.EnumSet",
                    "java.util.GregorianCalendar",
                    "java.util.HashMap",
                    "java.util.HashSet",
                    "java.util.Hashtable",
                    "java.util.LinkedHashMap",
                    "java.util.LinkedHashSet",
                    "java.util.LinkedList",
                    "java.util.Locale",
                    "java.util.Map$Entry",
                    "java.util.Properties",
                    "java.util.SimpleTimeZone",
                    "java.util.TimeZone",
                    "java.util.TreeMap",
                    "java.util.TreeSet",
                    "java.util.UUID",
                    "java.util.Vector" -> true;
            default -> name.startsWith("java.text.");
        };
    }

    /**
     *
     * @param path
     * @throws JRException
     */
    public void jrxml(String path) throws JRException {
        ensureOriginAllowedOrThrow();
        ensureCompileAllowedOrThrow();
        Path file = getPath(path);

        if (file == null) {
            return;
        }
        report_ = withPluginClassLoader(() -> {
            SimpleJasperReportsContext ctx = buildCompilerContext();
            JasperDesign design = loadSafeJrxml(file, ctx);
            return JasperCompileManager.getInstance(ctx).compile(design);
        });
    }

    /**
     * compile a sandboxed .jrxml template to a sandboxed .jasper file
     *
     * @param jrxmlPath source JRXML path
     * @param jasperPath target compiled Jasper path
     * @return true when compiled
     * @throws JRException on compile failure
     */
    public Boolean compile(String jrxmlPath, String jasperPath) throws JRException {
        if (!isOriginAllowed()) {
            logError(I18N.get(this, "jasper.origin.remoteDenied"));
            return false;
        }
        if (!isCompileAllowed()) {
            logError(I18N.get(this, "jasper.compile.disabled"));
            return false;
        }
        Path src = getPath(jrxmlPath);
        if (src == null) {
            return false;
        }
        Path dst = getPath(jasperPath);
        if (dst == null) {
            return false;
        }
        withPluginClassLoader(() -> {
            SimpleJasperReportsContext ctx = buildCompilerContext();
            JasperDesign design = loadSafeJrxml(src, ctx);
            JasperCompileManager.getInstance(ctx)
                    .compileToFile(design, dst.toString());
            return null;
        });
        return true;
    }

    private boolean isOriginAllowed() {
        return isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN);
    }

    private static boolean isCompileAllowed() {
        String prop = System.getProperty(PROPERTY_ALLOW_COMPILE);
        return (prop == null) || Boolean.parseBoolean(prop.trim());
    }

    private void ensureOriginAllowedOrThrow() throws JRException {
        if (!isOriginAllowed()) {
            String msg = I18N.get(this, "jasper.origin.remoteDenied");
            logError(msg);
            throw new JRException(msg);
        }
    }

    private void ensureCompileAllowedOrThrow() throws JRException {
        if (!isCompileAllowed()) {
            String msg = I18N.get(this, "jasper.compile.disabled");
            logError(msg);
            throw new JRException(msg);
        }
    }

    private JasperDesign loadSafeJrxml(Path file, SimpleJasperReportsContext ctx) throws JRException {
        if (!Files.isRegularFile(file)) {
            String msg = I18N.get(this, "jasper.path.incorrect", file.getFileName());
            logError(msg);
            throw new JRException(msg);
        }
        byte[] xmlBytes;
        try {
            long size = Files.size(file);
            if (size > MAX_JRXML_BYTES) {
                String msg = I18N.get(this, "jasper.jrxml.unsafeXml");
                logError(msg);
                throw new JRException(msg);
            }
            xmlBytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new JRException(I18N.get(this, "jasper.path.incorrect", file.getFileName()), ex);
        }
        if (xmlBytes.length > MAX_JRXML_BYTES) {
            String msg = I18N.get(this, "jasper.jrxml.unsafeXml");
            logError(msg);
            throw new JRException(msg);
        }
        validateJrxmlXml(xmlBytes);
        XmlMapper xmlMapper = JacksonUtil.getInstance(ctx).getXmlMapper();
        XMLInputFactory xmlInputFactory = xmlMapper.getFactory().getXMLInputFactory();
        configureSafeXmlInputFactory(xmlInputFactory, true);
        return JRXmlLoader.load(ctx, new ByteArrayInputStream(xmlBytes));
    }

    private void validateJrxmlXml(byte[] xmlBytes) throws JRException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        configureSafeXmlInputFactory(factory, true);
        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new ByteArrayInputStream(xmlBytes));
            while (reader.hasNext()) {
                int eventType = reader.next();
                if ((eventType == XMLStreamConstants.DTD)
                        || (eventType == XMLStreamConstants.ENTITY_DECLARATION)
                        || (eventType == XMLStreamConstants.NOTATION_DECLARATION)
                        || ((eventType == XMLStreamConstants.ENTITY_REFERENCE)
                                && !isPredefinedXmlEntity(reader.getLocalName()))) {
                    String msg = I18N.get(this, "jasper.jrxml.unsafeXml");
                    logError(msg);
                    throw new JRException(msg);
                }
            }
        } catch (XMLStreamException | IllegalArgumentException ex) {
            String msg = I18N.get(this, "jasper.jrxml.unsafeXml");
            logError(msg);
            throw new JRException(msg, ex);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                }
            }
        }
    }

    private static void configureSafeXmlInputFactory(XMLInputFactory factory, boolean disableEntityReplacement) {
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        if (disableEntityReplacement) {
            factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, Boolean.FALSE);
        }
        if (factory.isPropertySupported(XMLConstants.ACCESS_EXTERNAL_DTD)) {
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        }
        if (factory.isPropertySupported(XMLConstants.ACCESS_EXTERNAL_SCHEMA)) {
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        }
    }

    private static boolean isPredefinedXmlEntity(String name) {
        return "amp".equals(name) || "lt".equals(name) || "gt".equals(name)
                || "quot".equals(name) || "apos".equals(name);
    }

    /**
     *
     * @return true when a compiled report is loaded
     */
    public Boolean hasReport() {
        return report_ != null;
    }

    /**
     * Fills the currently loaded report and returns its page count, or {@code null} when no report is loaded.
     *
     * @return rendered page count or {@code null}
     * @throws JRException on fill failure
     */
    public Integer pageCount() throws JRException {
        JasperPrint jasperPrint = fillReport();
        if (jasperPrint == null) {
            return null;
        }
        return jasperPrint.getPages().size();
    }

    /**
     * Renders the specified 0-based report page to a PNG Base64 string at the requested zoom factor.
     *
     * @param pageIndex 0-based page index
     * @param zoom finite zoom multiplier in {@code (0.0, 4.0]}
     * @return Base64-encoded PNG image, or {@code null} on invalid argument/state
     * @throws JRException on fill/render failure
     */
    public String renderPageBase64(int pageIndex, double zoom) throws JRException {
        if (!Double.isFinite(zoom) || (zoom <= 0.0d) || (zoom > 4.0d)) {
            logError(I18N.get(this, "jasper.zoom.incorrect", zoom));
            return null;
        }
        return withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            int pages = jasperPrint.getPages().size();
            if ((pageIndex < 0) || (pageIndex >= pages)) {
                logError(I18N.get(this, "jasper.page.incorrect", pageIndex));
                return null;
            }
            java.awt.Image rendered = JasperPrintManager.printPageToImage(jasperPrint, pageIndex, (float) zoom);
            if (rendered == null) {
                return null;
            }
            BufferedImage buffered = toBufferedImage(rendered);
            if (buffered == null) {
                return null;
            }
            try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                ImageIO.write(buffered, "png", baos);
                return Base64.getEncoder().encodeToString(baos.toByteArray());
            } catch (IOException ex) {
                logException(ex);
                return null;
            }
        });
    }

    /**
     * Renders the specified 0-based report page to a PNG Data URL ({@code data:image/png;base64,...}).
     *
     * @param pageIndex 0-based page index
     * @param zoom finite zoom multiplier in {@code (0.0, 4.0]}
     * @return PNG Data URL or {@code null} on invalid argument/state
     * @throws JRException on fill/render failure
     */
    public String renderPageDataUrl(int pageIndex, double zoom) throws JRException {
        String base64 = renderPageBase64(pageIndex, zoom);
        return (base64 == null) ? null : ("data:image/png;base64," + base64);
    }

    private static BufferedImage toBufferedImage(java.awt.Image image) {
        if (image instanceof BufferedImage bi) {
            return bi;
        }
        int width = image.getWidth(null);
        int height = image.getHeight(null);
        if ((width <= 0) || (height <= 0)) {
            return null;
        }
        BufferedImage bi = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = bi.createGraphics();
        try {
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return bi;
    }

    /**
     * path of a file given by the javascript of the page
     *
     * @param path
     * @return the path of the file, null when the path can not be used
     */
    private Path getPath(String path) {
        if (path == null) {
            logError(I18N.get(this, "jasper.path.incorrectNull"));
            return null;
        }
        Path root = webPath();
        Path file = SandboxPath.resolve(root, null, path);
        if (file == null) {
            logError(I18N.get(this, "jasper.path.incorrect", path));
            return null;
        }
        if (isProtectedPluginsPath(root, file)) {
            logError(I18N.get(this, "jasper.path.incorrect", path));
            return null;
        }
        return file;
    }

    private static boolean isProtectedPluginsPath(Path root, Path file) {
        if (root == null) {
            return false;
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path pluginsDir = normalizedRoot.resolve("plugins").normalize();
        Path normalizedFile = file.toAbsolutePath().normalize();
        if (normalizedFile.equals(pluginsDir) || normalizedFile.startsWith(pluginsDir)) {
            return true;
        }
        if (Files.exists(pluginsDir, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Path realPlugins = pluginsDir.toRealPath();
                Path realTarget = resolveRealAgainstExistingAncestor(normalizedFile);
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
     *
     */
    public void clearParameters() {
        parameters_.clear();
    }

    /**
     *
     * @param jsonElement
     */
    public void setParameters(String jsonElement) throws JsonSyntaxException {
        if (jsonElement == null) {
            logError(I18N.get(this, "jasper.param.incorrect"));
            return;
        }
        JsonElement parsed = JsonParser.parseString(jsonElement);
        if ((parsed == null) || parsed.isJsonNull()) {
            logError(I18N.get(this, "jasper.param.incorrect"));
            return;
        }
        if (parsed.isJsonObject()) {
            readParameterObject(parsed.getAsJsonObject());
        } else if (parsed.isJsonArray()) {
            for (JsonElement element : parsed.getAsJsonArray()) {
                if (element.isJsonObject()) {
                    // a parameter of a report is an object of names and values
                    readParameterObject(element.getAsJsonObject());
                }
            }
        } else {
            logError(I18N.get(this, "jasper.param.incorrect"));
        }
    }

    private void readParameterObject(JsonObject object) {
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            parameters_.put(entry.getKey(), toParameterValue(entry.getValue()));
        }
    }

    private static Object toParameterValue(JsonElement value) {
        if ((value == null) || value.isJsonNull()) {
            return null;
        }
        if (value.isJsonPrimitive()) {
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            if (primitive.isNumber()) {
                return toParameterNumber(primitive);
            }
            if (primitive.isString()) {
                return primitive.getAsString();
            }
            return null;
        }
        if (value.isJsonObject()) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                nested.put(entry.getKey(), toParameterValue(entry.getValue()));
            }
            return nested;
        }
        if (value.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement element : value.getAsJsonArray()) {
                list.add(toParameterValue(element));
            }
            return list;
        }
        return null;
    }

    private static Number toParameterNumber(JsonPrimitive primitive) {
        String raw = primitive.getAsString();
        if ((raw.indexOf('.') < 0) && (raw.indexOf('e') < 0) && (raw.indexOf('E') < 0)) {
            try {
                long value = Long.parseLong(raw);
                if ((value >= Integer.MIN_VALUE) && (value <= Integer.MAX_VALUE)) {
                    return Integer.valueOf((int) value);
                }
                return Long.valueOf(value);
            } catch (NumberFormatException ignore) {
                return primitive.getAsBigDecimal();
            }
        }
        double value = primitive.getAsDouble();
        return Double.isFinite(value) ? Double.valueOf(value) : primitive.getAsBigDecimal();
    }

    public void clearJsonData() {
        clearData();
    }

    /**
     * clear any configured CSV data source
     */
    public void clearCsvData() {
        clearData();
    }

    /**
     * clear any configured report data source
     */
    public void clearData() {
        dataKind_ = DataKind.NONE;
        dataContent_ = null;
        jsonSelectExpression_ = null;
        csvFirstRowAsHeader_ = false;
    }

    /**
     *
     * @param jsonElement
     * @throws net.sf.jasperreports.engine.JRException
     */
    public void setJsonData(String jsonElement) throws JRException {
        setJsonDataWithSelect(jsonElement, null);
    }

    /**
     * configure a JSON data source with an optional query selection expression
     *
     * @param jsonElement JSON text
     * @param selectExpression JasperReports JSON select expression, or null
     * @throws net.sf.jasperreports.engine.JRException when JSON data cannot be parsed
     */
    public void setJsonDataWithSelect(String jsonElement, String selectExpression) throws JRException {
        if (jsonElement == null) {
            logError(I18N.get(this, "jasper.data.incorrect"));
            return;
        }
        createJsonDataSource(jsonElement, selectExpression);
        dataKind_ = DataKind.JSON;
        dataContent_ = jsonElement;
        jsonSelectExpression_ = selectExpression;
        csvFirstRowAsHeader_ = false;
    }

    /**
     *
     * @param csvElement
     * @throws JRException
     */
    public void setCsvData(String csvElement) throws JRException {
        setCsvDataWithHeader(csvElement, false);
    }

    /**
     * configure a CSV data source optionally treating the first row as column headers
     *
     * @param csvElement CSV text
     * @param useFirstRowAsHeader whether row 1 defines field names
     * @throws JRException on CSV setup error
     */
    public void setCsvDataWithHeader(String csvElement, boolean useFirstRowAsHeader) throws JRException {
        if (csvElement == null) {
            logError(I18N.get(this, "jasper.data.incorrect"));
            return;
        }
        createCsvDataSource(csvElement, useFirstRowAsHeader);
        dataKind_ = DataKind.CSV;
        dataContent_ = csvElement;
        jsonSelectExpression_ = null;
        csvFirstRowAsHeader_ = useFirstRowAsHeader;
    }

    private static JRDataSource createJsonDataSource(String json, String selectExpression) throws JRException {
        ByteArrayInputStream stream = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        if ((selectExpression == null) || selectExpression.isEmpty()) {
            return new JsonDataSource(stream);
        }
        return new JsonDataSource(stream, selectExpression);
    }

    private static JRDataSource createCsvDataSource(String csv, boolean firstRowAsHeader) throws JRException {
        JRCsvDataSource source = new JRCsvDataSource(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
        source.setUseFirstRowAsHeader(firstRowAsHeader);
        return source;
    }

    private JRDataSource buildDataSource() throws JRException {
        if (dataContent_ == null) {
            return null;
        }
        switch (dataKind_) {
            case JSON:
                return createJsonDataSource(dataContent_, jsonSelectExpression_);
            case CSV:
                return createCsvDataSource(dataContent_, csvFirstRowAsHeader_);
            default:
                return null;
        }
    }

    /**
     *
     * @return
     */
    public String getPrintServices() {
        PrintService[] printServices = PrintServiceLookup.lookupPrintServices(null, null);
        List<String> names = new ArrayList<>();

        // the printers of the computer are given by their name : the printers themselves
        // are not usable in the javascript of the page
        if (printServices != null) {
            for (PrintService printService : printServices) {
                names.add(printService.getName());
            }
        }
        return gson_.toJson(names);
    }

    /**
     *
     * @return default system print service name, or null if none is configured
     */
    public String getDefaultPrintService() {
        PrintService service = PrintServiceLookup.lookupDefaultPrintService();
        return (service == null) ? null : service.getName();
    }

    /**
     *
     * @param printerName
     * @throws JRException
     */
    public void print(String printerName) throws JRException {
        if ((printerName == null) || printerName.isEmpty() || !hasPrintService(printerName)) {
            logError(I18N.get(this, "jasper.printer.incorrect"));
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            HashPrintServiceAttributeSet printServiceAttributeSet = new HashPrintServiceAttributeSet();
            printServiceAttributeSet.add(new PrinterName(printerName, Locale.getDefault()));

            SimplePrintServiceExporterConfiguration configuration = new SimplePrintServiceExporterConfiguration();
            configuration.setPrintServiceAttributeSet(printServiceAttributeSet);

            JRPrintServiceExporter exporter = new JRPrintServiceExporter();
            exporter.setExporterInput(new SimpleExporterInput(jasperPrint));
            exporter.setConfiguration(configuration);
            exporter.exportReport();
            return null;
        });
    }

    private static boolean hasPrintService(String printerName) {
        PrintService[] printServices = PrintServiceLookup.lookupPrintServices(null, null);
        if (printServices == null) {
            return false;
        }
        for (PrintService printService : printServices) {
            if (printerName.equals(printService.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     *
     * @param path
     * @throws JRException
     */
    public void pdf(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint != null) {
                if (!isPdfExporterAvailable()) {
                    String msg = I18N.get(this, "jasper.pdf.missingExtension");
                    logError(msg);
                    throw new JRException(msg);
                }
                JasperExportManager.exportReportToPdfFile(jasperPrint, file.toString());
            }
            return null;
        });
    }

    /**
     *
     * @param path
     * @throws JRException
     */
    public void html(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint != null) {
                JasperExportManager.exportReportToHtmlFile(jasperPrint, file.toString());
            }
            return null;
        });
    }

    /**
     *
     * @param path
     * @throws JRException
     */
    public void xml(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint != null) {
                JasperExportManager.exportReportToXmlFile(jasperPrint, file.toString(), true);
            }
            return null;
        });
    }

    /**
     * export filled report to Excel (.xlsx)
     *
     * @param path target sandboxed path
     * @throws JRException on fill/export error
     */
    public void xlsx(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            JRXlsxExporter exporter = new JRXlsxExporter();
            exporter.setExporterInput(new SimpleExporterInput(jasperPrint));
            exporter.setExporterOutput(new SimpleOutputStreamExporterOutput(file.toString()));
            exporter.exportReport();
            return null;
        });
    }

    /**
     * export filled report to CSV
     *
     * @param path target sandboxed path
     * @throws JRException on fill/export error
     */
    public void csv(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            JRCsvExporter exporter = new JRCsvExporter();
            exporter.setExporterInput(new SimpleExporterInput(jasperPrint));
            exporter.setExporterOutput(new SimpleWriterExporterOutput(file.toString(), StandardCharsets.UTF_8.name()));
            exporter.exportReport();
            return null;
        });
    }

    /**
     * export filled report to Word (.docx)
     *
     * @param path target sandboxed path
     * @throws JRException on fill/export error
     */
    public void docx(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            JRDocxExporter exporter = new JRDocxExporter();
            exporter.setExporterInput(new SimpleExporterInput(jasperPrint));
            exporter.setExporterOutput(new SimpleOutputStreamExporterOutput(file.toString()));
            exporter.exportReport();
            return null;
        });
    }

    /**
     * export filled report to plain text
     *
     * @param path target sandboxed path
     * @throws JRException on fill/export error
     */
    public void text(String path) throws JRException {
        Path file = getPath(path);
        if (file == null) {
            return;
        }
        withPluginClassLoader(() -> {
            JasperPrint jasperPrint = fillReport();
            if (jasperPrint == null) {
                return null;
            }
            JRTextExporter exporter = new JRTextExporter();
            exporter.setExporterInput(new SimpleExporterInput(jasperPrint));
            exporter.setExporterOutput(new SimpleWriterExporterOutput(file.toString(), StandardCharsets.UTF_8.name()));
            SimpleTextReportConfiguration config = new SimpleTextReportConfiguration();
            config.setCharWidth(10f);
            config.setCharHeight(15f);
            exporter.setConfiguration(config);
            exporter.exportReport();
            return null;
        });
    }

    @FunctionalInterface
    private interface JRSupplier<T> {
        T get() throws JRException;
    }

    private static <T> T withPluginClassLoader(JRSupplier<T> action) throws JRException {
        Thread currentThread = Thread.currentThread();
        ClassLoader previous = currentThread.getContextClassLoader();
        currentThread.setContextClassLoader(Jasper.class.getClassLoader());
        try {
            return action.get();
        } finally {
            currentThread.setContextClassLoader(previous);
        }
    }

    private static SimpleJasperReportsContext buildCompilerContext() {
        SimpleJasperReportsContext ctx = new SimpleJasperReportsContext(
                DefaultJasperReportsContext.getInstance());
        String cp = buildCompilerClasspath();
        if (!cp.isEmpty()) {
            ctx.setProperty(JRCompiler.COMPILER_CLASSPATH, cp);
        }
        return ctx;
    }

    static String buildCompilerClasspath() {
        List<String> entries = new ArrayList<>();
        try {
            CodeSource source = Jasper.class.getProtectionDomain().getCodeSource();
            URL location = (source != null) ? source.getLocation() : null;
            if (location != null) {
                entries.add(Path.of(location.toURI()).toAbsolutePath().normalize().toString());
            }
        } catch (URISyntaxException | SecurityException | IllegalArgumentException ex) {
            // ignore unusable code source location
        }
        String appCp = System.getProperty("java.class.path");
        if ((appCp != null) && !appCp.isBlank()) {
            for (String part : appCp.split(Pattern.quote(File.pathSeparator))) {
                if (!part.isBlank() && !entries.contains(part)) {
                    entries.add(part);
                }
            }
        }
        return String.join(File.pathSeparator, entries);
    }

    private static boolean isPdfExporterAvailable() {
        try {
            Class.forName("net.sf.jasperreports.pdf.JRPdfExporter", false, Jasper.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    /**
     * fill the report loaded by the page with its parameters and its data
     *
     * @return the filled report, null when the page loaded no report
     * @throws JRException
     */
    private JasperPrint fillReport() throws JRException {
        if (report_ == null) {
            logError(I18N.get(this, "jasper.report.none"));
            return null;
        }
        return withPluginClassLoader(() -> {
            Map<String, Object> params = new HashMap<>(parameters_);
            JRDataSource dataSource = buildDataSource();
            if (dataSource == null) {
                return JasperFillManager.fillReport(report_, params);
            }
            return JasperFillManager.fillReport(report_, params, dataSource);
        });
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
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public void state(Worker.State state) {
        if ((state == Worker.State.SCHEDULED) || (state == Worker.State.CANCELLED)) {
            report_ = null;
            clearParameters();
            clearData();
        }
    }

    @Override
    public void close() {
        report_ = null;
        clearParameters();
        clearData();
        super.close();
    }

    /**
     * JavaScript-facing facade hiding WebViewer host and lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            Jasper.this.licenses();
        }

        public String lastError() {
            return Jasper.this.lastError();
        }

        public String status() {
            return Jasper.this.status();
        }

        public void jasper(String path) throws JRException {
            Jasper.this.jasper(path);
        }

        public void jrxml(String path) throws JRException {
            Jasper.this.jrxml(path);
        }

        public Boolean compile(String jrxmlPath, String jasperPath) throws JRException {
            return Jasper.this.compile(jrxmlPath, jasperPath);
        }

        public Boolean hasReport() {
            return Jasper.this.hasReport();
        }

        public Integer pageCount() throws JRException {
            return Jasper.this.pageCount();
        }

        public String renderPageBase64(int pageIndex, double zoom) throws JRException {
            return Jasper.this.renderPageBase64(pageIndex, zoom);
        }

        public String renderPageDataUrl(int pageIndex, double zoom) throws JRException {
            return Jasper.this.renderPageDataUrl(pageIndex, zoom);
        }

        public void clearParameters() {
            Jasper.this.clearParameters();
        }

        public void setParameters(String jsonElement) throws JsonSyntaxException {
            Jasper.this.setParameters(jsonElement);
        }

        public void clearJsonData() {
            Jasper.this.clearJsonData();
        }

        public void clearCsvData() {
            Jasper.this.clearCsvData();
        }

        public void clearData() {
            Jasper.this.clearData();
        }

        public void setJsonData(String jsonElement) throws JRException {
            Jasper.this.setJsonData(jsonElement);
        }

        public void setJsonDataWithSelect(String jsonElement, String selectExpression) throws JRException {
            Jasper.this.setJsonDataWithSelect(jsonElement, selectExpression);
        }

        public void setCsvData(String csvElement) throws JRException {
            Jasper.this.setCsvData(csvElement);
        }

        public void setCsvDataWithHeader(String csvElement, boolean useFirstRowAsHeader) throws JRException {
            Jasper.this.setCsvDataWithHeader(csvElement, useFirstRowAsHeader);
        }

        public String getPrintServices() {
            return Jasper.this.getPrintServices();
        }

        public String getDefaultPrintService() {
            return Jasper.this.getDefaultPrintService();
        }

        public void print(String printerName) throws JRException {
            Jasper.this.print(printerName);
        }

        public void pdf(String path) throws JRException {
            Jasper.this.pdf(path);
        }

        public void html(String path) throws JRException {
            Jasper.this.html(path);
        }

        public void xml(String path) throws JRException {
            Jasper.this.xml(path);
        }

        public void xlsx(String path) throws JRException {
            Jasper.this.xlsx(path);
        }

        public void csv(String path) throws JRException {
            Jasper.this.csv(path);
        }

        public void docx(String path) throws JRException {
            Jasper.this.docx(path);
        }

        public void text(String path) throws JRException {
            Jasper.this.text(path);
        }

        public void close() {
            Jasper.this.close();
        }
    }

}
