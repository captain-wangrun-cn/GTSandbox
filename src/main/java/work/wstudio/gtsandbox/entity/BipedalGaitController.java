package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessRigProportions;

/**
 * 物理重心驱动（True CoM-Driven）+ 摆动脚实时越障防穿模 + 零抽搐站姿锁步态控制器：
 *
 * 1. 所有平衡动作均源于真实物理重心偏移（而非表演性抬手）：
 *    - 平地/缓坡（|slope| < 0.22 且双脚落差小）下失衡度为 0，双臂完全放松自然摆动，绝不一直端着手臂；
 *    - 仅当坡度较陡、双脚高度差明显或悬空失稳时，按真实配重物理方向不对称展开对侧手臂（哪边倾斜、反侧手臂展得更高）
 *      并配合上坡前倾/下坡制动/骨盆侧移把重心拉回支撑面内；
 * 2. 摆动脚实时地形净空防穿模：迈步途中每 tick 采样脚底正下方地形，遇到中途岩石/台阶棱边自动抬高膝盖跨过，不再从石头里穿过去；
 * 3. 防瞬移误判滞空：连续下落 >= 6 tick 且速度 < -0.35 才柔和切入下落姿态（并交由实体层二阶关节惯性平滑驱动，彻底告别肢体瞬移飞舞）。
 */
public class BipedalGaitController {

    // 左右脚严格分离候选区（左 pxX >= 1.65，右 <= -1.65），杜绝双脚互相挤压抽搐
    private static final double[][] LEFT_FOOTHOLD_OFFSETS_PX = {
            { 2.20D,  0.0D},  // 标准自然站位
            { 1.70D,  0.0D},  // 贴边同高站位
            { 1.85D, -1.7D},  // 贴边前落点
            { 3.55D,  0.0D},  // 宽距三角稳固站位
            { 3.15D, -1.9D},  // 外前落点
            { 2.15D, -2.1D},  // 正前落点
            { 4.10D,  1.0D},  // 宽外后落点
            { 2.00D,  1.6D}   // 内后保守落点
    };

    private static final double STANCE_LEG_REACH_PX = 11.85D;
    private static final int STEP_COOLDOWN_TICKS = 6;

    public static final class FootState {
        public Vec3 currentWorldPos = Vec3.ZERO;
        public Vec3 stepStartPos = Vec3.ZERO;
        public Vec3 stepTargetPos = Vec3.ZERO;
        public float currentYawDeg = 0.0F;
        public float stepStartYawDeg = 0.0F;
        public float stepTargetYawDeg = 0.0F;
        public float stepProgress = 1.0F;
        public int cooldownTicks = 0;
        public boolean initialized = false;

        public boolean isStepping() {
            return this.stepProgress < 1.0F;
        }

        public double getContinuousGroundY() {
            if (!this.isStepping()) {
                return this.currentWorldPos.y;
            }
            float t = this.stepProgress;
            float smooth = t * t * (3.0F - 2.0F * t);
            return Mth.lerp(smooth, this.stepStartPos.y, this.stepTargetPos.y);
        }
    }

