package ken.mizoguch.webviewer.webcam;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import org.bytedeco.javacv.FrameGrabber;
import org.bytedeco.javacv.OpenCVFrameGrabber;
import org.bytedeco.opencv.global.opencv_core;
import org.bytedeco.opencv.global.opencv_videoio;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Scalar;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WebCam plugin tests : the open()/close() lifecycle, the runningTasks_ guard of the cleanup and
 * the behaviour of a failed open().<br>
 * The tests which need a real camera are disabled unless the device index is given :
 * <pre>mvn test -Dwebcam.device=0</pre>
 */
public class WebCamTest {

    private static final String NOT_OPEN = "Camera device is not open";
    private static final String ALREADY_OPEN = "Camera device is already open";
    private static final String STILL_RUNNING = "WebCam is still running : the webcam is not closed";

    /** an index which no camera can have */
    private static final int UNUSABLE_DEVICE_NUMBER = 9999;

    private static final long TASK_START_TIMEOUT_MILLIS = 10000L;
    private static final long TASK_END_TIMEOUT_MILLIS = 15000L;
    private static final long FX_STEP_TIMEOUT_MILLIS = 60000L;

    interface Step {

        void run() throws Exception;
    }

    interface Query {

        Object run() throws Exception;
    }

    /**
     * the webviewer side of the plugin : records every message the plugin reports
     */
    static class Recorder implements WebViewerPlugin {

        private final List<String> writes_ = Collections.synchronizedList(new ArrayList<>());
        private final List<String> traces_ = Collections.synchronizedList(new ArrayList<>());

        List<String> writes() {
            return writes_;
        }

        List<String> traces() {
            return traces_;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "recorder";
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
            return null;
        }

        @Override
        public WebEngine webEngine() {
            return null;
        }

        @Override
        public Path webPath() {
            return work_;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
            traces_.add(name + " : " + throwable);
        }

        @Override
        public void write(String name, String msg, boolean err) {
            writes_.add(msg);
        }
    }

    private static WebCam webCam_;
    private static Recorder recorder_;

    @TempDir
    static Path work_;

    @BeforeAll
    static void startToolkit() {
        try {
            Platform.startup(() -> {
            });
        } catch (IllegalStateException ex) {
            // the JavaFX toolkit is already running
        }
        Platform.setImplicitExit(false);
    }

    @AfterAll
    static void stopToolkit() {
        Platform.exit();
    }

