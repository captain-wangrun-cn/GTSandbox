package work.wstudio.gtsandbox.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.pose.ActionPackCodec;
import work.wstudio.gtsandbox.api.pose.PoseBoneFrame;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;

/**
 * 巨大娘三层动作混合播放器（Layer 1）与 {@code POSE_STUDIO} 摆拍冻结控制器。
 * <p>
 * 无激活 {@link ActionClip} 且未处于冻结态时零开销直通，实体行为与既有版本 100% 一致。
 */
public final class GiantessActionPlayer {

    /** 动作层求值输出缓冲（包含既有与 Block 1 新增的全部核心/手足通道）。 */
    public static final class LayerState {
        public float pelvisOffsetY;
        public float pelvisShiftX;
        public float pelvisShiftZ;
        public float pelvisPitch;
        public float pelvisYaw;
        public float pelvisRoll;

        public float torsoPitch;
        public float torsoYaw;
        public float torsoRoll;

        public float headRelYaw;
        public float headPitch;
        public float headRoll;

        public float leftLegUpX;
        public float leftLegUpY;
        public float leftLegUpZ;
        public float leftLegLowX;
        public float rightLegUpX;
        public float rightLegUpY;
        public float rightLegUpZ;
        public float rightLegLowX;

        public float leftArmUpX;
        public float leftArmUpY;
        public float leftArmUpZ;
        public float leftArmLowX;
        public float rightArmUpX;
        public float rightArmUpY;
        public float rightArmUpZ;
        public float rightArmLowX;

        public float leftFootYaw;
        public float leftFootRoll;
        public float rightFootYaw;
        public float rightFootRoll;

        public float leftHandX;
        public float leftHandY;
        public float leftHandZ;
        public float rightHandX;
        public float rightHandY;
        public float rightHandZ;
    }

    @Nullable
    private ActionClip activeClip;
    private float playbackTick = 0.0F;
    private boolean playing = false;
    private boolean loopOverride = false;
    private float blendWeight = 1.0F;
    private float transitionAlpha = 0.0F;
    private boolean stopping = false;
    private boolean poseStudioFrozen = false;
    private boolean suppressLookAtOverride = false;
    private boolean pendingSnap = false;

    @Nullable
    public ActionClip getActiveClip() {
        return this.activeClip;
    }

    public boolean hasActiveClip() {
        return this.activeClip != null;
    }

    public float getPlaybackTick() {
        return this.playbackTick;
    }

    public boolean isPlaying() {
        return this.playing;
    }

    public boolean isPoseStudioFrozen() {
        return this.poseStudioFrozen || (this.activeClip != null && this.activeClip.freezeMovement() && !this.stopping);
    }

    public boolean isSuppressingLookAt() {
        return this.suppressLookAtOverride
                || this.poseStudioFrozen
                || (this.activeClip != null && this.activeClip.suppressLookAt() && !this.stopping);
    }

    public boolean consumePendingSnap() {
        boolean snap = this.pendingSnap;
        this.pendingSnap = false;
        return snap;
    }

    public float getBlendWeight() {
        return this.blendWeight;
    }

    public void setBlendWeight(float weight) {
        this.blendWeight = Mth.clamp(weight, 0.0F, 1.0F);
    }

    public void setPoseStudioFrozen(boolean frozen) {
        this.poseStudioFrozen = frozen;
    }

    public void setSuppressLookAtOverride(boolean suppress) {
        this.suppressLookAtOverride = suppress;
    }

    /** 播放或切换至指定动作片段。 */
    public void playClip(ActionClip clip, boolean loop, boolean snap) {
        this.activeClip = clip;
        this.playbackTick = 0.0F;
        this.loopOverride = loop;
        this.playing = !clip.isStaticPose();
        this.stopping = false;
        if (snap || clip.transitionInTicks() <= 0) {
            this.transitionAlpha = 1.0F;
            this.pendingSnap = snap;
        } else {
            this.transitionAlpha = 0.0F;
            this.pendingSnap = false;
        }
    }

