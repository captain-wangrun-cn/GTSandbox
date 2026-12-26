package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * 真实攀岩式四肢交替攀登控制器（4-Limb Alternating Rock-Climbing Controller）：
 *
 * 严格遵循真实人类攀岩/爬陡坡的三点固定生物力学节拍，彻底替代生硬的一步“跳马”：
 * 1. REACH_HAND（先伸手抓稳高处岩点）：
 *    单手沿向外避岩弧线伸向高处实心台阶/岩棱并抓稳（另三肢牢牢固定在原岩点）；首次起攀时双手依次抓稳。
 * 2. STEP_LEAD_FOOT（手抓稳后，抬腿踩向高处落脚点）：
 *    对应侧/较低的腿微外展屈膝（防膝盖穿山壁）抬上高处实心岩阶并踩实。
 * 3. HOIST_BODY（脚踩实 + 手拉稳，沉重地把重心与躯干向上拉升）：
 *    身体沿山坡外侧安全净空平滑抬升，四肢通过实时 2-Bone Arm/Leg IK 始终牢牢咬住真实岩点。
 * 4. STEP_TRAIL_FOOT（重心到位后，另一条腿接上踩稳高处）：
 *    滞后腿抬起踩到与领路脚平齐或更高的实心岩阶；若前方已到达平坦山顶平台则转入 TOP_OUT，否则自动换手循环向上！
 * 5. TOP_OUT（翻上山顶/坑沿平台）：
 *    双手撑压台沿、躯干平稳前移踏上平地并无缝移交回双足步态控制器。
 */
public class GiantessClimbController {

    public static final int STAGE_NONE = 0;
    public static final int STAGE_REACH_HAND = 1;
    public static final int STAGE_STEP_LEAD_FOOT = 2;
    public static final int STAGE_HOIST_BODY = 3;
    public static final int STAGE_STEP_TRAIL_FOOT = 4;
    public static final int STAGE_TOP_OUT = 5;

    private static final float[] CLIMB_SCAN_ANGLES_DEG = {
            0.0F, 24.0F, -24.0F, 52.0F, -52.0F, 88.0F, -88.0F, 132.0F, -132.0F, 180.0F
    };

    public record ClimbFrame(
            int stage,
            float climbYawDeg,
            float torsoPitchDeg,
            float torsoRollDeg,
            float pelvisOffsetPx,
            float pelvisShiftXPx,
            float leftArmUpX, float leftArmUpY, float leftArmLowX,
            float rightArmUpX, float rightArmUpY, float rightArmLowX,
            float leftLegUpX, float leftLegUpY, float leftLegUpZ, float leftLegLowX,
            float rightLegUpX, float rightLegUpY, float rightLegUpZ, float rightLegLowX,
            float headWatchWeight, float headWatchPitchDeg, float headWatchYawDeg,
            @Nullable Vec3 gripImpactPos,
            boolean impactIsFoot,
            boolean finished
    ) {
    }

    private int stage = STAGE_NONE;
    private float climbYaw = 0.0F;
    private int stageTicks = 0;
    private int totalCycles = 0;
    private int totalClimbTicks = 0;
    private boolean leadIsLeft = false;
    private boolean bothHandsGripped = false;

    // 四肢真实世界坐标锚点（每 tick 均精确锁定真实方块岩点！）
    private Vec3 leftHandCur = Vec3.ZERO;
    private Vec3 leftHandStart = Vec3.ZERO;
    private Vec3 leftHandTarget = Vec3.ZERO;
    private Vec3 rightHandCur = Vec3.ZERO;
    private Vec3 rightHandStart = Vec3.ZERO;
    private Vec3 rightHandTarget = Vec3.ZERO;
    private boolean movingLeftHand = false;

    private Vec3 leftFootCur = Vec3.ZERO;
    private Vec3 leftFootStart = Vec3.ZERO;
    private Vec3 leftFootTarget = Vec3.ZERO;
    private Vec3 rightFootCur = Vec3.ZERO;
    private Vec3 rightFootStart = Vec3.ZERO;
    private Vec3 rightFootTarget = Vec3.ZERO;
    private boolean movingLeftFoot = false;

    // 身体重心抬升/翻顶轨迹
    private Vec3 bodyStartPos = Vec3.ZERO;
    private Vec3 bodyTargetPos = Vec3.ZERO;
    private float smoothedPelvisPx = -0.4F;
    private float smoothedShiftX = 0.0F;
    private float smoothedTorsoPitch = -16.0F;
    private float smoothedTorsoRoll = 0.0F;
    private float smoothedHeadPitch = -22.0F;
    private float smoothedHeadYaw = 0.0F;

    public boolean isClimbing() {
        return this.stage != STAGE_NONE;
    }

    public int getStage() {
        return this.stage;
    }

    public float getClimbYaw() {
        return this.climbYaw;
    }

    public Vec3 getLeftFootWorld() {
        return this.leftFootCur;
    }

    public Vec3 getRightFootWorld() {
        return this.rightFootCur;
    }

    public void reset() {
        this.stage = STAGE_NONE;
        this.stageTicks = 0;
        this.totalCycles = 0;
        this.totalClimbTicks = 0;
        this.bothHandsGripped = false;
    }

