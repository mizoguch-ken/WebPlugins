package ken.mizoguch.webviewer.printer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import javafx.application.Platform;
import javafx.concurrent.Worker.State;
import javafx.geometry.Bounds;
import javafx.print.JobSettings;
import javafx.print.PageLayout;
import javafx.print.PageOrientation;
import javafx.print.PageRange;
import javafx.print.Paper;
import javafx.print.PrintColor;
import javafx.print.PrintSides;
import javafx.print.PrinterAttributes;
import javafx.print.PrinterJob;
import javafx.print.Printer.MarginType;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.transform.Scale;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginSupport;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;

/**
 * the paper of the page : the page prints itself, a text of its own or an image of its folder on a
 * printer of the computer, which the page chooses by its name ; the plug-in reads the names of the
 * printers and of their papers, and it keeps the choices of the page until the page prints.
 *
 * The printing is kept by the javafx.print package of the javafx.graphics module of the JDK : the
 * plug-in shades no library of an other project for it. The javafx language holds no printing of a
 * web page page by page, so the plug-in prints the content of the page as it is displayed, and it
 * cuts a text or an image of the page into pages of its own.
 *
 * A printer waits longer than the page can wait : a print is written in a thread of the page, the
 * plug-in answers whether the print started, and the page reads the end of the print in the
 * function it gave with setNotifyDone() or in result(). A page which reads none of them keeps the
 * choices of the plug-in and asks isIdle() when it wants to print again.
 *
 * The class of the plug-in carries the name of the printers of the page, so the printers of javafx
 * are named with their package, as the File plug-in leaves the files of the java language out of
 * its own name.
 *
 * @author mizoguch-ken
 */
public class Printer extends PluginSupport {

    private static final String FUNCTION_NAME = "printer";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(Printer.class);

    /**
     * the works of the plug-in, given back to the page at the end of the work
     */
    private static final String PAGE = "page";
    private static final String TEXT = "text";
    private static final String IMAGE = "image";
    private static final String DIALOG = "dialog";
    private static final String WEB_PAGE = "webpage";
    private static final String WEB_PAGE_DIALOG = "webpageDialog";
    private static final String PAGE_SETUP = "pageSetup";
    private static final int TEXT_FILE_MAX_BYTES = 4 * 1024 * 1024;
    private static final long IMAGE_FILE_MAX_BYTES = 32L * 1024L * 1024L;

    /**
     * the copies the plug-in reads when the printer of the page answers no maximum
     */
    private static final int COPIES_MAX = 99;

    /**
     * the size of the characters of a text of the page, as a paper reads them
     */
    private static final double FONT_SIZE = 11d;
    private static final double FONT_SIZE_MAX = 144d;
    private static final int LINE_WIDTH_MAX = 1000;

    /**
     * the widest margin the page gives, in millimeters
     */
    private static final double MARGIN_MM_MAX = 300d;

    /**
     * the points of one millimeter : the printers of javafx read their sizes in points
     */
    private static final double POINTS_PER_MILLIMETER = 72d / 25.4d;

    private final ScriptNotifier done_;

    /**
     * the json of the page is written with its null values kept : a page which reads the state of
     * the plug-in always reads the same names, even when the page chose no paper and no margins
     */
    private final Gson gson_ = new GsonBuilder().serializeNulls().create();

    private Path webPath_;

    /**
     * the choices of the page : null leaves the choice to the printer of the computer
     */
    private String printerName_;
    private String paperName_;
    private PageOrientation orientation_;
    private PrintSides sides_;
    private PrintColor color_;
    private Integer copies_;
    private PageRange range_;
    private String jobName_;
    private String fontFamily_;
    private double fontSize_;
    private int lineWidth_;
    private boolean fitToPage_;

    /**
     * the margins the page gave, in points : the left one, the right one, the top one and the
     * bottom one
     */
    private double[] margins_;

    private final Object workLock_ = new Object();
    private final AtomicLong closeGeneration_ = new AtomicLong();
    private volatile boolean working_;
    private volatile String work_;
    private volatile String result_;
    private volatile String lastError_;
    private final JsApi jsApi_ = new JsApi();

    /**
     * the job which runs : the thread of the page writes it, the page stops it
     */
    private volatile PrinterJob job_;

    /**
     * a plug-in which prints on one printer of the computer
     */
    public Printer() {
        done_ = new ScriptNotifier(this, () -> I18N.get(this, "printer.notify.done.dropped"));
        jobName_ = FUNCTION_NAME;
        fontSize_ = FONT_SIZE;
        lineWidth_ = PrintPages.LINE_CHARACTERS;
        fitToPage_ = false;
    }

    /**
     * show the licenses of the libraries the plug-in ships with
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * return the last error message emitted by the plug-in, or null when none
     *
     * @return last error message or null
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * return a compact JSON status snapshot combining current state, lastError, and print settings
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        javafx.print.Printer printer = chosenPrinter();
        String work = work_;

        status.addProperty("working", working_);
        status.addProperty("work", (working_ && (work != null)) ? work : "idle");
        status.addProperty("printer", (printer == null) ? null : printer.getName());
        status.addProperty("paper", paper());
        status.addProperty("orientation", orientation());
        status.addProperty("sides", sides());
        status.addProperty("color", color());
        status.addProperty("copies", copies());
        status.addProperty("pageRange", (range_ == null) ? null : rangeText());
        status.addProperty("jobName", jobName_);
        status.addProperty("fontFamily", fontFamily_);
        status.addProperty("fontSize", fontSize_);
        status.addProperty("lineWidth", lineWidth_);
        status.addProperty("fitToPage", fitToPage_);
        status.addProperty("lastError", lastError_);
        return gson_.toJson(status);
    }

    /**
     * the printers of the computer : the page gives one of those names to setPrinter()
     *
     * @return the names of the printers as a json array, empty when the computer holds no printer
     */
    public String printers() {
        JsonArray names = new JsonArray();

        try {
            for (javafx.print.Printer printer : Printers.all()) {
                names.add(printer.getName());
            }
        } catch (RuntimeException ex) {
            writeStackTrace(FUNCTION_NAME, ex);
        }
        return gson_.toJson(names);
    }

    /**
     * the printer the plug-in prints on : the printer the page chose, or the printer of the computer
     *
     * @return the name of that printer, null when the computer holds none
     */
    public String printer() {
        javafx.print.Printer printer = chosenPrinter();

        return (printer == null) ? null : printer.getName();
    }

