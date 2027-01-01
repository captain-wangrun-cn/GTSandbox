package work.wstudio.gtsandbox.api.dialogue;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 巨大娘台词与语音触发时机枚举（双端安全）。
 */
public enum GiantessDialogueTrigger {
    /** 双手捧起玩家 */
    GRAB_HOLD,
    /** 右手单手抓起玩家 */
    PICKUP_SINGLE,
    /** 温柔放下玩家 */
    PLACE_DOWN,
    /** 将玩家放到肩上 */
    PLACE_SHOULDER,
    /** 准备抛掷瞄准 */
    THROW_PREPARE,
    /** 蓄力抛出瞬间 */
    THROW_LAUNCH,
    /** 定点重踏 / 连续踩扁 */
    STOMP_ATTACK,
    /** 俯身掌拍 */
    PALM_SLAM,
    /** 开启跟随 */
    FOLLOW_START,
    /** 停止跟随 */
    FOLLOW_STOP,
    /** 切换生活姿态 */
    POSTURE_CHANGE,
    /** 真实头骨视锥发现玩家 */
    VISION_SPOTTED,
    /** 真实头骨视锥丢失玩家 */
    VISION_LOST,
    /** 受到伤害吃痛反应 */
    SURVIVAL_HURT,
    /** 力竭进入无力倒地休眠态 */
    SURVIVAL_INCAPACITATED,
    /** 倒地期间被玩家喂食甜品/药水恢复 */
    SURVIVAL_FED,
    /** 从倒地休眠态恢复起身 */
    SURVIVAL_REVIVED,
    /** 遭遇持续环境致命伤触发紧急缩尺保护 */
    SURVIVAL_SHRINK;

    /**
     * 根据 JSON 配置字符串宽松解析触发时机（支持 {@code grab_hold} 与 {@code gtsandbox:grab_hold} 写法）。
     * 未知或属于未安装扩展包的自定义触发器返回 {@code null}，便于模型包安全降级。
     */
    @Nullable
    public static GiantessDialogueTrigger fromId(@Nullable String rawId) {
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
        for (GiantessDialogueTrigger value : values()) {
            if (value.name().equals(enumName)) {
                return value;
            }
        }
        return null;
    }
}