    /** 暂停或恢复播放当前多帧动作。 */
    public void setPlaying(boolean playing) {
        if (this.activeClip != null && !this.activeClip.isStaticPose()) {
            this.playing = playing;
        }
    }

    /** 设置当前播放游标（支持时间轴拖拽预览）。 */
    public void seek(float tick, boolean snap) {
        if (this.activeClip == null) {
            return;
        }
        int maxTick = Math.max(0, this.activeClip.durationTicks());
        this.playbackTick = Mth.clamp(tick, 0.0F, maxTick);
        if (snap) {
            this.transitionAlpha = 1.0F;
            this.pendingSnap = true;
        }
    }

    /** 停止当前动作（支持淡出或立即清除）。 */
    public void stop(boolean immediate) {
        if (this.activeClip == null) {
            this.transitionAlpha = 0.0F;
            this.stopping = false;
            this.playing = false;
            return;
        }
        if (immediate || this.activeClip.transitionOutTicks() <= 0) {
            this.activeClip = null;
            this.transitionAlpha = 0.0F;
            this.stopping = false;
            this.playing = false;
            this.playbackTick = 0.0F;
        } else {
            this.stopping = true;
            this.playing = false;
        }
    }

    /**
     * 每服务端 tick 步进播放进度与淡入淡出权重，并将 Layer 1 混合至 {@link LayerState}。
     */
    public void tickAndApply(LayerState state) {
        ActionClip clip = this.activeClip;
        if (clip == null) {
            return;
        }

        // 1. 步进过渡权重
        if (this.stopping) {
            float step = clip.transitionOutTicks() > 0 ? (1.0F / clip.transitionOutTicks()) : 1.0F;
            this.transitionAlpha = Math.max(0.0F, this.transitionAlpha - step);
            if (this.transitionAlpha <= 1.0E-4F) {
                this.activeClip = null;
                this.stopping = false;
                this.playing = false;
                this.playbackTick = 0.0F;
                return;
            }
        } else if (this.transitionAlpha < 1.0F) {
            float step = clip.transitionInTicks() > 0 ? (1.0F / clip.transitionInTicks()) : 1.0F;
            this.transitionAlpha = Math.min(1.0F, this.transitionAlpha + step);
        }

        // 2. 步进多帧播放游标
        if (this.playing && !clip.isStaticPose()) {
            this.playbackTick += 1.0F;
            int dur = clip.durationTicks();
            if (this.playbackTick > dur) {
                if (this.loopOverride || clip.loop()) {
                    this.playbackTick = dur > 0 ? (this.playbackTick % dur) : 0.0F;
                } else {
                    this.playbackTick = dur;
                    this.playing = false;
                }
            }
        }

        // 3. 按 blendMode 与权重混合到 LayerState（随后在 Layer 2 做解剖限位钳位）
        float globalW = Mth.clamp(this.blendWeight * this.transitionAlpha, 0.0F, 1.0F);
        if (globalW <= 1.0E-4F) {
            return;
        }
        boolean additive = clip.blendMode() == ActionClip.BlendMode.ADDITIVE;

        applyBone(state, clip, GiantessBoneSlot.PELVIS, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.TORSO, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.HEAD, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_LEG_UPPER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_LEG_LOWER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_LEG_UPPER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_LEG_LOWER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_ARM_UPPER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_ARM_LOWER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_ARM_UPPER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_ARM_LOWER, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_FOOT, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_FOOT, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.LEFT_HAND, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.RIGHT_HAND, globalW, additive);

        // Layer 2：基础解剖安全限位，防止肘膝反折
        state.leftArmLowX = Mth.clamp(state.leftArmLowX, 0.0F, 145.0F);
        state.rightArmLowX = Mth.clamp(state.rightArmLowX, 0.0F, 145.0F);
        state.leftLegLowX = Mth.clamp(state.leftLegLowX, -152.0F, 0.0F);
        state.rightLegLowX = Mth.clamp(state.rightLegLowX, -152.0F, 0.0F);
    }

