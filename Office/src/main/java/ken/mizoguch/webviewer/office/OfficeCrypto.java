package ken.mizoguch.webviewer.office;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import org.apache.poi.poifs.crypt.Decryptor;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

/**
 * Password-based Agile OOXML encryption and decryption helpers ({@code .xlsx}, {@code .xlsm},
 * {@code .docx}, {@code .docm}, {@code .pptx}, {@code .pptm}).
 */
final class OfficeCrypto {

    private static final int BUFFER_SIZE = 8192;

    private OfficeCrypto() {
    }

    static JsonObject encrypt(Path webPath, String srcPath, String password, String outPath) throws IOException {
        if ((password == null) || password.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.crypto.emptyPassword"));
        }
        Path source = OfficeSandbox.resolveReadFile(
                webPath, srcPath, "xlsx", "xlsm", "docx", "docm", "pptx", "pptm");
        String srcExt = OfficeSandbox.extensionOf(source);
        Path target = ((outPath != null) && !outPath.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, outPath, srcExt)
                : source;

        if (!isZipFile(source)) {
            throw new IOException(OfficeI18n.get("office.crypto.alreadyEncryptedOrInvalid", srcPath));
        }
        byte[] plainBytes = Files.readAllBytes(source);

        return OfficeClassLoader.runIO(() -> {
            try (POIFSFileSystem fs = new POIFSFileSystem()) {
                EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
                Encryptor encryptor = info.getEncryptor();
                encryptor.confirmPassword(password);
                try (OutputStream encOut = encryptor.getDataStream(fs)) {
                    encOut.write(plainBytes);
                }
                OfficeSandbox.atomicWrite(target, fs::writeFilesystem);
            } catch (GeneralSecurityException ex) {
                throw new IOException(OfficeI18n.get("office.crypto.failed", ex.getMessage()), ex);
            }

            JsonObject out = OfficeJson.ok();
            out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
            out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
            out.addProperty("encrypted", true);
            out.addProperty("encryptionMode", "agile");
            return out;
        });
    }

    static JsonObject decrypt(Path webPath, String srcPath, String password, String outPath) throws IOException {
        if ((password == null) || password.isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.crypto.emptyPassword"));
        }
        Path source = OfficeSandbox.resolveReadFile(
                webPath, srcPath, "xlsx", "xlsm", "docx", "docm", "pptx", "pptm");
        String srcExt = OfficeSandbox.extensionOf(source);
        Path target = ((outPath != null) && !outPath.trim().isEmpty())
                ? OfficeSandbox.resolveWriteFile(webPath, outPath, srcExt)
                : source;

        byte[] plainBytes = decryptBytes(source, password);
        OfficeSandbox.atomicWrite(target, out -> out.write(plainBytes));

        JsonObject out = OfficeJson.ok();
        out.addProperty("sourcePath", OfficeSandbox.relativeDisplayPath(webPath, source));
        out.addProperty("path", OfficeSandbox.relativeDisplayPath(webPath, target));
        out.addProperty("decrypted", true);
        out.addProperty("sizeBytes", plainBytes.length);
        return out;
    }

    static InputStream openStreamMaybeDecrypt(Path file, String password) throws IOException {
        if (!isOle2File(file)) {
            return Files.newInputStream(file);
        }
        if ((password == null) || password.isEmpty()) {
            throw new IOException(OfficeI18n.get("office.crypto.passwordRequired",
                    (file.getFileName() != null) ? file.getFileName().toString() : file.toString()));
        }
        return new ByteArrayInputStream(decryptBytes(file, password));
    }

    static byte[] decryptBytes(Path source, String password) throws IOException {
        if (!isOle2File(source)) {
            throw new IOException(OfficeI18n.get("office.crypto.notEncrypted",
                    (source.getFileName() != null) ? source.getFileName().toString() : source.toString()));
        }
        return OfficeClassLoader.runIO(() -> {
            try (InputStream fileIn = Files.newInputStream(source);
                    POIFSFileSystem fs = new POIFSFileSystem(fileIn)) {
                EncryptionInfo info = new EncryptionInfo(fs);
                Decryptor decryptor = Decryptor.getInstance(info);
                if (!decryptor.verifyPassword(password)) {
                    throw new IOException(OfficeI18n.get("office.crypto.invalidPassword"));
                }
                try (InputStream plainIn = decryptor.getDataStream(fs);
                        ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[BUFFER_SIZE];
                    long total = 0;
                    int read;
                    while ((read = plainIn.read(buf)) != -1) {
                        total += read;
                        if (total > OfficeSandbox.MAX_INPUT_BYTES) {
                            throw new IOException(OfficeI18n.get(
                                    "office.sandbox.exceedsMaxBytes", source.getFileName().toString(),
                                    OfficeSandbox.MAX_INPUT_BYTES));
                        }
                        bos.write(buf, 0, read);
                    }
                    return bos.toByteArray();
                }
            } catch (GeneralSecurityException ex) {
                throw new IOException(OfficeI18n.get("office.crypto.failed", ex.getMessage()), ex);
            }
        });
    }

    static boolean isZipFile(Path path) throws IOException {
        byte[] header = new byte[4];
        try (InputStream in = Files.newInputStream(path)) {
            int n = in.read(header);
            return (n == 4) && (header[0] == 0x50) && (header[1] == 0x4B)
                    && (header[2] == 0x03) && (header[3] == 0x04);
        }
    }

    static boolean isOle2File(Path path) throws IOException {
        byte[] header = new byte[8];
        try (InputStream in = Files.newInputStream(path)) {
            int n = in.read(header);
            return (n == 8)
                    && (header[0] == (byte) 0xD0) && (header[1] == (byte) 0xCF)
                    && (header[2] == 0x11) && (header[3] == (byte) 0xE0)
                    && (header[4] == (byte) 0xA1) && (header[5] == (byte) 0xB1)
                    && (header[6] == 0x1A) && (header[7] == (byte) 0xE1);
        }
    }
}
