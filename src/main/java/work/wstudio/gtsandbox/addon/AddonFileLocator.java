package work.wstudio.gtsandbox.addon;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 扩展包 JAR 文件定位与 SHA-256 摘要计算工具（双端安全）。
 * 仅在打包为常规 {@code .jar} 文件时提供分发元数据，开发环境目录模式自动标记为不可分发。
 */
public final class AddonFileLocator {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int HASH_BUFFER_BYTES = 16 * 1024;

    public record LocatedJar(
            @Nullable Path path,
            String fileName,
            long fileSizeBytes,
            String sha256
    ) {
        public static final LocatedJar EMPTY = new LocatedJar(null, "", 0L, "");

        public boolean isDownloadable() {
            return this.path != null && !this.fileName.isBlank()
                    && this.fileSizeBytes > 0L && !this.sha256.isBlank();
        }
    }

    private AddonFileLocator() {
    }

    /**
     * 通过 Forge {@link ModList} 定位指定扩展包的 JAR 文件并计算 SHA-256。
     */
    public static LocatedJar locateForAddon(String addonId) {
        if (addonId == null || addonId.isBlank()) {
            return LocatedJar.EMPTY;
        }
        Optional<? extends ModContainer> containerOpt = ModList.get().getModContainerById(addonId);
        if (containerOpt.isEmpty()) {
            return LocatedJar.EMPTY;
        }
        try {
            Path modPath = containerOpt.get().getModInfo().getOwningFile().getFile().getFilePath();
            if (modPath == null || !Files.isRegularFile(modPath)) {
                return LocatedJar.EMPTY;
            }
            String fileName = sanitizeJarFileName(modPath.getFileName().toString(), addonId);
            long size = Files.size(modPath);
            String sha256 = computeSha256(modPath);
            return new LocatedJar(modPath, fileName, size, sha256);
        } catch (Exception ex) {
            LOGGER.warn("[GTSandbox][Addon] 无法读取扩展包 JAR 信息: {}", addonId, ex);
            return LocatedJar.EMPTY;
        }
    }

    /**
     * 清洗网络传输或本地保存的文件名，严格杜绝路径穿越与非法字符。
     */
    public static String sanitizeJarFileName(@Nullable String rawName, String fallbackAddonId) {
        String candidate = rawName == null ? "" : rawName.trim();
        int slashIdx = Math.max(candidate.lastIndexOf('/'), candidate.lastIndexOf('\\'));
        if (slashIdx >= 0) {
            candidate = candidate.substring(slashIdx + 1);
        }
        StringBuilder safe = new StringBuilder(candidate.length());
        for (int i = 0; i < candidate.length(); i++) {
            char ch = candidate.charAt(i);
            if ((ch >= 'a' && ch <= 'z')
                    || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '.') {
                safe.append(ch);
            }
        }
        String cleaned = safe.toString();
        if (cleaned.isEmpty() || cleaned.contains("..")) {
            cleaned = fallbackAddonId + ".jar";
        }
        if (!cleaned.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            cleaned = cleaned + ".jar";
        }
        return cleaned;
    }

    /**
     * 计算指定文件的 SHA-256 十六进制小写摘要。
     */
    public static String computeSha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256 摘要实现", ex);
        }
        byte[] buffer = new byte[HASH_BUFFER_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
