package ken.mizoguch.webviewer.webcam;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;
import org.bytedeco.javacv.OpenCVFrameConverter;
import org.bytedeco.javacv.OpenCVFrameGrabber;
import org.bytedeco.opencv.global.opencv_videoio;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_videoio.VideoCapture;
import org.bytedeco.opencv.opencv_videoio.VideoWriter;

/**
 * Direct {@link VideoCapture}-backed grabber extending {@link OpenCVFrameGrabber} with explicit
 * backend selection, fail-fast open, low-latency {@code read()} without stale pre-grab buffering,
 * UVC-ordered property initialization, and zero-copy {@link Mat} burst/flush operations.
 *
 * @author mizoguch_ken
 */
class DirectVideoCaptureGrabber extends OpenCVFrameGrabber {

    private static final int WARMUP_MAX_ATTEMPTS = 20;
    private static final long WARMUP_RETRY_MILLIS = 25L;
    private static final Set<Integer> AUTO_MODE_PROPS = Set.of(
            opencv_videoio.CAP_PROP_AUTO_EXPOSURE,
            opencv_videoio.CAP_PROP_AUTO_WB,
            opencv_videoio.CAP_PROP_AUTOFOCUS);

    private final int deviceNumber_;
    private final int apiPreference_;
    private final String fourcc_;
    private final Integer bufferSize_;
    private final Map<Integer, Double> initialProperties_;
    private final Object captureLock_ = new Object();
    private final OpenCVFrameConverter.ToMat converter_ = new OpenCVFrameConverter.ToMat();

    private volatile Boolean autoExposure_;
    private volatile Boolean autoWhiteBalance_;
    private volatile Boolean autoFocus_;

    private VideoCapture capture_;
    private Mat frameMat_;

    protected DirectVideoCaptureGrabber(int deviceNumber) {
        this(deviceNumber, opencv_videoio.CAP_ANY, null, null, null, null, null, null);
    }

    DirectVideoCaptureGrabber(
            int deviceNumber,
            int apiPreference,
            String fourcc,
            Integer bufferSize,
            Map<Integer, Double> initialProperties,
            Boolean autoExposure,
            Boolean autoWhiteBalance,
            Boolean autoFocus) {
        super(deviceNumber);
        deviceNumber_ = deviceNumber;
        apiPreference_ = apiPreference;
        fourcc_ = fourcc;
        bufferSize_ = bufferSize;
        initialProperties_ = ((initialProperties == null) || initialProperties.isEmpty())
                ? Map.of()
                : new LinkedHashMap<>(initialProperties);
        autoExposure_ = autoExposure;
        autoWhiteBalance_ = autoWhiteBalance;
        autoFocus_ = autoFocus;
    }