    /**
     * the printer the plug-in prints on : the page gives a name read in printers(), null leaves the
     * printer of the computer. The papers of an other printer are other papers, so the paper the
     * page chose is left when the printer changes.
     *
     * @param name name of the printer, null for the printer of the computer
     * @return false when the computer holds no printer of that name
     */
    public Boolean setPrinter(String name) {
        if (name == null) {
            printerName_ = null;
            paperName_ = null;
            return true;
        }
        javafx.print.Printer printer = Printers.named(name);

        if (printer == null) {
            logError(I18N.get(this, "printer.name.incorrect", name));
            return false;
        }
        printerName_ = printer.getName();
        paperName_ = null;
        return true;
    }

    /**
     * the papers the printer of the plug-in prints on : the page gives one of those names to
     * setPaper()
     *
     * @return the names of the papers as a json array, empty when the plug-in holds no printer
     */
    public String papers() {
        JsonArray names = new JsonArray();
        javafx.print.Printer printer = chosenPrinter();

        if (printer == null) {
            logError(I18N.get(this, "printer.notFound"));
            return gson_.toJson(names);
        }
        for (Paper paper : Printers.papers(printer)) {
            names.add(paper.getName());
        }
        return gson_.toJson(names);
    }

    /**
     * the paper the plug-in prints on
     *
     * @return the name of that paper, null when the plug-in holds no printer
     */
    public String paper() {
        if (paperName_ != null) {
            return paperName_;
        }
        PageLayout layout = defaultLayout();

        if ((layout == null) || (layout.getPaper() == null)) {
            return null;
        }
        return layout.getPaper().getName();
    }

    /**
     * the paper the plug-in prints on : the page gives a name read in papers(), null leaves the
     * paper of the printer
     *
     * @param name name of the paper, null for the paper of the printer
     * @return false when the printer prints on no such paper
     */
    public Boolean setPaper(String name) {
        javafx.print.Printer printer = chosenPrinter();

        if (printer == null) {
            logError(I18N.get(this, "printer.notFound"));
            return false;
        }
        if (name == null) {
            paperName_ = null;
            return true;
        }
        Paper paper = Printers.paper(printer, name);

        if (paper == null) {
            logError(I18N.get(this, "printer.paper.incorrect", name));
            return false;
        }
        paperName_ = paper.getName();
        return true;
    }

    /**
     * the way the paper is turned
     *
     * @return "portrait", "landscape", "reverse_portrait" or "reverse_landscape", null when the
     * plug-in holds no printer
     */
    public String orientation() {
        if (orientation_ != null) {
            return nameOf(orientation_);
        }
        PageLayout layout = defaultLayout();

        return (layout == null) ? null : nameOf(layout.getPageOrientation());
    }

    /**
     * the way the paper is turned : "portrait", "landscape", "reverse_portrait" or
     * "reverse_landscape", null leaves the way of the printer
     *
     * @param name way of the paper
     * @return false when the page gives no way of a paper
     */
    public Boolean setOrientation(String name) {
        if (name == null) {
            orientation_ = null;
            return true;
        }
        PageOrientation read = orientationOf(name);

        if (read == null) {
            logError(I18N.get(this, "printer.orientation.incorrect", name));
            return false;
        }
        orientation_ = read;
        return true;
    }

    /**
     * the sides of the paper the plug-in prints on
     *
     * @return "one_sided", "duplex" or "tumble", null when the plug-in holds no printer
     */
    public String sides() {
        if (sides_ != null) {
            return nameOf(sides_);
        }
        PrinterAttributes attributes = attributes();

        return (attributes == null) ? null : nameOf(attributes.getDefaultPrintSides());
    }

    /**
     * the sides of the paper the plug-in prints on : "one_sided", "duplex" or "tumble", null leaves
     * the sides of the printer
     *
     * @param name sides of the paper
     * @return false when the page gives no way of a paper or when the printer prints on one side
     * only
     */
    public Boolean setSides(String name) {
        if (name == null) {
            sides_ = null;
            return true;
        }
        PrintSides read = sidesOf(name);

        if (read == null) {
            logError(I18N.get(this, "printer.sides.incorrect", name));
            return false;
        }
        Set<PrintSides> supported = availableSides();

        if ((supported != null) && !supported.contains(read)) {
            logError(I18N.get(this, "printer.sides.unsupported", name));
            return false;
        }
        sides_ = read;
        return true;
    }

    /**
     * the color the plug-in prints with
     *
     * @return "color" or "monochrome", null when the plug-in holds no printer
     */
    public String color() {
        if (color_ != null) {
            return nameOf(color_);
        }
        PrinterAttributes attributes = attributes();

        return (attributes == null) ? null : nameOf(attributes.getDefaultPrintColor());
    }

    /**
     * the color the plug-in prints with, null leaves the color of the printer
     *
     * @param color true for a print with its colors, false for a print in gray
     * @return false when the printer prints with no such color
     */
    public Boolean setColor(Boolean color) {
        if (color == null) {
            color_ = null;
            return true;
        }
        PrintColor read = color.booleanValue() ? PrintColor.COLOR : PrintColor.MONOCHROME;
        Set<PrintColor> supported = availableColors();

        if ((supported != null) && !supported.contains(read)) {
            logError(I18N.get(this, "printer.color.unsupported", color));
            return false;
        }
        color_ = read;
        return true;
    }

    /**
     *
     * @return supported print sides as JSON array
     */
    public String supportedSides() {
        JsonArray names = new JsonArray();
        Set<PrintSides> supported = availableSides();

        if (supported != null) {
            for (PrintSides side : supported) {
                names.add(nameOf(side));
            }
        }
        return gson_.toJson(names);
    }

    /**
     *
     * @return supported print color modes as JSON array
     */
    public String supportedColors() {
        JsonArray names = new JsonArray();
        Set<PrintColor> supported = availableColors();

        if (supported != null) {
            for (PrintColor color : supported) {
                names.add(nameOf(color));
            }
        }
        return gson_.toJson(names);
    }

    /**
     *
     * @return maximum copy count supported by chosen printer, or null if no printer
     */
    public Integer maxCopies() {
        PrinterAttributes attributes = attributes();
        if (attributes == null) {
            return null;
        }
        int max = attributes.getMaxCopies();
        return (max > 0) ? max : COPIES_MAX;
    }

    /**
     *
     * @return true when chosen printer supports page ranges
     */
    public Boolean supportsPageRanges() {
        PrinterAttributes attributes = attributes();
        return (attributes != null) && attributes.supportsPageRanges();
    }

    /**
     * the copies the plug-in prints
     *
     * @return the copies of the page, 1 when the page chose none
     */
    public int copies() {
        return (copies_ == null) ? 1 : copies_.intValue();
    }

    /**
     * the copies the plug-in prints
     *
     * @param value copies of the page
     * @return false when the page gives no copy or more copies than the printer prints
     */
    public Boolean setCopies(int value) {
        PrinterAttributes attributes = attributes();
        int max = (attributes == null) ? COPIES_MAX : attributes.getMaxCopies();

        if (max <= 0) {
            max = COPIES_MAX;
        }
        if ((value < 1) || (value > max)) {
            logError(I18N.get(this, "printer.copies.incorrect", value));
            return false;
        }
        copies_ = Integer.valueOf(value);
        return true;
    }

