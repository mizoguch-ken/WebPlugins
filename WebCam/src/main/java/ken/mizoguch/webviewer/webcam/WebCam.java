package ken.mizoguch.webviewer.webcam;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebEngine;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;
import ken.mizoguch.webviewer.plugin.kit.PluginTheme;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import ken.mizoguch.webviewer.plugin.kit.ScriptNotifier;
import ken.mizoguch.webviewer.plugin.kit.ScriptValue;
import ken.mizoguch.webviewer.plugin.kit.ServiceSupport;
import netscape.javascript.JSException;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.IntPointer;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;
import org.bytedeco.javacv.Java2DFrameUtils;
import org.bytedeco.javacv.OpenCVFrameConverter;
import org.bytedeco.javacv.OpenCVFrameGrabber;
import org.bytedeco.opencv.global.opencv_core;
import org.bytedeco.opencv.global.opencv_dnn;
import org.bytedeco.opencv.global.opencv_imgcodecs;
import org.bytedeco.opencv.global.opencv_imgproc;
import org.bytedeco.opencv.global.opencv_videoio;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Scalar;
import org.bytedeco.opencv.opencv_core.Size;
import org.bytedeco.videoinput.videoInput;

/**
 * WebCam plug-in providing camera capture, preview window, OpenCV color conversion, and DNN blob extraction.
 *
 * @author mizoguch_ken
 */
public class WebCam extends ServiceSupport<Void> {

    private static final String FUNCTION_NAME = "webcam";
    public static final String PROPERTY_ALLOW_REMOTE_ORIGIN = "decotofu.webcam.allowRemoteOrigin";
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(WebCam.class);
    private static final double DEFAULT_VIEW_WIDTH = 640.0d;
    private static final double DEFAULT_VIEW_HEIGHT = 480.0d;
    private static final double MIN_STAGE_WIDTH = 320.0d;
    private static final double MIN_STAGE_HEIGHT = 260.0d;
    private static final long FX_SYNC_TIMEOUT_SECONDS = 5L;
    private static final long FPS_UPDATE_INTERVAL_NANOS = 1_000_000_000L;
    private static final int MAX_NOTIFY_FRAME_LENGTH = 8 * 1024 * 1024;
    private static final int MAX_FLUSH_FRAMES = 60;
    private static final int MAX_BURST_COUNT = 30;
    private static final int MAX_BURST_FLUSH_PER_SHOT = 10;
    private static final int MAX_BURST_DELAY_MS = 5000;
    private static final int MAX_BUFFER_SIZE = 16;
    private static final int DEFAULT_JPEG_QUALITY = 90;
    private static final Map<String, Integer> COLOR_CODES = createColorCodes();
    private static final Map<String, Integer> BACKENDS = createBackends();
    private static final Map<String, Integer> CAMERA_PROPERTIES = createCameraProperties();
    private static final Map<String, String> CAMERA_PROPERTY_ALIASES = createCameraPropertyAliases();

    /**
     * maximum time the cleanup waits a capture task which does not end
     */
    private static final int TASK_TERMINATION_MILLIS = 3000;

    private volatile WebEngine webEngine_;
    private volatile Worker.State state_;
    private final Object pageStateLock_ = new Object();
    private boolean pageWasReady_;

    /**
     * a camera the computer holds, told to the page
     */
    private record WebcamInfo(int index, String name) {
    }

    /**
     * the values which turn the image of the camera into the paper of a model
     */
    private static final class BlobInfo {

        double scalefactor;
        Size size;
        Scalar mean;
        boolean swapRB;
        boolean crop;
        int ddepth;
    }

    private volatile OpenCVFrameGrabber webcam_;

    private volatile Stage webcamStage_;
    private BorderPane webcamPane_;
    private StackPane imageContainer_;
    private final ImageView webcamImageView_;
    private final ObjectProperty<Image> imageProperty_;
    private Button playStopButton_;
    private Button snapshotButton_;
    private ToggleButton onTopToggle_;
    private ToggleButton fitToggle_;
    private Label statusBadgeLabel_;
    private Label resolutionLabel_;
    private Label fpsLabel_;

    private volatile String funcResultImage_;
    private volatile String funcResultBlob_;
    private final ScriptNotifier notifyResultBase64_ = new ScriptNotifier(
            this, () -> I18N.get(this, "webcam.notify.base64.dropped"));
    private final ScriptNotifier notifyResultDataUrl_ = new ScriptNotifier(
            this, () -> I18N.get(this, "webcam.notify.dataUrl.dropped"));

    private volatile String webcamImageType_;
    private Size webcamImageSize_;
    private volatile int webcamImageColor_;
    private volatile String webcamImageColorName_;
    private volatile double frameRate_;
    private volatile double measuredFps_;
    private volatile boolean fitToWindow_ = true;
    private volatile String backendName_ = "ANY";
    private volatile int backendCode_ = opencv_videoio.CAP_ANY;
    private volatile String fourcc_;
    private volatile Integer bufferSize_;
    private volatile int jpegQuality_ = DEFAULT_JPEG_QUALITY;
    private volatile Boolean autoExposure_;
    private volatile Boolean autoWhiteBalance_;
    private volatile Boolean autoFocus_;
    private final Map<String, Double> configuredProperties_ = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile String resultImage_;
    private volatile String resultImageBase64_;
    private volatile String resultBlob_;
    private volatile BlobInfo blobInfo_;
    private final AtomicReference<CompletableFuture<String>> snapshotRequest_ = new AtomicReference<>();

    private volatile boolean isPlay_;
    private volatile String lastError_;

    /**
     * the capture tasks which read the grabber of the camera : the device is freed only when no
     * task reads it anymore, so the grabber of a task which is running is not closed under it
     */
    private final AtomicInteger runningTasks_ = new AtomicInteger();

    private volatile boolean isUpdateWebcamView_;
    private volatile boolean isUpdateFuncResultImage_;
    private volatile boolean isUpdateFuncResultBlob_;
    private volatile String saveFilePath_;

    private final Gson gson_ = new Gson();
    private final JsApi jsApi_ = new JsApi();

    /**
     * Creates a new {@code WebCam} plug-in instance with lazy UI initialization.
     */
    public WebCam() {
        webEngine_ = null;
        state_ = Worker.State.READY;

        webcam_ = null;

        webcamImageView_ = new ImageView();
        webcamImageView_.setPreserveRatio(true);
        imageProperty_ = new SimpleObjectProperty<>();
        webcamImageView_.imageProperty().bind(imageProperty_);
        webcamImageSize_ = null;
        webcamImageColor_ = -1;
        webcamImageColorName_ = null;
        frameRate_ = 0.0;
        measuredFps_ = 0.0;
        webcamImageType_ = "bmp";

        blobInfo_ = null;
        funcResultImage_ = null;
        funcResultBlob_ = null;
        resultImage_ = null;
        resultImageBase64_ = null;
        resultBlob_ = null;

        isPlay_ = false;
        isUpdateWebcamView_ = false;
        isUpdateFuncResultImage_ = false;
        isUpdateFuncResultBlob_ = false;
        saveFilePath_ = null;
    }

    /**
     * Opens the third-party notices and license dialog for this plug-in.
     */
    public void licenses() {
        new Licenses().show(this);
    }

    /**
     * Returns the most recent plug-in error message, if any.
     *
     * @return last error message or {@code null}
     */
    public String lastError() {
        return lastError_;
    }

    /**
     * Returns a JSON snapshot describing the current camera, preview, and frame settings.
     *
     * @return JSON status object
     */
    public String status() {
        JsonObject status = new JsonObject();
        status.addProperty("opened", webcam_ != null);
        status.addProperty("playing", isPlay_);
        status.addProperty("showing", isStageShowing());
        status.addProperty("imageType", effectiveImageType());
        if (webcamImageColorName_ != null) {
            status.addProperty("imageColor", webcamImageColorName_);
        }
        Size size = webcamImageSize_;
        if (size != null) {
            JsonObject sizeObj = new JsonObject();
            sizeObj.addProperty("width", size.width());
            sizeObj.addProperty("height", size.height());
            status.add("imageSize", sizeObj);
        }
        status.addProperty("frameRate", frameRate_);
        status.addProperty("measuredFps", measuredFps_);
        status.addProperty("fitToWindow", fitToWindow_);
        status.addProperty("backend", backendName_);
        String activeBackend = getActiveBackendQuietly();
        if (activeBackend != null) {
            status.addProperty("activeBackend", activeBackend);
        }
        if (fourcc_ != null) {
            status.addProperty("fourcc", fourcc_);
        }
        String activeFourcc = getActiveFourccQuietly();
        if (activeFourcc != null) {
            status.addProperty("activeFourcc", activeFourcc);
        }
        if (bufferSize_ != null) {
            status.addProperty("bufferSize", bufferSize_);
        }
        status.addProperty("jpegQuality", jpegQuality_);
        synchronized (configuredProperties_) {
            if (!configuredProperties_.isEmpty()) {
                JsonObject propsObj = new JsonObject();
                for (Map.Entry<String, Double> entry : configuredProperties_.entrySet()) {
                    propsObj.addProperty(entry.getKey(), entry.getValue());
                }
                status.add("cameraProperties", propsObj);
            }
        }
        if (lastError_ != null) {
            status.addProperty("lastError", lastError_);
        }
        return gson_.toJson(status);
    }

    /**
     * Sets the JavaScript callback receiving captured frame byte arrays (legacy API).
     *
     * @param func global JS function name or {@code null}
     */
    public void setNotifyResultImage(String func) {
        funcResultImage_ = scriptFunction(func);
    }

    /**
     * Sets the JavaScript callback receiving Base64-encoded image strings {@code (base64, imageType)}.
     *
     * @param func global JS function name or {@code null}
     */
    public void setNotifyResultBase64(String func) {
        notifyResultBase64_.setFunction(scriptFunction(func));
    }

    /**
     * Sets the JavaScript callback receiving image Data URLs {@code (dataUrl, imageType)}.
     *
     * @param func global JS function name or {@code null}
     */
    public void setNotifyResultDataUrl(String func) {
        notifyResultDataUrl_.setFunction(scriptFunction(func));
    }

    /**
     * Sets the JavaScript callback receiving OpenCV DNN blob arrays and configures blob parameters.
     *
     * @param func global JS function name or {@code null}
     * @param blobInfo JSON configuration for {@code opencv_dnn.blobFromImage}
     */
    public void setNotifyResultBlob(String func, String blobInfo) {
        funcResultBlob_ = scriptFunction(func);

        if (blobInfo_ == null) {
            blobInfo_ = new BlobInfo();
        }
        if (blobInfo == null) {
            return;
        }

        try {
            JsonObject info = gson_.fromJson(blobInfo, JsonObject.class);
            if (info == null) {
                return;
            }
            BlobInfo prev = blobInfo_;
            BlobInfo next = new BlobInfo();
            next.scalefactor = prev.scalefactor;
            next.size = (prev.size == null) ? null : new Size(prev.size.width(), prev.size.height());
            next.mean = prev.mean;
            next.swapRB = prev.swapRB;
            next.crop = prev.crop;
            next.ddepth = prev.ddepth;

            if (info.has("scalefactor")) {
                next.scalefactor = info.getAsJsonPrimitive("scalefactor").getAsDouble();
            }

            if (info.has("size")) {
                JsonObject size = info.getAsJsonObject("size");

                if ((size.has("width")) && size.has("height")) {
                    int width = size.getAsJsonPrimitive("width").getAsInt();
                    int height = size.getAsJsonPrimitive("height").getAsInt();
                    if ((width < 0) || (height < 0) || (width > 4096) || (height > 4096)) {
                        throw new IllegalArgumentException(
                                I18N.get(this, "webcam.blobSize.incorrect", width, height));
                    }
                    next.size = new Size(width, height);
                }
            }

            if (info.has("mean")) {
                JsonArray mean = info.getAsJsonArray("mean");
                switch (mean.size()) {
                    case 1:
                        next.mean = new Scalar(mean.get(0).getAsDouble());
                        break;
                    case 2:
                        next.mean = new Scalar(mean.get(0).getAsDouble(), mean.get(1).getAsDouble());
                        break;
                    case 3:
                        next.mean = new Scalar(mean.get(0).getAsDouble(), mean.get(1).getAsDouble(),
                                mean.get(2).getAsDouble(), 0);
                        break;
                    case 4:
                        next.mean = new Scalar(mean.get(0).getAsDouble(), mean.get(1).getAsDouble(),
                                mean.get(2).getAsDouble(), mean.get(3).getAsDouble());
                        break;
                    default:
                        break;
                }
            }

            if (info.has("swapRB")) {
                next.swapRB = info.getAsJsonPrimitive("swapRB").getAsBoolean();
            }

            if (info.has("crop")) {
                next.crop = info.getAsJsonPrimitive("crop").getAsBoolean();
            }

            if (info.has("ddepth")) {
                switch (info.getAsJsonPrimitive("ddepth").getAsString()) {
                    case "CV_8U":
                        next.ddepth = opencv_core.CV_8U;
                        break;
                    case "CV_8S":
                        next.ddepth = opencv_core.CV_8S;
                        break;
                    case "CV_16U":
                        next.ddepth = opencv_core.CV_16U;
                        break;
                    case "CV_16S":
                        next.ddepth = opencv_core.CV_16S;
                        break;
                    case "CV_32S":
                        next.ddepth = opencv_core.CV_32S;
                        break;
                    case "CV_32F":
                        next.ddepth = opencv_core.CV_32F;
                        break;
                    case "CV_64F":
                        next.ddepth = opencv_core.CV_64F;
                        break;
                    case "CV_16F":
                        next.ddepth = opencv_core.CV_16F;
                        break;
                    default:
                        break;
                }
            }
            blobInfo_ = next;
        } catch (JsonSyntaxException | IllegalArgumentException | IllegalStateException
                | UnsupportedOperationException | ClassCastException | NullPointerException ex) {
            writeException(ex);
        }
    }

    /**
     * Lists detected video capture devices as a JSON array of {@code {index, name}}.
     *
     * @return JSON device array
     */
    public String getWebcams() {
        List<WebcamInfo> webcamInfos = new ArrayList<>();
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            try {
                /* the library of the camera writes the list of the devices it found in the stream of the
                virtual machine when it is not asked to keep quiet, which disturbs the reader of that stream */
                int idx = videoInput.listDevices(true);

                for (int i = 0; i < idx; i++) {
                    BytePointer deviceName = videoInput.getDeviceName(i);
                    webcamInfos.add(new WebcamInfo(i, (deviceName != null) ? deviceName.getString() : ""));
                }
            } catch (UnsatisfiedLinkError | NoClassDefFoundError ex) {
                writeException(ex);
            }
        }

