package work.wstudio.gtsandbox.api;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 扩展包双端校验与同步清单条目（双端安全）。
 */
public record AddonManifestEntry(
        String addonId,
        String displayName,
        String version,
        String jarFileName,
        long fileSizeBytes,
        String sha256
) {
    /** 最大合法字符串字段长度，防止恶意网络包撑爆内存。 */
    private static final int MAX_ID_LEN = 64;
    private static final int MAX_NAME_LEN = 96;
    private static final int MAX_VERSION_LEN = 48;
    private static final int MAX_FILE_LEN = 128;
    private static final int MAX_HASH_LEN = 64;

    public boolean isDownloadable() {
        return !this.jarFileName.isBlank() && this.fileSizeBytes > 0L && !this.sha256.isBlank();
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeUtf(safeTrim(this.addonId, MAX_ID_LEN), MAX_ID_LEN);
        buf.writeUtf(safeTrim(this.displayName, MAX_NAME_LEN), MAX_NAME_LEN);
        buf.writeUtf(safeTrim(this.version, MAX_VERSION_LEN), MAX_VERSION_LEN);
        buf.writeUtf(safeTrim(this.jarFileName, MAX_FILE_LEN), MAX_FILE_LEN);
        buf.writeVarLong(Math.max(0L, this.fileSizeBytes));
        buf.writeUtf(safeTrim(this.sha256, MAX_HASH_LEN), MAX_HASH_LEN);
    }

    public static AddonManifestEntry read(FriendlyByteBuf buf) {
        return new AddonManifestEntry(
                buf.readUtf(MAX_ID_LEN),
                buf.readUtf(MAX_NAME_LEN),
                buf.readUtf(MAX_VERSION_LEN),
                buf.readUtf(MAX_FILE_LEN),
                Math.max(0L, buf.readVarLong()),
                buf.readUtf(MAX_HASH_LEN)
        );
    }

    private static String safeTrim(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }
}
