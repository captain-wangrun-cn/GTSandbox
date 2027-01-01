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
 * 无激活 {@link ActionClip} 且未处于冻结态时零开销直通，实体行为与既有版本 100% 一致；
 * 冻结态下自动缓存进入冻结瞬间的基础姿态，防止淡入指数叠乘、{@code ADDITIVE} 漂移与重置骨骼失效。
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
        public float leftFootPitch;
        public float rightFootPitch;

        public float leftHandX;
        public float leftHandY;
        public float leftHandZ;
        public float rightHandX;
        public float rightHandY;
        public float rightHandZ;

        public float breastX;
        public float breastY;
        public float breastZ;
        public float vulvaX;
        public float vulvaY;
        public float vulvaZ;
        public float vulvaLeftZ;
        public float vulvaRightZ;

        /** 将另一个 {@link LayerState} 的全部通道复制到当前缓冲。 */
        void copyFrom(LayerState src) {
            this.pelvisOffsetY = src.pelvisOffsetY;
            this.pelvisShiftX = src.pelvisShiftX;
            this.pelvisShiftZ = src.pelvisShiftZ;
            this.pelvisPitch = src.pelvisPitch;
            this.pelvisYaw = src.pelvisYaw;
            this.pelvisRoll = src.pelvisRoll;

            this.torsoPitch = src.torsoPitch;
            this.torsoYaw = src.torsoYaw;
            this.torsoRoll = src.torsoRoll;

            this.headRelYaw = src.headRelYaw;
            this.headPitch = src.headPitch;
            this.headRoll = src.headRoll;

            this.leftLegUpX = src.leftLegUpX;
            this.leftLegUpY = src.leftLegUpY;
            this.leftLegUpZ = src.leftLegUpZ;
            this.leftLegLowX = src.leftLegLowX;
            this.rightLegUpX = src.rightLegUpX;
            this.rightLegUpY = src.rightLegUpY;
            this.rightLegUpZ = src.rightLegUpZ;
            this.rightLegLowX = src.rightLegLowX;

            this.leftArmUpX = src.leftArmUpX;
            this.leftArmUpY = src.leftArmUpY;
            this.leftArmUpZ = src.leftArmUpZ;
            this.leftArmLowX = src.leftArmLowX;
            this.rightArmUpX = src.rightArmUpX;
            this.rightArmUpY = src.rightArmUpY;
            this.rightArmUpZ = src.rightArmUpZ;
            this.rightArmLowX = src.rightArmLowX;

            this.leftFootYaw = src.leftFootYaw;
            this.leftFootRoll = src.leftFootRoll;
            this.rightFootYaw = src.rightFootYaw;
            this.rightFootRoll = src.rightFootRoll;
            this.leftFootPitch = src.leftFootPitch;
            this.rightFootPitch = src.rightFootPitch;

            this.leftHandX = src.leftHandX;
            this.leftHandY = src.leftHandY;
            this.leftHandZ = src.leftHandZ;
            this.rightHandX = src.rightHandX;
            this.rightHandY = src.rightHandY;
            this.rightHandZ = src.rightHandZ;

            this.breastX = src.breastX;
            this.breastY = src.breastY;
            this.breastZ = src.breastZ;
            this.vulvaX = src.vulvaX;
            this.vulvaY = src.vulvaY;
            this.vulvaZ = src.vulvaZ;
            this.vulvaLeftZ = src.vulvaLeftZ;
            this.vulvaRightZ = src.vulvaRightZ;
        }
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

    /** 进入冻结态瞬间捕获的 Layer 0 基础姿态，避免冻结期间反复读回上帧输出导致漂移或叠乘。 */
    private final LayerState frozenBaseState = new LayerState();
    private boolean hasFrozenBase = false;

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

    /** 判断当前是否正处于指定 ID 动作片段的活跃播放中（排除正在淡出停止的状态）。 */
    public boolean isPlayingClip(@Nullable String clipId) {
        if (clipId == null || clipId.isBlank() || this.activeClip == null || this.stopping) {
            return false;
        }
        return this.activeClip.id().equals(ActionClip.normalizeId(clipId));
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
        if (!Float.isFinite(weight)) {
            return;
        }
        this.blendWeight = Mth.clamp(weight, 0.0F, 1.0F);
    }

    public void setPoseStudioFrozen(boolean frozen) {
        this.poseStudioFrozen = frozen;
        if (!frozen && !this.isPoseStudioFrozen()) {
            this.hasFrozenBase = false;
        }
    }

    public void setSuppressLookAtOverride(boolean suppress) {
        this.suppressLookAtOverride = suppress;
    }

    /**
     * 按注册表 ID 查找并播放动作片段。
     *
     * @param clipId 动作 ID（如 {@link ActionClipCatalog#CLIP_INCAPACITATED}）
     * @param loop   是否强制循环播放（为 {@code false} 时沿用片段自身的 {@code loop} 设置）
     * @param snap   是否跳过淡入并立即定格弹簧
     * @return 若在 {@link ActionClipCatalog} 中查找到并启动播放则返回 {@code true}，否则返回 {@code false}
     */
    public boolean playById(@Nullable String clipId, boolean loop, boolean snap) {
        ActionClip clip = ActionClipCatalog.get(clipId);
        if (clip == null) {
            return false;
        }
        this.playClip(clip, loop, snap);
        return true;
    }

    /** 播放或切换至指定动作片段。 */
    public void playClip(@Nullable ActionClip clip, boolean loop, boolean snap) {
        if (clip == null) {
            this.stop(snap);
            return;
        }
        // 同一片段在尚未完全淡出时重新触发，平滑承接现有权重避免突兀回零跳变
        boolean resumingSameClip = !snap
                && this.activeClip != null
                && this.activeClip.id().equals(clip.id())
                && this.transitionAlpha > 1.0E-4F
                && clip.transitionInTicks() > 0;

        this.activeClip = clip;
        this.loopOverride = loop;
        this.playing = !clip.isStaticPose();
        this.stopping = false;

        if (resumingSameClip) {
            int maxTick = Math.max(0, clip.durationTicks());
            this.playbackTick = Mth.clamp(this.playbackTick, 0.0F, maxTick);
            this.pendingSnap = false;
            return;
        }

        this.playbackTick = 0.0F;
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
        if (this.activeClip != null && !this.activeClip.isStaticPose() && !this.stopping) {
            this.playing = playing;
        }
    }

    /** 设置当前播放游标（支持时间轴拖拽预览）。 */
    public void seek(float tick, boolean snap) {
        if (this.activeClip == null || !Float.isFinite(tick)) {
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
            this.clearActiveClipState();
            if (!this.poseStudioFrozen) {
                this.hasFrozenBase = false;
            }
            return;
        }
        if (immediate || this.activeClip.transitionOutTicks() <= 0 || this.transitionAlpha <= 1.0E-4F) {
            this.clearActiveClipState();
            if (!this.poseStudioFrozen) {
                this.hasFrozenBase = false;
            }
        } else {
            this.stopping = true;
            this.playing = false;
            this.pendingSnap = false;
            if (!this.poseStudioFrozen) {
                this.hasFrozenBase = false;
            }
        }
    }

    /**
     * 每服务端 tick 步进播放进度与淡入淡出权重，并将 Layer 1 混合至 {@link LayerState}。
     */
    public void tickAndApply(LayerState state) {
        if (state == null) {
            return;
        }

        // 0. 冻结态保护：首次冻结捕获 Layer 0 基准，后续帧先复原基准再叠加 Layer 1
        boolean frozenNow = this.isPoseStudioFrozen();
        if (frozenNow) {
            if (!this.hasFrozenBase) {
                this.frozenBaseState.copyFrom(state);
                this.hasFrozenBase = true;
            } else {
                state.copyFrom(this.frozenBaseState);
            }
        } else {
            this.hasFrozenBase = false;
        }

        ActionClip clip = this.activeClip;
        if (clip == null) {
            return;
        }

        // 1. 步进过渡权重（严格防除零，淡出归零时彻底清空活动片段避免性能残留）
        if (this.stopping) {
            int outTicks = clip.transitionOutTicks();
            float step = outTicks > 0 ? (1.0F / (float) outTicks) : 1.0F;
            this.transitionAlpha = Math.max(0.0F, this.transitionAlpha - step);
            if (this.transitionAlpha <= 1.0E-4F) {
                this.clearActiveClipState();
                return;
            }
        } else if (this.transitionAlpha < 1.0F) {
            int inTicks = clip.transitionInTicks();
            float step = inTicks > 0 ? (1.0F / (float) inTicks) : 1.0F;
            this.transitionAlpha = Math.min(1.0F, this.transitionAlpha + step);
        }

        // 2. 步进多帧播放游标
        if (this.playing && !clip.isStaticPose()) {
            int dur = clip.durationTicks();
            if (dur <= 0) {
                this.playbackTick = 0.0F;
                this.playing = false;
            } else {
                this.playbackTick += 1.0F;
                if (this.playbackTick > dur) {
                    if (this.loopOverride || clip.loop()) {
                        this.playbackTick = this.playbackTick % dur;
                    } else {
                        this.playbackTick = dur;
                        this.playing = false;
                    }
                }
            }
        }

        // 3. 按 smoothstep 过渡曲线与 blendMode 混合到 LayerState（随后在 Layer 2 做解剖限位钳位）
        float alpha = Mth.clamp(this.transitionAlpha, 0.0F, 1.0F);
        float easedAlpha = alpha * alpha * (3.0F - 2.0F * alpha);
        float globalW = Mth.clamp(this.blendWeight * easedAlpha, 0.0F, 1.0F);
        if (globalW <= 1.0E-5F) {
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
        applyBone(state, clip, GiantessBoneSlot.BREAST, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.VULVA, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.VULVA_LEFT, globalW, additive);
        applyBone(state, clip, GiantessBoneSlot.VULVA_RIGHT, globalW, additive);

        // Layer 2：基础解剖安全限位，防止肘膝反折
        state.leftArmLowX = Mth.clamp(state.leftArmLowX, 0.0F, 145.0F);
        state.rightArmLowX = Mth.clamp(state.rightArmLowX, 0.0F, 145.0F);
        state.leftLegLowX = Mth.clamp(state.leftLegLowX, -152.0F, 0.0F);
        state.rightLegLowX = Mth.clamp(state.rightLegLowX, -152.0F, 0.0F);
        state.leftFootPitch = Mth.clamp(state.leftFootPitch, -75.0F, 75.0F);
        state.rightFootPitch = Mth.clamp(state.rightFootPitch, -75.0F, 75.0F);
        state.breastX = Mth.clamp(state.breastX, -28.0F, 28.0F);
        state.breastY = Mth.clamp(state.breastY, -18.0F, 18.0F);
        state.breastZ = Mth.clamp(state.breastZ, -20.0F, 20.0F);
        state.vulvaX = Mth.clamp(state.vulvaX, -25.0F, 25.0F);
        state.vulvaY = Mth.clamp(state.vulvaY, -15.0F, 15.0F);
        state.vulvaZ = Mth.clamp(state.vulvaZ, -15.0F, 15.0F);
        state.vulvaLeftZ = Mth.clamp(state.vulvaLeftZ, -50.0F, 50.0F);
        state.vulvaRightZ = Mth.clamp(state.vulvaRightZ, -50.0F, 50.0F);
    }

    private void clearActiveClipState() {
        this.activeClip = null;
        this.transitionAlpha = 0.0F;
        this.stopping = false;
        this.playing = false;
        this.playbackTick = 0.0F;
        this.loopOverride = false;
        this.pendingSnap = false;
    }

    private void applyBone(LayerState s, ActionClip clip, GiantessBoneSlot slot, float globalW, boolean additive) {
        PoseBoneFrame f = clip.sampleBone(slot, this.playbackTick);
        if (f == null) {
            return;
        }
        float w = Mth.clamp(globalW * f.weight(), 0.0F, 1.0F);
        if (w <= 1.0E-5F) {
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
                    s.leftFootPitch = blend(s.leftFootPitch, f.rotX(), w, additive);
                    s.leftFootYaw = blend(s.leftFootYaw, f.rotY(), w, additive);
                    s.leftFootRoll = blend(s.leftFootRoll, f.rotZ(), w, additive);
                }
            }
            case RIGHT_FOOT -> {
                if (f.hasRot()) {
                    s.rightFootPitch = blend(s.rightFootPitch, f.rotX(), w, additive);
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
            case BREAST -> {
                if (f.hasRot()) {
                    s.breastX = blend(s.breastX, f.rotX(), w, additive);
                    s.breastY = blend(s.breastY, f.rotY(), w, additive);
                    s.breastZ = blend(s.breastZ, f.rotZ(), w, additive);
                }
            }
            case VULVA -> {
                if (f.hasRot()) {
                    s.vulvaX = blend(s.vulvaX, f.rotX(), w, additive);
                    s.vulvaY = blend(s.vulvaY, f.rotY(), w, additive);
                    s.vulvaZ = blend(s.vulvaZ, f.rotZ(), w, additive);
                }
            }
            case VULVA_LEFT -> {
                if (f.hasRot()) {
                    s.vulvaLeftZ = blend(s.vulvaLeftZ, f.rotZ(), w, additive);
                }
            }
            case VULVA_RIGHT -> {
                if (f.hasRot()) {
                    s.vulvaRightZ = blend(s.vulvaRightZ, f.rotZ(), w, additive);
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

    /**
     * 写入实体 NBT（保证重载存档/区块卸载后摆拍姿态与内置动作不丢失）。
     * {@code builtin:} 片段仅保存 ID，重载时直接回查最新内置定义以节省实体 NBT 体积；
     * 正在淡出停止的动作不再写入，避免重载后误恢复。
     */
    public CompoundTag saveToNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("PoseStudioFrozen", this.poseStudioFrozen);
        tag.putBoolean("SuppressLookAt", this.suppressLookAtOverride);
        tag.putFloat("PlaybackTick", this.playbackTick);
        tag.putBoolean("Playing", this.playing);
        tag.putBoolean("Loop", this.loopOverride);
        tag.putFloat("BlendWeight", this.blendWeight);
        if (this.activeClip != null && !this.stopping) {
            String id = this.activeClip.id();
            tag.putString("ActiveClipId", id);
            if (!ActionClipCatalog.isBuiltinId(id)) {
                tag.putString("ActiveClipJson", ActionPackCodec.toJson(this.activeClip));
            }
        }
        return tag;
    }

    /** 从实体 NBT 恢复播放器状态（优先解析最新 {@code builtin:} 定义，其余回退内嵌 JSON 或目录查询）。 */
    public void loadFromNbt(@Nullable CompoundTag tag) {
        if (tag == null) {
            return;
        }
        this.poseStudioFrozen = tag.getBoolean("PoseStudioFrozen");
        this.suppressLookAtOverride = tag.getBoolean("SuppressLookAt");
        float rawTick = tag.getFloat("PlaybackTick");
        this.playbackTick = Float.isFinite(rawTick) ? Math.max(0.0F, rawTick) : 0.0F;
        this.playing = tag.getBoolean("Playing");
        this.loopOverride = tag.getBoolean("Loop");
        float rawWeight = tag.contains("BlendWeight") ? tag.getFloat("BlendWeight") : 1.0F;
        this.blendWeight = Float.isFinite(rawWeight) ? Mth.clamp(rawWeight, 0.0F, 1.0F) : 1.0F;
        this.stopping = false;
        this.activeClip = null;
        this.transitionAlpha = 0.0F;
        this.pendingSnap = false;
        this.hasFrozenBase = false;

        String clipId = tag.contains("ActiveClipId") ? tag.getString("ActiveClipId") : "";
        if (ActionClipCatalog.isBuiltinId(clipId)) {
            this.activeClip = ActionClipCatalog.get(clipId);
        }
        if (this.activeClip == null && tag.contains("ActiveClipJson")) {
            this.activeClip = ActionPackCodec.fromJson(tag.getString("ActiveClipJson"));
        }
        if (this.activeClip == null && !clipId.isBlank()) {
            this.activeClip = ActionClipCatalog.get(clipId);
        }

        if (this.activeClip != null) {
            int maxTick = Math.max(0, this.activeClip.durationTicks());
            this.playbackTick = Mth.clamp(this.playbackTick, 0.0F, maxTick);
            if (this.activeClip.isStaticPose()) {
                this.playing = false;
            }
            this.transitionAlpha = 1.0F;
            this.pendingSnap = true;
        } else {
            this.playbackTick = 0.0F;
            this.playing = false;
        }
    }
}