    @Override
    public void start() throws FrameGrabber.Exception {
        OpenCVFrameGrabber.tryLoad();
        synchronized (captureLock_) {
            releaseCaptureLocked();

            VideoCapture opened = (apiPreference_ != opencv_videoio.CAP_ANY)
                    ? new VideoCapture(deviceNumber_, apiPreference_)
                    : new VideoCapture(deviceNumber_);
            if (!opened.isOpened()) {
                opened.release();
                opened.close();
                throw new FrameGrabber.Exception(
                        "Could not open camera device " + deviceNumber_);
            }
            capture_ = opened;

            try {
                // Apply FourCC before dimensions/FPS so UVC drivers negotiate compressed modes properly.
                applyFourccLocked(opened, fourcc_);

                int width = super.getImageWidth();
                if (width > 0) {
                    opened.set(opencv_videoio.CAP_PROP_FRAME_WIDTH, width);
                }
                int height = super.getImageHeight();
                if (height > 0) {
                    opened.set(opencv_videoio.CAP_PROP_FRAME_HEIGHT, height);
                }
                double fps = super.getFrameRate();
                if (fps > 0.0d) {
                    opened.set(opencv_videoio.CAP_PROP_FPS, fps);
                }
                if ((bufferSize_ != null) && (bufferSize_ > 0)) {
                    opened.set(opencv_videoio.CAP_PROP_BUFFERSIZE, bufferSize_);
                }

                // Disable/configure auto modes before writing manual exposure/WB/focus values.
                if (autoExposure_ != null) {
                    applyAutoExposureLocked(opened, autoExposure_);
                }
                if (autoWhiteBalance_ != null) {
                    opened.set(opencv_videoio.CAP_PROP_AUTO_WB,
                            autoWhiteBalance_ ? 1.0d : 0.0d);
                }
                if (autoFocus_ != null) {
                    opened.set(opencv_videoio.CAP_PROP_AUTOFOCUS,
                            autoFocus_ ? 1.0d : 0.0d);
                }

                for (Map.Entry<Integer, Double> entry : initialProperties_.entrySet()) {
                    if (AUTO_MODE_PROPS.contains(entry.getKey())) {
                        opened.set(entry.getKey(), entry.getValue());
                    }
                }
                for (Map.Entry<Integer, Double> entry : initialProperties_.entrySet()) {
                    if (!AUTO_MODE_PROPS.contains(entry.getKey())) {
                        opened.set(entry.getKey(), entry.getValue());
                    }
                }

                frameMat_ = new Mat();
                boolean readOk = false;
                for (int attempt = 0; attempt < WARMUP_MAX_ATTEMPTS; attempt++) {
                    if (!opened.isOpened()) {
                        break;
                    }
                    if (opened.read(frameMat_) && !frameMat_.empty()) {
                        readOk = true;
                        break;
                    }
                    try {
                        TimeUnit.MILLISECONDS.sleep(WARMUP_RETRY_MILLIS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (!readOk) {
                    throw new FrameGrabber.Exception(
                            "read() Error: Could not read frame in start().");
                }
            } catch (FrameGrabber.Exception ex) {
                releaseCaptureLocked();
                throw ex;
            } catch (RuntimeException ex) {
                releaseCaptureLocked();
                throw new FrameGrabber.Exception("Failed to initialize camera device.", ex);
            }
        }
    }

    @Override
    public void stop() throws FrameGrabber.Exception {
        synchronized (captureLock_) {
            releaseCaptureLocked();
        }
    }

    @Override
    public void release() throws FrameGrabber.Exception {
        stop();
    }

    @Override
    public Frame grab() throws FrameGrabber.Exception {
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                throw new FrameGrabber.Exception(
                        "retrieve() Error: Could not retrieve frame. (Has start() been called?)");
            }
            if (frameMat_ == null) {
                frameMat_ = new Mat();
            }
            if (!capture_.read(frameMat_) || frameMat_.empty()) {
                throw new FrameGrabber.Exception(
                        "read() Error: Could not read frame from camera.");
            }
            return converter_.convert(frameMat_);
        }
    }

    /**
     * Flushes {@code flushCount} buffered frames via lightweight {@code grab()} without decoding,
     * then reads and decodes one fresh frame directly into {@code dst}.
     */
    boolean grabMat(Mat dst, int flushCount) throws FrameGrabber.Exception {
        if (dst == null) {
            return false;
        }
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                throw new FrameGrabber.Exception("Camera device is not open.");
            }
            for (int i = 0; i < flushCount; i++) {
                capture_.grab();
            }
            return capture_.read(dst) && !dst.empty();
        }
    }

    /**
     * Discards up to {@code count} buffered frames via {@code VideoCapture.grab()} without decoding.
     */
    int flushFrames(int count) throws FrameGrabber.Exception {
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                throw new FrameGrabber.Exception("Camera device is not open.");
            }
            int flushed = 0;
            for (int i = 0; i < count; i++) {
                if (capture_.grab()) {
                    flushed++;
                }
            }
            return flushed;
        }
    }

    boolean setAutoExposure(boolean enabled) {
        autoExposure_ = enabled;
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                return false;
            }
            return applyAutoExposureLocked(capture_, enabled);
        }
    }

    boolean setAutoWhiteBalance(boolean enabled) {
        autoWhiteBalance_ = enabled;
        return setProperty(opencv_videoio.CAP_PROP_AUTO_WB, enabled ? 1.0d : 0.0d);
    }

    boolean setAutoFocus(boolean enabled) {
        autoFocus_ = enabled;
        return setProperty(opencv_videoio.CAP_PROP_AUTOFOCUS, enabled ? 1.0d : 0.0d);
    }

    boolean setProperty(int propId, double value) {
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                return false;
            }
            return capture_.set(propId, value);
        }
    }

    double getProperty(int propId) {
        synchronized (captureLock_) {
            if ((capture_ == null) || !capture_.isOpened()) {
                return Double.NaN;
            }
            return capture_.get(propId);
        }
    }

    String getActiveBackendName() {
        synchronized (captureLock_) {
            return activeBackendNameLocked(capture_);
        }
    }

    @Override
    public double getOption(int key) {
        synchronized (captureLock_) {
            if ((capture_ != null) && capture_.isOpened()) {
                return capture_.get(key);
            }
        }
        String stored = super.getOption(Integer.toString(key));
        if (stored != null) {
            try {
                return Double.parseDouble(stored);
            } catch (NumberFormatException ignored) {
            }
        }
        Double initial = initialProperties_.get(key);
        return (initial != null) ? initial : Double.NaN;
    }

    @Override
    public void setOption(int key, double value) {
        super.setOption(Integer.toString(key), Double.toString(value));
        setProperty(key, value);
    }

    @Override
    public int getImageWidth() {
        synchronized (captureLock_) {
            if ((capture_ != null) && capture_.isOpened()) {
                return (int) Math.round(capture_.get(opencv_videoio.CAP_PROP_FRAME_WIDTH));
            }
        }
        return super.getImageWidth();
    }

    @Override
    public int getImageHeight() {
        synchronized (captureLock_) {
            if ((capture_ != null) && capture_.isOpened()) {
                return (int) Math.round(capture_.get(opencv_videoio.CAP_PROP_FRAME_HEIGHT));
            }
        }
        return super.getImageHeight();
    }

    @Override
    public double getFrameRate() {
        synchronized (captureLock_) {
            if ((capture_ != null) && capture_.isOpened()) {
                return capture_.get(opencv_videoio.CAP_PROP_FPS);
            }
        }
        return super.getFrameRate();
    }

    @Override
    public String getFormat() {
        synchronized (captureLock_) {
            if ((capture_ != null) && capture_.isOpened()) {
                int fourcc = (int) Math.round(capture_.get(opencv_videoio.CAP_PROP_FOURCC));
                if (fourcc != 0) {
                    char c0 = (char) (fourcc & 0xFF);
                    char c1 = (char) ((fourcc >>> 8) & 0xFF);
                    char c2 = (char) ((fourcc >>> 16) & 0xFF);
                    char c3 = (char) ((fourcc >>> 24) & 0xFF);
                    return "" + c0 + c1 + c2 + c3;
                }
            }
        }
        return super.getFormat();
    }

    private void releaseCaptureLocked() {
        if (frameMat_ != null) {
            frameMat_.release();
            frameMat_.close();
            frameMat_ = null;
        }
        if (capture_ != null) {
            capture_.release();
            capture_.close();
            capture_ = null;
        }
    }

    private static void applyFourccLocked(VideoCapture capture, String fourcc) {
        if ((fourcc == null) || (fourcc.length() != 4)) {
            return;
        }
        int code = VideoWriter.fourcc(
                (byte) fourcc.charAt(0),
                (byte) fourcc.charAt(1),
                (byte) fourcc.charAt(2),
                (byte) fourcc.charAt(3));
        capture.set(opencv_videoio.CAP_PROP_FOURCC, code);
    }

    private static boolean applyAutoExposureLocked(VideoCapture capture, boolean enabled) {
        String backend = activeBackendNameLocked(capture);
        String upper = (backend == null) ? "" : backend.toUpperCase(Locale.ROOT);
        double primary;
        double fallback;
        if ("DSHOW".equals(upper)) {
            primary = enabled ? 0.75d : 0.25d;
            fallback = enabled ? 1.0d : 0.0d;
        } else if ("V4L".equals(upper) || "V4L2".equals(upper)) {
            primary = enabled ? 3.0d : 1.0d;
            fallback = enabled ? 0.75d : 0.25d;
        } else {
            primary = enabled ? 1.0d : 0.0d;
            fallback = enabled ? 0.75d : 0.25d;
        }
        if (capture.set(opencv_videoio.CAP_PROP_AUTO_EXPOSURE, primary)) {
            return true;
        }
        return capture.set(opencv_videoio.CAP_PROP_AUTO_EXPOSURE, fallback);
    }

    private static String activeBackendNameLocked(VideoCapture capture) {
        if ((capture == null) || !capture.isOpened()) {
            return null;
        }
        try (BytePointer ptr = capture.getBackendName()) {
            return (ptr != null) ? ptr.getString() : null;
        }
    }
}
