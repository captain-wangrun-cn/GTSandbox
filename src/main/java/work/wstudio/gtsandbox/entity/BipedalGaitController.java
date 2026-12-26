package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 平衡优先全身协调步态控制器（Balance-First Gait + 零抽搐站姿锁 + 平衡摆臂 + 低头看路）：
 *
 * 1. 彻底消除原地抽搐：
 *    - 左右脚候选域严格互不交叉（左 pxX >= 1.65，右 pxX <= -1.65），从根源杜绝双脚互相顶撞乒乓；
 *    - 单脚落地后强制冷却（STEP_COOLDOWN_TICKS），静止停稳后锁定双脚（仅当严重拉偏或大幅转向才微调）；
 * 2. 真人平衡优先逻辑（Balance-First）：
 *    - 落脚点综合评分：双脚中点必须对称包络身体重心（Support Polygon），不再出现两脚偏向同一侧的严重失衡；
 *    - 躯干动态平衡俯仰与侧倾：上坡前倾、下坡微后仰制动、单腿支撑或踩高低落差时骨盆向支撑脚微移并反向微调脊柱侧倾；
 *    - 行走双臂动态平衡：跨陡坡、踩崎岖岩石或双脚存在明显高低落差时，双臂自然向外展开并微微抬起保持平衡；
 *    - 头部小心观察地面：跨高低落差或复杂坡面时，头部顺滑低头瞥向即将踩下的目标落脚点，模拟真人看路。
 */
public class BipedalGaitController {

    // 严格分离的左脚候选区（pxX 始终 >= 1.65，右脚对称 <= -1.65，物理保证两脚间距 >= 3.3 px，绝不互相干扰抽搐！）
    private static final double[][] LEFT_FOOTHOLD_OFFSETS_PX = {
            { 2.20D,  0.0D},  // 标准自然站位
            { 1.70D,  0.0D},  // 贴边同高站位（沿台阶走时稳踩同层台面）
            { 1.85D, -1.7D},  // 贴边前落点
            { 3.55D,  0.0D},  // 宽距三角稳固站位（山地/斜坡保持平衡）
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
            float leftUpperRotX, float leftUpperRotZ, float leftLowerRotX,
            float rightUpperRotX, float rightUpperRotZ, float rightLowerRotX,
            float armSwingFactor,
            float balanceArmLevel,     // 0 = 放松自然摆臂；1 = 陡坡/崎岖路面张臂高抬保持平衡
            float headWatchWeight,     // 0 = 自由环顾/看玩家；1 = 专注低头看落脚点
            float headWatchPitchDeg,   // 正值 = 低头看地面
            float headWatchYawDeg,     // 相对躯干的水平偏角
            @Nullable Vec3 landedFootPos
    ) {
    }

    private final FootState leftFoot = new FootState();
    private final FootState rightFoot = new FootState();

    private float smoothedPelvisOffsetPx = 0.0F;
    private float smoothedPelvisShiftXPx = 0.0F;
    private float smoothedTorsoPitchDeg = 0.0F;
    private float smoothedTorsoRollDeg = 0.0F;
    private float smoothedBalanceArmLevel = 0.0F;
    private float smoothedHeadWatchWeight = 0.0F;
    private float smoothedHeadWatchPitch = 0.0F;
    private float smoothedHeadWatchYaw = 0.0F;
    private float landingDipPx = 0.0F;
    private float smoothedArmSwing = 0.0F;

    private boolean lastMovedWasLeft = false;
    private float lastScale = -1.0F;
    private float idleAnchorYaw = 0.0F;
    private int idleTicks = 0;