    public record GaitPose(
            float pelvisOffsetPx,
            float pelvisShiftXPx,
            float balanceTorsoPitchDeg,
            float balanceTorsoRollDeg,
            float allowedBodyYawDeg,
            float leftUpperRotX, float leftUpperRotY, float leftUpperRotZ, float leftLowerRotX,
            float rightUpperRotX, float rightUpperRotY, float rightUpperRotZ, float rightLowerRotX,
            float leftArmTargetX, float leftArmTargetZ, float leftArmTargetLowerX,
            float rightArmTargetX, float rightArmTargetZ, float rightArmTargetLowerX,
            float headWatchWeight,
            float headWatchPitchDeg,
            float headWatchYawDeg,
            @Nullable Vec3 landedFootPos
    ) {
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();

    private float smoothedPelvisOffsetPx = 0.0F;
    private float smoothedPelvisShiftXPx = 0.0F;
    private float smoothedTorsoPitchDeg = 0.0F;
    private float smoothedTorsoRollDeg = 0.0F;
    private float smoothedLeftBalAbduct = 0.0F;
    private float smoothedRightBalAbduct = 0.0F;
    private float smoothedBalForwardX = 0.0F;
    private float smoothedHeadWatchWeight = 0.0F;
    private float smoothedHeadWatchPitch = 0.0F;
    private float smoothedHeadWatchYaw = 0.0F;
    private float landingDipPx = 0.0F;
    private float smoothedArmSwing = 0.0F;
    private float smoothedRunBlend = 0.0F;
    private float smoothedStrideStyle = 0.0F; // 0 = B类日常轻快直立跑, 1 = A类指令压迫感大步跑
    private float smoothedBouncePx = 0.0F;
    private float smoothedFlatness = 1.0F;    // 1.0 = 纯平/缓地（放松轻快自然走姿），0.0 = 复杂陡峭地形（小心高抬腿）
    // 连续运动学跑步相位 [0, 2π)（由真实前进距离驱动：左腿 φ、右腿 φ+π 严格 180° 交替，绝不双脚同迈或浮空坐椅子！）
    private float runPhase = 0.0F;
    private boolean runPhaseSynced = false;
    private boolean prevLeftInStance = true;
    private boolean prevRightInStance = true;

    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;
    private float idleAnchorYaw = 0.0F;
    private int idleTicks = 0;
    private int airborneTicks = 0;
    private double smoothedHorizSpeed = 0.0D;
    private int pivotTurnCooldown = 0;

    // 真实“单腿转髋踩实 -> 立刻带转身体并直接跨步”转身状态
    private boolean pivotTurnActive = false;
    private boolean pivotLeadIsLeft = false;
    private boolean pivotLeadPlanted = false;
    private float pivotStepTargetYaw = 0.0F;
    private float pivotStartBodyYaw = 0.0F;

    // 落脚点实体避让反馈状态（犹豫缓步、惊吓高抬腿与低头慌张注视脚下）
    private int avoidHesitateTicks = 0;
    private int avoidStartledTicks = 0;
    private int avoidWatchTicks = 0;
    @Nullable
    private Vec3 avoidThreatPos = null;

    /**
     * 仅在“领路脚正在空中转髋、尚未踩实”的极短窗口内暂缓前冲；
     * 一旦领路脚踩实，立刻放行身体带转与前进跨步（绝不要求另一只脚先在原地磨蹭摆正！）。
     */
    public boolean isHoldingForPivotStep() {
        return this.pivotTurnActive && !this.pivotLeadPlanted;
    }

    public boolean isPivotBodySwinging() {
        return this.pivotTurnActive && this.pivotLeadPlanted;
    }

    public Vec3 getLeftFootWorldPos() {
        return this.leftFoot.currentWorldPos;
    }

    public Vec3 getRightFootWorldPos() {
        return this.rightFoot.currentWorldPos;
    }

    public GaitPose tick(GiantessDummyEntity entity, float forwardSlopeRatio,
                         float desiredBodyYawDeg, boolean wantsToMoveForward) {
        return this.tick(entity, forwardSlopeRatio, desiredBodyYawDeg, wantsToMoveForward,
                0.0F, 0.0F, GiantessDummyEntity.PACE_WALK);
    }

    public GaitPose tick(GiantessDummyEntity entity, float forwardSlopeRatio,
                         float desiredBodyYawDeg, boolean wantsToMoveForward,
                         float forwardAccelNorm, float targetRunBlend, int activeRunStyle) {
        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;

        if (!this.leftFoot.initialized || !this.rightFoot.initialized || Math.abs(scale - this.lastScale) > 0.05F) {
            this.resetToGround(entity);
            this.lastScale = scale;
        }

        if (this.leftFoot.cooldownTicks > 0) {
            this.leftFoot.cooldownTicks--;
        }
        if (this.rightFoot.cooldownTicks > 0) {
            this.rightFoot.cooldownTicks--;
        }
        if (this.pivotTurnCooldown > 0) {
            this.pivotTurnCooldown--;
        }
        if (this.avoidHesitateTicks > 0) {
            this.avoidHesitateTicks--;
        }
        if (this.avoidStartledTicks > 0) {
            this.avoidStartledTicks--;
        }
        if (this.avoidWatchTicks > 0) {
            this.avoidWatchTicks--;
            if (this.avoidWatchTicks == 0) {
                this.avoidThreatPos = null;
            }
        }

        // 统计连续真实悬空下落帧数，杜绝走 2 格小下坡时瞬间误判进入滞空姿态！
        if (!entity.onGround() && entity.getDeltaMovement().y < -0.32D) {
            this.airborneTicks++;
        } else {
            this.airborneTicks = 0;
        }

        if (this.airborneTicks >= 6) {
            this.pivotTurnActive = false;
            this.pivotLeadPlanted = false;
            this.smoothedPelvisOffsetPx = Mth.lerp(0.14F, this.smoothedPelvisOffsetPx, 0.0F);
            this.smoothedPelvisShiftXPx = Mth.lerp(0.14F, this.smoothedPelvisShiftXPx, 0.0F);
            this.smoothedTorsoPitchDeg = Mth.lerp(0.12F, this.smoothedTorsoPitchDeg, -7.0F);
            this.smoothedTorsoRollDeg = Mth.lerp(0.12F, this.smoothedTorsoRollDeg, 0.0F);
            this.smoothedHeadWatchWeight = Mth.lerp(0.14F, this.smoothedHeadWatchWeight, 0.70F);
            this.smoothedHeadWatchPitch = Mth.lerp(0.14F, this.smoothedHeadWatchPitch, 36.0F);
            this.smoothedHeadWatchYaw = Mth.lerp(0.14F, this.smoothedHeadWatchYaw, 0.0F);
            return new GaitPose(
                    this.smoothedPelvisOffsetPx, this.smoothedPelvisShiftXPx,
                    this.smoothedTorsoPitchDeg, this.smoothedTorsoRollDeg,
                    desiredBodyYawDeg,
                    14.0F, 0.0F, -9.0F, -26.0F,
                    8.0F, 0.0F, 9.0F, -18.0F,
                    16.0F, -32.0F, 22.0F,
                    16.0F, 32.0F, 22.0F,
                    this.smoothedHeadWatchWeight, this.smoothedHeadWatchPitch, this.smoothedHeadWatchYaw,
                    null
            );
        }

        double actualDx = entity.getX() - entity.xo;
        double actualDz = entity.getZ() - entity.zo;
        Vec3 horizVel = new Vec3(actualDx, 0.0D, actualDz);
        double speed = horizVel.length();
        this.smoothedHorizSpeed = Mth.lerp(0.28D, this.smoothedHorizSpeed, speed);
        // 必须具有真实持续的水平位移才视为行走，杜绝斜坡微滑或卡坡时触发原地跑步机踏步！
        boolean isMoving = this.smoothedHorizSpeed > 0.048D && speed > 0.028D;

        // 平滑当前奔跑融合度与 A/B 风格系数（0=步行，runBlend>0 时 strideStyle=0 为 B 类直立轻快跑，1 为 A 类压迫大步跑）
        float desiredRunW = (isMoving && !this.pivotTurnActive) ? Mth.clamp(targetRunBlend, 0.0F, 1.0F) : 0.0F;
        float desiredStrideW = activeRunStyle == GiantessDummyEntity.PACE_STRIDE_RUN ? 1.0F : 0.0F;
        this.smoothedRunBlend = Mth.lerp(0.16F, this.smoothedRunBlend, desiredRunW);
        if (desiredRunW > 0.05F) {
            this.smoothedStrideStyle = Mth.lerp(0.14F, this.smoothedStrideStyle, desiredStrideW);
        }
        float runW = this.smoothedRunBlend;
        float strideW = this.smoothedStrideStyle;

        if (isMoving) {
            this.idleTicks = 0;
            this.idleAnchorYaw = entity.yBodyRot;
        } else {
            this.idleTicks++;
        }

        float turnDelta = Mth.wrapDegrees(desiredBodyYawDeg - entity.yBodyRot);
        float absTurnDelta = Math.abs(turnDelta);

        // ==================== 0. 流畅一步“单腿转髋踩实 -> 立刻带转身体 -> 另一条腿空中自然带转跨出” ====================
        float allowedBodyYaw = entity.yBodyRot;
        boolean triggerPivotTrailCarry = false;

        float pivotTriggerThreshold = wantsToMoveForward ? 34.0F : 30.0F;
        if (!this.pivotTurnActive && this.pivotTurnCooldown == 0
                && absTurnDelta > pivotTriggerThreshold && (!isMoving || absTurnDelta > 52.0F)) {
            this.pivotTurnActive = true;
            this.pivotLeadIsLeft = turnDelta < 0.0F;
            float stepChunk = Mth.clamp(turnDelta, -72.0F, 72.0F);
            this.pivotStepTargetYaw = Mth.wrapDegrees(entity.yBodyRot + stepChunk);
            this.pivotStartBodyYaw = entity.yBodyRot;
            this.pivotLeadPlanted = false;
        }

        if (this.pivotTurnActive) {
            FootState leadFoot = this.pivotLeadIsLeft ? this.leftFoot : this.rightFoot;
            FootState trailFoot = this.pivotLeadIsLeft ? this.rightFoot : this.leftFoot;
            float leadYawErr = Math.abs(Mth.wrapDegrees(this.pivotStepTargetYaw - leadFoot.currentYawDeg));

            if (!this.pivotLeadPlanted) {
                if (leadYawErr < 12.0F && !leadFoot.isStepping()) {
                    this.pivotLeadPlanted = true;
                    allowedBodyYaw = wantsToMoveForward ? desiredBodyYawDeg : this.pivotStepTargetYaw;
                } else {
                    if (!leadFoot.isStepping() && !trailFoot.isStepping() && leadFoot.cooldownTicks == 0) {
                        Vec3 pivotTargetPos = findPivotFoothold(
                                entity, this.pivotLeadIsLeft, this.pivotStepTargetYaw, scale, wantsToMoveForward);
                        pivotTargetPos = this.applyFootholdAvoidance(entity, this.pivotLeadIsLeft, pivotTargetPos, scale);
                        this.startStep(leadFoot, pivotTargetPos, this.pivotStepTargetYaw);
                        this.lastMovedWasLeft = this.pivotLeadIsLeft;
                    }
                    float previewDelta = Mth.wrapDegrees(this.pivotStepTargetYaw - entity.yBodyRot);
                    allowedBodyYaw = Mth.wrapDegrees(entity.yBodyRot + previewDelta * 0.12F);
                }
            } else {
                allowedBodyYaw = wantsToMoveForward ? desiredBodyYawDeg : this.pivotStepTargetYaw;
                if (!leadFoot.isStepping() && !trailFoot.isStepping()) {
                    float trailYawErr = Math.abs(Mth.wrapDegrees(allowedBodyYaw - trailFoot.currentYawDeg));
                    if (trailYawErr > 16.0F || (wantsToMoveForward && isMoving)) {
                        triggerPivotTrailCarry = true;
                    }
                }
                float remToPivot = Math.abs(Mth.wrapDegrees(this.pivotStepTargetYaw - entity.yBodyRot));
                if (remToPivot < 11.0F || (wantsToMoveForward && trailFoot.isStepping())) {
                    this.pivotTurnActive = false;
                    this.pivotLeadPlanted = false;
                    if (!wantsToMoveForward) {
                        // 原地转身完成后给短暂冷静期，防止玩家在头顶微晃导致斜坡上频繁原地倒脚
                        this.pivotTurnCooldown = 20;
                    }
                }
            }
        } else {
            if (isMoving || wantsToMoveForward) {
                allowedBodyYaw = desiredBodyYawDeg;
            } else {
                allowedBodyYaw = Mth.wrapDegrees(entity.yBodyRot + Mth.clamp(turnDelta, -18.0F, 18.0F));
            }
        }

        // 评估当前地面平坦度（1.0 = 纯平草地/大道，0.0 = 陡坡/乱石/高低差）：
        // 纯平地上完全放松走姿（低抬脚、连贯零停顿、自然轻快迈步），仅在复杂地形时才抬高膝盖小心试探！
        double curLeftY = this.leftFoot.getContinuousGroundY();
        double curRightY = this.rightFoot.getContinuousGroundY();
        float slopeRough = Mth.clamp((Math.abs(forwardSlopeRatio) - 0.06F) / 0.24F, 0.0F, 1.0F);
        float diffRough = Mth.clamp((float) ((Math.abs(curLeftY - curRightY) - scale * 0.03D) / Math.max(0.8D, scale * 0.14D)), 0.0F, 1.0F);
        float targetFlatness = 1.0F - Mth.clamp(Math.max(slopeRough, diffRough), 0.0F, 1.0F);
        this.smoothedFlatness = Mth.lerp(0.14F, this.smoothedFlatness, targetFlatness);
        float flatness = this.smoothedFlatness;

        // 步幅阈值：纯平步行舒展轻快 (0.42*scale)，B 类日常直立跑明快有弹性 (0.52*scale)，A 类压迫大步跑超阔跨步 (0.78*scale)！
        double walkStrideRatio = Mth.lerp(flatness, 0.38D, 0.43D);
        double runStrideRatio = Mth.lerp(strideW, 0.52D, 0.78D);
        double strideThreshold = Math.max(1.15D, scale * Mth.lerp(runW, walkStrideRatio, runStrideRatio));
        // 严禁在实体实际静止（!isMoving）时把 leadOffset 挂到前方当胡萝卜诱发原地踏步！
        Vec3 forwardDir = isMoving ? horizVel.normalize() : Vec3.ZERO;
        double leadTimeTicks = Mth.lerp(runW, Mth.lerp(flatness, 11.5D, 10.0D), Mth.lerp(strideW, 8.8D, 11.5D));
        double leadMinRatio = Mth.lerp(runW, Mth.lerp(flatness, 0.42D, 0.50D), Mth.lerp(strideW, 0.62D, 0.78D));
        double leadMaxRatio = Mth.lerp(runW, 0.94D, Mth.lerp(strideW, 1.12D, 1.28D));
        double leadDistance = isMoving
                ? Mth.clamp(this.smoothedHorizSpeed * leadTimeTicks, strideThreshold * leadMinRatio, strideThreshold * leadMaxRatio)
                : 0.0D;
        Vec3 leadOffset = isMoving ? forwardDir.scale(leadDistance) : Vec3.ZERO;

        Vec3 bestLeft = findBestFoothold(entity, true, leadOffset, this.rightFoot.currentWorldPos, scale);
        Vec3 bestRight = findBestFoothold(entity, false, leadOffset, this.leftFoot.currentWorldPos, scale);

        double maxTether = Math.max(5.0D, scale * (1.45D + 0.40D * runW));
        if (this.leftFoot.currentWorldPos.distanceTo(bestLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(bestRight) > maxTether) {
            this.resetToGround(entity);
        }

        // ==================== 1 & 2. 步态双内核：步行脚锁步态 <-> 奔跑连续相位剪刀步（零浮空、零坐椅子、绝不顺拐！） ====================
        Vec3 landedPos = null;
        boolean inLeadPivot = this.isHoldingForPivotStep();

        if (runW > 0.22F && isMoving && !inLeadPivot) {
            // 刚切入奔跑时，按当前哪只脚靠前自动对齐初始相位，让起跑第一步丝滑衔接零抽搐！
            if (!this.runPhaseSynced) {
                Vec3 lCurPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
                Vec3 rCurPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);
                this.runPhase = (lCurPx.z <= rCurPx.z) ? 0.0F : Mth.PI;
                this.prevLeftInStance = (lCurPx.z <= rCurPx.z);
                this.prevRightInStance = !this.prevLeftInStance;
                this.runPhaseSynced = true;
            }

            // 由真实前进距离推进相位（绝不滑步！B 类轻快紧凑步幅，A 类压迫大跨步幅）
            double fullCycleBlocks = Math.max(2.2D, scale * Mth.lerp(strideW, 1.02D, 1.48D));
            float phaseStep = (float) ((speed / fullCycleBlocks) * Mth.TWO_PI);
            this.runPhase = (this.runPhase + phaseStep) % Mth.TWO_PI;

            // 着地相占比：B 类 44%（轻盈短腾空），A 类 38%（强劲长腾空大跨步）
            float stanceRad = Mth.PI * Mth.lerp(strideW, 0.88F, 0.76F);
            float leftTheta = this.runPhase;
            float rightTheta = (this.runPhase + Mth.PI) % Mth.TWO_PI;
            boolean leftInStance = leftTheta < stanceRad;
            boolean rightInStance = rightTheta < stanceRad;

            // 触地瞬间触发精准同步的重踏脚步声与落地缓冲
            if (leftInStance && !this.prevLeftInStance) {
                landedPos = this.leftFoot.currentWorldPos;
            } else if (rightInStance && !this.prevRightInStance) {
                landedPos = this.rightFoot.currentWorldPos;
            }
            this.prevLeftInStance = leftInStance;
            this.prevRightInStance = rightInStance;

            Vec3 targetRunLeft = sampleKinematicRunFootWorld(entity, true, leftTheta, stanceRad, scale, strideW);
            Vec3 targetRunRight = sampleKinematicRunFootWorld(entity, false, rightTheta, stanceRad, scale, strideW);

            // 融合平滑追踪（起跑过渡区 runW ∈ [0.22, 1.0] 平滑切入，满速后紧贴真实步态相位！）
            double trackAlpha = Mth.lerp(Mth.clamp((runW - 0.22F) / 0.55F, 0.0F, 1.0F), 0.38D, 0.82D);
            this.leftFoot.currentWorldPos = this.leftFoot.currentWorldPos.lerp(targetRunLeft, trackAlpha);
            this.rightFoot.currentWorldPos = this.rightFoot.currentWorldPos.lerp(targetRunRight, trackAlpha);
            this.leftFoot.stepStartPos = this.leftFoot.currentWorldPos;
            this.leftFoot.stepTargetPos = targetRunLeft;
            this.rightFoot.stepStartPos = this.rightFoot.currentWorldPos;
            this.rightFoot.stepTargetPos = targetRunRight;
            this.leftFoot.currentYawDeg = Mth.rotLerp(0.35F, this.leftFoot.currentYawDeg, entity.yBodyRot);
            this.rightFoot.currentYawDeg = Mth.rotLerp(0.35F, this.rightFoot.currentYawDeg, entity.yBodyRot);
            this.leftFoot.stepProgress = leftInStance ? 1.0F : (leftTheta - stanceRad) / (Mth.TWO_PI - stanceRad);
            this.rightFoot.stepProgress = rightInStance ? 1.0F : (rightTheta - stanceRad) / (Mth.TWO_PI - stanceRad);
            this.leftFoot.cooldownTicks = 0;
            this.rightFoot.cooldownTicks = 0;

            if (landedPos != null) {
                // 落地瞬间更新为当前真实落点并施加柔和吸震缓冲
                landedPos = (leftInStance && this.leftFoot.stepProgress >= 0.99F)
                        ? this.leftFoot.currentWorldPos : this.rightFoot.currentWorldPos;
                this.landingDipPx = Mth.lerp(strideW, -0.58F, -1.18F);
            }
        } else {
            // 退出奔跑切回步行/站立：将双脚平滑落回真实接地步态，绝不抽动！
            if (this.runPhaseSynced) {
                this.runPhaseSynced = false;
                double ly = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), this.leftFoot.currentWorldPos.x, this.leftFoot.currentWorldPos.z, entity.getY(), scale);
                double ry = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), this.rightFoot.currentWorldPos.x, this.rightFoot.currentWorldPos.z, entity.getY(), scale);
                this.leftFoot.currentWorldPos = new Vec3(this.leftFoot.currentWorldPos.x, ly, this.leftFoot.currentWorldPos.z);
                this.rightFoot.currentWorldPos = new Vec3(this.rightFoot.currentWorldPos.x, ry, this.rightFoot.currentWorldPos.z);
                this.leftFoot.stepProgress = 1.0F;
                this.rightFoot.stepProgress = 1.0F;
            }

            // 1. 滞后脚空中自然带转 + 步行严格互斥交替迈步（斜坡静止零原地左右倒脚！）
            if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
                if (triggerPivotTrailCarry) {
                    boolean trailIsLeft = !this.pivotLeadIsLeft;
                    FootState trailFoot = trailIsLeft ? this.leftFoot : this.rightFoot;
                    float carryTargetYaw = wantsToMoveForward ? desiredBodyYawDeg : this.pivotStepTargetYaw;
                    Vec3 carryTargetPos;
                    if (wantsToMoveForward && !entity.horizontalCollision) {
                        Vec3 forwardAnchor = GiantessKinematics.modelPxToWorldAtYaw(
                                entity, carryTargetYaw, trailIsLeft ? 2.2D : -2.2D, 0.0D, -2.4D);
                        double gy = GiantessMacroLocomotion.sampleFootSurfaceY(
                                entity.level(), forwardAnchor.x, forwardAnchor.z, entity.getY(), scale);
                        carryTargetPos = new Vec3(forwardAnchor.x, gy, forwardAnchor.z);
                    } else {
                        Vec3 squareAnchor = GiantessKinematics.modelPxToWorldAtYaw(
                                entity, carryTargetYaw, trailIsLeft ? 2.2D : -2.2D, 0.0D, 0.0D);
                        double gy = GiantessMacroLocomotion.sampleFootSurfaceY(
                                entity.level(), squareAnchor.x, squareAnchor.z, entity.getY(), scale);
                        carryTargetPos = new Vec3(squareAnchor.x, gy, squareAnchor.z);
                    }
                    carryTargetPos = this.applyFootholdAvoidance(entity, trailIsLeft, carryTargetPos, scale);
                    this.startStep(trailFoot, carryTargetPos, carryTargetYaw);
                    this.lastMovedWasLeft = trailIsLeft;
                } else if (!this.isHoldingForPivotStep()) {
                    Vec3 leftLocalCur = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
                    Vec3 rightLocalCur = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

                    float leftTwist = Math.abs(Mth.wrapDegrees(this.leftFoot.currentYawDeg - entity.yBodyRot));
                    float rightTwist = Math.abs(Mth.wrapDegrees(this.rightFoot.currentYawDeg - entity.yBodyRot));

                    boolean leftNeeds;
                    boolean rightNeeds;
                    double leftErr = horizontalDist(this.leftFoot.currentWorldPos, bestLeft);
                    double rightErr = horizontalDist(this.rightFoot.currentWorldPos, bestRight);
                    double minMeaningfulStep = Math.max(0.85D, scale * 0.18D);

                    if (isMoving) {
                        double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - bestLeft.y);
                        double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - bestRight.y);
                        double vertTrigger = Math.max(1.5D, scale * 0.28D);

                        leftNeeds = this.leftFoot.cooldownTicks == 0
                                && (leftErr > strideThreshold
                                || (leftVertErr > vertTrigger && leftErr > strideThreshold * 0.55D)
                                || leftTwist > 34.0F);
                        rightNeeds = this.rightFoot.cooldownTicks == 0
                                && (rightErr > strideThreshold
                                || (rightVertErr > vertTrigger && rightErr > strideThreshold * 0.55D)
                                || rightTwist > 34.0F);
                    } else {
                        double leftHipOffset = Math.hypot(leftLocalCur.x - 2.2D, leftLocalCur.z);
                        double rightHipOffset = Math.hypot(rightLocalCur.x + 2.2D, rightLocalCur.z);
                        boolean allowPosAdjust = this.idleTicks < 24;
                        leftNeeds = this.leftFoot.cooldownTicks == 0
                                && (leftTwist > 32.0F
                                || (allowPosAdjust && leftHipOffset > 4.8D && leftErr > Math.max(minMeaningfulStep, scale * 0.36D)));
                        rightNeeds = this.rightFoot.cooldownTicks == 0
                                && (rightTwist > 32.0F
                                || (allowPosAdjust && rightHipOffset > 4.8D && rightErr > Math.max(minMeaningfulStep, scale * 0.36D)));
                    }

                    float stepAimYaw = isMoving
                            ? Mth.wrapDegrees(entity.yBodyRot + Mth.clamp(turnDelta, -45.0F, 45.0F))
                            : entity.yBodyRot;
                    if (leftNeeds && rightNeeds) {
                        if (leftTwist > rightTwist + 8.0F || leftErr > rightErr * 1.15D || !this.lastMovedWasLeft) {
                            Vec3 safeLeft = this.applyFootholdAvoidance(entity, true, bestLeft, scale);
                            this.startStep(this.leftFoot, safeLeft, stepAimYaw);
                            this.lastMovedWasLeft = true;
                        } else {
                            Vec3 safeRight = this.applyFootholdAvoidance(entity, false, bestRight, scale);
                            this.startStep(this.rightFoot, safeRight, stepAimYaw);
                            this.lastMovedWasLeft = false;
                        }
                    } else if (leftNeeds) {
                        Vec3 safeLeft = this.applyFootholdAvoidance(entity, true, bestLeft, scale);
                        this.startStep(this.leftFoot, safeLeft, stepAimYaw);
                        this.lastMovedWasLeft = true;
                    } else if (rightNeeds) {
                        Vec3 safeRight = this.applyFootholdAvoidance(entity, false, bestRight, scale);
                        this.startStep(this.rightFoot, safeRight, stepAimYaw);
                        this.lastMovedWasLeft = false;
                    }
                }
            }

            // 2. 推进步行摆动脚轨迹（纯平地轻快贴地掠过，复杂山地自动高抬腿越障）
            float roughWalkDuration = Mth.clamp(9.5F + scale * 0.28F, 10.5F, 25.0F);
            float flatWalkDuration = Mth.clamp(7.5F + scale * 0.20F, 8.2F, 18.5F);
            float walkDuration = Mth.lerp(flatness, roughWalkDuration, flatWalkDuration);
            float stepDurationTicks = inLeadPivot
                    ? Mth.clamp(8.5F + scale * 0.18F, 9.5F, 18.0F)
                    : walkDuration;
            float stepDelta = 1.0F / stepDurationTicks;
            if (this.avoidHesitateTicks > 0) {
                stepDelta *= 0.55F;
            }

            double flatWalkArc = Math.max(0.40D, scale * 0.095D);
            double roughWalkArc = Math.max(0.90D, scale * 0.23D);
            double walkArcHeight = inLeadPivot
                    ? Math.max(0.55D, scale * 0.14D)
                    : Mth.lerp(flatness, roughWalkArc, flatWalkArc);
            if (this.avoidStartledTicks > 0) {
                walkArcHeight += scale * 0.11D;
            }

            int walkCooldown = Math.round(Mth.lerp(flatness, (float) STEP_COOLDOWN_TICKS, 1.0F));
            int idleCool = isMoving ? walkCooldown : 16;
            if (this.advanceFoot(entity, true, this.leftFoot, bestLeft, stepDelta, walkArcHeight, scale,
                    isMoving && !inLeadPivot && !triggerPivotTrailCarry)) {
                landedPos = this.leftFoot.currentWorldPos;
                this.leftFoot.cooldownTicks = idleCool;
                if (this.pivotTurnActive && this.pivotLeadIsLeft) {
                    this.pivotLeadPlanted = true;
                }
            }
            if (this.advanceFoot(entity, false, this.rightFoot, bestRight, stepDelta, walkArcHeight, scale,
                    isMoving && !inLeadPivot && !triggerPivotTrailCarry)) {
                landedPos = this.rightFoot.currentWorldPos;
                this.rightFoot.cooldownTicks = idleCool;
                if (this.pivotTurnActive && !this.pivotLeadIsLeft) {
                    this.pivotLeadPlanted = true;
                }
            }

            if (landedPos != null) {
                this.landingDipPx = Mth.lerp(flatness, -0.24F, -0.12F);
            }
        }
        this.landingDipPx = Mth.lerp(Mth.lerp(runW, 0.20F, 0.28F), this.landingDipPx, 0.0F);

        // 3. 稳态重心高度（奔跑态对称弹性波：支撑中段柔顺缓冲下沉、蹬离瞬间轻盈上弹，绝不浮空飘着！）
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        double leftGroundY = this.leftFoot.getContinuousGroundY();
        double rightGroundY = this.rightFoot.getContinuousGroundY();
        double leftGroundPxY = (leftGroundY - entity.getY()) / unit;
        double rightGroundPxY = (rightGroundY - entity.getY()) / unit;
        double lowerTrackPxY = Math.min(leftGroundPxY, rightGroundPxY);

        float targetPelvisPx;
        GiantessRigProportions rig = entity.getRigProportions();
        if (this.runPhaseSynced && runW > 0.22F) {
            // 跑步周期双峰骨盆弹性波：
            // 支撑中段（φ ≈ 0.4π 或 1.4π）骨盆最低柔和屈膝缓冲；蹬离腾空瞬间（φ ≈ 0.85π 或 1.85π）轻盈弹出！
            // 全程紧贴大地、只做克制优雅的 [-0.85, +0.35] px (B类) / [-1.35, +0.55] px (A类) 弹性起伏，绝不浮空！
            float bounceWave = -Mth.sin(2.0F * this.runPhase);
            float baseDrop = Mth.lerp(strideW, -0.45F, -0.92F);
            float bounceAmp = Mth.lerp(strideW, 0.55F, 0.85F);
            float runPelvis = baseDrop + bounceWave * bounceAmp + this.landingDipPx * 0.45F;
            // 确保双脚中支撑脚绝不被拉脱节（按当前模型真实腿长约束上限）
            double leftStanceLim = computeStancePelvisPx(leftFootPx, rig.hipX(), rig);
            double rightStanceLim = computeStancePelvisPx(rightFootPx, -rig.hipX(), rig);
            double maxReachLim = Math.max(leftStanceLim, rightStanceLim) + 0.35D;
            targetPelvisPx = (float) Mth.clamp(Math.min(runPelvis, maxReachLim), -3.2D, 0.90D);
        } else {
            double walkPelvisBase = Mth.lerp(flatness, -0.30D, -0.06D);
            double steadyCruisePelvisPx = lowerTrackPxY + walkPelvisBase;

            double leftStanceLimit = computeStancePelvisPx(leftFootPx, rig.hipX(), rig);
            double rightStanceLimit = computeStancePelvisPx(rightFootPx, -rig.hipX(), rig);
            double stanceLimitPx;
            if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
                stanceLimitPx = rightStanceLimit;
            } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
                stanceLimitPx = leftStanceLimit;
            } else {
                stanceLimitPx = Math.min(leftStanceLimit, rightStanceLimit);
            }

            float rawBouncePx = 0.0F;
            if (isMoving && flatness > 0.4F) {
                float lWave = this.leftFoot.isStepping() ? Mth.sin(this.leftFoot.stepProgress * Mth.PI) : 0.0F;
                float rWave = this.rightFoot.isStepping() ? Mth.sin(this.rightFoot.stepProgress * Mth.PI) : 0.0F;
                rawBouncePx = (Math.max(lWave, rWave) - 0.25F) * 0.18F * flatness;
            }
            this.smoothedBouncePx = Mth.lerp(0.28F, this.smoothedBouncePx, rawBouncePx);

            double rawTargetPelvis = Math.min(steadyCruisePelvisPx + this.smoothedBouncePx, stanceLimitPx) + this.landingDipPx;
            targetPelvisPx = (float) Mth.clamp(rawTargetPelvis, -5.5D, 2.5D);
        }
        this.smoothedPelvisOffsetPx = Mth.lerp(Mth.lerp(runW, 0.16F, 0.36F), this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 计算支撑多边形中心（单脚支撑时压向着地支撑脚，奔跑时横向晃动更收紧利落）
        double supportCenterX;
        if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            float phase = Mth.sin(this.leftFoot.stepProgress * Mth.PI);
            supportCenterX = Mth.lerp(phase, (leftFootPx.x + rightFootPx.x) * 0.5D, rightFootPx.x * 0.45D);
        } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
            float phase = Mth.sin(this.rightFoot.stepProgress * Mth.PI);
            supportCenterX = Mth.lerp(phase, (leftFootPx.x + rightFootPx.x) * 0.5D, leftFootPx.x * 0.45D);
        } else {
            supportCenterX = (leftFootPx.x + rightFootPx.x) * 0.5D;
        }
        double shiftScale = Mth.lerp(runW, 0.45D, Mth.lerp(strideW, 0.34D, 0.48D));
        float targetShiftX = (float) Mth.clamp(supportCenterX * shiftScale, -0.85D, 0.85D);
        this.smoothedPelvisShiftXPx = Mth.lerp(0.16F, this.smoothedPelvisShiftXPx, targetShiftX);

        // 4. 真实物理重心失衡 + 加速度动态俯仰（核心：起跑前 ~1 秒加速前倾 -> 巡航稳速后腰背立刻挺直！）
        float absSlope = Math.abs(forwardSlopeRatio);
        float steepSlopeNeed = Mth.clamp((absSlope - 0.22F) / 0.50F, 0.0F, 1.0F);

        double footHeightDiff = Math.abs(leftGroundY - rightGroundY);
        float rawUneven = (float) (footHeightDiff / Math.max(1.5D, scale * 0.16D));
        float unevenNeed = Mth.clamp((rawUneven - 0.38F) / 0.62F, 0.0F, 1.0F);

        float lateralBiasLeft = (float) Mth.clamp(
                (rightGroundPxY - leftGroundPxY) * 0.55D + (this.smoothedPelvisShiftXPx - supportCenterX * 0.5D) * 0.35D,
                -1.2D, 1.2D);
        float lateralNeed = Mth.clamp((Math.abs(lateralBiasLeft) - 0.28F) / 0.72F, 0.0F, 1.0F);

        // 躯干俯仰力学公式：
        // - 巡航基础微倾：步行 -2.0°；B 类日常跑重心稳定后几乎直立（仅 -2.6°）；A 类压迫大步跑保持有力前倾（-8.2°）
        // - 加速度前倾项（前 ~1 秒起跑加速 forwardAccelNorm > 0）：
        //     B 类叠加约 -10° 起跑前倾，待加速结束 forwardAccelNorm -> 0 自动回正直立！
        //     A 类叠加约 -12° 爆发前倾（合计达 -18°~-20° 冲锋感），巡航后平稳回到 -8° 压迫姿态！
        // - 刹车减速项（forwardAccelNorm < 0）：身体自然顺势微后仰抵消惯性刹停！
        float cruiseLean = isMoving
                ? Mth.lerp(runW, -2.0F, Mth.lerp(strideW, -2.6F, -8.2F))
                : 0.0F;
        float accelGain = Mth.lerp(runW, 5.5F, Mth.lerp(strideW, 10.5F, 12.0F));
        float accelPitch = Mth.clamp(-forwardAccelNorm * accelGain, -13.0F, 8.5F);
        float slopePitch = forwardSlopeRatio > 0.0F
                ? -forwardSlopeRatio * 18.0F
                : -forwardSlopeRatio * 13.0F;
        float targetTorsoPitch = Mth.clamp(cruiseLean + accelPitch + slopePitch, -22.0F, 11.0F);
        this.smoothedTorsoPitchDeg = Mth.lerp(Mth.lerp(runW, 0.12F, 0.17F), this.smoothedTorsoPitchDeg, targetTorsoPitch);

        // 脊柱侧倾：反向拉回侧向重心偏移（跑步步频快时略微增加灵动反倾）
        float targetTorsoRoll = Mth.clamp(-lateralBiasLeft * 6.5F, -8.5F, 8.5F);
        this.smoothedTorsoRollDeg = Mth.lerp(0.14F, this.smoothedTorsoRollDeg, targetTorsoRoll);

        // 不对称配重双臂：平地平稳行走/奔跑时配重外展为 0（让位给屈肘跑步摆臂）；仅陡坡/失衡时张臂配重
        float baseAbduct = Mth.clamp(steepSlopeNeed * 0.85F + unevenNeed * 0.65F + lateralNeed * 0.45F, 0.0F, 1.0F);
        // 跑步态下略微降低轻微起伏的抬手灵敏度，防止跑起来无故摊手
        baseAbduct *= Mth.lerp(runW, 1.0F, 0.65F);
        float rightCounterExtra = Mth.clamp(lateralBiasLeft * 0.55F, 0.0F, 0.55F) * Math.max(unevenNeed, lateralNeed);
        float leftCounterExtra = Mth.clamp(-lateralBiasLeft * 0.55F, 0.0F, 0.55F) * Math.max(unevenNeed, lateralNeed);

        float targetLeftAbduct = Mth.clamp(baseAbduct * 36.0F + leftCounterExtra * 22.0F, 0.0F, 48.0F);
        float targetRightAbduct = Mth.clamp(baseAbduct * 36.0F + rightCounterExtra * 22.0F, 0.0F, 48.0F);
        float targetBalForwardX = steepSlopeNeed > 0.01F
                ? (forwardSlopeRatio > 0.0F ? 16.0F * steepSlopeNeed : -12.0F * steepSlopeNeed)
                : 0.0F;

        this.smoothedLeftBalAbduct = Mth.lerp(0.12F, this.smoothedLeftBalAbduct, targetLeftAbduct);
        this.smoothedRightBalAbduct = Mth.lerp(0.12F, this.smoothedRightBalAbduct, targetRightAbduct);
        this.smoothedBalForwardX = Mth.lerp(0.12F, this.smoothedBalForwardX, targetBalForwardX);

        // 5. 头部看路：仅在坡度较陡或即将跨过明显高度差时低头观察目标落脚点，平地跑步抬头看前方/玩家
        FootState activeStepFoot = this.leftFoot.isStepping() ? this.leftFoot
                : (this.rightFoot.isStepping() ? this.rightFoot : null);
        float targetWatchWeight = 0.0F;
        float targetWatchPitch = 0.0F;
        float targetWatchYaw = 0.0F;
        if (activeStepFoot != null && !(this.runPhaseSynced && runW > 0.35F)) {
            double stepVertChange = Math.abs(activeStepFoot.stepTargetPos.y - activeStepFoot.stepStartPos.y);
            float stepCaution = Mth.clamp((float) ((stepVertChange - scale * 0.06D) / Math.max(1.0D, scale * 0.14D)), 0.0F, 1.0F);
            float totalCaution = Mth.clamp(steepSlopeNeed * 0.85F + unevenNeed * 0.65F + stepCaution * 0.85F, 0.0F, 1.0F);
            if (totalCaution > 0.12F) {
                targetWatchWeight = Mth.clamp(totalCaution * 0.88F, 0.0F, 0.88F);
                Vec3 eyePx = new Vec3(this.smoothedPelvisShiftXPx, 28.0D + this.smoothedPelvisOffsetPx, 0.0D);
                Vec3 targetFootPx = GiantessKinematics.worldToModelPx(entity, activeStepFoot.stepTargetPos);
                Vec3 toFoot = targetFootPx.subtract(eyePx);
                double horizD = Math.max(1.0D, Math.hypot(toFoot.x, toFoot.z));
                targetWatchPitch = (float) Mth.clamp(Math.toDegrees(Math.atan2(-toFoot.y, horizD)) * 0.72D, 16.0D, 52.0D);
                targetWatchYaw = (float) Mth.clamp(Math.toDegrees(Math.atan2(toFoot.x, Math.max(1.5D, -toFoot.z))) * 0.55D, -28.0D, 28.0D);
            }
        }
        if (this.avoidWatchTicks > 0 && this.avoidThreatPos != null) {
            // 发现脚下有实体需要避让或急刹时，立刻触发低头小心注视脚下！
            Vec3 eyePx = new Vec3(this.smoothedPelvisShiftXPx, 28.0D + this.smoothedPelvisOffsetPx, 0.0D);
            Vec3 threatPx = GiantessKinematics.worldToModelPx(entity, this.avoidThreatPos);
            Vec3 toThreat = threatPx.subtract(eyePx);
            double horizD = Math.max(1.0D, Math.hypot(toThreat.x, toThreat.z));
            float avoidPitch = (float) Mth.clamp(Math.toDegrees(Math.atan2(-toThreat.y, horizD)) * 0.85D, 20.0D, 60.0D);
            float avoidYaw = (float) Mth.clamp(Math.toDegrees(Math.atan2(toThreat.x, Math.max(1.5D, -toThreat.z))) * 0.65D, -36.0D, 36.0D);
            float avoidWeight = this.avoidHesitateTicks > 0 ? 0.94F : 0.78F;
            if (avoidWeight > targetWatchWeight) {
                targetWatchWeight = avoidWeight;
                targetWatchPitch = avoidPitch;
                targetWatchYaw = avoidYaw;
            }
        }
        this.smoothedHeadWatchWeight = Mth.lerp(0.12F, this.smoothedHeadWatchWeight, targetWatchWeight);
        this.smoothedHeadWatchPitch = Mth.lerp(0.14F, this.smoothedHeadWatchPitch, targetWatchPitch);
        this.smoothedHeadWatchYaw = Mth.lerp(0.14F, this.smoothedHeadWatchYaw, targetWatchYaw);

        // 6. 3D 2-Bone Leg IK + 步行/B类直立跑/A类压迫大步跑三态屈肘摆臂（严格使用当前模型实测髋枢轴与腿长）
        Vec3 leftHipPx = new Vec3(rig.hipX() + this.smoothedPelvisShiftXPx, rig.hipY() + this.smoothedPelvisOffsetPx, rig.hipZ());
        Vec3 rightHipPx = new Vec3(-rig.hipX() + this.smoothedPelvisShiftXPx, rig.hipY() + this.smoothedPelvisOffsetPx, rig.hipZ());

        float leftHipYaw = Mth.clamp(Mth.wrapDegrees(this.leftFoot.currentYawDeg - entity.yBodyRot), -52.0F, 52.0F);
        float rightHipYaw = Mth.clamp(Mth.wrapDegrees(this.rightFoot.currentYawDeg - entity.yBodyRot), -52.0F, 52.0F);

        GiantessKinematics.LegIKResult leftIK = GiantessKinematics.solveLeg2BoneIK(
                leftHipPx, leftFootPx, rig.legUpperLen(), rig.legLowerLen(), true, leftHipYaw);
        GiantessKinematics.LegIKResult rightIK = GiantessKinematics.solveLeg2BoneIK(
                rightHipPx, rightFootPx, rig.legUpperLen(), rig.legLowerLen(), false, rightHipYaw);

        boolean anyStepping = this.leftFoot.isStepping() || this.rightFoot.isStepping();
        float swingEnable = (isMoving || anyStepping) ? 1.0F : 0.0F;
        // 数学定理级 100% 防顺拐摆臂信号（正值表示「左脚在前、右脚在后 -> 右臂前摆 +rotX、左臂后摆 -rotX」）：
        // - 奔跑态：直接取 cos(runPhase)！当 φ=0 时左脚精准落在最前方、右脚在最后方，cos(0)=+1 -> 右臂最前、左臂最后，
        //           与双腿同源零滞后，任何速度任何体型 100.00% 绝不可能顺拐！
        // - 步行态：取 (rightFootPx.z - leftFootPx.z)（-Z 为前，左脚在前时 rightZ - leftZ > 0 -> 右臂前摆、左臂后摆）！
        float walkSwingSignal = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 5.5D), -1.25F, 1.25F) * swingEnable;
        float runSwingSignal = Mth.cos(this.runPhase) * swingEnable;
        float desiredSwingSignal = this.runPhaseSynced ? Mth.lerp(runW, walkSwingSignal, runSwingSignal) : walkSwingSignal;
        float swingFollowAlpha = this.runPhaseSynced ? 0.85F : 0.55F;
        this.smoothedArmSwing = Mth.lerp(swingFollowAlpha, this.smoothedArmSwing, desiredSwingSignal);

        float leftBalRatio = this.smoothedLeftBalAbduct / 48.0F;
        float rightBalRatio = this.smoothedRightBalAbduct / 48.0F;

        // 摆臂参数随步伐形态连续变形（严格异侧：smoothedArmSwing > 0 表示左脚在前 -> 右臂前摆 +、左臂后摆 -）：
        // - 纯平步行：自然放松优雅摆臂（±24°，肘弯 6°~18°）
        // - B 类日常直立跑：手肘自然屈起贴近腰肋（后摆微展 46° ~ 前摆微收 72°），清爽轻盈前后摆（±28°）
        // - A 类压迫大步跑：强力爆发泵臂配重（±48°，后摆 58° ~ 前摆高抬 90°）
        float walkArmAmp = Mth.lerp(flatness, 19.0F, 24.0F);
        float armSwingAmp = Mth.lerp(runW, walkArmAmp, Mth.lerp(strideW, 28.0F, 48.0F));
        float armForwardBias = Mth.lerp(runW, 0.0F, Mth.lerp(strideW, -3.0F, 1.0F));
        float baseElbowBend = Mth.lerp(runW, Mth.lerp(flatness, 10.0F, 6.0F), Mth.lerp(strideW, 46.0F, 58.0F));
        float swingElbowExtra = Mth.lerp(runW, 13.0F, Mth.lerp(strideW, 26.0F, 32.0F));
        float baseArmOutZ = Mth.lerp(runW, 2.8F, Mth.lerp(strideW, 4.0F, 7.5F));

        float leftSwingFwd = -this.smoothedArmSwing; // 左臂前摆量（右腿在前时 > 0）
        float rightSwingFwd = this.smoothedArmSwing; // 右臂前摆量（左腿在前时 > 0）

        float leftArmX = armSwingAmp * leftSwingFwd + armForwardBias + this.smoothedBalForwardX;
        float leftArmZ = -(baseArmOutZ + this.smoothedLeftBalAbduct);
        float leftArmLowerX = Mth.clamp(
                baseElbowBend + swingElbowExtra * Math.max(0.0F, leftSwingFwd) + 16.0F * leftBalRatio,
                6.0F, 96.0F);

        float rightArmX = armSwingAmp * rightSwingFwd + armForwardBias + this.smoothedBalForwardX;
        float rightArmZ = baseArmOutZ + this.smoothedRightBalAbduct;
        float rightArmLowerX = Mth.clamp(
                baseElbowBend + swingElbowExtra * Math.max(0.0F, rightSwingFwd) + 16.0F * rightBalRatio,
                6.0F, 96.0F);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                this.smoothedPelvisShiftXPx,
                this.smoothedTorsoPitchDeg,
                this.smoothedTorsoRollDeg,
                allowedBodyYaw,
                leftIK.upperRotXDeg(), leftIK.upperRotYDeg(), leftIK.upperRotZDeg(), leftIK.lowerRotXDeg(),
                rightIK.upperRotXDeg(), rightIK.upperRotYDeg(), rightIK.upperRotZDeg(), rightIK.lowerRotXDeg(),
                leftArmX, leftArmZ, leftArmLowerX,
                rightArmX, rightArmZ, rightArmLowerX,
                this.smoothedHeadWatchWeight,
                this.smoothedHeadWatchPitch,
                this.smoothedHeadWatchYaw,
                landedPos
        );
    }

    private static double computeStancePelvisPx(Vec3 footPx, double hipX, GiantessRigProportions rig) {
        double dx = footPx.x - hipX;
        double dz = footPx.z - rig.hipZ();
        double horizSq = dx * dx + dz * dz;
        double reach = Math.max(STANCE_LEG_REACH_PX, rig.totalLegLen() * 0.99D);
        double maxVertReach = Math.sqrt(Math.max(16.0D, reach * reach - horizSq));
        return footPx.y + maxVertReach - rig.hipY();
    }

    public void resetToGround(GiantessDummyEntity entity) {
        float scale = entity.getGiantessScale();
        Vec3 leftInit = findBestFoothold(entity, true, Vec3.ZERO, null, scale);
        Vec3 rightInit = findBestFoothold(entity, false, Vec3.ZERO, leftInit, scale);

        this.leftFoot.currentWorldPos = leftInit;
        this.leftFoot.stepStartPos = leftInit;
        this.leftFoot.stepTargetPos = leftInit;
        this.leftFoot.currentYawDeg = entity.yBodyRot;
        this.leftFoot.stepStartYawDeg = entity.yBodyRot;
        this.leftFoot.stepTargetYawDeg = entity.yBodyRot;
        this.leftFoot.stepProgress = 1.0F;
        this.leftFoot.cooldownTicks = 0;
        this.leftFoot.initialized = true;

        this.rightFoot.currentWorldPos = rightInit;
        this.rightFoot.stepStartPos = rightInit;
        this.rightFoot.stepTargetPos = rightInit;
        this.rightFoot.currentYawDeg = entity.yBodyRot;
        this.rightFoot.stepStartYawDeg = entity.yBodyRot;
        this.rightFoot.stepTargetYawDeg = entity.yBodyRot;
        this.rightFoot.stepProgress = 1.0F;
        this.rightFoot.cooldownTicks = 0;
        this.rightFoot.initialized = true;

        this.smoothedPelvisOffsetPx = -0.22F;
        this.smoothedPelvisShiftXPx = 0.0F;
        this.landingDipPx = 0.0F;
        this.smoothedRunBlend = 0.0F;
        this.smoothedBouncePx = 0.0F;
        this.runPhase = 0.0F;
        this.runPhaseSynced = false;
        this.prevLeftInStance = true;
        this.prevRightInStance = true;
        this.idleAnchorYaw = entity.yBodyRot;
        this.airborneTicks = 0;
        this.smoothedHorizSpeed = 0.0D;
        this.pivotTurnCooldown = 0;
        this.pivotTurnActive = false;
        this.pivotLeadPlanted = false;
    }

    /**
     * 攀岩结束平稳衔接步态：直接继承攀岩结束瞬间的真实双脚落点，避免瞬移抽动。
     */
    public void syncFromExternalFeet(Vec3 leftWorld, Vec3 rightWorld, float bodyYaw) {
        this.leftFoot.currentWorldPos = leftWorld;
        this.leftFoot.stepStartPos = leftWorld;
        this.leftFoot.stepTargetPos = leftWorld;
        this.leftFoot.currentYawDeg = bodyYaw;
        this.leftFoot.stepStartYawDeg = bodyYaw;
        this.leftFoot.stepTargetYawDeg = bodyYaw;
        this.leftFoot.stepProgress = 1.0F;
        this.leftFoot.cooldownTicks = 4;
        this.leftFoot.initialized = true;

        this.rightFoot.currentWorldPos = rightWorld;
        this.rightFoot.stepStartPos = rightWorld;
        this.rightFoot.stepTargetPos = rightWorld;
        this.rightFoot.currentYawDeg = bodyYaw;
        this.rightFoot.stepStartYawDeg = bodyYaw;
        this.rightFoot.stepTargetYawDeg = bodyYaw;
        this.rightFoot.stepProgress = 1.0F;
        this.rightFoot.cooldownTicks = 4;
        this.rightFoot.initialized = true;

        this.idleAnchorYaw = bodyYaw;
        this.airborneTicks = 0;
        this.runPhaseSynced = false;
        this.pivotTurnActive = false;
        this.pivotLeadPlanted = false;
    }

    private static Vec3 findPivotFoothold(GiantessDummyEntity entity, boolean isLeft,
                                          float targetYawDeg, float scale, boolean steppingIntoWalk) {
        double signX = isLeft ? 1.0D : -1.0D;
        // 若准备朝新方向起走，领路脚顺势往新朝向前方多探一点，踩实瞬间立刻形成向前推进的支点！
        double forwardZ = steppingIntoWalk ? -1.85D : -0.85D;
        Vec3 anchor = GiantessKinematics.modelPxToWorldAtYaw(entity, targetYawDeg, 2.45D * signX, 0.0D, forwardZ);
        double gy = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), anchor.x, anchor.z, entity.getY(), scale);
        return new Vec3(anchor.x, gy, anchor.z);
    }

    private static Vec3 findBestFoothold(GiantessDummyEntity entity, boolean isLeft,
                                         Vec3 leadOffset, @Nullable Vec3 otherFootWorld, float scale) {
        Level level = entity.level();
        double signX = isLeft ? 1.0D : -1.0D;
        double legMaxComfortDiff = scale * 0.40D;
        double probeRadius = Math.max(0.8D, scale * 0.08D);
        double heightScaleNorm = Math.max(1.0D, scale * 0.14D);
        Vec3 desiredCenterWorld = entity.position().add(leadOffset);

        Vec3 bestPos = null;
        double bestScore = -1.0E9D;

        for (int i = 0; i < LEFT_FOOTHOLD_OFFSETS_PX.length; i++) {
            double pxX = LEFT_FOOTHOLD_OFFSETS_PX[i][0] * signX;
            double pxZ = LEFT_FOOTHOLD_OFFSETS_PX[i][1];

            Vec3 candAnchor = GiantessKinematics.modelPxToWorld(entity, pxX, 0.0D, pxZ).add(leadOffset);
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z, entity.getY(), scale);
            Vec3 candPos = new Vec3(candAnchor.x, groundY, candAnchor.z);

            // 下肢全脚掌防穿模校验：检查脚踝与小腿四周（含脚掌半宽）是否会嵌入房屋墙体或岩壁！
            double footHalfR = Math.max(0.45D, scale * 0.125D);
            double ankleCheckY = groundY + Math.max(0.6D, scale * 0.09D);
            double shinCheckY = groundY + Math.max(1.5D, scale * 0.24D);
            int legClipHits = 0;
            double[][] footRing = {{0, 0}, {footHalfR, 0}, {-footHalfR, 0}, {0, footHalfR}, {0, -footHalfR}};
            for (double[] fr : footRing) {
                if (GiantessMacroLocomotion.isSolidTerrain(level, BlockPos.containing(candAnchor.x + fr[0], ankleCheckY, candAnchor.z + fr[1]), scale)
                        || GiantessMacroLocomotion.isSolidTerrain(level, BlockPos.containing(candAnchor.x + fr[0], shinCheckY, candAnchor.z + fr[1]), scale)) {
                    legClipHits++;
                }
            }

            double yN = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z - probeRadius, groundY, scale);
            double yS = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z + probeRadius, groundY, scale);
            double yE = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x + probeRadius, candAnchor.z, groundY, scale);
            double yW = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x - probeRadius, candAnchor.z, groundY, scale);
            double roughness = Math.abs(yN - groundY) + Math.abs(yS - groundY)
                    + Math.abs(yE - groundY) + Math.abs(yW - groundY);

            double score = 100.0D - roughness * (7.5D / Math.max(1.0D, scale * 0.1D));
            if (legClipHits > 0) {
                score -= 130.0D * legClipHits;
            }

            double heightDelta = Math.abs(groundY - entity.getY());
            if (heightDelta > legMaxComfortDiff) {
                score -= 70.0D + (heightDelta - legMaxComfortDiff) * 28.0D;
            } else {
                score -= (heightDelta / heightScaleNorm) * 14.0D;
            }

            if (otherFootWorld != null) {
                double footLevelDiff = Math.abs(groundY - otherFootWorld.y);
                score -= (footLevelDiff / heightScaleNorm) * 6.5D;

                double midX = (candPos.x + otherFootWorld.x) * 0.5D;
                double midZ = (candPos.z + otherFootWorld.z) * 0.5D;
                double comOffset = Math.hypot(midX - desiredCenterWorld.x, midZ - desiredCenterWorld.z);
                score -= (comOffset / Math.max(1.0D, scale * 0.15D)) * 8.0D;
            }

            double waterDepth = GiantessMacroLocomotion.sampleWaterDepth(level, candAnchor.x, candAnchor.z, groundY);
            score -= Math.min(waterDepth, 12.0D) * 1.2D;

            if (roughness < 0.45D && heightDelta < scale * 0.08D) {
                score -= Math.abs(Math.abs(pxX) - 2.2D) * 2.6D + Math.abs(pxZ) * 0.9D;
            } else {
                score += (Math.abs(pxX) - 2.0D) * 1.4D;
            }

            if (score > bestScore) {
                bestScore = score;
                bestPos = candPos;
            }
        }

        if (bestPos == null) {
            Vec3 fallback = GiantessKinematics.modelPxToWorld(entity, 2.2D * signX, 0.0D, 0.0D).add(leadOffset);
            double gy = GiantessMacroLocomotion.sampleFootSurfaceY(level, fallback.x, fallback.z, entity.getY(), scale);
            return new Vec3(fallback.x, gy, fallback.z);
        }
        return bestPos;
    }

    private void startStep(FootState foot, Vec3 targetPos, float targetYawDeg) {
        foot.stepStartPos = foot.currentWorldPos;
        foot.stepTargetPos = targetPos;
        foot.stepStartYawDeg = foot.currentYawDeg;
        foot.stepTargetYawDeg = targetYawDeg;
        foot.stepProgress = 0.0F;
    }

    /**
     * 3A 级运动学跑步脚掌世界坐标生成（严格贴地着地后蹬 + 后勾高/前掠低摆动曲线 + 脚掌 5 点防穿模净空）：
     * - 着地相 [0, stanceRad)：脚底 100% 紧贴真实 Minecraft 地面，从身前 -strideFrontPx 匀速扫过身下、强力后蹬至 +strideBackPx！
     * - 摆动相 [stanceRad, 2π)：在身体后方漂亮向后上方勾起脚跟折叠小腿（不顶大腿），随后低掠地面自然前伸落地！
     */
    private static Vec3 sampleKinematicRunFootWorld(GiantessDummyEntity entity, boolean isLeft,
                                                    float theta, float stanceRad, float scale, float strideW) {
        double unit = scale / 16.0D;
        double pxX = isLeft ? 2.15D : -2.15D;
        // 前后对称偏后蹬的真实跑步剪刀步幅（px）：B 类轻快优雅 [-3.8, +4.7]，A 类压迫大跨步 [-5.4, +6.3]！
        double frontPx = Mth.lerp(strideW, 3.8D, 5.4D);
        double backPx = Mth.lerp(strideW, 4.7D, 6.3D);

        double zPx;
        double liftPx;
        if (theta < stanceRad) {
            // 着地支撑与后蹬相：脚掌稳稳贴在地面上从身前扫向身后蹬地！
            float u = theta / stanceRad;
            zPx = Mth.lerp(u, -frontPx, backPx);
            // 仅在最后 15% 蹬离脚尖瞬间微抬 0.4px，其余全程 0.0 紧贴真实地面！
            liftPx = u > 0.85F ? ((u - 0.85F) / 0.15F) * 0.45D : 0.0D;
        } else {
            // 空中摆动相：前半段留在身后向后上方漂亮勾起脚跟（小腿折叠），后半段低掠地面自然前伸准备着地！
            float v = (theta - stanceRad) / (Mth.TWO_PI - stanceRad);
            float smoothV = v * v * (3.0F - 2.0F * v);
            zPx = Mth.lerp(smoothV, backPx, -frontPx);

            // 垂向轮廓：v ≈ 0.28（脚在身后 zPx > 0）达到后勾最高峰，过身下到身前 v >= 0.60 压低至 38% 轻掠前出！
            double heelPeakPx = Mth.lerp(strideW, 2.75D, 4.10D);
            double wave = Math.sin(Math.min(1.0D, Math.pow(v, 0.65D)) * Math.PI);
            double frontLow = Mth.lerp(Mth.clamp((v - 0.26F) / 0.48F, 0.0F, 1.0F), 1.0F, 0.38F);
            liftPx = heelPeakPx * wave * frontLow;
        }

        Vec3 groundAnchor = GiantessKinematics.modelPxToWorld(entity, pxX, 0.0D, zPx);
        double terrainY = GiantessMacroLocomotion.sampleFootSurfaceY(
                entity.level(), groundAnchor.x, groundAnchor.z, entity.getY(), scale);
        // 摆动相叠加完整脚掌包围盒净空防穿模（不切入台阶/房檐/草坡）
        if (liftPx > 0.15D) {
            double footHalfW = Math.max(0.35D, scale * 0.12D);
            double peakY = terrainY;
            peakY = Math.max(peakY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), groundAnchor.x + footHalfW, groundAnchor.z, entity.getY(), scale));
            peakY = Math.max(peakY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), groundAnchor.x - footHalfW, groundAnchor.z, entity.getY(), scale));
            peakY = Math.max(peakY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), groundAnchor.x, groundAnchor.z + footHalfW, entity.getY(), scale));
            peakY = Math.max(peakY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), groundAnchor.x, groundAnchor.z - footHalfW, entity.getY(), scale));
            terrainY = Math.min(peakY, entity.getY() + scale * 0.45D);
        }
        return new Vec3(groundAnchor.x, terrainY + liftPx * unit, groundAnchor.z);
    }

    /**
     * 起脚前接入视觉感知与落脚点实体安全避让：优先绕开视野内察觉到的主人/村民/生物，
     * 实在无处落脚时触发急刹缓步并低头注视脚下。
     */
    private Vec3 applyFootholdAvoidance(GiantessDummyEntity entity, boolean isLeft, Vec3 candidatePos, float scale) {
        if (entity.level().isClientSide) {
            return candidatePos;
        }
        Vec3 stancePos = isLeft ? this.rightFoot.currentWorldPos : this.leftFoot.currentWorldPos;
        FootstepSafetyAvoidance.GroundHeightSampler sampler =
                (x, z, refY) -> GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x, z, refY, scale);
        FootstepSafetyAvoidance.AvoidanceResult avoid = FootstepSafetyAvoidance.evaluateAndAdjustFoothold(
                entity,
                isLeft,
                candidatePos,
                stancePos,
                entity.yBodyRot,
                scale,
                target -> !GiantessVisionSystem.enabled || entity.getVisionSystem().isAwareOf(target),
                sampler
        );
        if (avoid.shouldHesitate()) {
            this.avoidHesitateTicks = Math.max(this.avoidHesitateTicks, 14);
        }
        if (avoid.startledPullback()) {
            this.avoidStartledTicks = Math.max(this.avoidStartledTicks, 12);
        }
        if (avoid.threatCenterPos() != null) {
            this.avoidThreatPos = avoid.threatCenterPos();
            this.avoidWatchTicks = Math.max(this.avoidWatchTicks, avoid.shouldHesitate() ? 24 : 14);
        }
        return avoid.adjustedFootPos();
    }

    /**
     * 推进步行摆动脚并实时检测脚掌 5 点包围盒中途地形高度与落脚中途急刹避让：
     * 遇到凸起石块/台阶棱边自动抬高膝盖越过；迈步途中若新发现脚底冲入友方/主人则触发紧急微调与高抬腿。
     */
    private boolean advanceFoot(GiantessDummyEntity entity, boolean isLeft, FootState foot, Vec3 latestBest,
                                float stepDelta, double baseArcHeight, float scale, boolean trackMovingBest) {
        if (!foot.isStepping()) {
            return false;
        }
        if (trackMovingBest && foot.stepProgress < 0.55F) {
            foot.stepTargetPos = foot.stepTargetPos.lerp(latestBest, 0.22D);
        }

        // 迈步中途紧急实体复检（[0.25, 0.78] 窗口内检查是否有主人/生物突然冲到脚下）
        if (!entity.level().isClientSide && foot.stepProgress >= 0.25F && foot.stepProgress <= 0.78F) {
            Vec3 otherFootPos = isLeft ? this.rightFoot.currentWorldPos : this.leftFoot.currentWorldPos;
            FootstepSafetyAvoidance.GroundHeightSampler sampler =
                    (x, z, refY) -> GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x, z, refY, scale);
            FootstepSafetyAvoidance.AvoidanceResult emergency = FootstepSafetyAvoidance.checkMidStepEmergency(
                    entity,
                    isLeft,
                    foot.stepProgress,
                    foot.stepTargetPos,
                    otherFootPos,
                    entity.yBodyRot,
                    scale,
                    target -> !GiantessVisionSystem.enabled || entity.getVisionSystem().isAwareOf(target),
                    sampler
            );
            if (emergency.wasAdjusted()) {
                foot.stepTargetPos = foot.stepTargetPos.lerp(emergency.adjustedFootPos(), 0.55D);
            }
            if (emergency.startledPullback()) {
                this.avoidStartledTicks = Math.max(this.avoidStartledTicks, 10);
                baseArcHeight += scale * 0.12D;
            }
            if (emergency.shouldHesitate()) {
                this.avoidHesitateTicks = Math.max(this.avoidHesitateTicks, 10);
                stepDelta *= 0.45F;
            }
            if (emergency.threatCenterPos() != null) {
                this.avoidThreatPos = emergency.threatCenterPos();
                this.avoidWatchTicks = Math.max(this.avoidWatchTicks, 18);
            }
        }

        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);
        float t = foot.stepProgress;

        float smoothT = t * t * (3.0F - 2.0F * t);
        foot.currentYawDeg = Mth.rotLerp(smoothT, foot.stepStartYawDeg, foot.stepTargetYawDeg);
        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);

        double linearY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double arcWave = Mth.sin(t * Mth.PI);
        double peakClearanceY = Math.max(foot.stepStartPos.y, foot.stepTargetPos.y) + baseArcHeight;
        double y = Mth.lerp(arcWave, linearY, Math.min(peakClearanceY, linearY + scale * 0.45D));

        // 完整脚掌包围盒 5 点 + 前沿防穿模净空扫描：确保整只脚底（含脚尖/脚跟/两侧）绝不切入草地、台阶棱边或屋顶！
        if (t > 0.06F && t < 0.96F) {
            double footHalfW = Math.max(0.35D, scale * 0.125D);
            double refScanY = Math.max(linearY, entity.getY());
            double peakTerrainY = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x, z, refScanY, scale);
            peakTerrainY = Math.max(peakTerrainY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x + footHalfW, z, refScanY, scale));
            peakTerrainY = Math.max(peakTerrainY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x - footHalfW, z, refScanY, scale));
            peakTerrainY = Math.max(peakTerrainY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x, z + footHalfW, refScanY, scale));
            peakTerrainY = Math.max(peakTerrainY, GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), x, z - footHalfW, refScanY, scale));

            double leadX = Mth.lerp(Math.min(1.0F, smoothT + 0.14F), foot.stepStartPos.x, foot.stepTargetPos.x);
            double leadZ = Mth.lerp(Math.min(1.0F, smoothT + 0.14F), foot.stepStartPos.z, foot.stepTargetPos.z);
            double leadGroundY = GiantessMacroLocomotion.sampleFootSurfaceY(entity.level(), leadX, leadZ, refScanY, scale);
            peakTerrainY = Math.max(peakTerrainY, leadGroundY);

            double clearance = Math.max(0.35D, Math.max(baseArcHeight * 0.45D, scale * 0.055D)) * arcWave;
            double minSafeY = Math.min(peakTerrainY + clearance, entity.getY() + scale * 0.68D);
            if (minSafeY > y) {
                y = minSafeY;
            }
        }

        foot.currentWorldPos = new Vec3(x, y, z);

        if (t >= 1.0F) {
            foot.currentWorldPos = foot.stepTargetPos;
            foot.currentYawDeg = foot.stepTargetYawDeg;
            return true;
        }
        return false;
    }

    private static double horizontalDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }
}
