package work.wstudio.gtsandbox.api.dialogue;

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
    VISION_LOST
}