    private void applyBone(LayerState s, ActionClip clip, GiantessBoneSlot slot, float globalW, boolean additive) {
        PoseBoneFrame f = clip.sampleBone(slot, this.playbackTick);
        if (f == null) {
            return;
        }
        float w = Mth.clamp(globalW * f.weight(), 0.0F, 1.0F);
        if (w <= 1.0E-4F) {
            return;
        }
        switch (slot) {
            case PELVIS -> {
                if (f.hasOffset()) {
                    s.pelvisShiftX = blend(s.pelvisShiftX, f.offsetX(), w, additive);
                    s.pelvisOffsetY = blend(s.pelvisOffsetY, f.offsetY(), w, additive);
                    s.pelvisShiftZ = blend(s.pelvisShiftZ, f.offsetZ(), w, additive);
                }
                if (f.hasRot()) {
                    s.pelvisPitch = blend(s.pelvisPitch, f.rotX(), w, additive);
                    s.pelvisYaw = blend(s.pelvisYaw, f.rotY(), w, additive);
                    s.pelvisRoll = blend(s.pelvisRoll, f.rotZ(), w, additive);
                }
            }
            case TORSO -> {
                if (f.hasRot()) {
                    s.torsoPitch = blend(s.torsoPitch, f.rotX(), w, additive);
                    s.torsoYaw = blend(s.torsoYaw, f.rotY(), w, additive);
                    s.torsoRoll = blend(s.torsoRoll, f.rotZ(), w, additive);
                }
            }
            case HEAD -> {
                if (f.hasRot()) {
                    s.headPitch = blend(s.headPitch, f.rotX(), w, additive);
                    s.headRelYaw = blend(s.headRelYaw, f.rotY(), w, additive);
                    s.headRoll = blend(s.headRoll, f.rotZ(), w, additive);
                }
            }
            case LEFT_LEG_UPPER -> {
                if (f.hasRot()) {
                    s.leftLegUpX = blend(s.leftLegUpX, f.rotX(), w, additive);
                    s.leftLegUpY = blend(s.leftLegUpY, f.rotY(), w, additive);
                    s.leftLegUpZ = blend(s.leftLegUpZ, f.rotZ(), w, additive);
                }
            }
            case LEFT_LEG_LOWER -> {
                if (f.hasRot()) {
                    s.leftLegLowX = blend(s.leftLegLowX, f.rotX(), w, additive);
                }
            }
            case RIGHT_LEG_UPPER -> {
                if (f.hasRot()) {
                    s.rightLegUpX = blend(s.rightLegUpX, f.rotX(), w, additive);
                    s.rightLegUpY = blend(s.rightLegUpY, f.rotY(), w, additive);
                    s.rightLegUpZ = blend(s.rightLegUpZ, f.rotZ(), w, additive);
                }
            }
            case RIGHT_LEG_LOWER -> {
                if (f.hasRot()) {
                    s.rightLegLowX = blend(s.rightLegLowX, f.rotX(), w, additive);
                }
            }
            case LEFT_ARM_UPPER -> {
                if (f.hasRot()) {
                    s.leftArmUpX = blend(s.leftArmUpX, f.rotX(), w, additive);
                    s.leftArmUpY = blend(s.leftArmUpY, f.rotY(), w, additive);
                    s.leftArmUpZ = blend(s.leftArmUpZ, f.rotZ(), w, additive);
                }
            }
            case LEFT_ARM_LOWER -> {
                if (f.hasRot()) {
                    s.leftArmLowX = blend(s.leftArmLowX, f.rotX(), w, additive);
                }
            }
            case RIGHT_ARM_UPPER -> {
                if (f.hasRot()) {
                    s.rightArmUpX = blend(s.rightArmUpX, f.rotX(), w, additive);
                    s.rightArmUpY = blend(s.rightArmUpY, f.rotY(), w, additive);
                    s.rightArmUpZ = blend(s.rightArmUpZ, f.rotZ(), w, additive);
                }
            }
            case RIGHT_ARM_LOWER -> {
                if (f.hasRot()) {
                    s.rightArmLowX = blend(s.rightArmLowX, f.rotX(), w, additive);
                }
            }
            case LEFT_FOOT -> {
                if (f.hasRot()) {
                    s.leftFootYaw = blend(s.leftFootYaw, f.rotY(), w, additive);
                    s.leftFootRoll = blend(s.leftFootRoll, f.rotZ(), w, additive);
                }
            }
            case RIGHT_FOOT -> {
                if (f.hasRot()) {
                    s.rightFootYaw = blend(s.rightFootYaw, f.rotY(), w, additive);
                    s.rightFootRoll = blend(s.rightFootRoll, f.rotZ(), w, additive);
                }
            }
            case LEFT_HAND -> {
                if (f.hasRot()) {
                    s.leftHandX = blend(s.leftHandX, f.rotX(), w, additive);
                    s.leftHandY = blend(s.leftHandY, f.rotY(), w, additive);
                    s.leftHandZ = blend(s.leftHandZ, f.rotZ(), w, additive);
                }
            }
            case RIGHT_HAND -> {
                if (f.hasRot()) {
                    s.rightHandX = blend(s.rightHandX, f.rotX(), w, additive);
                    s.rightHandY = blend(s.rightHandY, f.rotY(), w, additive);
                    s.rightHandZ = blend(s.rightHandZ, f.rotZ(), w, additive);
                }
            }
            default -> {
                // 非姿态驱动槽位跳过
            }
        }
    }

