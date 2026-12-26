package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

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

    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;
    private float idleAnchorYaw = 0.0F;
    private int idleTicks = 0;
    private int airborneTicks = 0;

    // 真实“单腿转髋踩实 -> 再带转身体”原地/大幅转身状态
    private boolean pivotTurnActive = false;
    private boolean pivotLeadIsLeft = false;
    private boolean pivotLeadPlanted = false;
    private float pivotStepTargetYaw = 0.0F;

    public Vec3 getLeftFootWorldPos() {
        return this.leftFoot.currentWorldPos;
    }

    public Vec3 getRightFootWorldPos() {
        return this.rightFoot.currentWorldPos;
    }

    public GaitPose tick(GiantessDummyEntity entity, float forwardSlopeRatio, float desiredBodyYawDeg) {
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

        // 统计连续真实悬空下落帧数，杜绝走 2 格小下坡时瞬间误判进入滞空姿态！
        if (!entity.onGround() && entity.getDeltaMovement().y < -0.32D) {
            this.airborneTicks++;
        } else {
            this.airborneTicks = 0;
        }

        if (this.airborneTicks >= 6) {
            this.pivotTurnActive = false;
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
        boolean isMoving = speed > 0.032D;

        if (isMoving) {
            this.idleTicks = 0;
            this.idleAnchorYaw = entity.yBodyRot;
        } else {
            this.idleTicks++;
        }

        float turnDelta = Mth.wrapDegrees(desiredBodyYawDeg - entity.yBodyRot);
        float absTurnDelta = Math.abs(turnDelta);

        // ==================== 0. 真实生物力学“单腿转髋踩实 -> 带转躯干 -> 收步对齐”转身逻辑 ====================
        // 规则：
        // - 未大幅前进且目标朝向偏角 > 16°（或已经在执行一次转髋迈步）时，严格禁止脚底原地打滑硬转！
        // - 先抬起转向同侧的领路脚（向右转抬右脚、向左转抬左脚），在空中转髋预对准目标角度并落脚踩实；
        // - 只有当领路脚真正踩实地面后，才释放 allowedBodyYaw 把骨盆与整个身体平稳带过去；
        // - 身体带过去后，留在原角度的另一只滞后脚自然抬起收步对齐新朝向！
        float allowedBodyYaw = entity.yBodyRot;
        boolean handledByPivot = false;

        if (!isMoving && (this.pivotTurnActive || absTurnDelta > 16.0F)) {
            handledByPivot = true;
            if (!this.pivotTurnActive) {
                this.pivotTurnActive = true;
                // MC 坐标系中：+yaw 为向右转（右脚先开步），-yaw 为向左转（左脚先开步）
                this.pivotLeadIsLeft = turnDelta < 0.0F;
                float stepChunk = Mth.clamp(turnDelta, -48.0F, 48.0F);
                this.pivotStepTargetYaw = Mth.wrapDegrees(entity.yBodyRot + stepChunk);
                this.pivotLeadPlanted = false;
            } else {
                // 若身体已经基本转到位且领路脚已踩实，结束这一小段转髋步（若还有剩余偏角，下 tick 顺畅衔接下一步）
                float remToPivot = Math.abs(Mth.wrapDegrees(this.pivotStepTargetYaw - entity.yBodyRot));
                if (this.pivotLeadPlanted && remToPivot < 8.5F) {
                    this.pivotTurnActive = false;
                    this.pivotLeadPlanted = false;
                }
            }

            if (this.pivotTurnActive) {
                FootState leadFoot = this.pivotLeadIsLeft ? this.leftFoot : this.rightFoot;
                FootState trailFoot = this.pivotLeadIsLeft ? this.rightFoot : this.leftFoot;
                float leadYawErr = Math.abs(Mth.wrapDegrees(this.pivotStepTargetYaw - leadFoot.currentYawDeg));

                if (!this.pivotLeadPlanted) {
                    if (leadYawErr < 10.0F && !leadFoot.isStepping()) {
                        // 领路脚已经踩在目标角度上，立刻允许身体带转过来！
                        this.pivotLeadPlanted = true;
                        allowedBodyYaw = this.pivotStepTargetYaw;
                    } else {
                        // 阶段 A：领路脚尚未踩实新角度 -> 先迈出领路脚并在空中转髋对准 pivotStepTargetYaw！
                        if (!leadFoot.isStepping() && !trailFoot.isStepping() && leadFoot.cooldownTicks == 0) {
                            Vec3 pivotTargetPos = findPivotFoothold(
                                    entity, this.pivotLeadIsLeft, this.pivotStepTargetYaw, scale);
                            this.startStep(leadFoot, pivotTargetPos, this.pivotStepTargetYaw);
                            this.lastMovedWasLeft = this.pivotLeadIsLeft;
                        }
                        // 领路脚悬空转髋期间：稳住躯干不要在地上硬拧（仅给 12% 极轻微的预备转势）
                        float previewDelta = Mth.wrapDegrees(this.pivotStepTargetYaw - entity.yBodyRot);
                        allowedBodyYaw = Mth.wrapDegrees(entity.yBodyRot + previewDelta * 0.12F);
                    }
                } else {
                    // 阶段 B：领路脚已踩实地面 -> 顺畅把整个身体朝向带向领路脚的新朝向！
                    allowedBodyYaw = this.pivotStepTargetYaw;
                }
            }
        } else {
            this.pivotTurnActive = false;
            this.pivotLeadPlanted = false;
            if (isMoving) {
                // 行走过弯时：优先朝已踩实的领路脚方向带转，避免双脚未换步时硬滑转
                float leftErr = Math.abs(Mth.wrapDegrees(desiredBodyYawDeg - this.leftFoot.currentYawDeg));
                float rightErr = Math.abs(Mth.wrapDegrees(desiredBodyYawDeg - this.rightFoot.currentYawDeg));
                float leadPlantedYaw = (!this.leftFoot.isStepping() && leftErr <= rightErr)
                        ? this.leftFoot.currentYawDeg
                        : (!this.rightFoot.isStepping() ? this.rightFoot.currentYawDeg : desiredBodyYawDeg);
                float maxBodyLead = Mth.clamp(Mth.wrapDegrees(desiredBodyYawDeg - leadPlantedYaw), -24.0F, 24.0F);
                allowedBodyYaw = Mth.wrapDegrees(leadPlantedYaw + maxBodyLead);
            } else {
                // 静止小角度微调（<= 16°）：允许轻微舒展身体朝向
                allowedBodyYaw = Mth.wrapDegrees(entity.yBodyRot + Mth.clamp(turnDelta, -14.0F, 14.0F));
            }
        }

        double strideThreshold = Math.max(1.15D, scale * 0.40D);
        double leadDistance = isMoving ? Mth.clamp(speed * 13.0D, strideThreshold * 0.42D, strideThreshold * 0.90D) : 0.0D;
        Vec3 leadOffset = isMoving ? horizVel.normalize().scale(leadDistance) : Vec3.ZERO;

        Vec3 bestLeft = findBestFoothold(entity, true, leadOffset, this.rightFoot.currentWorldPos, scale);
        Vec3 bestRight = findBestFoothold(entity, false, leadOffset, this.leftFoot.currentWorldPos, scale);

        double maxTether = Math.max(5.0D, scale * 1.45D);
        if (this.leftFoot.currentWorldPos.distanceTo(bestLeft) > maxTether
                || this.rightFoot.currentWorldPos.distanceTo(bestRight) > maxTether) {
            this.resetToGround(entity);
        }

        // 1. 严格互斥交替迈步 + 滞后脚收步对齐 + 静止站姿锁
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            Vec3 leftLocalCur = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
            Vec3 rightLocalCur = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

            float leftTwist = Math.abs(Mth.wrapDegrees(this.leftFoot.currentYawDeg - entity.yBodyRot));
            float rightTwist = Math.abs(Mth.wrapDegrees(this.rightFoot.currentYawDeg - entity.yBodyRot));

            boolean leftNeeds;
            boolean rightNeeds;
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, bestLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, bestRight);

            if (isMoving) {
                double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - bestLeft.y);
                double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - bestRight.y);
                double vertTrigger = Math.max(1.2D, scale * 0.22D);

                leftNeeds = this.leftFoot.cooldownTicks == 0
                        && (leftErr > strideThreshold || leftVertErr > vertTrigger || leftTwist > 28.0F);
                rightNeeds = this.rightFoot.cooldownTicks == 0
                        && (rightErr > strideThreshold || rightVertErr > vertTrigger || rightTwist > 28.0F);
            } else if (!handledByPivot) {
                // 静止态下：如果某只脚因为刚转完身还“拧”在旧角度（> 20°），主动抬脚收步摆正！
                double leftHipOffset = Math.hypot(leftLocalCur.x - 2.2D, leftLocalCur.z);
                double rightHipOffset = Math.hypot(rightLocalCur.x + 2.2D, rightLocalCur.z);
                boolean allowPosAdjust = this.idleTicks < 40;
                leftNeeds = this.leftFoot.cooldownTicks == 0
                        && (leftTwist > 20.0F || (allowPosAdjust && leftHipOffset > 4.0D && leftErr > Math.max(1.4D, scale * 0.30D)));
                rightNeeds = this.rightFoot.cooldownTicks == 0
                        && (rightTwist > 20.0F || (allowPosAdjust && rightHipOffset > 4.0D && rightErr > Math.max(1.4D, scale * 0.30D)));
            } else if (this.pivotLeadPlanted) {
                // 转髋迈步阶段 B 完成后，若滞后脚已经跟不上身体旋转（拧角 > 24°），允许滞后脚抬起收步！
                boolean trailIsLeft = !this.pivotLeadIsLeft;
                leftNeeds = trailIsLeft && this.leftFoot.cooldownTicks == 0 && leftTwist > 24.0F;
                rightNeeds = !trailIsLeft && this.rightFoot.cooldownTicks == 0 && rightTwist > 24.0F;
            } else {
                leftNeeds = false;
                rightNeeds = false;
            }

            // 行走或收步时，新迈出的脚在空中提前转髋对准目标朝向（限幅 ±42° 符合人体髋关节极限）
            float stepAimYaw = Mth.wrapDegrees(entity.yBodyRot + Mth.clamp(turnDelta, -42.0F, 42.0F));
            if (leftNeeds && rightNeeds) {
                if (leftTwist > rightTwist + 8.0F || leftErr > rightErr * 1.15D || !this.lastMovedWasLeft) {
                    this.startStep(this.leftFoot, bestLeft, stepAimYaw);
                    this.lastMovedWasLeft = true;
                } else {
                    this.startStep(this.rightFoot, bestRight, stepAimYaw);
                    this.lastMovedWasLeft = false;
                }
            } else if (leftNeeds) {
                this.startStep(this.leftFoot, bestLeft, stepAimYaw);
                this.lastMovedWasLeft = true;
            } else if (rightNeeds) {
                this.startStep(this.rightFoot, bestRight, stepAimYaw);
                this.lastMovedWasLeft = false;
            }
        }

        // 2. 推进摆动脚轨迹（同步推进空中转髋角 + 脚底防穿模净空）
        float stepDurationTicks = Mth.clamp(9.0F + scale * 0.28F, 10.0F, 26.0F);
        if (handledByPivot && !this.pivotLeadPlanted) {
            // 转髋原地迈步节奏更清晰沉稳，让玩家一眼看清“抬脚转髋 -> 踩实 -> 带身”的层次感
            stepDurationTicks = Mth.clamp(10.0F + scale * 0.24F, 11.0F, 22.0F);
        }
        float stepDelta = 1.0F / stepDurationTicks;
        double baseArcHeight = Math.max(0.9D, scale * (handledByPivot ? 0.19D : 0.24D));

        Vec3 landedPos = null;
        if (this.advanceFoot(entity, this.leftFoot, bestLeft, stepDelta, baseArcHeight, scale, !handledByPivot)) {
            landedPos = this.leftFoot.currentWorldPos;
            this.leftFoot.cooldownTicks = STEP_COOLDOWN_TICKS;
            if (this.pivotTurnActive && this.pivotLeadIsLeft) {
                this.pivotLeadPlanted = true;
            }
        }
        if (this.advanceFoot(entity, this.rightFoot, bestRight, stepDelta, baseArcHeight, scale, !handledByPivot)) {
            landedPos = this.rightFoot.currentWorldPos;
            this.rightFoot.cooldownTicks = STEP_COOLDOWN_TICKS;
            if (this.pivotTurnActive && !this.pivotLeadIsLeft) {
                this.pivotLeadPlanted = true;
            }
        }

        if (landedPos != null) {
            this.landingDipPx = -0.20F;
        }
        this.landingDipPx = Mth.lerp(0.18F, this.landingDipPx, 0.0F);

        // 3. 稳态重心高度 + 支撑多边形物理重心平移
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

        double leftGroundY = this.leftFoot.getContinuousGroundY();
        double rightGroundY = this.rightFoot.getContinuousGroundY();
        double leftGroundPxY = (leftGroundY - entity.getY()) / unit;
        double rightGroundPxY = (rightGroundY - entity.getY()) / unit;
        double lowerTrackPxY = Math.min(leftGroundPxY, rightGroundPxY);
        double steadyCruisePelvisPx = lowerTrackPxY - 0.22D;

        double leftStanceLimit = computeStancePelvisPx(leftFootPx, 2.0D);
        double rightStanceLimit = computeStancePelvisPx(rightFootPx, -2.0D);
        double stanceLimitPx;
        if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            stanceLimitPx = rightStanceLimit;
        } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
            stanceLimitPx = leftStanceLimit;
        } else {
            stanceLimitPx = Math.min(leftStanceLimit, rightStanceLimit);
        }

        double rawTargetPelvis = Math.min(steadyCruisePelvisPx, stanceLimitPx) + this.landingDipPx;
        float targetPelvisPx = (float) Mth.clamp(rawTargetPelvis, -5.5D, 3.0D);
        this.smoothedPelvisOffsetPx = Mth.lerp(0.14F, this.smoothedPelvisOffsetPx, targetPelvisPx);

        // 计算支撑多边形中心（单脚支撑时压向着地支撑脚，双脚着地时压向双脚中点）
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
        float targetShiftX = (float) Mth.clamp(supportCenterX * 0.45D, -0.80D, 0.80D);
        this.smoothedPelvisShiftXPx = Mth.lerp(0.14F, this.smoothedPelvisShiftXPx, targetShiftX);

        // 4. 真实物理重心失衡评估（彻底去除“平地假装抬手”，严格按配重力学驱动！）
        //    - 前后坡度死区：|slope| < 0.22（约 12° 以内平地/缓坡）视为完全平稳，不触发抬手
        float absSlope = Math.abs(forwardSlopeRatio);
        float steepSlopeNeed = Mth.clamp((absSlope - 0.22F) / 0.50F, 0.0F, 1.0F);

        //    - 左右脚高差死区：< 0.08 * scale 的小起伏视为平稳，只有明显跨高低差才需要配重平衡
        double footHeightDiff = Math.abs(leftGroundY - rightGroundY);
        float rawUneven = (float) (footHeightDiff / Math.max(1.5D, scale * 0.16D));
        float unevenNeed = Mth.clamp((rawUneven - 0.38F) / 0.62F, 0.0F, 1.0F);

        //    - 侧向重心偏置量：正值表示重心偏左(+X)/右脚高把重心推向左侧；负值表示重心偏右(-X)
        float lateralBiasLeft = (float) Mth.clamp(
                (rightGroundPxY - leftGroundPxY) * 0.55D + (this.smoothedPelvisShiftXPx - supportCenterX * 0.5D) * 0.35D,
                -1.2D, 1.2D);
        float lateralNeed = Mth.clamp((Math.abs(lateralBiasLeft) - 0.28F) / 0.72F, 0.0F, 1.0F);

        // 躯干俯仰：始终服务于把质心压回脚掌支撑面（上坡前倾对抗后翻，下坡微后仰对抗前冲）
        float walkLean = isMoving ? -2.2F : 0.0F;
        float slopePitch = forwardSlopeRatio > 0.0F
                ? -forwardSlopeRatio * 18.0F
                : -forwardSlopeRatio * 13.0F;
        float targetTorsoPitch = Mth.clamp(walkLean + slopePitch, -16.0F, 10.0F);
        this.smoothedTorsoPitchDeg = Mth.lerp(0.12F, this.smoothedTorsoPitchDeg, targetTorsoPitch);

        // 脊柱侧倾：反向拉回侧向重心偏移（重心向哪边倾，脊柱微向反侧代偿稳住重心）
        float targetTorsoRoll = Mth.clamp(-lateralBiasLeft * 6.5F, -8.5F, 8.5F);
        this.smoothedTorsoRollDeg = Mth.lerp(0.12F, this.smoothedTorsoRollDeg, targetTorsoRoll);

        // 不对称配重双臂：平地平稳行走时 leftBalAbduct == rightBalAbduct == 0（完全自然下垂摆臂）！
        // 走陡坡或侧倾失衡时，反侧手臂作为配重锤展开更大角度将质心拉回支撑面！
        float baseAbduct = Mth.clamp(steepSlopeNeed * 0.85F + unevenNeed * 0.65F + lateralNeed * 0.45F, 0.0F, 1.0F);
        float rightCounterExtra = Mth.clamp(lateralBiasLeft * 0.55F, 0.0F, 0.55F) * Math.max(unevenNeed, lateralNeed);
        float leftCounterExtra = Mth.clamp(-lateralBiasLeft * 0.55F, 0.0F, 0.55F) * Math.max(unevenNeed, lateralNeed);

        float targetLeftAbduct = Mth.clamp(baseAbduct * 36.0F + leftCounterExtra * 22.0F, 0.0F, 48.0F);
        float targetRightAbduct = Mth.clamp(baseAbduct * 36.0F + rightCounterExtra * 22.0F, 0.0F, 48.0F);
        // 陡上坡双臂略向前探拉重心，陡下坡双臂略向后伸平衡前倾惯性，平地为 0
        float targetBalForwardX = steepSlopeNeed > 0.01F
                ? (forwardSlopeRatio > 0.0F ? 16.0F * steepSlopeNeed : -12.0F * steepSlopeNeed)
                : 0.0F;

        this.smoothedLeftBalAbduct = Mth.lerp(0.12F, this.smoothedLeftBalAbduct, targetLeftAbduct);
        this.smoothedRightBalAbduct = Mth.lerp(0.12F, this.smoothedRightBalAbduct, targetRightAbduct);
        this.smoothedBalForwardX = Mth.lerp(0.12F, this.smoothedBalForwardX, targetBalForwardX);

        // 5. 头部看路：仅在坡度较陡或即将跨过明显高度差时低头观察目标落脚点，平地自然看前方/玩家
        FootState activeStepFoot = this.leftFoot.isStepping() ? this.leftFoot
                : (this.rightFoot.isStepping() ? this.rightFoot : null);
        float targetWatchWeight = 0.0F;
        float targetWatchPitch = 0.0F;
        float targetWatchYaw = 0.0F;
        if (activeStepFoot != null) {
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
        this.smoothedHeadWatchWeight = Mth.lerp(0.12F, this.smoothedHeadWatchWeight, targetWatchWeight);
        this.smoothedHeadWatchPitch = Mth.lerp(0.14F, this.smoothedHeadWatchPitch, targetWatchPitch);
        this.smoothedHeadWatchYaw = Mth.lerp(0.14F, this.smoothedHeadWatchYaw, targetWatchYaw);

        // 6. 3D 2-Bone Leg IK（带真实地面锁脚转髋角 hipYawDeg）+ 自然反相摆臂叠加真实配重外展
        Vec3 leftHipPx = new Vec3(2.0D + this.smoothedPelvisShiftXPx, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D + this.smoothedPelvisShiftXPx, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        float leftHipYaw = Mth.clamp(Mth.wrapDegrees(this.leftFoot.currentYawDeg - entity.yBodyRot), -52.0F, 52.0F);
        float rightHipYaw = Mth.clamp(Mth.wrapDegrees(this.rightFoot.currentYawDeg - entity.yBodyRot), -52.0F, 52.0F);

        GiantessKinematics.LegIKResult leftIK = GiantessKinematics.solveLeg2BoneIK(
                leftHipPx, leftFootPx, 6.0D, 6.0D, true, leftHipYaw);
        GiantessKinematics.LegIKResult rightIK = GiantessKinematics.solveLeg2BoneIK(
                rightHipPx, rightFootPx, 6.0D, 6.0D, false, rightHipYaw);

        boolean anyStepping = this.leftFoot.isStepping() || this.rightFoot.isStepping();
        float swingEnable = (isMoving || anyStepping) ? 1.0F : 0.0F;
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 6.5D), -1.25F, 1.25F) * swingEnable;
        this.smoothedArmSwing = Mth.lerp(0.20F, this.smoothedArmSwing, rawArmSwing);

        float leftBalRatio = this.smoothedLeftBalAbduct / 48.0F;
        float rightBalRatio = this.smoothedRightBalAbduct / 48.0F;

        float leftArmX = -22.0F * this.smoothedArmSwing + this.smoothedBalForwardX;
        float leftArmZ = -(3.0F + this.smoothedLeftBalAbduct);
        float leftArmLowerX = 8.0F + 14.0F * Math.max(0.0F, -this.smoothedArmSwing) + 16.0F * leftBalRatio;

        float rightArmX = 22.0F * this.smoothedArmSwing + this.smoothedBalForwardX;
        float rightArmZ = 3.0F + this.smoothedRightBalAbduct;
        float rightArmLowerX = 8.0F + 14.0F * Math.max(0.0F, this.smoothedArmSwing) + 16.0F * rightBalRatio;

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

    private static double computeStancePelvisPx(Vec3 footPx, double hipX) {
        double dx = footPx.x - hipX;
        double dz = footPx.z;
        double horizSq = dx * dx + dz * dz;
        double maxVertReach = Math.sqrt(Math.max(16.0D, STANCE_LEG_REACH_PX * STANCE_LEG_REACH_PX - horizSq));
        return footPx.y + maxVertReach - 12.0D;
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
        this.idleAnchorYaw = entity.yBodyRot;
        this.airborneTicks = 0;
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
        this.pivotTurnActive = false;
        this.pivotLeadPlanted = false;
    }

    private static Vec3 findPivotFoothold(GiantessDummyEntity entity, boolean isLeft,
                                          float targetYawDeg, float scale) {
        double signX = isLeft ? 1.0D : -1.0D;
        // 转髋开步时，领路脚向新朝向的侧前方自然迈出一小步，踩稳形成旋转支点
        Vec3 anchor = GiantessKinematics.modelPxToWorldAtYaw(entity, targetYawDeg, 2.55D * signX, 0.0D, -0.85D);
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

            BlockPos shinPos = BlockPos.containing(candAnchor.x, groundY + Math.max(1.5D, scale * 0.18D), candAnchor.z);
            boolean insideRockWall = GiantessMacroLocomotion.isSolidTerrain(level, shinPos, scale);

            double yN = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z - probeRadius, groundY, scale);
            double yS = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x, candAnchor.z + probeRadius, groundY, scale);
            double yE = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x + probeRadius, candAnchor.z, groundY, scale);
            double yW = GiantessMacroLocomotion.sampleFootSurfaceY(level, candAnchor.x - probeRadius, candAnchor.z, groundY, scale);
            double roughness = Math.abs(yN - groundY) + Math.abs(yS - groundY)
                    + Math.abs(yE - groundY) + Math.abs(yW - groundY);

            double score = 100.0D - roughness * (7.5D / Math.max(1.0D, scale * 0.1D));
            if (insideRockWall) {
                score -= 200.0D;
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
     * 推进摆动脚并实时检测脚下中途地形高度：遇到凸起石块/台阶棱边自动抬高膝盖越过，消除腿部穿模！
     * 同步推进空中转髋朝向角（落地后锁定在地面绝不原地打滑）。
     */
    private boolean advanceFoot(GiantessDummyEntity entity, FootState foot, Vec3 latestBest,
                                float stepDelta, double baseArcHeight, float scale, boolean trackMovingBest) {
        if (!foot.isStepping()) {
            return false;
        }
        if (trackMovingBest && foot.stepProgress < 0.55F) {
            foot.stepTargetPos = foot.stepTargetPos.lerp(latestBest, 0.22D);
        }

        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);
        float t = foot.stepProgress;

        float smoothT = t * t * (3.0F - 2.0F * t);
        foot.currentYawDeg = Mth.rotLerp(smoothT, foot.stepStartYawDeg, foot.stepTargetYawDeg);
        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);

        double linearY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double peakClearanceY = Math.max(foot.stepStartPos.y, foot.stepTargetPos.y) + baseArcHeight;
        double arcWave = Mth.sin(t * Mth.PI);
        double y = Mth.lerp(arcWave, linearY, Math.min(peakClearanceY, linearY + scale * 0.45D));

        // 实时脚底与小腿防穿模净空：同时检查脚掌下方与迈步前方 0.5 格棱边高度，自动抬膝越过任何凸起石块
        if (t > 0.08F && t < 0.94F) {
            double midGroundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                    entity.level(), x, z, Math.max(linearY, entity.getY()), scale);
            double leadX = Mth.lerp(Math.min(1.0F, smoothT + 0.14F), foot.stepStartPos.x, foot.stepTargetPos.x);
            double leadZ = Mth.lerp(Math.min(1.0F, smoothT + 0.14F), foot.stepStartPos.z, foot.stepTargetPos.z);
            double leadGroundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                    entity.level(), leadX, leadZ, Math.max(linearY, entity.getY()), scale);
            double peakTerrainY = Math.max(midGroundY, leadGroundY);
            double clearance = Math.max(0.40D, baseArcHeight * 0.45D) * arcWave;
            double minSafeY = Math.min(peakTerrainY + clearance, entity.getY() + scale * 0.65D);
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
