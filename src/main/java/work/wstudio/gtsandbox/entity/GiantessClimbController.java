package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessRigProportions;

/**
 * 连续实时斜坡/岩壁攀爬行为引擎（Continuous Terrain-Reactive 4-Limb Slope Climbing）：
 *
 * 与双足步态控制器（BipedalGaitController）采用完全一致的「连续移动驱动四肢反应式 IK」范式，
 * 彻底告别割裂的“播完一段动画 -> 呲溜一下升上去”过场动画感：
 *
 * 1. 攀爬是一种随地形自然触发的持续移动模式（平地走路、陡坡攀爬、登顶无缝回落步行）：
 *    - 每 tick 沿真实山坡切线持续、沉稳地向上/斜向推进，且胸腹与山壁之间实时保持安全净空不穿模；
 *    - 随时响应玩家改目标（Goto 转向/横移/撤回）、随时可 Stop 停在半山腰继续牢牢扒住岩壁，绝不锁死在脚本流程里；
 * 2. 四肢实时三点固定反应式抓踩（Reactive 3-Point-of-Contact IK）：
 *    - 左右手与左右脚各自锁定真实世界方块岩点；
 *    - 当身体持续爬升拉长某只手或脚的距离时，该肢体按自然交替优先级（保持至少三点贴岩受力）自动画弧避岩换抓/换踩更高岩点；
 *    - 牵引力耦合：抓稳踩实时拉升力饱满，伸手换点时速度略微沉稳过渡，呈现千吨巨人真实借力攀爬的厚重连续节奏！
 */
public class GiantessClimbController {

    public static final int STAGE_NONE = 0;
    public static final int STAGE_ACTIVE_CLIMB = 1;
    public static final int STAGE_EXITING_TOP = 2;

    private static final float[] CLIMB_SCAN_ANGLES_DEG = {
            0.0F, 24.0F, -24.0F, 52.0F, -52.0F, 88.0F, -88.0F, 132.0F, -132.0F, 180.0F
    };

    // 手脚锚点与滞后约束比例（相对实体体型 scale），防止身体脱离四肢继续前滑拉斜双腿
    private static final double HAND_MAX_HORIZ_RATIO = 0.88D;
    private static final double HAND_MAX_BEHIND_RATIO = 0.55D;
    private static final double HAND_MIN_REL_Y_RATIO = 0.40D;
    private static final double HAND_FLAT_REGRIP_RATIO = 0.38D;
    private static final double FOOT_RECOVERY_TRIGGER_RATIO = 0.28D;
    private static final double FOOT_SLOW_LAG_RATIO = 0.30D;
    private static final double FOOT_HARD_STOP_LAG_RATIO = 0.48D;
    private static final double FOOT_VERT_SLOW_RATIO = 0.34D;
    private static final double FOOT_VERT_HARD_STOP_RATIO = 0.52D;
    private static final double EXIT_FOOT_STEP_TRIG_RATIO = 0.20D;
    private static final double IDLE_GROUND_CLEARANCE_RATIO = 0.25D;  // 停止意图时视为“脚下安全近地”的离地高度比例
    private static final int IDLE_SAFE_EXIT_TICKS = 16;               // 静止且安全近地持续约 0.8s 后平稳脱离攀爬
    private static final int MAX_CLIMB_IDLE_STUCK_TICKS = 45;         // 静止且无进展兜底退出阈值（约 2.25s）

    private static final class LimbAnchor {
        Vec3 curPos = Vec3.ZERO;
        Vec3 startPos = Vec3.ZERO;
        Vec3 targetPos = Vec3.ZERO;
        float progress = 1.0F;
        boolean anchored = false;
        int cooldownTicks = 0;

        boolean isMoving() {
            return this.progress < 1.0F;
        }

        void snapTo(Vec3 pos, boolean isAnchored) {
            this.curPos = pos;
            this.startPos = pos;
            this.targetPos = pos;
            this.progress = 1.0F;
            this.anchored = isAnchored;
            this.cooldownTicks = 0;
        }

        void startReach(Vec3 target) {
            this.startPos = this.curPos;
            this.targetPos = target;
            this.progress = 0.0F;
        }
    }

    public record ClimbFrame(
            int stage,
            float climbBlend,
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
            float leftFootGroundWeight, float rightFootGroundWeight,
            @Nullable Vec3 gripImpactPos,
            boolean impactIsFoot,
            boolean finished
    ) {
    }

    private int stage = STAGE_NONE;
    private float climbYaw = 0.0F;
    private float climbBlend = 0.0F;
    private boolean manualClimbPush = false;
    private int noProgressTicks = 0;
    private int idleGroundedTicks = 0;
    private int flatTerrainTicks = 0;
    private int arrivedIdleTicks = 0;
    private int activeTicks = 0;

    // 交替节奏偏好：上次移动的是否为手、是否为左侧
    private boolean lastMovedWasHand = false;
    private boolean lastMovedHandLeft = false;
    private boolean lastMovedFootLeft = false;

    private final LimbAnchor leftHand = new LimbAnchor();
    private final LimbAnchor rightHand = new LimbAnchor();
    private final LimbAnchor leftFoot = new LimbAnchor();
    private final LimbAnchor rightFoot = new LimbAnchor();

