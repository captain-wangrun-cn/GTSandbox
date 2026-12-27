package work.wstudio.gtsandbox.model;

/**
 * 模型与 GTSandbox 标准 32px（2.0 格基准）12 块 3D OBB / 2-Bone IK 骨架的严格几何对齐参数。
 *
 * @param measuredMinYPx   模型几何体静态测得的最低点 Y（像素，标准脚底应为 0.0）
 * @param measuredHeightPx 模型有效站立身高（像素，优先取头部顶点至脚底；标准为 32.0）
 * @param visualScale      渲染阶段叠加的视觉归一化倍率（将外置模型身高精准映射到 32px OBB 高度）
 * @param yOffsetBlocks    渲染阶段叠加的垂直脚底修正量（格，1 格 = 16 px），确保脚底严丝合缝踩地
 * @param forwardFlip180   是否绕 Y 轴翻转 180°（适配少数面朝 +Z 导出的模型）
 * @param autoNormalized   是否启用自动身高/脚底归一化
 * @param armUpperLenPx    实测/等效上臂长（像素，标准 5.0）
 * @param armLowerLenPx    实测/等效前臂长（像素，标准 6.0）
 * @param legUpperLenPx    实测/等效大腿长（像素，标准 6.0）
 * @param legLowerLenPx    实测/等效小腿长（像素，标准 6.0）
 */
public record ModelAlignmentMetrics(
        float measuredMinYPx,
        float measuredHeightPx,
        float visualScale,
        float yOffsetBlocks,
        boolean forwardFlip180,
        boolean autoNormalized,
        float armUpperLenPx,
        float armLowerLenPx,
        float legUpperLenPx,
        float legLowerLenPx
) {
    /** GTSandbox 标准 32 像素人形模型基准高度（1.0 scale = 2.0 格） */
    public static final float STANDARD_HEIGHT_PX = 32.0F;
    public static final float STANDARD_ARM_UPPER_PX = 5.0F;
    public static final float STANDARD_ARM_LOWER_PX = 6.0F;
    public static final float STANDARD_LEG_UPPER_PX = 6.0F;
    public static final float STANDARD_LEG_LOWER_PX = 6.0F;

    public static final float MIN_AUTO_SCALE = 0.45F;
    public static final float MAX_AUTO_SCALE = 2.50F;

    /** 标准无修正对齐（用于原生 32px 内置模型） */
    public static final ModelAlignmentMetrics IDENTITY = new ModelAlignmentMetrics(
            0.0F,
            STANDARD_HEIGHT_PX,
            1.0F,
            0.0F,
            false,
            false,
            STANDARD_ARM_UPPER_PX,
            STANDARD_ARM_LOWER_PX,
            STANDARD_LEG_UPPER_PX,
            STANDARD_LEG_LOWER_PX
    );
}
