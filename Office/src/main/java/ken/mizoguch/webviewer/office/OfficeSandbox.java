package ken.mizoguch.webviewer.office;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import ken.mizoguch.webviewer.plugin.kit.SandboxPath;
import org.apache.poi.common.usermodel.PictureType;

/**
 * Path sandboxing, extension validation, bounded file size enforcement, image inspection,
 * and atomic file writing for {@link Office}.
 */
final class OfficeSandbox {

    static final long MAX_INPUT_BYTES = 32L * 1024L * 1024L;
    static final long MAX_IMAGE_BYTES = 16L * 1024L * 1024L;
    static final int MAX_TEXT_CHARS = 2 * 1024 * 1024;

    @FunctionalInterface
    interface CheckedConsumer<T> {
        void accept(T value) throws IOException;
    }

    record ImageData(
            Path path,
            byte[] bytes,
            PictureType pictureType,
            String extension,
            int widthPx,
            int heightPx) {
    }

    private OfficeSandbox() {
    }

    static Path resolveReadFile(Path webPath, String rawPath, String... allowedExtensions) throws IOException {
        Path resolved = resolveSandboxed(webPath, rawPath);
        validateExtension(resolved, rawPath, allowedExtensions);
        if (!Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(resolved)) {
            throw new IOException(OfficeI18n.get("office.sandbox.fileNotFound", rawPath));
        }
        long size = Files.size(resolved);
        if (size > MAX_INPUT_BYTES) {
            throw new IOException(OfficeI18n.get("office.sandbox.exceedsMaxBytes", rawPath, MAX_INPUT_BYTES));
        }
        return resolved;
    }

