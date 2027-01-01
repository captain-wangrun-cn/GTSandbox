package work.wstudio.gtsandboxshalin.behavior;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 沙林模型包归属判定器：匹配 {@code pack:shalin/*} 及旧存档别名 {@code shalin}/{@code shalin_base}。
 */
public final class ShalinModelMatcher {

    private ShalinModelMatcher() {
    }

    public static boolean isShalin(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return false;
        }
        String normalized = modelId.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("pack:shalin/")
                || "shalin".equals(normalized)
                || "shalin_base".equals(normalized)
                || "shalin_nsfw".equals(normalized);
    }
}