    /**
     * 尝试在 preferredYaw 附近寻找可攀爬的陡坡/岩壁/高台沿并开启四肢交替攀岩流程。
     *
     * @param manualTrigger true 表示玩家手动点攀爬按钮/指令（允许较矮岩壁）；false 表示自动触发（严格防小土坡误判）
     */
    public boolean tryStartClimb(GiantessDummyEntity entity, float preferredYaw, boolean manualTrigger,
                                 Vec3 initLeftFoot, Vec3 initRightFoot) {
        if (this.isClimbing()) {
            return false;
        }
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();

        if (!entity.onGround() && entity.getDeltaMovement().y < -0.18D) {
            return false;
        }

        double maxWalkClimb = GiantessMacroLocomotion.getMaxClimb(scale);
        double minTriggerLift = manualTrigger
                ? Math.max(2.6D, scale * 0.24D)
                : Math.max(maxWalkClimb * 0.88D, scale * 0.38D);
        double minHandHeight = Math.max(2.2D, scale * 0.42D);
        double maxHandHeight = scale * 1.88D;

        float bestYaw = preferredYaw;
        Vec3 bestFirstHand = null;
        double bestScore = -1.0E9D;
        boolean bestHandIsLeft = false;

        // 自动触发时只检查期望行进方向 ±55° 扇区，避免往背后胡乱爬山
        float[] scanAngles = manualTrigger ? CLIMB_SCAN_ANGLES_DEG
                : new float[]{0.0F, 24.0F, -24.0F, 48.0F, -48.0F};

        for (float offDeg : scanAngles) {
            float candYaw = Mth.wrapDegrees(preferredYaw + offDeg);
            // 1. 先确认前方确实是“走不上去的陡坡/岩壁”（高度跃升 >= minTriggerLift）
            double slopeTopY = probeSteepSlopeAheadY(level, pos, candYaw, scale);
            if (Double.isNaN(slopeTopY) || (slopeTopY - pos.y) < minTriggerLift) {
                continue;
            }

            // 2. 验证实实在在可抓握的左右岩点（绝不抓空气！）
            double idealHandY = pos.y + Mth.clamp(scale * 1.15D, minHandHeight, maxHandHeight * 0.82D);
            Vec3 rightHold = findRockHold(level, pos, candYaw, scale, false,
                    pos.y + minHandHeight, pos.y + maxHandHeight, idealHandY, true);
            Vec3 leftHold = findRockHold(level, pos, candYaw, scale, true,
                    pos.y + minHandHeight, pos.y + maxHandHeight, idealHandY, true);
            if (rightHold == null && leftHold == null) {
                continue;
            }

            Vec3 pick = rightHold != null ? rightHold : leftHold;
            boolean pickLeft = rightHold == null;
            if (rightHold != null && leftHold != null && leftHold.y > rightHold.y + 0.5D) {
                pick = leftHold;
                pickLeft = true;
            }

            double score = 100.0D - Math.abs(offDeg) * 0.65D
                    + Math.min(slopeTopY - pos.y, scale * 1.5D) * 0.4D;
            if (rightHold != null && leftHold != null) {
                score += 25.0D;
            }
            if (score > bestScore) {
                bestScore = score;
                bestYaw = candYaw;
                bestFirstHand = pick;
                bestHandIsLeft = pickLeft;
            }
        }

        if (bestFirstHand == null) {
            return false;
        }

        this.climbYaw = bestYaw;
        this.leadIsLeft = bestHandIsLeft;
        this.bothHandsGripped = false;
        this.totalCycles = 0;
        this.totalClimbTicks = 0;

        // 初始化四肢当前真实位置：双脚继承当前步态踩地位置，双手从当前自然肩下位置起手伸向岩壁
        this.leftFootCur = initLeftFoot;
        this.leftFootStart = initLeftFoot;
        this.leftFootTarget = initLeftFoot;
        this.rightFootCur = initRightFoot;
        this.rightFootStart = initRightFoot;
        this.rightFootTarget = initRightFoot;

        this.leftHandCur = GiantessKinematics.modelPxToWorld(entity, 5.5D, 14.0D, -1.5D);
        this.leftHandStart = this.leftHandCur;
        this.leftHandTarget = this.leftHandCur;
        this.rightHandCur = GiantessKinematics.modelPxToWorld(entity, -5.5D, 14.0D, -1.5D);
        this.rightHandStart = this.rightHandCur;
        this.rightHandTarget = this.rightHandCur;

        // 阶段 1：先伸出第一只领路手抓住高处实心岩点
        this.beginReachHand(bestHandIsLeft, bestFirstHand);
        this.smoothedPelvisPx = -0.35F;
        this.smoothedShiftX = 0.0F;
        this.smoothedTorsoPitch = -14.0F;
        this.smoothedTorsoRoll = 0.0F;
        return true;
    }