    static Path resolveWriteFile(Path webPath, String rawPath, String... allowedExtensions) throws IOException {
        Path resolved = resolveSandboxed(webPath, rawPath);
        validateExtension(resolved, rawPath, allowedExtensions);
        Path webRoot = webPath.toAbsolutePath().normalize();
        if (resolved.equals(webRoot) || Files.isDirectory(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", rawPath));
        }
        return resolved;
    }

    static Path resolveOutputDirectory(Path webPath, String rawDir) throws IOException {
        Path resolved = resolveSandboxed(webPath, rawDir);
        Path webRoot = webPath.toAbsolutePath().normalize();
        if (resolved.equals(webRoot)) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", rawDir));
        }
        if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", rawDir));
        }
        Files.createDirectories(resolved);
        return resolved;
    }

    static Path resolveReadOrNewWriteFile(Path webPath, String rawPath, String... allowedExtensions) throws IOException {
        Path resolved = resolveWriteFile(webPath, rawPath, allowedExtensions);
        if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(resolved)) {
                throw new IOException(OfficeI18n.get("office.sandbox.notRegularFile", rawPath));
            }
            long size = Files.size(resolved);
            if (size > MAX_INPUT_BYTES) {
                throw new IOException(OfficeI18n.get("office.sandbox.exceedsMaxBytes", rawPath, MAX_INPUT_BYTES));
            }
        }
        return resolved;
    }

    static ImageData resolveImageFile(Path webPath, String rawPath) throws IOException {
        Path resolved = resolveSandboxed(webPath, rawPath);
        if (!Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(resolved)) {
            throw new IOException(OfficeI18n.get("office.sandbox.fileNotFound", rawPath));
        }
        long size = Files.size(resolved);
        if (size > MAX_IMAGE_BYTES) {
            throw new IOException(OfficeI18n.get("office.sandbox.exceedsMaxBytes", rawPath, MAX_IMAGE_BYTES));
        }
        byte[] bytes = Files.readAllBytes(resolved);
        String ext = extensionOf(resolved);
        PictureType type = detectPictureType(bytes, ext, rawPath);
        int widthPx = 0;
        int heightPx = 0;
        try (InputStream in = Files.newInputStream(resolved)) {
            BufferedImage img = ImageIO.read(in);
            if (img == null) {
                throw new IOException(OfficeI18n.get("office.image.invalid", rawPath));
            }
            widthPx = img.getWidth();
            heightPx = img.getHeight();
        }
        if ((widthPx <= 0) || (heightPx <= 0)) {
            throw new IOException(OfficeI18n.get("office.image.invalid", rawPath));
        }
        return new ImageData(resolved, bytes, type, ext, widthPx, heightPx);
    }

    static String extensionOf(Path path) {
        String name = (path.getFileName() != null) ? path.getFileName().toString() : "";
        int dot = name.lastIndexOf('.');
        return (dot >= 0) ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    static String relativeDisplayPath(Path webPath, Path resolved) {
        if ((webPath == null) || (resolved == null)) {
            return (resolved != null) ? resolved.toString() : "";
        }
        Path root = webPath.toAbsolutePath().normalize();
        Path norm = resolved.toAbsolutePath().normalize();
        if (norm.startsWith(root)) {
            return root.relativize(norm).toString().replace('\\', '/');
        }
        return norm.toString();
    }

    static void atomicWrite(Path target, CheckedConsumer<OutputStream> writer) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", target.toString()));
        }
        Files.createDirectories(parent);
        String baseName = (normalized.getFileName() != null) ? normalized.getFileName().toString() : "office";
        Path temp = Files.createTempFile(parent, "." + baseName + ".", ".tmp");
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                writer.accept(out);
            }
            if (Files.isSymbolicLink(normalized)) {
                throw new IOException(OfficeI18n.get("office.path.incorrect", normalized.toString()));
            }
            try {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of failed temp write.
                }
            }
        }
    }

    private static Path resolveSandboxed(Path webPath, String rawPath) throws IOException {
        if (webPath == null) {
            throw new IOException(OfficeI18n.get("office.sandbox.uninitialized"));
        }
        if ((rawPath == null) || rawPath.trim().isEmpty()) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", String.valueOf(rawPath)));
        }
        Path resolved = SandboxPath.resolve(webPath, webPath, rawPath);
        if ((resolved == null) || isProtectedPluginsPath(webPath, resolved)) {
            throw new IOException(OfficeI18n.get("office.path.incorrect", rawPath));
        }
        return resolved;
    }

    private static boolean isProtectedPluginsPath(Path webPath, Path file) {
        if ((webPath == null) || (file == null)) {
            return true;
        }
        Path normalized = file.toAbsolutePath().normalize();
        Path pluginsDir = webPath.toAbsolutePath().normalize().resolve("plugins").normalize();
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

    private static void validateExtension(Path resolved, String rawPath, String... allowedExtensions)
            throws IOException {
        if ((allowedExtensions == null) || (allowedExtensions.length == 0)) {
            return;
        }
        String ext = extensionOf(resolved);
        for (String allowed : allowedExtensions) {
            if (ext.equalsIgnoreCase(allowed)) {
                return;
            }
        }
        throw new IOException(OfficeI18n.get("office.sandbox.unsupportedExtension",
                rawPath, String.join(", ", Arrays.asList(allowedExtensions))));
    }

    private static PictureType detectPictureType(byte[] bytes, String ext, String rawPath) throws IOException {
        if ((bytes.length >= 8)
                && (bytes[0] == (byte) 0x89) && (bytes[1] == 0x50)
                && (bytes[2] == 0x4E) && (bytes[3] == 0x47)) {
            return PictureType.PNG;
        }
        if ((bytes.length >= 3)
                && (bytes[0] == (byte) 0xFF) && (bytes[1] == (byte) 0xD8) && (bytes[2] == (byte) 0xFF)) {
            return PictureType.JPEG;
        }
        if ((bytes.length >= 6)
                && (bytes[0] == 'G') && (bytes[1] == 'I') && (bytes[2] == 'F')) {
            return PictureType.GIF;
        }
        if ((bytes.length >= 2)
                && (bytes[0] == 'B') && (bytes[1] == 'M')) {
            return PictureType.BMP;
        }
        return switch (ext) {
            case "png" -> PictureType.PNG;
            case "jpg", "jpeg" -> PictureType.JPEG;
            case "gif" -> PictureType.GIF;
            case "bmp" -> PictureType.BMP;
            default -> throw new IOException(OfficeI18n.get("office.image.unsupportedFormat", rawPath));
        };
    }
}