        return gson_.toJson(webcamInfos);
    }

    /**
     * Returns the configured ImageIO output format suffix.
     *
     * @return image format suffix (for example {@code "bmp"} or {@code "png"})
     */
    public String getImageType() {
        return webcamImageType_;
    }

    /**
     * Sets the ImageIO output format suffix.
     *
     * @param type writer suffix name
     * @return {@code true} if supported, {@code false} if unknown, {@code null} if {@code type} is {@code null}
     */
    public Boolean setImageType(String type) {
        if (type != null) {
            type = type.trim().toLowerCase(Locale.ROOT);
            String[] suffixes = ImageIO.getWriterFileSuffixes();

            for (String suffixe : suffixes) {
                if (suffixe.equals(type)) {
                    webcamImageType_ = suffixe;
                    return true;
                }
            }
            return false;
        }
        return null;
    }

    /**
     * Returns the configured image dimensions as JSON {@code {width, height}}, or {@code null} when unset.
     *
     * @return JSON object string or {@code null}
     */
    public String getImageSize() {
        Size size = webcamImageSize_;
        if (size != null) {
            JsonObject obj = new JsonObject();
            obj.addProperty("width", size.width());
            obj.addProperty("height", size.height());
            return gson_.toJson(obj);
        }
        return null;
    }

    /**
     * Configures capture/preview dimensions.
     *
     * @param width positive width in pixels
     * @param height positive height in pixels
     */
    public void setImageSize(int width, int height) {
        if ((width <= 0) || (height <= 0)) {
            writeError(I18N.get(this, "webcam.imageSize.incorrect", width, height));
            return;
        }
        if (webcamImageSize_ == null) {
            webcamImageSize_ = new Size();
        }

        webcamImageSize_.width(width);
        webcamImageSize_.height(height);
        runFx(() -> {
            applyImageViewFitMode();
            if (imageContainer_ != null) {
                imageContainer_.setPrefSize(width, height);
            }
            if (webcamStage_ != null) {
                webcamStage_.sizeToScene();
            }
            updateStatusLabels();
        });
    }

    /**
     * Returns whether preview scaling fits the preview window size.
     *
     * @return {@code true} when image scales with window dimensions
     */
    public Boolean isFitToWindow() {
        return fitToWindow_;
    }

    /**
     * Enables or disables automatic scaling of the preview image to window dimensions.
     *
     * @param fit {@code true} to fit preview window, {@code false} for configured/native size
     */
    public void setFitToWindow(boolean fit) {
        fitToWindow_ = fit;
        runFx(() -> {
            applyImageViewFitMode();
            if (fitToggle_ != null) {
                fitToggle_.setSelected(fit);
            }
        });
    }

    /**
     * Returns the active grabber capture width, or {@code null} if no camera is open.
     *
     * @return capture width in pixels or {@code null}
     */
    public Integer getCaptureWidth() {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam != null) {
            return webcam.getImageWidth();
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Returns the active grabber capture height, or {@code null} if no camera is open.
     *
     * @return capture height in pixels or {@code null}
     */
    public Integer getCaptureHeight() {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam != null) {
            return webcam.getImageHeight();
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Sets the target capture/throttle frame rate in frames per second ({@code 0} for unthrottled).
     *
     * @param fps non-negative finite FPS value
     * @return {@code true} if valid and stored
     */
    public Boolean setFrameRate(Double fps) {
        if ((fps == null) || !Double.isFinite(fps) || (fps < 0.0)) {
            writeError(I18N.get(this, "webcam.frameRate.incorrect", fps));
            return false;
        }
        frameRate_ = fps;
        return true;
    }

    /**
     * Returns the target capture frame rate.
     *
     * @return target FPS ({@code 0.0} when unthrottled)
     */
    public Double getFrameRate() {
        return frameRate_;
    }

    /**
     * Returns the active OpenCV {@code cvtColor} code, or {@code -1} when none is applied.
     *
     * @return color conversion constant or {@code -1}
     */
    public int getImageColor() {
        return webcamImageColor_;
    }

    /**
     * Sets the OpenCV {@code cvtColor} conversion by constant name, or resets on {@code null}/empty/{@code "NONE"}.
     *
     * @param color OpenCV color conversion constant name
     */
    public void setImageColor(String color) {
        if ((color == null) || color.trim().isEmpty() || "NONE".equalsIgnoreCase(color.trim())) {
            webcamImageColor_ = -1;
            webcamImageColorName_ = null;
            return;
        }
        Integer code = COLOR_CODES.get(color);
        if (code == null) {
            writeError(I18N.get(this, "webcam.color.incorrect", color));
            return;
        }
        webcamImageColor_ = code;
        webcamImageColorName_ = color;
    }

    /**
     * Returns the active color conversion constant name, or {@code null} when unset.
     *
     * @return color conversion name or {@code null}
     */
    public String getImageColorName() {
        return webcamImageColorName_;
    }

    /**
     * Returns all supported OpenCV color conversion constant names as a JSON array.
     *
     * @return JSON array of supported color names
     */
    public String getSupportedImageColors() {
        return gson_.toJson(COLOR_CODES.keySet());
    }

    /**
     * Returns the configured OpenCV VideoIO backend name (for example {@code "ANY"}, {@code "DSHOW"},
     * {@code "MSMF"}, or {@code "V4L2"}).
     *
     * @return configured backend name
     */
    public String getBackend() {
        return backendName_;
    }

    /**
     * Sets the OpenCV VideoIO capture backend used on subsequent {@link #open(int)} calls.
     *
     * @param backend backend name ({@code "ANY"}, {@code "DSHOW"}, {@code "MSMF"}, {@code "V4L2"}), or {@code null}/empty for {@code "ANY"}
     * @return {@code true} if valid and stored
     */
    public Boolean setBackend(String backend) {
        if ((backend == null) || backend.trim().isEmpty()) {
            backendName_ = "ANY";
            backendCode_ = opencv_videoio.CAP_ANY;
            return true;
        }
        String norm = backend.trim().toUpperCase(Locale.ROOT);
        Integer code = BACKENDS.get(norm);
        if (code == null) {
            writeError(I18N.get(this, "webcam.backend.incorrect", backend));
            return false;
        }
        backendName_ = norm;
        backendCode_ = code;
        return true;
    }

    /**
     * Returns the active OpenCV backend name of the opened device, or {@code null} if closed.
     *
     * @return active backend name or {@code null}
     */
    public String getActiveBackend() {
        if (webcam_ == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        return getActiveBackendQuietly();
    }

    /**
     * Returns the configured FourCC pixel format string (for example {@code "MJPG"}), or {@code null} if unset.
     *
     * @return 4-character FourCC string or {@code null}
     */
    public String getFourcc() {
        return fourcc_;
    }

    /**
     * Sets the FourCC capture format (for example {@code "MJPG"} or {@code "YUY2"}), or clears on
     * {@code null}/empty/{@code "NONE"}.
     *
     * @param fourcc 4-character ASCII FourCC code or {@code null}/empty/{@code "NONE"}
     * @return {@code true} if valid and stored
     */
    public Boolean setFourcc(String fourcc) {
        if ((fourcc == null) || fourcc.trim().isEmpty() || "NONE".equalsIgnoreCase(fourcc.trim())) {
            fourcc_ = null;
            return true;
        }
        String trimmed = fourcc.trim().toUpperCase(Locale.ROOT);
        if (!isValidFourcc(trimmed)) {
            writeError(I18N.get(this, "webcam.fourcc.incorrect", fourcc));
            return false;
        }
        fourcc_ = trimmed;
        return true;
    }

    /**
     * Returns the active FourCC reported by the opened camera device, or {@code null} if closed.
     *
     * @return active FourCC string or {@code null}
     */
    public String getActiveFourcc() {
        if (webcam_ == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        return getActiveFourccQuietly();
    }

    /**
     * Returns the configured driver buffer size ({@code CAP_PROP_BUFFERSIZE}), or {@code null} when unset.
     *
     * @return configured buffer size or {@code null}
     */
    public Integer getBufferSize() {
        return bufferSize_;
    }

    /**
     * Sets the camera driver frame buffer size ({@code 1..16}), or clears on {@code null}/{@code 0}.
     * Applies immediately if a camera is currently open.
     *
     * @param size buffer size in {@code 1..16}, or {@code null}/{@code 0} to reset
     * @return {@code true} if valid (and accepted by the driver when open)
     */
    public Boolean setBufferSize(Integer size) {
        if ((size == null) || (size == 0)) {
            bufferSize_ = null;
            configuredProperties_.remove("bufferSize");
            return true;
        }
        if ((size < 1) || (size > MAX_BUFFER_SIZE)) {
            writeError(I18N.get(this, "webcam.bufferSize.incorrect", size));
            return false;
        }
        bufferSize_ = size;
        configuredProperties_.put("bufferSize", size.doubleValue());
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.setProperty(opencv_videoio.CAP_PROP_BUFFERSIZE, size.doubleValue());
        } else if (webcam != null) {
            webcam.setOption(opencv_videoio.CAP_PROP_BUFFERSIZE, size.doubleValue());
        }
        return true;
    }

    /**
     * Returns the JPEG encoding quality in {@code 1..100}.
     *
     * @return JPEG quality
     */
    public Integer getJpegQuality() {
        return jpegQuality_;
    }

    /**
     * Sets the JPEG encoding quality in {@code 1..100} used by native OpenCV encoding.
     *
     * @param quality quality value in {@code 1..100}
     * @return {@code true} if valid and stored
     */
    public Boolean setJpegQuality(int quality) {
        if ((quality < 1) || (quality > 100)) {
            writeError(I18N.get(this, "webcam.jpegQuality.incorrect", quality));
            return false;
        }
        jpegQuality_ = quality;
        return true;
    }

    /**
     * Enables or disables automatic exposure, adapting to backend-specific UVC conventions.
     *
     * @param enabled {@code true} for auto exposure, {@code false} for manual exposure
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setAutoExposure(boolean enabled) {
        autoExposure_ = enabled;
        configuredProperties_.put("autoExposure", enabled ? 1.0d : 0.0d);
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.setAutoExposure(enabled);
        } else if (webcam != null) {
            webcam.setOption(opencv_videoio.CAP_PROP_AUTO_EXPOSURE, enabled ? 1.0d : 0.0d);
        }
        return true;
    }

    /**
     * Sets manual exposure ({@code CAP_PROP_EXPOSURE}).
     *
     * @param value finite backend-specific exposure value (e.g. negative log2 seconds on DirectShow)
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setExposure(double value) {
        return setCameraProperty("exposure", value);
    }

    /**
     * Reads current live exposure ({@code CAP_PROP_EXPOSURE}), or {@code null} if closed or unavailable.
     *
     * @return exposure value or {@code null}
     */
    public Double getExposure() {
        return getCameraProperty("exposure");
    }

    /**
     * Enables or disables automatic white balance ({@code CAP_PROP_AUTO_WB}).
     *
     * @param enabled {@code true} for auto WB, {@code false} for manual WB
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setAutoWhiteBalance(boolean enabled) {
        autoWhiteBalance_ = enabled;
        configuredProperties_.put("autoWhiteBalance", enabled ? 1.0d : 0.0d);
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.setAutoWhiteBalance(enabled);
        } else if (webcam != null) {
            webcam.setOption(opencv_videoio.CAP_PROP_AUTO_WB, enabled ? 1.0d : 0.0d);
        }
        return true;
    }

    /**
     * Sets manual white-balance color temperature in Kelvin ({@code CAP_PROP_WB_TEMPERATURE}).
     *
     * @param kelvin finite color temperature
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setWhiteBalance(double kelvin) {
        return setCameraProperty("whiteBalance", kelvin);
    }

    /**
     * Reads current live white-balance temperature ({@code CAP_PROP_WB_TEMPERATURE}), or {@code null}.
     *
     * @return white-balance temperature or {@code null}
     */
    public Double getWhiteBalance() {
        return getCameraProperty("whiteBalance");
    }

    /**
     * Sets camera gain ({@code CAP_PROP_GAIN}).
     *
     * @param value finite gain value
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setGain(double value) {
        return setCameraProperty("gain", value);
    }

    /**
     * Reads current live camera gain ({@code CAP_PROP_GAIN}), or {@code null}.
     *
     * @return gain value or {@code null}
     */
    public Double getGain() {
        return getCameraProperty("gain");
    }

    /**
     * Enables or disables autofocus ({@code CAP_PROP_AUTOFOCUS}).
     *
     * @param enabled {@code true} for autofocus, {@code false} for manual focus
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setAutoFocus(boolean enabled) {
        autoFocus_ = enabled;
        configuredProperties_.put("autoFocus", enabled ? 1.0d : 0.0d);
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.setAutoFocus(enabled);
        } else if (webcam != null) {
            webcam.setOption(opencv_videoio.CAP_PROP_AUTOFOCUS, enabled ? 1.0d : 0.0d);
        }
        return true;
    }

    /**
     * Sets manual focus position ({@code CAP_PROP_FOCUS}).
     *
     * @param value finite focus value
     * @return {@code true} when queued pre-open or accepted by the open camera
     */
    public Boolean setFocus(double value) {
        return setCameraProperty("focus", value);
    }

    /**
     * Reads current live focus position ({@code CAP_PROP_FOCUS}), or {@code null}.
     *
     * @return focus value or {@code null}
     */
    public Double getFocus() {
        return getCameraProperty("focus");
    }

    /**
     * Sets a named OpenCV camera property (queued if closed, applied immediately if open).
     *
     * @param name property name (see {@link #CAMERA_PROPERTIES})
     * @param value finite numeric value
     * @return {@code true} if valid (and accepted by the driver when open)
     */
    public Boolean setCameraProperty(String name, double value) {
        String canonical = canonicalPropertyName(name);
        if (canonical == null) {
            writeError(I18N.get(this, "webcam.property.incorrect", name));
            return false;
        }
        if (!Double.isFinite(value)) {
            writeError(I18N.get(this, "webcam.propertyValue.incorrect", canonical, value));
            return false;
        }
        if ("bufferSize".equals(canonical)) {
            int rounded = (int) Math.round(value);
            if ((rounded < 1) || (rounded > MAX_BUFFER_SIZE)) {
                writeError(I18N.get(this, "webcam.bufferSize.incorrect", rounded));
                return false;
            }
            return setBufferSize(rounded);
        }
        if ("autoExposure".equals(canonical)) {
            autoExposure_ = null;
        } else if ("autoWhiteBalance".equals(canonical)) {
            autoWhiteBalance_ = null;
        } else if ("autoFocus".equals(canonical)) {
            autoFocus_ = null;
        }
        configuredProperties_.put(canonical, value);
        int propId = CAMERA_PROPERTIES.get(canonical);
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.setProperty(propId, value);
        } else if (webcam != null) {
            webcam.setOption(propId, value);
        }
        return true;
    }

    /**
     * Reads a live OpenCV camera property from the opened device, or {@code null} if closed/unavailable.
     *
     * @param name property name
     * @return live numeric value or {@code null}
     */
    public Double getCameraProperty(String name) {
        String canonical = canonicalPropertyName(name);
        if (canonical == null) {
            writeError(I18N.get(this, "webcam.property.incorrect", name));
            return null;
        }
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        int propId = CAMERA_PROPERTIES.get(canonical);
        return readLivePropertyQuietly(webcam, propId);
    }

    /**
     * Returns configured, live (when open), and supported camera property metadata as JSON.
     *
     * @return JSON string describing camera properties
     */
    public String getCameraProperties() {
        JsonObject root = new JsonObject();
        root.add("configured", buildConfiguredPropertiesJson());
        JsonObject live = buildLivePropertiesJson(webcam_);
        if (live != null) {
            root.add("live", live);
        }
        JsonArray supported = new JsonArray();
        for (String key : CAMERA_PROPERTIES.keySet()) {
            supported.add(key);
        }
        root.add("supported", supported);
        return gson_.toJson(root);
    }

    /**
     * Applies a JSON object of camera properties, applying auto-mode flags before manual values.
     *
     * @param propertiesJson JSON map of property names to booleans or finite numbers
     * @return JSON summary {@code {applied, failed, configured, live}}, or {@code null} on error
     */
    public String setCameraProperties(String propertiesJson) {
        if ((propertiesJson == null) || propertiesJson.trim().isEmpty()) {
            writeError(I18N.get(this, "webcam.property.incorrect", propertiesJson));
            return null;
        }
        JsonObject obj;
        try {
            JsonElement parsed = JsonParser.parseString(propertiesJson);
            if ((parsed == null) || !parsed.isJsonObject()) {
                writeError(I18N.get(this, "webcam.property.incorrect", propertiesJson));
                return null;
            }
            obj = parsed.getAsJsonObject();
        } catch (JsonSyntaxException ex) {
            writeException(ex);
            return null;
        }

        Map<String, Object> autoUpdates = new LinkedHashMap<>();
        Map<String, Double> manualUpdates = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String canonical = canonicalPropertyName(entry.getKey());
            if (canonical == null) {
                writeError(I18N.get(this, "webcam.property.incorrect", entry.getKey()));
                return null;
            }
            JsonElement val = entry.getValue();
            if ((val == null) || !val.isJsonPrimitive()) {
                writeError(I18N.get(this, "webcam.propertyValue.incorrect", canonical, val));
                return null;
            }
            JsonPrimitive prim = val.getAsJsonPrimitive();
            if (prim.isBoolean()) {
                if (!"autoExposure".equals(canonical)
                        && !"autoWhiteBalance".equals(canonical)
                        && !"autoFocus".equals(canonical)) {
                    writeError(I18N.get(this, "webcam.propertyValue.incorrect", canonical, prim));
                    return null;
                }
                autoUpdates.put(canonical, prim.getAsBoolean());
            } else if (prim.isNumber()) {
                double num = prim.getAsDouble();
                if (!Double.isFinite(num)) {
                    writeError(I18N.get(this, "webcam.propertyValue.incorrect", canonical, prim));
                    return null;
                }
                if ("bufferSize".equals(canonical)) {
                    int rounded = (int) Math.round(num);
                    if ((rounded < 1) || (rounded > MAX_BUFFER_SIZE)) {
                        writeError(I18N.get(this, "webcam.bufferSize.incorrect", rounded));
                        return null;
                    }
                }
                if ("autoExposure".equals(canonical)
                        || "autoWhiteBalance".equals(canonical)
                        || "autoFocus".equals(canonical)) {
                    autoUpdates.put(canonical, num);
                } else {
                    manualUpdates.put(canonical, num);
                }
            } else {
                writeError(I18N.get(this, "webcam.propertyValue.incorrect", canonical, prim));
                return null;
            }
        }

        JsonArray applied = new JsonArray();
        JsonArray failed = new JsonArray();

        for (Map.Entry<String, Object> entry : autoUpdates.entrySet()) {
            String name = entry.getKey();
            Object v = entry.getValue();
            boolean ok;
            if (v instanceof Boolean b) {
                ok = switch (name) {
                    case "autoExposure" -> Boolean.TRUE.equals(setAutoExposure(b));
                    case "autoWhiteBalance" -> Boolean.TRUE.equals(setAutoWhiteBalance(b));
                    case "autoFocus" -> Boolean.TRUE.equals(setAutoFocus(b));
                    default -> false;
                };
            } else {
                ok = Boolean.TRUE.equals(setCameraProperty(name, ((Double) v).doubleValue()));
            }
            if (ok) {
                applied.add(name);
            } else {
                failed.add(name);
            }
        }

        for (Map.Entry<String, Double> entry : manualUpdates.entrySet()) {
            String name = entry.getKey();
            boolean ok = Boolean.TRUE.equals(setCameraProperty(name, entry.getValue()));
            if (ok) {
                applied.add(name);
            } else {
                failed.add(name);
            }
        }

        JsonObject result = new JsonObject();
        result.add("applied", applied);
        result.add("failed", failed);
        result.add("configured", buildConfiguredPropertiesJson());
        JsonObject live = buildLivePropertiesJson(webcam_);
        if (live != null) {
            result.add("live", live);
        }
        return gson_.toJson(result);
    }

    /**
     * Disables auto-exposure, auto-white-balance, and optionally autofocus, preserving current live
     * values for any omitted manual parameters or applying explicit values from {@code optionsJson}.
     *
     * @param optionsJson optional JSON object with {@code exposure}, {@code whiteBalance}, {@code gain}, {@code focus}, {@code lockFocus}
     * @return JSON summary of locked and live values, or {@code null} on invalid JSON/values
     */
    public String lockExposureAndWhiteBalance(String optionsJson) {
        Double exposure = null;
        Double whiteBalance = null;
        Double gain = null;
        Double focus = null;
        boolean lockFocus = true;

        if ((optionsJson != null) && !optionsJson.trim().isEmpty()) {
            JsonObject opts;
            try {
                JsonElement parsed = JsonParser.parseString(optionsJson);
                if ((parsed == null) || !parsed.isJsonObject()) {
                    writeError(I18N.get(this, "webcam.property.incorrect", optionsJson));
                    return null;
                }
                opts = parsed.getAsJsonObject();
            } catch (JsonSyntaxException ex) {
                writeException(ex);
                return null;
            }
            try {
                exposure = readFiniteOptionalDouble(opts, "exposure");
                whiteBalance = readFiniteOptionalDouble(opts, "whiteBalance");
                gain = readFiniteOptionalDouble(opts, "gain");
                focus = readFiniteOptionalDouble(opts, "focus");
                if (opts.has("lockFocus") && !opts.get("lockFocus").isJsonNull()) {
                    JsonElement lf = opts.get("lockFocus");
                    if (!lf.isJsonPrimitive() || !lf.getAsJsonPrimitive().isBoolean()) {
                        writeError(I18N.get(this, "webcam.propertyValue.incorrect", "lockFocus", lf));
                        return null;
                    }
                    lockFocus = lf.getAsBoolean();
                }
            } catch (IllegalArgumentException ex) {
                writeError(ex.getMessage());
                return null;
            }
        }

        OpenCVFrameGrabber webcam = webcam_;
        if (webcam != null) {
            if (exposure == null) {
                exposure = readLivePropertyQuietly(webcam, opencv_videoio.CAP_PROP_EXPOSURE);
            }
            if (whiteBalance == null) {
                whiteBalance = readLivePropertyQuietly(webcam, opencv_videoio.CAP_PROP_WB_TEMPERATURE);
            }
            if (gain == null) {
                gain = readLivePropertyQuietly(webcam, opencv_videoio.CAP_PROP_GAIN);
            }
            if (lockFocus && (focus == null)) {
                focus = readLivePropertyQuietly(webcam, opencv_videoio.CAP_PROP_FOCUS);
            }
        }

        boolean autoExposureSet = Boolean.TRUE.equals(setAutoExposure(false));
        boolean autoWbSet = Boolean.TRUE.equals(setAutoWhiteBalance(false));
        boolean autoFocusSet = !lockFocus || Boolean.TRUE.equals(setAutoFocus(false));

        JsonObject locked = new JsonObject();
        if (exposure != null) {
            setExposure(exposure);
            locked.addProperty("exposure", exposure);
        }
        if (whiteBalance != null) {
            setWhiteBalance(whiteBalance);
            locked.addProperty("whiteBalance", whiteBalance);
        }
        if (gain != null) {
            setGain(gain);
            locked.addProperty("gain", gain);
        }
        if (lockFocus && (focus != null)) {
            setFocus(focus);
            locked.addProperty("focus", focus);
        }

        JsonObject result = new JsonObject();
        result.addProperty("opened", webcam != null);
        result.addProperty("autoExposure", false);
        result.addProperty("autoWhiteBalance", false);
        if (lockFocus) {
            result.addProperty("autoFocus", false);
        } else if (autoFocus_ != null) {
            result.addProperty("autoFocus", autoFocus_);
        }
        result.addProperty("autoExposureApplied", autoExposureSet);
        result.addProperty("autoWhiteBalanceApplied", autoWbSet);
        result.addProperty("autoFocusApplied", autoFocusSet);
        result.add("locked", locked);
        JsonObject live = buildLivePropertiesJson(webcam);
        if (live != null) {
            result.add("live", live);
        }
        return gson_.toJson(result);
    }

    /**
     * Returns whether a camera device is currently open.
     *
     * @return {@code true} if open
     */
    public Boolean isOpened() {
        return (webcam_ != null);
    }

    /**
     * Opens the specified camera device.
     *
     * @param deviceNumber zero-based camera index
     * @return {@code true} on success, {@code false} if already open
     * @throws FrameGrabber.Exception if opening the device fails
     */
    private boolean requireLocalOrigin() {
        if (isLocalOrigin() || Boolean.getBoolean(PROPERTY_ALLOW_REMOTE_ORIGIN)) {
            return true;
        }
        writeError(I18N.get(this, "webcam.origin.remoteBlocked"));
        return false;
    }

    public Boolean open(int deviceNumber) throws FrameGrabber.Exception {
        if (!requireLocalOrigin()) {
            return false;
        }
        if (webcam_ == null) {
            Map<Integer, Double> initialProps = new LinkedHashMap<>();
            synchronized (configuredProperties_) {
                for (Map.Entry<String, Double> entry : configuredProperties_.entrySet()) {
                    String name = entry.getKey();
                    if ("autoExposure".equals(name) && (autoExposure_ != null)) {
                        continue;
                    }
                    if ("autoWhiteBalance".equals(name) && (autoWhiteBalance_ != null)) {
                        continue;
                    }
                    if ("autoFocus".equals(name) && (autoFocus_ != null)) {
                        continue;
                    }
                    Integer propId = CAMERA_PROPERTIES.get(name);
                    if (propId != null) {
                        initialProps.put(propId, entry.getValue());
                    }
                }
            }
            webcam_ = new DirectVideoCaptureGrabber(
                    deviceNumber,
                    backendCode_,
                    fourcc_,
                    bufferSize_,
                    initialProps,
                    autoExposure_,
                    autoWhiteBalance_,
                    autoFocus_);
            Size configuredSize = webcamImageSize_;
            if ((configuredSize != null) && (configuredSize.width() > 0) && (configuredSize.height() > 0)) {
                webcam_.setImageWidth(configuredSize.width());
                webcam_.setImageHeight(configuredSize.height());
            }
            double fps = frameRate_;
            if (fps > 0.0) {
                webcam_.setFrameRate(fps);
            }
            try {
                webcam_.start();
            } catch (FrameGrabber.Exception ex) {
                // the grabber of a device which can not be used is released and forgotten : the
                // next open() is not refused with the already open message
                try {
                    webcam_.close();
                } catch (FrameGrabber.Exception closeEx) {
                    writeException(closeEx);
                }
                webcam_ = null;
                lastError_ = (ex.getMessage() != null && !ex.getMessage().isEmpty()) ? ex.getMessage() : ex.toString();
                throw ex;
            }

            if ((webcamImageSize_ == null) || (webcamImageSize_.width() <= 0)
                    || (webcamImageSize_.height() <= 0)) {
                int width = webcam_.getImageWidth();
                int height = webcam_.getImageHeight();
                if ((width > 0) && (height > 0)) {
                    setImageSize(width, height);
                }
            }

            isPlay_ = false;
            lastError_ = null;
            updateUiControls();
            return true;
        } else {
            writeError(I18N.get(this, "webcam.alreadyOpen"));
        }
        return false;
    }

    /**
     * Returns whether continuous capture is currently active.
     *
     * @return {@code true} if playing
     */
    public Boolean isPlaying() {
        if (webcam_ != null) {
            return isPlay_;
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Starts continuous camera capture.
     *
     * @return {@code true} on success, {@code false} if no camera is open
     */
    public Boolean play() {
        if (webcam_ != null) {
            if (!this.isRunning() && (runningTasks_.get() > 0) && !awaitTermination(500)) {
                writeError(I18N.get(this, "webcam.stillRunning"));
                return false;
            }
            isPlay_ = true;
            isUpdateWebcamView_ = false;
            isUpdateFuncResultImage_ = false;
            isUpdateFuncResultBlob_ = false;
            lastError_ = null;
            if (!this.isRunning()) {
                this.reset();
                this.start();
            }
            updateUiControls();
            return true;
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Stops continuous camera capture while keeping the device open.
     *
     * @return {@code true} if the underlying service task was cancelled
     */
    public Boolean stop() {
        isPlay_ = false;
        measuredFps_ = 0.0;
        cancelSnapshotRequest();
        boolean cancelled = this.cancel();
        updateUiControls();
        return cancelled;
    }

    /**
     * Captures and saves the current frame to a sandbox-validated path.
     *
     * @param path relative or allowed destination path
     * @return {@code true} when saved/scheduled, {@code false} on invalid path/error, {@code null} if not open
     * @throws FrameGrabber.Exception if single-frame capture fails
     */
    public Boolean save(String path) throws FrameGrabber.Exception {
        if (webcam_ != null) {
            Path file = SandboxPath.resolve(webPath(), path);
            if ((file == null) || Files.isDirectory(file)) {
                writeError(I18N.get(this, "webcam.path.incorrect", path));
                return false;
            }
            if (isPlay_) {
                if (saveFilePath_ == null) {
                    saveFilePath_ = file.toString();
                    return true;
                }
                return false;
            } else {
                return grabAndWriteFile(file);
            }
        }
        return null;
    }

    private boolean grabAndWriteFile(Path file) throws FrameGrabber.Exception {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            return false;
        }
        Frame frame = webcam.grab();
        if ((frame == null) || (frame.image == null)) {
            return false;
        }
        try (OpenCVFrameConverter.ToMat openCVFrameConverter = new OpenCVFrameConverter.ToMat()) {
            Mat matImage = openCVFrameConverter.convert(frame);
            if (matImage == null) {
                return false;
            }
            try {
                if (webcamImageColor_ >= 0) {
                    opencv_imgproc.cvtColor(matImage, matImage, webcamImageColor_);
                }
                return opencv_imgcodecs.imwrite(file.toString(), matImage);
            } finally {
                matImage.release();
            }
        }
    }

    /**
     * Captures one frame encoded in Base64 using {@link #getImageType()}.
     *
     * @return Base64-encoded image string, or {@code null}
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public String captureBase64() throws FrameGrabber.Exception {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        if (isPlay_) {
            CompletableFuture<String> active = snapshotRequest_.get();
            if (active == null) {
                CompletableFuture<String> created = new CompletableFuture<>();
                if (snapshotRequest_.compareAndSet(null, created)) {
                    active = created;
                } else {
                    active = snapshotRequest_.get();
                    if (active == null) {
                        active = created;
                        snapshotRequest_.compareAndSet(null, active);
                    }
                }
            }
            try {
                return active.get(1000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                snapshotRequest_.compareAndSet(active, null);
                return null;
            } catch (ExecutionException | TimeoutException ex) {
                snapshotRequest_.compareAndSet(active, null);
                return null;
            }
        }
        Frame frame = webcam.grab();
        if ((frame == null) || (frame.image == null)) {
            return null;
        }
        try (OpenCVFrameConverter.ToMat openCVFrameConverter = new OpenCVFrameConverter.ToMat()) {
            Mat matImage = openCVFrameConverter.convert(frame);
            if (matImage == null) {
                return null;
            }
            try {
                if (webcamImageColor_ >= 0) {
                    opencv_imgproc.cvtColor(matImage, matImage, webcamImageColor_);
                }
                byte[] encoded = encodeMat(matImage, effectiveImageType());
                if ((encoded == null) || (encoded.length == 0)) {
                    return null;
                }
                String base64 = Base64.getEncoder().encodeToString(encoded);
                resultImageBase64_ = base64;
                return base64;
            } finally {
                matImage.release();
            }
        }
    }

    /**
     * Captures one frame encoded as a Data URL ({@code data:image/...;base64,...}).
     *
     * @return Data URL string, or {@code null}
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public String captureDataUrl() throws FrameGrabber.Exception {
        String base64 = captureBase64();
        if (base64 == null) {
            return null;
        }
        return toDataUrl(effectiveImageType(), base64);
    }

    /**
     * Discards {@code count} buffered frames via lightweight {@code grab()} without decoding.
     * Requires the camera to be open and continuous {@code play()} to be stopped.
     *
     * @param count number of frames to flush ({@code 0..60})
     * @return number of frames flushed, or {@code null} on error/invalid state
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public Integer flushFrames(int count) throws FrameGrabber.Exception {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        if (isPlay_) {
            writeError(I18N.get(this, "webcam.stopRequired"));
            return null;
        }
        if ((count < 0) || (count > MAX_FLUSH_FRAMES)) {
            writeError(I18N.get(this, "webcam.flushCount.incorrect", count));
            return null;
        }
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.flushFrames(count);
        }
        int flushed = 0;
        for (int i = 0; i < count; i++) {
            if (webcam.grab() != null) {
                flushed++;
            }
        }
        return flushed;
    }

    /**
     * Flushes {@code flushCount} buffered frames and captures one fresh frame encoded in Base64.
     * Requires continuous {@code play()} to be stopped.
     *
     * @param flushCount number of stale frames to discard before reading ({@code 0..60})
     * @return Base64-encoded image string, or {@code null}
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public String captureFreshBase64(int flushCount) throws FrameGrabber.Exception {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        if (isPlay_) {
            writeError(I18N.get(this, "webcam.stopRequired"));
            return null;
        }
        if ((flushCount < 0) || (flushCount > MAX_FLUSH_FRAMES)) {
            writeError(I18N.get(this, "webcam.flushCount.incorrect", flushCount));
            return null;
        }
        Mat mat = new Mat();
        try {
            if (!grabMatFromGrabber(webcam, mat, flushCount)) {
                return null;
            }
            if (webcamImageColor_ >= 0) {
                opencv_imgproc.cvtColor(mat, mat, webcamImageColor_);
            }
            byte[] encoded = encodeMat(mat, effectiveImageType());
            if ((encoded == null) || (encoded.length == 0)) {
                return null;
            }
            String base64 = Base64.getEncoder().encodeToString(encoded);
            resultImageBase64_ = base64;
            return base64;
        } finally {
            mat.release();
            mat.close();
        }
    }

    /**
     * Flushes {@code flushCount} buffered frames and captures one fresh frame encoded as a Data URL.
     *
     * @param flushCount number of stale frames to discard before reading ({@code 0..60})
     * @return Data URL string, or {@code null}
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public String captureFreshDataUrl(int flushCount) throws FrameGrabber.Exception {
        String base64 = captureFreshBase64(flushCount);
        if (base64 == null) {
            return null;
        }
        return toDataUrl(effectiveImageType(), base64);
    }

    /**
     * Captures a high-speed burst of {@code count} frames (such as multi-lighting inspection shots)
     * in Java without intermediate JavaFX/ImageIO overhead and returns per-shot timing metrics.
     *
     * @param count number of shots in {@code 1..30}
     * @param optionsJson optional JSON {@code {flushPerShot, delayMs, encode, savePrefix}}
     * @return JSON burst report, or {@code null} on validation/state error
     * @throws FrameGrabber.Exception if grabbing fails
     */
    public String captureBurst(int count, String optionsJson) throws FrameGrabber.Exception {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return null;
        }
        if (isPlay_) {
            writeError(I18N.get(this, "webcam.stopRequired"));
            return null;
        }
        if ((count < 1) || (count > MAX_BURST_COUNT)) {
            writeError(I18N.get(this, "webcam.burstCount.incorrect", count));
            return null;
        }

        int flushPerShot = 0;
        int delayMs = 0;
        boolean encode = false;
        String savePrefix = null;

        if ((optionsJson != null) && !optionsJson.trim().isEmpty()) {
            JsonObject opts;
            try {
                JsonElement parsed = JsonParser.parseString(optionsJson);
                if ((parsed == null) || !parsed.isJsonObject()) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "options", optionsJson));
                    return null;
                }
                opts = parsed.getAsJsonObject();
            } catch (JsonSyntaxException ex) {
                writeException(ex);
                return null;
            }
            if (opts.has("flushPerShot") && !opts.get("flushPerShot").isJsonNull()) {
                JsonElement el = opts.get("flushPerShot");
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "flushPerShot", el));
                    return null;
                }
                flushPerShot = el.getAsInt();
                if ((flushPerShot < 0) || (flushPerShot > MAX_BURST_FLUSH_PER_SHOT)) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "flushPerShot", flushPerShot));
                    return null;
                }
            }
            if (opts.has("delayMs") && !opts.get("delayMs").isJsonNull()) {
                JsonElement el = opts.get("delayMs");
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "delayMs", el));
                    return null;
                }
                delayMs = el.getAsInt();
                if ((delayMs < 0) || (delayMs > MAX_BURST_DELAY_MS)) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "delayMs", delayMs));
                    return null;
                }
            }
            if (opts.has("encode") && !opts.get("encode").isJsonNull()) {
                JsonElement el = opts.get("encode");
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "encode", el));
                    return null;
                }
                encode = el.getAsBoolean();
            }
            if (opts.has("savePrefix") && !opts.get("savePrefix").isJsonNull()) {
                JsonElement el = opts.get("savePrefix");
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                    writeError(I18N.get(this, "webcam.burstOption.incorrect", "savePrefix", el));
                    return null;
                }
                String rawPrefix = el.getAsString();
                if (!rawPrefix.trim().isEmpty()) {
                    savePrefix = rawPrefix;
                }
            }
        }

        String imageType = effectiveImageType();
        List<Path> saveTargets = null;
        if (savePrefix != null) {
            saveTargets = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String candidate = savePrefix + i + "." + imageType;
                Path resolved = SandboxPath.resolve(webPath(), candidate);
                if ((resolved == null) || Files.isDirectory(resolved)) {
                    writeError(I18N.get(this, "webcam.path.incorrect", candidate));
                    return null;
                }
                saveTargets.add(resolved);
            }
            for (Path target : saveTargets) {
                Path parent = target.getParent();
                if (parent != null) {
                    try {
                        Files.createDirectories(parent);
                    } catch (IOException ex) {
                        writeException(ex);
                        return null;
                    }
                }
            }
        }

        JsonArray shots = new JsonArray();
        int captured = 0;
        int lastWidth = 0;
        int lastHeight = 0;
        long burstStartNanos = System.nanoTime();
        Mat mat = new Mat();
        try {
            for (int i = 0; i < count; i++) {
                if ((i > 0) && (delayMs > 0)) {
                    try {
                        TimeUnit.MILLISECONDS.sleep(delayMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                long shotStartNanos = System.nanoTime();
                long grabStartNanos = shotStartNanos;
                boolean ok = grabMatFromGrabber(webcam, mat, flushPerShot);
                long grabEndNanos = System.nanoTime();
                if (!ok) {
                    break;
                }
                if (webcamImageColor_ >= 0) {
                    opencv_imgproc.cvtColor(mat, mat, webcamImageColor_);
                }
                lastWidth = mat.cols();
                lastHeight = mat.rows();
                captured++;

                JsonObject shotObj = new JsonObject();
                shotObj.addProperty("index", i);
                shotObj.addProperty("grabMs", nanosToMillis(grabEndNanos - grabStartNanos));

                long encodeEndNanos = grabEndNanos;
                if (encode) {
                    byte[] encoded = encodeMat(mat, imageType);
                    encodeEndNanos = System.nanoTime();
                    shotObj.addProperty("encodeMs", nanosToMillis(encodeEndNanos - grabEndNanos));
                    if ((encoded != null) && (encoded.length > 0)) {
                        String base64 = Base64.getEncoder().encodeToString(encoded);
                        resultImageBase64_ = base64;
                        shotObj.addProperty("base64", base64);
                    }
                }

                long saveEndNanos = encodeEndNanos;
                if (saveTargets != null) {
                    Path target = saveTargets.get(i);
                    boolean written = opencv_imgcodecs.imwrite(target.toString(), mat);
                    saveEndNanos = System.nanoTime();
                    shotObj.addProperty("saveMs", nanosToMillis(saveEndNanos - encodeEndNanos));
                    shotObj.addProperty("saved", written);
                    shotObj.addProperty("path", target.toString());
                }

                shotObj.addProperty("totalMs", nanosToMillis(saveEndNanos - shotStartNanos));
                shots.add(shotObj);
            }
        } finally {
            mat.release();
            mat.close();
        }

        double totalMs = nanosToMillis(System.nanoTime() - burstStartNanos);
        double avgShotMs = (captured > 0) ? (totalMs / captured) : 0.0d;
        double effectiveFps = (totalMs > 0.0d) ? ((captured * 1000.0d) / totalMs) : 0.0d;

        JsonObject report = new JsonObject();
        report.addProperty("count", count);
        report.addProperty("captured", captured);
        report.addProperty("width", lastWidth);
        report.addProperty("height", lastHeight);
        report.addProperty("backend", getActiveBackendQuietly());
        report.addProperty("fourcc", getActiveFourccQuietly());
        report.addProperty("totalMs", roundTenths(totalMs));
        report.addProperty("avgShotMs", roundTenths(avgShotMs));
        report.addProperty("effectiveFps", roundTenths(effectiveFps));
        report.add("shots", shots);
        return gson_.toJson(report);
    }

    /**
     * Returns the last captured frame JSON byte array string.
     *
     * @return JSON byte array string or {@code null}
     */
    public String getResultImage() {
        return resultImage_;
    }

    /**
     * Returns the last captured Base64 image string.
     *
     * @return Base64 string or {@code null}
     */
    public String getResultImageBase64() {
        return resultImageBase64_;
    }

    /**
     * Returns the last DNN blob JSON byte array string.
     *
     * @return JSON byte array string or {@code null}
     */
    public String getResultBlob() {
        return resultBlob_;
    }

    private void cancelSnapshotRequest() {
        CompletableFuture<String> pending = snapshotRequest_.getAndSet(null);
        if (pending != null) {
            pending.complete(null);
        }
    }

    private String effectiveImageType() {
        String imageType = webcamImageType_;
        return ((imageType == null) || imageType.isEmpty()) ? "bmp" : imageType;
    }

    private static String toDataUrl(String imageType, String base64) {
        return "data:" + mimeTypeOf(imageType) + ";base64," + base64;
    }

    private static String mimeTypeOf(String imageType) {
        if (imageType == null) {
            return "image/bmp";
        }
        switch (imageType.toLowerCase(Locale.ROOT)) {
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "png":
                return "image/png";
            case "gif":
                return "image/gif";
            case "bmp":
                return "image/bmp";
            case "tif":
            case "tiff":
                return "image/tiff";
            case "wbmp":
                return "image/vnd.wap.wbmp";
            default:
                return "image/" + imageType.toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Returns whether the preview window is currently visible.
     *
     * @return {@code true} when open and showing
     */
    public Boolean isShowing() {
        if (webcam_ != null) {
            return isStageShowing();
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Shows the camera preview window (creating it lazily on first use).
     *
     * @return {@code true} on success, {@code false} when no camera is open
     */
    public Boolean show() {
        if (webcam_ != null) {
            return callFxSync(() -> {
                Stage stage = ensureStage();
                updateUiControlsOnFx();
                stage.show();
                return true;
            }, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Hides the camera preview window if created.
     *
     * @return {@code true} on success, {@code false} when no camera is open
     */
    public Boolean hide() {
        if (webcam_ != null) {
            Stage stage = webcamStage_;
            if (stage != null) {
                runFx(stage::hide);
            }
            return true;
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Returns the preview window width, or {@code null} if no camera is open.
     *
     * @return window width or {@code null}
     */
    public Double getWidth() {
        if (webcam_ != null) {
            return callFxSync(() -> ensureStage().getWidth(), null);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Returns the preview window height, or {@code null} if no camera is open.
     *
     * @return window height or {@code null}
     */
    public Double getHeight() {
        if (webcam_ != null) {
            return callFxSync(() -> ensureStage().getHeight(), null);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Returns whether the preview window currently holds focus.
     *
     * @return {@code true} when focused
     */
    public Boolean isFocused() {
        if (webcam_ != null) {
            Stage stage = webcamStage_;
            return (stage != null) && callFxSync(stage::isFocused, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Requests focus for the preview window.
     *
     * @return {@code true} when open, {@code false} if no camera is open
     */
    public Boolean requestFocus() {
        if (webcam_ != null) {
            runFx(() -> ensureStage().requestFocus());
            return true;
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Returns the preview window opacity in {@code [0.0, 1.0]}.
     *
     * @return opacity value or {@code null}
     */
    public Double getOpacity() {
        if (webcam_ != null) {
            return callFxSync(() -> ensureStage().getOpacity(), null);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Sets the preview window opacity in {@code [0.0, 1.0]}.
     *
     * @param value finite opacity in {@code 0.0..1.0}
     * @return {@code true} on success
     */
    public Boolean setOpacity(double value) {
        if (!Double.isFinite(value) || (value < 0.0d) || (value > 1.0d)) {
            writeError(I18N.get(this, "webcam.opacity.incorrect", value));
            return false;
        }
        if (webcam_ != null) {
            return callFxSync(() -> {
                ensureStage().setOpacity(value);
                return true;
            }, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Returns whether the preview window stays above other windows.
     *
     * @return {@code true} if always on top
     */
    public Boolean isAlwaysOnTop() {
        if (webcam_ != null) {
            Stage stage = webcamStage_;
            return (stage != null) && callFxSync(stage::isAlwaysOnTop, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Sets whether the preview window stays above other windows.
     *
     * @param state {@code true} for always-on-top
     * @return {@code true} on success
     */
    public Boolean setAlwaysOnTop(boolean state) {
        if (webcam_ != null) {
            return callFxSync(() -> {
                ensureStage().setAlwaysOnTop(state);
                if (onTopToggle_ != null) {
                    onTopToggle_.setSelected(state);
                }
                return true;
            }, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Returns the preview window X coordinate, or {@code null} if no camera is open.
     *
     * @return screen X coordinate or {@code null}
     */
    public Double getX() {
        if (webcam_ != null) {
            return callFxSync(() -> ensureStage().getX(), null);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Moves the preview window to the given finite X coordinate.
     *
     * @param x horizontal screen coordinate
     * @return {@code true} on success
     */
    public Boolean setX(double x) {
        if (!Double.isFinite(x)) {
            writeError(I18N.get(this, "webcam.coord.incorrect", x));
            return false;
        }
        if (webcam_ != null) {
            return callFxSync(() -> {
                ensureStage().setX(x);
                return true;
            }, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    /**
     * Returns the preview window Y coordinate, or {@code null} if no camera is open.
     *
     * @return screen Y coordinate or {@code null}
     */
    public Double getY() {
        if (webcam_ != null) {
            return callFxSync(() -> ensureStage().getY(), null);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return null;
    }

    /**
     * Moves the preview window to the given finite Y coordinate.
     *
     * @param y vertical screen coordinate
     * @return {@code true} on success
     */
    public Boolean setY(double y) {
        if (!Double.isFinite(y)) {
            writeError(I18N.get(this, "webcam.coord.incorrect", y));
            return false;
        }
        if (webcam_ != null) {
            return callFxSync(() -> {
                ensureStage().setY(y);
                return true;
            }, false);
        }
        writeError(I18N.get(this, "webcam.notOpen"));
        return false;
    }

    private Stage ensureStage() {
        Stage existing = webcamStage_;
        if (existing != null) {
            return existing;
        }

        Stage created = new Stage(StageStyle.DECORATED);
        Window owner = stage();
        if (owner != null) {
            created.initOwner(owner);
        }
        List<Image> icons = icons();
        if ((icons != null) && !icons.isEmpty()) {
            created.getIcons().setAll(icons);
        }
        created.setResizable(true);
        created.setMinWidth(MIN_STAGE_WIDTH);
        created.setMinHeight(MIN_STAGE_HEIGHT);

        playStopButton_ = new Button();
        playStopButton_.setOnAction(event -> {
            if (isPlay_) {
                stop();
            } else {
                play();
            }
        });

        snapshotButton_ = new Button();
        snapshotButton_.setOnAction(event -> saveSnapshotViaChooser(created));

        onTopToggle_ = new ToggleButton();
        onTopToggle_.setOnAction(event -> setAlwaysOnTop(onTopToggle_.isSelected()));

        fitToggle_ = new ToggleButton();
        fitToggle_.setSelected(fitToWindow_);
        fitToggle_.setOnAction(event -> setFitToWindow(fitToggle_.isSelected()));

        ToolBar toolbar = new ToolBar(playStopButton_, snapshotButton_, new Separator(), onTopToggle_, fitToggle_);

        imageContainer_ = new StackPane(webcamImageView_);
        imageContainer_.setMinSize(0.0d, 0.0d);
        imageContainer_.getStyleClass().add("plugin-viewport");
        Size configured = webcamImageSize_;
        double prefW = ((configured != null) && (configured.width() > 0)) ? configured.width() : DEFAULT_VIEW_WIDTH;
        double prefH = ((configured != null) && (configured.height() > 0)) ? configured.height() : DEFAULT_VIEW_HEIGHT;
        imageContainer_.setPrefSize(prefW, prefH);

        statusBadgeLabel_ = new Label();
        statusBadgeLabel_.getStyleClass().add("plugin-badge");
        resolutionLabel_ = new Label();
        resolutionLabel_.getStyleClass().add("plugin-muted-label");
        fpsLabel_ = new Label();
        fpsLabel_.getStyleClass().add("plugin-muted-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox statusBar = new HBox(10.0d, statusBadgeLabel_, spacer, resolutionLabel_, fpsLabel_);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.setPadding(new Insets(6.0d, 10.0d, 6.0d, 10.0d));
        statusBar.getStyleClass().add("status-bar");

        webcamPane_ = new BorderPane();
        webcamPane_.setTop(toolbar);
        webcamPane_.setCenter(imageContainer_);
        webcamPane_.setBottom(statusBar);

        Scene scene = new Scene(webcamPane_);
        PluginTheme.applyToScene(scene, this);
        created.setScene(scene);

        created.alwaysOnTopProperty().addListener((obs, oldVal, newVal) -> {
            if (onTopToggle_ != null) {
                onTopToggle_.setSelected(newVal);
            }
        });
        created.setOnCloseRequest(event -> {
            if (isPlay_ && !hasAnyScriptNotification()) {
                stop();
            }
            updateUiControls();
        });

        webcamStage_ = created;
        applyImageViewFitMode();
        applyLocalizedTexts(null);
        updateUiControlsOnFx();
        return created;
    }

    private void saveSnapshotViaChooser(Stage owner) {
        if (webcam_ == null) {
            writeError(I18N.get(this, "webcam.notOpen"));
            return;
        }
        String imageType = effectiveImageType();
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18N.get(this, "webcam.snapshot.title"));
        chooser.setInitialFileName("snapshot." + imageType);
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(
                        I18N.get(this, "webcam.snapshot.filter"),
                        "*." + imageType, "*.png", "*.jpg", "*.jpeg", "*.bmp"));
        Path baseDir = webPath();
        if ((baseDir != null) && Files.isDirectory(baseDir)) {
            chooser.setInitialDirectory(baseDir.toFile());
        }
        File chosen = chooser.showSaveDialog(owner);
        if (chosen == null) {
            return;
        }
        Path target = chosen.toPath();
        if (isPlay_) {
            saveFilePath_ = target.toString();
        } else {
            try {
                grabAndWriteFile(target);
            } catch (FrameGrabber.Exception ex) {
                writeException(ex);
            }
        }
    }

    private void applyImageViewFitMode() {
        if ((imageContainer_ != null) && fitToWindow_) {
            if (!webcamImageView_.fitWidthProperty().isBound()) {
                webcamImageView_.fitWidthProperty().bind(imageContainer_.widthProperty());
            }
            if (!webcamImageView_.fitHeightProperty().isBound()) {
                webcamImageView_.fitHeightProperty().bind(imageContainer_.heightProperty());
            }
            return;
        }
        if (webcamImageView_.fitWidthProperty().isBound()) {
            webcamImageView_.fitWidthProperty().unbind();
        }
        if (webcamImageView_.fitHeightProperty().isBound()) {
            webcamImageView_.fitHeightProperty().unbind();
        }
        Size size = webcamImageSize_;
        if ((size != null) && (size.width() > 0) && (size.height() > 0)) {
            webcamImageView_.setFitWidth(size.width());
            webcamImageView_.setFitHeight(size.height());
        } else {
            webcamImageView_.setFitWidth(0.0d);
            webcamImageView_.setFitHeight(0.0d);
        }
    }

    private void applyLocalizedTexts(Locale locale) {
        Stage stage = webcamStage_;
        if (stage == null) {
            return;
        }
        stage.setTitle(text(locale, "webcam.title"));
        if (snapshotButton_ != null) {
            snapshotButton_.setText(text(locale, "webcam.btn.snapshot"));
        }
        if (onTopToggle_ != null) {
            onTopToggle_.setText(text(locale, "webcam.btn.onTop"));
        }
        if (fitToggle_ != null) {
            fitToggle_.setText(text(locale, "webcam.btn.fit"));
        }
        updateUiControlsOnFx(locale);
    }

    private String text(Locale locale, String key, Object... args) {
        return (locale != null) ? I18N.get(locale, key, args) : I18N.get(this, key, args);
    }

    private void updateUiControls() {
        if (webcamStage_ == null) {
            return;
        }
        runFx(this::updateUiControlsOnFx);
    }

    private void updateUiControlsOnFx() {
        updateUiControlsOnFx(null);
    }

    private void updateUiControlsOnFx(Locale locale) {
        if (webcamStage_ == null) {
            return;
        }
        boolean opened = (webcam_ != null);
        boolean playing = isPlay_;
        if (playStopButton_ != null) {
            playStopButton_.setText(text(locale, playing ? "webcam.btn.stop" : "webcam.btn.play"));
            playStopButton_.setDisable(!opened);
        }
        if (snapshotButton_ != null) {
            snapshotButton_.setDisable(!opened);
        }
        if (onTopToggle_ != null) {
            onTopToggle_.setSelected(webcamStage_.isAlwaysOnTop());
        }
        if (fitToggle_ != null) {
            fitToggle_.setSelected(fitToWindow_);
        }
        if (statusBadgeLabel_ != null) {
            String key = !opened
                    ? "webcam.status.noCamera"
                    : (playing ? "webcam.status.playing" : "webcam.status.stopped");
            statusBadgeLabel_.setText(text(locale, key));
            statusBadgeLabel_.getStyleClass().removeAll("plugin-badge-active", "plugin-badge-warn");
            if (!opened) {
                statusBadgeLabel_.getStyleClass().add("plugin-badge-warn");
            } else if (playing) {
                statusBadgeLabel_.getStyleClass().add("plugin-badge-active");
            }
        }
        updateStatusLabels();
    }

    private void updateStatusLabels() {
        if (resolutionLabel_ != null) {
            Size size = webcamImageSize_;
            OpenCVFrameGrabber webcam = webcam_;
            if (webcam == null) {
                resolutionLabel_.setText("-");
            } else if ((size != null) && (size.width() > 0) && (size.height() > 0)) {
                resolutionLabel_.setText(size.width() + "x" + size.height());
            } else {
                resolutionLabel_.setText(webcam.getImageWidth() + "x" + webcam.getImageHeight());
            }
        }
        if (fpsLabel_ != null) {
            fpsLabel_.setText(String.format(Locale.ROOT, "%.1f fps", measuredFps_));
        }
    }

    private boolean isStageShowing() {
        Stage stage = webcamStage_;
        return (stage != null) && stage.isShowing();
    }

    private boolean hasAnyScriptNotification() {
        return (funcResultImage_ != null)
                || (funcResultBlob_ != null)
                || (notifyResultBase64_.function() != null)
                || (notifyResultDataUrl_.function() != null);
    }

    private void writeError(String message) {
        lastError_ = message;
        write(FUNCTION_NAME, message, true);
    }

    private void writeException(Throwable ex) {
        String msg = ((ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ex.toString();
        lastError_ = msg;
        writeStackTrace(FUNCTION_NAME, ex);
    }

    private void runFx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
            return;
        }
        try {
            Platform.runLater(action);
        } catch (IllegalStateException ignored) {
        }
    }

    private <T> T callFxSync(Supplier<T> supplier, T fallback) {
        return callFxSyncWithTimeout(supplier, fallback, TimeUnit.SECONDS.toMillis(FX_SYNC_TIMEOUT_SECONDS));
    }

    private <T> T callFxSyncWithTimeout(Supplier<T> supplier, T fallback, long timeoutMillis) {
        if (Platform.isFxApplicationThread()) {
            return supplier.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            Platform.runLater(() -> {
                try {
                    future.complete(supplier.get());
                } catch (Throwable ex) {
                    future.completeExceptionally(ex);
                }
            });
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (IllegalStateException | ExecutionException | TimeoutException ex) {
            return fallback;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return fallback;
        }
    }

    @Override
    protected void failed() {
        super.failed();
        isPlay_ = false;
        measuredFps_ = 0.0;
        cancelSnapshotRequest();
        Throwable ex = getException();
        if (ex != null) {
            writeException(ex);
        } else {
            writeError(I18N.get(this, "webcam.service.error"));
        }
        updateUiControls();
    }

    @Override
    protected Task<Void> createTask() {
        return new Task<Void>() {
            @Override
            protected Void call() {
                // the task of the capture is counted while it runs : close() waits it before it
                // frees the camera
                runningTasks_.incrementAndGet();
                try {
                    return capture();
                } finally {
                    runningTasks_.decrementAndGet();
                }
            }

            /**
             * the capture loop of the camera
             *
             * @return null
             */
            private Void capture() {
                Frame frame;
                try (OpenCVFrameConverter.ToMat openCVFrameConverter = new OpenCVFrameConverter.ToMat()) {
                    Mat matImage;
                    Mat matBlob;
                    BufferedImage bufferedImage;
                    ByteArrayOutputStream byteArrayImage = new ByteArrayOutputStream();
                    byte[] bytesBlob;
                    long lastFrameNanos = 0L;
                    long fpsWindowStartNanos = System.nanoTime();
                    int fpsFrames = 0;

                    while (isPlay_) {
                        OpenCVFrameGrabber webcam = webcam_;
                        if (webcam == null) {
                            break;
                        }
                        boolean wantBase64 = (notifyResultBase64_.function() != null)
                                && (notifyResultBase64_.pending() < 2);
                        boolean wantDataUrl = (notifyResultDataUrl_.function() != null)
                                && (notifyResultDataUrl_.pending() < 2);
                        if ((isStageShowing() && !isUpdateWebcamView_)
                                || ((funcResultImage_ != null) && !isUpdateFuncResultImage_)
                                || wantBase64
                                || wantDataUrl
                                || ((funcResultBlob_ != null) && !isUpdateFuncResultBlob_)
                                || (snapshotRequest_.get() != null)
                                || (saveFilePath_ != null)) {
                            double fps = frameRate_;
                            if (fps > 0.0) {
                                long minIntervalNanos = (long) (1_000_000_000.0 / fps);
                                while (isPlay_ && (lastFrameNanos != 0L)) {
                                    long elapsed = System.nanoTime() - lastFrameNanos;
                                    if (elapsed >= minIntervalNanos) {
                                        break;
                                    }
                                    long sleepMs = Math.min(10L, Math.max(1L,
                                            TimeUnit.NANOSECONDS.toMillis(minIntervalNanos - elapsed)));
                                    try {
                                        TimeUnit.MILLISECONDS.sleep(sleepMs);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                        return null;
                                    }
                                }
                                if (!isPlay_) {
                                    break;
                                }
                                lastFrameNanos = System.nanoTime();
                            }
                            try {
                                frame = webcam.grab();

                                if ((frame != null) && (frame.image != null)) {
                                    fpsFrames++;
                                    long now = System.nanoTime();
                                    long fpsElapsed = now - fpsWindowStartNanos;
                                    if (fpsElapsed >= FPS_UPDATE_INTERVAL_NANOS) {
                                        measuredFps_ = (fpsFrames * 1_000_000_000.0d) / fpsElapsed;
                                        fpsFrames = 0;
                                        fpsWindowStartNanos = now;
                                        if (isStageShowing()) {
                                            runFx(WebCam.this::updateStatusLabels);
                                        }
                                    }

                                    matImage = openCVFrameConverter.convert(frame);

                                    if (matImage != null) {
                                        try {
                                            if (webcamImageColor_ >= 0) {
                                                opencv_imgproc.cvtColor(matImage, matImage, webcamImageColor_);
                                            }

                                            boolean needView = isStageShowing() && !isUpdateWebcamView_;
                                            boolean needResultImage = (funcResultImage_ != null)
                                                    && !isUpdateFuncResultImage_;
                                            boolean needResultBase64 = (notifyResultBase64_.function() != null)
                                                    && (notifyResultBase64_.pending() < 2);
                                            boolean needResultDataUrl = (notifyResultDataUrl_.function() != null)
                                                    && (notifyResultDataUrl_.pending() < 2);
                                            boolean needSnapshot = (snapshotRequest_.get() != null);
                                            if (needView) {
                                                bufferedImage = Java2DFrameUtils.toBufferedImage(matImage);
                                                if (bufferedImage != null) {
                                                    try {
                                                        WritableImage nextImage = SwingFXUtils.toFXImage(
                                                                bufferedImage, null);
                                                        isUpdateWebcamView_ = true;

                                                        runFx(() -> {
                                                            imageProperty_.set(nextImage);
                                                            isUpdateWebcamView_ = false;
                                                        });
                                                    } finally {
                                                        bufferedImage.flush();
                                                    }
                                                }
                                            }

                                            if (needResultImage || needResultBase64
                                                    || needResultDataUrl || needSnapshot) {
                                                String imageType = effectiveImageType();
                                                byte[] encoded = encodeMat(matImage, imageType, byteArrayImage);
                                                if ((encoded != null) && (encoded.length > 0)) {
                                                    String base64 = Base64.getEncoder()
                                                            .encodeToString(encoded);
                                                    resultImageBase64_ = base64;

                                                    CompletableFuture<String> snap = snapshotRequest_
                                                            .getAndSet(null);
                                                    if (snap != null) {
                                                        snap.complete(base64);
                                                    }

                                                    if (needResultBase64
                                                            && (base64.length() <= MAX_NOTIFY_FRAME_LENGTH)) {
                                                        notifyResultBase64_.send(
                                                                ScriptValue.literal(base64,
                                                                        MAX_NOTIFY_FRAME_LENGTH)
                                                                        + ", "
                                                                        + ScriptValue.literal(imageType));
                                                    }

                                                    if (needResultDataUrl) {
                                                        String dataUrl = toDataUrl(imageType, base64);
                                                        if (dataUrl.length() <= MAX_NOTIFY_FRAME_LENGTH) {
                                                            notifyResultDataUrl_.send(
                                                                    ScriptValue.literal(dataUrl,
                                                                            MAX_NOTIFY_FRAME_LENGTH)
                                                                            + ", "
                                                                            + ScriptValue.literal(
                                                                                    imageType));
                                                        }
                                                    }

                                                    if (needResultImage) {
                                                        resultImage_ = gson_.toJson(encoded);
                                                        isUpdateFuncResultImage_ = true;

                                                        runFx(() -> {
                                                            String func = funcResultImage_;
                                                            WebEngine engine = webEngine_;
                                                            String image = resultImage_;
                                                            if ((func != null) && (engine != null)
                                                                    && (image != null)) {
                                                                if (state_ == Worker.State.SUCCEEDED) {
                                                                    try {
                                                                        engine.executeScript(
                                                                                func + "('"
                                                                                        + image + "', "
                                                                                        + ScriptValue.literal(
                                                                                                imageType)
                                                                                        + ");");
                                                                    } catch (JSException ex) {
                                                                        writeException(ex);
                                                                    }
                                                                }
                                                            }
                                                            isUpdateFuncResultImage_ = false;
                                                        });
                                                    }
                                                }
                                            }

                                            BlobInfo blobInfo = blobInfo_;
                                            if ((funcResultBlob_ != null) && !isUpdateFuncResultBlob_
                                                    && (blobInfo != null) && (blobInfo.size != null)
                                                    && (blobInfo.mean != null)) {
                                                matBlob = opencv_dnn.blobFromImage(matImage, blobInfo.scalefactor,
                                                        blobInfo.size, blobInfo.mean, blobInfo.swapRB,
                                                        blobInfo.crop, blobInfo.ddepth);
                                                if (matBlob != null) {
                                                    boolean blobReady = false;
                                                    try {
                                                        long totalBytes = matBlob.total() * matBlob.elemSize();
                                                        if ((totalBytes > 0L)
                                                                && (totalBytes <= MAX_NOTIFY_FRAME_LENGTH)) {
                                                            bytesBlob = new byte[(int) totalBytes];
                                                            matBlob.data().get(bytesBlob);
                                                            blobReady = true;
                                                        } else {
                                                            bytesBlob = null;
                                                        }
                                                    } finally {
                                                        matBlob.release();
                                                    }
                                                    if (blobReady) {
                                                        resultBlob_ = gson_.toJson(bytesBlob);
                                                        isUpdateFuncResultBlob_ = true;

                                                        runFx(() -> {
                                                            String func = funcResultBlob_;
                                                            WebEngine engine = webEngine_;
                                                            String blob = resultBlob_;
                                                            if ((func != null) && (engine != null) && (blob != null)) {
                                                                if (state_ == Worker.State.SUCCEEDED) {
                                                                    try {
                                                                        engine.executeScript(
                                                                                func + "('" + blob + "');");
                                                                    } catch (JSException ex) {
                                                                        writeException(ex);
                                                                    }
                                                                }
                                                            }
                                                            isUpdateFuncResultBlob_ = false;
                                                        });
                                                    }
                                                }
                                            }

                                            String savePath = saveFilePath_;
                                            if (savePath != null) {
                                                opencv_imgcodecs.imwrite(savePath, matImage);
                                                saveFilePath_ = null;
                                            }
                                        } finally {
                                            matImage.release();
                                        }
                                    }
                                }
                            } catch (FrameGrabber.Exception ex) {
                                writeException(ex);
                            } finally {
                                byteArrayImage.reset();
                            }
                        } else {
                            try {
                                TimeUnit.MILLISECONDS.sleep(1L);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
                return null;
            }
        };
    }

    @Override
    public Object jsApi() {
        return jsApi_;
    }

    @Override
    public PopupPolicy popupPolicy() {
        return PopupPolicy.SHARED;
    }

    /**
     *
     * @param webViewer
     */
    @Override
    public void initialize(WebViewerPlugin webViewer) {
        super.initialize(webViewer);
        WebEngine engine = webEngine();
        webEngine_ = engine;
        notifyResultBase64_.setEngine(engine);
        notifyResultDataUrl_.setEngine(engine);
    }

    /**
     *
     * @return
     */
    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    /**
     *
     * @param state
     */
    @Override
    public void state(State state) {
        synchronized (pageStateLock_) {
            if (state == Worker.State.SUCCEEDED) {
                pageWasReady_ = true;
            } else if (pageWasReady_
                    && ((state == Worker.State.SCHEDULED) || (state == Worker.State.RUNNING))) {
                funcResultImage_ = null;
                funcResultBlob_ = null;
                pageWasReady_ = false;
            }
        }
        state_ = state;
        notifyResultBase64_.setState(state);
        notifyResultDataUrl_.setState(state);
    }

    /**
     * wait the end of the capture tasks of the camera
     *
     * @param millis maximum time to wait in milliseconds
     * @return true when no task runs anymore, false when the time is out
     */
    public boolean awaitTermination(int millis) {
        long deadline = System.currentTimeMillis() + millis;

        while (runningTasks_.get() != 0) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(10L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    @Override
    public void onLanguageChanged(Locale locale) {
        super.onLanguageChanged(locale);
        if (webcamStage_ != null) {
            runFx(() -> applyLocalizedTexts(locale));
        }
    }

    @Override
    public void onThemeChanged(String theme) {
        super.onThemeChanged(theme);
        Stage stage = webcamStage_;
        if (stage != null) {
            runFx(() -> {
                Scene scene = stage.getScene();
                if (scene != null) {
                    PluginTheme.applyToScene(scene, this, theme);
                }
            });
        }
    }

    /**
     * Stops capture, waits briefly for active capture tasks, releases the camera device, and closes the preview stage.
     */
    @Override
    public void close() {
        // the capture loop ends when isPlay_ is cleared : it is cleared and the task is cancelled
        // before the wait, so close() can free the camera when no task reads it anymore
        try {
            isPlay_ = false;
            measuredFps_ = 0.0;
            cancelSnapshotRequest();
            notifyResultBase64_.clear();
            notifyResultDataUrl_.clear();
            callFxSyncWithTimeout(this::cancel, Boolean.FALSE, 500L);

            // the camera is freed only when no capture task reads it anymore : a task which never
            // ends keeps the device open, so the task does not read a freed grabber
            if (!awaitTermination(TASK_TERMINATION_MILLIS)) {
                writeError(I18N.get(this, "webcam.stillRunning"));
                return;
            }
            if (webcam_ != null) {
                try {
                    webcam_.close();
                } catch (FrameGrabber.Exception ex) {
                    writeException(ex);
                }
                webcam_ = null;
            }
            Stage stage = webcamStage_;
            if (stage != null) {
                runFx(stage::close);
            }
            resultImage_ = null;
            resultImageBase64_ = null;
            resultBlob_ = null;
            updateUiControls();
        } finally {
            super.close();
        }
    }

    /**
     * Minimal JavaScript-facing facade hiding JavaFX {@code Service} and plug-in host lifecycle methods.
     */
    public final class JsApi {

        public void licenses() {
            WebCam.this.licenses();
        }

        public String lastError() {
            return WebCam.this.lastError();
        }

        public String status() {
            return WebCam.this.status();
        }

        public void setNotifyResultImage(String func) {
            WebCam.this.setNotifyResultImage(func);
        }

        public void setNotifyResultBase64(String func) {
            WebCam.this.setNotifyResultBase64(func);
        }

        public void setNotifyResultDataUrl(String func) {
            WebCam.this.setNotifyResultDataUrl(func);
        }

        public void setNotifyResultBlob(String func, String blobInfo) {
            WebCam.this.setNotifyResultBlob(func, blobInfo);
        }

        public String getWebcams() {
            return WebCam.this.getWebcams();
        }

        public String getImageType() {
            return WebCam.this.getImageType();
        }

        public Boolean setImageType(String type) {
            return WebCam.this.setImageType(type);
        }

        public String getImageSize() {
            return WebCam.this.getImageSize();
        }

        public void setImageSize(int width, int height) {
            WebCam.this.setImageSize(width, height);
        }

        public Boolean isFitToWindow() {
            return WebCam.this.isFitToWindow();
        }

        public void setFitToWindow(boolean fit) {
            WebCam.this.setFitToWindow(fit);
        }

        public Integer getCaptureWidth() {
            return WebCam.this.getCaptureWidth();
        }

        public Integer getCaptureHeight() {
            return WebCam.this.getCaptureHeight();
        }

        public Boolean setFrameRate(Double fps) {
            return WebCam.this.setFrameRate(fps);
        }

        public Double getFrameRate() {
            return WebCam.this.getFrameRate();
        }

        public int getImageColor() {
            return WebCam.this.getImageColor();
        }

        public void setImageColor(String color) {
            WebCam.this.setImageColor(color);
        }

        public String getImageColorName() {
            return WebCam.this.getImageColorName();
        }

        public String getSupportedImageColors() {
            return WebCam.this.getSupportedImageColors();
        }

        public String getBackend() {
            return WebCam.this.getBackend();
        }

        public Boolean setBackend(String backend) {
            return WebCam.this.setBackend(backend);
        }

        public String getActiveBackend() {
            return WebCam.this.getActiveBackend();
        }

        public String getFourcc() {
            return WebCam.this.getFourcc();
        }

        public Boolean setFourcc(String fourcc) {
            return WebCam.this.setFourcc(fourcc);
        }

        public String getActiveFourcc() {
            return WebCam.this.getActiveFourcc();
        }

        public Integer getBufferSize() {
            return WebCam.this.getBufferSize();
        }

        public Boolean setBufferSize(Integer size) {
            return WebCam.this.setBufferSize(size);
        }

        public Integer getJpegQuality() {
            return WebCam.this.getJpegQuality();
        }

        public Boolean setJpegQuality(int quality) {
            return WebCam.this.setJpegQuality(quality);
        }

        public Boolean setAutoExposure(boolean enabled) {
            return WebCam.this.setAutoExposure(enabled);
        }

        public Boolean setExposure(double value) {
            return WebCam.this.setExposure(value);
        }

        public Double getExposure() {
            return WebCam.this.getExposure();
        }

        public Boolean setAutoWhiteBalance(boolean enabled) {
            return WebCam.this.setAutoWhiteBalance(enabled);
        }

        public Boolean setWhiteBalance(double kelvin) {
            return WebCam.this.setWhiteBalance(kelvin);
        }

        public Double getWhiteBalance() {
            return WebCam.this.getWhiteBalance();
        }

        public Boolean setGain(double value) {
            return WebCam.this.setGain(value);
        }

        public Double getGain() {
            return WebCam.this.getGain();
        }

        public Boolean setAutoFocus(boolean enabled) {
            return WebCam.this.setAutoFocus(enabled);
        }

        public Boolean setFocus(double value) {
            return WebCam.this.setFocus(value);
        }

        public Double getFocus() {
            return WebCam.this.getFocus();
        }

        public Boolean setCameraProperty(String name, double value) {
            return WebCam.this.setCameraProperty(name, value);
        }

        public Double getCameraProperty(String name) {
            return WebCam.this.getCameraProperty(name);
        }

        public String getCameraProperties() {
            return WebCam.this.getCameraProperties();
        }

        public String setCameraProperties(String propertiesJson) {
            return WebCam.this.setCameraProperties(propertiesJson);
        }

        public String lockExposureAndWhiteBalance(String optionsJson) {
            return WebCam.this.lockExposureAndWhiteBalance(optionsJson);
        }

        public Boolean isOpened() {
            return WebCam.this.isOpened();
        }

        public Boolean open(int deviceNumber) throws FrameGrabber.Exception {
            return WebCam.this.open(deviceNumber);
        }

        public Boolean isPlaying() {
            return WebCam.this.isPlaying();
        }

        public Boolean play() {
            return WebCam.this.play();
        }

        public Boolean stop() {
            return WebCam.this.stop();
        }

        public Boolean save(String path) throws FrameGrabber.Exception {
            return WebCam.this.save(path);
        }

        public String captureBase64() throws FrameGrabber.Exception {
            return WebCam.this.captureBase64();
        }

        public String captureDataUrl() throws FrameGrabber.Exception {
            return WebCam.this.captureDataUrl();
        }

        public Integer flushFrames(int count) throws FrameGrabber.Exception {
            return WebCam.this.flushFrames(count);
        }

        public String captureFreshBase64(int flushCount) throws FrameGrabber.Exception {
            return WebCam.this.captureFreshBase64(flushCount);
        }

        public String captureFreshDataUrl(int flushCount) throws FrameGrabber.Exception {
            return WebCam.this.captureFreshDataUrl(flushCount);
        }

        public String captureBurst(int count, String optionsJson) throws FrameGrabber.Exception {
            return WebCam.this.captureBurst(count, optionsJson);
        }

        public String getResultImage() {
            return WebCam.this.getResultImage();
        }

        public String getResultImageBase64() {
            return WebCam.this.getResultImageBase64();
        }

        public String getResultBlob() {
            return WebCam.this.getResultBlob();
        }

        public Boolean isShowing() {
            return WebCam.this.isShowing();
        }

        public Boolean show() {
            return WebCam.this.show();
        }

        public Boolean hide() {
            return WebCam.this.hide();
        }

        public Double getWidth() {
            return WebCam.this.getWidth();
        }

        public Double getHeight() {
            return WebCam.this.getHeight();
        }

        public Boolean isFocused() {
            return WebCam.this.isFocused();
        }

        public Boolean requestFocus() {
            return WebCam.this.requestFocus();
        }

        public Double getOpacity() {
            return WebCam.this.getOpacity();
        }

        public Boolean setOpacity(double value) {
            return WebCam.this.setOpacity(value);
        }

        public Boolean isAlwaysOnTop() {
            return WebCam.this.isAlwaysOnTop();
        }

        public Boolean setAlwaysOnTop(boolean state) {
            return WebCam.this.setAlwaysOnTop(state);
        }

        public Double getX() {
            return WebCam.this.getX();
        }

        public Boolean setX(double x) {
            return WebCam.this.setX(x);
        }

        public Double getY() {
            return WebCam.this.getY();
        }

        public Boolean setY(double y) {
            return WebCam.this.setY(y);
        }

        public void close() {
            WebCam.this.close();
        }
    }

    private static Map<String, Integer> createColorCodes() {
        Map<String, Integer> codes = new LinkedHashMap<>();
        codes.put("COLOR_BGR2BGRA", opencv_imgproc.COLOR_BGR2BGRA);
        codes.put("COLOR_RGB2RGBA", opencv_imgproc.COLOR_RGB2RGBA);
        codes.put("COLOR_BGRA2BGR", opencv_imgproc.COLOR_BGRA2BGR);
        codes.put("COLOR_RGBA2RGB", opencv_imgproc.COLOR_RGBA2RGB);
        codes.put("COLOR_BGR2RGBA", opencv_imgproc.COLOR_BGR2RGBA);
        codes.put("COLOR_RGB2BGRA", opencv_imgproc.COLOR_RGB2BGRA);
        codes.put("COLOR_RGBA2BGR", opencv_imgproc.COLOR_RGBA2BGR);
        codes.put("COLOR_BGRA2RGB", opencv_imgproc.COLOR_BGRA2RGB);
        codes.put("COLOR_BGR2RGB", opencv_imgproc.COLOR_BGR2RGB);
        codes.put("COLOR_RGB2BGR", opencv_imgproc.COLOR_RGB2BGR);
        codes.put("COLOR_BGRA2RGBA", opencv_imgproc.COLOR_BGRA2RGBA);
        codes.put("COLOR_RGBA2BGRA", opencv_imgproc.COLOR_RGBA2BGRA);
        codes.put("COLOR_BGR2GRAY", opencv_imgproc.COLOR_BGR2GRAY);
        codes.put("COLOR_RGB2GRAY", opencv_imgproc.COLOR_RGB2GRAY);
        codes.put("COLOR_GRAY2BGR", opencv_imgproc.COLOR_GRAY2BGR);
        codes.put("COLOR_GRAY2RGB", opencv_imgproc.COLOR_GRAY2RGB);
        codes.put("COLOR_GRAY2BGRA", opencv_imgproc.COLOR_GRAY2BGRA);
        codes.put("COLOR_GRAY2RGBA", opencv_imgproc.COLOR_GRAY2RGBA);
        codes.put("COLOR_BGRA2GRAY", opencv_imgproc.COLOR_BGRA2GRAY);
        codes.put("COLOR_RGBA2GRAY", opencv_imgproc.COLOR_RGBA2GRAY);
        codes.put("COLOR_BGR2BGR565", opencv_imgproc.COLOR_BGR2BGR565);
        codes.put("COLOR_RGB2BGR565", opencv_imgproc.COLOR_RGB2BGR565);
        codes.put("COLOR_BGR5652BGR", opencv_imgproc.COLOR_BGR5652BGR);
        codes.put("COLOR_BGR5652RGB", opencv_imgproc.COLOR_BGR5652RGB);
        codes.put("COLOR_BGRA2BGR565", opencv_imgproc.COLOR_BGRA2BGR565);
        codes.put("COLOR_RGBA2BGR565", opencv_imgproc.COLOR_RGBA2BGR565);
        codes.put("COLOR_BGR5652BGRA", opencv_imgproc.COLOR_BGR5652BGRA);
        codes.put("COLOR_BGR5652RGBA", opencv_imgproc.COLOR_BGR5652RGBA);
        codes.put("COLOR_GRAY2BGR565", opencv_imgproc.COLOR_GRAY2BGR565);
        codes.put("COLOR_BGR5652GRAY", opencv_imgproc.COLOR_BGR5652GRAY);
        codes.put("COLOR_BGR2BGR555", opencv_imgproc.COLOR_BGR2BGR555);
        codes.put("COLOR_RGB2BGR555", opencv_imgproc.COLOR_RGB2BGR555);
        codes.put("COLOR_BGR5552BGR", opencv_imgproc.COLOR_BGR5552BGR);
        codes.put("COLOR_BGR5552RGB", opencv_imgproc.COLOR_BGR5552RGB);
        codes.put("COLOR_BGRA2BGR555", opencv_imgproc.COLOR_BGRA2BGR555);
        codes.put("COLOR_RGBA2BGR555", opencv_imgproc.COLOR_RGBA2BGR555);
        codes.put("COLOR_BGR5552BGRA", opencv_imgproc.COLOR_BGR5552BGRA);
        codes.put("COLOR_BGR5552RGBA", opencv_imgproc.COLOR_BGR5552RGBA);
        codes.put("COLOR_GRAY2BGR555", opencv_imgproc.COLOR_GRAY2BGR555);
        codes.put("COLOR_BGR5552GRAY", opencv_imgproc.COLOR_BGR5552GRAY);
        codes.put("COLOR_BGR2XYZ", opencv_imgproc.COLOR_BGR2XYZ);
        codes.put("COLOR_RGB2XYZ", opencv_imgproc.COLOR_RGB2XYZ);
        codes.put("COLOR_XYZ2BGR", opencv_imgproc.COLOR_XYZ2BGR);
        codes.put("COLOR_XYZ2RGB", opencv_imgproc.COLOR_XYZ2RGB);
        codes.put("COLOR_BGR2YCrCb", opencv_imgproc.COLOR_BGR2YCrCb);
        codes.put("COLOR_RGB2YCrCb", opencv_imgproc.COLOR_RGB2YCrCb);
        codes.put("COLOR_YCrCb2BGR", opencv_imgproc.COLOR_YCrCb2BGR);
        codes.put("COLOR_YCrCb2RGB", opencv_imgproc.COLOR_YCrCb2RGB);
        codes.put("COLOR_BGR2HSV", opencv_imgproc.COLOR_BGR2HSV);
        codes.put("COLOR_RGB2HSV", opencv_imgproc.COLOR_RGB2HSV);
        codes.put("COLOR_BGR2Lab", opencv_imgproc.COLOR_BGR2Lab);
        codes.put("COLOR_RGB2Lab", opencv_imgproc.COLOR_RGB2Lab);
        codes.put("COLOR_BGR2Luv", opencv_imgproc.COLOR_BGR2Luv);
        codes.put("COLOR_RGB2Luv", opencv_imgproc.COLOR_RGB2Luv);
        codes.put("COLOR_BGR2HLS", opencv_imgproc.COLOR_BGR2HLS);
        codes.put("COLOR_RGB2HLS", opencv_imgproc.COLOR_RGB2HLS);
        codes.put("COLOR_HSV2BGR", opencv_imgproc.COLOR_HSV2BGR);
        codes.put("COLOR_HSV2RGB", opencv_imgproc.COLOR_HSV2RGB);
        codes.put("COLOR_Lab2BGR", opencv_imgproc.COLOR_Lab2BGR);
        codes.put("COLOR_Lab2RGB", opencv_imgproc.COLOR_Lab2RGB);
        codes.put("COLOR_Luv2BGR", opencv_imgproc.COLOR_Luv2BGR);
        codes.put("COLOR_Luv2RGB", opencv_imgproc.COLOR_Luv2RGB);
        codes.put("COLOR_HLS2BGR", opencv_imgproc.COLOR_HLS2BGR);
        codes.put("COLOR_HLS2RGB", opencv_imgproc.COLOR_HLS2RGB);
        codes.put("COLOR_BGR2HSV_FULL", opencv_imgproc.COLOR_BGR2HSV_FULL);
        codes.put("COLOR_RGB2HSV_FULL", opencv_imgproc.COLOR_RGB2HSV_FULL);
        codes.put("COLOR_BGR2HLS_FULL", opencv_imgproc.COLOR_BGR2HLS_FULL);
        codes.put("COLOR_RGB2HLS_FULL", opencv_imgproc.COLOR_RGB2HLS_FULL);
        codes.put("COLOR_HSV2BGR_FULL", opencv_imgproc.COLOR_HSV2BGR_FULL);
        codes.put("COLOR_HSV2RGB_FULL", opencv_imgproc.COLOR_HSV2RGB_FULL);
        codes.put("COLOR_HLS2BGR_FULL", opencv_imgproc.COLOR_HLS2BGR_FULL);
        codes.put("COLOR_HLS2RGB_FULL", opencv_imgproc.COLOR_HLS2RGB_FULL);
        codes.put("COLOR_LBGR2Lab", opencv_imgproc.COLOR_LBGR2Lab);
        codes.put("COLOR_LRGB2Lab", opencv_imgproc.COLOR_LRGB2Lab);
        codes.put("COLOR_LBGR2Luv", opencv_imgproc.COLOR_LBGR2Luv);
        codes.put("COLOR_LRGB2Luv", opencv_imgproc.COLOR_LRGB2Luv);
        codes.put("COLOR_Lab2LBGR", opencv_imgproc.COLOR_Lab2LBGR);
        codes.put("COLOR_Lab2LRGB", opencv_imgproc.COLOR_Lab2LRGB);
        codes.put("COLOR_Luv2LBGR", opencv_imgproc.COLOR_Luv2LBGR);
        codes.put("COLOR_Luv2LRGB", opencv_imgproc.COLOR_Luv2LRGB);
        codes.put("COLOR_BGR2YUV", opencv_imgproc.COLOR_BGR2YUV);
        codes.put("COLOR_RGB2YUV", opencv_imgproc.COLOR_RGB2YUV);
        codes.put("COLOR_YUV2BGR", opencv_imgproc.COLOR_YUV2BGR);
        codes.put("COLOR_YUV2RGB", opencv_imgproc.COLOR_YUV2RGB);
        codes.put("COLOR_YUV2RGB_NV12", opencv_imgproc.COLOR_YUV2RGB_NV12);
        codes.put("COLOR_YUV2BGR_NV12", opencv_imgproc.COLOR_YUV2BGR_NV12);
        codes.put("COLOR_YUV2RGB_NV21", opencv_imgproc.COLOR_YUV2RGB_NV21);
        codes.put("COLOR_YUV2BGR_NV21", opencv_imgproc.COLOR_YUV2BGR_NV21);
        codes.put("COLOR_YUV420sp2RGB", opencv_imgproc.COLOR_YUV420sp2RGB);
        codes.put("COLOR_YUV420sp2BGR", opencv_imgproc.COLOR_YUV420sp2BGR);
        codes.put("COLOR_YUV2RGBA_NV12", opencv_imgproc.COLOR_YUV2RGBA_NV12);
        codes.put("COLOR_YUV2BGRA_NV12", opencv_imgproc.COLOR_YUV2BGRA_NV12);
        codes.put("COLOR_YUV2RGBA_NV21", opencv_imgproc.COLOR_YUV2RGBA_NV21);
        codes.put("COLOR_YUV2BGRA_NV21", opencv_imgproc.COLOR_YUV2BGRA_NV21);
        codes.put("COLOR_YUV420sp2RGBA", opencv_imgproc.COLOR_YUV420sp2RGBA);
        codes.put("COLOR_YUV420sp2BGRA", opencv_imgproc.COLOR_YUV420sp2BGRA);
        codes.put("COLOR_YUV2RGB_YV12", opencv_imgproc.COLOR_YUV2RGB_YV12);
        codes.put("COLOR_YUV2BGR_YV12", opencv_imgproc.COLOR_YUV2BGR_YV12);
        codes.put("COLOR_YUV2RGB_IYUV", opencv_imgproc.COLOR_YUV2RGB_IYUV);
        codes.put("COLOR_YUV2BGR_IYUV", opencv_imgproc.COLOR_YUV2BGR_IYUV);
        codes.put("COLOR_YUV2RGB_I420", opencv_imgproc.COLOR_YUV2RGB_I420);
        codes.put("COLOR_YUV2BGR_I420", opencv_imgproc.COLOR_YUV2BGR_I420);
        codes.put("COLOR_YUV420p2RGB", opencv_imgproc.COLOR_YUV420p2RGB);
        codes.put("COLOR_YUV420p2BGR", opencv_imgproc.COLOR_YUV420p2BGR);
        codes.put("COLOR_YUV2RGBA_YV12", opencv_imgproc.COLOR_YUV2RGBA_YV12);
        codes.put("COLOR_YUV2BGRA_YV12", opencv_imgproc.COLOR_YUV2BGRA_YV12);
        codes.put("COLOR_YUV2RGBA_IYUV", opencv_imgproc.COLOR_YUV2RGBA_IYUV);
        codes.put("COLOR_YUV2BGRA_IYUV", opencv_imgproc.COLOR_YUV2BGRA_IYUV);
        codes.put("COLOR_YUV2RGBA_I420", opencv_imgproc.COLOR_YUV2RGBA_I420);
        codes.put("COLOR_YUV2BGRA_I420", opencv_imgproc.COLOR_YUV2BGRA_I420);
        codes.put("COLOR_YUV420p2RGBA", opencv_imgproc.COLOR_YUV420p2RGBA);
        codes.put("COLOR_YUV420p2BGRA", opencv_imgproc.COLOR_YUV420p2BGRA);
        codes.put("COLOR_YUV2GRAY_420", opencv_imgproc.COLOR_YUV2GRAY_420);
        codes.put("COLOR_YUV2GRAY_NV21", opencv_imgproc.COLOR_YUV2GRAY_NV21);
        codes.put("COLOR_YUV2GRAY_NV12", opencv_imgproc.COLOR_YUV2GRAY_NV12);
        codes.put("COLOR_YUV2GRAY_YV12", opencv_imgproc.COLOR_YUV2GRAY_YV12);
        codes.put("COLOR_YUV2GRAY_IYUV", opencv_imgproc.COLOR_YUV2GRAY_IYUV);
        codes.put("COLOR_YUV2GRAY_I420", opencv_imgproc.COLOR_YUV2GRAY_I420);
        codes.put("COLOR_YUV420sp2GRAY", opencv_imgproc.COLOR_YUV420sp2GRAY);
        codes.put("COLOR_YUV420p2GRAY", opencv_imgproc.COLOR_YUV420p2GRAY);
        codes.put("COLOR_YUV2RGB_UYVY", opencv_imgproc.COLOR_YUV2RGB_UYVY);
        codes.put("COLOR_YUV2BGR_UYVY", opencv_imgproc.COLOR_YUV2BGR_UYVY);
        codes.put("COLOR_YUV2RGB_Y422", opencv_imgproc.COLOR_YUV2RGB_Y422);
        codes.put("COLOR_YUV2BGR_Y422", opencv_imgproc.COLOR_YUV2BGR_Y422);
        codes.put("COLOR_YUV2RGB_UYNV", opencv_imgproc.COLOR_YUV2RGB_UYNV);
        codes.put("COLOR_YUV2BGR_UYNV", opencv_imgproc.COLOR_YUV2BGR_UYNV);
        codes.put("COLOR_YUV2RGBA_UYVY", opencv_imgproc.COLOR_YUV2RGBA_UYVY);
        codes.put("COLOR_YUV2BGRA_UYVY", opencv_imgproc.COLOR_YUV2BGRA_UYVY);
        codes.put("COLOR_YUV2RGBA_Y422", opencv_imgproc.COLOR_YUV2RGBA_Y422);
        codes.put("COLOR_YUV2BGRA_Y422", opencv_imgproc.COLOR_YUV2BGRA_Y422);
        codes.put("COLOR_YUV2RGBA_UYNV", opencv_imgproc.COLOR_YUV2RGBA_UYNV);
        codes.put("COLOR_YUV2BGRA_UYNV", opencv_imgproc.COLOR_YUV2BGRA_UYNV);
        codes.put("COLOR_YUV2RGB_YUY2", opencv_imgproc.COLOR_YUV2RGB_YUY2);
        codes.put("COLOR_YUV2BGR_YUY2", opencv_imgproc.COLOR_YUV2BGR_YUY2);
        codes.put("COLOR_YUV2RGB_YVYU", opencv_imgproc.COLOR_YUV2RGB_YVYU);
        codes.put("COLOR_YUV2BGR_YVYU", opencv_imgproc.COLOR_YUV2BGR_YVYU);
        codes.put("COLOR_YUV2RGB_YUYV", opencv_imgproc.COLOR_YUV2RGB_YUYV);
        codes.put("COLOR_YUV2BGR_YUYV", opencv_imgproc.COLOR_YUV2BGR_YUYV);
        codes.put("COLOR_YUV2RGB_YUNV", opencv_imgproc.COLOR_YUV2RGB_YUNV);
        codes.put("COLOR_YUV2BGR_YUNV", opencv_imgproc.COLOR_YUV2BGR_YUNV);
        codes.put("COLOR_YUV2RGBA_YUY2", opencv_imgproc.COLOR_YUV2RGBA_YUY2);
        codes.put("COLOR_YUV2BGRA_YUY2", opencv_imgproc.COLOR_YUV2BGRA_YUY2);
        codes.put("COLOR_YUV2RGBA_YVYU", opencv_imgproc.COLOR_YUV2RGBA_YVYU);
        codes.put("COLOR_YUV2BGRA_YVYU", opencv_imgproc.COLOR_YUV2BGRA_YVYU);
        codes.put("COLOR_YUV2RGBA_YUYV", opencv_imgproc.COLOR_YUV2RGBA_YUYV);
        codes.put("COLOR_YUV2BGRA_YUYV", opencv_imgproc.COLOR_YUV2BGRA_YUYV);
        codes.put("COLOR_YUV2RGBA_YUNV", opencv_imgproc.COLOR_YUV2RGBA_YUNV);
        codes.put("COLOR_YUV2BGRA_YUNV", opencv_imgproc.COLOR_YUV2BGRA_YUNV);
        codes.put("COLOR_YUV2GRAY_UYVY", opencv_imgproc.COLOR_YUV2GRAY_UYVY);
        codes.put("COLOR_YUV2GRAY_YUY2", opencv_imgproc.COLOR_YUV2GRAY_YUY2);
        codes.put("COLOR_YUV2GRAY_Y422", opencv_imgproc.COLOR_YUV2GRAY_Y422);
        codes.put("COLOR_YUV2GRAY_UYNV", opencv_imgproc.COLOR_YUV2GRAY_UYNV);
        codes.put("COLOR_YUV2GRAY_YVYU", opencv_imgproc.COLOR_YUV2GRAY_YVYU);
        codes.put("COLOR_YUV2GRAY_YUYV", opencv_imgproc.COLOR_YUV2GRAY_YUYV);
        codes.put("COLOR_YUV2GRAY_YUNV", opencv_imgproc.COLOR_YUV2GRAY_YUNV);
        codes.put("COLOR_RGBA2mRGBA", opencv_imgproc.COLOR_RGBA2mRGBA);
        codes.put("COLOR_mRGBA2RGBA", opencv_imgproc.COLOR_mRGBA2RGBA);
        codes.put("COLOR_RGB2YUV_I420", opencv_imgproc.COLOR_RGB2YUV_I420);
        codes.put("COLOR_BGR2YUV_I420", opencv_imgproc.COLOR_BGR2YUV_I420);
        codes.put("COLOR_RGB2YUV_IYUV", opencv_imgproc.COLOR_RGB2YUV_IYUV);
        codes.put("COLOR_BGR2YUV_IYUV", opencv_imgproc.COLOR_BGR2YUV_IYUV);
        codes.put("COLOR_RGBA2YUV_I420", opencv_imgproc.COLOR_RGBA2YUV_I420);
        codes.put("COLOR_BGRA2YUV_I420", opencv_imgproc.COLOR_BGRA2YUV_I420);
        codes.put("COLOR_RGBA2YUV_IYUV", opencv_imgproc.COLOR_RGBA2YUV_IYUV);
        codes.put("COLOR_BGRA2YUV_IYUV", opencv_imgproc.COLOR_BGRA2YUV_IYUV);
        codes.put("COLOR_RGB2YUV_YV12", opencv_imgproc.COLOR_RGB2YUV_YV12);
        codes.put("COLOR_BGR2YUV_YV12", opencv_imgproc.COLOR_BGR2YUV_YV12);
        codes.put("COLOR_RGBA2YUV_YV12", opencv_imgproc.COLOR_RGBA2YUV_YV12);
        codes.put("COLOR_BGRA2YUV_YV12", opencv_imgproc.COLOR_BGRA2YUV_YV12);
        codes.put("COLOR_BayerBG2BGR", opencv_imgproc.COLOR_BayerBG2BGR);
        codes.put("COLOR_BayerGB2BGR", opencv_imgproc.COLOR_BayerGB2BGR);
        codes.put("COLOR_BayerRG2BGR", opencv_imgproc.COLOR_BayerRG2BGR);
        codes.put("COLOR_BayerGR2BGR", opencv_imgproc.COLOR_BayerGR2BGR);
        codes.put("COLOR_BayerBG2RGB", opencv_imgproc.COLOR_BayerBG2RGB);
        codes.put("COLOR_BayerGB2RGB", opencv_imgproc.COLOR_BayerGB2RGB);
        codes.put("COLOR_BayerRG2RGB", opencv_imgproc.COLOR_BayerRG2RGB);
        codes.put("COLOR_BayerGR2RGB", opencv_imgproc.COLOR_BayerGR2RGB);
        codes.put("COLOR_BayerBG2GRAY", opencv_imgproc.COLOR_BayerBG2GRAY);
        codes.put("COLOR_BayerGB2GRAY", opencv_imgproc.COLOR_BayerGB2GRAY);
        codes.put("COLOR_BayerRG2GRAY", opencv_imgproc.COLOR_BayerRG2GRAY);
        codes.put("COLOR_BayerGR2GRAY", opencv_imgproc.COLOR_BayerGR2GRAY);
        codes.put("COLOR_BayerBG2BGR_VNG", opencv_imgproc.COLOR_BayerBG2BGR_VNG);
        codes.put("COLOR_BayerGB2BGR_VNG", opencv_imgproc.COLOR_BayerGB2BGR_VNG);
        codes.put("COLOR_BayerRG2BGR_VNG", opencv_imgproc.COLOR_BayerRG2BGR_VNG);
        codes.put("COLOR_BayerGR2BGR_VNG", opencv_imgproc.COLOR_BayerGR2BGR_VNG);
        codes.put("COLOR_BayerBG2RGB_VNG", opencv_imgproc.COLOR_BayerBG2RGB_VNG);
        codes.put("COLOR_BayerGB2RGB_VNG", opencv_imgproc.COLOR_BayerGB2RGB_VNG);
        codes.put("COLOR_BayerRG2RGB_VNG", opencv_imgproc.COLOR_BayerRG2RGB_VNG);
        codes.put("COLOR_BayerGR2RGB_VNG", opencv_imgproc.COLOR_BayerGR2RGB_VNG);
        codes.put("COLOR_BayerBG2BGR_EA", opencv_imgproc.COLOR_BayerBG2BGR_EA);
        codes.put("COLOR_BayerGB2BGR_EA", opencv_imgproc.COLOR_BayerGB2BGR_EA);
        codes.put("COLOR_BayerRG2BGR_EA", opencv_imgproc.COLOR_BayerRG2BGR_EA);
        codes.put("COLOR_BayerGR2BGR_EA", opencv_imgproc.COLOR_BayerGR2BGR_EA);
        codes.put("COLOR_BayerBG2RGB_EA", opencv_imgproc.COLOR_BayerBG2RGB_EA);
        codes.put("COLOR_BayerGB2RGB_EA", opencv_imgproc.COLOR_BayerGB2RGB_EA);
        codes.put("COLOR_BayerRG2RGB_EA", opencv_imgproc.COLOR_BayerRG2RGB_EA);
        codes.put("COLOR_BayerGR2RGB_EA", opencv_imgproc.COLOR_BayerGR2RGB_EA);
        codes.put("COLOR_BayerBG2BGRA", opencv_imgproc.COLOR_BayerBG2BGRA);
        codes.put("COLOR_BayerGB2BGRA", opencv_imgproc.COLOR_BayerGB2BGRA);
        codes.put("COLOR_BayerRG2BGRA", opencv_imgproc.COLOR_BayerRG2BGRA);
        codes.put("COLOR_BayerGR2BGRA", opencv_imgproc.COLOR_BayerGR2BGRA);
        codes.put("COLOR_BayerBG2RGBA", opencv_imgproc.COLOR_BayerBG2RGBA);
        codes.put("COLOR_BayerGB2RGBA", opencv_imgproc.COLOR_BayerGB2RGBA);
        codes.put("COLOR_BayerRG2RGBA", opencv_imgproc.COLOR_BayerRG2RGBA);
        codes.put("COLOR_BayerGR2RGBA", opencv_imgproc.COLOR_BayerGR2RGBA);
        return Collections.unmodifiableMap(codes);
    }

    byte[] encodeMat(Mat matImage, String imageType) {
        return encodeMat(matImage, imageType, null);
    }

    private byte[] encodeMat(Mat matImage, String imageType, ByteArrayOutputStream reusableBuffer) {
        if ((matImage == null) || matImage.empty()) {
            return null;
        }
        String ext = ((imageType == null) || imageType.isEmpty())
                ? "bmp"
                : imageType.trim().toLowerCase(Locale.ROOT);
        if ("jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext) || "bmp".equals(ext)) {
            String dotExt = "jpeg".equals(ext) ? ".jpg" : ("." + ext);
            try (BytePointer encodedBuf = new BytePointer()) {
                boolean ok;
                if (".jpg".equals(dotExt)) {
                    try (IntPointer params = new IntPointer(
                            opencv_imgcodecs.IMWRITE_JPEG_QUALITY, jpegQuality_)) {
                        ok = opencv_imgcodecs.imencode(dotExt, matImage, encodedBuf, params);
                    }
                } else {
                    ok = opencv_imgcodecs.imencode(dotExt, matImage, encodedBuf);
                }
                if (ok) {
                    long len = encodedBuf.limit();
                    if ((len > 0L) && (len <= Integer.MAX_VALUE)) {
                        encodedBuf.position(0L);
                        byte[] out = new byte[(int) len];
                        encodedBuf.get(out);
                        return out;
                    }
                }
            }
        }

        BufferedImage bufferedImage = Java2DFrameUtils.toBufferedImage(matImage);
        if (bufferedImage == null) {
            return null;
        }
        try {
            ByteArrayOutputStream baos = (reusableBuffer != null)
                    ? reusableBuffer
                    : new ByteArrayOutputStream();
            baos.reset();
            ImageIO.write(bufferedImage, ext, baos);
            return (baos.size() > 0) ? baos.toByteArray() : null;
        } catch (IOException ex) {
            writeException(ex);
            return null;
        } finally {
            if (reusableBuffer != null) {
                reusableBuffer.reset();
            }
            bufferedImage.flush();
        }
    }

    private boolean grabMatFromGrabber(OpenCVFrameGrabber webcam, Mat dst, int flushCount)
            throws FrameGrabber.Exception {
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.grabMat(dst, flushCount);
        }
        for (int i = 0; i < flushCount; i++) {
            webcam.grab();
        }
        Frame frame = webcam.grab();
        if ((frame == null) || (frame.image == null)) {
            return false;
        }
        try (OpenCVFrameConverter.ToMat converter = new OpenCVFrameConverter.ToMat()) {
            Mat converted = converter.convert(frame);
            if ((converted == null) || converted.empty()) {
                return false;
            }
            converted.copyTo(dst);
            return !dst.empty();
        }
    }

    private String getActiveBackendQuietly() {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam instanceof DirectVideoCaptureGrabber direct) {
            return direct.getActiveBackendName();
        }
        return null;
    }

    private String getActiveFourccQuietly() {
        OpenCVFrameGrabber webcam = webcam_;
        if (webcam == null) {
            return null;
        }
        String fmt = webcam.getFormat();
        if (fmt == null) {
            return null;
        }
        String trimmed = fmt.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isValidFourcc(String fourcc) {
        if ((fourcc == null) || (fourcc.length() != 4)) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            char c = fourcc.charAt(i);
            if ((c < 0x20) || (c > 0x7E)) {
                return false;
            }
        }
        return true;
    }

    private static String canonicalPropertyName(String name) {
        if ((name == null) || name.trim().isEmpty()) {
            return null;
        }
        return CAMERA_PROPERTY_ALIASES.get(name.trim().toLowerCase(Locale.ROOT));
    }

    private Double readLivePropertyQuietly(OpenCVFrameGrabber webcam, int propId) {
        if (webcam == null) {
            return null;
        }
        double value = (webcam instanceof DirectVideoCaptureGrabber direct)
                ? direct.getProperty(propId)
                : webcam.getOption(propId);
        return Double.isFinite(value) ? value : null;
    }

    private JsonObject buildConfiguredPropertiesJson() {
        JsonObject obj = new JsonObject();
        synchronized (configuredProperties_) {
            for (Map.Entry<String, Double> entry : configuredProperties_.entrySet()) {
                obj.addProperty(entry.getKey(), entry.getValue());
            }
        }
        return obj;
    }

    private JsonObject buildLivePropertiesJson(OpenCVFrameGrabber webcam) {
        if (webcam == null) {
            return null;
        }
        JsonObject live = new JsonObject();
        for (Map.Entry<String, Integer> entry : CAMERA_PROPERTIES.entrySet()) {
            Double value = readLivePropertyQuietly(webcam, entry.getValue());
            if (value != null) {
                live.addProperty(entry.getKey(), value);
            }
        }
        return live;
    }

    private Double readFiniteOptionalDouble(JsonObject opts, String key) {
        if (!opts.has(key) || opts.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = opts.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(
                    I18N.get(this, "webcam.propertyValue.incorrect", key, el));
        }
        double value = el.getAsDouble();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(
                    I18N.get(this, "webcam.propertyValue.incorrect", key, el));
        }
        return value;
    }

    private static double nanosToMillis(long nanos) {
        return roundTenths(nanos / 1_000_000.0d);
    }

    private static double roundTenths(double value) {
        return Math.round(value * 10.0d) / 10.0d;
    }

    private static Map<String, Integer> createBackends() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("ANY", opencv_videoio.CAP_ANY);
        map.put("DSHOW", opencv_videoio.CAP_DSHOW);
        map.put("MSMF", opencv_videoio.CAP_MSMF);
        map.put("V4L2", opencv_videoio.CAP_V4L2);
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, Integer> createCameraProperties() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("autoExposure", opencv_videoio.CAP_PROP_AUTO_EXPOSURE);
        map.put("exposure", opencv_videoio.CAP_PROP_EXPOSURE);
        map.put("autoWhiteBalance", opencv_videoio.CAP_PROP_AUTO_WB);
        map.put("whiteBalance", opencv_videoio.CAP_PROP_WB_TEMPERATURE);
        map.put("gain", opencv_videoio.CAP_PROP_GAIN);
        map.put("brightness", opencv_videoio.CAP_PROP_BRIGHTNESS);
        map.put("contrast", opencv_videoio.CAP_PROP_CONTRAST);
        map.put("saturation", opencv_videoio.CAP_PROP_SATURATION);
        map.put("sharpness", opencv_videoio.CAP_PROP_SHARPNESS);
        map.put("gamma", opencv_videoio.CAP_PROP_GAMMA);
        map.put("autoFocus", opencv_videoio.CAP_PROP_AUTOFOCUS);
        map.put("focus", opencv_videoio.CAP_PROP_FOCUS);
        map.put("backlight", opencv_videoio.CAP_PROP_BACKLIGHT);
        map.put("bufferSize", opencv_videoio.CAP_PROP_BUFFERSIZE);
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, String> createCameraPropertyAliases() {
        Map<String, String> aliases = new LinkedHashMap<>();
        for (String key : CAMERA_PROPERTIES.keySet()) {
            aliases.put(key.toLowerCase(Locale.ROOT), key);
        }
        return Collections.unmodifiableMap(aliases);
    }
}
