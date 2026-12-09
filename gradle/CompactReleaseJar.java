import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Build-only lossless archive compaction. Entry paths and order are retained. */
public final class CompactReleaseJar {
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final LocalDateTime ARCHIVE_TIME = LocalDateTime.of(1980, 2, 1, 0, 0);
    private static final long MAX_IMAGE_BYTES = 64L * 1024 * 1024;

    private CompactReleaseJar() {
    }

    public static void main(String[] arguments) throws IOException {
        if (arguments.length != 3) {
            throw new IllegalArgumentException("Expected input archive, output archive, and report paths");
        }

        Path inputArchive = Path.of(arguments[0]).toAbsolutePath().normalize();
        Path outputArchive = Path.of(arguments[1]).toAbsolutePath().normalize();
        Path report = Path.of(arguments[2]).toAbsolutePath().normalize();
        if (inputArchive.equals(outputArchive)) {
            throw new IOException("Compaction output must be separate from the input archive");
        }
        if (Files.isSymbolicLink(inputArchive) || Files.isSymbolicLink(outputArchive)
                || Files.isSymbolicLink(report)) {
            throw new IOException("Refusing linked build outputs");
        }

        long before = Files.size(inputArchive);
        Files.createDirectories(outputArchive.getParent());
        Files.createDirectories(report.getParent());
        Path staged = Files.createTempFile(outputArchive.getParent(), "compact-release-", ".jar");
        List<ZipEntry> originalEntries;
        List<byte[]> expectedContents = new ArrayList<>();
        List<String> changes = new ArrayList<>();
        long jsonBytesSaved = 0;
        long pngBytesSaved = 0;
        int jsonFilesCompacted = 0;
        int pngFilesCompacted = 0;
        long payloadBytesBefore;
        long payloadBytesAfter;

        try (ZipFile original = new ZipFile(inputArchive.toFile())) {
            originalEntries = entriesInArchiveOrder(original);
            ensureUniqueEntryNames(originalEntries);
            payloadBytesBefore = compressedPayloadBytes(originalEntries);

            try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(staged))) {
                output.setLevel(Deflater.BEST_COMPRESSION);
                for (ZipEntry entry : originalEntries) {
                    byte[] source = readEntry(original, entry);
                    byte[] compact = compactEntry(entry.getName(), source);
                    expectedContents.add(compact);

                    if (isJson(entry.getName()) && !Arrays.equals(source, compact)) {
                        jsonFilesCompacted++;
                        jsonBytesSaved += source.length - compact.length;
                        changes.add((source.length - compact.length) + "\tjson\t" + entry.getName());
                    } else if (entry.getName().endsWith(".png") && !Arrays.equals(source, compact)) {
                        pngFilesCompacted++;
                        pngBytesSaved += source.length - compact.length;
                        changes.add((source.length - compact.length) + "\tpng\t" + entry.getName());
                    }

                    ZipEntry target = new ZipEntry(entry.getName());
                    target.setTimeLocal(ARCHIVE_TIME);
                    if (entry.isDirectory()) {
                        target.setMethod(ZipEntry.STORED);
                        target.setSize(0);
                        target.setCompressedSize(0);
                        target.setCrc(0);
                    } else {
                        configureEntry(target, compact);
                    }
                    output.putNextEntry(target);
                    if (!entry.isDirectory()) {
                        output.write(compact);
                    }
                    output.closeEntry();
                }
            }

