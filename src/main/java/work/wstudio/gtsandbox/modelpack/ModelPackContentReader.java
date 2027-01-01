package work.wstudio.gtsandbox.modelpack;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 纯数据模型包内容读取器（双端安全）：
 * 统一封装「解压目录」与「.zip 压缩包」的只读文件访问，严格防范路径遍历与超大单文件炸弹，
 * 并自动剥离压缩包内可能存在的多余单层顶层目录。
 */
public final class ModelPackContentReader {

    /** 单个模型包内文件允许读取的最大字节数（32 MiB）。 */
    private static final long MAX_ENTRY_BYTES = 32L * 1024L * 1024L;

    private final Path sourcePath;
    private final boolean archive;
    private final String zipRootPrefix;

    private ModelPackContentReader(Path sourcePath, boolean archive, String zipRootPrefix) {
        this.sourcePath = sourcePath;
        this.archive = archive;
        this.zipRootPrefix = zipRootPrefix;
    }

    /**
     * 打开目录或 {@code .zip} 模型包；无效路径返回 {@code null}。
     */
    @Nullable
    public static ModelPackContentReader open(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return null;
        }
        if (Files.isDirectory(path)) {
            return new ModelPackContentReader(path, false, "");
        }
        String fileName = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (Files.isRegularFile(path) && fileName.endsWith(".zip")) {
            String prefix = detectZipRootPrefix(path);
            return new ModelPackContentReader(path, true, prefix);
        }
        return null;
    }

    /**
     * 规范化相对路径并拒绝绝对路径、空路径与 {@code ..} 路径遍历。
     */
    @Nullable
    public static String normalizeRelativePath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.startsWith("/") || normalized.contains(":")) {
            return null;
        }
        String[] segments = normalized.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                return null;
            }
            clean.add(segment);
        }
        if (clean.isEmpty()) {
            return null;
        }
        return String.join("/", clean);
    }

    /**
     * 读取指定相对路径的原始字节；不存在返回 {@code null}。
     */
    @Nullable
    public byte[] readBytes(@Nullable String rawRelativePath) throws IOException {
        String relPath = normalizeRelativePath(rawRelativePath);
        if (relPath == null) {
            return null;
        }
        if (this.archive) {
            return this.readFromZip(relPath);
        }
        return this.readFromDirectory(relPath);
    }

    /**
     * 读取指定相对路径的 UTF-8 文本（自动剔除 BOM）；不存在返回 {@code null}。
     */
    @Nullable
    public String readUtf8(@Nullable String rawRelativePath) throws IOException {
        byte[] bytes = this.readBytes(rawRelativePath);
        if (bytes == null) {
            return null;
        }
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public boolean exists(@Nullable String rawRelativePath) {
        String relPath = normalizeRelativePath(rawRelativePath);
        if (relPath == null) {
            return false;
        }
        if (!this.archive) {
            Path resolved = this.sourcePath.resolve(relPath).normalize();
            return resolved.startsWith(this.sourcePath.normalize()) && Files.isRegularFile(resolved);
        }
        try (ZipFile zip = new ZipFile(this.sourcePath.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(this.zipRootPrefix + relPath);
            return entry != null && !entry.isDirectory();
        } catch (IOException ex) {
            // 仅探测文件存在性时，损坏包由外层加载流程统一记录错误日志
            return false;
        }
    }

    /**
     * 计算模型包内容的稳定 SHA-256 指纹（用于版本校验与排查比对）。
     */
    public String computeSha256() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            if (this.archive) {
                try (InputStream in = Files.newInputStream(this.sourcePath)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        digest.update(buffer, 0, read);
                    }
                }
            } else {
                List<Path> files = new ArrayList<>();
                try (var stream = Files.walk(this.sourcePath)) {
                    stream.filter(Files::isRegularFile).forEach(files::add);
                }
                Collections.sort(files);
                for (Path file : files) {
                    String rel = this.sourcePath.relativize(file).toString().replace('\\', '/');
                    digest.update(rel.getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                    try (InputStream in = Files.newInputStream(file)) {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            digest.update(buffer, 0, read);
                        }
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException ex) {
            return "";
        }
    }

    public Path getSourcePath() {
        return this.sourcePath;
    }

    public boolean isArchive() {
        return this.archive;
    }

    @Nullable
    private byte[] readFromDirectory(String relPath) throws IOException {
        Path base = this.sourcePath.toAbsolutePath().normalize();
        Path target = base.resolve(relPath).normalize();
        if (!target.startsWith(base) || !Files.isRegularFile(target)) {
            return null;
        }
        long size = Files.size(target);
        if (size > MAX_ENTRY_BYTES) {
            throw new IOException("模型包单文件超过上限 32MiB: " + relPath);
        }
        return Files.readAllBytes(target);
    }

    @Nullable
    private byte[] readFromZip(String relPath) throws IOException {
        try (ZipFile zip = new ZipFile(this.sourcePath.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(this.zipRootPrefix + relPath);
            if (entry == null || entry.isDirectory()) {
                return null;
            }
            if (entry.getSize() > MAX_ENTRY_BYTES) {
                throw new IOException("模型包单文件超过上限 32MiB: " + relPath);
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return readBounded(in, relPath);
            }
        }
    }

    private static byte[] readBounded(InputStream in, String relPath) throws IOException {
        byte[] buffer = new byte[8192];
        int total = 0;
        List<byte[]> chunks = new ArrayList<>();
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_ENTRY_BYTES) {
                throw new IOException("模型包单文件解压后超过上限 32MiB: " + relPath);
            }
            byte[] chunk = new byte[read];
            System.arraycopy(buffer, 0, chunk, 0, read);
            chunks.add(chunk);
        }
        byte[] result = new byte[total];
        int pos = 0;
        for (byte[] chunk : chunks) {
            System.arraycopy(chunk, 0, result, pos, chunk.length);
            pos += chunk.length;
        }
        return result;
    }

    private static String detectZipRootPrefix(Path zipPath) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            if (zip.getEntry(ModelPackManifest.MANIFEST_FILE_NAME) != null) {
                return "";
            }
            String candidatePrefix = null;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                int slash = name.indexOf('/');
                if (slash <= 0) {
                    continue;
                }
                String prefix = name.substring(0, slash + 1);
                if (name.equals(prefix + ModelPackManifest.MANIFEST_FILE_NAME)) {
                    candidatePrefix = prefix;
                    break;
                }
            }
            return candidatePrefix != null ? candidatePrefix : "";
        }
    }
}