    /**
     * the webcam builds its stage : it needs the FX application thread
     *
     * @throws Exception
     */
    @BeforeEach
    void setUp() throws Exception {
        recorder_ = new Recorder();

        runFx(() -> {
            webCam_ = new WebCam();
            webCam_.initialize(recorder_);
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        System.clearProperty(PluginI18n.PROPERTY_LANGUAGE);
        Locale.setDefault(Locale.Category.DISPLAY, Locale.US);
        runFx(() -> webCam_.onLanguageChanged(Locale.ENGLISH));
        runFx(() -> webCam_.close());
        waitCounter(0, TASK_END_TIMEOUT_MILLIS);

        if (webcam() != null) {
            set("webcam_", null);
        }
    }

    @Test
    @DisplayName("i18n bundles have parity and WebCam stage title & errors follow locale")
    void i18nBundleParityAndDynamicLanguageMessages() throws Exception {
        PluginI18n.Bundle bundle = PluginI18n.bundle(WebCam.class);
        assertEquals(bundle.englishKeys(), bundle.japaneseKeys());
        Pattern placeholderPattern = Pattern.compile("\\{(\\d+)}");
        for (String key : bundle.englishKeys()) {
            Set<String> enTokens = new HashSet<>();
            Set<String> jaTokens = new HashSet<>();
            Matcher m1 = placeholderPattern.matcher(bundle.englishBundle().get(key));
            while (m1.find()) {
                enTokens.add(m1.group(0));
            }
            Matcher m2 = placeholderPattern.matcher(bundle.japaneseBundle().get(key));
            while (m2.find()) {
                jaTokens.add(m2.group(0));
            }
            assertEquals(enTokens, jaTokens, "Placeholder mismatch for " + key);
        }

        assertNull(get("webcamStage_"));
        injectGrabber();
        assertEquals(Boolean.TRUE, callFx(() -> webCam_.show()));
        System.setProperty(PluginI18n.PROPERTY_LANGUAGE, "ja");
        runFx(() -> webCam_.onLanguageChanged(Locale.JAPANESE));
        Stage stage = (Stage) get("webcamStage_");
        assertNotNull(stage);
        assertEquals("Webカメラ", callFx(stage::getTitle));
        javafx.scene.layout.StackPane container = (javafx.scene.layout.StackPane) get("imageContainer_");
        javafx.scene.control.Label badge = (javafx.scene.control.Label) get("statusBadgeLabel_");
        javafx.scene.control.Label resLabel = (javafx.scene.control.Label) get("resolutionLabel_");
        javafx.scene.control.Label fpsLabel = (javafx.scene.control.Label) get("fpsLabel_");
        assertTrue(container.getStyleClass().contains("plugin-viewport"));
        assertFalse(container.getStyleClass().contains("kit-surface"));
        assertTrue(badge.getStyleClass().contains("plugin-badge"));
        assertFalse(badge.getStyleClass().contains("kit-badge"));
        assertTrue(resLabel.getStyleClass().contains("plugin-muted-label"));
        assertTrue(fpsLabel.getStyleClass().contains("plugin-muted-label"));

        runFx(() -> webCam_.close());
        assertFalse((Boolean) callFx(() -> webCam_.isPlaying()));
        assertTrue(badge.getStyleClass().contains("plugin-badge-warn"));
        assertTrue(recorder_.writes().contains("カメラデバイスが開かれていません"));
    }

    /**
     * run a step on the FX application thread and wait its end
     *
     * @param step
     */
    static void runFx(Step step) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();

        Platform.runLater(() -> {
            try {
                step.run();
            } catch (Throwable ex) {
                error.set(ex);
            } finally {
                latch.countDown();
            }
        });

        try {
            assertTrue(latch.await(FX_STEP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS), "the FX step is stuck");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        assertNull(error.get(), "the FX step failed : " + error.get());
    }

    /**
     * run a query on the FX application thread and return its value
     *
     * @param query
     * @return
     */
    static Object callFx(Query query) {
        AtomicReference<Object> value = new AtomicReference<>();

        runFx(() -> value.set(query.run()));

        return value.get();
    }

    /**
     * a JavaFX Service is only usable from the FX application thread : every state read goes there
     *
     * @return
     */
    static Worker.State state() {
        return (Worker.State) callFx(() -> webCam_.stateProperty().get());
    }

    static Field field(String name) throws NoSuchFieldException {
        Field field = WebCam.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    static Object get(String name) throws Exception {
        return field(name).get(webCam_);
    }

    static void set(String name, Object value) throws Exception {
        field(name).set(webCam_, value);
    }

    static OpenCVFrameGrabber webcam() throws Exception {
        return (OpenCVFrameGrabber) get("webcam_");
    }

    static AtomicInteger counter() throws Exception {
        return (AtomicInteger) get("runningTasks_");
    }

    /**
     * a grabber which is not started : it stands for an open camera, so the close() and the task
     * guards are tested without any device
     *
     * @return
     * @throws Exception
     */
    static OpenCVFrameGrabber injectGrabber() throws Exception {
        OpenCVFrameGrabber grabber = new OpenCVFrameGrabber(0);
        set("webcam_", grabber);
        return grabber;
    }

    /**
     * wait the number of the running tasks to reach a value
     *
     * @param value
     * @param timeoutMillis
     * @return
     * @throws Exception
     */
    static boolean waitCounter(int value, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;

        while (counter().get() != value) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            TimeUnit.MILLISECONDS.sleep(10L);
        }
        return true;
    }

    /**
     * the state of a Service which is not running anymore
     *
     * @param state
     * @return
     */
    static boolean finished(Worker.State state) {
        return (state == Worker.State.CANCELLED) || (state == Worker.State.SUCCEEDED);
    }

    /**
     * wait the state of the service : start() reaches the RUNNING state only after the request
     * has been processed by the JavaFX application thread
     *
     * @param state
     * @param timeoutMillis
     * @return
     */
    static boolean waitState(Worker.State state, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;

        while (state() != state) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            TimeUnit.MILLISECONDS.sleep(10L);
        }
        return true;
    }

    @Test
    @DisplayName("the plugin name and the state at the construction")
    void nameAndInitialState() throws Exception {
        assertEquals("webcam", webCam_.functionName());
        assertEquals(Worker.State.READY, state());
        assertFalse(webCam_.isOpened());
        assertNull(webcam());
        assertEquals(0, counter().get());
    }

    @Test
    @DisplayName("getWebcams() answers a json array")
    void deviceListIsAJsonArray() {
        String webcams = webCam_.getWebcams();

        assertNotNull(webcams);
        assertTrue(JsonParser.parseString(webcams).isJsonArray(), "the device list is not a json array");
    }

    @Test
    @DisplayName("close() before any open cancels the service")
    void closeBeforeAnyOpen() throws Exception {
        runFx(() -> webCam_.close());

        assertEquals(Worker.State.CANCELLED, state());
        assertFalse(webCam_.isOpened());
        assertNull(webcam());
        assertEquals(0, counter().get());
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("every camera command needs an open device")
    void commandsWithoutAnOpenCamera() throws Exception {
        assertEquals(Boolean.FALSE, callFx(() -> webCam_.play()));
        assertFalse(webCam_.isPlaying());
        assertFalse(webCam_.isShowing());
        assertNull(webCam_.getX());
        assertNull(webCam_.getY());
        assertNull(webCam_.save(work_.resolve("frame.png").toString()));

        assertEquals(5, recorder_.writes().size());
        for (String write : recorder_.writes()) {
            assertEquals(NOT_OPEN, write);
        }
    }

    @Test
    @DisplayName("setImageType() accepts only the types ImageIO can write")
    void imageType() {
        assertEquals("bmp", webCam_.getImageType());

        assertTrue(webCam_.setImageType("png"));
        assertEquals("png", webCam_.getImageType());

        assertTrue(webCam_.setImageType("PNG"));
        assertEquals("png", webCam_.getImageType());

        assertFalse(webCam_.setImageType("unknown-type"));
        assertNull(webCam_.setImageType(null));

        assertEquals(0, recorder_.writes().size());
    }

    @Test
    @DisplayName("a failed open() does not leave a camera behind")
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    void failedOpenKeepsTheCameraClosed() throws Exception {
        assertThrows(FrameGrabber.Exception.class, () -> webCam_.open(UNUSABLE_DEVICE_NUMBER));

        assertFalse(webCam_.isOpened());
        assertNull(webcam());

        // the failed open must not refuse the next one with the already open message
        recorder_.writes().clear();
        assertThrows(FrameGrabber.Exception.class, () -> webCam_.open(UNUSABLE_DEVICE_NUMBER));

        assertFalse(webCam_.isOpened());
        assertNull(webcam());
        assertFalse(recorder_.writes().contains(ALREADY_OPEN));
    }

    @Test
    @DisplayName("close() releases the grabber when no task runs")
    void closeReleasesTheGrabber() throws Exception {
        injectGrabber();
        assertTrue(webCam_.isOpened());

        runFx(() -> webCam_.close());

        assertFalse(webCam_.isOpened());
        assertNull(webcam());
        assertNull(get("resultImage_"));
        assertNull(get("resultBlob_"));
        assertFalse(recorder_.writes().contains(STILL_RUNNING));
    }

    @Test
    @DisplayName("close() ends the capture task and releases the grabber")
    void closeWaitsForTheCaptureTask() throws Exception {
        injectGrabber();

        assertEquals(Boolean.TRUE, callFx(() -> webCam_.play()));
        assertTrue(waitCounter(1, TASK_START_TIMEOUT_MILLIS), "the capture task never starts");
        assertEquals(Worker.State.RUNNING, state());
        assertTrue(webCam_.isPlaying());

        long start = System.currentTimeMillis();
        runFx(() -> webCam_.close());
        long waited = System.currentTimeMillis() - start;

        assertTrue(waited < 3000L, "close() waited the full timeout although the task ends");
        assertTrue(waitCounter(0, TASK_END_TIMEOUT_MILLIS), "the capture task never ends");
        assertFalse(webCam_.isOpened());
        assertNull(webcam());
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("close() of a running task keeps the camera and reports it")
    void closeWithAStuckTask() throws Exception {
        injectGrabber();

        // a task which never ends : the grabber must stay open
        counter().incrementAndGet();

        long start = System.currentTimeMillis();
        runFx(() -> webCam_.close());
        long waited = System.currentTimeMillis() - start;

        assertTrue(waited >= 3000L, "close() did not wait the running tasks");
        assertTrue(recorder_.writes().contains(STILL_RUNNING));
        assertTrue(webCam_.isOpened());
        assertNotNull(webcam());

        // the stuck task ends : the next close() releases the grabber
        counter().decrementAndGet();
        runFx(() -> webCam_.close());

        assertTrue(waitCounter(0, TASK_END_TIMEOUT_MILLIS));
        assertFalse(webCam_.isOpened());
        assertNull(webcam());
    }

    @Test
    @DisplayName("stop() ends the capture but keeps the camera open")
    void stopEndsTheCapture() throws Exception {
        injectGrabber();

        assertEquals(Boolean.TRUE, callFx(() -> webCam_.play()));
        assertTrue(waitCounter(1, TASK_START_TIMEOUT_MILLIS));
        assertTrue(waitState(Worker.State.RUNNING, TASK_START_TIMEOUT_MILLIS), "the service never started");

        // JavaFX Service.cancel() demands the FX application thread, and stop() clears the
        // capture loop before it asks for the cancel : the task already left the RUNNING state,
        // so cancel() answers false and the return value tells nothing about the stop itself
        assertNotNull(callFx(() -> webCam_.stop()));

        assertFalse(webCam_.isPlaying());
        assertTrue(waitCounter(0, TASK_END_TIMEOUT_MILLIS));
        assertTrue(webCam_.isOpened());
        assertNotNull(webcam());
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("a repeated close() is harmless")
    void closeIsIdempotent() throws Exception {
        runFx(() -> {
            webCam_.close();
            webCam_.close();
            webCam_.close();
        });

        assertFalse(webCam_.isOpened());
        assertEquals(0, counter().get());
        assertTrue(recorder_.writes().isEmpty());
    }

    @Test
    @DisplayName("setImageSize() refuses non-positive dimensions")
    void invalidImageSizeIsRefused() {
        runFx(() -> webCam_.setImageSize(0, 100));
        runFx(() -> webCam_.setImageSize(100, -1));

        assertNull(webCam_.getImageSize());
        assertEquals(2, recorder_.writes().size());
    }

    @Test
    @DisplayName("setNotifyResultBlob() handles malformed json and 3-channel mean")
    void blobInfoHandlesMalformedJsonAndThreeChannelMean() throws Exception {
        webCam_.setNotifyResultBlob("onBlob", "{bad");
        webCam_.setNotifyResultBlob("onBlob", "{\"scalefactor\":{},\"mean\":\"bad\"}");
        assertEquals(2, recorder_.traces().size());

        recorder_.traces().clear();
        webCam_.setNotifyResultBlob("onBlob",
                "{\"scalefactor\":1.0,\"size\":{\"width\":224,\"height\":224},"
                        + "\"mean\":[104,117,123],\"swapRB\":true,\"crop\":false,\"ddepth\":\"CV_32F\"}");
        assertTrue(recorder_.traces().isEmpty());

        Object blobInfo = get("blobInfo_");
        assertNotNull(blobInfo);
        Field meanField = blobInfo.getClass().getDeclaredField("mean");
        meanField.setAccessible(true);
        Scalar mean = (Scalar) meanField.get(blobInfo);
        assertNotNull(mean);
        assertEquals(104.0, mean.get(0));
        assertEquals(117.0, mean.get(1));
        assertEquals(123.0, mean.get(2));
    }

    @Test
    @DisplayName("save() refuses path escaping the web sandbox when camera is open")
    void saveRefusesSandboxEscapeWhenCameraIsOpen() throws Exception {
        injectGrabber();

        assertEquals(Boolean.FALSE, webCam_.save("../escape.png"));
        assertEquals(Boolean.FALSE, webCam_.save("~"));
        assertTrue(recorder_.writes().contains("Incorrect file path [../escape.png]"));
        assertTrue(recorder_.writes().contains("Incorrect file path [~]"));
    }

    @Test
    @DisplayName("image size JSON, frame rate, color reset, closed capture guards and cached results work")
    void extendedSettingsClosedGuardsAndCachedResultsWork() throws Exception {
        runFx(() -> webCam_.setImageSize(320, 240));
        String sizeJson = webCam_.getImageSize();
        assertNotNull(sizeJson);
        com.google.gson.JsonObject sizeObj = JsonParser.parseString(sizeJson).getAsJsonObject();
        assertEquals(320, sizeObj.get("width").getAsInt());
        assertEquals(240, sizeObj.get("height").getAsInt());

        assertEquals(0.0, webCam_.getFrameRate());
        assertEquals(Boolean.TRUE, webCam_.setFrameRate(15.0));
        assertEquals(15.0, webCam_.getFrameRate());
        assertEquals(Boolean.TRUE, webCam_.setFrameRate(0.0));
        assertEquals(0.0, webCam_.getFrameRate());
        assertEquals(Boolean.FALSE, webCam_.setFrameRate(-1.0));
        assertEquals(Boolean.FALSE, webCam_.setFrameRate(null));
        assertEquals(Boolean.FALSE, webCam_.setFrameRate(Double.NaN));
        assertEquals(0.0, webCam_.getFrameRate());

        assertEquals(-1, webCam_.getImageColor());
        assertNull(webCam_.getImageColorName());
        webCam_.setImageColor("COLOR_BGR2GRAY");
        assertEquals("COLOR_BGR2GRAY", webCam_.getImageColorName());
        assertTrue(webCam_.getImageColor() >= 0);
        webCam_.setImageColor("NO_SUCH_COLOR_XYZ");
        assertEquals("COLOR_BGR2GRAY", webCam_.getImageColorName());
        webCam_.setImageColor("NONE");
        assertEquals(-1, webCam_.getImageColor());
        assertNull(webCam_.getImageColorName());
        webCam_.setImageColor("COLOR_BGR2GRAY");
        webCam_.setImageColor("");
        assertEquals(-1, webCam_.getImageColor());
        assertNull(webCam_.getImageColorName());
        webCam_.setImageColor("COLOR_BGR2GRAY");
        webCam_.setImageColor(null);
        assertEquals(-1, webCam_.getImageColor());
        assertNull(webCam_.getImageColorName());

        assertNull(webCam_.getCaptureWidth());
        assertNull(webCam_.getCaptureHeight());
        assertNull(webCam_.captureBase64());
        assertNull(webCam_.captureDataUrl());
        assertTrue(recorder_.writes().contains(NOT_OPEN));

        setField("resultImage_", "[1,2,3]");
        setField("resultImageBase64_", "AQID");
        setField("resultBlob_", "[4,5]");
        assertEquals("[1,2,3]", webCam_.getResultImage());
        assertEquals("AQID", webCam_.getResultImageBase64());
        assertEquals("[4,5]", webCam_.getResultBlob());

        runFx(() -> webCam_.close());
        assertNull(webCam_.getResultImage());
        assertNull(webCam_.getResultImageBase64());
        assertNull(webCam_.getResultBlob());
    }

    private void setField(String name, Object value) throws Exception {
        Field field = WebCam.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(webCam_, value);
    }

    @Test
    @EnabledIfSystemProperty(named = "webcam.device", matches = ".+")
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    @DisplayName("capture one frame of the device given by -Dwebcam.device")
    void captureFromTheDevice() throws Exception {
        int deviceNumber = Integer.getInteger("webcam.device", 0);

        assertEquals(Boolean.TRUE, callFx(() -> webCam_.open(deviceNumber)));
        assertTrue(webCam_.isOpened());

        Path file = work_.resolve("frame.png");
        assertEquals(Boolean.TRUE, webCam_.save(file.toString()));
        assertTrue(Files.exists(file));
        assertTrue(Files.size(file) > 0L);

        assertEquals(Boolean.TRUE, callFx(() -> webCam_.play()));
        assertTrue(waitCounter(1, TASK_START_TIMEOUT_MILLIS));

        runFx(() -> webCam_.close());
        assertTrue(waitCounter(0, TASK_END_TIMEOUT_MILLIS));
        assertFalse(webCam_.isOpened());
    }

    @Test
    @DisplayName("jsApi facade exposes only webcam controls and hides Service/lifecycle methods")
    void jsApiFacadeHidesServiceAndLifecycleMethods() {
        Object api = webCam_.jsApi();
        assertNotNull(api);
        Set<String> exposed = java.util.Arrays.stream(api.getClass().getMethods())
                .filter(m -> m.getDeclaringClass() != Object.class && Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());

        assertTrue(exposed.contains("open"));
        assertTrue(exposed.contains("play"));
        assertTrue(exposed.contains("stop"));
        assertTrue(exposed.contains("close"));
        assertTrue(exposed.contains("captureBase64"));
        assertTrue(exposed.contains("captureDataUrl"));
        assertTrue(exposed.contains("setNotifyResultBase64"));
        assertTrue(exposed.contains("setNotifyResultDataUrl"));
        assertTrue(exposed.contains("getSupportedImageColors"));
        assertTrue(exposed.contains("setBackend"));
        assertTrue(exposed.contains("setFourcc"));
        assertTrue(exposed.contains("setBufferSize"));
        assertTrue(exposed.contains("setAutoExposure"));
        assertTrue(exposed.contains("setExposure"));
        assertTrue(exposed.contains("setAutoWhiteBalance"));
        assertTrue(exposed.contains("setWhiteBalance"));
        assertTrue(exposed.contains("setCameraProperties"));
        assertTrue(exposed.contains("lockExposureAndWhiteBalance"));
        assertTrue(exposed.contains("flushFrames"));
        assertTrue(exposed.contains("captureFreshBase64"));
        assertTrue(exposed.contains("captureBurst"));
        assertTrue(exposed.contains("status"));
        assertTrue(exposed.contains("lastError"));

        for (String hidden : List.of("initialize", "functionName", "state", "onLanguageChanged", "onThemeChanged",
                "jsApi", "awaitTermination", "start", "cancel", "restart", "reset", "isRunning", "stateProperty",
                "encodeMat")) {
            assertFalse(exposed.contains(hidden), "Hidden method exposed: " + hidden);
        }
    }

    @Test
    @DisplayName("supported colors list, validation guards, navigation notifier reset, and status work")
    void supportedColorsValidationAndStatusWork() throws Exception {
        JsonArray colors = JsonParser.parseString(webCam_.getSupportedImageColors()).getAsJsonArray();
        assertTrue(colors.size() > 50);
        boolean hasGray = false;
        boolean hasMaxSentinel = false;
        for (var el : colors) {
            String color = el.getAsString();
            if ("COLOR_BGR2GRAY".equals(color)) {
                hasGray = true;
            }
            if ("COLOR_COLORCVT_MAX".equals(color)) {
                hasMaxSentinel = true;
            }
        }
        assertTrue(hasGray);
        assertFalse(hasMaxSentinel);
        assertTrue(JsonParser.parseString(webCam_.getWebcams()).isJsonArray());

        assertEquals(Boolean.FALSE, webCam_.setOpacity(-0.1d));
        assertEquals(Boolean.FALSE, webCam_.setOpacity(1.1d));
        assertEquals(Boolean.FALSE, webCam_.setOpacity(Double.NaN));
        assertEquals(Boolean.FALSE, webCam_.setX(Double.POSITIVE_INFINITY));
        assertEquals(Boolean.FALSE, webCam_.setY(Double.NEGATIVE_INFINITY));
        assertNotNull(webCam_.lastError());

        webCam_.setNotifyResultBase64("onFrameB64");
        webCam_.setNotifyResultDataUrl("onFrameDataUrl");
        ScriptNotifier nB64 = (ScriptNotifier) get("notifyResultBase64_");
        ScriptNotifier nDataUrl = (ScriptNotifier) get("notifyResultDataUrl_");
        assertEquals("onFrameB64", nB64.function());
        assertEquals("onFrameDataUrl", nDataUrl.function());

        webCam_.state(Worker.State.SUCCEEDED);
        webCam_.state(Worker.State.RUNNING);
        assertNull(nB64.function());
        assertNull(nDataUrl.function());

        injectGrabber();
        assertEquals(Boolean.TRUE, callFx(() -> webCam_.setOpacity(0.85d)));
        assertEquals(0.85d, (Double) callFx(() -> webCam_.getOpacity()), 1.0e-6d);
        assertEquals(Boolean.TRUE, callFx(() -> webCam_.setAlwaysOnTop(true)));
        assertTrue((Boolean) callFx(() -> webCam_.isAlwaysOnTop()));
        runFx(() -> webCam_.onThemeChanged("dark"));
        webCam_.setFitToWindow(false);
        assertFalse(webCam_.isFitToWindow());

        JsonObject status = JsonParser.parseString(webCam_.status()).getAsJsonObject();
        assertTrue(status.get("opened").getAsBoolean());
        assertFalse(status.get("playing").getAsBoolean());
        assertFalse(status.get("fitToWindow").getAsBoolean());

        Throwable[] offFxError = new Throwable[1];
        Thread offFxClose = new Thread(() -> {
            try {
                webCam_.close();
            } catch (Throwable ex) {
                offFxError[0] = ex;
            }
        });
        offFxClose.start();
        offFxClose.join(5000L);
        assertFalse(offFxClose.isAlive());
        assertNull(offFxError[0]);
        assertNull(webCam_.stage());
    }

    @Test
    @DisplayName("blobInfo enforces max size bounds and ScriptValue accepts large base64 frame payloads")
    void blobInfoDimensionBoundsAndLargeFrameScriptValue() throws Exception {
        recorder_.traces().clear();
        webCam_.setNotifyResultBlob("onBlob",
                "{\"size\":{\"width\":99999,\"height\":224}}");
        assertFalse(recorder_.traces().isEmpty());

        Field maxField = WebCam.class.getDeclaredField("MAX_NOTIFY_FRAME_LENGTH");
        maxField.setAccessible(true);
        int maxLen = maxField.getInt(null);
        String bigFrame = "A".repeat(12000);
        String escaped = ken.mizoguch.webviewer.plugin.kit.ScriptValue.literal(
                bigFrame, maxLen);
        assertEquals(12002, escaped.length());
    }

    @Test
    @DisplayName("high-speed stream settings validate inputs and appear in status()")
    void highSpeedSettingsValidationAndStatus() {
        assertEquals("ANY", webCam_.getBackend());
        assertTrue(webCam_.setBackend("dshow"));
        assertEquals("DSHOW", webCam_.getBackend());
        assertTrue(webCam_.setBackend("msmf"));
        assertEquals("MSMF", webCam_.getBackend());
        assertTrue(webCam_.setBackend("v4l2"));
        assertEquals("V4L2", webCam_.getBackend());
        assertFalse(webCam_.setBackend("UNKNOWN_BACKEND"));
        assertEquals("V4L2", webCam_.getBackend());
        assertTrue(webCam_.setBackend(null));
        assertEquals("ANY", webCam_.getBackend());

        assertNull(webCam_.getFourcc());
        assertTrue(webCam_.setFourcc("mjpg"));
        assertEquals("MJPG", webCam_.getFourcc());
        assertFalse(webCam_.setFourcc("ABC"));
        assertFalse(webCam_.setFourcc("ABCDE"));
        assertFalse(webCam_.setFourcc("AB\u0001D"));
        assertEquals("MJPG", webCam_.getFourcc());
        assertTrue(webCam_.setFourcc("NONE"));
        assertNull(webCam_.getFourcc());
        assertTrue(webCam_.setFourcc("yuy2"));
        assertEquals("YUY2", webCam_.getFourcc());

        assertNull(webCam_.getBufferSize());
        assertTrue(webCam_.setBufferSize(1));
        assertEquals(1, webCam_.getBufferSize());
        assertFalse(webCam_.setBufferSize(-1));
        assertFalse(webCam_.setBufferSize(17));
        assertEquals(1, webCam_.getBufferSize());
        assertTrue(webCam_.setBufferSize(0));
        assertNull(webCam_.getBufferSize());
        assertTrue(webCam_.setBufferSize(2));
        assertTrue(webCam_.setBufferSize(null));
        assertNull(webCam_.getBufferSize());
        assertTrue(webCam_.setBufferSize(1));

        assertEquals(90, webCam_.getJpegQuality());
        assertTrue(webCam_.setJpegQuality(85));
        assertEquals(85, webCam_.getJpegQuality());
        assertFalse(webCam_.setJpegQuality(0));
        assertFalse(webCam_.setJpegQuality(101));
        assertEquals(85, webCam_.getJpegQuality());

        JsonObject status = JsonParser.parseString(webCam_.status()).getAsJsonObject();
        assertEquals("ANY", status.get("backend").getAsString());
        assertEquals("YUY2", status.get("fourcc").getAsString());
        assertEquals(1, status.get("bufferSize").getAsInt());
        assertEquals(85, status.get("jpegQuality").getAsInt());
    }

    @Test
    @DisplayName("camera properties and lockExposureAndWhiteBalance queue pre-open settings cleanly")
    void cameraPropertiesAndLockExposureWbPreOpen() {
        assertTrue(webCam_.setAutoExposure(false));
        assertTrue(webCam_.setExposure(-6.0d));
        assertTrue(webCam_.setAutoWhiteBalance(false));
        assertTrue(webCam_.setWhiteBalance(4800.0d));
        assertTrue(webCam_.setGain(8.0d));
        assertTrue(webCam_.setAutoFocus(false));
        assertTrue(webCam_.setFocus(25.0d));

        assertFalse(webCam_.setCameraProperty("noSuchProperty", 1.0d));
        assertFalse(webCam_.setCameraProperty("exposure", Double.NaN));
        assertFalse(webCam_.setCameraProperty("gain", Double.POSITIVE_INFINITY));
        assertNull(webCam_.getExposure());

        assertNull(webCam_.setCameraProperties("{bad json"));
        String batch = webCam_.setCameraProperties(
                "{\"autoExposure\":false,\"exposure\":-5.0,\"brightness\":120,\"sharpness\":3}");
        assertNotNull(batch);
        JsonObject batchObj = JsonParser.parseString(batch).getAsJsonObject();
        assertTrue(batchObj.getAsJsonArray("applied").size() >= 4);
        assertEquals(-5.0d, batchObj.getAsJsonObject("configured").get("exposure").getAsDouble(), 1.0e-6d);

        String locked = webCam_.lockExposureAndWhiteBalance(
                "{\"exposure\":-7.0,\"whiteBalance\":5200,\"gain\":0}");
        assertNotNull(locked);
        JsonObject lockedObj = JsonParser.parseString(locked).getAsJsonObject();
        assertFalse(lockedObj.get("opened").getAsBoolean());
        assertFalse(lockedObj.get("autoExposure").getAsBoolean());
        assertFalse(lockedObj.get("autoWhiteBalance").getAsBoolean());
        assertFalse(lockedObj.get("autoFocus").getAsBoolean());
        assertEquals(-7.0d, lockedObj.getAsJsonObject("locked").get("exposure").getAsDouble(), 1.0e-6d);
        assertEquals(5200.0d, lockedObj.getAsJsonObject("locked").get("whiteBalance").getAsDouble(), 1.0e-6d);

        String propsJson = webCam_.getCameraProperties();
        JsonObject propsObj = JsonParser.parseString(propsJson).getAsJsonObject();
        assertTrue(propsObj.has("configured"));
        assertTrue(propsObj.has("supported"));
        assertFalse(propsObj.has("live"));
        assertTrue(propsObj.getAsJsonArray("supported").size() >= 14);
        assertEquals(-7.0d, propsObj.getAsJsonObject("configured").get("exposure").getAsDouble(), 1.0e-6d);
    }

    @Test
    @DisplayName("native encodeMat produces valid JPG, PNG, and BMP headers")
    void nativeEncodeMatSupportsJpgPngBmp() {
        Mat img = new Mat(32, 32, opencv_core.CV_8UC3, new Scalar(40, 120, 200, 0));
        try {
            byte[] jpg = webCam_.encodeMat(img, "jpg");
            assertNotNull(jpg);
            assertTrue(jpg.length > 10);
            assertEquals((byte) 0xFF, jpg[0]);
            assertEquals((byte) 0xD8, jpg[1]);

            byte[] png = webCam_.encodeMat(img, "png");
            assertNotNull(png);
            assertTrue(png.length > 10);
            assertEquals((byte) 0x89, png[0]);
            assertEquals((byte) 0x50, png[1]);
            assertEquals((byte) 0x4E, png[2]);
            assertEquals((byte) 0x47, png[3]);

            byte[] bmp = webCam_.encodeMat(img, "bmp");
            assertNotNull(bmp);
            assertTrue(bmp.length > 10);
            assertEquals((byte) 0x42, bmp[0]);
            assertEquals((byte) 0x4D, bmp[1]);
        } finally {
            img.release();
            img.close();
        }
    }

    @Test
    @DisplayName("flush, fresh capture, burst capture, and live exposure/WB lock work with DirectVideoCaptureGrabber")
    void flushAndBurstCaptureWithFakeGrabber() throws Exception {
        class FakeDirectGrabber extends DirectVideoCaptureGrabber {
            final List<String> ops = new ArrayList<>();
            final Map<Integer, Double> liveProps = new LinkedHashMap<>();
            int flushCalls;
            int flushedTotal;
            int grabMatCalls;
            int frameSeq;

            FakeDirectGrabber() {
                super(0);
                liveProps.put(opencv_videoio.CAP_PROP_AUTO_EXPOSURE, 0.75d);
                liveProps.put(opencv_videoio.CAP_PROP_EXPOSURE, -4.0d);
                liveProps.put(opencv_videoio.CAP_PROP_AUTO_WB, 1.0d);
                liveProps.put(opencv_videoio.CAP_PROP_WB_TEMPERATURE, 4600.0d);
                liveProps.put(opencv_videoio.CAP_PROP_GAIN, 12.0d);
                liveProps.put(opencv_videoio.CAP_PROP_AUTOFOCUS, 1.0d);
                liveProps.put(opencv_videoio.CAP_PROP_FOCUS, 30.0d);
            }

            @Override
            public void start() {
            }

            @Override
            public void stop() {
            }

            @Override
            public void release() {
            }

            @Override
            String getActiveBackendName() {
                return "DSHOW";
            }

            @Override
            public String getFormat() {
                return "MJPG";
            }

            @Override
            boolean setAutoExposure(boolean enabled) {
                ops.add("autoExposure=" + enabled);
                liveProps.put(opencv_videoio.CAP_PROP_AUTO_EXPOSURE, enabled ? 0.75d : 0.25d);
                return true;
            }

            @Override
            boolean setAutoWhiteBalance(boolean enabled) {
                ops.add("autoWhiteBalance=" + enabled);
                liveProps.put(opencv_videoio.CAP_PROP_AUTO_WB, enabled ? 1.0d : 0.0d);
                return true;
            }

            @Override
            boolean setAutoFocus(boolean enabled) {
                ops.add("autoFocus=" + enabled);
                liveProps.put(opencv_videoio.CAP_PROP_AUTOFOCUS, enabled ? 1.0d : 0.0d);
                return true;
            }

            @Override
            boolean setProperty(int propId, double value) {
                ops.add("prop:" + propId + "=" + value);
                liveProps.put(propId, value);
                return true;
            }

            @Override
            double getProperty(int propId) {
                Double val = liveProps.get(propId);
                return (val != null) ? val : Double.NaN;
            }

            @Override
            int flushFrames(int count) {
                flushCalls++;
                flushedTotal += count;
                return count;
            }

            @Override
            boolean grabMat(Mat dst, int flushCount) {
                grabMatCalls++;
                flushedTotal += flushCount;
                frameSeq++;
                Mat src = new Mat(24, 32, opencv_core.CV_8UC3,
                        new Scalar(20 * frameSeq, 80, 180, 0));
                try {
                    src.copyTo(dst);
                } finally {
                    src.release();
                    src.close();
                }
                return true;
            }
        }

        FakeDirectGrabber fake = new FakeDirectGrabber();
        set("webcam_", fake);
        assertTrue(webCam_.setImageType("png"));

        assertEquals(Integer.valueOf(2), webCam_.flushFrames(2));
        assertEquals(1, fake.flushCalls);
        assertEquals(2, fake.flushedTotal);
        assertNull(webCam_.flushFrames(-1));
        assertNull(webCam_.flushFrames(999));

        String freshB64 = webCam_.captureFreshBase64(1);
        assertNotNull(freshB64);
        assertEquals(freshB64, webCam_.getResultImageBase64());
        byte[] decoded = Base64.getDecoder().decode(freshB64);
        assertEquals((byte) 0x89, decoded[0]);
        assertEquals(3, fake.flushedTotal);

        String freshUrl = webCam_.captureFreshDataUrl(1);
        assertNotNull(freshUrl);
        assertTrue(freshUrl.startsWith("data:image/png;base64,"));

        String burstJson = webCam_.captureBurst(5,
                "{\"flushPerShot\":1,\"encode\":true,\"savePrefix\":\"burst/shot_\"}");
        assertNotNull(burstJson);
        JsonObject report = JsonParser.parseString(burstJson).getAsJsonObject();
        assertEquals(5, report.get("count").getAsInt());
        assertEquals(5, report.get("captured").getAsInt());
        assertEquals(32, report.get("width").getAsInt());
        assertEquals(24, report.get("height").getAsInt());
        assertEquals("DSHOW", report.get("backend").getAsString());
        assertEquals("MJPG", report.get("fourcc").getAsString());
        JsonArray shots = report.getAsJsonArray("shots");
        assertEquals(5, shots.size());
        for (int i = 0; i < 5; i++) {
            JsonObject shot = shots.get(i).getAsJsonObject();
            assertEquals(i, shot.get("index").getAsInt());
            assertTrue(shot.get("grabMs").getAsDouble() >= 0.0d);
            assertTrue(shot.get("encodeMs").getAsDouble() >= 0.0d);
            assertTrue(shot.get("saveMs").getAsDouble() >= 0.0d);
            assertTrue(shot.get("totalMs").getAsDouble() >= 0.0d);
            assertFalse(shot.get("base64").getAsString().isEmpty());
            assertTrue(shot.get("saved").getAsBoolean());
            Path savedPath = work_.resolve("burst").resolve("shot_" + i + ".png");
            assertTrue(Files.exists(savedPath));
            assertTrue(Files.size(savedPath) > 0L);
        }

        assertNull(webCam_.captureBurst(5, "{\"savePrefix\":\"../escape_\"}"));
        assertNull(webCam_.captureBurst(0, "{}"));
        assertNull(webCam_.captureBurst(99, "{}"));

        set("isPlay_", true);
        assertNull(webCam_.flushFrames(1));
        assertNull(webCam_.captureFreshBase64(1));
        assertNull(webCam_.captureBurst(1, "{}"));
        set("isPlay_", false);

        fake.ops.clear();
        String lockedJson = webCam_.lockExposureAndWhiteBalance("{}");
        assertNotNull(lockedJson);
        JsonObject locked = JsonParser.parseString(lockedJson).getAsJsonObject();
        assertTrue(locked.get("opened").getAsBoolean());
        assertEquals(-4.0d, locked.getAsJsonObject("locked").get("exposure").getAsDouble(), 1.0e-6d);
        assertEquals(4600.0d, locked.getAsJsonObject("locked").get("whiteBalance").getAsDouble(), 1.0e-6d);
        assertEquals(12.0d, locked.getAsJsonObject("locked").get("gain").getAsDouble(), 1.0e-6d);
        assertEquals(30.0d, locked.getAsJsonObject("locked").get("focus").getAsDouble(), 1.0e-6d);

        int idxAutoExp = fake.ops.indexOf("autoExposure=false");
        int idxAutoWb = fake.ops.indexOf("autoWhiteBalance=false");
        int idxAutoFocus = fake.ops.indexOf("autoFocus=false");
        int idxExp = fake.ops.indexOf("prop:" + opencv_videoio.CAP_PROP_EXPOSURE + "=-4.0");
        int idxWb = fake.ops.indexOf("prop:" + opencv_videoio.CAP_PROP_WB_TEMPERATURE + "=4600.0");
        int idxFocus = fake.ops.indexOf("prop:" + opencv_videoio.CAP_PROP_FOCUS + "=30.0");
        assertTrue(idxAutoExp >= 0 && idxExp > idxAutoExp);
        assertTrue(idxAutoWb >= 0 && idxWb > idxAutoWb);
        assertTrue(idxAutoFocus >= 0 && idxFocus > idxAutoFocus);
    }

    @Test
    @EnabledIfSystemProperty(named = "webcam.device", matches = ".+")
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    @DisplayName("benchmark burst capture and fixed exposure/WB on -Dwebcam.device")
    void benchmarkBurstAndFixedExposureOnDevice() throws Exception {
        int deviceNumber = Integer.getInteger("webcam.device", 0);
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            assertTrue(webCam_.setBackend("DSHOW"));
        }
        assertTrue(webCam_.setFourcc("MJPG"));
        assertTrue(webCam_.setBufferSize(1));
        assertTrue(webCam_.setImageType("jpg"));
        assertEquals(Boolean.TRUE, callFx(() -> webCam_.open(deviceNumber)));
        assertTrue(webCam_.isOpened());

        String locked = webCam_.lockExposureAndWhiteBalance("{}");
        assertNotNull(locked);
        String burst = webCam_.captureBurst(5, "{\"flushPerShot\":0,\"encode\":true}");
        assertNotNull(burst);
        JsonObject report = JsonParser.parseString(burst).getAsJsonObject();
        assertEquals(5, report.get("captured").getAsInt());

        runFx(() -> webCam_.close());
        assertFalse(webCam_.isOpened());
    }

    @Test
    @DisplayName("remote origin is blocked from opening camera unless opted in")
    void remoteOriginBlockedUnlessOptedIn() throws Exception {
        WebCam detached = new WebCam();
        try {
            assertFalse(detached.isLocalOrigin());
            assertEquals(Boolean.FALSE, detached.open(UNUSABLE_DEVICE_NUMBER));
            assertNotNull(detached.lastError());
        } finally {
            runFx(detached::close);
        }
    }
}