    /**
     * 每 tick 驱动四肢交替攀岩动作与身体位姿解算。
     */
    public ClimbFrame tick(GiantessDummyEntity entity, @Nullable Vec3 navGoalWorld) {
        this.stageTicks++;
        this.totalClimbTicks++;

        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();

        // 若有明确导航终点且主体已超过终点高度或距离很近，加快判定是否已可翻顶
        boolean nearGoalTop = navGoalWorld != null && pos.y >= navGoalWorld.y - scale * 0.25D
                && Math.hypot(navGoalWorld.x - pos.x, navGoalWorld.z - pos.z) < Math.max(6.0D, scale * 0.75D);

        Vec3 impactPos = null;
        boolean impactIsFoot = false;
        boolean finished = false;

        Vec3 forward = Vec3.directionFromRotation(0.0F, this.climbYaw);
        Vec3 activeLookTarget = null;

        float targetPelvisPx = -0.55F;
        float targetShiftX = 0.0F;
        float targetTorsoPitch = -18.0F;
        float targetTorsoRoll = 0.0F;

        switch (this.stage) {
            case STAGE_REACH_HAND -> {
                int duration = Mth.clamp(Math.round(11.0F + scale * 0.20F), 12, 22);
                float t = Mth.clamp((float) this.stageTicks / duration, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);
                double outwardArc = Math.max(0.6D, scale * 0.10D) * Mth.sin(t * Mth.PI);

                if (this.movingLeftHand) {
                    this.leftHandCur = lerpArcOutward(this.leftHandStart, this.leftHandTarget, smooth, forward, outwardArc);
                    activeLookTarget = this.leftHandTarget;
                    targetShiftX = -0.45F;
                    targetTorsoRoll = -4.5F;
                } else {
                    this.rightHandCur = lerpArcOutward(this.rightHandStart, this.rightHandTarget, smooth, forward, outwardArc);
                    activeLookTarget = this.rightHandTarget;
                    targetShiftX = 0.45F;
                    targetTorsoRoll = 4.5F;
                }
                targetTorsoPitch = -19.0F;
                entity.setDeltaMovement(Vec3.ZERO);
                entity.fallDistance = 0.0F;

                if (t >= 1.0F) {
                    impactPos = this.movingLeftHand ? this.leftHandTarget : this.rightHandTarget;
                    impactIsFoot = false;

                    if (!this.bothHandsGripped) {
                        // 起攀第一轮：另一只手也抓稳岩壁，确保真正“双手抓稳”后再抬腿！
                        boolean otherLeft = !this.movingLeftHand;
                        double minHY = pos.y + Math.max(2.0D, scale * 0.40D);
                        double maxHY = pos.y + scale * 1.85D;
                        double refOtherY = Mth.clamp(impactPos.y - scale * 0.14D, minHY, maxHY);
                        Vec3 otherHold = findRockHold(level, pos, this.climbYaw, scale, otherLeft,
                                minHY, maxHY, refOtherY, true);
                        this.bothHandsGripped = true;
                        if (otherHold != null) {
                            this.beginReachHand(otherLeft, otherHold);
                            break;
                        }
                    }

                    // 双手已抓稳！进入阶段 2：抬起较低的那条腿踩到高处岩台
                    boolean stepLeftFirst = this.leftFootCur.y <= this.rightFootCur.y + 0.35D
                            ? true : (this.rightFootCur.y < this.leftFootCur.y - 0.35D ? false : this.leadIsLeft);
                    Vec3 highFootHold = this.findNextFoothold(level, pos, scale, stepLeftFirst, true);
                    if (highFootHold != null) {
                        this.beginStepFoot(stepLeftFirst, highFootHold, STAGE_STEP_LEAD_FOOT);
                    } else if (this.tryBeginTopOut(level, pos, scale)) {
                        // 脚下已经很接近台顶，直接翻顶
                    } else {
                        // 没有合适脚点时直接借双臂拉力微幅上移并重试
                        this.beginHoistBody(level, pos, scale);
                    }
                }
            }

            case STAGE_STEP_LEAD_FOOT -> {
                int duration = Mth.clamp(Math.round(11.0F + scale * 0.22F), 12, 24);
                float t = Mth.clamp((float) this.stageTicks / duration, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);
                double outwardArc = Math.max(0.8D, scale * 0.14D) * Mth.sin(t * Mth.PI);
                double liftArc = Math.max(0.5D, scale * 0.09D) * Mth.sin(t * Mth.PI);

                if (this.movingLeftFoot) {
                    this.leftFootCur = lerpArcOutward(this.leftFootStart, this.leftFootTarget, smooth, forward, outwardArc)
                            .add(0.0D, liftArc, 0.0D);
                    activeLookTarget = this.leftFootTarget;
                    targetShiftX = -0.65F; // 重心压向支撑右腿
                    targetTorsoRoll = -4.0F;
                } else {
                    this.rightFootCur = lerpArcOutward(this.rightFootStart, this.rightFootTarget, smooth, forward, outwardArc)
                            .add(0.0D, liftArc, 0.0D);
                    activeLookTarget = this.rightFootTarget;
                    targetShiftX = 0.65F; // 重心压向支撑左腿
                    targetTorsoRoll = 4.0F;
                }
                targetTorsoPitch = -21.0F;
                entity.setDeltaMovement(Vec3.ZERO);
                entity.fallDistance = 0.0F;

                if (t >= 1.0F) {
                    impactPos = this.movingLeftFoot ? this.leftFootTarget : this.rightFootTarget;
                    impactIsFoot = true;
                    // 高点腿踩实！进入阶段 3：手拉 + 腿蹬，把整个重心平稳拉升上去
                    this.beginHoistBody(level, pos, scale);
                }
            }

            case STAGE_HOIST_BODY -> {
                int duration = Mth.clamp(Math.round(13.0F + scale * 0.24F), 14, 26);
                float t = Mth.clamp((float) this.stageTicks / duration, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);

                Vec3 nextPos = this.bodyStartPos.lerp(this.bodyTargetPos, smooth);
                entity.setPos(nextPos.x, nextPos.y, nextPos.z);
                entity.setDeltaMovement(Vec3.ZERO);
                entity.fallDistance = 0.0F;
                entity.setOnGround(false);

                // 身体向上发力拉升时，重心略向踩在高处的那只领路脚靠拢
                boolean leadFootIsLeft = this.leftFootCur.y >= this.rightFootCur.y;
                targetShiftX = leadFootIsLeft ? 0.45F : -0.45F;
                targetTorsoPitch = Mth.lerp(smooth, -23.0F, -15.0F);
                activeLookTarget = this.leftHandCur.y >= this.rightHandCur.y ? this.leftHandCur : this.rightHandCur;

                if (t >= 1.0F) {
                    // 重心已经拉升到位 -> 阶段 4：另一条滞后腿抬起接上踩稳高处！
                    boolean trailLeft = !this.movingLeftFoot;
                    Vec3 trailHold = this.findNextFoothold(level, entity.position(), scale, trailLeft, false);
                    if (trailHold != null) {
                        this.beginStepFoot(trailLeft, trailHold, STAGE_STEP_TRAIL_FOOT);
                    } else if (this.tryBeginTopOut(level, entity.position(), scale)) {
                        // 直接翻顶
                    } else {
                        this.advanceToNextCycleOrFinish(level, entity.position(), scale, nearGoalTop);
                    }
                }
            }

            case STAGE_STEP_TRAIL_FOOT -> {
                int duration = Mth.clamp(Math.round(10.0F + scale * 0.20F), 11, 22);
                float t = Mth.clamp((float) this.stageTicks / duration, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);
                double outwardArc = Math.max(0.7D, scale * 0.13D) * Mth.sin(t * Mth.PI);
                double liftArc = Math.max(0.45D, scale * 0.08D) * Mth.sin(t * Mth.PI);

                if (this.movingLeftFoot) {
                    this.leftFootCur = lerpArcOutward(this.leftFootStart, this.leftFootTarget, smooth, forward, outwardArc)
                            .add(0.0D, liftArc, 0.0D);
                    activeLookTarget = this.leftFootTarget;
                    targetShiftX = -0.50F;
                } else {
                    this.rightFootCur = lerpArcOutward(this.rightFootStart, this.rightFootTarget, smooth, forward, outwardArc)
                            .add(0.0D, liftArc, 0.0D);
                    activeLookTarget = this.rightFootTarget;
                    targetShiftX = 0.50F;
                }
                targetTorsoPitch = -17.0F;
                entity.setDeltaMovement(Vec3.ZERO);
                entity.fallDistance = 0.0F;

                if (t >= 1.0F) {
                    impactPos = this.movingLeftFoot ? this.leftFootTarget : this.rightFootTarget;
                    impactIsFoot = true;
                    this.totalCycles++;
                    // 双脚均已踩实新高度！评估是翻上山顶平台，还是换另一只手继续向上攀岩
                    if (!this.advanceToNextCycleOrFinish(level, entity.position(), scale, nearGoalTop)) {
                        finished = true;
                    }
                }
            }

            case STAGE_TOP_OUT -> {
                int duration = Mth.clamp(Math.round(16.0F + scale * 0.26F), 18, 30);
                float t = Mth.clamp((float) this.stageTicks / duration, 0.0F, 1.0F);
                float smooth = t * t * (3.0F - 2.0F * t);

                Vec3 nextPos = this.bodyStartPos.lerp(this.bodyTargetPos, smooth);
                entity.setPos(nextPos.x, nextPos.y, nextPos.z);
                entity.setDeltaMovement(Vec3.ZERO);
                entity.fallDistance = 0.0F;
                entity.setOnGround(t > 0.85F);

                // 后半程双脚自然跟上踏在山顶平地上，躯干从前倾平滑直起
                double footArc = Math.max(0.6D, scale * 0.14D) * Mth.sin(t * Mth.PI);
                this.leftFootCur = this.leftFootStart.lerp(this.leftFootTarget, smooth).add(0.0D, footArc, 0.0D);
                this.rightFootCur = this.rightFootStart.lerp(this.rightFootTarget, smooth).add(0.0D, footArc * 0.65D, 0.0D);

                targetTorsoPitch = Mth.lerp(smooth, -22.0F, -2.0F);
                targetPelvisPx = Mth.lerp(smooth, -0.8F, -0.22F);

                if (t >= 1.0F) {
                    impactPos = this.bodyTargetPos;
                    impactIsFoot = true;
                    entity.setOnGround(true);
                    finished = true;
                }
            }

            default -> finished = true;
        }

        // 超时与最大循环兜底（防止极端悬空地形无限卡攀）
        if (this.totalCycles >= 26 || this.totalClimbTicks >= 1600) {
            finished = true;
        }

        // 平滑骨盆与躯干姿态
        this.smoothedPelvisPx = Mth.lerp(0.20F, this.smoothedPelvisPx, targetPelvisPx);
        this.smoothedShiftX = Mth.lerp(0.18F, this.smoothedShiftX, targetShiftX);
        this.smoothedTorsoPitch = Mth.lerp(0.18F, this.smoothedTorsoPitch, targetTorsoPitch);
        this.smoothedTorsoRoll = Mth.lerp(0.18F, this.smoothedTorsoRoll, targetTorsoRoll);

        // 解算双手 2-Bone Arm IK（把世界岩点逆变换回前倾躯干局部空间，确保掌心精准按在岩石上！）
        double pelvisPx = this.smoothedPelvisPx;
        double shiftX = this.smoothedShiftX;
        double pelvisPivotY = 12.0D + pelvisPx;

        GiantessKinematics.ArmIKResult leftArmIk = solveHandToWorld(
                entity, this.leftHandCur, true, pelvisPx, shiftX, pelvisPivotY,
                this.smoothedTorsoPitch, this.smoothedTorsoRoll);
        GiantessKinematics.ArmIKResult rightArmIk = solveHandToWorld(
                entity, this.rightHandCur, false, pelvisPx, shiftX, pelvisPivotY,
                this.smoothedTorsoPitch, this.smoothedTorsoRoll);

        // 解算双腿 3D 2-Bone Leg IK（攀岩时轻微外展转髋 ±14° 呈自然蛙腿，膝盖绝不直戳进山壁！）
        Vec3 leftHipPx = new Vec3(2.0D + shiftX, 12.0D + pelvisPx, 0.0D);
        Vec3 rightHipPx = new Vec3(-2.0D + shiftX, 12.0D + pelvisPx, 0.0D);
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFootCur);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFootCur);

        float climbFrogYaw = (this.stage == STAGE_TOP_OUT) ? 4.0F : 14.0F;
        GiantessKinematics.LegIKResult leftLegIk = GiantessKinematics.solveLeg2BoneIK(
                leftHipPx, leftFootPx, 6.0D, 6.0D, true, -climbFrogYaw);
        GiantessKinematics.LegIKResult rightLegIk = GiantessKinematics.solveLeg2BoneIK(
                rightHipPx, rightFootPx, 6.0D, 6.0D, false, climbFrogYaw);

        // 头部注视：伸手时抬头看高处抓握点，抬脚时低头确认落脚岩台
        float desiredHeadPitch = -16.0F;
        float desiredHeadYaw = 0.0F;
        if (activeLookTarget != null) {
            Vec3 eyePx = new Vec3(shiftX, 28.0D + pelvisPx, 0.0D);
            Vec3 lookPx = GiantessKinematics.worldToModelPx(entity, activeLookTarget);
            Vec3 diff = lookPx.subtract(eyePx);
            double horiz = Math.max(1.0D, Math.hypot(diff.x, diff.z));
            // HeadWatchPitch 正值为低头看脚，负值为抬头看高处岩点
            desiredHeadPitch = (float) Mth.clamp(Math.toDegrees(Math.atan2(-diff.y, horiz)) * 0.72D, -42.0D, 48.0D);
            desiredHeadYaw = (float) Mth.clamp(Math.toDegrees(Math.atan2(diff.x, Math.max(1.5D, -diff.z))) * 0.65D, -32.0D, 32.0D);
        }
        this.smoothedHeadPitch = Mth.lerp(0.16F, this.smoothedHeadPitch, desiredHeadPitch);
        this.smoothedHeadYaw = Mth.lerp(0.16F, this.smoothedHeadYaw, desiredHeadYaw);

        int reportedStage = finished ? STAGE_NONE : this.stage;
        if (finished) {
            this.stage = STAGE_NONE;
        }

        return new ClimbFrame(
                reportedStage,
                this.climbYaw,
                this.smoothedTorsoPitch,
                this.smoothedTorsoRoll,
                this.smoothedPelvisPx,
                this.smoothedShiftX,
                leftArmIk.upperRotXDeg(), leftArmIk.upperRotYDeg(), leftArmIk.lowerRotXDeg(),
                rightArmIk.upperRotXDeg(), rightArmIk.upperRotYDeg(), rightArmIk.lowerRotXDeg(),
                leftLegIk.upperRotXDeg(), leftLegIk.upperRotYDeg(), leftLegIk.upperRotZDeg(), leftLegIk.lowerRotXDeg(),
                rightLegIk.upperRotXDeg(), rightLegIk.upperRotYDeg(), rightLegIk.upperRotZDeg(), rightLegIk.lowerRotXDeg(),
                0.92F, this.smoothedHeadPitch, this.smoothedHeadYaw,
                impactPos, impactIsFoot, finished
        );
    }

    private boolean advanceToNextCycleOrFinish(Level level, Vec3 pos, float scale, boolean nearGoalTop) {
        // 1. 优先检查前方是否已到达宽阔平坦山顶平台（可以优雅翻顶起立！）
        if (this.tryBeginTopOut(level, pos, scale)) {
            return true;
        }
        if (nearGoalTop) {
            return false;
        }

        // 2. 否则换另一只手继续向上寻找高处实心岩点，循环攀岩！
        this.leadIsLeft = !this.leadIsLeft;
        double lowerHandY = Math.min(this.leftHandCur.y, this.rightHandCur.y);
        double minHY = Math.max(pos.y + scale * 0.75D, lowerHandY + Math.max(1.5D, scale * 0.16D));
        double maxHY = pos.y + scale * 1.92D;
        double idealHY = Math.min(maxHY - 0.5D, Math.max(minHY + 1.0D, pos.y + scale * 1.48D));

        Vec3 nextHold = findRockHold(level, pos, this.climbYaw, scale, this.leadIsLeft,
                minHY, maxHY, idealHY, true);
        if (nextHold == null) {
            // 同侧没找到岩点，尝试换另一只手找岩点
            this.leadIsLeft = !this.leadIsLeft;
            nextHold = findRockHold(level, pos, this.climbYaw, scale, this.leadIsLeft,
                    minHY, maxHY, idealHY, true);
        }
        if (nextHold != null) {
            this.beginReachHand(this.leadIsLeft, nextHold);
            return true;
        }

        // 没有更高的实心岩点（到达山顶小尖峰或碰到挑檐天花板）-> 再尝试一次宽松翻顶，否则安全退出交回重力步态
        return this.tryBeginTopOut(level, pos, scale);
    }

    private void beginReachHand(boolean isLeft, Vec3 targetHold) {
        this.stage = STAGE_REACH_HAND;
        this.stageTicks = 0;
        this.movingLeftHand = isLeft;
        if (isLeft) {
            this.leftHandStart = this.leftHandCur;
            this.leftHandTarget = targetHold;
        } else {
            this.rightHandStart = this.rightHandCur;
            this.rightHandTarget = targetHold;
        }
    }

    private void beginStepFoot(boolean isLeft, Vec3 targetHold, int nextStage) {
        this.stage = nextStage;
        this.stageTicks = 0;
        this.movingLeftFoot = isLeft;
        if (isLeft) {
            this.leftFootStart = this.leftFootCur;
            this.leftFootTarget = targetHold;
        } else {
            this.rightFootStart = this.rightFootCur;
            this.rightFootTarget = targetHold;
        }
    }

    private void beginHoistBody(Level level, Vec3 pos, float scale) {
        this.stage = STAGE_HOIST_BODY;
        this.stageTicks = 0;
        this.bodyStartPos = pos;

        // 目标身体高度：由已踩高的领路脚与上方双手共同决定（保证腿既能蹬伸又不扯脱手）
        double highFootY = Math.max(this.leftFootCur.y, this.rightFootCur.y);
        double lowHandY = Math.min(this.leftHandCur.y, this.rightHandCur.y);
        double maxByHands = lowHandY - scale * 0.52D;
        double desiredY = Mth.clamp(highFootY, pos.y + Math.max(0.8D, scale * 0.14D),
                Math.max(pos.y + scale * 0.18D, Math.min(pos.y + scale * 0.56D, maxByHands)));

        // 目标水平位置：紧跟岩壁外侧，保持 chest/waist 距离山岩安全净空（绝不穿进山体！）
        Vec3 safeBody = computeSafeBodyXZForClimb(level, pos, desiredY, this.climbYaw, scale,
                this.leftHandCur, this.rightHandCur, this.leftFootCur, this.rightFootCur);
        this.bodyTargetPos = new Vec3(safeBody.x, desiredY, safeBody.z);
    }

    private boolean tryBeginTopOut(Level level, Vec3 pos, float scale) {
        Vec3 forward = Vec3.directionFromRotation(0.0F, this.climbYaw);
        Vec3 leftDir = new Vec3(forward.z, 0.0D, -forward.x);
        double maxWalkClimb = GiantessMacroLocomotion.getMaxClimb(scale);

        double highHandY = Math.max(this.leftHandCur.y, this.rightHandCur.y);
        double refRimY = Math.max(pos.y + scale * 0.25D, highHandY);

        // 仅当手已经抓到或接近平坦山顶（上方没有更高岩壁压顶）时才触发翻顶！
        double checkStepDist = Mth.clamp(scale * 0.42D, 2.5D, 20.0D);
        double standX = pos.x + forward.x * checkStepDist;
        double standZ = pos.z + forward.z * checkStepDist;

        double summitY = GiantessMacroLocomotion.sampleFootSurfaceY(level, standX, standZ, refRimY, scale);
        // 如果前面依然比当前手/肩高出很多，说明还在半山腰，继续攀岩而不是翻顶！
        if (summitY > pos.y + scale * 0.88D || summitY < pos.y - scale * 0.25D) {
            return false;
        }
        // 检查再往前一步是不是还有陡峭高山（避免在窄山腰台阶提前起身又撞墙）
        double furtherX = pos.x + forward.x * (checkStepDist + Mth.clamp(scale * 0.30D, 2.0D, 14.0D));
        double furtherZ = pos.z + forward.z * (checkStepDist + Mth.clamp(scale * 0.30D, 2.0D, 14.0D));
        double furtherY = GiantessMacroLocomotion.sampleFootSurfaceY(level, furtherX, furtherZ, summitY, scale);
        if (furtherY - summitY > maxWalkClimb * 0.92D) {
            return false;
        }

        GiantessMacroLocomotion.FootprintEval standEval = GiantessMacroLocomotion.evaluateFootprint(
                level, standX, standZ, summitY, scale, maxWalkClimb, forward.x, forward.z);
        if (standEval.blocked() || !standEval.hasRealGround()) {
            return false;
        }

        double targetY = Math.max(summitY, standEval.groundY());
        double footLat = Mth.clamp(scale * 0.14D, 0.4D, 6.5D);
        this.stage = STAGE_TOP_OUT;
        this.stageTicks = 0;
        this.bodyStartPos = pos;
        this.bodyTargetPos = new Vec3(standX, targetY, standZ);
        this.leftFootStart = this.leftFootCur;
        this.rightFootStart = this.rightFootCur;
        this.leftFootTarget = new Vec3(standX + leftDir.x * footLat, targetY, standZ + leftDir.z * footLat);
        this.rightFootTarget = new Vec3(standX - leftDir.x * footLat, targetY, standZ - leftDir.z * footLat);
        return true;
    }

    @Nullable
    private Vec3 findNextFoothold(Level level, Vec3 pos, float scale, boolean isLeft, boolean isLeadStep) {
        Vec3 curFoot = isLeft ? this.leftFootCur : this.rightFootCur;
        Vec3 otherFoot = isLeft ? this.rightFootCur : this.leftFootCur;
        double lowHandY = Math.min(this.leftHandCur.y, this.rightHandCur.y);

        double minFY = isLeadStep
                ? Math.max(curFoot.y + Math.max(1.0D, scale * 0.14D), pos.y + scale * 0.12D)
                : Math.max(curFoot.y + Math.max(0.8D, scale * 0.10D), otherFoot.y - scale * 0.18D);
        double maxFY = Math.min(pos.y + scale * 0.68D, lowHandY - scale * 0.25D);
        if (maxFY < minFY) {
            maxFY = minFY + Math.max(1.5D, scale * 0.16D);
        }
        double idealFY = isLeadStep
                ? Mth.lerp(0.68D, minFY, maxFY)
                : Mth.clamp(otherFoot.y + scale * 0.05D, minFY, maxFY);

        return findRockHold(level, pos, this.climbYaw, scale, isLeft, minFY, maxFY, idealFY, false);
    }

    /**
     * 在山壁/陡坡上寻找真实可抓/可踩的实心岩阶或岩面附着点（绝不抓空！）。
     */
    @Nullable
    private static Vec3 findRockHold(Level level, Vec3 bodyPos, float climbYaw, float scale,
                                     boolean isLeft, double minY, double maxY, double idealY, boolean isHand) {
        Vec3 forward = Vec3.directionFromRotation(0.0F, climbYaw);
        Vec3 leftDir = new Vec3(forward.z, 0.0D, -forward.x);
        double sideSign = isLeft ? 1.0D : -1.0D;

        double latBase = isHand
                ? Mth.clamp(scale * 0.27D, 0.55D, 11.5D)
                : Mth.clamp(scale * 0.16D, 0.40D, 7.2D);
        double[] latOffsets = {latBase, latBase * 0.72D, latBase * 1.25D};

        double minDist = Mth.clamp(scale * 0.16D, 0.7D, 7.5D);
        double maxDist = isHand
                ? Mth.clamp(scale * 0.78D, 2.2D, 34.0D)
                : Mth.clamp(scale * 0.62D, 1.8D, 28.0D);
        double distStep = Math.max(0.85D, scale * 0.055D);

        int worldMinY = level.getMinBuildHeight() + 1;
        int worldMaxY = level.getMaxBuildHeight() - 2;
        int yLow = Mth.clamp(Mth.floor(minY), worldMinY, worldMaxY);
        int yHigh = Mth.clamp(Mth.floor(maxY), worldMinY, worldMaxY);
        if (yHigh < yLow) {
            return null;
        }

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        Vec3 bestLedge = null;
        double bestLedgeScore = -1.0E9D;

        Vec3 bestWallFace = null;
        double bestWallScore = -1.0E9D;

        for (double lat : latOffsets) {
            for (double d = minDist; d <= maxDist; d += distStep) {
                double sx = bodyPos.x + forward.x * d + leftDir.x * (lat * sideSign);
                double sz = bodyPos.z + forward.z * d + leftDir.z * (lat * sideSign);
                int bx = Mth.floor(sx);
                int bz = Mth.floor(sz);

                for (int y = yLow; y <= yHigh; y++) {
                    mpos.set(bx, y, bz);
                    if (!GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                        continue;
                    }
                    // 检查正上方是否敞开（真实可抓握/可踩实的岩台棱边！）
                    mpos.set(bx, y + 1, bz);
                    boolean openAbove = !GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale);
                    if (openAbove) {
                        mpos.set(bx, y, bz);
                        VoxelShape shape = level.getBlockState(mpos).getCollisionShape(level, mpos);
                        double topY = y + (shape.isEmpty() ? 1.0D : shape.max(Direction.Axis.Y));
                        double score = 100.0D
                                - Math.abs(topY - idealY) * (14.0D / Math.max(1.0D, scale * 0.2D))
                                - d * (6.5D / Math.max(1.0D, scale * 0.25D))
                                - Math.abs(lat - latBase) * 2.0D;
                        if (score > bestLedgeScore) {
                            bestLedgeScore = score;
                            bestLedge = new Vec3(sx, topY + 0.05D, sz);
                        }
                    } else if (bestLedge == null) {
                        // 垂直绝壁兜底：检测外侧前 1 格是否敞开，可将手掌/脚尖稳稳扣在实心岩壁外表面
                        double frontX = sx - forward.x * Math.max(0.8D, distStep);
                        double frontZ = sz - forward.z * Math.max(0.8D, distStep);
                        mpos.set(Mth.floor(frontX), y, Mth.floor(frontZ));
                        if (!GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                            double score = 60.0D
                                    - Math.abs((y + 0.5D) - idealY) * (12.0D / Math.max(1.0D, scale * 0.2D))
                                    - d * (8.0D / Math.max(1.0D, scale * 0.25D));
                            if (score > bestWallScore) {
                                bestWallScore = score;
                                bestWallFace = new Vec3(frontX + forward.x * 0.35D, y + 0.65D, frontZ + forward.z * 0.35D);
                            }
                        }
                    }
                }
            }
        }

        return bestLedge != null ? bestLedge : bestWallFace;
    }

    /**
     * 计算攀岩拉升后身体水平中心 (x, z)：靠近岩点但始终保持胸腹/肩部距离山壁外侧有安全净空，杜绝躯干穿入山体！
     */
    private static Vec3 computeSafeBodyXZForClimb(Level level, Vec3 curPos, double targetY,
                                                  float climbYaw, float scale,
                                                  Vec3 lHand, Vec3 rHand, Vec3 lFoot, Vec3 rFoot) {
        Vec3 forward = Vec3.directionFromRotation(0.0F, climbYaw);
        double anchorCenterX = (lHand.x + rHand.x + lFoot.x + rFoot.x) * 0.25D;
        double anchorCenterZ = (lHand.z + rHand.z + lFoot.z + rFoot.z) * 0.25D;

        // 躯干应贴在所有抓握点均值后方（山壁外侧）一段自然臂展距离
        double wallStandOff = Mth.clamp(scale * 0.34D, 0.95D, 14.5D);
        double candX = anchorCenterX - forward.x * wallStandOff;
        double candZ = anchorCenterZ - forward.z * wallStandOff;

        // 若胸腹位置仍碰到山岩，逐步向山壁外侧退离直至躯干完全处于空气中
        double bodyRadius = Mth.clamp(scale * 0.24D, 0.45D, 11.0D);
        double[] checkHeights = {targetY + scale * 0.65D, targetY + scale * 1.15D, targetY + scale * 1.55D};
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int step = 0; step < 8; step++) {
            boolean chestClips = false;
            for (double cy : checkHeights) {
                int by = Mth.clamp(Mth.floor(cy), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
                mpos.set(Mth.floor(candX + forward.x * bodyRadius), by, Mth.floor(candZ + forward.z * bodyRadius));
                if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                    chestClips = true;
                    break;
                }
                mpos.set(Mth.floor(candX), by, Mth.floor(candZ));
                if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                    chestClips = true;
                    break;
                }
            }
            if (!chestClips) {
                break;
            }
            candX -= forward.x * Math.max(0.6D, scale * 0.05D);
            candZ -= forward.z * Math.max(0.6D, scale * 0.05D);
        }

        // 限制单次拉升水平最大移动量，防止瞬移
        double maxHorizShift = Math.max(2.0D, scale * 0.42D);
        double dx = candX - curPos.x;
        double dz = candZ - curPos.z;
        double dist = Math.hypot(dx, dz);
        if (dist > maxHorizShift) {
            candX = curPos.x + (dx / dist) * maxHorizShift;
            candZ = curPos.z + (dz / dist) * maxHorizShift;
        }
        return new Vec3(candX, targetY, candZ);
    }

    /**
     * 探测前方坡面实际可达高度（扫描至 2.2 * scale 高，准确识别高耸山壁与陡坡）。
     */
    private static double probeSteepSlopeAheadY(Level level, Vec3 pos, float yaw, float scale) {
        Vec3 forward = Vec3.directionFromRotation(0.0F, yaw);
        double[] radii = {
                Mth.clamp(scale * 0.24D, 1.5D, 11.0D),
                Mth.clamp(scale * 0.42D, 2.5D, 19.0D),
                Mth.clamp(scale * 0.62D, 3.6D, 28.0D)
        };
        double highest = Double.NaN;
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int scanTop = Math.min(maxY, Mth.floor(pos.y + scale * 2.2D));
        int scanBottom = Math.max(minY, Mth.floor(pos.y + 1.0D));
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (double r : radii) {
            int bx = Mth.floor(pos.x + forward.x * r);
            int bz = Mth.floor(pos.z + forward.z * r);
            for (int y = scanTop; y >= scanBottom; y--) {
                mpos.set(bx, y, bz);
                if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                    mpos.set(bx, Math.min(maxY, y + 1), bz);
                    if (!GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                        double topY = y + 1.0D;
                        if (Double.isNaN(highest) || topY > highest) {
                            highest = topY;
                        }
                        break;
                    }
                }
            }
        }
        return highest;
    }

    private static GiantessKinematics.ArmIKResult solveHandToWorld(GiantessDummyEntity entity, Vec3 handWorld,
                                                                   boolean isLeft, double pelvisPx, double shiftX,
                                                                   double pelvisPivotY, float torsoPitch, float torsoRoll) {
        Vec3 worldPx = GiantessKinematics.worldToModelPx(entity, handWorld);
        Vec3 unshifted = new Vec3(worldPx.x - shiftX, worldPx.y, worldPx.z);
        Vec3 inTorso = GiantessKinematics.inverseRotateAroundPelvis(unshifted, pelvisPivotY, torsoPitch, torsoRoll);
        double shoulderX = isLeft ? 5.5D : -5.5D;
        return GiantessKinematics.solveArm2BoneIK(
                new Vec3(shoulderX, 23.0D + pelvisPx, 0.0D), inTorso, 5.0D, 6.0D);
    }

    private static Vec3 lerpArcOutward(Vec3 start, Vec3 target, float smoothT, Vec3 wallForward, double outwardMag) {
        Vec3 base = start.lerp(target, smoothT);
        // 伸手/抬腿途中沿山壁外侧（-wallForward）拉出弧线，防止手脚沿直线切进山岩穿模
        return base.add(-wallForward.x * outwardMag, 0.0D, -wallForward.z * outwardMag);
    }
}
