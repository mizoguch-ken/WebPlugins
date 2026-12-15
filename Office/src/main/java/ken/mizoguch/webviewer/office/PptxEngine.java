package ken.mizoguch.webviewer.office;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.poi.ooxml.POIXMLProperties;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.util.Units;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.BarGrouping;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.LegendPosition;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFChartLegend;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFHyperlink;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFShapeContainer;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextLineBreak;

/**
 * Sandboxed PowerPoint ({@code .pptx}, {@code .pptm}) engine backed by Apache POI {@link XMLSlideShow}.
 */
final class PptxEngine {

    static final int MAX_OPERATIONS = 500;
    private static final int DEFAULT_WIDTH_PT = 960;
    private static final int DEFAULT_HEIGHT_PT = 540;

    private final Office owner_;

    PptxEngine(Office owner) {
        owner_ = owner;
    }

    JsonObject create(String path, String specJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveWriteFile(webPath, path, "pptx", "pptm");
        JsonObject spec = OfficeJson.parseOptionalObject(specJson, OfficeI18n.get("office.ctx.pptxSpec"));

        return OfficeClassLoader.runIO(() -> {
            try (XMLSlideShow ppt = new XMLSlideShow()) {
                applySlideSize(ppt, spec.get("slideSize"));
                applyPresentationProperties(ppt, OfficeJson.optObject(spec, "properties"));

                JsonArray slides = OfficeJson.optArray(spec, "slides");
                if (slides != null) {
                    for (int i = 0; i < slides.size(); i++) {
                        JsonElement el = slides.get(i);
                        if ((el == null) || !el.isJsonObject()) {
                            throw new IllegalArgumentException(
                                    OfficeI18n.get("office.json.mustBeObject", "slides[" + i + "]"));
                        }
                        buildSlideFromSpec(ppt, ppt.createSlide(), el.getAsJsonObject(), webPath);
                    }
                }

                OfficeSandbox.atomicWrite(target, ppt::write);

                Dimension size = ppt.getPageSize();
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("slideCount", ppt.getSlides().size());
                out.addProperty("slideWidthPt", size.width);
                out.addProperty("slideHeightPt", size.height);
                return out;
            }
        });
    }