    private static float blend(float base, float target, float weight, boolean additive) {
        return additive ? (base + target * weight) : Mth.lerp(weight, base, target);
    }

    /** 写入实体 NBT（保证重载存档/区块卸载后摆拍姿态不丢失）。 */
    public CompoundTag saveToNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("PoseStudioFrozen", this.poseStudioFrozen);
        tag.putBoolean("SuppressLookAt", this.suppressLookAtOverride);
        tag.putFloat("PlaybackTick", this.playbackTick);
        tag.putBoolean("Playing", this.playing);
        tag.putBoolean("Loop", this.loopOverride);
        tag.putFloat("BlendWeight", this.blendWeight);
        if (this.activeClip != null) {
            tag.putString("ActiveClipId", this.activeClip.id());
            tag.putString("ActiveClipJson", ActionPackCodec.toJson(this.activeClip));
        }
        return tag;
    }

    /** 从实体 NBT 恢复播放器状态。 */
    public void loadFromNbt(CompoundTag tag) {
        this.poseStudioFrozen = tag.getBoolean("PoseStudioFrozen");
        this.suppressLookAtOverride = tag.getBoolean("SuppressLookAt");
        this.playbackTick = Math.max(0.0F, tag.getFloat("PlaybackTick"));
        this.playing = tag.getBoolean("Playing");
        this.loopOverride = tag.getBoolean("Loop");
        this.blendWeight = tag.contains("BlendWeight") ? Mth.clamp(tag.getFloat("BlendWeight"), 0.0F, 1.0F) : 1.0F;
        this.stopping = false;
        this.activeClip = null;
        if (tag.contains("ActiveClipJson")) {
            ActionClip decoded = ActionPackCodec.fromJson(tag.getString("ActiveClipJson"));
            if (decoded != null) {
                this.activeClip = decoded;
                this.transitionAlpha = 1.0F;
                this.pendingSnap = true;
            }
        }
        if (this.activeClip == null && tag.contains("ActiveClipId")) {
            ActionClip registered = ActionClipCatalog.get(tag.getString("ActiveClipId"));
            if (registered != null) {
                this.activeClip = registered;
                this.transitionAlpha = 1.0F;
                this.pendingSnap = true;
            }
        }
    }
}
