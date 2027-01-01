package work.wstudio.gtsandboxadult.pose;

import work.wstudio.gtsandbox.api.pose.PoseBoneFrame;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.EnumMap;
import java.util.Map;

/**
 * 扩展动作关键帧构建辅助工具（双端安全，严禁引用 client 类）。
 */
public final class AdultPoseFrames {

    private AdultPoseFrames() {
    }

    /** 仅声明旋转的骨骼帧（角度制 deg）。 */
    public static PoseBoneFrame rot(float rx, float ry, float rz) {
        return new PoseBoneFrame(rx, ry, rz, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    /** 单轴铰链旋转帧（肘/膝）。 */
    public static PoseBoneFrame hinge(float rx) {
        return new PoseBoneFrame(rx, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    /** 骨盆旋转 + 像素位移帧。 */
    public static PoseBoneFrame pelvis(float rx, float ry, float rz, float ox, float oy, float oz) {
        return new PoseBoneFrame(rx, ry, rz, ox, oy, oz, 1.0F, true, true).clamped();
    }

    /** 仅声明 Z 轴开合角的帧（用于 {@code VULVA_LEFT} / {@code VULVA_RIGHT}）。 */
    public static PoseBoneFrame rollZ(float rz) {
        return new PoseBoneFrame(0.0F, 0.0F, rz, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    /** 开始构建一个关键帧。 */
    public static KeyframeBuilder keyframe(int tick, String easing) {
        return new KeyframeBuilder(tick, easing);
    }

    /** 链式关键帧构建器，便于多组动作保持清晰可读。 */
    public static final class KeyframeBuilder {
        private final int tick;
        private final String easing;
        private final EnumMap<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);

        private KeyframeBuilder(int tick, String easing) {
            this.tick = tick;
            this.easing = easing;
        }

        public KeyframeBuilder put(GiantessBoneSlot slot, PoseBoneFrame frame) {
            this.bones.put(slot, frame);
            return this;
        }

        public KeyframeBuilder pelvis(float rx, float ry, float rz, float ox, float oy, float oz) {
            return put(GiantessBoneSlot.PELVIS, AdultPoseFrames.pelvis(rx, ry, rz, ox, oy, oz));
        }

        public KeyframeBuilder pelvisRot(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.PELVIS, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder torso(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.TORSO, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder head(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.HEAD, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder leftArm(float upX, float upY, float upZ, float lowX) {
            put(GiantessBoneSlot.LEFT_ARM_UPPER, AdultPoseFrames.rot(upX, upY, upZ));
            put(GiantessBoneSlot.LEFT_ARM_LOWER, AdultPoseFrames.hinge(lowX));
            return this;
        }

        public KeyframeBuilder rightArm(float upX, float upY, float upZ, float lowX) {
            put(GiantessBoneSlot.RIGHT_ARM_UPPER, AdultPoseFrames.rot(upX, upY, upZ));
            put(GiantessBoneSlot.RIGHT_ARM_LOWER, AdultPoseFrames.hinge(lowX));
            return this;
        }

        public KeyframeBuilder leftHand(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.LEFT_HAND, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder rightHand(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.RIGHT_HAND, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder leftLeg(float upX, float upY, float upZ, float lowX) {
            put(GiantessBoneSlot.LEFT_LEG_UPPER, AdultPoseFrames.rot(upX, upY, upZ));
            put(GiantessBoneSlot.LEFT_LEG_LOWER, AdultPoseFrames.hinge(lowX));
            return this;
        }

        public KeyframeBuilder rightLeg(float upX, float upY, float upZ, float lowX) {
            put(GiantessBoneSlot.RIGHT_LEG_UPPER, AdultPoseFrames.rot(upX, upY, upZ));
            put(GiantessBoneSlot.RIGHT_LEG_LOWER, AdultPoseFrames.hinge(lowX));
            return this;
        }

        public KeyframeBuilder leftFoot(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.LEFT_FOOT, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder rightFoot(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.RIGHT_FOOT, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder breast(float rx, float ry, float rz) {
            return put(GiantessBoneSlot.BREAST, AdultPoseFrames.rot(rx, ry, rz));
        }

        public KeyframeBuilder vulva(float rx, float ry, float rz, float openDeg) {
            // 左瓣外展为负 Z、右瓣外展为正 Z（与腿部外展符号同构）
            put(GiantessBoneSlot.VULVA, AdultPoseFrames.rot(rx, ry, rz));
            put(GiantessBoneSlot.VULVA_LEFT, AdultPoseFrames.rollZ(-openDeg));
            put(GiantessBoneSlot.VULVA_RIGHT, AdultPoseFrames.rollZ(openDeg));
            return this;
        }

        public Map<GiantessBoneSlot, PoseBoneFrame> bones() {
            return this.bones;
        }

        public PoseKeyframe build() {
            return new PoseKeyframe(this.tick, this.easing, this.bones);
        }
    }
}
