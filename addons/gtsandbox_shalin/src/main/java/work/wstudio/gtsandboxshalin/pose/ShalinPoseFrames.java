package work.wstudio.gtsandboxshalin.pose;

import work.wstudio.gtsandbox.api.pose.PoseBoneFrame;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.EnumMap;
import java.util.Map;

/**
 * 沙林专属动作关键帧构建辅助工具（双端安全，严禁引用 client 类）。
 */
public final class ShalinPoseFrames {

    private ShalinPoseFrames() {
    }

    public static PoseBoneFrame rot(float rx, float ry, float rz) {
        return new PoseBoneFrame(rx, ry, rz, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    public static PoseBoneFrame hinge(float rx) {
        return new PoseBoneFrame(rx, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, true, false).clamped();
    }

    public static PoseBoneFrame pelvis(float rx, float ry, float rz, float ox, float oy, float oz) {
        return new PoseBoneFrame(rx, ry, rz, ox, oy, oz, 1.0F, true, true).clamped();
    }

    public static Builder keyframe(int tick, String easing) {
        return new Builder(tick, easing);
    }

    public static final class Builder {
        private final int tick;
        private final String easing;
        private final Map<GiantessBoneSlot, PoseBoneFrame> bones = new EnumMap<>(GiantessBoneSlot.class);

        private Builder(int tick, String easing) {
            this.tick = tick;
            this.easing = easing;
        }

        public Builder pelvis(float rx, float ry, float rz, float ox, float oy, float oz) {
            this.bones.put(GiantessBoneSlot.PELVIS, ShalinPoseFrames.pelvis(rx, ry, rz, ox, oy, oz));
            return this;
        }

        public Builder torso(float rx, float ry, float rz) {
            this.bones.put(GiantessBoneSlot.TORSO, ShalinPoseFrames.rot(rx, ry, rz));
            return this;
        }

        public Builder head(float rx, float ry, float rz) {
            this.bones.put(GiantessBoneSlot.HEAD, ShalinPoseFrames.rot(rx, ry, rz));
            return this;
        }

        public Builder leftArm(float upX, float upY, float upZ, float lowX) {
            this.bones.put(GiantessBoneSlot.LEFT_ARM_UPPER, ShalinPoseFrames.rot(upX, upY, upZ));
            this.bones.put(GiantessBoneSlot.LEFT_ARM_LOWER, ShalinPoseFrames.hinge(lowX));
            return this;
        }

        public Builder rightArm(float upX, float upY, float upZ, float lowX) {
            this.bones.put(GiantessBoneSlot.RIGHT_ARM_UPPER, ShalinPoseFrames.rot(upX, upY, upZ));
            this.bones.put(GiantessBoneSlot.RIGHT_ARM_LOWER, ShalinPoseFrames.hinge(lowX));
            return this;
        }

        public Builder leftHand(float rx, float ry, float rz) {
            this.bones.put(GiantessBoneSlot.LEFT_HAND, ShalinPoseFrames.rot(rx, ry, rz));
            return this;
        }

        public Builder rightHand(float rx, float ry, float rz) {
            this.bones.put(GiantessBoneSlot.RIGHT_HAND, ShalinPoseFrames.rot(rx, ry, rz));
            return this;
        }

        public Builder leftLeg(float upX, float upY, float upZ, float lowX) {
            this.bones.put(GiantessBoneSlot.LEFT_LEG_UPPER, ShalinPoseFrames.rot(upX, upY, upZ));
            this.bones.put(GiantessBoneSlot.LEFT_LEG_LOWER, ShalinPoseFrames.hinge(lowX));
            return this;
        }

        public Builder rightLeg(float upX, float upY, float upZ, float lowX) {
            this.bones.put(GiantessBoneSlot.RIGHT_LEG_UPPER, ShalinPoseFrames.rot(upX, upY, upZ));
            this.bones.put(GiantessBoneSlot.RIGHT_LEG_LOWER, ShalinPoseFrames.hinge(lowX));
            return this;
        }

        public PoseKeyframe build() {
            return new PoseKeyframe(this.tick, this.easing, this.bones);
        }
    }
}