    /**
     *
     * @return configured margins in millimeters as JSON object, or null when unset
     */
    public String margin() {
        if (margins_ == null) {
            return null;
        }
        return gson_.toJson(marginJson());
    }

    private JsonObject marginJson() {
        JsonObject margin = new JsonObject();
        margin.addProperty("top", rounded(toMillimeters(margins_[2])));
        margin.addProperty("right", rounded(toMillimeters(margins_[1])));
        margin.addProperty("bottom", rounded(toMillimeters(margins_[3])));
        margin.addProperty("left", rounded(toMillimeters(margins_[0])));
        return margin;
    }

    /**
     * the room left between the paper and what the plug-in prints, in millimeters : the four
     * margins of the paper, null for a margin of one of them when the page leaves that margin to
     * the printer
     *
     * @param top margin at the top of the paper
     * @param right margin at the right of the paper
     * @param bottom margin at the bottom of the paper
     * @param left margin at the left of the paper
     * @return false when the page gives a margin the printer can not print on
     */
    public Boolean setMargin(Double top, Double right, Double bottom, Double left) {
        if ((top == null) || (right == null) || (bottom == null) || (left == null)) {
            margins_ = null;
            return true;
        }
        double[] millimeters = {top.doubleValue(), right.doubleValue(), bottom.doubleValue(),
            left.doubleValue()};

        for (double margin : millimeters) {
            if (!Double.isFinite(margin) || (margin < 0d) || (margin > MARGIN_MM_MAX)) {
                logError(I18N.get(this, "printer.margin.incorrect", margin));
                return false;
            }
        }
        margins_ = new double[]{toPoints(left.doubleValue()), toPoints(right.doubleValue()),
            toPoints(top.doubleValue()), toPoints(bottom.doubleValue())};
        return true;
    }

    /**
     *
     * @return configured page range as "first-last", or null when unset
     */
    public String pageRange() {
        return (range_ == null) ? null : rangeText();
    }

    /**
     * the pages of a work the printer prints : the pages of the plug-in are numbered from one, as
     * the pages of a paper, null leaves all of the pages to the printer
     *
     * @param first first page to print
     * @param last last page to print
     * @return false when the page gives no pages or when the printer prints no range of pages
     */
    public Boolean setPageRange(Integer first, Integer last) {
        if ((first == null) || (last == null)) {
            range_ = null;
            return true;
        }
        if ((first.intValue() < 1) || (last.intValue() < first.intValue())) {
            logError(I18N.get(this, "printer.pageRange.incorrect", first, last));
            return false;
        }
        PrinterAttributes attributes = attributes();

        if ((attributes != null) && !attributes.supportsPageRanges()) {
            logError(I18N.get(this, "printer.pageRange.unsupported"));
            return false;
        }
        range_ = new PageRange(first.intValue(), last.intValue());
        return true;
    }

    /**
     *
     * @return configured spooler job name
     */
    public String jobName() {
        return jobName_;
    }

    /**
     *
     * @param name spooler job name (null resets to default "printer")
     * @return true when valid, false when empty/blank
     */
    public Boolean setJobName(String name) {
        if (name == null) {
            jobName_ = FUNCTION_NAME;
            return true;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            logError(I18N.get(this, "printer.jobName.incorrect"));
            return false;
        }
        jobName_ = trimmed;
        return true;
    }

    /**
     *
     * @return configured font family for text printing, or null for default
     */
    public String fontFamily() {
        return fontFamily_;
    }

    /**
     *
     * @param family font family name (null resets to default)
     * @return true when valid, false when empty/blank
     */
    public Boolean setFontFamily(String family) {
        if (family == null) {
            fontFamily_ = null;
            return true;
        }
        String trimmed = family.trim();
        if (trimmed.isEmpty()) {
            logError(I18N.get(this, "printer.fontFamily.incorrect", family));
            return false;
        }
        fontFamily_ = trimmed;
        return true;
    }

    /**
     *
     * @return text print font size in points
     */
    public Double fontSize() {
        return fontSize_;
    }

    /**
     *
     * @param points font size in points (null resets to default 11pt)
     * @return true when valid
     */
    public Boolean setFontSize(Double points) {
        if (points == null) {
            fontSize_ = FONT_SIZE;
            return true;
        }
        double value = points.doubleValue();
        if (!Double.isFinite(value) || (value <= 0d) || (value > FONT_SIZE_MAX)) {
            logError(I18N.get(this, "printer.fontSize.incorrect", points));
            return false;
        }
        fontSize_ = value;
        return true;
    }

    /**
     *
     * @return max characters per line for text printing
     */
    public Integer lineWidth() {
        return lineWidth_;
    }

    /**
     *
     * @param chars characters per line (null resets to default 96)
     * @return true when valid
     */
    public Boolean setLineWidth(Integer chars) {
        if (chars == null) {
            lineWidth_ = PrintPages.LINE_CHARACTERS;
            return true;
        }
        int value = chars.intValue();
        if ((value <= 0) || (value > LINE_WIDTH_MAX)) {
            logError(I18N.get(this, "printer.lineWidth.incorrect", chars));
            return false;
        }
        lineWidth_ = value;
        return true;
    }

    /**
     *
     * @return true when page/dialog printing scales down oversized nodes to fit printable bounds
     */
    public Boolean fitToPage() {
        return fitToPage_;
    }

    /**
     *
     * @param fit true to scale down oversized page nodes to fit printable area
     * @return true
     */
    public Boolean setFitToPage(Boolean fit) {
        fitToPage_ = Boolean.TRUE.equals(fit);
        return true;
    }

    /**
     * reset all sticky print preferences back to defaults
     *
     * @return true when reset, false if a print job is currently active
     */
    public Boolean reset() {
        synchronized (workLock_) {
            if (working_) {
                logError(I18N.get(this, "printer.alreadyPrinting"));
                return false;
            }
            printerName_ = null;
            paperName_ = null;
            orientation_ = null;
            sides_ = null;
            color_ = null;
            copies_ = null;
            range_ = null;
            margins_ = null;
            jobName_ = FUNCTION_NAME;
            fontFamily_ = null;
            fontSize_ = FONT_SIZE;
            lineWidth_ = PrintPages.LINE_CHARACTERS;
            fitToPage_ = false;
            return true;
        }
    }

