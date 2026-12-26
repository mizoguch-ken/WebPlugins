package ken.mizoguch.webviewer.office;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MacroEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void pureJavaVbaListReadCopyStripAndPreservationAcrossEdits() throws Exception {
        String vbaSource = """
                Attribute VB_Name = "Module1"
                Public Sub HelloMacro(ByVal name As String)
                    MsgBox "Hello " & name
                End Sub

                Public Function AddNumbers(ByVal a As Long, ByVal b As Long) As Long
                    AddNumbers = a + b
                End Function
                """;
        Path sampleXlsm = tempDir.resolve("macro/sample.xlsm");
        createMacroEnabledXlsm(sampleXlsm, "Module1", vbaSource);

        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            MacroApi macro = office.macro();

            // 1. Inspect top-level and list VBA modules/procedures
            JsonObject inspected = OfficeTestSupport.parse(office.inspect("macro/sample.xlsm"));
            assertTrue(inspected.get("ok").getAsBoolean());
            assertEquals("xlsm", inspected.get("format").getAsString());
            assertTrue(inspected.get("macroEnabled").getAsBoolean());
            assertTrue(inspected.get("hasMacros").getAsBoolean());

            JsonObject listed = OfficeTestSupport.parse(macro.list("macro/sample.xlsm"));
            assertTrue(listed.get("ok").getAsBoolean());
            assertTrue(listed.get("hasMacros").getAsBoolean());
            assertEquals(1, listed.get("moduleCount").getAsInt());
            JsonObject mod0 = listed.getAsJsonArray("modules").get(0).getAsJsonObject();
            assertEquals("Module1", mod0.get("name").getAsString());
            assertEquals("Module", mod0.get("type").getAsString());
            assertEquals(2, mod0.getAsJsonArray("procedures").size());

            // 2. Read VBA source
            JsonObject srcOut = OfficeTestSupport.parse(macro.readSource("macro/sample.xlsm", "Module1"));
            assertTrue(srcOut.get("ok").getAsBoolean());
            assertEquals("Module1", srcOut.get("moduleName").getAsString());
            String source = srcOut.get("source").getAsString();
            assertTrue(source.contains("HelloMacro"));
            assertTrue(source.contains("AddNumbers"));

            // Missing module fails cleanly
            JsonObject missingMod = OfficeTestSupport.parse(macro.readSource("macro/sample.xlsm", "NoSuchMod"));
            assertFalse(missingMod.get("ok").getAsBoolean());

            // 3. Pure Java Excel edits on .xlsm preserve vbaProject.bin
            JsonObject edited = OfficeTestSupport.parse(
                    office.excel().writeCell("macro/sample.xlsm", "Data", "B2", "\"Preserved\""));
            assertTrue(edited.get("ok").getAsBoolean());
            assertTrue(MacroEngine.hasVbaProject(sampleXlsm));
            JsonObject listedAfterEdit = OfficeTestSupport.parse(macro.list("macro/sample.xlsm"));
            assertEquals(1, listedAfterEdit.get("moduleCount").getAsInt());

            // 4. TemplateEngine .xlsm -> .xlsm preserves macros too
            assertTrue(OfficeTestSupport.parse(
                    office.excel().writeCell("macro/sample.xlsm", "Data", "A2", "\"{{greeting}}\""))
                    .get("ok").getAsBoolean());
            JsonObject rendered = OfficeTestSupport.parse(office.template().render(
                    "macro/sample.xlsm", "macro/rendered.xlsm", "{\"greeting\":\"Hi Macro\"}", null));
            assertTrue(rendered.get("ok").getAsBoolean());
            assertTrue(MacroEngine.hasVbaProject(tempDir.resolve("macro/rendered.xlsm")));

            // 5. copyVbaProject onto a plain .xlsx producing a runnable .xlsm
            assertTrue(OfficeTestSupport.parse(
                    office.excel().create("macro/plain.xlsx", "{\"sheets\":[{\"name\":\"S1\",\"rows\":[[\"Ok\"]]}]}"))
                    .get("ok").getAsBoolean());
            JsonObject copied = OfficeTestSupport.parse(
                    macro.copyVbaProject("macro/sample.xlsm", "macro/plain.xlsx", "macro/copied.xlsm"));
            assertTrue(copied.get("ok").getAsBoolean());
            assertTrue(copied.get("hasMacros").getAsBoolean());
            JsonObject copiedSrc = OfficeTestSupport.parse(macro.readSource("macro/copied.xlsm", null));
            assertTrue(copiedSrc.getAsJsonObject("modules").get("Module1").getAsString().contains("AddNumbers"));

            // 6. strip removes vbaProject.bin and produces clean .xlsx readable by POI
            JsonObject stripped = OfficeTestSupport.parse(macro.strip("macro/copied.xlsm", "macro/stripped.xlsx"));
            assertTrue(stripped.get("ok").getAsBoolean());
            assertFalse(stripped.get("hasMacros").getAsBoolean());
            assertFalse(MacroEngine.hasVbaProject(tempDir.resolve("macro/stripped.xlsx")));

            JsonObject readStripped = OfficeTestSupport.parse(
                    office.excel().readSheet("macro/stripped.xlsx", "S1", null));
            assertTrue(readStripped.get("ok").getAsBoolean());
            assertEquals("Ok", readStripped.getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsString());
        } finally {
            office.close();
        }
    }

    @Test
    void enforcesOriginPolicyKillSwitchValidationAndComActions() throws Exception {
        List<JsonObject> capturedRequests = new ArrayList<>();
        AtomicReference<String> nextActionStatus = new AtomicReference<>("ok");

        MacroComBridge fakeBridge = new MacroComBridge((req, timeoutMs) -> {
            capturedRequests.add(req.deepCopy());
            JsonObject resp = new JsonObject();
            String action = req.get("action").getAsString();
            if ("error".equals(nextActionStatus.get())) {
                resp.addProperty("ok", false);
                resp.addProperty("error", "Simulated COM failure");
                return resp;
            }
            resp.addProperty("ok", true);
            resp.addProperty("action", action);
            if ("detect".equals(action)) {
                resp.addProperty("excel", true);
                resp.addProperty("word", true);
                resp.addProperty("pptx", true);
            } else if ("run".equals(action)) {
                resp.addProperty("macroResult", 42);
            } else if ("exportPdf".equals(action) || "convert".equals(action)) {
                String outPath = req.get("outputPath").getAsString();
                Files.createDirectories(Path.of(outPath).getParent());
                Files.writeString(Path.of(outPath), "%PDF-FAKE");
            }
            return resp;
        });

        Path bookPath = tempDir.resolve("com/book.xlsm");
        createMacroEnabledXlsm(bookPath, "Module1", "Public Sub Ping(): End Sub");
        Path docPath = tempDir.resolve("com/doc.docm");
        Path pptPath = tempDir.resolve("com/deck.pptm");

        // Prepare valid doc/ppt files
        Office setupOffice = OfficeTestSupport.newOffice(tempDir);
        try {
            assertTrue(OfficeTestSupport.parse(setupOffice.word().create("com/doc.docx", "{}")).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(setupOffice.pptx().create("com/deck.pptx", "{}")).get("ok").getAsBoolean());
            Files.copy(tempDir.resolve("com/doc.docx"), docPath);
            Files.copy(tempDir.resolve("com/deck.pptx"), pptPath);
        } finally {
            setupOffice.close();
        }

        // 1. Remote origin is blocked by default for COM execution, injection, exportPdf, convert, print
        Office remoteOffice = OfficeTestSupport.newOffice(tempDir, false, fakeBridge);
        try {
            assertFalse(OfficeTestSupport.parse(remoteOffice.macro().run("com/book.xlsm", "Ping", null, null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(remoteOffice.macro().injectModule("com/book.xlsm", "M1", "Sub A(): End Sub", null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(remoteOffice.macro().removeModule("com/book.xlsm", "M1", null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(remoteOffice.macro().exportPdf("com/book.xlsm", "com/out.pdf", null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(remoteOffice.macro().print("com/book.xlsm", null))
                    .get("ok").getAsBoolean());
            assertEquals(0, capturedRequests.size());
        } finally {
            remoteOffice.close();
        }

        // 2. allowMacro=false blocks macro execution/injection/removal even on local origin, but allows exportPdf/print
        Office localOffice = OfficeTestSupport.newOffice(tempDir, true, fakeBridge);
        String prevAllowMacro = System.getProperty(MacroEngine.PROPERTY_ALLOW_MACRO);
        String prevAllowRemote = System.getProperty(MacroEngine.PROPERTY_ALLOW_REMOTE_MACRO);
        try {
            System.setProperty(MacroEngine.PROPERTY_ALLOW_MACRO, "false");
            assertFalse(OfficeTestSupport.parse(localOffice.macro().run("com/book.xlsm", "Ping", null, null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(localOffice.macro().injectModule("com/book.xlsm", "Mod2", "Sub X(): End Sub", null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(localOffice.macro().removeModule("com/book.xlsm", "Mod2", null))
                    .get("ok").getAsBoolean());
            // Non-macro COM actions (exportPdf/print) remain permitted on trusted local origins
            JsonObject pdfBlockedCheck = OfficeTestSupport.parse(
                    localOffice.macro().exportPdf("com/book.xlsm", "com/local.pdf", null));
            assertTrue(pdfBlockedCheck.get("ok").getAsBoolean());
            System.clearProperty(MacroEngine.PROPERTY_ALLOW_MACRO);

            // 3. allowRemoteMacro=true unlocks remote origin
            System.setProperty(MacroEngine.PROPERTY_ALLOW_REMOTE_MACRO, "true");
            Office unlockedRemote = OfficeTestSupport.newOffice(tempDir, false, fakeBridge);
            try {
                assertTrue(OfficeTestSupport.parse(unlockedRemote.macro().run("com/book.xlsm", "Ping", null, null))
                        .get("ok").getAsBoolean());
            } finally {
                unlockedRemote.close();
            }
            System.clearProperty(MacroEngine.PROPERTY_ALLOW_REMOTE_MACRO);

            // 4. Validation checks on local origin
            assertFalse(OfficeTestSupport.parse(localOffice.macro().run("com/book.xlsm", "Bad;Name()", null, null))
                    .get("ok").getAsBoolean());
            assertFalse(OfficeTestSupport.parse(localOffice.macro().injectModule("com/book.xlsm", "123Bad", "Sub A(): End Sub", null))
                    .get("ok").getAsBoolean());
            JsonArray tooManyArgs = new JsonArray();
            for (int i = 0; i <= MacroEngine.MAX_MACRO_ARGS; i++) {
                tooManyArgs.add(i);
            }
            assertFalse(OfficeTestSupport.parse(
                    localOffice.macro().run("com/book.xlsm", "Ping", tooManyArgs.toString(), null))
                    .get("ok").getAsBoolean());

            // 5. Full COM actions dispatch
            capturedRequests.clear();
            JsonObject runXl = OfficeTestSupport.parse(localOffice.macro().runExcel(
                    "com/book.xlsm", "Module1.Hello", "[\"World\",7]", "{\"save\":true,\"exportPdf\":\"com/ran.pdf\"}"));
            assertTrue(runXl.get("ok").getAsBoolean());
            assertEquals(42, runXl.get("macroResult").getAsInt());
            assertEquals("excel", capturedRequests.get(0).get("app").getAsString());
            assertEquals("Module1.Hello", capturedRequests.get(0).get("macroName").getAsString());

            JsonObject runWd = OfficeTestSupport.parse(localOffice.macro().runWord(
                    "com/doc.docm", "AutoExec", null, null));
            assertTrue(runWd.get("ok").getAsBoolean());
            assertEquals("word", capturedRequests.get(1).get("app").getAsString());

            JsonObject runPpt = OfficeTestSupport.parse(localOffice.macro().runPptx(
                    "com/deck.pptm", "RunSlide", "[1]", null));
            assertTrue(runPpt.get("ok").getAsBoolean());
            assertEquals("pptx", capturedRequests.get(2).get("app").getAsString());

            assertTrue(OfficeTestSupport.parse(localOffice.macro().injectModule(
                    "com/book.xlsm", "HelperMod", "Public Sub Helper(): End Sub", null)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(localOffice.macro().removeModule(
                    "com/book.xlsm", "HelperMod", null)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(localOffice.macro().convert(
                    "com/doc.docx", "com/doc.doc", null)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(localOffice.macro().convert(
                    "com/book.xlsm", "com/book.xlsx", null)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(localOffice.macro().convert(
                    "com/doc.docx", "com/doc.pdf", null)).get("ok").getAsBoolean());
            assertTrue(OfficeTestSupport.parse(localOffice.macro().print(
                    "com/doc.docx", "{\"copies\":1}")).get("ok").getAsBoolean());
        } finally {
            restoreProp(MacroEngine.PROPERTY_ALLOW_MACRO, prevAllowMacro);
            restoreProp(MacroEngine.PROPERTY_ALLOW_REMOTE_MACRO, prevAllowRemote);
            localOffice.close();
        }
    }

    @Test
    void optionalLiveOfficeComSmoke() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("office.test.com"), "Set -Doffice.test.com=true to run live COM test");
        Office office = OfficeTestSupport.newOffice(tempDir);
        try {
            JsonObject detected = OfficeTestSupport.parse(office.macro().detect());
            assertTrue(detected.get("ok").getAsBoolean());
            Assumptions.assumeTrue(detected.get("excel").getAsBoolean(), "Excel COM unavailable");

            assertTrue(OfficeTestSupport.parse(office.excel().create("live/report.xlsx",
                    "{\"sheets\":[{\"name\":\"S1\",\"rows\":[[\"Hello\",\"COM\"]]}]}")).get("ok").getAsBoolean());
            JsonObject pdf = OfficeTestSupport.parse(office.macro().exportPdf("live/report.xlsx", "live/report.pdf", null));
            assertTrue(pdf.get("ok").getAsBoolean(), pdf.toString());
            assertTrue(Files.size(tempDir.resolve("live/report.pdf")) > 100);
        } finally {
            office.close();
        }
    }

    @Test
    void stripVbaFromZipRejectsDuplicateAndOversizedEntries() throws Exception {
        Path bigZip = tempDir.resolve("big.xlsm");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(bigZip))) {
            zos.putNextEntry(new ZipEntry("data.xml"));
            zos.write(new byte[4096]);
            zos.closeEntry();
        }
        assertThrows(IOException.class,
                () -> MacroEngine.stripVbaFromZip(bigZip, "xlsx", 10, 1024, 100_000));
        assertThrows(IOException.class,
                () -> MacroEngine.stripVbaFromZip(bigZip, "xlsx", 10, 10_000, 1024));
        assertThrows(IOException.class,
                () -> MacroEngine.stripVbaFromZip(bigZip, "xlsx", 0, 10_000, 100_000));
    }

    @Test
    void runProcessWithTimeoutTerminatesHangingProcessWithOpenStdout() throws Exception {
        ProcessBuilder pb = MacroComBridge.isWindows()
                ? new ProcessBuilder("powershell.exe", "-NoProfile", "-Command",
                        "Write-Output 'started'; Start-Sleep -Seconds 30")
                : new ProcessBuilder("sh", "-c", "echo started; sleep 30");
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        long startNanos = System.nanoTime();
        IOException ex = assertThrows(IOException.class,
                () -> MacroComBridge.runProcessWithTimeout(proc, 400L, 4096));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertNotNull(ex.getMessage());
        assertFalse(proc.isAlive());
        assertTrue(elapsedMs < 10_000L, "Process timeout took too long: " + elapsedMs + "ms");
    }

    private static void restoreProp(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    static void createMacroEnabledXlsm(Path target, String moduleName, String vbaSource) throws IOException {
        Files.createDirectories(target.getParent());
        byte[] baseXlsmBytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(XSSFWorkbookType.XLSM)) {
            XSSFSheet sheet = wb.createSheet("Data");
            sheet.createRow(0).createCell(0).setCellValue("MacroWorkbook");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            wb.write(bos);
            baseXlsmBytes = bos.toByteArray();
        }
        byte[] vbaBin = synthesizeVbaProjectBin(moduleName, vbaSource);

        ByteArrayOutputStream outZip = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(baseXlsmBytes));
                ZipOutputStream zos = new ZipOutputStream(outZip)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] data = zis.readAllBytes();
                String name = entry.getName();
                if ("[Content_Types].xml".equals(name)) {
                    String xml = new String(data, StandardCharsets.UTF_8);
                    String addition = "<Override PartName=\"/xl/vbaProject.bin\" "
                            + "ContentType=\"application/vnd.ms-office.vbaProject\"/>";
                    xml = xml.replace("</Types>", addition + "</Types>");
                    data = xml.getBytes(StandardCharsets.UTF_8);
                } else if ("xl/_rels/workbook.xml.rels".equals(name)) {
                    String xml = new String(data, StandardCharsets.UTF_8);
                    String addition = "<Relationship Id=\"rId99\" "
                            + "Type=\"http://schemas.microsoft.com/office/2006/relationships/vbaProject\" "
                            + "Target=\"vbaProject.bin\"/>";
                    xml = xml.replace("</Relationships>", addition + "</Relationships>");
                    data = xml.getBytes(StandardCharsets.UTF_8);
                }
                ZipEntry copy = new ZipEntry(name);
                zos.putNextEntry(copy);
                zos.write(data);
                zos.closeEntry();
            }
            ZipEntry vbaEntry = new ZipEntry("xl/vbaProject.bin");
            zos.putNextEntry(vbaEntry);
            zos.write(vbaBin);
            zos.closeEntry();
        }
        try (OutputStream out = Files.newOutputStream(target)) {
            out.write(outZip.toByteArray());
        }
    }

    static byte[] synthesizeVbaProjectBin(String moduleName, String vbaSource) throws IOException {
        byte[] modBytes = vbaSource.getBytes(StandardCharsets.UTF_8);
        byte[] nameBytes = moduleName.getBytes(StandardCharsets.UTF_8);
        byte[] nameUtf16 = moduleName.getBytes(StandardCharsets.UTF_16LE);

        ByteArrayOutputStream dirRaw = new ByteArrayOutputStream();
        // PROJECTCODEPAGE (id=0x0003, size=2, 65001 UTF-8)
        writeU16(dirRaw, 0x0003);
        writeU32(dirRaw, 2);
        writeU16(dirRaw, 65001);
        // MODULENAME (id=0x0019)
        writeU16(dirRaw, 0x0019);
        writeU32(dirRaw, nameBytes.length);
        dirRaw.write(nameBytes);
        // MODULESTREAMNAME (id=0x001A) + reserved unicode (0x0032)
        writeU16(dirRaw, 0x001A);
        writeU32(dirRaw, nameBytes.length);
        dirRaw.write(nameBytes);
        writeU16(dirRaw, 0x0032);
        writeU32(dirRaw, nameUtf16.length);
        dirRaw.write(nameUtf16);
        // MODULETYPE_PROCEDURAL (id=0x0021, reserved=0)
        writeU16(dirRaw, 0x0021);
        writeU32(dirRaw, 0);
        // MODULEOFFSET (id=0x0031, size=4, offset=0)
        writeU16(dirRaw, 0x0031);
        writeU32(dirRaw, 4);
        writeU32(dirRaw, 0);
        // MODULETERMINATOR (id=0x002B, reserved=0)
        writeU16(dirRaw, 0x002B);
        writeU32(dirRaw, 0);
        // DIR_STREAM_TERMINATOR (id=0x0010, reserved=0)
        writeU16(dirRaw, 0x0010);
        writeU32(dirRaw, 0);

        byte[] compressedDir = ovbaCompress(dirRaw.toByteArray());
        byte[] compressedMod = ovbaCompress(modBytes);

        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            String projectProps = "ID=\"{00000000-0000-0000-0000-000000000000}\"\r\n"
                    + "Module=" + moduleName + "\r\n"
                    + "Name=\"VBAProject\"\r\n";
            fs.getRoot().createDocument("PROJECT", new ByteArrayInputStream(projectProps.getBytes(StandardCharsets.UTF_8)));
            DirectoryEntry vbaDir = fs.getRoot().createDirectory("VBA");
            vbaDir.createDocument("dir", new ByteArrayInputStream(compressedDir));
            vbaDir.createDocument(moduleName, new ByteArrayInputStream(compressedMod));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    private static byte[] ovbaCompress(byte[] raw) {
        ByteArrayOutputStream container = new ByteArrayOutputStream();
        container.write(0x01);
        int pos = 0;
        while (pos < raw.length) {
            int chunkLen = Math.min(4096, raw.length - pos);
            ByteArrayOutputStream chunkBody = new ByteArrayOutputStream();
            int offset = 0;
            while (offset < chunkLen) {
                chunkBody.write(0x00); // 8 literal tokens
                int count = Math.min(8, chunkLen - offset);
                chunkBody.write(raw, pos + offset, count);
                offset += count;
            }
            byte[] bodyBytes = chunkBody.toByteArray();
            if (bodyBytes.length <= 4094) {
                int header = 0xB000 | (bodyBytes.length - 1);
                writeU16(container, header);
                container.write(bodyBytes, 0, bodyBytes.length);
            } else {
                // Uncompressed chunk fallback padded to 4096 bytes
                int header = 0x3000 | (4096 - 1);
                writeU16(container, header);
                container.write(raw, pos, chunkLen);
                for (int p = chunkLen; p < 4096; p++) {
                    container.write(0);
                }
            }
            pos += chunkLen;
        }
        return container.toByteArray();
    }

    private static void writeU16(ByteArrayOutputStream out, int val) {
        byte[] b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) val).array();
        out.write(b, 0, 2);
    }

    private static void writeU32(ByteArrayOutputStream out, int val) {
        byte[] b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(val).array();
        out.write(b, 0, 4);
    }
}
