package work.wstudio.gtsandbox.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * 超大体型宏观粗网格 A* 寻路 + 方向性防穿山体（彻底消除贴山粘死）+ 重力地形引擎：
 *
 * 1. 真正的宏观粗网格 A* 寻路（Coarse-Grid A*）：
 *    - 按体型自适应网格粒度（cellSize = clamp(scale * 0.28, 2, 12) 格，50x 巨人跨 240 格仅需约 20x20 粗网格）；
 *    - 自动在“绕行平缓山脊路”与“大步跨下可承受高台（<= scale * 0.72）”之间按代价权衡决策，
 *      彻底告别局部贪心死胡同与高台边缘卡死发呆；
 * 2. 方向性躯干防穿山体 + 柔顺斥力滑离：
 *    - 仅阻挡“继续撞向山壁”的方向，绝不阻挡“远离山壁”的脱困方向（根治贴山粘死 Velcro Bug）；
 *    - 当胸肩外轮廓轻擦山壁时施加温和侧向滑离推力，防止身体和手臂随前进强行嵌入山体；
 * 3. 全深度重力地面搜寻 + 严格实心双掌攀爬校验。
 */
public class GiantessMacroLocomotion {

    private static final float[] FAN_ANGLES_DEG = {
            0.0F, 24.0F, -24.0F, 52.0F, -52.0F, 82.0F, -82.0F, 118.0F, -118.0F
    };

    private static final float[] MANTLE_SCAN_ANGLES_DEG = {
            0.0F, 30.0F, -30.0F, 65.0F, -65.0F, 105.0F, -105.0F, 145.0F, -145.0F, 180.0F
    };

    private static final double[][] TORSO_RING_DIRS = {
            { 1.0D,  0.0D}, {-1.0D,  0.0D}, { 0.0D,  1.0D}, { 0.0D, -1.0D},
            { 0.707D,  0.707D}, { 0.707D, -0.707D}, {-0.707D,  0.707D}, {-0.707D, -0.707D}
    };

    private static final int[][] ASTAR_DIRS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private float targetMoveYaw = 0.0F;
    private boolean yawInitialized = false;
    private int stuckTicks = 0;
    private int steepApproachTicks = 0;
    private int avoidSign = 1;
    private double smoothedGroundY = Double.NaN;
    private float lastDesiredYaw = 0.0F;
    private float smoothedForwardSlope = 0.0F;
    // 真实动量加减速状态（支撑“起跑前 1 秒加速前倾 -> 巡航后腰背回正挺直”的物理重心逻辑）
    private double currentCruiseSpeed = 0.0D;
    private float forwardAccelNorm = 0.0F;
    private float effectiveRunBlend = 0.0F;
    private int effectiveRunStyle = GiantessDummyEntity.PACE_WALK;

    // 宏观 A* 路径缓存
    private final List<Vec3> macroWaypoints = new ArrayList<>();
    private int waypointIndex = 0;
    @Nullable
    private Vec3 plannedGoalPos = null;
    private int replanCooldownTicks = 0;

    public record FootprintEval(
            boolean blocked,
            double groundY,
            double centerY,
            boolean hasRealGround,
            double wallPushX,
            double wallPushZ
    ) {
    }

    public record MantlePlan(
            float escapeYaw,
            Vec3 leftHandWorld,
            Vec3 rightHandWorld,
            Vec3 standTargetWorld,
            double rimY
    ) {
    }

    public int getStuckTicks() {
        return this.stuckTicks;
    }

    public int getSteepApproachTicks() {
        return this.steepApproachTicks;
    }

    public float getLastDesiredYaw() {
        return this.lastDesiredYaw;
    }

    public float getForwardSlopeRatio() {
        return this.smoothedForwardSlope;
    }

    /**
     * 当前平滑前向加速度（无量纲，正=起跑加速、0=重心稳定巡航、负=刹车减速）。
     */
    public float getForwardAccelNorm() {
        return this.forwardAccelNorm;
    }

    /**
     * 当前实际平滑奔跑权重 [0, 1]（0=步行，1=全速奔跑）。
     */
    public float getEffectiveRunBlend() {
        return this.effectiveRunBlend;
    }

    /**
     * 当前实际生效的奔跑风格（PACE_WALK / PACE_JOG(B类) / PACE_STRIDE_RUN(A类)）。
     */
    public int getEffectiveRunStyle() {
        return this.effectiveRunStyle;
    }

    /**
     * 停步或进入攀爬/抓取时柔和衰减动量，避免瞬间跳变。
     */
    public void decayMomentumWhenIdle() {
        double prevSpeed = this.currentCruiseSpeed;
        this.currentCruiseSpeed *= 0.72D;
        if (this.currentCruiseSpeed < 0.004D) {
            this.currentCruiseSpeed = 0.0D;
        }
        float rawAccel = (float) Mth.clamp((this.currentCruiseSpeed - prevSpeed) * 10.0D, -1.2D, 1.2D);
        this.forwardAccelNorm = Mth.lerp(0.22F, this.forwardAccelNorm, rawAccel);
        this.effectiveRunBlend = Mth.lerp(0.18F, this.effectiveRunBlend, 0.0F);
        if (this.effectiveRunBlend < 0.02F) {
            this.effectiveRunBlend = 0.0F;
            this.effectiveRunStyle = GiantessDummyEntity.PACE_WALK;
        }
    }

    public void resetStuckAndGround(double groundY) {
        this.stuckTicks = 0;
        this.steepApproachTicks = 0;
        this.smoothedGroundY = groundY;
        this.currentCruiseSpeed = 0.0D;
        this.forwardAccelNorm = 0.0F;
        this.effectiveRunBlend = 0.0F;
        this.effectiveRunStyle = GiantessDummyEntity.PACE_WALK;
        this.clearMacroPath();
    }

    public void clearMacroPath() {
        this.macroWaypoints.clear();
        this.waypointIndex = 0;
        this.plannedGoalPos = null;
        this.replanCooldownTicks = 0;
    }

    public boolean stepToward(GiantessDummyEntity entity, Vec3 targetPos,
                              double stopDistance, double speedMultiplier) {
        return this.stepToward(entity, targetPos, stopDistance, speedMultiplier, false);
    }