    /**
     * what the plug-in holds : the state of the work and the choices of the page for the next print,
     * so a page which reads no notification still knows where it prints
     *
     * @return the state of the plug-in as a json object
     */
    public String info() {
        JsonObject info = new JsonObject();
        javafx.print.Printer printer = chosenPrinter();
        PageLayout layout = (printer == null) ? null : layout(printer);
        String work = work_;

        info.addProperty("work", (working_ && (work != null)) ? work : "idle");
        info.addProperty("printer", (printer == null) ? null : printer.getName());
        info.addProperty("chosen", printerName_);
        info.addProperty("paper", paper());
        info.addProperty("orientation", orientation());
        info.addProperty("sides", sides());
        info.addProperty("color", color());
        info.addProperty("copies", copies());
        info.addProperty("pageRange", (range_ == null) ? null : rangeText());
        info.addProperty("jobName", jobName_);
        info.addProperty("fontFamily", fontFamily_);
        info.addProperty("fontSize", fontSize_);
        info.addProperty("lineWidth", lineWidth_);
        info.addProperty("fitToPage", fitToPage_);

        if (layout != null) {
            info.addProperty("printableWidth", rounded(toMillimeters(layout.getPrintableWidth())));
            info.addProperty("printableHeight", rounded(toMillimeters(layout.getPrintableHeight())));
        } else {
            info.addProperty("printableWidth", 0d);
            info.addProperty("printableHeight", 0d);
        }
        info.add("margin", (margins_ == null) ? null : marginJson());
        return gson_.toJson(info);
    }

    /**
     * the plug-in waits for no print
     *
     * @return true when no print runs
     */
    public Boolean isIdle() {
        return !working_;
    }

    /**
     * the end of the last print of the plug-in : a print which failed is told with "error"
     *
     * @return the end of the last print, null when no print ended yet
     */
    public String result() {
        return result_;
    }

    /**
     * the function of the page which reads the end of a print : it is called with the name of the
     * work and the json of its end, which result() gives too
     *
     * @param func name of the function, null when the page does not want the notification
     */
    public void setNotifyDone(String func) {
        done_.setFunction(scriptFunction(func));
    }

    /**
     * the page prints itself : the content of the page as it is displayed is printed on one page of
     * the paper, because the javafx language holds no printing of a web page page by page
     *
     * @return false when the plug-in holds no window, no printer or an other print
     */
    public Boolean print() {
        return start(PAGE, null, null);
    }

    /**
     * a text of the page on paper : the text is cut into the pages of the paper, which the plug-in
     * prints one by one
     *
     * @param text text of the page
     * @return false when the plug-in holds no window, no printer, no text or an other print
     */
    public Boolean printText(String text) {
        if ((text == null) || text.trim().isEmpty()) {
            logError(I18N.get(this, "printer.text.empty"));
            return false;
        }
        return start(TEXT, text, null);
    }

    /**
     * an image of the page on paper : the image is printed on one page of the paper, kept in its
     * proportions
     *
     * @param path image taken from the directory of the page, a name which starts with "~" is taken
     * from the directory of the page of the WebViewer
     * @return false when the plug-in holds no window, no printer, no image or an other print
     */
    private Path resolveSafePath(String path) {
        Path file = SandboxPath.resolve(webPath_, webPath_, path);
        if (file == null) {
            return null;
        }
        if (webPath_ != null) {
            Path normalizedRoot = webPath_.toAbsolutePath().normalize();
            Path pluginsDir = normalizedRoot.resolve("plugins").normalize();
            Path normalizedFile = file.toAbsolutePath().normalize();
            if (normalizedFile.equals(pluginsDir) || normalizedFile.startsWith(pluginsDir)) {
                return null;
            }
        }
        return file;
    }

