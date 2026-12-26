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

import java.util.Arrays;

/**
 * 超大体型宏观粗网格寻路 + 上半身防穿山体检测 + 真实尺度海沟桥接 + 零悬空重力地形引擎：
 *
 * 1. 彻底修复高空悬空不落地：sampleSolidGroundY 向下搜索空气时贯穿至真实海底/世界底面，绝不把空气当成隐形地板；
 * 2. 上半身/胸肩防穿模山体：evaluateFootprint 新增腰/胸/肩 3 层躯干外轮廓实心山壁碰撞检测，
 *    不再出现脚在外面、胸口和肩膀插进山体里的穿模；
 * 3. 真实尺度脚印桥接与深坑规避：窄海沟由两侧实心边沿承托跨越，宽深坑由双手撑地脱困（且严格校验落点下方有宽阔实心高地）；
 * 4. 输出实时前后坡度（terrainSlopeRatio）供步态平衡系统驱动躯干俯仰与双臂平衡展开。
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

    private float smoothedMoveYaw = 0.0F;
    private boolean yawInitialized = false;
    private int stuckTicks = 0;
    private int avoidSign = 1;
    private double smoothedGroundY = Double.NaN;
    private float lastDesiredYaw = 0.0F;
    private float smoothedForwardSlope = 0.0F; // 正值=上坡，负值=下坡，范围 [-1, 1]

    public record FootprintEval(boolean blocked, double groundY, double centerY, boolean hasRealGround) {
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

    public float getLastDesiredYaw() {
        return this.lastDesiredYaw;
    }

    public float getForwardSlopeRatio() {
        return this.smoothedForwardSlope;
    }

    public void resetStuckAndGround(double groundY) {
        this.stuckTicks = 0;
        this.smoothedGroundY = groundY;
    }

    public boolean stepToward(GiantessDummyEntity entity, Vec3 targetPos,
                              double stopDistance, double speedMultiplier) {
        Vec3 pos = entity.position();
        double dx = targetPos.x - pos.x;
        double dz = targetPos.z - pos.z;
        double horizDist = Math.hypot(dx, dz);

        if (horizDist <= stopDistance) {
            this.stuckTicks = 0;
            Vec3 cur = entity.getDeltaMovement();
            entity.setDeltaMovement(cur.x * 0.35D, Math.min(cur.y, 0.0D), cur.z * 0.35D);
            return false;
        }

        double movedHoriz = Math.hypot(pos.x - entity.xo, pos.z - entity.zo);
        if (entity.horizontalCollision || movedHoriz < 0.03D) {
            this.stuckTicks++;
            if (this.stuckTicks % 32 == 0) {
                this.avoidSign = -this.avoidSign;
            }
        } else {
            this.stuckTicks = Math.max(0, this.stuckTicks - 2);
        }

        float scale = entity.getGiantessScale();
        Level level = entity.level();

        double lookAheadDist = Mth.clamp(scale * 0.42D, 3.0D, 24.0D);
        double maxClimb = getMaxClimb(scale);
        double safeDrop = maxClimb * 0.80D;
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        this.lastDesiredYaw = desiredYaw;
        FootprintEval curEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb);
        double curGroundY = curEval.groundY();

        float bestYaw = desiredYaw;
        double bestScore = -1.0E9D;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            double nearX = pos.x + dir.x * (lookAheadDist * 0.36D);
            double nearZ = pos.z + dir.z * (lookAheadDist * 0.36D);
            double midX = pos.x + dir.x * (lookAheadDist * 0.70D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.70D);
            double farX = pos.x + dir.x * lookAheadDist;
            double farZ = pos.z + dir.z * lookAheadDist;

            FootprintEval nearEval = evaluateFootprint(level, nearX, nearZ, curGroundY, scale, maxClimb);
            double midY = sampleFootSurfaceY(level, midX, midZ, nearEval.groundY(), scale);
            double farY = sampleFootSurfaceY(level, farX, farZ, midY, scale);

            double maxNeededClimb = Math.max(
                    nearEval.groundY() - curGroundY,
                    Math.max(midY - curGroundY, farY - curGroundY));
            double maxDropSeen = Math.max(
                    curGroundY - nearEval.groundY(),
                    Math.max(curGroundY - midY, curGroundY - farY));
            double waterDepth = sampleWaterDepth(level, farX, farZ, farY);

            double score = 100.0D - Math.abs(offsetDeg) * 1.05D;
            if (nearEval.blocked() || !nearEval.hasRealGround()) {
                score -= 750.0D;
            }
            if (maxNeededClimb > maxClimb) {
                score -= 580.0D + (maxNeededClimb - maxClimb) * 20.0D;
            } else if (maxNeededClimb > 0.0D) {
                score -= maxNeededClimb * 0.75D;
            }
            if (maxDropSeen > safeDrop) {
                score -= 520.0D + (maxDropSeen - safeDrop) * 20.0D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 420.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }
            if (this.stuckTicks >= 6 && offsetDeg * this.avoidSign > 0.0F) {
                score += 22.0D;
            }

            if (score > bestScore) {
                bestScore = score;
                bestYaw = candYaw;
            }
        }

        if (!this.yawInitialized) {
            this.smoothedMoveYaw = entity.yBodyRot;
            this.yawInitialized = true;
        }
        float turnRate = Mth.clamp(0.16F - scale * 0.0011F, 0.075F, 0.16F);
        this.smoothedMoveYaw = Mth.rotLerp(turnRate, this.smoothedMoveYaw, bestYaw);
        entity.yBodyRot = this.smoothedMoveYaw;
        entity.setYRot(this.smoothedMoveYaw);

        double baseBlocksPerTick = 0.095D * Math.pow(scale, 0.60D) * speedMultiplier;
        baseBlocksPerTick = Mth.clamp(baseBlocksPerTick, 0.11D, 1.25D);

        double slowZone = Math.max(3.0D, scale * 0.35D);
        if (horizDist - stopDistance < slowZone) {
            double factor = Mth.clamp((horizDist - stopDistance) / slowZone, 0.25D, 1.0D);
            baseBlocksPerTick *= factor;
        }

        Vec3 moveDir = Vec3.directionFromRotation(0.0F, this.smoothedMoveYaw);
        double vx = moveDir.x * baseBlocksPerTick;
        double vz = moveDir.z * baseBlocksPerTick;

        double curVy = Math.min(entity.getDeltaMovement().y, 0.0D);
        entity.setDeltaMovement(vx, curVy, vz);
        return true;
    }

    /**
     * 统一执行巨人在陆地与浅海上的地形移动：
     * - 上半身/胸肩防穿山体检测 + 山壁平滑滑行；
     * - 彻底消除悬空：若下方无地面或落差很大，真实重力必将其稳稳拉回地面；
     * - 同步估算前后地形坡度，驱动躯干平衡前倾/后仰与双臂平衡动作。
     */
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

        FootprintEval targetEval;
        if (Math.abs(vx) > 1.0E-4D || Math.abs(vz) > 1.0E-4D) {
            FootprintEval fullEval = evaluateFootprint(level, pos.x + vx, pos.z + vz, pos.y, scale, maxClimb);
            if (!fullEval.blocked()) {
                nextX = pos.x + vx;
                nextZ = pos.z + vz;
                targetEval = fullEval;
            } else {
                collidedHoriz = true;
                FootprintEval xEval = Math.abs(vx) > 1.0E-4D
                        ? evaluateFootprint(level, pos.x + vx, pos.z, pos.y, scale, maxClimb) : null;
                FootprintEval zEval = Math.abs(vz) > 1.0E-4D
                        ? evaluateFootprint(level, pos.x, pos.z + vz, pos.y, scale, maxClimb) : null;

                if (xEval != null && !xEval.blocked() && (zEval == null || zEval.blocked() || Math.abs(vx) >= Math.abs(vz))) {
                    nextX = pos.x + vx;
                    targetEval = xEval;
                } else if (zEval != null && !zEval.blocked()) {
                    nextZ = pos.z + vz;
                    targetEval = zEval;
                } else {
                    targetEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb);
                }
            }
        } else {
            targetEval = evaluateFootprint(level, pos.x, pos.z, pos.y, scale, maxClimb);
        }

        // 计算朝向方向上的地形坡度，供平衡控制器决定上坡前倾/下坡后仰
        Vec3 heading = Vec3.directionFromRotation(0.0F, entity.yBodyRot);
        double slopeSpan = Mth.clamp(scale * 0.30D, 1.5D, 14.0D);
        double aheadY = sampleFootSurfaceY(level, nextX + heading.x * slopeSpan, nextZ + heading.z * slopeSpan, pos.y, scale);
        double behindY = sampleFootSurfaceY(level, nextX - heading.x * slopeSpan, nextZ - heading.z * slopeSpan, pos.y, scale);
        float rawSlope = (float) Mth.clamp((aheadY - behindY) / (slopeSpan * 2.0D), -1.0D, 1.0D);
        this.smoothedForwardSlope = Mth.lerp(0.14F, this.smoothedForwardSlope, rawSlope);

        double rawGroundY = targetEval.groundY();
        if (Double.isNaN(this.smoothedGroundY) || !targetEval.hasRealGround()
                || Math.abs(rawGroundY - this.smoothedGroundY) > maxClimb * 1.2D) {
            this.smoothedGroundY = rawGroundY;
        } else {
            // 若下方地面显著低于当前高度（失足悬空），直接追踪真实地面让重力接管，绝不滞空！
            if (rawGroundY < pos.y - 1.5D) {
                this.smoothedGroundY = rawGroundY;
            } else {
                double alpha = rawGroundY >= this.smoothedGroundY ? 0.22D : 0.32D;
                this.smoothedGroundY = Mth.lerp(alpha, this.smoothedGroundY, rawGroundY);
            }
        }

        double desiredY = this.smoothedGroundY;
        double heightDiff = desiredY - pos.y;
        double nextY = pos.y;
        boolean onGround;

        if (!targetEval.hasRealGround() || heightDiff < -0.06D) {
            // 真实重力加速降落（最大下落速度合理放开，高空失足稳健落回大地/海底）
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

    /**
     * 扫描四周高处实心高地台沿，规划「双手撑地爬出深坑/高台」方案：
     * 严格校验翻上后的落脚点下方有宽阔实心高地且不会把身体卡进山体，杜绝爬上浮空尖刺或悬空起飞。
     */
    @Nullable
    public static MantlePlan findMantleLedge(GiantessDummyEntity entity, float preferredYaw) {
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();

        // 悬空下落期间绝不允许触发攀爬（防止在半空二次抓空起飞）
        if (!entity.onGround() && entity.getDeltaMovement().y < -0.15D) {
            return null;
        }

        double minRimLift = Math.max(2.0D, scale * 0.16D);
        double maxRimLift = Math.max(4.0D, scale * 1.45D);
        double handLateral = Mth.clamp(scale * 0.28D, 0.8D, 13.0D);
        double[] scanRadii = {
                Mth.clamp(scale * 0.26D, 2.0D, 13.0D),
                Mth.clamp(scale * 0.44D, 3.2D, 22.0D),
                Mth.clamp(scale * 0.62D, 4.5D, 30.0D)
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

                // 严格校验台沿后方落脚点拥有宽阔、无穿山阻挡的真实高地，避免爬上 1 格细山尖导致跌落悬空
                double standDist = dist + Mth.clamp(scale * 0.24D, 1.8D, 11.0D);
                double standX = pos.x + forward.x * standDist;
                double standZ = pos.z + forward.z * standDist;
                FootprintEval standEval = evaluateFootprint(level, standX, standZ, rimY, scale, getMaxClimb(scale));
                if (standEval.blocked() || !standEval.hasRealGround()) {
                    continue;
                }
                if (Math.abs(standEval.groundY() - rimY) > Math.max(3.0D, scale * 0.22D)) {
                    continue;
                }

                double lhX = edgeX + leftDir.x * handLateral;
                double lhZ = edgeZ + leftDir.z * handLateral;
                double rhX = edgeX - leftDir.x * handLateral;
                double rhZ = edgeZ - leftDir.z * handLateral;

                double lhY = sampleHighRimY(level, lhX, lhZ, rimY - 2.0D, scale, maxRimLift);
                double rhY = sampleHighRimY(level, rhX, rhZ, rimY - 2.0D, scale, maxRimLift);
                if (Double.isNaN(lhY) || Math.abs(lhY - rimY) > Math.max(2.5D, scale * 0.22D)) {
                    lhY = rimY;
                }
                if (Double.isNaN(rhY) || Math.abs(rhY - rimY) > Math.max(2.5D, scale * 0.22D)) {
                    rhY = rimY;
                }

                double score = 100.0D - Math.abs(offsetDeg) * 0.45D - dist * 0.9D - lift * 0.35D;
                if (score > bestScore) {
                    bestScore = score;
                    double targetY = Math.max(rimY, standEval.groundY());
                    bestPlan = new MantlePlan(
                            candYaw,
                            new Vec3(lhX, lhY + 0.15D, lhZ),
                            new Vec3(rhX, rhY + 0.15D, rhZ),
                            new Vec3(standX, targetY, standZ),
                            targetY
                    );
                }
            }
        }
        return bestPlan;
    }

    /**
     * 寻找深坑/崖壁上方实心台沿高度，若找不到则返回 Double.NaN（绝不伪造高度）。
     */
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

    /**
     * 真实尺度 5x5 脚印桥接 + 腰/胸/肩 3 层躯干防穿山体检测：
     * - 脚印覆盖真实站宽（50x 约 17x17 格），窄海沟自动桥接；
     * - 若下半身或腰/胸/肩任意一圈外轮廓碰上实心山体岩壁，直接判定阻挡，彻底杜绝身体穿进山里！
     */
    public static FootprintEval evaluateFootprint(Level level, double cx, double cz,
                                                  double refY, float scale, double maxClimb) {
        double stanceHalfW = Mth.clamp(scale * 0.18D, 0.45D, 8.5D);
        double centerRawY = sampleSolidGroundYOrNaN(level, cx, cz, refY, scale);
        double centerY = Double.isNaN(centerRawY) ? level.getMinBuildHeight() : centerRawY;

        double[] heights = new double[25];
        int validCount = 0;
        int blockedCount = 0;
        int overhangCheckH = Mth.clamp(Mth.ceil(scale * 0.65F), 2, 20);

        for (int ix = -2; ix <= 2; ix++) {
            double sx = cx + (ix * 0.5D) * stanceHalfW;
            for (int iz = -2; iz <= 2; iz++) {
                double sz = cz + (iz * 0.5D) * stanceHalfW;
                double colY = sampleSolidGroundYOrNaN(level, sx, sz, refY, scale);
                if (Double.isNaN(colY)) {
                    continue;
                }
                boolean colBlocked = (colY - refY) > maxClimb
                        || hasSolidOverhangWall(level, Mth.floor(sx), Mth.floor(sz), colY, overhangCheckH, scale);
                if (colBlocked) {
                    blockedCount++;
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

        // 上半身防穿山体检测：按实际躯干宽度在腰/胸/肩三层扫描 8 方位实心山岩（自动跳过树木/树叶）
        boolean torsoHitsMountain = hasTorsoMountainCollision(level, cx, cz, Math.max(refY, groundY), scale);
        // 脚部下缘有 >= 4 列绝壁 或 胸肩外轮廓碰到山壁即阻挡（大幅收紧，避免半个身子嵌入山体）
        boolean blocked = blockedCount >= 4 || torsoHitsMountain;

        return new FootprintEval(blocked, groundY, centerY, hasRealGround);
    }

    /**
     * 检测巨人的真实躯干外轮廓（腰部、胸部、肩部三层高度）是否会侵入实心山体岩壁。
     */
    private static boolean hasTorsoMountainCollision(Level level, double cx, double cz,
                                                     double baseGroundY, float scale) {
        double bodyRadius = Mth.clamp(scale * 0.25D, 0.45D, 12.5D);
        double[] heightFractions = {0.72D, 1.15D, 1.52D}; // 约对应腰部、胸部、双肩
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (double frac : heightFractions) {
            int checkY = Mth.clamp(Mth.floor(baseGroundY + scale * frac), minY, maxY);
            int hitsAtBand = 0;
            for (double[] dir : TORSO_RING_DIRS) {
                int bx = Mth.floor(cx + dir[0] * bodyRadius);
                int bz = Mth.floor(cz + dir[1] * bodyRadius);
                pos.set(bx, checkY, bz);
                if (isSolidTerrain(level, pos, scale)) {
                    // 确认不是孤立单格浮空方砖，而是连续至少 2 格的真实山岩墙体
                    pos.set(bx, Math.min(maxY, checkY + 1), bz);
                    boolean thick = isSolidTerrain(level, pos, scale);
                    if (!thick && checkY > minY) {
                        pos.set(bx, checkY - 1, bz);
                        thick = isSolidTerrain(level, pos, scale);
                    }
                    if (thick) {
                        hitsAtBand++;
                        if (hitsAtBand >= 2 || scale < 5.0F) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * 按真实脚掌面积（5 点脚掌垫）采样单只脚的稳固着地面高度。
     */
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

    private static boolean hasSolidOverhangWall(Level level, int bx, int bz,
                                                double groundY, int checkHeight, float scale) {
        int startY = Mth.floor(groundY) + 1;
        int endY = Math.min(level.getMaxBuildHeight() - 1, startY + checkHeight);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int consecutiveSolid = 0;

        for (int y = startY; y <= endY; y++) {
            pos.set(bx, y, bz);
            BlockState state = level.getBlockState(pos);
            if (!isPassableForGiant(state, scale) && !state.getCollisionShape(level, pos).isEmpty()) {
                consecutiveSolid++;
                if (consecutiveSolid >= 3) {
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
     * 扫描 (x, z) 处的真实固体地表顶面 Y：
     * 向下穿透开放空气时一直搜寻至世界底面，绝不在半空中把 refY 伪造成隐形地板！
     */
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

        // 向下完整搜索至真实地面/海底（彻底杜绝 44 格高空处返回 refY 导致悬空踏空！）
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