    private float smoothedPelvisPx = -0.35F;
    private float smoothedShiftX = 0.0F;
    private float smoothedTorsoPitch = -16.0F;
    private float smoothedTorsoRoll = 0.0F;
    private float smoothedHeadPitch = -18.0F;
    private float smoothedHeadYaw = 0.0F;
    private float smoothedSlopeAngleDeg = 52.0F;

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
        return this.leftFoot.curPos;
    }

    public Vec3 getRightFootWorld() {
        return this.rightFoot.curPos;
    }

    public void stopActiveClimbIntent() {
        this.manualClimbPush = false;
    }

    public void reset() {
        this.stage = STAGE_NONE;
        this.climbBlend = 0.0F;
        this.manualClimbPush = false;
        this.noProgressTicks = 0;
        this.idleGroundedTicks = 0;
        this.flatTerrainTicks = 0;
        this.arrivedIdleTicks = 0;
        this.activeTicks = 0;
        this.leftHand.anchored = false;
        this.rightHand.anchored = false;
    }

    /**
     * 无缝切入连续斜坡攀爬模式：直接继承当前双脚与双手真实位置，零突变！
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
                : Math.max(maxWalkClimb * 1.20D, scale * 0.54D);

        float bestYaw = preferredYaw;
        Vec3 bestRightHold = null;
        Vec3 bestLeftHold = null;
        double bestScore = -1.0E9D;

        float[] scanAngles = manualTrigger ? CLIMB_SCAN_ANGLES_DEG
                : new float[]{0.0F, 24.0F, -24.0F};

        for (float offDeg : scanAngles) {
            float candYaw = Mth.wrapDegrees(preferredYaw + offDeg);
            // 自动触发必须确认眼前是真正无法直接步行跨越的高陡岩壁，彻底禁止在可走缓坡上趴地攀爬
            if (!manualTrigger && !GiantessMacroLocomotion.isTrueClimbableCliffAhead(level, pos, candYaw, scale)) {
                continue;
            }
            double slopeTopY = probeSteepSlopeAheadY(level, pos, candYaw, scale);
            if (Double.isNaN(slopeTopY) || (slopeTopY - pos.y) < minTriggerLift) {
                continue;
            }

            double minHY = pos.y + Math.max(2.0D, scale * 0.42D);
            double maxHY = pos.y + scale * 1.88D;
            double idealHY = pos.y + Mth.clamp(scale * 1.18D, Math.max(2.2D, scale * 0.45D), scale * 1.55D);
            Vec3 rHold = findRockHold(level, pos, candYaw, scale, false, minHY, maxHY, idealHY, true);
            Vec3 lHold = findRockHold(level, pos, candYaw, scale, true, minHY, maxHY, idealHY, true);
            if (rHold == null && lHold == null) {
                continue;
            }

            double score = 100.0D - Math.abs(offDeg) * 0.65D
                    + Math.min(slopeTopY - pos.y, scale * 1.5D) * 0.35D
                    + ((rHold != null && lHold != null) ? 25.0D : 0.0D);
            if (score > bestScore) {
                bestScore = score;
                bestYaw = candYaw;
                bestRightHold = rHold;
                bestLeftHold = lHold;
            }
        }

        if (bestRightHold == null && bestLeftHold == null) {
            return false;
        }

        this.stage = STAGE_ACTIVE_CLIMB;
        this.climbYaw = bestYaw;
        this.climbBlend = 0.15F;
        this.manualClimbPush = manualTrigger;
        this.noProgressTicks = 0;
        this.idleGroundedTicks = 0;
        this.flatTerrainTicks = 0;
        this.arrivedIdleTicks = 0;
        this.activeTicks = 0;

        // 直接继承步行瞬间的双脚世界坐标与当前自然垂臂手掌位置，过渡如丝般顺滑！
        this.leftFoot.snapTo(initLeftFoot, true);
        this.rightFoot.snapTo(initRightFoot, true);

        GiantessRigProportions rig = entity.getRigProportions();
        double initHandY = Math.max(4.0D, rig.shoulderY() - rig.totalArmLen() * 0.85D);
        Vec3 curLeftHand = GiantessKinematics.modelPxToWorld(entity, rig.shoulderX(), initHandY, -1.2D);
        Vec3 curRightHand = GiantessKinematics.modelPxToWorld(entity, -rig.shoulderX(), initHandY, -1.2D);
        this.leftHand.snapTo(curLeftHand, false);
        this.rightHand.snapTo(curRightHand, false);

        // 立刻先伸出一只领路手抓住眼前实心岩点
        if (bestRightHold != null && (bestLeftHold == null || bestRightHold.y >= bestLeftHold.y - 0.3D)) {
            this.rightHand.startReach(bestRightHold);
            this.lastMovedWasHand = true;
            this.lastMovedHandLeft = false;
        } else {
            this.leftHand.startReach(bestLeftHold);
            this.lastMovedWasHand = true;
            this.lastMovedHandLeft = true;
        }

        this.smoothedPelvisPx = -0.35F;
        this.smoothedShiftX = 0.0F;
        this.smoothedTorsoPitch = -14.0F;
        this.smoothedTorsoRoll = 0.0F;
        this.smoothedSlopeAngleDeg = 52.0F;
        return true;
    }

    /**
     * 每 tick 连续驱动斜坡移动 + 四肢实时三点固定抓踩 IK。
     */
    public ClimbFrame tick(GiantessDummyEntity entity, @Nullable Vec3 navGoalWorld, boolean hasActiveMoveIntent) {
        this.activeTicks++;
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();
        double maxWalkClimb = GiantessMacroLocomotion.getMaxClimb(scale);

        // 1. 实时判断意图：是否想继续向上/斜向攀爬，或撤回/停止，或已抵达平坦山顶
        boolean wantsClimbUp = hasActiveMoveIntent || this.manualClimbPush;
        boolean reachedNavGoal = false;
        float desiredFaceYaw = this.climbYaw;

        if (navGoalWorld != null) {
            double gx = navGoalWorld.x - pos.x;
            double gz = navGoalWorld.z - pos.z;
            double horizGoal = Math.hypot(gx, gz);
            float goalYaw = (float) (Mth.atan2(gz, gx) * Mth.RAD_TO_DEG) - 90.0F;
            float yawDiff = Mth.wrapDegrees(goalYaw - this.climbYaw);

            // 若玩家突然把目标改到身后且不比当前高，立刻自然脱离攀爬回步行！
            if (Math.abs(yawDiff) > 125.0F && navGoalWorld.y <= pos.y + scale * 0.25D) {
                return this.buildExitFrame(entity, true);
            }
            // 允许攀爬途中随目标方向平滑微调面朝角度（顺坡斜向攀爬）
            desiredFaceYaw = Mth.wrapDegrees(this.climbYaw + Mth.clamp(yawDiff, -38.0F, 38.0F));
            if (horizGoal <= Math.max(3.0D, scale * 0.25D) && Math.abs(navGoalWorld.y - pos.y) <= scale * 0.35D) {
                wantsClimbUp = false;
                this.manualClimbPush = false;
                reachedNavGoal = true;
            }
        }
        if (reachedNavGoal) {
            this.arrivedIdleTicks++;
        } else {
            this.arrivedIdleTicks = 0;
        }
        this.climbYaw = Mth.rotLerp(0.08F, this.climbYaw, desiredFaceYaw);

        Vec3 forward = Vec3.directionFromRotation(0.0F, this.climbYaw);
        Vec3 leftDir = new Vec3(forward.z, 0.0D, -forward.x);

        // 2. 实时探测前方山坡实际剖面与是否到达平坦山顶平台
        double probeNear = Mth.clamp(scale * 0.30D, 1.8D, 13.5D);
        double probeMid = Mth.clamp(scale * 0.56D, 3.2D, 25.0D);
        double nearSurfY = GiantessMacroLocomotion.sampleHighSlopeSurfaceY(
                level, pos.x + forward.x * probeNear, pos.z + forward.z * probeNear, pos.y, scale);
        double midSurfY = GiantessMacroLocomotion.sampleHighSlopeSurfaceY(
                level, pos.x + forward.x * probeMid, pos.z + forward.z * probeMid, nearSurfY, scale);

        double nearRise = nearSurfY - pos.y;
        double midRise = midSurfY - pos.y;
        double effectiveRise = Math.max(nearRise, midRise * 0.72D);

        // 判断前方是否已经平整为可行走的宽阔山顶/平地（无缝切换回走路！）
        GiantessMacroLocomotion.FootprintEval aheadFlatEval = GiantessMacroLocomotion.evaluateFootprint(
                level, pos.x + forward.x * probeNear, pos.z + forward.z * probeNear,
                Math.max(pos.y, nearSurfY), scale, maxWalkClimb, forward.x, forward.z);
        boolean summitFlatAhead = !aheadFlatEval.blocked() && aheadFlatEval.hasRealGround()
                && nearRise <= maxWalkClimb * 0.65D
                && (midSurfY - nearSurfY) <= maxWalkClimb * 0.72D
                && nearRise >= -scale * 0.30D;

        if (summitFlatAhead && this.activeTicks > 18) {
            this.stage = STAGE_EXITING_TOP;
            this.flatTerrainTicks++;
        } else if (this.stage == STAGE_EXITING_TOP && nearRise > maxWalkClimb * 0.85D) {
            this.stage = STAGE_ACTIVE_CLIMB;
            this.flatTerrainTicks = 0;
        }

        // 平滑混合权重：进入坡面快速抬手抓岩，登顶平地后柔和松手过渡回自然摆臂！
        float targetBlend = (this.stage == STAGE_EXITING_TOP) ? 0.0F : 1.0F;
        this.climbBlend = Mth.lerp(this.stage == STAGE_EXITING_TOP ? 0.14F : 0.18F, this.climbBlend, targetBlend);

        // 3. 持续物理牵引移动（每 tick 沿真实山坡切线稳定推进，绝无“停顿 -> 呲溜”！）
        int anchoredHands = (this.leftHand.anchored && !this.leftHand.isMoving() ? 1 : 0)
                + (this.rightHand.anchored && !this.rightHand.isMoving() ? 1 : 0);
        int anchoredFeet = (this.leftFoot.anchored && !this.leftFoot.isMoving() ? 1 : 0)
                + (this.rightFoot.anchored && !this.rightFoot.isMoving() ? 1 : 0);

        float traction;
        if (!wantsClimbUp) {
            traction = 0.0F;
        } else if (this.stage == STAGE_EXITING_TOP) {
            traction = 0.88F;
        } else if (anchoredHands == 0) {
            // 第一只手尚未扣实岩壁前，仅极缓慢贴近坡面
            traction = 0.12F;
        } else if (anchoredHands == 2 && anchoredFeet == 2) {
            // 四肢均抓踩稳固 -> 饱满持续发力向上拉升
            traction = 1.00F;
        } else if (anchoredHands >= 1 && anchoredFeet >= 1) {
            // 三点固定 + 单肢正在换抓/换踩 -> 柔和持续重心过渡（不停顿、不滑溜）
            traction = 0.62F;
        } else {
            traction = 0.30F;
        }

        double baseClimbSpeed = Mth.clamp(0.056D * Math.pow(scale, 0.58D), 0.085D, 0.58D);
        double stepSpeed = baseClimbSpeed * traction;

        // 计算真实山坡倾角 theta：陡崖偏竖直向上，缓坡偏斜前上方，前方无真实高岩时严禁强行抬升飞天！
        float rawSlopeDeg;
        if (this.stage == STAGE_EXITING_TOP) {
            rawSlopeDeg = (float) Mth.clamp(Math.toDegrees(Math.atan2(Math.max(0.0D, nearRise), probeNear)), 0.0D, 32.0D);
        } else if (effectiveRise <= 0.35D) {
            rawSlopeDeg = 0.0F;
        } else {
            rawSlopeDeg = (float) Mth.clamp(Math.toDegrees(Math.atan2(effectiveRise, probeNear)), 10.0D, 78.0D);
        }
        this.smoothedSlopeAngleDeg = Mth.lerp(0.14F, this.smoothedSlopeAngleDeg, rawSlopeDeg);
        float slopeRad = this.smoothedSlopeAngleDeg * Mth.DEG_TO_RAD;

        // 严格验证已锚定手点是否真的贴着实心岩壁且仍在臂长可达范围内（防止身体前移脱手后仍凭空借力拉扯！）
        if (this.leftHand.anchored && !hasValidHandAnchor(level, this.leftHand, pos, forward, scale, this.activeTicks)) {
            this.leftHand.anchored = false;
        }
        if (this.rightHand.anchored && !hasValidHandAnchor(level, this.rightHand, pos, forward, scale, this.activeTicks)) {
            this.rightHand.anchored = false;
        }
        anchoredHands = (this.leftHand.anchored && !this.leftHand.isMoving() ? 1 : 0)
                + (this.rightHand.anchored && !this.rightHand.isMoving() ? 1 : 0);

        // 计算双脚相对于当前身体位置的滞后程度（沿 forward 的落后投影与水平距离），用于“等脚跟上”防拉斜
        double leftFootLag = computeFootLag(pos, this.leftFoot.curPos, forward);
        double rightFootLag = computeFootLag(pos, this.rightFoot.curPos, forward);
        double maxFootLag = Math.max(leftFootLag, rightFootLag);
        double maxFootVertDrop = Math.max(pos.y - this.leftFoot.curPos.y, pos.y - this.rightFoot.curPos.y);

        // 若前方已无需要攀爬的实心岩壁且双臂都失去有效岩点，立刻脱离攀岩由重力自然落地，绝不浮空！
        if (this.activeTicks > 14 && anchoredHands == 0
                && !this.leftHand.isMoving() && !this.rightHand.isMoving()
                && effectiveRise <= maxWalkClimb * 0.75D) {
            return this.buildExitFrame(entity, true);
        }

        // 若主动攀爬中前方已进入平缓台地（nearRise 与 midRise 均不再陡峭）且无更高抓点空间，顺势进入登顶过渡
        if (this.stage == STAGE_ACTIVE_CLIMB && this.activeTicks > 18
                && effectiveRise <= maxWalkClimb * 0.65D
                && nearRise >= -scale * 0.30D
                && maxFootLag > scale * FOOT_RECOVERY_TRIGGER_RATIO) {
            this.stage = STAGE_EXITING_TOP;
            this.flatTerrainTicks++;
        }

        // 若停止移动意图且脚下已靠近实心地表（如低矮河沟/土坡），平稳脱离攀爬回到站立，避免死扒草坪发呆 100 秒
        double currentGroundY = GiantessMacroLocomotion.sampleFootSurfaceY(level, pos.x, pos.z, pos.y, scale);
        boolean nearSafeGround = (pos.y - currentGroundY) <= Math.max(2.0D, scale * IDLE_GROUND_CLEARANCE_RATIO);
        if (!wantsClimbUp) {
            if (nearSafeGround || effectiveRise <= maxWalkClimb * 0.75D) {
                this.idleGroundedTicks++;
            } else {
                this.idleGroundedTicks = 0;
            }
            if (this.idleGroundedTicks >= IDLE_SAFE_EXIT_TICKS) {
                return this.buildExitFrame(entity, true);
            }
        } else {
            this.idleGroundedTicks = 0;
        }

        double prevY = pos.y;
        double nextX = pos.x;
        double nextY = pos.y;
        double nextZ = pos.z;
        boolean hardLagClamped = false;

        if (stepSpeed > 1.0E-4D) {
            // 脚部滞后护栏：当任一脚留在后方开始拉斜双腿时，平滑减速甚至硬性暂停前移，等脚自然迈上来！
            double horizLagFactor = computeLagSpeedFactor(
                    maxFootLag, scale * FOOT_SLOW_LAG_RATIO, scale * FOOT_HARD_STOP_LAG_RATIO,
                    this.stage == STAGE_EXITING_TOP ? 0.22D : 0.0D);
            double vertLagFactor = computeLagSpeedFactor(
                    maxFootVertDrop, scale * FOOT_VERT_SLOW_RATIO, scale * FOOT_VERT_HARD_STOP_RATIO, 0.0D);
            hardLagClamped = horizLagFactor <= 0.001D || vertLagFactor <= 0.001D;

            double moveHoriz = stepSpeed * Mth.cos(slopeRad) * horizLagFactor;
            double moveUp = (anchoredHands > 0 && effectiveRise > 0.25D)
                    ? (stepSpeed * Mth.sin(slopeRad) * vertLagFactor)
                    : 0.0D;

            // 若已在登顶过渡阶段，直接温和贴合山顶实心地面高度（同样受滞后护栏约束避免把脚扯斜）
            if (this.stage == STAGE_EXITING_TOP) {
                double targetTopY = Math.max(nearSurfY, aheadFlatEval.groundY());
                double exitHoriz = Math.max(moveHoriz, stepSpeed * 0.72D * horizLagFactor);
                nextX = pos.x + forward.x * exitHoriz;
                nextZ = pos.z + forward.z * exitHoriz;
                nextY = Mth.lerp(0.22D, pos.y, targetTopY);
            } else {
                // 仅按真实已扣稳岩点的最高手位限制上升上限：绝不允许未扣稳的手充当“空气把手”把身体拉上高空！
                double highestHandY = Double.NEGATIVE_INFINITY;
                if (this.leftHand.anchored) {
                    highestHandY = Math.max(highestHandY, this.leftHand.curPos.y);
                }
                if (this.rightHand.anchored) {
                    highestHandY = Math.max(highestHandY, this.rightHand.curPos.y);
                }
                double maxAllowedBodyY = Double.isFinite(highestHandY)
                        ? (highestHandY - scale * 0.55D)
                        : pos.y;

                // 当身体垂直上升已触顶且前方不再明显抬高时，禁止继续白给满速纯水平滑移
                double candidateY = Math.min(pos.y + moveUp, Math.max(pos.y, maxAllowedBodyY));
                if (effectiveRise > 0.25D && candidateY <= pos.y + 1.0E-3D && maxFootLag > scale * FOOT_RECOVERY_TRIGGER_RATIO) {
                    moveHoriz = 0.0D;
                }

                nextX = pos.x + forward.x * moveHoriz;
                nextZ = pos.z + forward.z * moveHoriz;
                nextY = candidateY;

                // 实时山壁外侧安全净空：持续保持胸腹在山岩外侧清晰可见，彻底杜绝躯干嵌入山体！
                Vec3 cleared = enforceCliffStandOff(level, new Vec3(nextX, nextY, nextZ), this.climbYaw, scale);
                nextX = Mth.lerp(0.35D, nextX, cleared.x);
                nextZ = Mth.lerp(0.35D, nextZ, cleared.z);
            }

            entity.setPos(nextX, nextY, nextZ);
            entity.setDeltaMovement(Vec3.ZERO);
            entity.fallDistance = 0.0F;
            entity.setOnGround(this.stage == STAGE_EXITING_TOP);
        } else {
            entity.setDeltaMovement(Vec3.ZERO);
            entity.fallDistance = 0.0F;
        }

        Vec3 updatedPos = entity.position();
        double movedAmount = Math.hypot(updatedPos.x - pos.x, updatedPos.z - pos.z) + Math.abs(updatedPos.y - prevY);
        if (movedAmount < 0.012D) {
            // 无移动意图但仍卡在近地斜坡时同样累计停滞计数，防止永远停在攀爬态
            if (wantsClimbUp || nearSafeGround || hardLagClamped) {
                this.noProgressTicks++;
            }
        } else {
            this.noProgressTicks = Math.max(0, this.noProgressTicks - 2);
        }

        // 4. 实时反应式四肢三点固定调度器（像走路的步态触发器一样，随时自动换抓更高岩点、换踩更高岩阶！）
        if (this.leftHand.cooldownTicks > 0) {
            this.leftHand.cooldownTicks--;
        }
        if (this.rightHand.cooldownTicks > 0) {
            this.rightHand.cooldownTicks--;
        }
        if (this.leftFoot.cooldownTicks > 0) {
            this.leftFoot.cooldownTicks--;
        }
        if (this.rightFoot.cooldownTicks > 0) {
            this.rightFoot.cooldownTicks--;
        }

        int movingLimbs = (this.leftHand.isMoving() ? 1 : 0)
                + (this.rightHand.isMoving() ? 1 : 0)
                + (this.leftFoot.isMoving() ? 1 : 0)
                + (this.rightFoot.isMoving() ? 1 : 0);

        if (movingLimbs == 0 && this.stage == STAGE_ACTIVE_CLIMB) {
            boolean scheduled = this.scheduleNextReactiveLimbMove(
                    level, updatedPos, forward, leftDir, scale, wantsClimbUp);
            // 若双脚严重滞后却没能触发换步（极端悬空/卡死地形），累计无进展计数以便安全脱离
            double updatedMaxFootLag = Math.max(
                    computeFootLag(updatedPos, this.leftFoot.curPos, forward),
                    computeFootLag(updatedPos, this.rightFoot.curPos, forward));
            if (!scheduled && wantsClimbUp && updatedMaxFootLag > scale * FOOT_HARD_STOP_LAG_RATIO) {
                this.noProgressTicks += 2;
            }
        } else if (this.stage == STAGE_EXITING_TOP && !this.leftFoot.isMoving() && !this.rightFoot.isMoving()) {
            // 登顶过渡时，哪只脚水平落在后面就立刻自然迈上山顶平台（避免只看 3D 距离导致误判延迟）
            double lLag = computeFootLag(updatedPos, this.leftFoot.curPos, forward);
            double rLag = computeFootLag(updatedPos, this.rightFoot.curPos, forward);
            double footStepTrig = Math.max(0.9D, scale * EXIT_FOOT_STEP_TRIG_RATIO);
            if (lLag > footStepTrig || rLag > footStepTrig) {
                boolean moveLeft = lLag >= rLag;
                LimbAnchor foot = moveLeft ? this.leftFoot : this.rightFoot;
                Vec3 footTarget = sampleFlatFootFallback(level, updatedPos, forward, leftDir, scale, moveLeft, foot.curPos);
                foot.startReach(footTarget);
            }
        }

        // 5. 推进正在移动的肢体弧线（向外避岩弧线防穿模！）
        float handStepDelta = 1.0F / Mth.clamp(10.0F + scale * 0.18F, 11.0F, 20.0F);
        float footStepDelta = 1.0F / Mth.clamp(10.0F + scale * 0.20F, 11.0F, 21.0F);
        double handOutArc = Math.max(0.65D, scale * 0.11D);
        double footOutArc = Math.max(0.75D, scale * 0.14D);
        double footUpArc = Math.max(0.45D, scale * 0.08D);

        Vec3 impactPos = null;
        boolean impactIsFoot = false;
        Vec3 activeLookTarget = null;

        if (this.leftHand.isMoving()) {
            activeLookTarget = this.leftHand.targetPos;
            if (advanceLimbArc(this.leftHand, handStepDelta, forward, handOutArc, 0.0D)) {
                this.leftHand.anchored = true;
                this.leftHand.cooldownTicks = 4;
                impactPos = this.leftHand.curPos;
                impactIsFoot = false;
            }
        }
        if (this.rightHand.isMoving()) {
            activeLookTarget = this.rightHand.targetPos;
            if (advanceLimbArc(this.rightHand, handStepDelta, forward, handOutArc, 0.0D)) {
                this.rightHand.anchored = true;
                this.rightHand.cooldownTicks = 4;
                impactPos = this.rightHand.curPos;
                impactIsFoot = false;
            }
        }
        if (this.leftFoot.isMoving()) {
            activeLookTarget = this.leftFoot.targetPos;
            if (advanceLimbArc(this.leftFoot, footStepDelta, forward, footOutArc, footUpArc)) {
                this.leftFoot.anchored = true;
                this.leftFoot.cooldownTicks = 4;
                impactPos = this.leftFoot.curPos;
                impactIsFoot = true;
            }
        }
        if (this.rightFoot.isMoving()) {
            activeLookTarget = this.rightFoot.targetPos;
            if (advanceLimbArc(this.rightFoot, footStepDelta, forward, footOutArc, footUpArc)) {
                this.rightFoot.anchored = true;
                this.rightFoot.cooldownTicks = 4;
                impactPos = this.rightFoot.curPos;
                impactIsFoot = true;
            }
        }

        // 6. 判断是否已平滑登顶完毕或碰到无法攀越的悬崖挑檐（绝不卡死在半空！）
        boolean finished = false;
        if (this.stage == STAGE_EXITING_TOP && this.climbBlend < 0.08F && this.flatTerrainTicks >= 12) {
            finished = true;
        } else if (this.noProgressTicks >= 75
                || (!wantsClimbUp && this.noProgressTicks >= MAX_CLIMB_IDLE_STUCK_TICKS)
                || this.activeTicks >= 2000
                || this.arrivedIdleTicks >= 12) {
            finished = true;
        } else if (!wantsClimbUp && (summitFlatAhead || (nearSafeGround && this.idleGroundedTicks >= IDLE_SAFE_EXIT_TICKS))) {
            finished = true;
        }

        // 7. 计算真实的动态重心偏移、躯干贴坡俯仰、四肢 2-Bone IK 与视线
        // 先把重量交给对侧支点，再伸肩找手点；换脚时由支撑腿顶起骨盆。
        float reach = supportLoad(this.rightHand) - supportLoad(this.leftHand);
        float step = supportLoad(this.rightFoot) - supportLoad(this.leftFoot);
        float targetShiftX = reach * 0.68F + step * 0.96F;
        float targetRoll = reach * 7.5F + step * 4.0F;
        float slopePitchMag = Mth.clamp((this.smoothedSlopeAngleDeg - 18.0F) * 0.36F, 4.0F, 24.0F);
        float targetPitch = (-slopePitchMag - 4.0F * Math.abs(reach) + 3.5F * Math.abs(step)) * this.climbBlend;
        float targetPelvis = Mth.lerp(this.climbBlend, -0.22F, -0.68F - 0.55F * Math.abs(reach)
                + 0.54F * Math.abs(step));

        this.smoothedPelvisPx = Mth.lerp(0.18F, this.smoothedPelvisPx, targetPelvis);
        this.smoothedShiftX = Mth.lerp(0.16F, this.smoothedShiftX, targetShiftX * this.climbBlend);
        this.smoothedTorsoPitch = Mth.lerp(0.16F, this.smoothedTorsoPitch, targetPitch);
        this.smoothedTorsoRoll = Mth.lerp(0.16F, this.smoothedTorsoRoll, targetRoll * this.climbBlend);

        GiantessRigProportions rig = entity.getRigProportions();
        double pelvisPx = this.smoothedPelvisPx;
        double shiftX = this.smoothedShiftX;
        double pelvisPivotY = rig.torsoPivotY() + pelvisPx;

        GiantessKinematics.ArmIKResult leftArmIk = solveHandToWorld(
                entity, rig, this.leftHand.curPos, true, pelvisPx, shiftX, pelvisPivotY,
                this.smoothedTorsoPitch, this.smoothedTorsoRoll);
        GiantessKinematics.ArmIKResult rightArmIk = solveHandToWorld(
                entity, rig, this.rightHand.curPos, false, pelvisPx, shiftX, pelvisPivotY,
                this.smoothedTorsoPitch, this.smoothedTorsoRoll);

        Vec3 leftHipPx = new Vec3(rig.hipX() + shiftX, rig.hipY() + pelvisPx, rig.hipZ());
        Vec3 rightHipPx = new Vec3(-rig.hipX() + shiftX, rig.hipY() + pelvisPx, rig.hipZ());
        Vec3 leftFootPx = GiantessKinematics.worldToModelPx(entity, this.leftFoot.curPos);
        Vec3 rightFootPx = GiantessKinematics.worldToModelPx(entity, this.rightFoot.curPos);

        float frogYaw = 14.0F * this.climbBlend;
        GiantessKinematics.LegIKResult leftLegIk = GiantessKinematics.solveLeg2BoneIK(
                leftHipPx, leftFootPx, rig.legUpperLen(), rig.legLowerLen(), true, -frogYaw);
        GiantessKinematics.LegIKResult rightLegIk = GiantessKinematics.solveLeg2BoneIK(
                rightHipPx, rightFootPx, rig.legUpperLen(), rig.legLowerLen(), false, frogYaw);

        float desiredHeadPitch = -14.0F * this.climbBlend;
        float desiredHeadYaw = 0.0F;
        if (activeLookTarget != null) {
            Vec3 eyePx = new Vec3(shiftX, rig.neckY() + rig.headCenterOffsetY() + pelvisPx, rig.neckZ());
            Vec3 lookPx = GiantessKinematics.worldToModelPx(entity, activeLookTarget);
            Vec3 diff = lookPx.subtract(eyePx);
            double horiz = Math.max(1.0D, Math.hypot(diff.x, diff.z));
            desiredHeadPitch = (float) Mth.clamp(Math.toDegrees(Math.atan2(-diff.y, horiz)) * 0.72D, -42.0D, 48.0D);
            desiredHeadYaw = (float) Mth.clamp(Math.toDegrees(Math.atan2(diff.x, Math.max(1.5D, -diff.z))) * 0.62D, -32.0D, 32.0D);
        }
        this.smoothedHeadPitch = Mth.lerp(0.16F, this.smoothedHeadPitch, desiredHeadPitch);
        this.smoothedHeadYaw = Mth.lerp(0.16F, this.smoothedHeadYaw, desiredHeadYaw);

        int reportedStage = finished ? STAGE_NONE : this.stage;
        if (finished) {
            this.stage = STAGE_NONE;
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(level, updatedPos.x, updatedPos.z, updatedPos.y, scale);
            entity.setOnGround(updatedPos.y <= groundY + 0.65D);
        }

        return new ClimbFrame(
                reportedStage,
                this.climbBlend,
                this.climbYaw,
                this.smoothedTorsoPitch,
                this.smoothedTorsoRoll,
                this.smoothedPelvisPx,
                this.smoothedShiftX,
                leftArmIk.upperRotXDeg(), leftArmIk.upperRotYDeg(), leftArmIk.lowerRotXDeg(),
                rightArmIk.upperRotXDeg(), rightArmIk.upperRotYDeg(), rightArmIk.lowerRotXDeg(),
                leftLegIk.upperRotXDeg(), leftLegIk.upperRotYDeg(), leftLegIk.upperRotZDeg(), leftLegIk.lowerRotXDeg(),
                rightLegIk.upperRotXDeg(), rightLegIk.upperRotYDeg(), rightLegIk.upperRotZDeg(), rightLegIk.lowerRotXDeg(),
                0.88F * this.climbBlend, this.smoothedHeadPitch, this.smoothedHeadYaw,
                this.leftFoot.isMoving() ? 0.25F : 0.85F,
                this.rightFoot.isMoving() ? 0.25F : 0.85F,
                impactPos, impactIsFoot, finished
        );
    }

    /**
     * 反应式四肢换点调度：根据四肢相对移动中躯干的真实拉伸/滞后程度，自动挑选最迫切的 1 条肢体换抓或换踩！
     * 当任一脚水平滞后明显时优先把脚收上来（允许同高/微低岩阶与前方地面兜底），杜绝上半身平移而双脚锁死拉斜。
     */
    private boolean scheduleNextReactiveLimbMove(Level level, Vec3 pos, Vec3 forward, Vec3 leftDir,
                                                 float scale, boolean wantsClimbUp) {
        double leftFootLag = computeFootLag(pos, this.leftFoot.curPos, forward);
        double rightFootLag = computeFootLag(pos, this.rightFoot.curPos, forward);
        double recoverTrig = scale * FOOT_RECOVERY_TRIGGER_RATIO;

        // 0. 最高优先级防拉斜：若任一脚已明显滞后在身体后方（即便已停步），立刻优先收脚踩实！
        if ((leftFootLag > recoverTrig && this.leftFoot.cooldownTicks == 0)
                || (rightFootLag > recoverTrig && this.rightFoot.cooldownTicks == 0)) {
            boolean pickLeft;
            if (leftFootLag > recoverTrig && this.leftFoot.cooldownTicks == 0
                    && rightFootLag > recoverTrig && this.rightFoot.cooldownTicks == 0) {
                pickLeft = leftFootLag >= rightFootLag;
            } else {
                pickLeft = leftFootLag > recoverTrig && this.leftFoot.cooldownTicks == 0;
            }
            if (this.tryScheduleFootAdvance(level, pos, forward, leftDir, scale, pickLeft, true)) {
                return true;
            }
            boolean otherLeft = !pickLeft;
            double otherLag = otherLeft ? leftFootLag : rightFootLag;
            LimbAnchor otherFoot = otherLeft ? this.leftFoot : this.rightFoot;
            if (otherLag > recoverTrig && otherFoot.cooldownTicks == 0
                    && this.tryScheduleFootAdvance(level, pos, forward, leftDir, scale, otherLeft, true)) {
                return true;
            }
        }

        // 1. 若有手尚未抓上岩壁（起攀初期或拉脱离岩失锚），尽快把该手重新扣稳
        if (!this.leftHand.anchored && this.leftHand.cooldownTicks == 0) {
            Vec3 hold = this.sampleHandTarget(level, pos, scale, true, true);
            if (hold != null) {
                this.leftHand.startReach(hold);
                this.lastMovedWasHand = true;
                this.lastMovedHandLeft = true;
                return true;
            }
        }
        if (!this.rightHand.anchored && this.rightHand.cooldownTicks == 0) {
            Vec3 hold = this.sampleHandTarget(level, pos, scale, false, true);
            if (hold != null) {
                this.rightHand.startReach(hold);
                this.lastMovedWasHand = true;
                this.lastMovedHandLeft = false;
                return true;
            }
        }

        if (!wantsClimbUp) {
            return false;
        }

        // 2. 评估四肢各自的“滞后紧迫度”：
        //    - 手落后到肩/胸以下（cur.y < pos.y + scale * 1.18）或距躯干过远 -> 需换手抓更高或更靠前
        //    - 脚落后到脚踝以下（cur.y < pos.y + scale * 0.08）或水平落后 -> 需抬腿换踩更高或更靠前
        double leftHandUrgency = computeHandUrgency(this.leftHand, pos, forward, scale, this.rightHand,
                !this.lastMovedWasHand, !this.lastMovedHandLeft);
        double rightHandUrgency = computeHandUrgency(this.rightHand, pos, forward, scale, this.leftHand,
                !this.lastMovedWasHand, this.lastMovedHandLeft);
        double leftFootUrgency = computeFootUrgency(this.leftFoot, pos, forward, scale, this.rightFoot,
                this.lastMovedWasHand, !this.lastMovedFootLeft);
        double rightFootUrgency = computeFootUrgency(this.rightFoot, pos, forward, scale, this.leftFoot,
                this.lastMovedWasHand, this.lastMovedFootLeft);

        // 按紧迫度依次尝试，保证若首选肢体前方暂时无合适岩点，次选肢体立刻顶上不卡顿
        int[] order = sortFourByScore(leftHandUrgency, rightHandUrgency, leftFootUrgency, rightFootUrgency);
        double[] scores = {leftHandUrgency, rightHandUrgency, leftFootUrgency, rightFootUrgency};
        double minStepAdvance = Math.max(0.45D, scale * 0.06D);

        for (int idx : order) {
            if (scores[idx] <= 0.0D) {
                break;
            }
            switch (idx) {
                case 0 -> {
                    boolean allowFlat = isLimbBehindBody(pos, this.leftHand.curPos, forward, scale * HAND_FLAT_REGRIP_RATIO);
                    Vec3 hold = this.sampleHandTarget(level, pos, scale, true, allowFlat);
                    if (hold != null && isHandTargetProgress(this.leftHand.curPos, hold, forward, scale, allowFlat, minStepAdvance)) {
                        this.leftHand.startReach(hold);
                        this.lastMovedWasHand = true;
                        this.lastMovedHandLeft = true;
                        return true;
                    }
                }
                case 1 -> {
                    boolean allowFlat = isLimbBehindBody(pos, this.rightHand.curPos, forward, scale * HAND_FLAT_REGRIP_RATIO);
                    Vec3 hold = this.sampleHandTarget(level, pos, scale, false, allowFlat);
                    if (hold != null && isHandTargetProgress(this.rightHand.curPos, hold, forward, scale, allowFlat, minStepAdvance)) {
                        this.rightHand.startReach(hold);
                        this.lastMovedWasHand = true;
                        this.lastMovedHandLeft = false;
                        return true;
                    }
                }
                case 2 -> {
                    boolean allowFlat = leftFootLag > scale * (FOOT_RECOVERY_TRIGGER_RATIO * 0.78D);
                    if (this.tryScheduleFootAdvance(level, pos, forward, leftDir, scale, true, allowFlat)) {
                        return true;
                    }
                }
                case 3 -> {
                    boolean allowFlat = rightFootLag > scale * (FOOT_RECOVERY_TRIGGER_RATIO * 0.78D);
                    if (this.tryScheduleFootAdvance(level, pos, forward, leftDir, scale, false, allowFlat)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean tryScheduleFootAdvance(Level level, Vec3 pos, Vec3 forward, Vec3 leftDir,
                                           float scale, boolean isLeft, boolean allowFlatStep) {
        LimbAnchor foot = isLeft ? this.leftFoot : this.rightFoot;
        double minHigher = Math.max(0.6D, scale * 0.06D);
        double minAdvance = Math.max(0.45D, scale * 0.06D);

        Vec3 hold = this.sampleFootTarget(level, pos, scale, isLeft, allowFlatStep);
        if (hold != null) {
            double forwardGain = computeForwardGain(foot.curPos, hold, forward);
            boolean higherEnough = hold.y > foot.curPos.y + minHigher;
            boolean flatForwardEnough = allowFlatStep && forwardGain > minAdvance && hold.y >= foot.curPos.y - scale * 0.25D;
            if (higherEnough || flatForwardEnough) {
                foot.startReach(hold);
                this.lastMovedWasHand = false;
                this.lastMovedFootLeft = isLeft;
                return true;
            }
        }

        // 若因水平前移/缓坡台地导致常规岩点搜索失败，启用前方地面兜底采样确保滞后脚能迈上来
        if (allowFlatStep) {
            Vec3 fallback = sampleFlatFootFallback(level, pos, forward, leftDir, scale, isLeft, foot.curPos);
            double fallbackGain = computeForwardGain(foot.curPos, fallback, forward);
            if (fallbackGain > minAdvance || fallback.y > foot.curPos.y + minHigher) {
                foot.startReach(fallback);
                this.lastMovedWasHand = false;
                this.lastMovedFootLeft = isLeft;
                return true;
            }
        }
        return false;
    }

    private static double computeHandUrgency(LimbAnchor hand, Vec3 pos, Vec3 forward, float scale, LimbAnchor otherHand,
                                             boolean preferHandTurn, boolean preferThisSide) {
        if (hand.cooldownTicks > 0) {
            return -1.0D;
        }
        double relY = (hand.curPos.y - pos.y) / scale;
        double horizDist = computeHorizDist(hand.curPos, pos) / scale;
        double behindNorm = computeBehindDist(pos, hand.curPos, forward) / scale;
        // 手低于胸部 (relY < 1.18) 或拉得过远/甩在身后时触发换手
        double urgency = 0.0D;
        if (relY < 1.18D) {
            urgency += (1.18D - relY) * 140.0D;
        }
        if (horizDist > 0.72D) {
            urgency += (horizDist - 0.72D) * 110.0D;
        }
        if (behindNorm > HAND_FLAT_REGRIP_RATIO) {
            urgency += (behindNorm - HAND_FLAT_REGRIP_RATIO) * 140.0D;
        }
        if (otherHand.anchored && otherHand.curPos.y > hand.curPos.y + scale * 0.14D) {
            urgency += 24.0D;
        }
        if (urgency <= 0.0D) {
            return -1.0D;
        }
        if (preferHandTurn) {
            urgency += 14.0D;
        }
        if (preferThisSide) {
            urgency += 10.0D;
        }
        return urgency;
    }

    private static double computeFootUrgency(LimbAnchor foot, Vec3 pos, Vec3 forward, float scale, LimbAnchor otherFoot,
                                             boolean preferFootTurn, boolean preferThisSide) {
        if (foot.cooldownTicks > 0) {
            return -1.0D;
        }
        double relY = (foot.curPos.y - pos.y) / scale;
        double horizDist = computeHorizDist(foot.curPos, pos) / scale;
        double lagNorm = computeFootLag(pos, foot.curPos, forward) / scale;
        // 脚低于当前身体基准面 (relY < 0.08) 或水平落后时触发抬腿换踩更高/更靠前岩阶
        double urgency = 0.0D;
        if (relY < 0.08D) {
            urgency += (0.08D - relY) * 165.0D;
        }
        if (lagNorm > FOOT_RECOVERY_TRIGGER_RATIO * 0.85D) {
            urgency += (lagNorm - FOOT_RECOVERY_TRIGGER_RATIO * 0.85D) * 180.0D;
        }
        if (horizDist > 0.48D) {
            urgency += (horizDist - 0.48D) * 115.0D;
        }
        if (otherFoot.anchored && otherFoot.curPos.y > foot.curPos.y + scale * 0.14D) {
            urgency += 28.0D;
        }
        if (urgency <= 0.0D) {
            return -1.0D;
        }
        if (preferFootTurn) {
            urgency += 14.0D;
        }
        if (preferThisSide) {
            urgency += 10.0D;
        }
        return urgency;
    }

    private static int[] sortFourByScore(double s0, double s1, double s2, double s3) {
        int[] idx = {0, 1, 2, 3};
        double[] s = {s0, s1, s2, s3};
        for (int i = 0; i < 4; i++) {
            for (int j = i + 1; j < 4; j++) {
                if (s[idx[j]] > s[idx[i]]) {
                    int tmp = idx[i];
                    idx[i] = idx[j];
                    idx[j] = tmp;
                }
            }
        }
        return idx;
    }

    @Nullable
    private Vec3 sampleHandTarget(Level level, Vec3 pos, float scale, boolean isLeft, boolean allowFlatRegrip) {
        LimbAnchor cur = isLeft ? this.leftHand : this.rightHand;
        double minHY = allowFlatRegrip
                ? pos.y + scale * 0.72D
                : Math.max(pos.y + scale * 0.92D, cur.anchored ? cur.curPos.y + scale * 0.12D : pos.y + scale * 0.65D);
        double maxHY = pos.y + scale * 1.94D;
        double idealHY = Mth.clamp(pos.y + scale * 1.56D, minHY, maxHY);
        return findRockHold(level, pos, this.climbYaw, scale, isLeft, minHY, maxHY, idealHY, true);
    }

    @Nullable
    private Vec3 sampleFootTarget(Level level, Vec3 pos, float scale, boolean isLeft, boolean allowFlatStep) {
        LimbAnchor cur = isLeft ? this.leftFoot : this.rightFoot;
        double lowHandY = Math.min(
                this.leftHand.anchored ? this.leftHand.curPos.y : pos.y + scale * 1.2D,
                this.rightHand.anchored ? this.rightHand.curPos.y : pos.y + scale * 1.2D);
        double minFY = allowFlatStep
                ? Math.min(pos.y - scale * 0.15D, cur.curPos.y - scale * 0.10D)
                : Math.max(pos.y + scale * 0.10D, cur.curPos.y + Math.max(0.8D, scale * 0.10D));
        double maxFY = Math.min(pos.y + scale * 0.68D, lowHandY - scale * 0.28D);
        if (maxFY < minFY) {
            maxFY = minFY + Math.max(1.5D, scale * 0.16D);
        }
        double idealFY = allowFlatStep
                ? Mth.clamp(pos.y + scale * 0.08D, minFY, maxFY)
                : Mth.lerp(0.65D, minFY, maxFY);
        return findRockHold(level, pos, this.climbYaw, scale, isLeft, minFY, maxFY, idealFY, false);
    }

    private static Vec3 sampleFlatFootFallback(Level level, Vec3 bodyPos, Vec3 forward, Vec3 leftDir,
                                               float scale, boolean isLeft, Vec3 currentFootPos) {
        double footLat = Mth.clamp(scale * 0.14D, 0.4D, 6.2D) * (isLeft ? 1.0D : -1.0D);
        double fx = bodyPos.x + forward.x * (scale * 0.16D) + leftDir.x * footLat;
        double fz = bodyPos.z + forward.z * (scale * 0.16D) + leftDir.z * footLat;
        double fy = GiantessMacroLocomotion.sampleFootSurfaceY(level, fx, fz, bodyPos.y, scale);
        // 避免前方是悬崖边缘时把脚直接垂到极深处
        double minSafeY = Math.min(bodyPos.y, currentFootPos.y) - scale * 0.25D;
        if (fy < minSafeY) {
            fy = Math.max(bodyPos.y - scale * 0.08D, minSafeY);
        }
        return new Vec3(fx, fy, fz);
    }

    private static boolean hasValidHandAnchor(Level level, LimbAnchor hand, Vec3 bodyPos,
                                              Vec3 forward, float scale, int activeTicks) {
        if (!hasSolidRockNear(level, hand.curPos, scale)) {
            return false;
        }
        if (activeTicks <= 12) {
            return true;
        }
        double horizDist = computeHorizDist(hand.curPos, bodyPos);
        double behind = computeBehindDist(bodyPos, hand.curPos, forward);
        return horizDist <= scale * HAND_MAX_HORIZ_RATIO
                && behind <= scale * HAND_MAX_BEHIND_RATIO
                && hand.curPos.y >= bodyPos.y + scale * HAND_MIN_REL_Y_RATIO;
    }

    private static boolean isHandTargetProgress(Vec3 curPos, Vec3 candidate, Vec3 forward,
                                                float scale, boolean allowFlatRegrip, double minForwardGain) {
        if (candidate.y > curPos.y + Math.max(0.8D, scale * 0.08D)) {
            return true;
        }
        return allowFlatRegrip
                && computeForwardGain(curPos, candidate, forward) > minForwardGain
                && candidate.y >= curPos.y - scale * 0.25D;
    }

    private static double computeHorizDist(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }

    private static double computeBehindDist(Vec3 bodyPos, Vec3 limbPos, Vec3 forward) {
        return (bodyPos.x - limbPos.x) * forward.x + (bodyPos.z - limbPos.z) * forward.z;
    }

    private static double computeForwardGain(Vec3 from, Vec3 to, Vec3 forward) {
        return (to.x - from.x) * forward.x + (to.z - from.z) * forward.z;
    }

    private static double computeFootLag(Vec3 bodyPos, Vec3 footPos, Vec3 forward) {
        double behind = computeBehindDist(bodyPos, footPos, forward);
        double horizDist = computeHorizDist(bodyPos, footPos);
        return Math.max(behind, horizDist * 0.85D);
    }

    private static boolean isLimbBehindBody(Vec3 bodyPos, Vec3 limbPos, Vec3 forward, double threshold) {
        return computeBehindDist(bodyPos, limbPos, forward) > threshold
                || computeHorizDist(bodyPos, limbPos) > threshold * 1.65D;
    }

    private static double computeLagSpeedFactor(double lag, double slowStart, double hardStop, double minFactor) {
        if (lag <= slowStart) {
            return 1.0D;
        }
        if (lag >= hardStop) {
            return minFactor;
        }
        double ratio = (lag - slowStart) / Math.max(1.0E-4D, hardStop - slowStart);
        return Mth.lerp(ratio, 1.0D, minFactor);
    }

    private ClimbFrame buildExitFrame(GiantessDummyEntity entity, boolean finished) {
        if (finished) {
            this.stage = STAGE_NONE;
            this.climbBlend = 0.0F;
        }
        return new ClimbFrame(
                STAGE_NONE, 0.0F, this.climbYaw,
                0.0F, 0.0F, -0.22F, 0.0F,
                0.0F, 0.0F, 8.0F,
                0.0F, 0.0F, 8.0F,
                0.0F, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F,
                1.0F, 1.0F,
                null, false, true
        );
    }

    private static float supportLoad(LimbAnchor limb) {
        return GiantessMotion.beat(limb.progress, 0.0F, 0.24F, 0.55F, 1.0F);
    }

    private static boolean advanceLimbArc(LimbAnchor limb, float stepDelta,
                                          Vec3 wallForward, double outwardArc, double upArc) {
        limb.progress = Math.min(1.0F, limb.progress + stepDelta);
        float t = limb.progress;
        float clear = GiantessMotion.beat(t, 0, 0.31F, 0.51F, 1);
        float travel = GiantessMotion.ease(t, 0.06F, 0.94F);
        Vec3 base = limb.startPos.lerp(limb.targetPos, travel);
        limb.curPos = base.add(-wallForward.x * outwardArc * clear,
                upArc * GiantessMotion.walkLift(t), -wallForward.z * outwardArc * clear);
        if (t >= 1.0F) {
            limb.curPos = limb.targetPos;
            return true;
        }
        return false;
    }

    /**
     * 实时保持躯干/胸部在山壁外侧安全净空处，彻底消除爬山穿模进岩石。
     */
    private static Vec3 enforceCliffStandOff(Level level, Vec3 pos, float climbYaw, float scale) {
        Vec3 forward = Vec3.directionFromRotation(0.0F, climbYaw);
        double bodyRadius = Mth.clamp(scale * 0.25D, 0.45D, 11.5D);
        double[] checkHeights = {pos.y + scale * 0.65D, pos.y + scale * 1.15D, pos.y + scale * 1.55D};
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        double cx = pos.x;
        double cz = pos.z;
        double stepBack = Math.max(0.55D, scale * 0.045D);

        for (int iter = 0; iter < 6; iter++) {
            boolean clips = false;
            for (double cy : checkHeights) {
                int by = Mth.clamp(Mth.floor(cy), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
                mpos.set(Mth.floor(cx + forward.x * bodyRadius), by, Mth.floor(cz + forward.z * bodyRadius));
                if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                    clips = true;
                    break;
                }
                mpos.set(Mth.floor(cx), by, Mth.floor(cz));
                if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                    clips = true;
                    break;
                }
            }
            if (!clips) {
                break;
            }
            cx -= forward.x * stepBack;
            cz -= forward.z * stepBack;
        }
        return new Vec3(cx, pos.y, cz);
    }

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

        double minDist = Mth.clamp(scale * 0.14D, 0.65D, 7.0D);
        double maxDist = isHand
                ? Mth.clamp(scale * 0.80D, 2.2D, 35.0D)
                : Mth.clamp(scale * 0.64D, 1.8D, 28.0D);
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

    private static boolean hasSolidRockNear(Level level, Vec3 point, float scale) {
        int bx = Mth.floor(point.x);
        int by = Mth.floor(point.y);
        int bz = Mth.floor(point.z);
        int r = Math.max(1, Math.min(2, Mth.ceil(scale * 0.08F)));
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    mpos.set(bx + dx, by + dy, bz + dz);
                    if (GiantessMacroLocomotion.isSolidTerrain(level, mpos, scale)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static GiantessKinematics.ArmIKResult solveHandToWorld(GiantessDummyEntity entity, GiantessRigProportions rig,
                                                                   Vec3 handWorld, boolean isLeft,
                                                                   double pelvisPx, double shiftX,
                                                                   double pelvisPivotY, float torsoPitch, float torsoRoll) {
        Vec3 worldPx = GiantessKinematics.worldToModelPx(entity, handWorld);
        Vec3 unshifted = new Vec3(worldPx.x - shiftX, worldPx.y, worldPx.z);
        Vec3 inTorso = GiantessKinematics.inverseRotateAroundPelvis(unshifted, pelvisPivotY, torsoPitch, torsoRoll);
        double shoulderX = isLeft ? rig.shoulderX() : -rig.shoulderX();
        return GiantessKinematics.solveArm2BoneIK(
                new Vec3(shoulderX, rig.shoulderY() + pelvisPx, rig.shoulderZ()),
                inTorso, rig.armUpperLen(), rig.armLowerLen(), isLeft);
    }
}