            verifyStagedArchive(original, staged, originalEntries, expectedContents);
        } catch (IOException | RuntimeException exception) {
            Files.deleteIfExists(staged);
            throw exception;
        }

        try (ZipFile candidate = new ZipFile(staged.toFile())) {
            payloadBytesAfter = compressedPayloadBytes(entriesInArchiveOrder(candidate));
        }

        long candidateBytes = Files.size(staged);
        boolean applied = candidateBytes < before;
        try {
            if (!applied) {
                Files.copy(inputArchive, staged, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(staged, outputArchive, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException exception) {
            Files.deleteIfExists(staged);
            throw exception;
        }

        long finalBytes = applied ? candidateBytes : before;
        String reportText = "before=" + before
                + "\ncandidate_after=" + candidateBytes
                + "\nafter=" + finalBytes
                + "\napplied=" + applied
                + "\nentries=" + originalEntries.size()
                + "\njson_files_compacted=" + jsonFilesCompacted
                + "\njson_uncompressed_saved=" + jsonBytesSaved
                + "\npng_files_compacted=" + pngFilesCompacted
                + "\npng_uncompressed_saved=" + pngBytesSaved
                + "\ncompressed_payload_before=" + payloadBytesBefore
                + "\ncompressed_payload_after=" + payloadBytesAfter
                + "\nchanges:\n" + String.join("\n", changes) + "\n";
        Files.writeString(report, reportText, StandardCharsets.UTF_8);
        System.out.println("Lossless release compaction: " + before + " -> " + finalBytes
                + " bytes (candidate " + candidateBytes + ")");
    }

    private static List<ZipEntry> entriesInArchiveOrder(ZipFile archive) {
        Enumeration<? extends ZipEntry> entries = archive.entries();
        List<ZipEntry> result = new ArrayList<>();
        while (entries.hasMoreElements()) {
            result.add(entries.nextElement());
        }
        return result;
    }

    private static void ensureUniqueEntryNames(List<ZipEntry> entries) throws IOException {
        Set<String> names = new HashSet<>();
        for (ZipEntry entry : entries) {
            if (!names.add(entry.getName())) {
                throw new IOException("Duplicate ZIP entry cannot be compacted safely: " + entry.getName());
            }
        }
    }

    private static long compressedPayloadBytes(List<ZipEntry> entries) {
        long result = 0;
        for (ZipEntry entry : entries) {
            if (!entry.isDirectory() && entry.getCompressedSize() > 0) {
                result += entry.getCompressedSize();
            }
        }
        return result;
    }

    private static byte[] readEntry(ZipFile archive, ZipEntry entry) throws IOException {
        if (entry.isDirectory()) {
            return new byte[0];
        }
        try (var input = archive.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }

    private static void configureEntry(ZipEntry target, byte[] content) throws IOException {
        byte[] compressed = deflate(content, true);
        CRC32 checksum = new CRC32();
        checksum.update(content);
        target.setSize(content.length);
        target.setCrc(checksum.getValue());
        if (compressed.length >= content.length) {
            target.setMethod(ZipEntry.STORED);
            target.setCompressedSize(content.length);
        } else {
            target.setMethod(ZipEntry.DEFLATED);
        }
    }

    private static byte[] compactEntry(String name, byte[] source) throws IOException {
        if (name.startsWith("META-INF/")) {
            return source;
        }
        if (isJson(name)) {
            return minifyJson(source);
        }
        if (name.endsWith(".png")) {
            return compactPng(source);
        }
        return source;
    }

    private static boolean isJson(String name) {
        return name.endsWith(".json") || name.endsWith(".mcmeta");
    }

    private static byte[] minifyJson(byte[] source) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream(source.length);
        boolean quoted = false;
        boolean escaped = false;
        for (byte value : source) {
            if (quoted) {
                result.write(value);
                if (escaped) {
                    escaped = false;
                } else if (value == '\\') {
                    escaped = true;
                } else if (value == '"') {
                    quoted = false;
                }
            } else if (value == '"') {
                quoted = true;
                result.write(value);
            } else if (value != ' ' && value != '\n' && value != '\r' && value != '\t') {
                result.write(value);
            }
        }
        if (quoted || escaped) {
            throw new IOException("Unterminated JSON string in maintained resource");
        }
        return result.toByteArray();
    }

    private static byte[] compactPng(byte[] source) throws IOException {
        if (source.length < PNG_SIGNATURE.length
                || !Arrays.equals(Arrays.copyOf(source, PNG_SIGNATURE.length), PNG_SIGNATURE)) {
            throw new IOException("Invalid PNG signature");
        }

        ByteBuffer bytes = ByteBuffer.wrap(source).order(ByteOrder.BIG_ENDIAN);
        bytes.position(PNG_SIGNATURE.length);
        List<Chunk> chunks = new ArrayList<>();
        ByteArrayOutputStream compressedImage = new ByteArrayOutputStream();
        int width = 0;
        int height = 0;
        int pixelBytes = 0;
        boolean sawHeader = false;
        boolean sawImageData = false;
        boolean sawEnd = false;

        while (bytes.remaining() >= 12) {
            int offset = bytes.position();
            int length = bytes.getInt();
            if (length < 0 || length > bytes.remaining() - 8) {
                throw new IOException("Invalid PNG chunk length");
            }
            byte[] type = new byte[4];
            bytes.get(type);
            String name = new String(type, StandardCharsets.US_ASCII);
            byte[] payload = new byte[length];
            bytes.get(payload);
            long storedCrc = Integer.toUnsignedLong(bytes.getInt());
            CRC32 checksum = new CRC32();
            checksum.update(type);
            checksum.update(payload);
            if (checksum.getValue() != storedCrc) {
                throw new IOException("Invalid PNG chunk checksum: " + name);
            }
            chunks.add(new Chunk(name, offset, length + 12));

            if (name.equals("IHDR")) {
                if (sawHeader || payload.length != 13) {
                    throw new IOException("Invalid PNG header");
                }
                sawHeader = true;
                ByteBuffer header = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
                width = header.getInt();
                height = header.getInt();
                int depth = header.get() & 255;
                int colorType = header.get() & 255;
                int compression = header.get() & 255;
                int filtering = header.get() & 255;
                int interlace = header.get() & 255;
                if (depth == 8 && compression == 0 && filtering == 0 && interlace == 0) {
                    pixelBytes = switch (colorType) {
                        case 0, 3 -> 1;
                        case 2 -> 3;
                        case 4 -> 2;
                        case 6 -> 4;
                        default -> 0;
                    };
                }
            } else if (name.equals("IDAT")) {
                sawImageData = true;
                compressedImage.write(payload);
            } else if (name.equals("IEND")) {
                if (payload.length != 0) {
                    throw new IOException("Invalid PNG end chunk");
                }
                sawEnd = true;
            }
        }

        if (!sawHeader || !sawImageData || !sawEnd || bytes.hasRemaining()) {
            throw new IOException("Incomplete PNG image");
        }
        if (pixelBytes == 0 || width <= 0 || height <= 0) {
            return source;
        }

        long strideValue = (long) width * pixelBytes;
        long filteredLength = (strideValue + 1) * height;
        long pixelLength = strideValue * height;
        if (filteredLength > MAX_IMAGE_BYTES || pixelLength > MAX_IMAGE_BYTES) {
            return source;
        }
        int stride = Math.toIntExact(strideValue);
        int expectedLength = Math.toIntExact(filteredLength);
        int expectedPixelLength = Math.toIntExact(pixelLength);

        byte[] filtered = inflateExactly(compressedImage.toByteArray(), expectedLength);
        byte[] originalPixels = unfilter(filtered, stride, height, pixelBytes, expectedPixelLength);
        byte[] refiltered = refilter(filtered, stride, height, pixelBytes);
        if (!Arrays.equals(originalPixels, unfilter(refiltered, stride, height, pixelBytes, expectedPixelLength))) {
            throw new IOException("PNG filter rewrite changed pixel data");
        }

        byte[] candidate = deflate(refiltered, false);
        byte[] originalFilterCandidate = deflate(filtered, false);
        if (originalFilterCandidate.length < candidate.length) {
            candidate = originalFilterCandidate;
        }
        if (!Arrays.equals(originalPixels, unfilter(inflateExactly(candidate, expectedLength),
                stride, height, pixelBytes, expectedPixelLength))) {
            throw new IOException("PNG deflate rewrite changed pixel data");
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream(source.length);
        output.write(PNG_SIGNATURE);
        boolean emittedImageData = false;
        for (Chunk chunk : chunks) {
            if (chunk.name().equals("IDAT")) {
                if (!emittedImageData) {
                    writeChunk(output, "IDAT", candidate);
                    emittedImageData = true;
                }
            } else {
                output.write(source, chunk.offset(), chunk.length());
            }
        }
        byte[] result = output.toByteArray();
        return result.length < source.length ? result : source;
    }

    private static byte[] inflateExactly(byte[] compressed, int expectedLength) throws IOException {
        try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
            byte[] result = input.readNBytes(expectedLength + 1);
            if (result.length != expectedLength) {
                throw new IOException("Unexpected PNG image data length");
            }
            return result;
        }
    }

    private static byte[] unfilter(byte[] filtered, int stride, int height, int pixelBytes, int pixelLength)
            throws IOException {
        byte[] pixels = new byte[pixelLength];
        byte[] previous = new byte[stride];
        byte[] row = new byte[stride];
        for (int y = 0; y < height; y++) {
            int offset = y * (stride + 1);
            int filter = filtered[offset] & 255;
            if (filter > 4) {
                throw new IOException("Invalid PNG row filter");
            }
            for (int x = 0; x < stride; x++) {
                int left = x >= pixelBytes ? row[x - pixelBytes] & 255 : 0;
                int above = previous[x] & 255;
                int upperLeft = x >= pixelBytes ? previous[x - pixelBytes] & 255 : 0;
                row[x] = (byte) ((filtered[offset + 1 + x] & 255)
                        + predictor(filter, left, above, upperLeft));
            }
            System.arraycopy(row, 0, pixels, y * stride, stride);
            byte[] swap = previous;
            previous = row;
            row = swap;
        }
        return pixels;
    }

    private static byte[] refilter(byte[] filtered, int stride, int height, int pixelBytes) throws IOException {
        byte[] result = new byte[filtered.length];
        byte[] previous = new byte[stride];
        byte[] row = new byte[stride];
        byte[] trial = new byte[stride];
        byte[] best = new byte[stride];
        for (int y = 0; y < height; y++) {
            int offset = y * (stride + 1);
            int filter = filtered[offset] & 255;
            if (filter > 4) {
                throw new IOException("Invalid PNG row filter");
            }
            for (int x = 0; x < stride; x++) {
                int left = x >= pixelBytes ? row[x - pixelBytes] & 255 : 0;
                int above = previous[x] & 255;
                int upperLeft = x >= pixelBytes ? previous[x - pixelBytes] & 255 : 0;
                row[x] = (byte) ((filtered[offset + 1 + x] & 255)
                        + predictor(filter, left, above, upperLeft));
            }

            long bestScore = Long.MAX_VALUE;
            int bestFilter = 0;
            for (int candidate = 0; candidate <= 4; candidate++) {
                long score = 0;
                for (int x = 0; x < stride; x++) {
                    int left = x >= pixelBytes ? row[x - pixelBytes] & 255 : 0;
                    int above = previous[x] & 255;
                    int upperLeft = x >= pixelBytes ? previous[x - pixelBytes] & 255 : 0;
                    byte difference = (byte) ((row[x] & 255) - predictor(candidate, left, above, upperLeft));
                    trial[x] = difference;
                    score += Math.abs((int) difference);
                }
                if (score < bestScore) {
                    bestScore = score;
                    bestFilter = candidate;
                    System.arraycopy(trial, 0, best, 0, stride);
                }
            }
            result[offset] = (byte) bestFilter;
            System.arraycopy(best, 0, result, offset + 1, stride);
            byte[] swap = previous;
            previous = row;
            row = swap;
        }
        return result;
    }

    private static int predictor(int filter, int left, int above, int upperLeft) {
        return switch (filter) {
            case 0 -> 0;
            case 1 -> left;
            case 2 -> above;
            case 3 -> (left + above) / 2;
            case 4 -> {
                int p = left + above - upperLeft;
                int leftDistance = Math.abs(p - left);
                int aboveDistance = Math.abs(p - above);
                int upperLeftDistance = Math.abs(p - upperLeft);
                if (leftDistance <= aboveDistance && leftDistance <= upperLeftDistance) {
                    yield left;
                }
                if (aboveDistance <= upperLeftDistance) {
                    yield above;
                }
                yield upperLeft;
            }
            default -> throw new IllegalArgumentException("Unknown PNG filter");
        };
    }

    private static byte[] deflate(byte[] bytes, boolean raw) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Deflater compressor = new Deflater(Deflater.BEST_COMPRESSION, raw);
        try (var stream = new DeflaterOutputStream(output, compressor)) {
            stream.write(bytes);
        } finally {
            compressor.end();
        }
        return output.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream output, String name, byte[] payload) throws IOException {
        byte[] type = name.getBytes(StandardCharsets.US_ASCII);
        CRC32 checksum = new CRC32();
        checksum.update(type);
        checksum.update(payload);
        output.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.length).array());
        output.write(type);
        output.write(payload);
        output.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((int) checksum.getValue()).array());
    }

    private static void verifyStagedArchive(ZipFile original, Path staged, List<ZipEntry> originalEntries,
                                            List<byte[]> expectedContents) throws IOException {
        try (ZipFile candidate = new ZipFile(staged.toFile())) {
            List<ZipEntry> candidateEntries = entriesInArchiveOrder(candidate);
            if (candidateEntries.size() != originalEntries.size()
                    || candidateEntries.size() != expectedContents.size()) {
                throw new IOException("Compaction changed the archive entry count");
            }
            for (int index = 0; index < originalEntries.size(); index++) {
                ZipEntry originalEntry = originalEntries.get(index);
                ZipEntry candidateEntry = candidateEntries.get(index);
                if (!originalEntry.getName().equals(candidateEntry.getName())) {
                    throw new IOException("Compaction changed archive entry order at " + originalEntry.getName());
                }
                if (!Arrays.equals(expectedContents.get(index), readEntry(candidate, candidateEntry))) {
                    throw new IOException("Compaction changed entry content: " + originalEntry.getName());
                }
            }
        }
    }

    private record Chunk(String name, int offset, int length) {
    }
}
