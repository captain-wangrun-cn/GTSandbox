package work.wstudio.gtsandbox.model;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 巨大娘标准骨骼槽位枚举：
 * - 前 14 项为核心躯体 / 2-Bone IK / 12 块 3D OBB 驱动槽位；
 * - 中间 4 项为可选脚掌与手腕精细自由度槽位；
 * - 后 11 项为可选二次元发丝 / 百褶裙 / 眨眼次级物理槽位。
 */
public enum GiantessBoneSlot {

    // ==================== 核心骨架槽位（14） ====================
    ROOT("root", "根节点", true),
    PELVIS("pelvis", "骨盆", true),
    TORSO("torso", "躯干", true),
    HEAD("head", "头部", true),
    LEFT_ARM_UPPER("left_arm_upper", "左上臂", true),
    LEFT_ARM_LOWER("left_arm_lower", "左前臂", true),
    LEFT_GRAB_ANCHOR("left_grab_anchor", "左掌锚点", true),
    RIGHT_ARM_UPPER("right_arm_upper", "右上臂", true),
    RIGHT_ARM_LOWER("right_arm_lower", "右前臂", true),
    RIGHT_GRAB_ANCHOR("right_grab_anchor", "右掌锚点", true),
    LEFT_LEG_UPPER("left_leg_upper", "左大腿", true),
    LEFT_LEG_LOWER("left_leg_lower", "左小腿", true),
    RIGHT_LEG_UPPER("right_leg_upper", "右大腿", true),
    RIGHT_LEG_LOWER("right_leg_lower", "右小腿", true),

    // ==================== 可选脚掌与手腕槽位（4，兼容外置精模与未来内置模型） ====================
    LEFT_FOOT("left_foot", "左脚掌", false),
    RIGHT_FOOT("right_foot", "右脚掌", false),
    LEFT_HAND("left_hand", "左手腕", false),
    RIGHT_HAND("right_hand", "右手腕", false),

    // ==================== 可选次级物理槽位（11） ====================
    EYELIDS("eyelids", "眼睑", false),
    SKIRT_FRONT("skirt_front", "前裙摆", false),
    SKIRT_BACK("skirt_back", "后裙摆", false),
    SKIRT_LEFT("skirt_left", "左裙摆", false),
    SKIRT_RIGHT("skirt_right", "右裙摆", false),
    HAIR_PONYTAIL("hair_ponytail", "马尾", false),
    AHOGE("ahoge", "呆毛", false),
    HAIR_BACK("hair_back", "后发", false),
    HAIR_SIDE_LEFT("hair_side_left", "左侧发", false),
    HAIR_SIDE_RIGHT("hair_side_right", "右侧发", false),
    HAIR_BANGS("hair_bangs", "刘海", false),

    // ==================== 可选扩展细节槽位（4，缺骨模型自动静默跳过） ====================
    BREAST("breast", "胸部", false),
    VULVA("vulva", "耻丘", false),
    VULVA_LEFT("vulva_left", "左瓣", false),
    VULVA_RIGHT("vulva_right", "右瓣", false);

    private final String canonicalName;
    private final String displayName;
    private final boolean core;

    GiantessBoneSlot(String canonicalName, String displayName, boolean core) {
        this.canonicalName = canonicalName;
        this.displayName = displayName;
        this.core = core;
    }

    public String canonicalName() {
        return this.canonicalName;
    }

    public String displayName() {
        return this.displayName;
    }

    /** 返回该骨骼槽位显示名的本地化键。 */
    public String getTranslationKey() {
        return "gtsandbox.bone." + this.canonicalName;
    }

    public boolean isCore() {
        return this.core;
    }

    /**
     * 按规范名（忽略大小写与连字符）反查槽位，供 model.json 手动覆盖映射解析使用。
     */
    @Nullable
    public static GiantessBoneSlot fromCanonicalName(@Nullable String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        for (GiantessBoneSlot slot : values()) {
            if (slot.canonicalName.equals(normalized)) {
                return slot;
            }
        }
        return null;
    }
}