    public Boolean printImage(String path) {
        Path file = resolveSafePath(path);

        if (file == null) {
            logError(I18N.get(this, "printer.path.incorrect", path));
            return false;
        }
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            logError(I18N.get(this, "printer.file.notFound", path));
            return false;
        }
        try {
            if (Files.size(file) > IMAGE_FILE_MAX_BYTES) {
                logError(I18N.get(this, "printer.image.unreadable", path));
                return false;
            }
        } catch (IOException ex) {
            logException(ex);
            return false;
        }
        return start(IMAGE, null, file);
    }

    /**
     * the dialog of the computer for a print of the page : the page chooses the printer and its
     * settings in the window of that dialog, and the content of the page is printed as the dialog
     * left them
     *
     * @return false when the plug-in holds no window, no printer or an other print
     */
    public Boolean printDialog() {
        return startDialog(DIALOG);
    }

    /**
     * the dialog of the computer for printing the full WebEngine HTML document via {@code WebEngine.print(PrinterJob)}
     *
     * @return false when the plug-in holds no window, no web engine, no printer, or an other print
     */
    public Boolean printWebPageDialog() {
        return startDialog(WEB_PAGE_DIALOG);
    }

    private Boolean startDialog(String kind) {
        if (working_) {
            logError(I18N.get(this, "printer.alreadyPrinting"));
            return false;
        }
        Stage stage = stage();

        if (stage == null) {
            logError(I18N.get(this, "printer.window.missing"));
            return false;
        }
        if (chosenPrinter() == null) {
            logError(I18N.get(this, "printer.notFound"));
            return false;
        }
        if ((DIALOG.equals(kind) && (pageNode() == null))
                || (WEB_PAGE_DIALOG.equals(kind) && (webEngine() == null))) {
            logError(I18N.get(this, "printer.window.noContent"));
            return false;
        }
        final long generation;
        synchronized (workLock_) {
            if (working_) {
                logError(I18N.get(this, "printer.alreadyPrinting"));
                return false;
            }
            working_ = true;
            work_ = kind;
            result_ = null;
            generation = closeGeneration_.get();
        }
        try {
            Platform.runLater(() -> printWithDialog(stage, kind, generation));
            return true;
        } catch (IllegalStateException ex) {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    working_ = false;
                    work_ = null;
                }
            }
            logException(ex);
            return false;
        }
    }

    /**
     * the print which runs is told to stop : the pages already written to the printer are left to
     * it, the pages which are not written yet are left out
     *
     * @return false when nothing runs
     */
    public Boolean stop() {
        PrinterJob job = job_;

        if (!working_ || (job == null)) {
            logError(I18N.get(this, "printer.nothingToStop"));
            return false;
        }
        job.cancelJob();
        return true;
    }

    /**
     * a text file of the page directory on paper, sanitized via SandboxPath and capped in size
     *
     * @param path file path
     * @param charset charset name, or null for UTF-8
     * @return false when invalid path, unreadable, oversized, bad charset, or print start fails
     */
    public Boolean printTextFile(String path, String charset) {
        Path file = resolveSafePath(path);
        if (file == null) {
            logError(I18N.get(this, "printer.path.incorrect", path));
            return false;
        }
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            logError(I18N.get(this, "printer.file.notFound", path));
            return false;
        }
        Charset resolvedCharset;
        if (charset == null) {
            resolvedCharset = StandardCharsets.UTF_8;
        } else {
            try {
                resolvedCharset = Charset.forName(charset);
            } catch (IllegalCharsetNameException | UnsupportedCharsetException ex) {
                logError(I18N.get(this, "printer.charset.incorrect", charset));
                return false;
            }
        }
        try (InputStream in = Files.newInputStream(file);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            long total = 0L;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > TEXT_FILE_MAX_BYTES) {
                    logError(I18N.get(this, "printer.text.tooLong", path));
                    return false;
                }
                out.write(buf, 0, n);
            }
            return printText(out.toString(resolvedCharset));
        } catch (IOException ex) {
            logException(ex);
            return false;
        }
    }

    /**
     * print full multi-page HTML document using WebEngine.print(PrinterJob)
     *
     * @return false when no window, no web engine, no printer, or another print is running
     */
    public Boolean printWebPage() {
        return start(WEB_PAGE, null, null);
    }

    /**
     * show OS page setup dialog and sync selected paper, orientation, and margins back
     *
     * @return false when no window, no printer, or another job is running
     */
    public Boolean pageSetupDialog() {
        if (working_) {
            logError(I18N.get(this, "printer.alreadyPrinting"));
            return false;
        }
        Stage stage = stage();
        if (stage == null) {
            logError(I18N.get(this, "printer.window.missing"));
            return false;
        }
        if (chosenPrinter() == null) {
            logError(I18N.get(this, "printer.notFound"));
            return false;
        }
        final long generation;
        synchronized (workLock_) {
            if (working_) {
                logError(I18N.get(this, "printer.alreadyPrinting"));
                return false;
            }
            working_ = true;
            work_ = PAGE_SETUP;
            result_ = null;
            generation = closeGeneration_.get();
        }
        try {
            Platform.runLater(() -> setupWithDialog(stage, generation));
            return true;
        } catch (IllegalStateException ex) {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    working_ = false;
                    work_ = null;
                }
            }
            logException(ex);
            return false;
        }
    }

    /**
     * a print the page asked : the plug-in answers whether the print started, the paper is written
     * in a thread of the page, and the end of the print is told to the function the page gave
     *
     * @param kind name of the work
     * @param text text of a work which prints a text of the page
     * @param file image of a work which prints an image of the page
     * @return false when the plug-in holds no window, no printer or an other print
     */
    private Boolean start(String kind, String text, Path file) {
        if (working_) {
            logError(I18N.get(this, "printer.alreadyPrinting"));
            return false;
        }
        if (stage() == null) {
            logError(I18N.get(this, "printer.window.missing"));
            return false;
        }
        if (chosenPrinter() == null) {
            logError(I18N.get(this, "printer.notFound"));
            return false;
        }
        if ((PAGE.equals(kind) && (pageNode() == null))
                || (WEB_PAGE.equals(kind) && (webEngine() == null))) {
            logError(I18N.get(this, "printer.window.noContent"));
            return false;
        }
        final long generation;
        synchronized (workLock_) {
            if (working_) {
                logError(I18N.get(this, "printer.alreadyPrinting"));
                return false;
            }
            working_ = true;
            work_ = kind;
            result_ = null;
            generation = closeGeneration_.get();
        }
        // the paper is written in a thread of the page : the printers of javafx are read outside of
        // the moments where the page is laid out, and the page keeps working while it prints
        try {
            Platform.runLater(() -> printWork(kind, text, file, generation));
            return true;
        } catch (IllegalStateException ex) {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    working_ = false;
                    work_ = null;
                }
            }
            logException(ex);
            return false;
        }
    }

    /**
     * the paper given to the printer : the work of the plug-in, in a thread of the page
     *
     * @param kind name of the work
     * @param text text of a work which prints a text of the page
     * @param file image of a work which prints an image of the page
     */
    private void printWork(String kind, String text, Path file, long generation) {
        if (closeGeneration_.get() != generation) {
            return;
        }
        PrinterJob job = null;
        int pages = 0;

        try {
            javafx.print.Printer printer = chosenPrinter();

            if (printer == null) {
                failed(kind, I18N.get(this, "printer.notFound"));
                return;
            }
            job = PrinterJob.createPrinterJob(printer);
            if (job == null) {
                failed(kind, I18N.get(this, "printer.job.refused"));
                return;
            }
            synchronized (workLock_) {
                if (closeGeneration_.get() != generation) {
                    job.cancelJob();
                    return;
                }
                job_ = job;
            }
            apply(job, printer);
            pages = printPages(job, printer, kind, text, file);
            if (pages <= 0) {
                job.cancelJob();
                failed(kind, I18N.get(this, "printer.nothingPrinted"));
                return;
            }
            if (!job.endJob()) {
                failed(kind, I18N.get(this, "printer.job.notSpooled"));
                return;
            }
            ended(kind, pages, nameOf(job.getJobStatus()));
        } catch (RuntimeException ex) {
            if (job != null) {
                try {
                    job.cancelJob();
                } catch (RuntimeException ignore) {
                    // the job is left as the printer holds it
                }
            }
            writeStackTrace(FUNCTION_NAME, ex);
            failed(kind, (ex.getMessage() == null) ? ex.getClass().getSimpleName() : ex.getMessage());
        } finally {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    job_ = null;
                    working_ = false;
                    work_ = null;
                }
            }
        }
    }

    /**
     * the pages of the work of the plug-in
     *
     * @param job job of the printer
     * @param printer printer of the computer
     * @param kind name of the work
     * @param text text of a work which prints a text of the page
     * @param file image of a work which prints an image of the page
     * @return the pages written to the printer
     */
    private int printPages(PrinterJob job, javafx.print.Printer printer, String kind, String text,
            Path file) {
        PageLayout page = pageLayout(job, printer);

        switch (kind) {
            case PAGE: {
                Node node = pageNode();

                return ((node != null) && printScaledNode(job, page, node, false)) ? 1 : 0;
            }
            case WEB_PAGE: {
                WebEngine engine = webEngine();
                if (engine == null) {
                    return 0;
                }
                engine.print(job);
                return 1;
            }
            case TEXT:
                return printTextPages(job, page, text);
            case IMAGE:
                return printImagePages(job, page, file);
            default:
                return 0;
        }
    }

    /**
     * show OS page setup dialog and update paper, orientation, and margins on confirmation
     *
     * @param stage owner window
     */
    private void setupWithDialog(Stage stage, long generation) {
        if (closeGeneration_.get() != generation) {
            return;
        }
        PrinterJob job = null;

        try {
            javafx.print.Printer printer = chosenPrinter();
            if (printer == null) {
                failed(PAGE_SETUP, I18N.get(this, "printer.notFound"));
                return;
            }
            job = PrinterJob.createPrinterJob(printer);
            if (job == null) {
                failed(PAGE_SETUP, I18N.get(this, "printer.job.refused"));
                return;
            }
            synchronized (workLock_) {
                if (closeGeneration_.get() != generation) {
                    job.cancelJob();
                    return;
                }
                job_ = job;
            }
            apply(job, printer);
            if (!job.showPageSetupDialog(stage)) {
                job.cancelJob();
                ended(PAGE_SETUP, 0, "canceled");
                return;
            }
            PageLayout updated = job.getJobSettings().getPageLayout();
            if (updated != null) {
                if (updated.getPaper() != null) {
                    paperName_ = updated.getPaper().getName();
                }
                orientation_ = updated.getPageOrientation();
                margins_ = new double[]{
                    updated.getLeftMargin(),
                    updated.getRightMargin(),
                    updated.getTopMargin(),
                    updated.getBottomMargin()
                };
            }
            job.cancelJob();
            ended(PAGE_SETUP, 0, "done");
        } catch (RuntimeException ex) {
            if (job != null) {
                try {
                    job.cancelJob();
                } catch (RuntimeException ignore) {
                    // ignore cleanup failure
                }
            }
            logException(ex);
            failed(PAGE_SETUP, (ex.getMessage() == null) ? ex.getClass().getSimpleName() : ex.getMessage());
        } finally {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    job_ = null;
                    working_ = false;
                    work_ = null;
                }
            }
        }
    }

    /**
     * the paper given to the printer with the dialog of the computer : pre-populates current
     * plug-in choices and lets the user confirm/adjust them in the OS print dialog
     *
     * @param stage window of the WebViewer, which holds the window of the dialog
     * @param kind dialog work kind ({@link #DIALOG} or {@link #WEB_PAGE_DIALOG})
     */
    private void printWithDialog(Stage stage, String kind, long generation) {
        if (closeGeneration_.get() != generation) {
            return;
        }
        PrinterJob job = null;

        try {
            javafx.print.Printer printer = chosenPrinter();

            if (printer == null) {
                failed(kind, I18N.get(this, "printer.notFound"));
                return;
            }
            job = PrinterJob.createPrinterJob(printer);
            if (job == null) {
                failed(kind, I18N.get(this, "printer.job.refused"));
                return;
            }
            synchronized (workLock_) {
                if (closeGeneration_.get() != generation) {
                    job.cancelJob();
                    return;
                }
                job_ = job;
            }
            apply(job, printer);
            if (!job.showPrintDialog(stage)) {
                job.cancelJob();
                ended(kind, 0, "canceled");
                return;
            }
            if (WEB_PAGE_DIALOG.equals(kind)) {
                WebEngine engine = webEngine();
                if (engine == null) {
                    job.cancelJob();
                    failed(kind, I18N.get(this, "printer.window.noContent"));
                    return;
                }
                engine.print(job);
            } else {
                Node node = pageNode();
                PageLayout dialogLayout = job.getJobSettings().getPageLayout();
                if ((node == null) || !printScaledNode(job, dialogLayout, node, false)) {
                    job.cancelJob();
                    failed(kind, I18N.get(this, "printer.nothingPrinted"));
                    return;
                }
            }
            if (!job.endJob()) {
                failed(kind, I18N.get(this, "printer.job.notSpooled"));
                return;
            }
            String actualPrinter = (job.getPrinter() != null) ? job.getPrinter().getName() : printer();
            ended(kind, 1, nameOf(job.getJobStatus()), actualPrinter);
        } catch (RuntimeException ex) {
            if (job != null) {
                try {
                    job.cancelJob();
                } catch (RuntimeException ignore) {
                    // the job is left as the printer holds it
                }
            }
            logException(ex);
            failed(kind, (ex.getMessage() == null) ? ex.getClass().getSimpleName() : ex.getMessage());
        } finally {
            synchronized (workLock_) {
                if (closeGeneration_.get() == generation) {
                    job_ = null;
                    working_ = false;
                    work_ = null;
                }
            }
        }
    }

    private boolean printScaledNode(PrinterJob job, PageLayout page, Node node, boolean explicitLayout) {
        Scale fitScale = null;
        if (fitToPage_ && (page != null)) {
            Bounds bounds = node.getBoundsInLocal();
            if (bounds != null) {
                double scale = PrintPages.computeFitScale(
                        bounds.getWidth(), bounds.getHeight(),
                        page.getPrintableWidth(), page.getPrintableHeight());
                if (scale < 1.0d) {
                    fitScale = new Scale(scale, scale);
                    node.getTransforms().add(fitScale);
                }
            }
        }
        try {
            return (explicitLayout && (page != null)) ? job.printPage(page, node) : job.printPage(node);
        } finally {
            if (fitScale != null) {
                node.getTransforms().remove(fitScale);
            }
        }
    }

    /**
     * the choices of the page given to the job of the printer : the printer of the job is the
     * printer the page chose, so the sizes of that printer are read with it
     *
     * @param job job of the printer
     * @param printer printer of the computer
     */
    private void apply(PrinterJob job, javafx.print.Printer printer) {
        JobSettings settings = job.getJobSettings();

        settings.setJobName((jobName_ == null) ? FUNCTION_NAME : jobName_);
        if (copies_ != null) {
            settings.setCopies(copies_.intValue());
        }
        if (sides_ != null) {
            settings.setPrintSides(sides_);
        }
        if (color_ != null) {
            settings.setPrintColor(color_);
        }
        if (range_ != null) {
            settings.setPageRanges(range_);
        }
        if (pageChosePaper()) {
            settings.setPageLayout(layout(printer));
        }
    }

    /**
     * the paper one page of the work is laid out on : the paper the page chose, or the paper the
     * job of the printer reads
     *
     * @param job job of the printer
     * @param printer printer of the computer
     * @return the paper of the page
     */
    private PageLayout pageLayout(PrinterJob job, javafx.print.Printer printer) {
        if (pageChosePaper()) {
            return layout(printer);
        }
        return job.getJobSettings().getPageLayout();
    }

    /**
     * the page chose a paper, a way of the paper or its margins of its own
     *
     * @return true when the plug-in has to lay the paper out itself
     */
    private boolean pageChosePaper() {
        return (paperName_ != null) || (orientation_ != null) || (margins_ != null);
    }

    /**
     * the pages a text of the page takes, printed one by one : a page which told the plug-in to stop
     * leaves the pages the printer did not read yet
     *
     * @param job job of the printer
     * @param page paper one text is written on
     * @param text text of the page
     * @return the pages written to the printer
     */
    private int printTextPages(PrinterJob job, PageLayout page, String text) {
        List<String> lines = PrintPages.readByDisplayWidth(text, lineWidth_);
        int linesPerPage = PrintPages.linesPerPage(page.getPrintableHeight(), fontSize_);
        Font font = (fontFamily_ != null) ? Font.font(fontFamily_, fontSize_) : Font.font(fontSize_);
        int printed = 0;

        for (List<String> part : PrintPages.pages(lines, linesPerPage)) {
            if (job.getJobStatus() == PrinterJob.JobStatus.CANCELED) {
                break;
            }
            Text node = new Text(String.join("\n", part));

            node.setFont(font);
            node.setWrappingWidth(page.getPrintableWidth());
            // the line of the characters of javafx is their bottom : the first line of a page has to
            // leave the room above it inside the page
            node.setY(PrintPages.baseline(fontSize_));
            if (!job.printPage(page, node)) {
                break;
            }
            printed++;
        }
        return printed;
    }

    /**
     * an image of the page, printed on one page of the paper and kept in its proportions
     *
     * @param job job of the printer
     * @param page paper the image is written on
     * @param file image of the page
     * @return the page written to the printer, 0 when the file holds no image
     */
    private int printImagePages(PrinterJob job, PageLayout page, Path file) {
        // the image is read at the size of the paper and without a thread of its own, so the plug-in
        // knows whether the file holds an image before it gives the paper to the printer
        Image image = new Image(file.toUri().toString(), page.getPrintableWidth(),
                page.getPrintableHeight(), true, false);

        if (image.isError() || (image.getWidth() <= 0d) || (image.getHeight() <= 0d)) {
            logError(I18N.get(this, "printer.image.unreadable", file.getFileName()));
            return 0;
        }
        ImageView view = new ImageView(image);

        view.setPreserveRatio(true);
        view.setFitWidth(page.getPrintableWidth());
        view.setFitHeight(page.getPrintableHeight());
        return job.printPage(page, view) ? 1 : 0;
    }

    /**
     * the end of a print, given to the page
     *
     * @param kind name of the work
     * @param pages pages written to the printer
     * @param status state the printer answers with
     */
    private void ended(String kind, int pages, String status) {
        ended(kind, pages, status, printer());
    }

    private void ended(String kind, int pages, String status, String printerName) {
        JsonObject end = new JsonObject();

        end.addProperty("work", kind);
        end.addProperty("pages", pages);
        end.addProperty("status", status);
        end.addProperty("printer", printerName);
        result_ = gson_.toJson(end);
        done_.send("'" + kind + "'," + ScriptValue.literal(result_));
    }

    /**
     * a print which gave no paper to the printer
     *
     * @param kind name of the work
     * @param reason what the plug-in read
     */
    private void failed(String kind, String reason) {
        JsonObject end = new JsonObject();

        end.addProperty("work", kind);
        end.addProperty("pages", 0);
        end.addProperty("status", "error");
        end.addProperty("error", reason);
        result_ = gson_.toJson(end);
        logError(I18N.get(this, "printer.failed", kind, reason));
        done_.send("'" + kind + "'," + ScriptValue.literal(result_));
    }

    /**
     * the printer of the computer the plug-in prints on : the printer the page chose, or the printer
     * of the computer. The printer is read again at every request, so a printer taken off the
     * computer while the WebViewer runs is not printed on.
     *
     * @return the printer to print on, null when the computer holds none
     */
    private javafx.print.Printer chosenPrinter() {
        try {
            if (printerName_ != null) {
                return Printers.named(printerName_);
            }
            return Printers.current();
        } catch (RuntimeException ex) {
            logException(ex);
            return null;
        }
    }

    /**
     * the paper of the printer of the plug-in
     *
     * @return the paper of the printer, null when the plug-in holds no printer
     */
    private PageLayout defaultLayout() {
        javafx.print.Printer printer = chosenPrinter();

        return (printer == null) ? null : printer.getDefaultPageLayout();
    }

    /**
     * the paper the page chose : the paper and the way of the printer are kept when the page gave
     * none of them
     *
     * @param printer printer of the computer
     * @return the paper to lay the work out on
     */
    private PageLayout layout(javafx.print.Printer printer) {
        PageLayout read = printer.getDefaultPageLayout();
        Paper paper = (paperName_ == null) ? null : Printers.paper(printer, paperName_);
        PageOrientation way = orientation_;

        if (paper == null) {
            paper = (read == null) ? Paper.A4 : read.getPaper();
        }
        if (way == null) {
            way = (read == null) ? PageOrientation.PORTRAIT : read.getPageOrientation();
        }
        if (margins_ != null) {
            try {
                return printer.createPageLayout(paper, way, margins_[0], margins_[1], margins_[2],
                        margins_[3]);
            } catch (IllegalArgumentException ex) {
                logException(ex);
                return (read != null) ? read : defaultCreatePageLayout(printer, paper, way);
            }
        }
        try {
            return printer.createPageLayout(paper, way, MarginType.DEFAULT);
        } catch (IllegalArgumentException ex) {
            logException(ex);
            return read;
        }
    }

    private PageLayout defaultCreatePageLayout(javafx.print.Printer printer, Paper paper,
            PageOrientation way) {
        try {
            return printer.createPageLayout(paper, way, MarginType.DEFAULT);
        } catch (IllegalArgumentException ex) {
            logException(ex);
            return null;
        }
    }

    /**
     * what the printer of the plug-in can do
     *
     * @return the abilities of the printer, null when the plug-in holds no printer
     */
    private PrinterAttributes attributes() {
        javafx.print.Printer printer = chosenPrinter();

        return (printer == null) ? null : printer.getPrinterAttributes();
    }

    /**
     * the sides the printer of the plug-in prints on
     *
     * @return the sides of the printer, null when the plug-in holds no printer
     */
    private Set<PrintSides> availableSides() {
        PrinterAttributes attributes = attributes();

        return (attributes == null) ? null : attributes.getSupportedPrintSides();
    }

    /**
     * the colors the printer of the plug-in prints with
     *
     * @return the colors of the printer, null when the plug-in holds no printer
     */
    private Set<PrintColor> availableColors() {
        PrinterAttributes attributes = attributes();

        return (attributes == null) ? null : attributes.getSupportedPrintColors();
    }

    /**
     * the content of the page the plug-in prints : the window of the WebViewer holds the page in a
     * node of the web page, which is printed as it is displayed ; a window which holds no such node
     * is printed with all of its content
     *
     * @return the node to print, null when the plug-in holds no window
     */
    private Node pageNode() {
        Stage stage = stage();

        if ((stage == null) || (stage.getScene() == null)) {
            return null;
        }
        Node root = stage.getScene().getRoot();
        Node web = webNode(root);

        return (web == null) ? root : web;
    }

    /**
     * the node of the web page held by a node of the window
     *
     * @param node node of the window
     * @return the node of the web page, null when the node holds none
     */
    private static Node webNode(Node node) {
        if (node instanceof WebView) {
            return node;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Node web = webNode(child);

                if (web != null) {
                    return web;
                }
            }
        }
        return null;
    }

    /**
     * the name a value of the printers of javafx carries in the javascript of the page
     *
     * @param value value of the printers of javafx
     * @return the name of that value, null when it holds none
     */
    private static String nameOf(Enum<?> value) {
        return (value == null) ? null : value.name().toLowerCase(Locale.ROOT);
    }

    /**
     * the way of a paper read in the name the page gave
     *
     * @param name name of the way
     * @return the way of the paper, null when the page gives no way
     */
    private static PageOrientation orientationOf(String name) {
        try {
            return PageOrientation.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * the sides of a paper read in the name the page gave
     *
     * @param name name of the sides
     * @return the sides of the paper, null when the page gives none
     */
    private static PrintSides sidesOf(String name) {
        try {
            return PrintSides.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * the pages of the work the printer prints, as the page reads them
     *
     * @return the range of the pages, as "first-last"
     */
    private String rangeText() {
        return range_.getStartPage() + "-" + range_.getEndPage();
    }

    /**
     * the millimeters of the page in the points of the printers of javafx
     *
     * @param millimeters size given by the page
     * @return the size of the printers
     */
    private static double toPoints(double millimeters) {
        return millimeters * POINTS_PER_MILLIMETER;
    }

    /**
     * the points of the printers of javafx in the millimeters of the page
     *
     * @param points size of the printers
     * @return the size given to the page
     */
    private static double toMillimeters(double points) {
        return points / POINTS_PER_MILLIMETER;
    }

    /**
     * a size the page reads, cut at the tenth of a millimeter
     *
     * @param value size to cut
     * @return the size of the page
     */
    private static double rounded(double value) {
        return Math.round(value * 10d) / 10d;
    }

    /**
     * the WebViewer which loaded the plug-in : the directory of its page holds the images the page
     * prints, and the engine of its page reads the notifications of the prints
     *
     * @param webViewer the WebViewer which loads the plug-in
     */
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
        done_.setEngine(webEngine());
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    /**
     * the state of the task of the page : the end of a print is written in the page only when the
     * task of the page has succeeded, so the page is ready to read it
     *
     * @param state the state of the task
     */
    @Override
    public void state(State state) {
        done_.setState(state);
    }

    /**
     * the WebViewer closes the plug-in : the print which runs is told to stop, so the plug-in gives
     * no paper of a page which is gone to a printer
     *
     */
    @Override
    public void close() {
        try {
            PrinterJob job;
            synchronized (workLock_) {
                closeGeneration_.incrementAndGet();
                job = job_;
                job_ = null;
                working_ = false;
                work_ = null;
                result_ = null;
            }
            if (job != null) {
                try {
                    job.cancelJob();
                } catch (RuntimeException ex) {
                    logException(ex);
                }
            }
            done_.clear();
        } finally {
            super.close();
        }
    }

    /**
     * JavaScript-facing facade hiding WebViewer host and lifecycle internals.
     */
    public final class JsApi {

        public void licenses() {
            Printer.this.licenses();
        }

        public String lastError() {
            return Printer.this.lastError();
        }

        public String status() {
            return Printer.this.status();
        }

        public String printers() {
            return Printer.this.printers();
        }

        public String printer() {
            return Printer.this.printer();
        }

        public Boolean setPrinter(String name) {
            return Printer.this.setPrinter(name);
        }

        public String papers() {
            return Printer.this.papers();
        }

        public String paper() {
            return Printer.this.paper();
        }

        public Boolean setPaper(String name) {
            return Printer.this.setPaper(name);
        }

        public String orientation() {
            return Printer.this.orientation();
        }

        public Boolean setOrientation(String name) {
            return Printer.this.setOrientation(name);
        }

        public String sides() {
            return Printer.this.sides();
        }

        public Boolean setSides(String name) {
            return Printer.this.setSides(name);
        }

        public String color() {
            return Printer.this.color();
        }

        public Boolean setColor(Boolean color) {
            return Printer.this.setColor(color);
        }

        public String supportedSides() {
            return Printer.this.supportedSides();
        }

        public String supportedColors() {
            return Printer.this.supportedColors();
        }

        public Integer maxCopies() {
            return Printer.this.maxCopies();
        }

        public Boolean supportsPageRanges() {
            return Printer.this.supportsPageRanges();
        }

        public int copies() {
            return Printer.this.copies();
        }

        public Boolean setCopies(int value) {
            return Printer.this.setCopies(value);
        }

        public String margin() {
            return Printer.this.margin();
        }

        public Boolean setMargin(Double top, Double right, Double bottom, Double left) {
            return Printer.this.setMargin(top, right, bottom, left);
        }

        public String pageRange() {
            return Printer.this.pageRange();
        }

        public Boolean setPageRange(Integer first, Integer last) {
            return Printer.this.setPageRange(first, last);
        }

        public String jobName() {
            return Printer.this.jobName();
        }

        public Boolean setJobName(String name) {
            return Printer.this.setJobName(name);
        }

        public String fontFamily() {
            return Printer.this.fontFamily();
        }

        public Boolean setFontFamily(String family) {
            return Printer.this.setFontFamily(family);
        }

        public Double fontSize() {
            return Printer.this.fontSize();
        }

        public Boolean setFontSize(Double points) {
            return Printer.this.setFontSize(points);
        }

        public Integer lineWidth() {
            return Printer.this.lineWidth();
        }

        public Boolean setLineWidth(Integer chars) {
            return Printer.this.setLineWidth(chars);
        }

        public Boolean fitToPage() {
            return Printer.this.fitToPage();
        }

        public Boolean setFitToPage(Boolean fit) {
            return Printer.this.setFitToPage(fit);
        }

        public Boolean reset() {
            return Printer.this.reset();
        }

        public String info() {
            return Printer.this.info();
        }

        public Boolean isIdle() {
            return Printer.this.isIdle();
        }

        public String result() {
            return Printer.this.result();
        }

        public void setNotifyDone(String func) {
            Printer.this.setNotifyDone(func);
        }

        public Boolean print() {
            return Printer.this.print();
        }

        public Boolean printText(String text) {
            return Printer.this.printText(text);
        }

        public Boolean printTextFile(String path, String charset) {
            return Printer.this.printTextFile(path, charset);
        }

        public Boolean printImage(String path) {
            return Printer.this.printImage(path);
        }

        public Boolean printDialog() {
            return Printer.this.printDialog();
        }

        public Boolean printWebPage() {
            return Printer.this.printWebPage();
        }

        public Boolean printWebPageDialog() {
            return Printer.this.printWebPageDialog();
        }

        public Boolean pageSetupDialog() {
            return Printer.this.pageSetupDialog();
        }

        public Boolean stop() {
            return Printer.this.stop();
        }

        public void close() {
            Printer.this.close();
        }
    }
}