    public boolean stepToward(GiantessDummyEntity entity, Vec3 targetPos,
                              double stopDistance, double speedMultiplier, boolean isCasualWander) {
        Vec3 pos = entity.position();
        double dxGoal = targetPos.x - pos.x;
        double dzGoal = targetPos.z - pos.z;
        double horizDist = Math.hypot(dxGoal, dzGoal);

        if (horizDist <= stopDistance) {
            this.stuckTicks = 0;
            this.decayMomentumWhenIdle();
            this.clearMacroPath();
            Vec3 cur = entity.getDeltaMovement();
            entity.setDeltaMovement(cur.x * 0.35D, Math.min(cur.y, 0.0D), cur.z * 0.35D);
            return false;
        }

        double movedHoriz = Math.hypot(pos.x - entity.xo, pos.z - entity.zo);
        if (entity.horizontalCollision && movedHoriz < 0.025D) {
            this.stuckTicks++;
            if (this.stuckTicks % 28 == 0) {
                this.avoidSign = -this.avoidSign;
                this.replanCooldownTicks = 0; // 卡滞时立刻重算宏观 A* 路径
            }
        } else {
            this.stuckTicks = Math.max(0, this.stuckTicks - 3);
        }

        float scale = entity.getGiantessScale();
        Level level = entity.level();
        double maxClimb = getMaxClimb(scale);

        // ==================== 1. 宏观粗网格 A* 全局路径规划 ====================
        if (this.replanCooldownTicks > 0) {
            this.replanCooldownTicks--;
        }
        boolean goalChanged = this.plannedGoalPos == null
                || this.plannedGoalPos.distanceToSqr(targetPos) > Math.max(16.0D, scale * scale * 0.16D);
        boolean pathExhausted = this.waypointIndex >= this.macroWaypoints.size();
        if (horizDist > Math.max(8.0D, scale * 0.45D)
                && (goalChanged || pathExhausted || this.replanCooldownTicks == 0)) {
            this.planMacroAStarPath(level, pos, targetPos, scale, maxClimb);
            this.plannedGoalPos = targetPos;
            this.replanCooldownTicks = 28;
        }

        // 推进已到达的宏观路点
        double wpReachDist = Math.max(3.5D, scale * 0.24D);
        while (this.waypointIndex < this.macroWaypoints.size()) {
            Vec3 wp = this.macroWaypoints.get(this.waypointIndex);
            if (Math.hypot(wp.x - pos.x, wp.z - pos.z) <= wpReachDist) {
                this.waypointIndex++;
            } else {
                break;
            }
        }

        Vec3 steerTarget = (this.waypointIndex < this.macroWaypoints.size())
                ? this.macroWaypoints.get(this.waypointIndex)
                : targetPos;

        // ==================== 2. 局部微调扇形避障（贴合 A* 路点平滑过弯） ====================
        double dx = steerTarget.x - pos.x;
        double dz = steerTarget.z - pos.z;
        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        this.lastDesiredYaw = desiredYaw;

        double lookAheadDist = Mth.clamp(scale * 0.36D, 2.5D, 20.0D);
        // 巨人单步可稳健跨下的落差（50x 可自然迈下 28~35 格阶梯，远低于 75 格安全免摔高度）
        double easyDrop = maxClimb * 0.90D;
        double maxStepDown = Mth.clamp(scale * 0.72D, 4.0D, 36.0D);
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        FootprintEval curEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb, 0.0D, 0.0D);
        double curGroundY = curEval.groundY();

        float bestYaw = desiredYaw;
        double bestScore = -1.0E9D;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            // 增加紧贴脚前方的近距探测点（0.16 * lookAhead），防止 20x+ 巨人的远距探测跨过 6 格宽的小村民房而直撞房墙！
            double closeX = pos.x + dir.x * (lookAheadDist * 0.16D);
            double closeZ = pos.z + dir.z * (lookAheadDist * 0.16D);
            double nearX = pos.x + dir.x * (lookAheadDist * 0.42D);
            double nearZ = pos.z + dir.z * (lookAheadDist * 0.42D);
            double midX = pos.x + dir.x * (lookAheadDist * 0.78D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.78D);

            FootprintEval closeEval = evaluateFootprint(level, closeX, closeZ, curGroundY, scale, maxClimb, dir.x, dir.z);
            FootprintEval nearEval = evaluateFootprint(level, nearX, nearZ, curGroundY, scale, maxClimb, dir.x, dir.z);
            double midY = sampleFootSurfaceY(level, midX, midZ, nearEval.groundY(), scale);

            double maxNeededClimb = Math.max(Math.max(closeEval.groundY() - curGroundY, nearEval.groundY() - curGroundY), midY - curGroundY);
            double maxDropSeen = Math.max(Math.max(curGroundY - closeEval.groundY(), curGroundY - nearEval.groundY()), curGroundY - midY);
            double waterDepth = sampleWaterDepth(level, midX, midZ, midY);

            // 检测眼前是否存在低矮立体障碍物（如村民房屋/围墙/石堆），有空地绕开时优先优雅绕行，不傻撞房脚！
            boolean lowObstacleClose = hasLowStructureObstacle(level, closeX, closeZ, curGroundY, scale);
            boolean lowObstacleNear = hasLowStructureObstacle(level, nearX, nearZ, curGroundY, scale);

            double score = 100.0D - Math.abs(offsetDeg) * 1.10D;
            if (closeEval.blocked() || !closeEval.hasRealGround()) {
                score -= 840.0D;
            }
            if (nearEval.blocked() || !nearEval.hasRealGround()) {
                score -= 720.0D;
            }
            if (lowObstacleClose) {
                score -= 220.0D;
            }
            if (lowObstacleNear) {
                score -= 140.0D;
            }
            if (maxNeededClimb > maxClimb) {
                score -= 580.0D + (maxNeededClimb - maxClimb) * 20.0D;
            } else if (maxNeededClimb > 0.0D) {
                score -= maxNeededClimb * 1.65D;
            }
            if (maxDropSeen > maxStepDown) {
                score -= 540.0D + (maxDropSeen - maxStepDown) * 18.0D;
            } else if (maxDropSeen > easyDrop) {
                // 略深但完全可安全跨下的台阶：只做轻中度扣分（有缓坡则自动选缓坡，没缓坡就果断迈下不卡死！）
                score -= (maxDropSeen - easyDrop) * 2.8D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 420.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }
            if (this.stuckTicks >= 6 && offsetDeg * this.avoidSign > 0.0F) {
                score += 42.0D;
            }