    JsonObject read(String path, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        String ext = OfficeSandbox.extensionOf(file);
        boolean hasMacros = MacroEngine.hasVbaProject(file);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                Dimension size = ppt.getPageSize();
                List<XSLFSlide> slides = ppt.getSlides();

                JsonObject out = OfficeJson.ok();
                out.addProperty("format", ext);
                out.addProperty("macroEnabled", MacroEngine.isMacroEnabledExtension(ext));
                out.addProperty("hasMacros", hasMacros);
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("slideWidthPt", size.width);
                out.addProperty("slideHeightPt", size.height);
                out.addProperty("slideCount", slides.size());
                out.add("properties", readPresentationProperties(ppt));

                JsonArray slidesArr = new JsonArray();
                for (int i = 0; i < slides.size(); i++) {
                    slidesArr.add(readSlideSummary(slides.get(i), i + 1));
                }
                out.add("slides", slidesArr);
                return out;
            }
        });
    }

    JsonObject inspect(Path webPath, Path file) throws IOException {
        String ext = OfficeSandbox.extensionOf(file);
        boolean hasMacros = MacroEngine.hasVbaProject(file);
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, null);
                XMLSlideShow ppt = new XMLSlideShow(in)) {
            Dimension size = ppt.getPageSize();
            JsonObject out = OfficeJson.ok();
            out.addProperty("format", ext);
            out.addProperty("macroEnabled", MacroEngine.isMacroEnabledExtension(ext));
            out.addProperty("hasMacros", hasMacros);
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("sizeBytes", Files.size(file));
            out.addProperty("slideWidthPt", size.width);
            out.addProperty("slideHeightPt", size.height);
            out.addProperty("slideCount", ppt.getSlides().size());
            out.addProperty("imageCount", ppt.getPictureData().size());
            out.add("properties", readPresentationProperties(ppt));
            return out;
        }
    }

    String extractPlainText(Path file, int maxChars) throws IOException {
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, null);
                XMLSlideShow ppt = new XMLSlideShow(in)) {
            StringBuilder sb = new StringBuilder();
            List<XSLFSlide> slides = ppt.getSlides();
            for (int i = 0; i < slides.size(); i++) {
                XSLFSlide slide = slides.get(i);
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append("=== Slide ").append(i + 1).append(" ===\n");
                collectShapesText(slide.getShapes(), sb);
                String notes = extractNotesText(slide);
                if (!notes.isEmpty()) {
                    sb.append("[Notes] ").append(notes).append('\n');
                }
                if (sb.length() >= maxChars) {
                    return OfficeJson.truncate(sb.toString(), maxChars);
                }
            }
            return OfficeJson.truncate(sb.toString(), maxChars);
        }
    }

    JsonObject extractText(String path) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");

        return OfficeClassLoader.runIO(() -> {
            String text = extractPlainText(file, OfficeSandbox.MAX_TEXT_CHARS);
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("text", text);
            out.addProperty("length", text.length());
            return out;
        });
    }

    JsonObject addSlide(String path, String slideSpecJson) throws IOException {
        Path webPath = owner_.webPath();
        Path target = OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "pptx", "pptm");
        JsonObject slideSpec = OfficeJson.parseOptionalObject(slideSpecJson, OfficeI18n.get("office.ctx.pptxSlide"));

        return OfficeClassLoader.runIO(() -> {
            try (XMLSlideShow ppt = openOrCreatePresentation(target)) {
                XSLFSlide slide = ppt.createSlide();
                buildSlideFromSpec(ppt, slide, slideSpec, webPath);
                int slideIndex = ppt.getSlides().size();

                if (slideSpec.has("insertAt")) {
                    int requested = OfficeJson.optInt(slideSpec, "insertAt", slideIndex);
                    int targetZero = Math.clamp(requested - 1, 0, Math.max(0, slideIndex - 1));
                    ppt.setSlideOrder(slide, targetZero);
                    slideIndex = targetZero + 1;
                }

                OfficeSandbox.atomicWrite(target, ppt::write);
                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
                out.addProperty("slideIndex", slideIndex);
                out.addProperty("slideCount", ppt.getSlides().size());
                return out;
            }
        });
    }

    JsonObject deleteSlide(String path, int slideIndex) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int zeroIdx = validateSlideIndex(ppt, slideIndex);
                ppt.removeSlide(zeroIdx);
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("deletedSlideIndex", slideIndex);
                out.addProperty("slideCount", ppt.getSlides().size());
                return out;
            }
        });
    }

    JsonObject reorderSlide(String path, int fromIndex, int toIndex) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int fromZero = validateSlideIndex(ppt, fromIndex);
                int toZero = validateSlideIndex(ppt, toIndex);
                XSLFSlide slide = ppt.getSlides().get(fromZero);
                ppt.setSlideOrder(slide, toZero);
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("fromIndex", fromIndex);
                out.addProperty("toIndex", toIndex);
                out.addProperty("slideCount", ppt.getSlides().size());
                return out;
            }
        });
    }

    JsonObject updateSlideText(String path, int slideIndex, String replacementsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject repObj = OfficeJson.parseObject(replacementsJson, OfficeI18n.get("office.ctx.pptxReplacements"));
        Map<String, String> replacements = toReplacementMap(repObj);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int zeroIdx = validateSlideIndex(ppt, slideIndex);
                XSLFSlide slide = ppt.getSlides().get(zeroIdx);
                int count = 0;
                if (!replacements.isEmpty()) {
                    Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
                    count = replaceInSlide(slide, pattern, replacements);
                }
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("slideIndex", slideIndex);
                out.addProperty("replacementCount", count);
                return out;
            }
        });
    }

    JsonObject replaceText(String path, String replacementsJson, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path source = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        Path destination = hasOutput
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "pptx", "pptm")
                : source;
        JsonObject repObj = OfficeJson.parseObject(replacementsJson, OfficeI18n.get("office.ctx.pptxReplacements"));
        Map<String, String> replacements = toReplacementMap(repObj);

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(source);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int count = replaceAllInPresentation(ppt, replacements);
                OfficeSandbox.atomicWrite(destination, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("replacementCount", count);
                return out;
            }
        });
    }

    JsonObject insertImage(String path, int slideIndex, String imagePath, String anchorJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imagePath);
        JsonObject anchorObj = OfficeJson.parseOptionalObject(anchorJson, OfficeI18n.get("office.ctx.pptxAnchor"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int zeroIdx = validateSlideIndex(ppt, slideIndex);
                XSLFSlide slide = ppt.getSlides().get(zeroIdx);
                addPictureToSlide(ppt, slide, img, anchorObj);
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("slideIndex", slideIndex);
                out.addProperty("imagePath", OfficeSandbox.relativeDisplayPath(webPath, img.path()));
                return out;
            }
        });
    }

    JsonObject apply(String path, String operationsJson, String outputPath) throws IOException {
        Path webPath = owner_.webPath();
        boolean hasOutput = (outputPath != null) && !outputPath.trim().isEmpty();
        Path source = hasOutput
                ? OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm")
                : OfficeSandbox.resolveReadOrNewWriteFile(webPath, path, "pptx", "pptm");
        Path destination = hasOutput
                ? OfficeSandbox.resolveWriteFile(webPath, outputPath, "pptx", "pptm")
                : source;

        JsonArray ops = OfficeJson.parseArray(operationsJson, OfficeI18n.get("office.ctx.pptxOperations"));
        if (ops.size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.pptx.tooManyOperations", ops.size(), MAX_OPERATIONS));
        }

        return OfficeClassLoader.runIO(() -> {
            try (XMLSlideShow ppt = openOrCreatePresentation(source)) {
                int applied = 0;
                for (int i = 0; i < ops.size(); i++) {
                    JsonElement el = ops.get(i);
                    if ((el == null) || !el.isJsonObject()) {
                        throw new IllegalArgumentException(
                                OfficeI18n.get("office.json.mustBeObject", "operations[" + i + "]"));
                    }
                    executeBatchOperation(ppt, el.getAsJsonObject(), webPath);
                    applied++;
                }
                OfficeSandbox.atomicWrite(destination, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, destination));
                out.addProperty("operationsApplied", applied);
                out.addProperty("slideCount", ppt.getSlides().size());
                return out;
            }
        });
    }

    JsonObject find(String path, String query, String optionsJson) throws IOException {
        if ((query == null) || query.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "query"));
        }
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        boolean regex = OfficeJson.optBoolean(opts, "regex", false);
        boolean matchCase = OfficeJson.optBoolean(opts, "matchCase", OfficeJson.optBoolean(opts, "caseSensitive", false));
        int limit = Math.clamp(OfficeJson.optInt(opts, "limit", 500), 1, 5000);
        Pattern pattern = regex
                ? Pattern.compile(query, matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                : null;

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                JsonArray matches = new JsonArray();
                boolean truncated = collectPresentationMatches(ppt, query, pattern, matchCase, limit, matches);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("matchCount", matches.size());
                out.addProperty("truncated", truncated);
                out.add("matches", matches);
                return out;
            }
        });
    }

    JsonObject duplicateSlide(String path, int slideIndex, int insertAtIndex) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int newZero = duplicateSlideInternal(ppt, slideIndex, insertAtIndex);
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("sourceSlideIndex", slideIndex);
                out.addProperty("newSlideIndex", newZero + 1);
                out.addProperty("slideCount", ppt.getSlides().size());
                return out;
            }
        });
    }

    JsonObject renderSlide(String path, int slideIndex, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            RenderedSlidePng png = renderSlidePngBytes(file, slideIndex, opts);
            String b64 = Base64.getEncoder().encodeToString(png.bytes());
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("slideIndex", slideIndex);
            out.addProperty("widthPx", png.widthPx());
            out.addProperty("heightPx", png.heightPx());
            out.addProperty("mimeType", "image/png");
            out.addProperty("base64", b64);
            out.addProperty("dataUrl", "data:image/png;base64," + b64);
            return out;
        });
    }

    JsonObject renderSlideToFile(String path, int slideIndex, String outputPath, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        Path outFile = OfficeSandbox.resolveWriteFile(webPath, outputPath, "png");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));

        return OfficeClassLoader.runIO(() -> {
            RenderedSlidePng png = renderSlidePngBytes(file, slideIndex, opts);
            OfficeSandbox.atomicWrite(outFile, out -> out.write(png.bytes()));

            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, outFile));
            out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("slideIndex", slideIndex);
            out.addProperty("widthPx", png.widthPx());
            out.addProperty("heightPx", png.heightPx());
            out.addProperty("sizeBytes", png.bytes().length);
            return out;
        });
    }

    JsonObject addChart(String path, int slideIndex, String chartJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject spec = OfficeJson.parseObject(chartJson, OfficeI18n.get("office.ctx.pptxChart"));

        return OfficeClassLoader.runIO(() -> {
            try (InputStream in = Files.newInputStream(file);
                    XMLSlideShow ppt = new XMLSlideShow(in)) {
                int zeroIdx = validateSlideIndex(ppt, slideIndex);
                XSLFSlide slide = ppt.getSlides().get(zeroIdx);
                String title = addChartToSlide(ppt, slide, spec);
                OfficeSandbox.atomicWrite(file, ppt::write);

                JsonObject out = OfficeJson.ok();
                out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
                out.addProperty("slideIndex", slideIndex);
                out.addProperty("title", nonNull(title));
                return out;
            }
        });
    }

    JsonObject extractImages(String path, String outputDir, String optionsJson) throws IOException {
        Path webPath = owner_.webPath();
        Path file = OfficeSandbox.resolveReadFile(webPath, path, "pptx", "pptm");
        JsonObject opts = OfficeJson.parseOptionalObject(optionsJson, OfficeI18n.get("office.ctx.options"));
        String password = OfficeJson.optString(opts, "password");
        return OfficeClassLoader.runIO(() -> extractImages(webPath, file, outputDir, password));
    }

    JsonObject extractImages(Path webPath, Path file, String outputDir, String password) throws IOException {
        Path outDir = OfficeSandbox.resolveOutputDirectory(webPath, outputDir);
        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                XMLSlideShow ppt = new XMLSlideShow(in)) {
            JsonArray saved = new JsonArray();
            int index = 1;
            for (XSLFPictureData pic : ppt.getPictureData()) {
                if ((pic == null) || (pic.getData() == null)) {
                    continue;
                }
                saved.add(Office.saveExtractedImage(
                        webPath, outDir, index++, pic.suggestFileExtension(), pic.getContentType(), pic.getData()));
            }
            JsonObject out = OfficeJson.ok();
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, file));
            out.addProperty("outputDir", OfficeSandbox.relativeDisplayPath(webPath, outDir));
            out.addProperty("imageCount", saved.size());
            out.add("images", saved);
            return out;
        }
    }

    // ---- Shared Cross-Run Replacement Helpers (also used by TemplateEngine) ----

    static int replaceAllInPresentation(XMLSlideShow ppt, Map<String, String> replacements) {
        if (replacements.isEmpty()) {
            return 0;
        }
        Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
        int count = 0;
        for (XSLFSlide slide : ppt.getSlides()) {
            count += replaceInSlide(slide, pattern, replacements);
        }
        return count;
    }

    static int replaceInSlide(XSLFSlide slide, Pattern pattern, Map<String, String> replacements) {
        int count = replaceInShapeContainer(slide, pattern, replacements);
        XSLFNotes notes = slide.getNotes();
        if (notes != null) {
            count += replaceInShapeContainer(notes, pattern, replacements);
        }
        return count;
    }

    static int replaceInShapeContainer(
            XSLFShapeContainer container, Pattern pattern, Map<String, String> replacements) {
        int count = 0;
        for (XSLFShape shape : container.getShapes()) {
            if (shape instanceof XSLFTextShape textShape) {
                for (XSLFTextParagraph p : textShape.getTextParagraphs()) {
                    count += replaceInTextParagraph(p, pattern, replacements);
                }
            } else if (shape instanceof XSLFGroupShape group) {
                count += replaceInShapeContainer(group, pattern, replacements);
            } else if (shape instanceof XSLFTable table) {
                for (XSLFTableRow row : table.getRows()) {
                    for (XSLFTableCell cell : row.getCells()) {
                        for (XSLFTextParagraph p : cell.getTextParagraphs()) {
                            count += replaceInTextParagraph(p, pattern, replacements);
                        }
                    }
                }
            }
        }
        return count;
    }

    static int replaceInTextParagraph(
            XSLFTextParagraph paragraph, Pattern pattern, Map<String, String> replacements) {
        if ((paragraph == null) || (pattern == null) || replacements.isEmpty()) {
            return 0;
        }
        List<XSLFTextRun> allRuns = paragraph.getTextRuns();
        if (allRuns.isEmpty()) {
            return 0;
        }

        // Split into contiguous segments separated by CTTextLineBreak so line breaks are never overwritten.
        int totalReplaced = 0;
        List<XSLFTextRun> segmentRuns = new ArrayList<>();
        for (XSLFTextRun run : allRuns) {
            if (run.getXmlObject() instanceof CTTextLineBreak) {
                totalReplaced += replaceInRunSegment(segmentRuns, pattern, replacements);
                segmentRuns.clear();
            } else {
                segmentRuns.add(run);
            }
        }
        totalReplaced += replaceInRunSegment(segmentRuns, pattern, replacements);
        return totalReplaced;
    }

    private static int replaceInRunSegment(
            List<XSLFTextRun> runs, Pattern pattern, Map<String, String> replacements) {
        if (runs.isEmpty()) {
            return 0;
        }
        List<RunSpan> spans = new ArrayList<>(runs.size());
        StringBuilder fullText = new StringBuilder();
        for (int i = 0; i < runs.size(); i++) {
            String txt = nonNull(runs.get(i).getRawText());
            int start = fullText.length();
            fullText.append(txt);
            spans.add(new RunSpan(i, start, fullText.length(), txt));
        }

        String textStr = fullText.toString();
        if (textStr.isEmpty()) {
            return 0;
        }
        Matcher matcher = pattern.matcher(textStr);
        List<MatchSpan> matches = new ArrayList<>();
        while (matcher.find()) {
            String key = matcher.group();
            if (replacements.containsKey(key)) {
                matches.add(new MatchSpan(matcher.start(), matcher.end(), nonNull(replacements.get(key))));
            }
        }
        if (matches.isEmpty()) {
            return 0;
        }

        // Apply matches right-to-left to preserve earlier run offsets.
        for (int m = matches.size() - 1; m >= 0; m--) {
            MatchSpan match = matches.get(m);
            int firstIdx = -1;
            int lastIdx = -1;
            for (int i = 0; i < spans.size(); i++) {
                RunSpan span = spans.get(i);
                if (span.start() == span.end()) {
                    continue;
                }
                if ((firstIdx < 0) && (match.start() < span.end()) && (match.end() > span.start())) {
                    firstIdx = i;
                }
                if ((match.start() < span.end()) && (match.end() > span.start())) {
                    lastIdx = i;
                }
            }
            if ((firstIdx < 0) || (lastIdx < 0)) {
                continue;
            }
            RunSpan firstSpan = spans.get(firstIdx);
            RunSpan lastSpan = spans.get(lastIdx);
            String prefix = firstSpan.text().substring(0, match.start() - firstSpan.start());
            String suffix = lastSpan.text().substring(match.end() - lastSpan.start());

            if (firstIdx == lastIdx) {
                String updated = prefix + match.replacement() + suffix;
                runs.get(firstIdx).setText(updated);
                spans.set(firstIdx, new RunSpan(firstIdx, firstSpan.start(),
                        firstSpan.start() + updated.length(), updated));
            } else {
                String updatedFirst = prefix + match.replacement();
                runs.get(firstIdx).setText(updatedFirst);
                spans.set(firstIdx, new RunSpan(firstIdx, firstSpan.start(),
                        firstSpan.start() + updatedFirst.length(), updatedFirst));
                for (int k = firstIdx + 1; k < lastIdx; k++) {
                    runs.get(k).setText("");
                    RunSpan mid = spans.get(k);
                    spans.set(k, new RunSpan(k, mid.start(), mid.start(), ""));
                }
                runs.get(lastIdx).setText(suffix);
                spans.set(lastIdx, new RunSpan(lastIdx, lastSpan.start(),
                        lastSpan.start() + suffix.length(), suffix));
            }
        }
        return matches.size();
    }

    // ---- Internal Building & Inspection Helpers ----

    private static XMLSlideShow openOrCreatePresentation(Path target) throws IOException {
        if (Files.exists(target)) {
            try (InputStream in = Files.newInputStream(target)) {
                return new XMLSlideShow(in);
            }
        }
        XMLSlideShow ppt = new XMLSlideShow();
        ppt.setPageSize(new Dimension(DEFAULT_WIDTH_PT, DEFAULT_HEIGHT_PT));
        return ppt;
    }

    private static void applySlideSize(XMLSlideShow ppt, JsonElement sizeEl) {
        if ((sizeEl == null) || sizeEl.isJsonNull()) {
            ppt.setPageSize(new Dimension(DEFAULT_WIDTH_PT, DEFAULT_HEIGHT_PT));
            return;
        }
        if (sizeEl.isJsonPrimitive() && sizeEl.getAsJsonPrimitive().isString()) {
            String preset = sizeEl.getAsString().trim();
            if ("4:3".equals(preset)) {
                ppt.setPageSize(new Dimension(720, 540));
            } else if ("16:9".equals(preset)) {
                ppt.setPageSize(new Dimension(960, 540));
            } else {
                throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidSize", preset));
            }
            return;
        }
        if (sizeEl.isJsonObject()) {
            JsonObject obj = sizeEl.getAsJsonObject();
            int w = OfficeJson.optInt(obj, "widthPt", DEFAULT_WIDTH_PT);
            int h = OfficeJson.optInt(obj, "heightPt", DEFAULT_HEIGHT_PT);
            if ((w < 72) || (w > 4032) || (h < 72) || (h > 4032)) {
                throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidSize", w + "x" + h));
            }
            ppt.setPageSize(new Dimension(w, h));
            return;
        }
        throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidSize", String.valueOf(sizeEl)));
    }

    private static void buildSlideFromSpec(XMLSlideShow ppt, XSLFSlide slide, JsonObject spec, Path webPath)
            throws IOException {
        Dimension page = ppt.getPageSize();
        double slideW = (page != null) ? page.width : DEFAULT_WIDTH_PT;
        double slideH = (page != null) ? page.height : DEFAULT_HEIGHT_PT;

        String bgColor = OfficeJson.optString(spec, "backgroundColor");
        if ((bgColor != null) && !bgColor.trim().isEmpty()) {
            slide.getBackground().setFillColor(parseColor(bgColor));
        }

        double marginX = 48.0;
        double contentWidth = Math.max(120.0, slideW - (marginX * 2));
        double nextY = 36.0;

        String title = OfficeJson.optString(spec, "title");
        if ((title != null) && !title.isEmpty()) {
            XSLFTextBox titleBox = slide.createTextBox();
            titleBox.setAnchor(new Rectangle2D.Double(marginX, nextY, contentWidth, 56.0));
            XSLFTextParagraph p = resetAndFirstParagraph(titleBox);
            XSLFTextRun run = p.addNewTextRun();
            run.setText(title);
            run.setFontSize(28.0);
            run.setBold(true);
            String titleColor = OfficeJson.optString(spec, "titleColor");
            if (titleColor != null) {
                run.setFontColor(parseColor(titleColor));
            }
            nextY += 64.0;
        }

        String subtitle = OfficeJson.optString(spec, "subtitle");
        if ((subtitle != null) && !subtitle.isEmpty()) {
            XSLFTextBox subBox = slide.createTextBox();
            subBox.setAnchor(new Rectangle2D.Double(marginX, nextY, contentWidth, 40.0));
            XSLFTextParagraph p = resetAndFirstParagraph(subBox);
            XSLFTextRun run = p.addNewTextRun();
            run.setText(subtitle);
            run.setFontSize(16.0);
            run.setFontColor(new Color(0x55, 0x55, 0x55));
            nextY += 48.0;
        }

        JsonArray bullets = OfficeJson.optArray(spec, "bullets");
        if ((bullets != null) && !bullets.isEmpty()) {
            XSLFTextBox bulletBox = slide.createTextBox();
            double boxH = Math.max(80.0, slideH - nextY - 40.0);
            bulletBox.setAnchor(new Rectangle2D.Double(marginX, nextY, contentWidth, boxH));
            XSLFTextParagraph firstPara = resetAndFirstParagraph(bulletBox);
            boolean usedFirst = false;
            for (int i = 0; i < bullets.size(); i++) {
                JsonElement bEl = bullets.get(i);
                if ((bEl == null) || bEl.isJsonNull()) {
                    continue;
                }
                XSLFTextParagraph p = usedFirst ? bulletBox.addNewTextParagraph() : firstPara;
                usedFirst = true;
                p.setBullet(true);
                p.setSpaceAfter(8.0);
                XSLFTextRun run = p.addNewTextRun();
                if (bEl.isJsonObject()) {
                    JsonObject bObj = bEl.getAsJsonObject();
                    run.setText(OfficeJson.optString(bObj, "text", ""));
                    applyTextRunStyle(run, bObj, 18.0);
                    Integer level = OfficeJson.optInt(bObj, "level");
                    if (level != null) {
                        p.setIndentLevel(Math.max(0, level.intValue()));
                    }
                } else {
                    run.setText(bEl.getAsString());
                    run.setFontSize(18.0);
                }
            }
        }

        JsonArray elements = OfficeJson.optArray(spec, "elements");
        if (elements != null) {
            for (int i = 0; i < elements.size(); i++) {
                JsonElement el = elements.get(i);
                if ((el == null) || !el.isJsonObject()) {
                    throw new IllegalArgumentException(
                            OfficeI18n.get("office.json.mustBeObject", "elements[" + i + "]"));
                }
                addSlideElement(ppt, slide, el.getAsJsonObject(), webPath);
            }
        }

        String notes = OfficeJson.optString(spec, "notes");
        if (notes != null) {
            setSlideNotes(ppt, slide, notes);
        }
    }

    private static void addSlideElement(
            XMLSlideShow ppt, XSLFSlide slide, JsonObject elObj, Path webPath) throws IOException {
        String type = OfficeJson.optString(elObj, "type", "text").trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "text" -> addTextElement(slide, elObj);
            case "shape" -> addShapeElement(slide, elObj);
            case "table" -> addTableElement(slide, elObj);
            case "chart" -> addChartToSlide(ppt, slide, elObj);
            case "image" -> {
                String imgPath = OfficeJson.optString(elObj, "imagePath", OfficeJson.optString(elObj, "path"));
                if ((imgPath == null) || imgPath.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "path"));
                }
                OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imgPath);
                addPictureToSlide(ppt, slide, img, elObj);
            }
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.pptx.unknownElementType", type));
        }
    }

    private static void addTextElement(XSLFSlide slide, JsonObject spec) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(readBounds(spec, 48.0, 48.0, 400.0, 80.0));
        applyShapeFillAndLine(box, spec);
        populateTextShape(box, spec);
    }

    private static void addShapeElement(XSLFSlide slide, JsonObject spec) {
        XSLFAutoShape shape = slide.createAutoShape();
        shape.setShapeType(parseShapeType(OfficeJson.optString(spec, "shape", "rect")));
        shape.setAnchor(readBounds(spec, 100.0, 100.0, 200.0, 100.0));
        applyShapeFillAndLine(shape, spec);
        if (spec.has("text") || spec.has("paragraphs") || spec.has("runs")) {
            populateTextShape(shape, spec);
        }
    }

    private static void populateTextShape(XSLFTextShape shape, JsonObject spec) {
        XSLFTextParagraph firstPara = resetAndFirstParagraph(shape);
        JsonArray paragraphs = OfficeJson.optArray(spec, "paragraphs");
        if (paragraphs != null) {
            boolean usedFirst = false;
            for (int i = 0; i < paragraphs.size(); i++) {
                JsonElement pEl = paragraphs.get(i);
                XSLFTextParagraph p = usedFirst ? shape.addNewTextParagraph() : firstPara;
                usedFirst = true;
                if ((pEl != null) && pEl.isJsonObject()) {
                    applyParagraphObj(p, pEl.getAsJsonObject());
                } else if ((pEl != null) && !pEl.isJsonNull()) {
                    XSLFTextRun run = p.addNewTextRun();
                    run.setText(pEl.getAsString());
                    applyTextRunStyle(run, spec, 16.0);
                }
            }
            return;
        }

        XSLFTextParagraph p = firstPara;
        applyParagraphProps(p, spec);
        JsonArray runs = OfficeJson.optArray(spec, "runs");
        if (runs != null) {
            for (int i = 0; i < runs.size(); i++) {
                JsonElement rEl = runs.get(i);
                if ((rEl == null) || rEl.isJsonNull()) {
                    continue;
                }
                XSLFTextRun run = p.addNewTextRun();
                if (rEl.isJsonObject()) {
                    JsonObject rObj = rEl.getAsJsonObject();
                    run.setText(OfficeJson.optString(rObj, "text", ""));
                    applyTextRunStyle(run, rObj, 16.0);
                } else {
                    run.setText(rEl.getAsString());
                    applyTextRunStyle(run, spec, 16.0);
                }
            }
        } else {
            String text = OfficeJson.optString(spec, "text", "");
            XSLFTextRun run = p.addNewTextRun();
            run.setText(text);
            applyTextRunStyle(run, spec, 16.0);
        }
    }

    private static void applyParagraphObj(XSLFTextParagraph p, JsonObject pObj) {
        applyParagraphProps(p, pObj);
        JsonArray runs = OfficeJson.optArray(pObj, "runs");
        if (runs != null) {
            for (JsonElement rEl : runs) {
                if ((rEl == null) || rEl.isJsonNull()) {
                    continue;
                }
                XSLFTextRun run = p.addNewTextRun();
                if (rEl.isJsonObject()) {
                    JsonObject rObj = rEl.getAsJsonObject();
                    run.setText(OfficeJson.optString(rObj, "text", ""));
                    applyTextRunStyle(run, rObj, 16.0);
                } else {
                    run.setText(rEl.getAsString());
                }
            }
        } else {
            XSLFTextRun run = p.addNewTextRun();
            run.setText(OfficeJson.optString(pObj, "text", ""));
            applyTextRunStyle(run, pObj, 16.0);
        }
    }

    private static void applyParagraphProps(XSLFTextParagraph p, JsonObject spec) {
        String align = OfficeJson.optString(spec, "align");
        if (align != null) {
            p.setTextAlign(switch (align.trim().toLowerCase(Locale.ROOT)) {
                case "center" -> TextParagraph.TextAlign.CENTER;
                case "right" -> TextParagraph.TextAlign.RIGHT;
                case "justify" -> TextParagraph.TextAlign.JUSTIFY;
                default -> TextParagraph.TextAlign.LEFT;
            });
        }
        Boolean bullet = OfficeJson.optBoolean(spec, "bullet");
        if (bullet != null) {
            p.setBullet(bullet.booleanValue());
        }
    }

    private static void applyTextRunStyle(XSLFTextRun run, JsonObject spec, double defaultFontSize) {
        Double fs = OfficeJson.optDouble(spec, "fontSize");
        run.setFontSize((fs != null) ? fs : Double.valueOf(defaultFontSize));
        String fontName = OfficeJson.optString(spec, "fontName");
        if (fontName != null) {
            run.setFontFamily(fontName);
        }
        Boolean bold = OfficeJson.optBoolean(spec, "bold");
        if (bold != null) {
            run.setBold(bold.booleanValue());
        }
        Boolean italic = OfficeJson.optBoolean(spec, "italic");
        if (italic != null) {
            run.setItalic(italic.booleanValue());
        }
        Boolean underline = OfficeJson.optBoolean(spec, "underline");
        if (underline != null) {
            run.setUnderlined(underline.booleanValue());
        }
        Boolean strike = OfficeJson.optBoolean(spec, "strike");
        if (strike != null) {
            run.setStrikethrough(strike.booleanValue());
        }
        String color = OfficeJson.optString(spec, "color");
        if (color != null) {
            run.setFontColor(parseColor(color));
        }
        String url = OfficeJson.optString(spec, "url", OfficeJson.optString(spec, "href"));
        if ((url != null) && !url.trim().isEmpty()) {
            String safeUrl = validateSafePptxHyperlink(url);
            XSLFHyperlink hl = run.createHyperlink();
            hl.setAddress(safeUrl);
            if (!spec.has("underline")) {
                run.setUnderlined(true);
            }
        }
    }

    private static void applyShapeFillAndLine(XSLFTextShape shape, JsonObject spec) {
        String fillColor = OfficeJson.optString(spec, "fillColor");
        if (fillColor != null) {
            shape.setFillColor(parseColor(fillColor));
        }
        String lineColor = OfficeJson.optString(spec, "lineColor");
        if (lineColor != null) {
            shape.setLineColor(parseColor(lineColor));
        }
        Double lineWidth = OfficeJson.optDouble(spec, "lineWidth");
        if (lineWidth != null) {
            shape.setLineWidth(lineWidth.doubleValue());
        }
    }

    private static XSLFTable addTableElement(XSLFSlide slide, JsonObject spec) {
        List<String> headers = OfficeJson.optStringList(spec, "headers");
        JsonArray rows = OfficeJson.optArray(spec, "rows");
        int cols = (headers != null) ? headers.size() : 0;
        if (rows != null) {
            for (JsonElement rEl : rows) {
                if ((rEl != null) && rEl.isJsonArray()) {
                    cols = Math.max(cols, rEl.getAsJsonArray().size());
                }
            }
        }
        if (cols <= 0) {
            cols = 1;
        }

        int totalRows = ((headers != null) ? 1 : 0) + ((rows != null) ? rows.size() : 0);
        if (totalRows <= 0) {
            totalRows = 1;
        }

        Rectangle2D bounds = readBounds(spec, 48.0, 120.0, 640.0, Math.max(60.0, totalRows * 32.0));
        XSLFTable table = slide.createTable(totalRows, cols);
        table.setAnchor(bounds);

        double colW = bounds.getWidth() / cols;
        for (int c = 0; c < cols; c++) {
            table.setColumnWidth(c, colW);
        }

        String headerFill = OfficeJson.optString(spec, "headerFill", "#2B579A");
        String headerTextColor = OfficeJson.optString(spec, "headerTextColor", "#FFFFFF");
        int rowCursor = 0;

        if (headers != null) {
            XSLFTableRow hdrRow = table.getRows().get(rowCursor++);
            hdrRow.setHeight(32.0);
            for (int c = 0; c < cols; c++) {
                XSLFTableCell cell = hdrRow.getCells().get(c);
                cell.setFillColor(parseColor(headerFill));
                XSLFTextParagraph p = resetAndFirstParagraph(cell);
                XSLFTextRun run = p.addNewTextRun();
                run.setText((c < headers.size()) ? nonNull(headers.get(c)) : "");
                run.setBold(true);
                run.setFontSize(13.0);
                run.setFontColor(parseColor(headerTextColor));
            }
        }

        if (rows != null) {
            for (JsonElement rEl : rows) {
                XSLFTableRow tRow = table.getRows().get(rowCursor++);
                tRow.setHeight(28.0);
                if ((rEl == null) || !rEl.isJsonArray()) {
                    continue;
                }
                JsonArray rArr = rEl.getAsJsonArray();
                for (int c = 0; c < cols; c++) {
                    XSLFTableCell cell = tRow.getCells().get(c);
                    XSLFTextParagraph p = resetAndFirstParagraph(cell);
                    XSLFTextRun run = p.addNewTextRun();
                    String text = ((c < rArr.size()) && (rArr.get(c) != null) && !rArr.get(c).isJsonNull())
                            ? rArr.get(c).getAsString()
                            : "";
                    run.setText(text);
                    run.setFontSize(12.0);
                }
            }
        }
        return table;
    }

    private static void addPictureToSlide(
            XMLSlideShow ppt, XSLFSlide slide, OfficeSandbox.ImageData img, JsonObject anchorObj) {
        PictureData.PictureType slType = toSlidePictureType(img.pictureType());
        XSLFPictureData picData = ppt.addPicture(img.bytes(), slType);
        XSLFPictureShape pic = slide.createPicture(picData);

        double x = OfficeJson.optDouble(anchorObj, "x", 60.0);
        double y = OfficeJson.optDouble(anchorObj, "y", 100.0);
        Double reqW = optDim(anchorObj, "w", "width", "widthPt");
        Double reqH = optDim(anchorObj, "h", "height", "heightPt");

        double naturalW = img.widthPx() * 72.0 / 96.0;
        double naturalH = img.heightPx() * 72.0 / 96.0;
        double aspect = (naturalH > 0) ? (naturalW / naturalH) : 1.0;

        double w;
        double h;
        if ((reqW != null) && (reqH != null)) {
            w = reqW.doubleValue();
            h = reqH.doubleValue();
        } else if (reqW != null) {
            w = reqW.doubleValue();
            h = w / aspect;
        } else if (reqH != null) {
            h = reqH.doubleValue();
            w = h * aspect;
        } else {
            w = Math.min(naturalW, 400.0);
            h = w / aspect;
        }
        pic.setAnchor(new Rectangle2D.Double(x, y, w, h));
    }

    private static Double optDim(JsonObject obj, String k1, String k2, String k3) {
        Double v = OfficeJson.optDouble(obj, k1);
        if (v != null) {
            return v;
        }
        v = OfficeJson.optDouble(obj, k2);
        if (v != null) {
            return v;
        }
        return OfficeJson.optDouble(obj, k3);
    }

    private static PictureData.PictureType toSlidePictureType(org.apache.poi.common.usermodel.PictureType type) {
        return switch (type) {
            case PNG -> PictureData.PictureType.PNG;
            case JPEG -> PictureData.PictureType.JPEG;
            case GIF -> PictureData.PictureType.GIF;
            case BMP, DIB -> PictureData.PictureType.BMP;
            default -> PictureData.PictureType.PNG;
        };
    }

    private static void setSlideNotes(XMLSlideShow ppt, XSLFSlide slide, String notesText) {
        XSLFNotes notes = ppt.getNotesSlide(slide);
        if (notes == null) {
            return;
        }
        XSLFTextShape target = null;
        for (XSLFShape shape : notes.getShapes()) {
            if (shape instanceof XSLFTextShape ts && (ts.getTextType() == Placeholder.BODY)) {
                target = ts;
                break;
            }
        }
        if (target == null) {
            target = notes.createTextBox();
        }
        XSLFTextParagraph p = resetAndFirstParagraph(target);
        XSLFTextRun run = p.addNewTextRun();
        run.setText(notesText);
    }

    static XSLFTextParagraph resetAndFirstParagraph(XSLFTextShape shape) {
        shape.clearText();
        return shape.getTextParagraphs().isEmpty()
                ? shape.addNewTextParagraph()
                : shape.getTextParagraphs().get(0);
    }

    private static void executeBatchOperation(XMLSlideShow ppt, JsonObject opObj, Path webPath) throws IOException {
        String op = OfficeJson.optString(opObj, "op");
        if ((op == null) || op.trim().isEmpty()) {
            op = OfficeJson.requireString(opObj, "type");
        }
        String normalized = op.trim().toLowerCase(Locale.ROOT);

        switch (normalized) {
            case "addslide" -> {
                XSLFSlide slide = ppt.createSlide();
                buildSlideFromSpec(ppt, slide, opObj, webPath);
                if (opObj.has("insertAt")) {
                    int idx = OfficeJson.optInt(opObj, "insertAt", ppt.getSlides().size());
                    int targetZero = Math.clamp(idx - 1, 0, Math.max(0, ppt.getSlides().size() - 1));
                    ppt.setSlideOrder(slide, targetZero);
                }
            }
            case "deleteslide" -> {
                int slideIndex = OfficeJson.optInt(opObj, "slideIndex", OfficeJson.optInt(opObj, "index", 1));
                ppt.removeSlide(validateSlideIndex(ppt, slideIndex));
            }
            case "reorderslide" -> {
                int fromIndex = OfficeJson.optInt(opObj, "fromIndex", 1);
                int toIndex = OfficeJson.optInt(opObj, "toIndex", 1);
                int fromZero = validateSlideIndex(ppt, fromIndex);
                int toZero = validateSlideIndex(ppt, toIndex);
                ppt.setSlideOrder(ppt.getSlides().get(fromZero), toZero);
            }
            case "addtext" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                addTextElement(slide, opObj);
            }
            case "addshape" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                addShapeElement(slide, opObj);
            }
            case "addtable" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                addTableElement(slide, opObj);
            }
            case "insertimage" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                String imgPath = OfficeJson.optString(opObj, "imagePath", OfficeJson.optString(opObj, "path"));
                if ((imgPath == null) || imgPath.trim().isEmpty()) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", "imagePath"));
                }
                OfficeSandbox.ImageData img = OfficeSandbox.resolveImageFile(webPath, imgPath);
                JsonObject anchor = OfficeJson.optObject(opObj, "anchor");
                addPictureToSlide(ppt, slide, img, (anchor != null) ? anchor : opObj);
            }
            case "setnotes" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                setSlideNotes(ppt, slide, OfficeJson.optString(opObj, "notes", OfficeJson.optString(opObj, "text", "")));
            }
            case "setbackground" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                String color = OfficeJson.requireString(opObj, "color");
                slide.getBackground().setFillColor(parseColor(color));
            }
            case "duplicateslide" -> {
                int srcIndex = OfficeJson.optInt(opObj, "slideIndex", OfficeJson.optInt(opObj, "index", 1));
                int insertAt = OfficeJson.optInt(opObj, "insertAt", OfficeJson.optInt(opObj, "insertAtIndex", 0));
                duplicateSlideInternal(ppt, srcIndex, insertAt);
            }
            case "addchart" -> {
                XSLFSlide slide = resolveSlide(ppt, opObj);
                JsonObject chart = OfficeJson.optObject(opObj, "chart");
                addChartToSlide(ppt, slide, (chart != null) ? chart : opObj);
            }
            case "replacetext" -> {
                JsonObject repObj = OfficeJson.optObject(opObj, "replacements");
                if (repObj == null) {
                    throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldObject", "replacements"));
                }
                Map<String, String> replacements = toReplacementMap(repObj);
                if (!replacements.isEmpty()) {
                    Pattern pattern = WordEngine.buildAlternationPattern(replacements.keySet());
                    if (opObj.has("slideIndex")) {
                        XSLFSlide slide = resolveSlide(ppt, opObj);
                        replaceInSlide(slide, pattern, replacements);
                    } else {
                        replaceAllInPresentation(ppt, replacements);
                    }
                }
            }
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.pptx.unknownOperation", op));
        }
    }

    private record RenderedSlidePng(byte[] bytes, int widthPx, int heightPx) {
    }

    private static RenderedSlidePng renderSlidePngBytes(Path file, int slideIndex, JsonObject opts) throws IOException {
        double scale = OfficeJson.optDouble(opts, "scale", 1.0);
        if (!Double.isFinite(scale) || (scale <= 0.1) || (scale > 4.0)) {
            throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidScale", scale));
        }
        String password = OfficeJson.optString(opts, "password");
        String bgHex = OfficeJson.optString(opts, "backgroundColor", "#FFFFFF");
        Color bgColor = parseColor(bgHex);

        try (InputStream in = OfficeCrypto.openStreamMaybeDecrypt(file, password);
                XMLSlideShow ppt = new XMLSlideShow(in)) {
            int zeroIdx = validateSlideIndex(ppt, slideIndex);
            XSLFSlide slide = ppt.getSlides().get(zeroIdx);
            Dimension pgSize = ppt.getPageSize();
            int widthPx = Math.max(1, (int) Math.round(pgSize.width * scale));
            int heightPx = Math.max(1, (int) Math.round(pgSize.height * scale));

            BufferedImage img = new BufferedImage(widthPx, heightPx, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2d = img.createGraphics();
            try {
                g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2d.setPaint(bgColor);
                g2d.fillRect(0, 0, widthPx, heightPx);
                g2d.scale(scale, scale);
                slide.draw(g2d);
            } finally {
                g2d.dispose();
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", baos);
            return new RenderedSlidePng(baos.toByteArray(), widthPx, heightPx);
        }
    }

    private static int duplicateSlideInternal(XMLSlideShow ppt, int slideIndex, int insertAtIndex) {
        int srcZero = validateSlideIndex(ppt, slideIndex);
        XSLFSlide src = ppt.getSlides().get(srcZero);
        XSLFSlide copy = ppt.createSlide(src.getSlideLayout());
        copy.importContent(src);
        int lastZero = ppt.getSlides().size() - 1;
        int targetZero = (insertAtIndex >= 1)
                ? Math.clamp(insertAtIndex - 1, 0, lastZero)
                : Math.min(srcZero + 1, lastZero);
        if (targetZero != lastZero) {
            ppt.setSlideOrder(copy, targetZero);
        }
        return targetZero;
    }

    private static String addChartToSlide(XMLSlideShow ppt, XSLFSlide slide, JsonObject spec) {
        String typeStr = OfficeJson.optString(spec, "type", "column").trim().toLowerCase(Locale.ROOT);
        ChartTypes chartType = switch (typeStr) {
            case "column", "col", "bar" -> ChartTypes.BAR;
            case "line" -> ChartTypes.LINE;
            case "pie" -> ChartTypes.PIE;
            case "area" -> ChartTypes.AREA;
            case "scatter" -> ChartTypes.SCATTER;
            default -> throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidChart", typeStr));
        };

        JsonArray catArr = OfficeJson.optArray(spec, "categories");
        if ((catArr == null) || catArr.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidChart", "missing categories"));
        }
        JsonArray seriesArr = OfficeJson.optArray(spec, "series");
        if ((seriesArr == null) || seriesArr.isEmpty()) {
            if (spec.has("values")) {
                seriesArr = new JsonArray();
                JsonObject single = new JsonObject();
                single.addProperty("name", OfficeJson.optString(spec, "seriesName", "Series 1"));
                single.add("values", spec.get("values"));
                seriesArr.add(single);
            } else {
                throw new IllegalArgumentException(OfficeI18n.get("office.pptx.invalidChart", "missing series"));
            }
        }

        XSLFChart chart = ppt.createChart();
        String title = OfficeJson.optString(spec, "title");
        if ((title != null) && !title.isEmpty()) {
            chart.setTitleText(title);
            chart.setTitleOverlay(false);
        }
        String legendPos = OfficeJson.optString(spec, "legendPosition", "bottom").trim().toLowerCase(Locale.ROOT);
        if (!"none".equals(legendPos)) {
            XDDFChartLegend legend = chart.getOrAddLegend();
            legend.setPosition(switch (legendPos) {
                case "top" -> LegendPosition.TOP;
                case "left" -> LegendPosition.LEFT;
                case "right" -> LegendPosition.RIGHT;
                case "topright", "top_right" -> LegendPosition.TOP_RIGHT;
                default -> LegendPosition.BOTTOM;
            });
        }

        XDDFChartData data;
        if (chartType == ChartTypes.PIE) {
            data = chart.createData(ChartTypes.PIE, null, null);
        } else if (chartType == ChartTypes.SCATTER) {
            XDDFValueAxis bottom = chart.createValueAxis(AxisPosition.BOTTOM);
            XDDFValueAxis left = chart.createValueAxis(AxisPosition.LEFT);
            bottom.setCrosses(AxisCrosses.AUTO_ZERO);
            left.setCrosses(AxisCrosses.AUTO_ZERO);
            data = chart.createData(ChartTypes.SCATTER, bottom, left);
        } else {
            XDDFCategoryAxis bottom = chart.createCategoryAxis(AxisPosition.BOTTOM);
            XDDFValueAxis left = chart.createValueAxis(AxisPosition.LEFT);
            left.setCrosses(AxisCrosses.AUTO_ZERO);
            data = chart.createData(chartType, bottom, left);
            if (data instanceof XDDFBarChartData barData) {
                barData.setBarDirection("bar".equals(typeStr) ? BarDirection.BAR : BarDirection.COL);
                barData.setBarGrouping(OfficeJson.optBoolean(spec, "stacked", false)
                        ? BarGrouping.STACKED
                        : BarGrouping.CLUSTERED);
            }
        }

        XDDFDataSource<?> cats;
        if (chartType == ChartTypes.SCATTER) {
            Double[] xVals = new Double[catArr.size()];
            for (int i = 0; i < catArr.size(); i++) {
                xVals[i] = ((catArr.get(i) != null) && !catArr.get(i).isJsonNull())
                        ? Double.valueOf(catArr.get(i).getAsDouble()) : Double.valueOf(0.0);
            }
            cats = XDDFDataSourcesFactory.fromArray(xVals);
        } else {
            String[] catStrs = new String[catArr.size()];
            for (int i = 0; i < catArr.size(); i++) {
                catStrs[i] = ((catArr.get(i) != null) && !catArr.get(i).isJsonNull())
                        ? catArr.get(i).getAsString() : "";
            }
            cats = XDDFDataSourcesFactory.fromArray(catStrs);
        }

        for (int i = 0; i < seriesArr.size(); i++) {
            JsonElement el = seriesArr.get(i);
            if ((el == null) || !el.isJsonObject()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", "series[" + i + "]"));
            }
            JsonObject sObj = el.getAsJsonObject();
            JsonArray valArr = OfficeJson.optArray(sObj, "values");
            if ((valArr == null) || (valArr.size() != catArr.size())) {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.pptx.invalidChart", "series[" + i + "].values length mismatch"));
            }
            Double[] yVals = new Double[valArr.size()];
            for (int k = 0; k < valArr.size(); k++) {
                yVals[k] = ((valArr.get(k) != null) && !valArr.get(k).isJsonNull())
                        ? Double.valueOf(valArr.get(k).getAsDouble()) : Double.valueOf(0.0);
            }
            XDDFNumericalDataSource<Double> vals = XDDFDataSourcesFactory.fromArray(yVals);
            XDDFChartData.Series s = data.addSeries(cats, vals);
            String sName = OfficeJson.optString(sObj, "name");
            if (sName != null) {
                s.setTitle(sName, null);
            }
        }
        chart.plot(data);

        Rectangle2D boundsPt = readBounds(spec, 60.0, 110.0, 620.0, 340.0);
        Rectangle2D rectEmu = new Rectangle2D.Double(
                Units.toEMU(boundsPt.getX()),
                Units.toEMU(boundsPt.getY()),
                Units.toEMU(boundsPt.getWidth()),
                Units.toEMU(boundsPt.getHeight()));
        slide.addChart(chart, rectEmu);
        return title;
    }

    private static boolean collectPresentationMatches(
            XMLSlideShow ppt, String query, Pattern pattern, boolean matchCase, int limit, JsonArray out) {
        List<XSLFSlide> slides = ppt.getSlides();
        for (int s = 0; s < slides.size(); s++) {
            XSLFSlide slide = slides.get(s);
            int oneBasedSlide = s + 1;
            if (collectSlideContainerMatches(oneBasedSlide, slide.getShapes(), query, pattern, matchCase, limit, out)) {
                return true;
            }
            String notes = extractNotesText(slide);
            if (!notes.isEmpty() && matchesSlideText(notes, pattern, query, matchCase)) {
                JsonObject m = new JsonObject();
                m.addProperty("slideIndex", oneBasedSlide);
                m.addProperty("location", "notes");
                m.addProperty("shapeName", "Notes");
                m.addProperty("text", notes);
                out.add(m);
                if (out.size() >= limit) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean collectSlideContainerMatches(
            int slideIndex,
            List<XSLFShape> shapes,
            String query,
            Pattern pattern,
            boolean matchCase,
            int limit,
            JsonArray out) {
        for (XSLFShape shape : shapes) {
            if (shape instanceof XSLFTextShape ts) {
                String txt = nonNull(ts.getText());
                if (matchesSlideText(txt, pattern, query, matchCase)) {
                    JsonObject m = new JsonObject();
                    m.addProperty("slideIndex", slideIndex);
                    m.addProperty("location", "shape");
                    m.addProperty("shapeName", nonNull(ts.getShapeName()));
                    m.addProperty("text", txt);
                    out.add(m);
                    if (out.size() >= limit) {
                        return true;
                    }
                }
            } else if (shape instanceof XSLFGroupShape group) {
                if (collectSlideContainerMatches(slideIndex, group.getShapes(), query, pattern, matchCase, limit, out)) {
                    return true;
                }
            } else if (shape instanceof XSLFTable tbl) {
                List<XSLFTableRow> rows = tbl.getRows();
                for (int r = 0; r < rows.size(); r++) {
                    List<XSLFTableCell> cells = rows.get(r).getCells();
                    for (int c = 0; c < cells.size(); c++) {
                        String txt = nonNull(cells.get(c).getText());
                        if (matchesSlideText(txt, pattern, query, matchCase)) {
                            JsonObject m = new JsonObject();
                            m.addProperty("slideIndex", slideIndex);
                            m.addProperty("location", "table");
                            m.addProperty("shapeName", nonNull(tbl.getShapeName()));
                            m.addProperty("row", r);
                            m.addProperty("col", c);
                            m.addProperty("text", txt);
                            out.add(m);
                            if (out.size() >= limit) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean matchesSlideText(String candidate, Pattern pattern, String query, boolean matchCase) {
        if ((candidate == null) || candidate.isEmpty()) {
            return false;
        }
        if (pattern != null) {
            return pattern.matcher(candidate).find();
        }
        return matchCase
                ? candidate.contains(query)
                : candidate.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    private static String validateSafePptxHyperlink(String rawUrl) {
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || (trimmed.indexOf('\r') >= 0) || (trimmed.indexOf('\n') >= 0)) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawUrl));
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidHyperlink", rawUrl));
        }
        return trimmed;
    }

    private static XSLFSlide resolveSlide(XMLSlideShow ppt, JsonObject opObj) {
        int slideIndex = OfficeJson.optInt(opObj, "slideIndex", OfficeJson.optInt(opObj, "index", 1));
        int zeroIdx = validateSlideIndex(ppt, slideIndex);
        return ppt.getSlides().get(zeroIdx);
    }

    private static int validateSlideIndex(XMLSlideShow ppt, int slideIndex) {
        int count = ppt.getSlides().size();
        if ((slideIndex < 1) || (slideIndex > count)) {
            throw new IllegalArgumentException(OfficeI18n.get("office.pptx.slideOutOfRange", slideIndex, count));
        }
        return slideIndex - 1;
    }

    private static JsonObject readSlideSummary(XSLFSlide slide, int oneBasedIndex) {
        JsonObject obj = new JsonObject();
        obj.addProperty("index", oneBasedIndex);

        JsonArray textsArr = new JsonArray();
        JsonArray shapesArr = new JsonArray();
        JsonArray tablesArr = new JsonArray();
        int[] imageCount = { 0 };

        collectSlideElements(slide.getShapes(), textsArr, shapesArr, tablesArr, imageCount);

        String title = nonNull(slide.getTitle()).trim();
        if (title.isEmpty() && !textsArr.isEmpty()) {
            String first = textsArr.get(0).getAsString();
            int nl = first.indexOf('\n');
            title = (nl >= 0) ? first.substring(0, nl).trim() : first.trim();
        }
        obj.addProperty("title", title);
        obj.add("texts", textsArr);
        obj.add("shapes", shapesArr);
        obj.add("tables", tablesArr);
        obj.addProperty("imageCount", imageCount[0]);
        obj.addProperty("notes", extractNotesText(slide));
        return obj;
    }

    private static void collectSlideElements(
            List<XSLFShape> shapes,
            JsonArray textsArr,
            JsonArray shapesArr,
            JsonArray tablesArr,
            int[] imageCount) {
        for (XSLFShape shape : shapes) {
            if (shape instanceof XSLFTextShape ts) {
                String txt = nonNull(ts.getText()).trim();
                if (!txt.isEmpty()) {
                    textsArr.add(txt);
                }
                JsonObject sObj = new JsonObject();
                sObj.addProperty("name", nonNull(ts.getShapeName()));
                sObj.addProperty("type", (ts.getShapeType() != null) ? ts.getShapeType().name() : "TEXT");
                sObj.addProperty("text", txt);
                addBounds(sObj, ts.getAnchor());
                shapesArr.add(sObj);
            } else if (shape instanceof XSLFPictureShape ps) {
                imageCount[0]++;
                JsonObject sObj = new JsonObject();
                sObj.addProperty("name", nonNull(ps.getShapeName()));
                sObj.addProperty("type", "PICTURE");
                addBounds(sObj, ps.getAnchor());
                shapesArr.add(sObj);
            } else if (shape instanceof XSLFTable tbl) {
                JsonObject tObj = new JsonObject();
                tObj.addProperty("rowCount", tbl.getNumberOfRows());
                tObj.addProperty("colCount", tbl.getNumberOfColumns());
                JsonArray rowsArr = new JsonArray();
                for (XSLFTableRow row : tbl.getRows()) {
                    JsonArray rArr = new JsonArray();
                    for (XSLFTableCell cell : row.getCells()) {
                        rArr.add(nonNull(cell.getText()));
                    }
                    rowsArr.add(rArr);
                }
                tObj.add("rows", rowsArr);
                tablesArr.add(tObj);
            } else if (shape instanceof XSLFGroupShape group) {
                collectSlideElements(group.getShapes(), textsArr, shapesArr, tablesArr, imageCount);
            }
        }
    }

    private static void addBounds(JsonObject obj, Rectangle2D rect) {
        if (rect != null) {
            obj.addProperty("x", rect.getX());
            obj.addProperty("y", rect.getY());
            obj.addProperty("w", rect.getWidth());
            obj.addProperty("h", rect.getHeight());
        }
    }

    private static void collectShapesText(List<XSLFShape> shapes, StringBuilder sb) {
        for (XSLFShape shape : shapes) {
            if (shape instanceof XSLFTextShape ts) {
                String txt = nonNull(ts.getText()).trim();
                if (!txt.isEmpty()) {
                    sb.append(txt).append('\n');
                }
            } else if (shape instanceof XSLFGroupShape group) {
                collectShapesText(group.getShapes(), sb);
            } else if (shape instanceof XSLFTable tbl) {
                for (XSLFTableRow row : tbl.getRows()) {
                    List<XSLFTableCell> cells = row.getCells();
                    StringBuilder line = new StringBuilder();
                    for (int c = 0; c < cells.size(); c++) {
                        if (c > 0) {
                            line.append('\t');
                        }
                        line.append(nonNull(cells.get(c).getText()).trim());
                    }
                    if (!line.isEmpty()) {
                        sb.append(line).append('\n');
                    }
                }
            }
        }
    }

    private static String extractNotesText(XSLFSlide slide) {
        XSLFNotes notes = slide.getNotes();
        if (notes == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (XSLFShape shape : notes.getShapes()) {
            if (shape instanceof XSLFTextShape ts) {
                Placeholder ph = ts.getTextType();
                if ((ph == Placeholder.SLIDE_NUMBER) || (ph == Placeholder.DATETIME)
                        || (ph == Placeholder.HEADER) || (ph == Placeholder.FOOTER)) {
                    continue;
                }
                String txt = nonNull(ts.getText()).trim();
                if (!txt.isEmpty()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(txt);
                }
            }
        }
        return sb.toString();
    }

    private static Rectangle2D readBounds(
            JsonObject obj, double defX, double defY, double defW, double defH) {
        double x = OfficeJson.optDouble(obj, "x", defX);
        double y = OfficeJson.optDouble(obj, "y", defY);
        Double wOpt = optDim(obj, "w", "width", "widthPt");
        Double hOpt = optDim(obj, "h", "height", "heightPt");
        double w = (wOpt != null) ? wOpt.doubleValue() : defW;
        double h = (hOpt != null) ? hOpt.doubleValue() : defH;
        return new Rectangle2D.Double(x, y, Math.max(1.0, w), Math.max(1.0, h));
    }

    private static ShapeType parseShapeType(String name) {
        if (name == null) {
            return ShapeType.RECT;
        }
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "roundrect", "round_rect" -> ShapeType.ROUND_RECT;
            case "ellipse", "oval", "circle" -> ShapeType.ELLIPSE;
            case "arrow", "rightarrow", "right_arrow" -> ShapeType.RIGHT_ARROW;
            case "line" -> ShapeType.LINE;
            case "diamond" -> ShapeType.DIAMOND;
            case "triangle" -> ShapeType.TRIANGLE;
            default -> ShapeType.RECT;
        };
    }

    private static Color parseColor(String hex) {
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (!clean.matches("[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException(OfficeI18n.get("office.excel.invalidColor", hex));
        }
        int rgb = Integer.parseInt(clean, 16);
        return new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }

    private static Map<String, String> toReplacementMap(JsonObject repObj) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : repObj.entrySet()) {
            JsonElement val = entry.getValue();
            String strVal;
            if ((val == null) || val.isJsonNull()) {
                strVal = "";
            } else if (val.isJsonPrimitive()) {
                strVal = val.getAsString();
            } else {
                strVal = OfficeJson.toCompactJson(val);
            }
            map.put(entry.getKey(), strVal);
        }
        return map;
    }

    private static void applyPresentationProperties(XMLSlideShow ppt, JsonObject props) {
        if (props == null) {
            return;
        }
        POIXMLProperties.CoreProperties core = ppt.getProperties().getCoreProperties();
        String title = OfficeJson.optString(props, "title");
        if (title != null) {
            core.setTitle(title);
        }
        String subject = OfficeJson.optString(props, "subject");
        if (subject != null) {
            core.setSubjectProperty(subject);
        }
        String creator = OfficeJson.optString(props, "creator", OfficeJson.optString(props, "author"));
        if (creator != null) {
            core.setCreator(creator);
        }
        String keywords = OfficeJson.optString(props, "keywords");
        if (keywords != null) {
            core.setKeywords(keywords);
        }
        String description = OfficeJson.optString(props, "description");
        if (description != null) {
            core.setDescription(description);
        }
    }

    private static JsonObject readPresentationProperties(XMLSlideShow ppt) {
        JsonObject out = new JsonObject();
        POIXMLProperties.CoreProperties core = ppt.getProperties().getCoreProperties();
        out.addProperty("title", nonNull(core.getTitle()));
        out.addProperty("subject", nonNull(core.getSubject()));
        out.addProperty("creator", nonNull(core.getCreator()));
        out.addProperty("keywords", nonNull(core.getKeywords()));
        out.addProperty("description", nonNull(core.getDescription()));
        return out;
    }

    private static String nonNull(String s) {
        return (s != null) ? s : "";
    }

    private record RunSpan(int index, int start, int end, String text) {
    }

    private record MatchSpan(int start, int end, String replacement) {
    }
}
