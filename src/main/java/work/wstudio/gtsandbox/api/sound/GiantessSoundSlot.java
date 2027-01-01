package work.wstudio.gtsandbox.api.sound;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 巨大娘统一音效槽位枚举（供扩展包与模型包 {@link GiantessSoundSet} 按槽位覆写原版音效或追加角色语音层）。
 */
public enum GiantessSoundSlot {
    /** 普通陆地脚步主音（默认：劫掠兽重步） */
    FOOTSTEP_LAND,
    /** 涉水脚步主音（默认：溅水声） */
    FOOTSTEP_WATER,
    /** 大体型或压迫奔跑低频震响层（默认：监守者脚步） */
    FOOTSTEP_SUB_BASS,
    /** 生活姿态落座稳定重响 */
    POSTURE_SETTLE,
    /** 高空坠落陆地重击 */
    HEAVY_LANDING_LAND,
    /** 高空坠落水面重击 */
    HEAVY_LANDING_WATER,
    /** 定点踩踏 / 连续踩扁 / 掌拍陆地命中 */
    STOMP_IMPACT_LAND,
    /** 定点踩踏 / 连续踩扁 / 掌拍水面命中 */
    STOMP_IMPACT_WATER,
    /** 攀爬撑手抓岩声 */
    CLIMB_HAND,
    /** 投掷挥臂破风声 */
    THROW_SWEEP,
    /** 满力大风车投掷音爆声 */
    THROW_WINDMILL_BOOM,
    /** 玩家攀爬柔和布料角色时的衣料摩擦声 */
    CLIMB_PLAYER_CLOTH,
    /** 玩家攀爬硬质素体角色时的攀爬声 */
    CLIMB_PLAYER_LADDER,
    /** 情绪语音槽：惊讶 */
    VOICE_SURPRISE,
    /** 情绪语音槽：开心 / 轻笑 */
    VOICE_HAPPY,
    /** 情绪语音槽：吃痛 / 轻哼 */
    VOICE_HURT,
    /** 情绪语音槽：委屈 / 抽泣 */
    VOICE_SOB,
    /** 情绪语音槽：安心 / 舒口气 */
    VOICE_RELIEF;

    /**
     * 根据 JSON 配置字符串宽松解析音效槽位（支持 {@code footstep_land} 与 {@code gtsandbox:footstep_land} 写法）。
     * 未知或属于未安装扩展包的槽位返回 {@code null}。
     */
    @Nullable
    public static GiantessSoundSlot fromId(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return null;
        }
        String normalized = rawId.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("gtsandbox:")) {
            normalized = normalized.substring("gtsandbox:".length());
        } else if (normalized.indexOf(':') >= 0) {
            return null;
        }
        String enumName = normalized.toUpperCase(Locale.ROOT);
        for (GiantessSoundSlot value : values()) {
            if (value.name().equals(enumName)) {
                return value;
            }
        }
        return null;
    }
}
