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

import work.wstudio.gtsandbox.world.GiantessStompFeedback;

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

    // 跨沟壑桥接探测轴：优先正交轴匹配方块世界常见河沟/裂谷，补对角轴兼顾斜向沟缝
    private static final double[][] BRIDGE_AXES = {
            { 1.0D,  0.0D}, { 0.0D,  1.0D},
            { 0.7071D,  0.7071D}, {-0.7071D,  0.7071D}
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
    private record MacroWaypoint(Vec3 pos, boolean requiresClimb) {
    }

    private final List<MacroWaypoint> macroWaypoints = new ArrayList<>();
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
        boolean stuckNeedsReplan = this.stuckTicks == 14;
        if (horizDist > Math.max(8.0D, scale * 0.45D)
                && (goalChanged || pathExhausted || stuckNeedsReplan || this.replanCooldownTicks == 0)) {
            this.planMacroAStarPath(level, pos, targetPos, scale, maxClimb);
            this.plannedGoalPos = targetPos;
            // 顺利行进时保持较长重规划冷却，避免粗网格原点频繁漂移导致中坡左右摇摆
            this.replanCooldownTicks = 68;
        }

        // 推进已到达或已顺势越过的宏观路点（避免略微偏离路点时回头绕圈）
        double wpReachDist = Math.max(3.5D, scale * 0.24D);
        while (this.waypointIndex < this.macroWaypoints.size()) {
            MacroWaypoint wp = this.macroWaypoints.get(this.waypointIndex);
            double distToWp = Math.hypot(wp.pos().x - pos.x, wp.pos().z - pos.z);
            if (distToWp <= wpReachDist) {
                this.waypointIndex++;
                continue;
            }
            if (this.waypointIndex + 1 < this.macroWaypoints.size() && !wp.requiresClimb()) {
                Vec3 nextPos = this.macroWaypoints.get(this.waypointIndex + 1).pos();
                double segX = nextPos.x - wp.pos().x;
                double segZ = nextPos.z - wp.pos().z;
                double segLenSq = segX * segX + segZ * segZ;
                if (segLenSq > 1.0E-4D) {
                    double passedDot = (pos.x - wp.pos().x) * segX + (pos.z - wp.pos().z) * segZ;
                    double distToNextSq = (nextPos.x - pos.x) * (nextPos.x - pos.x)
                            + (nextPos.z - pos.z) * (nextPos.z - pos.z);
                    if (passedDot > 0.0D && distToNextSq < segLenSq) {
                        this.waypointIndex++;
                        continue;
                    }
                }
            }
            break;
        }

        MacroWaypoint activeWaypoint = (this.waypointIndex < this.macroWaypoints.size())
                ? this.macroWaypoints.get(this.waypointIndex)
                : null;
        Vec3 steerTarget = activeWaypoint != null ? activeWaypoint.pos() : targetPos;
        boolean currentWpRequiresClimb = activeWaypoint != null && activeWaypoint.requiresClimb();

        // ==================== 2. 局部微调扇形避障（贴合 A* 路点平滑过弯） ====================
        double dx = steerTarget.x - pos.x;
        double dz = steerTarget.z - pos.z;
        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        this.lastDesiredYaw = desiredYaw;

        double lookAheadDist = ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.36D, 20.0D, 160.0D)
                : Mth.clamp(scale * 0.36D, 2.5D, 20.0D);
        // 巨人单步可稳健跨下的落差（50x 可自然迈下 28~35 格阶梯，500x 可平稳跨越整片丘陵起伏）
        double easyDrop = maxClimb * 0.90D;
        double maxStepDown = ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.72D, 36.0D, 240.0D)
                : Mth.clamp(scale * 0.72D, 4.0D, 36.0D);
        double maxWadeDepth = ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.85D, 45.0D, 260.0D)
                : Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        FootprintEval curEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb, 0.0D, 0.0D);
        double curGroundY = curEval.groundY();

        float bestYaw = desiredYaw;
        double bestScore = -1.0E9D;
        boolean directWalkBlocked = false;
        boolean hasForwardWalkablePath = false;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            // 逐段步进探测（近 -> 中近 -> 中远）：按每一步相对上一步的高差校验，彻底消除连续缓坡累计误判！
            double closeX = pos.x + dir.x * (lookAheadDist * 0.16D);
            double closeZ = pos.z + dir.z * (lookAheadDist * 0.16D);
            double nearX = pos.x + dir.x * (lookAheadDist * 0.42D);
            double nearZ = pos.z + dir.z * (lookAheadDist * 0.42D);
            double midX = pos.x + dir.x * (lookAheadDist * 0.78D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.78D);

            FootprintEval closeEval = evaluateFootprint(level, closeX, closeZ, curGroundY, scale, maxClimb, dir.x, dir.z);
            double nearRefY = (closeEval.hasRealGround() && !closeEval.blocked()) ? closeEval.groundY() : curGroundY;
            FootprintEval nearEval = evaluateFootprint(level, nearX, nearZ, nearRefY, scale, maxClimb, dir.x, dir.z);
            double midRefY = (nearEval.hasRealGround() && !nearEval.blocked()) ? nearEval.groundY() : nearRefY;
            double midY = sampleBridgedNavSurfaceY(level, midX, midZ, midRefY, scale, maxClimb);

            double step1Climb = closeEval.groundY() - curGroundY;
            double step2Climb = nearEval.groundY() - nearRefY;
            double step3Climb = midY - midRefY;
            double maxStepClimb = Math.max(step1Climb, Math.max(step2Climb, step3Climb));

            double step1Drop = curGroundY - closeEval.groundY();
            double step2Drop = nearRefY - nearEval.groundY();
            double step3Drop = midRefY - midY;
            double maxStepDrop = Math.max(step1Drop, Math.max(step2Drop, step3Drop));
            double totalDrop = curGroundY - midY;
            double waterDepth = sampleWaterDepth(level, midX, midZ, midY);

            // 仅检测人造建筑低矮障碍（房屋/围墙等），自然山坡永不误报！
            boolean lowObstacleClose = hasLowStructureObstacle(level, closeX, closeZ, curGroundY, scale);
            boolean lowObstacleNear = hasLowStructureObstacle(level, nearX, nearZ, nearRefY, scale);

            boolean candBlocked = closeEval.blocked() || !closeEval.hasRealGround()
                    || nearEval.blocked() || !nearEval.hasRealGround()
                    || maxStepClimb > maxClimb
                    || maxStepDrop > maxStepDown
                    || totalDrop > maxStepDown * 1.45D
                    || waterDepth > maxWadeDepth;

            if (offsetDeg == 0.0F) {
                directWalkBlocked = closeEval.blocked() || !closeEval.hasRealGround()
                        || nearEval.blocked() || !nearEval.hasRealGround()
                        || maxStepClimb > maxClimb;
            }
            if (!candBlocked && Math.abs(offsetDeg) <= 24.0F) {
                hasForwardWalkablePath = true;
            }

            double score = 100.0D - Math.abs(offsetDeg) * 1.25D;
            if (closeEval.blocked() || !closeEval.hasRealGround()) {
                score -= 840.0D;
            }
            if (nearEval.blocked() || !nearEval.hasRealGround()) {
                score -= 720.0D;
            }
            if (lowObstacleClose) {
                score -= 110.0D;
            }
            if (lowObstacleNear) {
                score -= 70.0D;
            }
            if (maxStepClimb > maxClimb) {
                score -= 580.0D + (maxStepClimb - maxClimb) * 20.0D;
            } else if (maxStepClimb > 0.0D) {
                // 按体型跨步上限归一化上坡代价，确保可走缓坡永远优先直上，不因绝对格数变大而左右蛇行！
                score -= (maxStepClimb / Math.max(1.0D, maxClimb)) * 10.0D;
            }
            if (maxStepDrop > maxStepDown) {
                score -= 540.0D + (maxStepDrop - maxStepDown) * 18.0D;
            } else if (totalDrop > maxStepDown * 1.45D) {
                score -= 480.0D + (totalDrop - maxStepDown * 1.45D) * 12.0D;
            } else if (maxStepDrop > easyDrop) {
                // 略深但完全可安全跨下的台阶：只做轻中度扣分（有缓坡则自动选缓坡，没缓坡就果断迈下不卡死！）
                score -= ((maxStepDrop - easyDrop) / Math.max(1.0D, maxStepDown - easyDrop)) * 22.0D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 420.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }
            // 航向连续性迟滞奖励：直行通畅时 0° 稳赢，绕障时稳定坚持当前绕行侧，消除左右反复摆头！
            if (this.yawInitialized) {
                double yawDiffFromPrev = Math.abs(Mth.wrapDegrees(candYaw - this.targetMoveYaw));
                score += 16.0D * Mth.clamp(1.0D - yawDiffFromPrev / 90.0D, 0.0D, 1.0D);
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

        // ==================== 2.5 检测前方是否为“必须手脚攀岩的真正陡崖”（可走缓坡绝不触发攀爬！） ====================
        boolean goalIsHigher = targetPos.y > pos.y + Math.max(4.0D, maxClimb * 1.15D);
        boolean directIsTrueCliff = goalIsHigher
                && (directWalkBlocked || currentWpRequiresClimb)
                && isTrueClimbableCliffAhead(level, pos, desiredYaw, scale);
        boolean steepCliffAhead = directIsTrueCliff
                && !hasForwardWalkablePath
                && (currentWpRequiresClimb || directWalkBlocked || this.stuckTicks >= 8);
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
        // 当明确面向不可步行跨越的陡崖且终点在高处准备起攀时，优先正对山崖方便双手抓稳攀岩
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

        // 体型越大保持合理厚重节拍：B 类约 1.65x 轻快直立跑，A 类约 2.25x 压迫感大步奔袭（兼容 500x 次线性巨步）
        double walkBaseSpeed = ColossalTerrainSampler.getMaxSpeedForScale(scale) * speedMultiplier;
        walkBaseSpeed = Mth.clamp(walkBaseSpeed, 0.11D, 3.20D);
        double styleSpeedMul = this.effectiveRunStyle == GiantessDummyEntity.PACE_STRIDE_RUN
                ? 2.25D
                : (this.effectiveRunStyle == GiantessDummyEntity.PACE_JOG ? 1.65D : 1.0D);
        double targetSpeed = walkBaseSpeed * Mth.lerp((double) this.effectiveRunBlend, 1.0D, styleSpeedMul);
        // 较陡上坡时适度压稳水平步速，既展现巨体型沉重上坡感，也保证高度平滑追踪始终紧贴坡面不陷地
        double uphillPaceMul = Mth.clamp(1.0D - Math.max(0.0F, this.smoothedForwardSlope - 0.25F) * 0.45D, 0.68D, 1.0D);
        targetSpeed *= uphillPaceMul;
        targetSpeed = Mth.clamp(targetSpeed, 0.11D, 7.20D);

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
     * 宏观粗网格 A* 寻路器：优先走直线可步行捷径，遇真实障碍/陡崖时在 2D 粗网格上规划全局路径并做拉直平滑。
     */
    private void planMacroAStarPath(Level level, Vec3 startPos, Vec3 goalPos, float scale, double maxClimb) {
        this.macroWaypoints.clear();
        this.waypointIndex = 0;

        double cellSize = ColossalTerrainSampler.computeAdaptiveCellSize(scale);
        double maxStepDown = ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.72D, 36.0D, 240.0D)
                : Mth.clamp(scale * 0.72D, 4.0D, 36.0D);
        double easyDrop = maxClimb * 0.85D;
        double maxWadeDepth = ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.85D, 45.0D, 260.0D)
                : Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        // 1. 快速直线捷径校验：若从当前位置直上/直走到终点全程可安全步行（无陡崖/深渊/深水/房屋阻挡），直接走捷径！
        if (isDirectWalkableSegment(level, startPos, goalPos, scale, maxClimb, maxStepDown, maxWadeDepth, true)) {
            this.macroWaypoints.add(new MacroWaypoint(goalPos, false));
            return;
        }

        double rawGx = (goalPos.x - startPos.x) / cellSize;
        double rawGz = (goalPos.z - startPos.z) / cellSize;
        double maxGridCoord = Math.max(Math.abs(rawGx), Math.abs(rawGz));
        if (maxGridCoord > 26.0D) {
            // 按比例缩放远距目标网格坐标，保持真实方位角不偏斜
            double shrink = 26.0D / maxGridCoord;
            rawGx *= shrink;
            rawGz *= shrink;
        }
        int goalGx = (int) Math.round(rawGx);
        int goalGz = (int) Math.round(rawGz);
        if (goalGx == 0 && goalGz == 0) {
            return;
        }

        final class Node {
            final int gx, gz;
            final double groundY;
            final double gCost;
            final double fCost;
            final boolean requiresClimb;
            @Nullable
            final Node parent;

            Node(int gx, int gz, double groundY, double gCost, double fCost, boolean requiresClimb, @Nullable Node parent) {
                this.gx = gx;
                this.gz = gz;
                this.groundY = groundY;
                this.gCost = gCost;
                this.fCost = fCost;
                this.requiresClimb = requiresClimb;
                this.parent = parent;
            }
        }

        final class CellInfo {
            final double refY;
            final double groundY;
            final double waterDepth;
            final boolean hasLowStructure;

            CellInfo(double refY, double groundY, double waterDepth, boolean hasLowStructure) {
                this.refY = refY;
                this.groundY = groundY;
                this.waterDepth = waterDepth;
                this.hasLowStructure = hasLowStructure;
            }
        }

        Map<Long, CellInfo> cellCache = new HashMap<>(256);
        Map<Long, Double> bestG = new HashMap<>(256);
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));

        long startKey = packCell(0, 0);
        double startH = Math.hypot(goalGx, goalGz);
        Node startNode = new Node(0, 0, startPos.y, 0.0D, startH, false, null);
        open.add(startNode);
        bestG.put(startKey, 0.0D);

        Node bestClosestNode = startNode;
        double bestClosestDist = startH;
        int expanded = 0;
        final int maxExpanded = 260;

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
                double wx = startPos.x + ngx * cellSize;
                double wz = startPos.z + ngz * cellSize;
                // 严格跳过未加载区块，防止 100x~500x 粗网格 A* 在服务端同步触发大面积区块生成卡死 TPS
                if (!ColossalTerrainSampler.isChunkLoadedAt(level, wx, wz)) {
                    continue;
                }

                CellInfo info = cellCache.get(nKey);
                if (info == null || Math.abs(info.refY - cur.groundY) > maxClimb) {
                    double gy = sampleBridgedHighSlopeSurfaceY(level, wx, wz, cur.groundY, scale, maxClimb);
                    double wd = sampleWaterDepth(level, wx, wz, gy);
                    boolean lowStruct = hasLowStructureObstacle(level, wx, wz, cur.groundY, scale);
                    info = new CellInfo(cur.groundY, gy, wd, lowStruct);
                    cellCache.put(nKey, info);
                }
                if (info.waterDepth > maxWadeDepth) {
                    continue;
                }

                double climb = info.groundY - cur.groundY;
                double drop = cur.groundY - info.groundY;
                // 允许 A* 在目标位于高山顶时规划“攀岩陡坡边”（上限 scale * 1.20/格），优先走缓坡，无缓坡则果断贴近崖底起攀！
                double maxRockClimbPerCell = Math.max(maxClimb * 2.2D, scale * 1.20D);
                if (climb > maxRockClimbPerCell || drop > maxStepDown) {
                    continue;
                }

                // 按归一化前进方向实时校验躯干防穿山体，避免单一方向缓存误杀有效山脊路
                boolean isClimbSlope = climb > maxClimb;
                double stepDist = (d[0] != 0 && d[1] != 0) ? 1.414D : 1.0D;
                if (!isClimbSlope) {
                    double nx = d[0] / stepDist;
                    double nz = d[1] / stepDist;
                    if (hasTorsoMountainCollision(level, wx, wz, info.groundY, scale, nx, nz).blocked) {
                        continue;
                    }
                }

                double terrainPenalty = 0.0D;
                if (info.hasLowStructure) {
                    // 人造房屋/低矮建筑适度绕行代价：平原上有空地时提前绕开，但绝不误伤自然山坡！
                    terrainPenalty += 2.6D;
                }
                if (isClimbSlope) {
                    // 陡坡手脚攀岩代价显著高于普通缓坡：附近有可步行山脊捷径时优先走上去，确无缓坡再引路起攀
                    terrainPenalty += 5.5D + ((climb - maxClimb) / Math.max(1.0D, scale * 0.35D)) * 4.0D;
                } else if (climb > 0.0D) {
                    // 可轻松迈上的自然上坡只给轻微坡度代价，鼓励直接走最短上坡捷径而非大幅绕路！
                    terrainPenalty += (climb / Math.max(1.0D, maxClimb)) * 0.35D;
                }
                if (drop > easyDrop) {
                    // 高于舒适步深的跨下台阶增加偏好代价：若有平缓绕路会自动选绕路，否则果断跨下！
                    terrainPenalty += ((drop - easyDrop) / Math.max(1.0D, maxStepDown - easyDrop)) * 1.8D;
                } else if (drop > 0.0D) {
                    terrainPenalty += (drop / Math.max(1.0D, maxClimb)) * 0.25D;
                }
                if (info.waterDepth > 2.0D) {
                    terrainPenalty += 0.35D;
                }

                double nextG = cur.gCost + stepDist + terrainPenalty;
                Double prevG = bestG.get(nKey);
                if (prevG == null || nextG < prevG - 1.0E-4D) {
                    bestG.put(nKey, nextG);
                    double h = Math.hypot(goalGx - ngx, goalGz - ngz) * 1.05D;
                    open.add(new Node(ngx, ngz, info.groundY, nextG, nextG + h, isClimbSlope, cur));
                }
            }
        }

        // 回溯生成粗路径点（跳过起点本身，末尾补上真实目标点）
        List<MacroWaypoint> raw = new ArrayList<>();
        Node n = bestClosestNode;
        while (n != null && n.parent != null) {
            raw.add(new MacroWaypoint(
                    new Vec3(startPos.x + n.gx * cellSize, n.groundY, startPos.z + n.gz * cellSize),
                    n.requiresClimb));
            n = n.parent;
        }
        Collections.reverse(raw);
        raw.add(new MacroWaypoint(goalPos, false));

        // 贪心拉直平滑（String-Pulling）：消除 8 方向粗网格锯齿拐角，直接连接最短可步行斜线捷径！
        this.smoothMacroWaypoints(level, startPos, raw, scale, maxClimb, maxStepDown, maxWadeDepth);
    }

    /**
     * 对宏观路点执行贪心视线拉直（String-Pulling）：跳过所有多余的粗网格折角，同时保留必须攀岩的崖底切入点。
     */
    private void smoothMacroWaypoints(Level level, Vec3 startPos, List<MacroWaypoint> raw,
                                      float scale, double maxClimb, double maxStepDown, double maxWadeDepth) {
        if (raw.isEmpty()) {
            return;
        }
        Vec3 anchorPos = startPos;
        int idx = 0;
        int total = raw.size();

        while (idx < total) {
            // 若当前节点本身要求攀岩，必须原样保留以便精准走到崖底起攀
            if (raw.get(idx).requiresClimb()) {
                MacroWaypoint climbWp = raw.get(idx);
                this.macroWaypoints.add(climbWp);
                anchorPos = climbWp.pos();
                idx++;
                continue;
            }

            // 最多向前跨越到下一个攀岩点之前（或最多 10 个节点）寻找最远可直达捷径
            int maxLookIdx = Math.min(total - 1, idx + 10);
            for (int k = idx; k <= maxLookIdx; k++) {
                if (raw.get(k).requiresClimb()) {
                    maxLookIdx = Math.max(idx, k - 1);
                    break;
                }
            }

            int chosen = idx;
            for (int j = maxLookIdx; j > idx; j--) {
                boolean isFinalGoal = (j == total - 1);
                if (isDirectWalkableSegment(level, anchorPos, raw.get(j).pos(),
                        scale, maxClimb, maxStepDown, maxWadeDepth, isFinalGoal)) {
                    chosen = j;
                    break;
                }
            }

            MacroWaypoint picked = raw.get(chosen);
            this.macroWaypoints.add(picked);
            anchorPos = picked.pos();
            idx = chosen + 1;
        }
    }

    /**
     * 检验两点之间是否可沿直线直接步行通过（无陡崖/深渊/深水/人造房屋阻挡，且终点高程确实可由步行到达）。
     */
    private static boolean isDirectWalkableSegment(Level level, Vec3 from, Vec3 to, float scale,
                                                   double maxClimb, double maxStepDown, double maxWadeDepth,
                                                   boolean verifyEndElevation) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double dist = Math.hypot(dx, dz);
        if (dist < 1.0E-3D) {
            return !verifyEndElevation || (to.y - from.y) <= maxClimb * 0.95D;
        }

        double stepLen = Mth.clamp(scale * 0.25D, 1.5D, 6.0D);
        int steps = Mth.ceil(dist / stepLen);
        if (steps > 36) {
            return false;
        }

        double ndx = dx / dist;
        double ndz = dz / dist;
        double prevY = from.y;

        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double sx = Mth.lerp(t, from.x, to.x);
            double sz = Mth.lerp(t, from.z, to.z);
            if (!ColossalTerrainSampler.isChunkLoadedAt(level, sx, sz)) {
                return false;
            }
            FootprintEval eval = evaluateFootprint(level, sx, sz, prevY, scale, maxClimb, ndx, ndz);
            if (eval.blocked() || !eval.hasRealGround()) {
                return false;
            }
            double nextY = eval.groundY();
            double climb = nextY - prevY;
            double drop = prevY - nextY;
            if (climb > maxClimb * 0.92D || drop > maxStepDown * 0.85D) {
                return false;
            }
            if (sampleWaterDepth(level, sx, sz, nextY) > maxWadeDepth) {
                return false;
            }
            // 仅避开非终点旁的人造房屋，避免拉直穿房而过
            if (i < steps && hasLowStructureObstacle(level, sx, sz, prevY, scale)) {
                return false;
            }
            prevY = nextY;
        }

        return !verifyEndElevation || (to.y - prevY) <= maxClimb * 0.95D;
    }

    /**
     * 精准判断前方指定方向是否为“无法直接步行上去的真正陡崖/高墙”：
     * - 正常 30°~50° 自然山坡单步落差 <= maxClimb 且坡度比 < 1.38，恒返回 false（直接走上去，绝不误触发手脚攀爬！）；
     * - 仅当眼前存在超出步行跨阶上限的高陡岩壁（被阻挡高坎，或坡度 >= ~54° 且总高差 > maxClimb * 1.18）时才返回 true。
     */
    public static boolean isTrueClimbableCliffAhead(Level level, Vec3 pos, float yawDeg, float scale) {
        double maxClimb = getMaxClimb(scale);
        Vec3 forward = Vec3.directionFromRotation(0.0F, yawDeg);

        double d1 = Mth.clamp(scale * 0.20D, 1.4D, 9.0D);
        double d2 = Mth.clamp(scale * 0.36D, 2.4D, 16.0D);
        double d3 = Mth.clamp(scale * 0.52D, 3.4D, 23.0D);

        double x1 = pos.x + forward.x * d1;
        double z1 = pos.z + forward.z * d1;
        double x2 = pos.x + forward.x * d2;
        double z2 = pos.z + forward.z * d2;
        double x3 = pos.x + forward.x * d3;
        double z3 = pos.z + forward.z * d3;

        double y1 = sampleHighSlopeSurfaceY(level, x1, z1, pos.y, scale);
        double y2 = sampleHighSlopeSurfaceY(level, x2, z2, Math.max(pos.y, y1), scale);
        double y3 = sampleHighSlopeSurfaceY(level, x3, z3, Math.max(pos.y, y2), scale);

        double rise1 = y1 - pos.y;
        double rise2 = y2 - pos.y;
        double rise3 = y3 - pos.y;
        double minCliffLift = Math.max(maxClimb * 1.18D, scale * 0.52D);

        // 1. 贴身存在无法直接跨步上去的高陡峭坎（单步高差超限或脚步阻挡）
        FootprintEval eval1 = evaluateFootprint(level, x1, z1, pos.y, scale, maxClimb, forward.x, forward.z);
        double refY2 = (!eval1.blocked() && eval1.hasRealGround()) ? eval1.groundY() : pos.y;
        FootprintEval eval2 = evaluateFootprint(level, x2, z2, refY2, scale, maxClimb, forward.x, forward.z);
        boolean blockedHighLedge = (eval1.blocked() && rise1 >= Math.max(maxClimb * 1.05D, scale * 0.45D))
                || (eval2.blocked() && Math.max(rise1, rise2) >= minCliffLift);
        if (blockedHighLedge) {
            return true;
        }

        // 2. 持续超陡岩壁坡度（tan(54°) ≈ 1.38），彻底过滤 45°~50° 可轻松步行的自然斜坡
        boolean steepNearWall = rise1 >= Math.max(maxClimb * 1.08D, scale * 0.46D) && (rise1 / d1) >= 1.38D;
        boolean steepMidWall = rise2 >= minCliffLift && (rise2 / d2) >= 1.38D;
        boolean steepFarWall = rise3 >= Math.max(maxClimb * 1.35D, scale * 0.62D)
                && (rise3 / d3) >= 1.45D
                && ((y3 - y1) / Math.max(1.0D, d3 - d1)) >= 1.38D;

        return steepNearWall || steepMidWall || steepFarWall;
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

        // 计算行进方向真实地形坡度（忽略可一步跨过的狭窄沟缝，避免途中误判陡坡骤停切步）
        Vec3 heading = Vec3.directionFromRotation(0.0F, entity.yBodyRot);
        double slopeSpan = Mth.clamp(scale * 0.30D, 1.5D, 14.0D);
        double aheadY = sampleBridgedNavSurfaceY(
                level, nextX + heading.x * slopeSpan, nextZ + heading.z * slopeSpan, pos.y, scale, maxClimb);
        double behindY = sampleBridgedNavSurfaceY(
                level, nextX - heading.x * slopeSpan, nextZ - heading.z * slopeSpan, pos.y, scale, maxClimb);
        float rawSlope = (float) Mth.clamp((aheadY - behindY) / (slopeSpan * 2.0D), -1.0D, 1.0D);
        this.smoothedForwardSlope = Mth.lerp(0.12F, this.smoothedForwardSlope, rawSlope);

        double rawGroundY = targetEval.groundY();
        double instantDropThreshold = Math.max(1.5D, scale * 0.14D);
        if (Double.isNaN(this.smoothedGroundY) || !targetEval.hasRealGround()
                || Math.abs(rawGroundY - this.smoothedGroundY) > maxClimb * 1.2D) {
            this.smoothedGroundY = rawGroundY;
        } else if (rawGroundY < pos.y - instantDropThreshold) {
            this.smoothedGroundY = rawGroundY;
        } else {
            double alpha;
            if (rawGroundY - this.smoothedGroundY > maxClimb * 0.45D) {
                alpha = 0.38D;
            } else {
                alpha = rawGroundY >= this.smoothedGroundY ? 0.24D : 0.32D;
            }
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
            // 抬升速率至少与当前水平行进在 45° 斜坡上的攀升速度匹配，防止高速上坡时角色 Y 滞后陷地而误触发阻挡！
            double horizStep = Math.hypot(nextX - pos.x, nextZ - pos.z);
            double baseLiftPerTick = Mth.clamp(scale * 0.015D + 0.14D, 0.18D, 0.60D);
            double maxLiftPerTick = Math.max(baseLiftPerTick, horizStep * 1.15D);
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
            float landingFall = entity.fallDistance;
            if (!level.isClientSide && landingFall > 3.0F) {
                entity.causeFallDamage(landingFall, 1.0F, level.damageSources().fall());
                entity.onHeavyGroundLanding(landingFall, Math.abs(vy));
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
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            return Double.NaN;
        }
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
        if (ColossalTerrainSampler.shouldUseFastTerrainSampler(scale)) {
            ColossalTerrainSampler.MacroFootprint fp = ColossalTerrainSampler.sampleMacroFootprint(
                    level, cx, cz, refY, scale, moveDirX, moveDirZ);
            double groundY = fp.groundY();
            boolean hasRealGround = fp.hasRealGround();
            if (!hasRealGround || groundY < refY - getBridgeDropTrigger(maxClimb)) {
                double bridgedY = tryBridgeNarrowGap(level, cx, cz, refY, scale, maxClimb);
                if (!Double.isNaN(bridgedY)) {
                    groundY = bridgedY;
                    hasRealGround = true;
                }
            }
            double centerY = ColossalTerrainSampler.sampleFastGroundY(level, cx, cz, groundY);
            return new FootprintEval(fp.blocked(), groundY, centerY, hasRealGround, 0.0D, 0.0D);
        }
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

        // 狭窄沟壑/水下裂缝桥接：两侧均存在高度相近的实心地岸且总跨度 <= 体型步幅时，视作可一步跨过而非跌入深沟
        if (!hasRealGround || groundY < refY - getBridgeDropTrigger(maxClimb)) {
            double bridgedY = tryBridgeNarrowGap(level, cx, cz, refY, scale, maxClimb);
            if (!Double.isNaN(bridgedY)) {
                groundY = bridgedY;
                hasRealGround = true;
            }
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
                if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
                    continue;
                }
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
        if (ColossalTerrainSampler.shouldUseFastTerrainSampler(scale)) {
            double padR = Mth.clamp(scale * 0.095D, 4.0D, 36.0D);
            double y0 = ColossalTerrainSampler.sampleFastGroundY(level, x, z, refY);
            double y1 = ColossalTerrainSampler.sampleFastGroundY(level, x + padR, z, refY);
            double y2 = ColossalTerrainSampler.sampleFastGroundY(level, x - padR, z, refY);
            double y3 = ColossalTerrainSampler.sampleFastGroundY(level, x, z + padR, refY);
            double y4 = ColossalTerrainSampler.sampleFastGroundY(level, x, z - padR, refY);
            double[] arr = {y0, y1, y2, y3, y4};
            Arrays.sort(arr);
            return arr[3];
        }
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
     * 检测脚下及小腿高度区间是否存在人造低矮立体建筑（如村民房屋、木屋墙檐、栅栏房柱），
     * 严格排除泥土/草方块/石头/砂岩/陶瓦等自然地形，避免把自然上坡误判成房屋障碍而大幅绕路！
     */
    private static boolean hasLowStructureObstacle(Level level, double cx, double cz, double refY, float scale) {
        double probeR = Mth.clamp(scale * 0.20D, 1.0D, 8.0D);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int yLow = Mth.clamp(Mth.floor(refY + Math.max(1.2D, scale * 0.08D)), minY, maxY);
        int yMid = Mth.clamp(Mth.floor(refY + Math.max(2.6D, scale * 0.22D)), minY, maxY);
        int yHigh = Mth.clamp(Mth.floor(refY + Math.max(4.0D, scale * 0.36D)), minY, maxY);

        double[][] pts = {
                {0.0D, 0.0D}, {probeR, 0.0D}, {-probeR, 0.0D}, {0.0D, probeR}, {0.0D, -probeR}
        };
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int hits = 0;
        for (double[] p : pts) {
            int bx = Mth.floor(cx + p[0]);
            int bz = Mth.floor(cz + p[1]);
            if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
                continue;
            }
            pos.set(bx, yLow, bz);
            boolean h1 = isSolidStructureAt(level, pos, scale);
            pos.set(bx, yMid, bz);
            boolean h2 = isSolidStructureAt(level, pos, scale);
            pos.set(bx, yHigh, bz);
            boolean h3 = isSolidStructureAt(level, pos, scale);
            if (h1 || h2 || h3) {
                hits++;
                if (hits >= 2) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSolidStructureAt(Level level, BlockPos pos, float scale) {
        BlockState state = level.getBlockState(pos);
        if (isPassableForGiant(state, scale) || state.getCollisionShape(level, pos).isEmpty()) {
            return false;
        }
        // 恶地天然山体包含大量陶瓦，不作为低矮房屋障碍触发绕行
        if (state.is(BlockTags.TERRACOTTA)) {
            return false;
        }
        return GiantessStompFeedback.isProtectedBuildingBlock(state);
    }

    private static boolean hasSolidOverhangWall(Level level, int bx, int bz,
                                                double groundY, int checkHeight, float scale) {
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            return false;
        }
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
        return ColossalTerrainSampler.getMaxClimbForScale(scale);
    }

    /**
     * 计算当前体型可自然跨步越过（或双足跨立通过）的狭窄沟壑/裂缝最大宽度（格）。
     */
    public static double getStepOverSpan(float scale) {
        return ColossalTerrainSampler.isColossal(scale)
                ? Mth.clamp(scale * 0.52D, 36.0D, 180.0D)
                : Mth.clamp(scale * 0.52D, 1.5D, 36.0D);
    }

    private static double getBridgeDropTrigger(double maxClimb) {
        return Math.max(1.5D, maxClimb * 0.40D);
    }

    private record BankProbe(double dist, double groundY) {
    }

    /**
     * 寻路专用桥接采样：仅在单点落入狭窄沟壑时尝试按两侧近岸高程桥接，不影响真实落脚点采样。
     */
    private static double sampleBridgedNavSurfaceY(Level level, double x, double z,
                                                   double refY, float scale, double maxClimb) {
        double surfaceY = sampleFootSurfaceY(level, x, z, refY, scale);
        if (surfaceY < refY - getBridgeDropTrigger(maxClimb)) {
            double bridgedY = tryBridgeNarrowGap(level, x, z, refY, scale, maxClimb);
            if (!Double.isNaN(bridgedY)) {
                return bridgedY;
            }
        }
        return surfaceY;
    }

    /**
     * A* 高坡专用桥接采样：避免粗网格节点恰好落在细长沟缝内而误判成深水或不可通行断崖。
     */
    private static double sampleBridgedHighSlopeSurfaceY(Level level, double x, double z,
                                                         double refY, float scale, double maxClimb) {
        double surfaceY = sampleHighSlopeSurfaceY(level, x, z, refY, scale);
        if (surfaceY < refY - getBridgeDropTrigger(maxClimb)) {
            double bridgedY = tryBridgeNarrowGap(level, x, z, refY, scale, maxClimb);
            if (!Double.isNaN(bridgedY)) {
                return bridgedY;
            }
        }
        return surfaceY;
    }

    /**
     * 狭窄沟壑/水下裂谷桥接检测：
     * 仅当探测点位于两侧高度相近的实心地岸之间、且两岸净距不超过 {@link #getStepOverSpan(float)} 时，
     * 返回线性插值后的桥接高程；真悬崖、宽峡谷或深海一律返回 {@link Double#NaN}。
     */
    private static double tryBridgeNarrowGap(Level level, double cx, double cz,
                                             double refY, float scale, double maxClimb) {
        if (level == null || Double.isNaN(refY)) {
            return Double.NaN;
        }
        double maxGap = getStepOverSpan(scale);
        double rayStep = Math.max(0.75D, maxGap / 7.0D);
        double bankDropTol = Math.max(1.5D, maxClimb * 0.55D);
        double bankRiseTol = Math.max(2.0D, maxClimb * 0.80D);
        double maxBankDiff = Math.max(2.0D, maxClimb * 0.75D);

        double bestGapWidth = Double.MAX_VALUE;
        double bestBridgedY = Double.NaN;

        for (double[] axis : BRIDGE_AXES) {
            BankProbe bankA = findNearestBank(
                    level, cx, cz, axis[0], axis[1], maxGap, rayStep, refY, scale, bankDropTol, bankRiseTol);
            if (bankA == null || bankA.dist() >= maxGap - 0.1D) {
                continue;
            }
            double remBudget = maxGap - bankA.dist();
            BankProbe bankB = findNearestBank(
                    level, cx, cz, -axis[0], -axis[1], remBudget, rayStep, refY, scale, bankDropTol, bankRiseTol);
            if (bankB == null) {
                continue;
            }
            double totalSpan = bankA.dist() + bankB.dist();
            if (totalSpan > maxGap || Math.abs(bankA.groundY() - bankB.groundY()) > maxBankDiff) {
                continue;
            }
            if (totalSpan < bestGapWidth) {
                bestGapWidth = totalSpan;
                bestBridgedY = Mth.lerp(bankA.dist() / totalSpan, bankA.groundY(), bankB.groundY());
            }
        }
        return bestBridgedY;
    }

    @Nullable
    private static BankProbe findNearestBank(Level level, double cx, double cz, double ax, double az,
                                             double maxDist, double rayStep, double refY, float scale,
                                             double bankDropTol, double bankRiseTol) {
        if (maxDist <= 0.05D) {
            return null;
        }
        double minY = refY - bankDropTol;
        double maxY = refY + bankRiseTol;
        double d = Math.min(rayStep, maxDist);
        while (d <= maxDist + 1.0E-4D) {
            double clampedDist = Math.min(d, maxDist);
            double sy = sampleSolidGroundYOrNaN(
                    level, cx + ax * clampedDist, cz + az * clampedDist, refY, scale);
            if (!Double.isNaN(sy) && sy >= minY && sy <= maxY) {
                return new BankProbe(clampedDist, sy);
            }
            if (clampedDist >= maxDist - 1.0E-4D) {
                break;
            }
            d += rayStep;
        }
        return null;
    }

    /**
     * 攀岩/高山 A* 专用的高程采样：能穿透高于普通跨步极限的山体坡面，准确读出高处山腰/山顶表面高度。
     */
    public static double sampleHighSlopeSurfaceY(Level level, double x, double z, double refY, float scale) {
        if (ColossalTerrainSampler.shouldUseFastTerrainSampler(scale)) {
            return ColossalTerrainSampler.sampleFastGroundY(level, x, z, refY);
        }
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            return refY;
        }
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
        if (ColossalTerrainSampler.shouldUseFastTerrainSampler(scale)) {
            if (!ColossalTerrainSampler.isChunkLoadedAt(level, x, z)) {
                return Double.NaN;
            }
            return ColossalTerrainSampler.sampleFastGroundY(level, x, z, refY);
        }
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            return Double.NaN;
        }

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
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, pos.getX(), pos.getZ())) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (isPassableForGiant(state, scale)) {
            return false;
        }
        return !state.getCollisionShape(level, pos).isEmpty();
    }

    public static double sampleWaterDepth(Level level, double x, double z, double solidGroundY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!ColossalTerrainSampler.isBlockChunkLoaded(level, bx, bz)) {
            return 0.0D;
        }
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
