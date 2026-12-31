package work.wstudio.gtsandbox.api;

import org.jetbrains.annotations.Nullable;

/**
 * GTSandbox 扩展包元信息（双端安全，由附属 Mod 在 {@link GtsandboxAddonEvents.RegisterAddonsEvent} 中注册）。
 *
 * @param addonId      扩展包唯一标识（建议使用附属 Mod 的 {@code modId}，全小写字母/数字/下划线）
 * @param displayName  面向玩家展示的扩展包名称
 * @param version      扩展包版本号（用于联机双端版本校验）
 * @param author       作者信息
 * @param license      授权协议
 * @param description  扩展包简介
 * @param apiVersion   目标 GTSandbox 扩展 API 版本号（当前为 {@value #CURRENT_API_VERSION}）
 */
public record GtsandboxAddonMeta(
        String addonId,
        String displayName,
        String version,
        String author,
        String license,
        String description,
        int apiVersion
) {
    /** 当前 GTSandbox 扩展包 API 主版本。 */
    public static final int CURRENT_API_VERSION = 1;

    public GtsandboxAddonMeta(
            String addonId,
            String displayName,
            String version,
            @Nullable String author,
            @Nullable String license,
            @Nullable String description
    ) {
        this(
                addonId,
                displayName != null && !displayName.isBlank() ? displayName : addonId,
                version != null && !version.isBlank() ? version : "1.0.0",
                author != null && !author.isBlank() ? author : "未知作者",
                license != null && !license.isBlank() ? license : "未声明",
                description != null ? description : "",
                CURRENT_API_VERSION
        );
    }
}