    public GaitPose tick(GiantessDummyEntity entity, float forwardSlopeRatio) {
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

        double actualDx = entity.getX() - entity.xo;
        double actualDz = entity.getZ() - entity.zo;
        Vec3 horizVel = new Vec3(actualDx, 0.0D, actualDz);
        double speed = horizVel.length();
        boolean isMoving = speed > 0.015D;

        if (isMoving) {
            this.idleTicks = 0;
            this.idleAnchorYaw = entity.yBodyRot;
        } else {
            this.idleTicks++;
        }

        // 悬空下落中：双腿自然微垂准备落地缓冲，不强行吸附地面也不抽搐
        if (!entity.onGround() && entity.getDeltaMovement().y < -0.22D) {
            this.smoothedPelvisOffsetPx = Mth.lerp(0.18F, this.smoothedPelvisOffsetPx, 0.0F);
            this.smoothedPelvisShiftXPx = Mth.lerp(0.18F, this.smoothedPelvisShiftXPx, 0.0F);
            this.smoothedTorsoPitchDeg = Mth.lerp(0.16F, this.smoothedTorsoPitchDeg, -8.0F);
            this.smoothedTorsoRollDeg = Mth.lerp(0.16F, this.smoothedTorsoRollDeg, 0.0F);
            this.smoothedBalanceArmLevel = Mth.lerp(0.20F, this.smoothedBalanceArmLevel, 0.85F);
            this.smoothedHeadWatchWeight = Mth.lerp(0.20F, this.smoothedHeadWatchWeight, 0.75F);
            this.smoothedHeadWatchPitch = Mth.lerp(0.20F, this.smoothedHeadWatchPitch, 38.0F);
            this.smoothedHeadWatchYaw = Mth.lerp(0.20F, this.smoothedHeadWatchYaw, 0.0F);
            return new GaitPose(
                    this.smoothedPelvisOffsetPx, this.smoothedPelvisShiftXPx,
                    this.smoothedTorsoPitchDeg, this.smoothedTorsoRollDeg,
                    16.0F, -10.0F, -28.0F,
                    8.0F, 10.0F, -18.0F,
                    0.0F, this.smoothedBalanceArmLevel,
                    this.smoothedHeadWatchWeight, this.smoothedHeadWatchPitch, this.smoothedHeadWatchYaw,
                    null
            );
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

        // 1. 严格互斥交替迈步 + 静止站姿锁（彻底消灭原地抽搐！）
        if (!this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            Vec3 leftLocalCur = GiantessKinematics.worldToModelPx(entity, this.leftFoot.currentWorldPos);
            Vec3 rightLocalCur = GiantessKinematics.worldToModelPx(entity, this.rightFoot.currentWorldPos);

            boolean leftNeeds;
            boolean rightNeeds;
            double leftErr = horizontalDist(this.leftFoot.currentWorldPos, bestLeft);
            double rightErr = horizontalDist(this.rightFoot.currentWorldPos, bestRight);

            if (isMoving) {
                double leftVertErr = Math.abs(this.leftFoot.currentWorldPos.y - bestLeft.y);
                double rightVertErr = Math.abs(this.rightFoot.currentWorldPos.y - bestRight.y);
                double vertTrigger = Math.max(1.2D, scale * 0.22D);

                leftNeeds = this.leftFoot.cooldownTicks == 0
                        && (leftErr > strideThreshold || leftVertErr > vertTrigger);
                rightNeeds = this.rightFoot.cooldownTicks == 0
                        && (rightErr > strideThreshold || rightVertErr > vertTrigger);
            } else {
                // 静止状态锁：只有当脚严重拉偏离胯下（或原地大幅转身 > 24°）时才微调一次，随后稳稳锁定绝不抽搐！
                float yawDelta = Math.abs(Mth.wrapDegrees(entity.yBodyRot - this.idleAnchorYaw));
                boolean allowIdleAdjust = this.idleTicks < 40 || yawDelta > 24.0F;
                double leftHipOffset = Math.hypot(leftLocalCur.x - 2.2D, leftLocalCur.z);
                double rightHipOffset = Math.hypot(rightLocalCur.x + 2.2D, rightLocalCur.z);
                // 静止态容许高达 4.2 px 的自然分腿站姿而不瞎挪脚
                leftNeeds = allowIdleAdjust && this.leftFoot.cooldownTicks == 0
                        && leftHipOffset > 4.2D && leftErr > Math.max(1.5D, scale * 0.34D);
                rightNeeds = allowIdleAdjust && this.rightFoot.cooldownTicks == 0
                        && rightHipOffset > 4.2D && rightErr > Math.max(1.5D, scale * 0.34D);
                if (yawDelta > 24.0F && (leftNeeds || rightNeeds)) {
                    this.idleAnchorYaw = entity.yBodyRot;
                }
            }

            if (leftNeeds && rightNeeds) {
                if (leftErr > rightErr * 1.15D || !this.lastMovedWasLeft) {
                    this.startStep(this.leftFoot, bestLeft);
                    this.lastMovedWasLeft = true;
                } else {
                    this.startStep(this.rightFoot, bestRight);
                    this.lastMovedWasLeft = false;
                }
            } else if (leftNeeds) {
                this.startStep(this.leftFoot, bestLeft);
                this.lastMovedWasLeft = true;
            } else if (rightNeeds) {
                this.startStep(this.rightFoot, bestRight);
                this.lastMovedWasLeft = false;
            }
        }

        // 2. 推进摆动脚轨迹并捕获落地
        float stepDurationTicks = Mth.clamp(9.0F + scale * 0.28F, 10.0F, 26.0F);
        float stepDelta = 1.0F / stepDurationTicks;
        double baseArcHeight = Math.max(0.9D, scale * 0.24D);

        Vec3 landedPos = null;
        if (this.advanceFoot(this.leftFoot, bestLeft, stepDelta, baseArcHeight, scale)) {
            landedPos = this.leftFoot.currentWorldPos;
            this.leftFoot.cooldownTicks = STEP_COOLDOWN_TICKS;
        }
        if (this.advanceFoot(this.rightFoot, bestRight, stepDelta, baseArcHeight, scale)) {
            landedPos = this.rightFoot.currentWorldPos;
            this.rightFoot.cooldownTicks = STEP_COOLDOWN_TICKS;
        }

        if (landedPos != null) {
            this.landingDipPx = -0.20F;
        }
        this.landingDipPx = Mth.lerp(0.18F, this.landingDipPx, 0.0F);

        // 3. 真人级稳态重心 + 支撑脚侧向重心转移（Pelvis Lateral Shift）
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

        // 重心侧移（单脚支撑时骨盆向着地支撑脚微微平移，让脊柱重心压在支撑腿上方！）
        float targetShiftX = 0.0F;
        if (this.leftFoot.isStepping() && !this.rightFoot.isStepping()) {
            // 右脚支撑（-X 侧），重心微向右脚移动
            float phase = Mth.sin(this.leftFoot.stepProgress * Mth.PI);
            targetShiftX = -0.65F * phase;
        } else if (this.rightFoot.isStepping() && !this.leftFoot.isStepping()) {
            // 左脚支撑（+X 侧），重心微向左脚移动
            float phase = Mth.sin(this.rightFoot.stepProgress * Mth.PI);
            targetShiftX = 0.65F * phase;
        } else {
            // 双脚着地时，重心微调向双脚水平中点靠拢，消除严重重心偏移感
            double midX = (leftFootPx.x + rightFootPx.x) * 0.5D;
            targetShiftX = (float) Mth.clamp(midX * 0.35D, -0.75D, 0.75D);
        }
        this.smoothedPelvisShiftXPx = Mth.lerp(0.14F, this.smoothedPelvisShiftXPx, targetShiftX);

        // 4. 动态平衡：躯干俯仰（上坡前倾 / 下坡后仰）+ 侧倾补偿 + 双臂平衡展开
        double footHeightDiff = Math.abs(leftGroundY - rightGroundY);
        float unevenFactor = (float) Mth.clamp(footHeightDiff / Math.max(1.5D, scale * 0.16D), 0.0D, 1.0D);
        float slopeAbs = Math.abs(forwardSlopeRatio);

        // 上坡前倾（负角向 -Z 倾），下坡轻微后仰制动（正角向 +Z 仰），行进时叠加轻微自然前倾
        float walkForwardLean = isMoving ? -3.0F : 0.0F;
        float slopePitch = forwardSlopeRatio > 0.0F
                ? -forwardSlopeRatio * 18.0F
                : -forwardSlopeRatio * 12.0F;
        float targetTorsoPitch = Mth.clamp(walkForwardLean + slopePitch, -15.0F, 9.0F);
        this.smoothedTorsoPitchDeg = Mth.lerp(0.12F, this.smoothedTorsoPitchDeg, targetTorsoPitch);

        // 侧倾平衡：若左脚踩得明显高于右脚（或单脚支撑），上半身向高处/反侧做轻微脊柱平衡代偿
        // rotateZGeo 正角向 +X（左）倾，负角向 -X（右）倾
        float heightTilt = (float) Mth.clamp((rightGroundPxY - leftGroundPxY) * 2.2D, -6.5D, 6.5D);
        float stepCounterRoll = -this.smoothedPelvisShiftXPx * 4.5F;
        float targetTorsoRoll = Mth.clamp(heightTilt + stepCounterRoll, -8.5F, 8.5F);
        this.smoothedTorsoRollDeg = Mth.lerp(0.12F, this.smoothedTorsoRollDeg, targetTorsoRoll);

        // 双臂平衡展开程度（0 = 正常摆臂；坡度越陡 / 双脚落差越大 / 正在复杂路面单腿跨步时，双臂越明显张开抬起！）
        boolean anyStepping = this.leftFoot.isStepping() || this.rightFoot.isStepping();
        float terrainChallenge = Mth.clamp(slopeAbs * 1.45F + unevenFactor * 0.85F, 0.0F, 1.0F);
        float targetBalanceArm = anyStepping
                ? Mth.clamp(terrainChallenge * 1.05F + (isMoving ? 0.10F : 0.0F), 0.0F, 1.0F)
                : terrainChallenge * 0.55F;
        this.smoothedBalanceArmLevel = Mth.lerp(0.12F, this.smoothedBalanceArmLevel, targetBalanceArm);

        // 5. 头部小心看路：在崎岖地形/坡面迈步时，低头瞥向即将落下的脚点，模拟真人走路观察地面
        FootState activeStepFoot = this.leftFoot.isStepping() ? this.leftFoot
                : (this.rightFoot.isStepping() ? this.rightFoot : null);
        float targetWatchWeight = 0.0F;
        float targetWatchPitch = 0.0F;
        float targetWatchYaw = 0.0F;
        if (activeStepFoot != null && (terrainChallenge > 0.16F || isMoving)) {
            double stepVertChange = Math.abs(activeStepFoot.stepTargetPos.y - activeStepFoot.stepStartPos.y);
            float caution = Mth.clamp(terrainChallenge * 0.85F
                    + (float) (stepVertChange / Math.max(1.2D, scale * 0.12D)) * 0.70F, 0.0F, 1.0F);
            // 平地行走时偶尔轻微看路（~0.22），跨坡/高低差时专注低头看落脚点（最高 0.88）
            targetWatchWeight = Mth.clamp(0.18F + caution * 0.72F, 0.0F, 0.88F);

            Vec3 eyePx = new Vec3(this.smoothedPelvisShiftXPx, 28.0D + this.smoothedPelvisOffsetPx, 0.0D);
            Vec3 targetFootPx = GiantessKinematics.worldToModelPx(entity, activeStepFoot.stepTargetPos);
            Vec3 toFoot = targetFootPx.subtract(eyePx);
            double horizD = Math.max(1.0D, Math.hypot(toFoot.x, toFoot.z));
            // 正 pitch 为低头，限制在自然舒适的 [16°, 52°]
            targetWatchPitch = (float) Mth.clamp(Math.toDegrees(Math.atan2(-toFoot.y, horizD)) * 0.72D, 16.0D, 52.0D);
            // 在模型局部系中 -Z 是正前，+X 是左（对应偏左看，netHeadYaw 正负由模型侧校验）
            targetWatchYaw = (float) Mth.clamp(Math.toDegrees(Math.atan2(toFoot.x, Math.max(1.5D, -toFoot.z))) * 0.55D, -28.0D, 28.0D);
        }
        this.smoothedHeadWatchWeight = Mth.lerp(0.12F, this.smoothedHeadWatchWeight, targetWatchWeight);
        this.smoothedHeadWatchPitch = Mth.lerp(0.14F, this.smoothedHeadWatchPitch, targetWatchPitch);
        this.smoothedHeadWatchYaw = Mth.lerp(0.14F, this.smoothedHeadWatchYaw, targetWatchYaw);

        // 6. 3D 2-Bone Leg IK（髋部计入重心侧移 pelvisShiftXPx，保证大腿与骨盆无缝衔接）
        Vec3 leftHipPx = new Vec3(2.0D + this.smoothedPelvisShiftXPx, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D + this.smoothedPelvisShiftXPx, 12.0D + this.smoothedPelvisOffsetPx, 0.0D);

        GiantessKinematics.LegIKResult leftIK = GiantessKinematics.solveLeg2BoneIK(leftHipPx, leftFootPx, 6.0D, 6.0D, true);
        GiantessKinematics.LegIKResult rightIK = GiantessKinematics.solveLeg2BoneIK(rightHipPx, rightFootPx, 6.0D, 6.0D, false);

        float swingEnable = (isMoving || anyStepping) ? 1.0F : 0.0F;
        float rawArmSwing = Mth.clamp((float) ((rightFootPx.z - leftFootPx.z) / 6.5D), -1.25F, 1.25F) * swingEnable;
        this.smoothedArmSwing = Mth.lerp(0.22F, this.smoothedArmSwing, rawArmSwing);

        return new GaitPose(
                this.smoothedPelvisOffsetPx,
                this.smoothedPelvisShiftXPx,
                this.smoothedTorsoPitchDeg,
                this.smoothedTorsoRollDeg,
                leftIK.upperRotXDeg(), leftIK.upperRotZDeg(), leftIK.lowerRotXDeg(),
                rightIK.upperRotXDeg(), rightIK.upperRotZDeg(), rightIK.lowerRotXDeg(),
                this.smoothedArmSwing,
                this.smoothedBalanceArmLevel,
                this.smoothedHeadWatchWeight,
                this.smoothedHeadWatchPitch,
                this.smoothedHeadWatchYaw,
                landedPos
        );
    }

    /**
     * 双手撑地爬出深坑/海沟时的下肢蹬爬姿态。
     */
    public GaitPose computeClimbingPose(float hoistProgress, float climbTicks) {
        float phase = climbTicks * 0.22F;
        float leftDrive = Mth.clamp(hoistProgress * 1.4F, 0.0F, 1.0F);
        float leftUpperX = Mth.lerp(leftDrive, 18.0F + Mth.sin(phase) * 10.0F, 58.0F);
        float leftLowerX = Mth.lerp(leftDrive, -38.0F - Math.max(0.0F, Mth.sin(phase)) * 18.0F, -86.0F);

        float rightUpperX = Mth.lerp(leftDrive, 14.0F - Mth.sin(phase) * 10.0F, 24.0F);
        float rightLowerX = Mth.lerp(leftDrive, -32.0F - Math.max(0.0F, -Mth.sin(phase)) * 18.0F, -48.0F);

        this.smoothedPelvisOffsetPx = Mth.lerp(0.20F, this.smoothedPelvisOffsetPx, -0.6F);
        this.smoothedPelvisShiftXPx = Mth.lerp(0.20F, this.smoothedPelvisShiftXPx, 0.0F);
        this.smoothedArmSwing = Mth.lerp(0.25F, this.smoothedArmSwing, 0.0F);
        this.smoothedBalanceArmLevel = Mth.lerp(0.25F, this.smoothedBalanceArmLevel, 0.0F);

        return new GaitPose(
                this.smoothedPelvisOffsetPx, 0.0F,
                0.0F, 0.0F,
                leftUpperX, -10.0F, leftLowerX,
                rightUpperX, 10.0F, rightLowerX,
                0.0F, 0.0F,
                0.0F, 0.0F, 0.0F,
                null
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
        this.leftFoot.stepProgress = 1.0F;
        this.leftFoot.cooldownTicks = 0;
        this.leftFoot.initialized = true;

        this.rightFoot.currentWorldPos = rightInit;
        this.rightFoot.stepStartPos = rightInit;
        this.rightFoot.stepTargetPos = rightInit;
        this.rightFoot.stepProgress = 1.0F;
        this.rightFoot.cooldownTicks = 0;
        this.rightFoot.initialized = true;

        this.smoothedPelvisOffsetPx = -0.22F;
        this.smoothedPelvisShiftXPx = 0.0F;
        this.landingDipPx = 0.0F;
        this.idleAnchorYaw = entity.yBodyRot;
    }

    /**
     * 平衡优先落点搜索：
     * - 严格限制左脚在 +X >= 1.65 侧、右脚在 -X <= -1.65 侧，绝不互相挤压抽搐；
     * - 剔除深埋在山体岩壁内的落脚点，防止脚踩进崖壁带偏身体；
     * - 优先让新落脚点与另一只脚对称包络身体重心（支撑多边形平衡），同时优先贴合预定路线高度。
     */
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

            // 检查落点上方脚踝/小腿位置是否被实心山壁卡住，避免把脚插进山体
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
                score -= 180.0D;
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

                // 支撑多边形平衡分：奖励两脚中点尽量靠近身体预期重心，杜绝两脚同向偏斜失衡！
                double midX = (candPos.x + otherFootWorld.x) * 0.5D;
                double midZ = (candPos.z + otherFootWorld.z) * 0.5D;
                double comOffset = Math.hypot(midX - desiredCenterWorld.x, midZ - desiredCenterWorld.z);
                score -= (comOffset / Math.max(1.0D, scale * 0.15D)) * 7.5D;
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

    private void startStep(FootState foot, Vec3 targetPos) {
        foot.stepStartPos = foot.currentWorldPos;
        foot.stepTargetPos = targetPos;
        foot.stepProgress = 0.0F;
    }

    private boolean advanceFoot(FootState foot, Vec3 latestBest, float stepDelta, double baseArcHeight, float scale) {
        if (!foot.isStepping()) {
            return false;
        }
        if (foot.stepProgress < 0.55F) {
            foot.stepTargetPos = foot.stepTargetPos.lerp(latestBest, 0.22D);
        }

        foot.stepProgress = Math.min(1.0F, foot.stepProgress + stepDelta);
        float t = foot.stepProgress;

        float smoothT = t * t * (3.0F - 2.0F * t);
        double x = Mth.lerp(smoothT, foot.stepStartPos.x, foot.stepTargetPos.x);
        double z = Mth.lerp(smoothT, foot.stepStartPos.z, foot.stepTargetPos.z);

        double linearY = Mth.lerp(smoothT, foot.stepStartPos.y, foot.stepTargetPos.y);
        double peakClearanceY = Math.max(foot.stepStartPos.y, foot.stepTargetPos.y) + baseArcHeight;
        double arcWave = Mth.sin(t * Mth.PI);
        double y = Mth.lerp(arcWave, linearY, Math.min(peakClearanceY, linearY + scale * 0.45D));

        foot.currentWorldPos = new Vec3(x, y, z);

        if (t >= 1.0F) {
            foot.currentWorldPos = foot.stepTargetPos;
            return true;
        }
        return false;
    }

    private static double horizontalDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }
}
