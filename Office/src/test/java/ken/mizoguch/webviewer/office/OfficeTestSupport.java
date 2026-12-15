package ken.mizoguch.webviewer.office;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import javafx.concurrent.Worker.State;
import javafx.scene.image.Image;
import javafx.scene.web.WebEngine;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;

final class OfficeTestSupport {

    private OfficeTestSupport() {
    }

    static Office newOffice(Path webPath) {
        return newOffice(webPath, new AtomicReference<>(Locale.US), true, null);
    }

    static Office newOffice(Path webPath, AtomicReference<Locale> localeRef) {
        return newOffice(webPath, localeRef, true, null);
    }

    static Office newOffice(Path webPath, boolean localOrigin, MacroComBridge comBridge) {
        return newOffice(webPath, new AtomicReference<>(Locale.US), localOrigin, comBridge);
    }

    static Office newOffice(
            Path webPath, AtomicReference<Locale> localeRef, boolean localOrigin, MacroComBridge comBridge) {
        Office office = new Office(comBridge);
        office.initialize(new HostStub(webPath, localeRef, localOrigin));
        return office;
    }

    static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    static Path writeSamplePng(Path target, int width, int height) throws IOException {
        Files.createDirectories(target.getParent());
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(0x2B, 0x57, 0x9A));
            g.fillRect(0, 0, width, height);
            g.setColor(Color.WHITE);
            g.fillOval(width / 4, height / 4, width / 2, height / 2);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        Files.write(target, bos.toByteArray());
        return target;
    }

    static final class HostStub implements WebViewerPlugin {

        private final Path webPath_;
        private final AtomicReference<Locale> locale_;
        private final boolean localOrigin_;

        HostStub(Path webPath, AtomicReference<Locale> locale) {
            this(webPath, locale, true);
        }

        HostStub(Path webPath, AtomicReference<Locale> locale, boolean localOrigin) {
            webPath_ = webPath;
            locale_ = locale;
            localOrigin_ = localOrigin;
        }

        @Override
        public boolean isLocalOrigin() {
            return localOrigin_;
        }

        @Override
        public void initialize(WebViewerPlugin webViewer) {
        }

        @Override
        public String functionName() {
            return "host";
        }

        @Override
        public void state(State state) {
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
            return List.of();
        }

        @Override
        public WebEngine webEngine() {
            return null;
        }

        @Override
        public Path webPath() {
            return webPath_;
        }

        @Override
        public void writeStackTrace(String name, Throwable throwable) {
        }

        @Override
        public void write(String name, String msg, boolean err) {
        }

        @Override
        public Locale locale() {
            return locale_.get();
        }
    }
}