            if (score > bestScore) {
                bestScore = score;
                bestYaw = candYaw;
            }
        }
        // 卡滞应急切线脱困：若前方已被矮房/障碍挡住 >= 10 tick 仍走不动，果断大角度侧绕脱困，绝不原地卡脚发呆！
        if (this.stuckTicks >= 10 && Math.abs(Mth.wrapDegrees(bestYaw - desiredYaw)) < 48.0F) {
            bestYaw = Mth.wrapDegrees(desiredYaw + this.avoidSign * 78.0F);
        }

        // ==================== 2.5 检测前方是否为“必须攀岩的高陡山壁/斜坡” ====================
        Vec3 directDir = Vec3.directionFromRotation(0.0F, desiredYaw);
        double probeDistNear = Mth.clamp(scale * 0.28D, 1.8D, 13.0D);
        double probeDistFar = Mth.clamp(scale * 0.50D, 3.0D, 23.0D);
        double directNearY = sampleHighSlopeSurfaceY(level, pos.x + directDir.x * probeDistNear, pos.z + directDir.z * probeDistNear, pos.y, scale);
        double directFarY = sampleHighSlopeSurfaceY(level, pos.x + directDir.x * probeDistFar, pos.z + directDir.z * probeDistFar, pos.y, scale);
        double directPeakLift = Math.max(directNearY - pos.y, directFarY - pos.y);
        boolean goalIsHigher = targetPos.y > pos.y + Math.max(3.0D, maxClimb * 0.72D);
        boolean steepCliffAhead = directPeakLift >= Math.max(maxClimb * 0.90D, scale * 0.38D);
        if (goalIsHigher && steepCliffAhead) {
            this.steepApproachTicks++;
        } else {
            this.steepApproachTicks = Math.max(0, this.steepApproachTicks - 2);
        }

        // 将期望航向交由实体的「转髋迈步 + 体型惯性转身系统」沉稳转动
        if (!this.yawInitialized) {
            this.targetMoveYaw = entity.yBodyRot;
            this.yawInitialized = true;
        }
        // 当明确面向陡崖且终点在高处准备起攀时，优先正对山崖方便双手抓稳攀岩
        this.targetMoveYaw = (goalIsHigher && steepCliffAhead && this.steepApproachTicks >= 6) ? desiredYaw : bestYaw;
        entity.setDesiredMoveBodyYaw(this.targetMoveYaw);

        // ==================== 3. 双模式奔跑策略评估（日常自动 B 类直立跑 / 指令专属 A 类压迫大步跑） ====================
        double waterDepthNow = sampleWaterDepth(level, pos.x, pos.z, curGroundY);
        float absSlope = Math.abs(this.smoothedForwardSlope);
        double remDist = Math.max(0.0D, horizDist - stopDistance);

        int requestedPace = entity.getActiveCommandPaceMode();
        boolean terrainAllowsRun = absSlope < 0.30F
                && waterDepthNow < Math.max(1.8D, scale * 0.38D)
                && !(goalIsHigher && steepCliffAhead)
                && this.stuckTicks < 8;

        int desiredRunStyle = GiantessDummyEntity.PACE_WALK;
        if (terrainAllowsRun) {
            if (requestedPace == GiantessDummyEntity.PACE_STRIDE_RUN) {
                // 指令专属 A 类：压迫感大步跑（远程迁徙/奔袭）
                if (remDist > Math.max(2.5D, scale * 0.45D)) {
                    desiredRunStyle = GiantessDummyEntity.PACE_STRIDE_RUN;
                }
            } else if (requestedPace == GiantessDummyEntity.PACE_JOG) {
                // 手动指定 B 类：日常轻快直立跑
                if (remDist > Math.max(2.0D, scale * 0.35D)) {
                    desiredRunStyle = GiantessDummyEntity.PACE_JOG;
                }
            } else if (requestedPace == GiantessDummyEntity.PACE_AUTO) {
                // 默认智能日常：中远距离自动触发 B 类轻快直立跑，绝不自动触发 A 类压迫大步跑！
                double autoJogStartDist = isCasualWander
                        ? Math.max(18.0D, scale * 2.5D)
                        : Math.max(8.5D, scale * 1.15D);
                double autoJogKeepDist = Math.max(4.5D, scale * 0.60D);
                boolean alreadyJogging = this.effectiveRunBlend > 0.35F;
                if ((!isCasualWander || entity.isWanderJogging())
                        && remDist > (alreadyJogging ? autoJogKeepDist : autoJogStartDist)) {
                    desiredRunStyle = GiantessDummyEntity.PACE_JOG;
                }
            }
        }

        // 平滑切换奔跑权重与风格，杜绝急起急停与姿态跳变
        float targetRunBlend = desiredRunStyle == GiantessDummyEntity.PACE_WALK ? 0.0F : 1.0F;
        if (desiredRunStyle != GiantessDummyEntity.PACE_WALK) {
            this.effectiveRunStyle = desiredRunStyle;
        }
        float blendRate = targetRunBlend > this.effectiveRunBlend ? 0.10F : 0.16F;
        this.effectiveRunBlend = Mth.lerp(blendRate, this.effectiveRunBlend, targetRunBlend);
        if (this.effectiveRunBlend < 0.02F) {
            this.effectiveRunBlend = 0.0F;
            this.effectiveRunStyle = GiantessDummyEntity.PACE_WALK;
        }

        // 体型越大保持合理厚重节拍：B 类约 1.65x 轻快直立跑，A 类约 2.25x 压迫感大步奔袭
        double walkBaseSpeed = 0.095D * Math.pow(scale, 0.60D) * speedMultiplier;
        walkBaseSpeed = Mth.clamp(walkBaseSpeed, 0.11D, 1.25D);
        double styleSpeedMul = this.effectiveRunStyle == GiantessDummyEntity.PACE_STRIDE_RUN
                ? 2.25D
                : (this.effectiveRunStyle == GiantessDummyEntity.PACE_JOG ? 1.65D : 1.0D);
        double targetSpeed = walkBaseSpeed * Mth.lerp((double) this.effectiveRunBlend, 1.0D, styleSpeedMul);
        targetSpeed = Mth.clamp(targetSpeed, 0.11D, 2.75D);

        // 仅在“领路脚正在空中转髋、尚未踩实”的极短瞬间暂缓前冲；
        // 一旦领路脚踩实，立刻放行前进速度，让身体顺势带转并让另一条腿在空中自然跨出第一步！
        float yawAlignErr = Math.abs(Mth.wrapDegrees(this.targetMoveYaw - entity.yBodyRot));
        double turnSlowFactor;
        if (entity.isHoldingForPivotStep()) {
            turnSlowFactor = 0.03D;
        } else {
            turnSlowFactor = Mth.clamp(1.0D - (yawAlignErr - 45.0D) / 140.0D, 0.58D, 1.0D);
        }
        targetSpeed *= turnSlowFactor;

        double slowZone = Math.max(3.5D, scale * (this.effectiveRunBlend > 0.3F ? 0.58D : 0.35D));
        if (remDist < slowZone) {
            double factor = Mth.clamp(remDist / slowZone, 0.25D, 1.0D);
            targetSpeed *= factor;
        }

        // 真实动量加减速斜坡（起跑约 0.8~1.2 秒平滑加速，前 1 秒自然产生正向加速度驱动躯干前倾，
        // 达到巡航速度后加速度归零 -> 腰背立刻自然挺直！）
        double prevCruise = this.currentCruiseSpeed;
        float sizeT = Mth.clamp((scale - 6.0F) / 48.0F, 0.0F, 1.0F);
        double accelRate = targetSpeed > this.currentCruiseSpeed
                ? Mth.lerp(sizeT, 0.125D, 0.082D)   // 起跑加速：约 16~24 tick 稳步加速到位
                : Mth.lerp(sizeT, 0.22D, 0.16D);    // 刹车减速：干净利落制动
        if (entity.isHoldingForPivotStep()) {
            accelRate = 0.32D;
        }
        this.currentCruiseSpeed = Mth.lerp(accelRate, this.currentCruiseSpeed, targetSpeed);

        // 归一化前向加速度（约 [-1.2, +1.2]，与体型无关，便于步态重心俯仰稳定响应）
        double normRef = Math.max(0.12D, walkBaseSpeed);
        float rawAccel = (float) Mth.clamp(((this.currentCruiseSpeed - prevCruise) / normRef) * 14.0D, -1.25D, 1.25D);
        this.forwardAccelNorm = Mth.lerp(0.24F, this.forwardAccelNorm, rawAccel);

        // 领路脚踩实后直接沿目标航向推进（结合当前身体朝向），让带转与跨步一气呵成
        float moveYaw = Mth.rotLerp(0.62F, entity.yBodyRot, this.targetMoveYaw);
        Vec3 moveDir = Vec3.directionFromRotation(0.0F, moveYaw);
        double vx = moveDir.x * this.currentCruiseSpeed;
        double vz = moveDir.z * this.currentCruiseSpeed;

        double curVy = Math.min(entity.getDeltaMovement().y, 0.0D);
        entity.setDeltaMovement(vx, curVy, vz);
        return true;
    }

    /**
     * 宏观粗网格 A* 寻路器：在 2D 粗网格上规划跨山绕崖、优先平缓山脊阶梯的全局路径。
     */
    private void planMacroAStarPath(Level level, Vec3 startPos, Vec3 goalPos, float scale, double maxClimb) {
        this.macroWaypoints.clear();
        this.waypointIndex = 0;

        double cellSize = Mth.clamp(Math.round(scale * 0.26F), 2.0D, 12.0D);
        double maxStepDown = Mth.clamp(scale * 0.72D, 4.0D, 36.0D);
        double easyDrop = maxClimb * 0.85D;
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        int goalGx = Mth.clamp((int) Math.round((goalPos.x - startPos.x) / cellSize), -26, 26);
        int goalGz = Mth.clamp((int) Math.round((goalPos.z - startPos.z) / cellSize), -26, 26);
        if (goalGx == 0 && goalGz == 0) {
            return;
        }

        final class Node {
            final int gx, gz;
            final double groundY;
            final double gCost;
            final double fCost;
            @Nullable
            final Node parent;

            Node(int gx, int gz, double groundY, double gCost, double fCost, @Nullable Node parent) {
                this.gx = gx;
                this.gz = gz;
                this.groundY = groundY;
                this.gCost = gCost;
                this.fCost = fCost;
                this.parent = parent;
            }
        }

        final class CellInfo {
            final double groundY;
            final double waterDepth;
            final boolean blocked;
            final boolean hasLowStructure;

            CellInfo(double groundY, double waterDepth, boolean blocked, boolean hasLowStructure) {
                this.groundY = groundY;
                this.waterDepth = waterDepth;
                this.blocked = blocked;
                this.hasLowStructure = hasLowStructure;
            }
        }

        Map<Long, CellInfo> cellCache = new HashMap<>(256);
        Map<Long, Double> bestG = new HashMap<>(256);
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));

        long startKey = packCell(0, 0);
        double startH = Math.hypot(goalGx, goalGz);
        Node startNode = new Node(0, 0, startPos.y, 0.0D, startH, null);
        open.add(startNode);
        bestG.put(startKey, 0.0D);

        Node bestClosestNode = startNode;
        double bestClosestDist = startH;
        int expanded = 0;
        final int maxExpanded = 180;

        while (!open.isEmpty() && expanded < maxExpanded) {
            Node cur = open.poll();
            long curKey = packCell(cur.gx, cur.gz);
            Double knownG = bestG.get(curKey);
            if (knownG != null && cur.gCost > knownG + 1.0E-4D) {
                continue;
            }
            expanded++;

            double distToGoal = Math.hypot(goalGx - cur.gx, goalGz - cur.gz);
            if (distToGoal < bestClosestDist) {
                bestClosestDist = distToGoal;
                bestClosestNode = cur;
            }
            if (distToGoal <= 1.25D) {
                bestClosestNode = cur;
                break;
            }

            for (int[] d : ASTAR_DIRS) {
                int ngx = cur.gx + d[0];
                int ngz = cur.gz + d[1];
                if (Math.abs(ngx) > 28 || Math.abs(ngz) > 28) {
                    continue;
                }
                long nKey = packCell(ngx, ngz);
                CellInfo info = cellCache.get(nKey);
                if (info == null) {
                    double wx = startPos.x + ngx * cellSize;
                    double wz = startPos.z + ngz * cellSize;
                    double gy = sampleHighSlopeSurfaceY(level, wx, wz, cur.groundY, scale);
                    double wd = sampleWaterDepth(level, wx, wz, gy);
                    // 仅对“平走高度段”判定山体躯干阻挡；并检测低矮立体建筑（如村民房屋）给 A* 施加绕行偏好！
                    boolean isClimbSlope = (gy - cur.groundY) > maxClimb * 0.85D;
                    boolean wallHit = !isClimbSlope
                            && hasTorsoMountainCollision(level, wx, wz, gy, scale, d[0], d[1]).blocked;
                    boolean lowStruct = !isClimbSlope
                            && hasLowStructureObstacle(level, wx, wz, cur.groundY, scale);
                    info = new CellInfo(gy, wd, wallHit, lowStruct);
                    cellCache.put(nKey, info);
                }
                if (info.blocked || info.waterDepth > maxWadeDepth) {
                    continue;
                }

                double climb = info.groundY - cur.groundY;
                double drop = cur.groundY - info.groundY;
                // 允许 A* 在目标位于高山顶时规划“攀岩陡坡边”（上限 scale * 1.20/格），优先走缓坡，无缓坡则果断贴近崖底起攀！
                double maxRockClimbPerCell = Math.max(maxClimb * 2.2D, scale * 1.20D);
                if (climb > maxRockClimbPerCell || drop > maxStepDown) {
                    continue;
                }

                double stepDist = (d[0] != 0 && d[1] != 0) ? 1.414D : 1.0D;
                double terrainPenalty = 0.0D;
                if (info.hasLowStructure) {
                    // 村民房屋/低矮建筑绕行代价：平原上有空地时 A* 提前优雅绕开，彻底避免走近房前卡脚！
                    terrainPenalty += 6.5D;
                }
                if (climb > maxClimb) {
                    // 陡坡攀岩代价高于普通平路：有好走的山脊缓坡优先绕走，真要上山顶则直接引路至岩壁起攀！
                    terrainPenalty += 4.2D + ((climb - maxClimb) / Math.max(1.0D, scale * 0.4D)) * 3.2D;
                } else if (climb > 0.0D) {
                    terrainPenalty += (climb / Math.max(1.0D, maxClimb)) * 1.1D;
                }
                if (drop > easyDrop) {
                    // 高于舒适步深的跨下台阶增加偏好代价：若有平缓绕路（如山脊阶梯）会自动选绕路，否则果断跨下！
                    terrainPenalty += ((drop - easyDrop) / Math.max(1.0D, maxStepDown - easyDrop)) * 2.2D;
                } else if (drop > 0.0D) {
                    terrainPenalty += (drop / Math.max(1.0D, maxClimb)) * 0.35D;
                }
                if (info.waterDepth > 2.0D) {
                    terrainPenalty += 0.35D;
                }

                double nextG = cur.gCost + stepDist + terrainPenalty;
                Double prevG = bestG.get(nKey);
                if (prevG == null || nextG < prevG - 1.0E-4D) {
                    bestG.put(nKey, nextG);
                    double h = Math.hypot(goalGx - ngx, goalGz - ngz) * 1.05D;
                    open.add(new Node(ngx, ngz, info.groundY, nextG, nextG + h, cur));
                }
            }
        }

        // 回溯生成平滑粗路径点（跳过起点本身，末尾补上真实目标点）
        List<Vec3> raw = new ArrayList<>();
        Node n = bestClosestNode;
        while (n != null && n.parent != null) {
            raw.add(new Vec3(startPos.x + n.gx * cellSize, n.groundY, startPos.z + n.gz * cellSize));
            n = n.parent;
        }
        Collections.reverse(raw);

        // 简化共线路点，使行走路线干净流畅
        for (int i = 0; i < raw.size(); i++) {
            if (i == 0 || i == raw.size() - 1 || i % 2 == 1) {
                this.macroWaypoints.add(raw.get(i));
            }
        }
        this.macroWaypoints.add(goalPos);
    }

    private static long packCell(int gx, int gz) {
        return (((long) gx) << 32) ^ (gz & 0xFFFFFFFFL);
    }

    public void moveGiantOverTerrain(GiantessDummyEntity entity) {
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        double maxClimb = getMaxClimb(scale);

        Vec3 pos = entity.position();
        Vec3 motion = entity.getDeltaMovement();
        double vx = motion.x;
        double vz = motion.z;
        double vy = Math.min(motion.y, 0.0D);

        double nextX = pos.x;
        double nextZ = pos.z;
        boolean collidedHoriz = false;

        // 仅在实体确实有水平行进意图时才施加山壁侧向滑离斥力，绝不在原地站立时把巨人往山坡下滑推导致不停倒脚！
        boolean tryingToMoveHoriz = Math.hypot(vx, vz) > 0.025D;
        FootprintEval curEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb, vx, vz);
        if (tryingToMoveHoriz && (Math.abs(curEval.wallPushX()) > 1.0E-3D || Math.abs(curEval.wallPushZ()) > 1.0E-3D)) {
            double pushMag = Mth.clamp(scale * 0.012D, 0.06D, 0.35D);
            vx += curEval.wallPushX() * pushMag;
            vz += curEval.wallPushZ() * pushMag;
        }

        FootprintEval targetEval;
        if (Math.abs(vx) > 1.0E-4D || Math.abs(vz) > 1.0E-4D) {
            FootprintEval fullEval = evaluateFootprint(level, pos.x + vx, pos.z + vz, pos.y, scale, maxClimb, vx, vz);
            if (!fullEval.blocked()) {
                nextX = pos.x + vx;
                nextZ = pos.z + vz;
                targetEval = fullEval;
            } else {
                collidedHoriz = true;
                FootprintEval xEval = Math.abs(vx) > 1.0E-4D
                        ? evaluateFootprint(level, pos.x + vx, pos.z, pos.y, scale, maxClimb, vx, 0.0D) : null;
                FootprintEval zEval = Math.abs(vz) > 1.0E-4D
                        ? evaluateFootprint(level, pos.x, pos.z + vz, pos.y, scale, maxClimb, 0.0D, vz) : null;

                if (xEval != null && !xEval.blocked() && (zEval == null || zEval.blocked() || Math.abs(vx) >= Math.abs(vz))) {
                    nextX = pos.x + vx;
                    targetEval = xEval;
                } else if (zEval != null && !zEval.blocked()) {
                    nextZ = pos.z + vz;
                    targetEval = zEval;
                } else {
                    targetEval = curEval;
                }
            }
        } else {
            targetEval = curEval;
        }

        // 计算行进方向真实地形坡度
        Vec3 heading = Vec3.directionFromRotation(0.0F, entity.yBodyRot);
        double slopeSpan = Mth.clamp(scale * 0.30D, 1.5D, 14.0D);
        double aheadY = sampleFootSurfaceY(level, nextX + heading.x * slopeSpan, nextZ + heading.z * slopeSpan, pos.y, scale);
        double behindY = sampleFootSurfaceY(level, nextX - heading.x * slopeSpan, nextZ - heading.z * slopeSpan, pos.y, scale);
        float rawSlope = (float) Mth.clamp((aheadY - behindY) / (slopeSpan * 2.0D), -1.0D, 1.0D);
        this.smoothedForwardSlope = Mth.lerp(0.12F, this.smoothedForwardSlope, rawSlope);

        double rawGroundY = targetEval.groundY();
        if (Double.isNaN(this.smoothedGroundY) || !targetEval.hasRealGround()
                || Math.abs(rawGroundY - this.smoothedGroundY) > maxClimb * 1.2D) {
            this.smoothedGroundY = rawGroundY;
        } else if (rawGroundY < pos.y - 1.5D) {
            this.smoothedGroundY = rawGroundY;
        } else {
            double alpha = rawGroundY >= this.smoothedGroundY ? 0.22D : 0.32D;
            this.smoothedGroundY = Mth.lerp(alpha, this.smoothedGroundY, rawGroundY);
        }

        double desiredY = this.smoothedGroundY;
        double heightDiff = desiredY - pos.y;
        double nextY = pos.y;
        boolean onGround;

        if (!targetEval.hasRealGround() || heightDiff < -0.06D) {
            double maxDropPerTick = Mth.clamp(scale * 0.03D + 0.35D, 0.45D, 1.65D);
            vy = Math.max(vy - 0.08D, -maxDropPerTick);
            nextY = pos.y + vy;
            if (targetEval.hasRealGround() && nextY <= desiredY) {
                nextY = desiredY;
                vy = 0.0D;
                onGround = true;
            } else {
                onGround = false;
            }
        } else if (heightDiff > 0.015D && heightDiff <= maxClimb) {
            double maxLiftPerTick = Mth.clamp(scale * 0.012D + 0.12D, 0.16D, 0.48D);
            nextY = pos.y + Math.min(heightDiff, maxLiftPerTick);
            vy = 0.0D;
            onGround = true;
        } else {
            nextY = desiredY;
            vy = 0.0D;
            onGround = true;
        }

        double dy = nextY - pos.y;
        if (!onGround && dy < 0.0D) {
            entity.fallDistance += (float) (-dy);
        }

        entity.setPos(nextX, nextY, nextZ);
        entity.horizontalCollision = collidedHoriz;
        entity.verticalCollision = onGround;
        entity.verticalCollisionBelow = onGround;
        entity.setOnGround(onGround);

        if (onGround && entity.fallDistance > 0.0F) {
            if (!level.isClientSide && entity.fallDistance > 3.0F) {
                entity.causeFallDamage(entity.fallDistance, 1.0F, level.damageSources().fall());
            }
            entity.fallDistance = 0.0F;
        }

        double actualVx = nextX - pos.x;
        double actualVz = nextZ - pos.z;
        entity.setDeltaMovement(actualVx * 0.55D, vy, actualVz * 0.55D);
        entity.calculateEntityAnimation(false);
    }

    @Nullable
    public static MantlePlan findMantleLedge(GiantessDummyEntity entity, float preferredYaw, boolean manualTrigger) {
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();

        if (!entity.onGround() && entity.getDeltaMovement().y < -0.15D) {
            return null;
        }

        double maxClimb = getMaxClimb(scale);
        double minRimLift = manualTrigger
                ? Math.max(3.0D, scale * 0.28D)
                : Math.max(maxClimb * 0.95D, scale * 0.44D);
        double maxRimLift = Math.max(minRimLift + 2.0D, scale * 1.42D);

        double handLateral = Mth.clamp(scale * 0.26D, 0.8D, 12.5D);
        double[] scanRadii = {
                Mth.clamp(scale * 0.22D, 1.6D, 11.0D),
                Mth.clamp(scale * 0.34D, 2.5D, 17.0D),
                Mth.clamp(scale * 0.44D, 3.2D, 22.0D)
        };

        MantlePlan bestPlan = null;
        double bestScore = -1.0E9D;

        for (float offsetDeg : MANTLE_SCAN_ANGLES_DEG) {
            float candYaw = preferredYaw + offsetDeg;
            Vec3 forward = Vec3.directionFromRotation(0.0F, candYaw);
            Vec3 leftDir = new Vec3(forward.z, 0.0D, -forward.x);

            for (double dist : scanRadii) {
                double edgeX = pos.x + forward.x * dist;
                double edgeZ = pos.z + forward.z * dist;

                double rimY = sampleHighRimY(level, edgeX, edgeZ, pos.y, scale, maxRimLift);
                if (Double.isNaN(rimY)) {
                    continue;
                }
                double lift = rimY - pos.y;
                if (lift < minRimLift || lift > maxRimLift) {
                    continue;
                }

                double lhX = edgeX + leftDir.x * handLateral;
                double lhZ = edgeZ + leftDir.z * handLateral;
                double rhX = edgeX - leftDir.x * handLateral;
                double rhZ = edgeZ - leftDir.z * handLateral;

                double lhY = sampleHighRimY(level, lhX, lhZ, rimY - 2.0D, scale, maxRimLift);
                double rhY = sampleHighRimY(level, rhX, rhZ, rimY - 2.0D, scale, maxRimLift);
                double maxHandDelta = Math.max(2.0D, scale * 0.14D);
                if (Double.isNaN(lhY) || Double.isNaN(rhY)
                        || Math.abs(lhY - rimY) > maxHandDelta
                        || Math.abs(rhY - rimY) > maxHandDelta) {
                    continue;
                }

                double standDist = dist + Mth.clamp(scale * 0.24D, 1.8D, 11.0D);
                double standX = pos.x + forward.x * standDist;
                double standZ = pos.z + forward.z * standDist;
                FootprintEval standEval = evaluateFootprint(level, standX, standZ, rimY, scale, maxClimb, forward.x, forward.z);
                if (standEval.blocked() || !standEval.hasRealGround()) {
                    continue;
                }
                if (Math.abs(standEval.groundY() - rimY) > Math.max(3.0D, scale * 0.20D)) {
                    continue;
                }

                double score = 100.0D - Math.abs(offsetDeg) * 0.45D - dist * 1.1D - lift * 0.25D;
                if (score > bestScore) {
                    bestScore = score;
                    double targetY = Math.max(rimY, standEval.groundY());
                    bestPlan = new MantlePlan(
                            candYaw,
                            new Vec3(lhX, lhY + 0.10D, lhZ),
                            new Vec3(rhX, rhY + 0.10D, rhZ),
                            new Vec3(standX, targetY, standZ),
                            targetY
                    );
                }
            }
        }
        return bestPlan;
    }

    private static double sampleHighRimY(Level level, double x, double z,
                                         double refY, float scale, double maxLift) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int startY = Mth.clamp(Mth.floor(refY + 0.5D), minY, maxY);
        int upperLimit = Math.min(maxY, Mth.floor(refY + maxLift) + 2);
        int requiredAir = scale >= 8.0F ? 5 : 2;

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, startY, bz);
        int y = startY;
        while (y <= upperLimit) {
            pos.set(bx, y, bz);
            if (!isSolidTerrain(level, pos, scale) && y > minY) {
                pos.set(bx, y - 1, bz);
                if (isSolidTerrain(level, pos, scale)) {
                    boolean openTop = true;
                    for (int k = 1; k < requiredAir && (y + k) <= maxY; k++) {
                        pos.set(bx, y + k, bz);
                        if (isSolidTerrain(level, pos, scale)) {
                            y = y + k;
                            openTop = false;
                            break;
                        }
                    }
                    if (openTop) {
                        pos.set(bx, y - 1, bz);
                        VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
                        return (y - 1) + (shape.isEmpty() ? 1.0D : shape.max(Direction.Axis.Y));
                    }
                }
            }
            y++;
        }
        return Double.NaN;
    }

    public static FootprintEval evaluateFootprint(Level level, double cx, double cz,
                                                  double refY, float scale, double maxClimb) {
        return evaluateFootprint(level, cx, cz, refY, scale, maxClimb, 0.0D, 0.0D);
    }

    /**
     * 方向性 5x5 脚印桥接 + 方向性腰/胸/肩防穿山体检测：
     * - 仅当山体岩壁位于当前移动前半球时判定阻挡，绝不把巨人“粘死”在身后或侧后的山坡上；
     * - 同时输出温和斥力向量 (wallPushX, wallPushZ)，让躯干擦近山崖时自然向外滑离不穿模。
     */
    public static FootprintEval evaluateFootprint(Level level, double cx, double cz,
                                                  double refY, float scale, double maxClimb,
                                                  double moveDirX, double moveDirZ) {
        double stanceHalfW = Mth.clamp(scale * 0.18D, 0.45D, 8.5D);
        double centerRawY = sampleSolidGroundYOrNaN(level, cx, cz, refY, scale);
        double centerY = Double.isNaN(centerRawY) ? level.getMinBuildHeight() : centerRawY;

        double dirLen = Math.hypot(moveDirX, moveDirZ);
        double ndx = dirLen > 1.0E-4D ? moveDirX / dirLen : 0.0D;
        double ndz = dirLen > 1.0E-4D ? moveDirZ / dirLen : 0.0D;

        double[] heights = new double[25];
        int validCount = 0;
        int forwardBlockedCount = 0;
        int overhangCheckH = Mth.clamp(Mth.ceil(scale * 0.65F), 2, 20);

        for (int ix = -2; ix <= 2; ix++) {
            double offX = (ix * 0.5D) * stanceHalfW;
            double sx = cx + offX;
            for (int iz = -2; iz <= 2; iz++) {
                double offZ = (iz * 0.5D) * stanceHalfW;
                double sz = cz + offZ;
                double colY = sampleSolidGroundYOrNaN(level, sx, sz, refY, scale);
                if (Double.isNaN(colY)) {
                    continue;
                }
                boolean colBlocked = (colY - refY) > maxClimb
                        || hasSolidOverhangWall(level, Mth.floor(sx), Mth.floor(sz), colY, overhangCheckH, scale);
                if (colBlocked) {
                    // 若存在移动方向，只统计移动前半球或正中心的高墙（绝不因为背后有山而卡死无法离开！）
                    double dot = (dirLen > 1.0E-4D) ? (offX * ndx + offZ * ndz) : 1.0D;
                    if (dot >= -stanceHalfW * 0.20D) {
                        forwardBlockedCount++;
                    }
                } else {
                    heights[validCount++] = colY;
                }
            }
        }

        boolean hasRealGround = validCount > 0;
        double groundY = centerY;
        if (validCount > 0) {
            Arrays.sort(heights, 0, validCount);
            int idx = Mth.clamp((int) Math.floor((validCount - 1) * 0.78D), 0, validCount - 1);
            groundY = heights[idx];
        }

        TorsoWallResult torsoRes = hasTorsoMountainCollision(
                level, cx, cz, Math.max(refY, groundY), scale, ndx, ndz);
        boolean blocked = forwardBlockedCount >= 3 || torsoRes.blocked;

        return new FootprintEval(blocked, groundY, centerY, hasRealGround, torsoRes.pushX, torsoRes.pushZ);
    }

    private record TorsoWallResult(boolean blocked, double pushX, double pushZ) {
    }

    /**
     * 方向性躯干/肩部外轮廓碰撞与斥力计算：
     * - 仅当山体岩壁位于移动前半球（dot > 0.15）时阻挡前进，允许巨人自由远离山壁；
     * - 对任意方位碰到的山岩累加反向斥力 (pushX, pushZ)，防止胸肩穿入山体。
     */
    private static TorsoWallResult hasTorsoMountainCollision(Level level, double cx, double cz,
                                                             double baseGroundY, float scale,
                                                             double moveNormX, double moveNormZ) {
        double bodyRadius = Mth.clamp(scale * 0.29D, 0.50D, 14.5D);
        double[] heightFractions = {0.68D, 1.12D, 1.50D};
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        boolean hasMoveDir = (moveNormX * moveNormX + moveNormZ * moveNormZ) > 0.01D;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        double pushX = 0.0D;
        double pushZ = 0.0D;
        boolean blocked = false;

        for (double frac : heightFractions) {
            int checkY = Mth.clamp(Mth.floor(baseGroundY + scale * frac), minY, maxY);
            int forwardHits = 0;
            for (double[] dir : TORSO_RING_DIRS) {
                int bx = Mth.floor(cx + dir[0] * bodyRadius);
                int bz = Mth.floor(cz + dir[1] * bodyRadius);
                pos.set(bx, checkY, bz);
                if (isSolidTerrain(level, pos, scale)) {
                    pos.set(bx, Math.min(maxY, checkY + 1), bz);
                    boolean thick = isSolidTerrain(level, pos, scale);
                    if (!thick && checkY > minY) {
                        pos.set(bx, checkY - 1, bz);
                        thick = isSolidTerrain(level, pos, scale);
                    }
                    if (thick) {
                        pushX -= dir[0];
                        pushZ -= dir[1];
                        double dot = hasMoveDir ? (dir[0] * moveNormX + dir[1] * moveNormZ) : 1.0D;
                        if (dot > 0.15D) {
                            forwardHits++;
                        }
                    }
                }
            }
            if (forwardHits >= 2 || (forwardHits >= 1 && scale < 5.0F)) {
                blocked = true;
            }
        }

        double pushLen = Math.hypot(pushX, pushZ);
        if (pushLen > 1.0E-3D) {
            pushX /= pushLen;
            pushZ /= pushLen;
        }
        return new TorsoWallResult(blocked, pushX, pushZ);
    }

    public static double sampleFootSurfaceY(Level level, double x, double z, double refY, float scale) {
        double padR = Mth.clamp(scale * 0.095D, 0.0D, 4.5D);
        if (padR < 0.45D) {
            return sampleSolidGroundY(level, x, z, refY, scale);
        }
        double maxClimb = getMaxClimb(scale);
        double[] pts = new double[5];
        pts[0] = sampleSolidGroundYOrNaN(level, x, z, refY, scale);
        pts[1] = sampleSolidGroundYOrNaN(level, x + padR, z + padR, refY, scale);
        pts[2] = sampleSolidGroundYOrNaN(level, x + padR, z - padR, refY, scale);
        pts[3] = sampleSolidGroundYOrNaN(level, x - padR, z + padR, refY, scale);
        pts[4] = sampleSolidGroundYOrNaN(level, x - padR, z - padR, refY, scale);

        double[] climbable = new double[5];
        int count = 0;
        for (double py : pts) {
            if (!Double.isNaN(py) && py - refY <= maxClimb) {
                climbable[count++] = py;
            }
        }
        if (count == 0) {
            double lowest = Double.MAX_VALUE;
            for (double py : pts) {
                if (!Double.isNaN(py) && py < lowest) {
                    lowest = py;
                }
            }
            return lowest < Double.MAX_VALUE ? lowest : level.getMinBuildHeight();
        }
        Arrays.sort(climbable, 0, count);
        int idx = count >= 2 ? count - 2 : 0;
        return climbable[idx];
    }

    /**
     * 检测脚下及小腿高度区间是否存在低矮立体建筑/障碍（如村民房屋、木屋墙檐、栅栏房柱），
     * 供宏观 A* 与局部扇形避障提前绕开，避免 20x+ 巨娘走近房屋后卡脚或踩穿屋檐。
     */
    private static boolean hasLowStructureObstacle(Level level, double cx, double cz, double refY, float scale) {
        double probeR = Mth.clamp(scale * 0.22D, 1.0D, 9.0D);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int yLow = Mth.clamp(Mth.floor(refY + Math.max(1.5D, scale * 0.10D)), minY, maxY);
        int yMid = Mth.clamp(Mth.floor(refY + Math.max(3.0D, scale * 0.24D)), minY, maxY);
        int yHigh = Mth.clamp(Mth.floor(refY + Math.max(4.5D, scale * 0.38D)), minY, maxY);

        double[][] pts = {
                {0.0D, 0.0D}, {probeR, 0.0D}, {-probeR, 0.0D}, {0.0D, probeR}, {0.0D, -probeR}
        };
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int hits = 0;
        for (double[] p : pts) {
            int bx = Mth.floor(cx + p[0]);
            int bz = Mth.floor(cz + p[1]);
            pos.set(bx, yLow, bz);
            boolean h1 = isSolidTerrain(level, pos, scale);
            pos.set(bx, yMid, bz);
            boolean h2 = isSolidTerrain(level, pos, scale);
            pos.set(bx, yHigh, bz);
            boolean h3 = isSolidTerrain(level, pos, scale);
            if (h1 || h2 || h3) {
                hits++;
                if (hits >= 2) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasSolidOverhangWall(Level level, int bx, int bz,
                                                double groundY, int checkHeight, float scale) {
        // 真正的“过顶山洞/绝壁阻挡”要求上方实体高度超过巨人可跨步上限（maxClimb）且上方无开阔屋顶！
        // 避免把 20x 巨娘脚边 5~7 格高的空心村民小房误判成不可通行的 20 格悬崖导致彻底锁死！
        double maxClimb = getMaxClimb(scale);
        int climbCapY = Math.min(level.getMaxBuildHeight() - 1, Mth.floor(groundY + maxClimb));
        int startY = Mth.floor(groundY) + 1;
        int endY = Math.min(level.getMaxBuildHeight() - 1, startY + checkHeight);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int consecutiveSolid = 0;

        for (int y = startY; y <= endY; y++) {
            pos.set(bx, y, bz);
            BlockState state = level.getBlockState(pos);
            if (!isPassableForGiant(state, scale) && !state.getCollisionShape(level, pos).isEmpty()) {
                consecutiveSolid++;
                if (consecutiveSolid >= 3 && y > climbCapY) {
                    return true;
                }
            } else {
                consecutiveSolid = 0;
            }
        }
        return false;
    }

    public static double getMaxClimb(float scale) {
        return Mth.clamp(scale * 0.46D, 2.0D, 24.0D);
    }

    /**
     * 攀岩/高山 A* 专用的高程采样：能穿透高于普通跨步极限的山体坡面，准确读出高处山腰/山顶表面高度。
     */
    public static double sampleHighSlopeSurfaceY(Level level, double x, double z, double refY, float scale) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int searchUp = Mth.clamp(Mth.ceil(scale * 1.45F) + 8, 12, 88);
        int baseY = Mth.clamp(Mth.floor(refY + 0.05D), minY, maxY);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, baseY, bz);

        if (isSolidTerrain(level, pos, scale)) {
            int upperLimit = Math.min(maxY, baseY + searchUp);
            int requiredAir = scale >= 6.0F ? 3 : 2;
            int y = baseY;
            while (y <= upperLimit) {
                pos.set(bx, y, bz);
                if (!isSolidTerrain(level, pos, scale)) {
                    boolean openTop = true;
                    for (int k = 1; k < requiredAir && (y + k) <= maxY; k++) {
                        pos.set(bx, y + k, bz);
                        if (isSolidTerrain(level, pos, scale)) {
                            y = y + k;
                            openTop = false;
                            break;
                        }
                    }
                    if (openTop) {
                        pos.set(bx, y - 1, bz);
                        VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
                        return (y - 1) + (shape.isEmpty() ? 1.0D : shape.max(Direction.Axis.Y));
                    }
                }
                y++;
            }
            return baseY + searchUp + 1.0D;
        }
        return sampleFootSurfaceY(level, x, z, refY, scale);
    }

    public static double sampleSolidGroundY(Level level, double x, double z, double refY, float scale) {
        double res = sampleSolidGroundYOrNaN(level, x, z, refY, scale);
        return Double.isNaN(res) ? level.getMinBuildHeight() : res;
    }

    private static double sampleSolidGroundYOrNaN(Level level, double x, double z, double refY, float scale) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);

        int maxClimbBlocks = Mth.ceil(getMaxClimb(scale));
        int searchUp = Mth.clamp(maxClimbBlocks + 6, 6, 34);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;

        int baseY = Mth.clamp(Mth.floor(refY + 0.05D), minY, maxY);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, baseY, bz);

        if (isSolidTerrain(level, pos, scale)) {
            int upperLimit = Math.min(maxY, baseY + searchUp);
            int requiredAir = scale >= 6.0F ? 3 : 2;
            int y = baseY;
            while (y <= upperLimit) {
                pos.set(bx, y, bz);
                if (!isSolidTerrain(level, pos, scale)) {
                    boolean openTop = true;
                    for (int k = 1; k < requiredAir && (y + k) <= maxY; k++) {
                        pos.set(bx, y + k, bz);
                        if (isSolidTerrain(level, pos, scale)) {
                            y = y + k;
                            openTop = false;
                            break;
                        }
                    }
                    if (openTop) {
                        pos.set(bx, y - 1, bz);
                        BlockState topState = level.getBlockState(pos);
                        VoxelShape shape = topState.getCollisionShape(level, pos);
                        double topOffset = shape.isEmpty() ? 1.0D : shape.max(Direction.Axis.Y);
                        return (y - 1) + topOffset;
                    }
                }
                y++;
            }
            return baseY + searchUp + 1.0D;
        }

        for (int y = baseY - 1; y >= minY; y--) {
            pos.set(bx, y, bz);
            if (isSolidTerrain(level, pos, scale)) {
                BlockState state = level.getBlockState(pos);
                VoxelShape shape = state.getCollisionShape(level, pos);
                return y + shape.max(Direction.Axis.Y);
            }
        }
        return Double.NaN;
    }

    public static boolean isSolidTerrain(Level level, BlockPos pos, float scale) {
        BlockState state = level.getBlockState(pos);
        if (isPassableForGiant(state, scale)) {
            return false;
        }
        return !state.getCollisionShape(level, pos).isEmpty();
    }

    public static double sampleWaterDepth(Level level, double x, double z, double solidGroundY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int baseY = Mth.floor(solidGroundY);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int depth = 0;
        for (int dy = 0; dy <= 48; dy++) {
            pos.set(bx, baseY + dy, bz);
            if (!level.getFluidState(pos).isEmpty()) {
                depth = dy + 1;
            } else if (dy > 0) {
                break;
            }
        }
        return depth;
    }

    public static boolean isPassableForGiant(BlockState state, float scale) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return true;
        }
        if (state.is(BlockTags.LEAVES)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.REPLACEABLE)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.CROPS)
                || state.is(BlockTags.CLIMBABLE)
                || state.is(BlockTags.WART_BLOCKS)
                || state.is(Blocks.SNOW)
                || state.is(Blocks.BAMBOO)
                || state.is(Blocks.BAMBOO_SAPLING)
                || state.is(Blocks.BROWN_MUSHROOM_BLOCK)
                || state.is(Blocks.RED_MUSHROOM_BLOCK)
                || state.is(Blocks.MUSHROOM_STEM)
                || state.is(Blocks.SHROOMLIGHT)
                || state.is(Blocks.BEE_NEST)
                || state.is(Blocks.COCOA)) {
            return true;
        }
        if (scale >= 5.0F && (state.is(BlockTags.LOGS)
                || state.is(Blocks.MANGROVE_ROOTS)
                || state.is(Blocks.MUDDY_MANGROVE_ROOTS))) {
            return true;
        }
        return false;
    }
}
