package work.wstudio.gtsandbox.api;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 扩展包双端校验清单条目（双端安全）。
 */
public record AddonManifestEntry(
        String addonId,
        String displayName,
        String version
) {
    /** 最大合法字符串字段长度，防止异常网络包占用过多内存。 */
    private static final int MAX_ID_LEN = 64;
    private static final int MAX_NAME_LEN = 96;
    private static final int MAX_VERSION_LEN = 48;

    public void write(FriendlyByteBuf buf) {
        buf.writeUtf(safeTrim(this.addonId, MAX_ID_LEN), MAX_ID_LEN);
        buf.writeUtf(safeTrim(this.displayName, MAX_NAME_LEN), MAX_NAME_LEN);
        buf.writeUtf(safeTrim(this.version, MAX_VERSION_LEN), MAX_VERSION_LEN);
    }

    public static AddonManifestEntry read(FriendlyByteBuf buf) {
        return new AddonManifestEntry(
                buf.readUtf(MAX_ID_LEN),
                buf.readUtf(MAX_NAME_LEN),
                buf.readUtf(MAX_VERSION_LEN)
        );
    }

    private static String safeTrim(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }
}
