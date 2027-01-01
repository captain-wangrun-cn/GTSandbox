package work.wstudio.gtsandbox.api.pose;

/**
 * 动作关键帧中的单骨骼目标帧（双端安全，严禁引用 client 类）。
 * <ul>
 *   <li>{@code rotX / rotY / rotZ}：目标旋转角（角度制 deg）；</li>
 *   <li>{@code offsetX / offsetY / offsetZ}：目标位移偏移（模型像素 px，当前主要用于 {@code PELVIS}）；</li>
 *   <li>{@code weight}：单骨混合权重（0.0 ~ 1.0）；</li>
 *   <li>{@code hasRot / hasOffset}：标记该关键帧是否显式声明了旋转/位移字段。</li>
 * </ul>
 */
public record PoseBoneFrame(
        float rotX,
        float rotY,
        float rotZ,
        float offsetX,
        float offsetY,
        float offsetZ,
        float weight,
        boolean hasRot,
        boolean hasOffset
) {
    /** 无效空帧常量。 */
    public static final PoseBoneFrame EMPTY = new PoseBoneFrame(
            0.0F, 0.0F, 0.0F,
            0.0F, 0.0F, 0.0F,
            0.0F, false, false
    );

    /**
     * 对两个同骨骼帧做线性插值。
     */
    public static PoseBoneFrame lerp(PoseBoneFrame a, PoseBoneFrame b, float t) {
        float clampedT = Math.max(0.0F, Math.min(1.0F, t));
        return new PoseBoneFrame(
                a.rotX + (b.rotX - a.rotX) * clampedT,
                a.rotY + (b.rotY - a.rotY) * clampedT,
                a.rotZ + (b.rotZ - a.rotZ) * clampedT,
                a.offsetX + (b.offsetX - a.offsetX) * clampedT,
                a.offsetY + (b.offsetY - a.offsetY) * clampedT,
                a.offsetZ + (b.offsetZ - a.offsetZ) * clampedT,
                a.weight + (b.weight - a.weight) * clampedT,
                a.hasRot || b.hasRot,
                a.hasOffset || b.hasOffset
        );
    }

    /**
     * 安全钳位角度、像素偏移与权重，防止非法输入破坏骨架或碰撞箱。
     */
    public PoseBoneFrame clamped() {
        return new PoseBoneFrame(
                clampDeg(this.rotX),
                clampDeg(this.rotY),
                clampDeg(this.rotZ),
                clampPx(this.offsetX),
                clampPx(this.offsetY),
                clampPx(this.offsetZ),
                Math.max(0.0F, Math.min(1.0F, this.weight)),
                this.hasRot,
                this.hasOffset
        );
    }

    private static float clampDeg(float deg) {
        if (!Float.isFinite(deg)) {
            return 0.0F;
        }
        return Math.max(-180.0F, Math.min(180.0F, deg));
    }

    private static float clampPx(float px) {
        if (!Float.isFinite(px)) {
            return 0.0F;
        }
        return Math.max(-32.0F, Math.min(32.0F, px));
    }
}
