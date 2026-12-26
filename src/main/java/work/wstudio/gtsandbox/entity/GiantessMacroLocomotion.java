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
 * 超大体型宏观粗网格寻路 + 真实尺度海沟桥接 + 统一无卡树沉重地形移动引擎：
 *
 * 1. 真实尺度脚印桥接：按体型实际站宽采样 5x5 自适应网格（50x 覆盖约 17x17 格），
 *    窄于巨人脚掌/胯宽的海沟与地裂自动由两侧实心边沿承托跨越，绝不再掉进窄海沟卡死；
 * 2. 主动规避深坑：寻路阶段将安全落差上限收紧为可爬高度的 85%，防止主动走入爬不出来的深沟；
 * 3. 双手撑地脱困规划（findMantleLedge）：若意外陷入或被生成在极深宽海沟/深坑中，
 *    自动扫描高处实心坑沿并规划左右手撑地点与起身落点，交由双手 IK 撑地托起脱困；
 * 4. 非破坏性跨树：体型 >= 5x 时自动无视原木/树叶/竹子/巨型蘑菇，不破坏方块也不卡森林。
 */
public class GiantessMacroLocomotion {

    private static final float[] FAN_ANGLES_DEG = {
            0.0F, 24.0F, -24.0F, 52.0F, -52.0F, 82.0F, -82.0F, 118.0F, -118.0F
    };

    private static final float[] MANTLE_SCAN_ANGLES_DEG = {
            0.0F, 30.0F, -30.0F, 65.0F, -65.0F, 105.0F, -105.0F, 145.0F, -145.0F, 180.0F
    };

    private float smoothedMoveYaw = 0.0F;
    private boolean yawInitialized = false;
    private int stuckTicks = 0;
    private int avoidSign = 1;
    private double smoothedGroundY = Double.NaN;
    private float lastDesiredYaw = 0.0F;

    public record FootprintEval(boolean blocked, double groundY, double centerY, double maxRimY) {
    }

    /**
     * 双手撑地爬出深坑/海沟的几何方案。
     */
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

    public void resetStuckAndGround(double groundY) {
        this.stuckTicks = 0;
        this.smoothedGroundY = groundY;
    }

    /**
     * 规划本 tick 的转向与水平期望速度（实际碰撞与无弹跳高度贴合统一由 travel() 中的 moveGiantOverTerrain 执行）。
     */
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

        // 综合真实位移与碰撞状态判定卡滞（防止在海沟/山坳死胡同里原地僵住）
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

        double lookAheadDist = Mth.clamp(scale * 0.40D, 2.5D, 22.0D);
        double maxClimb = getMaxClimb(scale);
        // 安全落差不得超过可爬高度的 85%，避免主动跳进爬不出来的深海沟/峡谷！
        double safeDrop = maxClimb * 0.85D;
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

            double nearX = pos.x + dir.x * (lookAheadDist * 0.34D);
            double nearZ = pos.z + dir.z * (lookAheadDist * 0.34D);
            double midX = pos.x + dir.x * (lookAheadDist * 0.68D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.68D);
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
            if (nearEval.blocked()) {
                score -= 700.0D;
            }
            if (maxNeededClimb > maxClimb) {
                score -= 550.0D + (maxNeededClimb - maxClimb) * 20.0D;
            } else if (maxNeededClimb > 0.0D) {
                score -= maxNeededClimb * 0.65D;
            }
            if (maxDropSeen > safeDrop) {
                // 深沟/深渊高权重扣分，主动绕行
                score -= 480.0D + (maxDropSeen - safeDrop) * 18.0D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 420.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }
            if (this.stuckTicks >= 6 && offsetDeg * this.avoidSign > 0.0F) {
                score += 18.0D;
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
     * 统一执行巨人在陆地与浅海上的地形移动（含真实尺度窄沟桥接、无卡树、真实山体滑墙、零弹跳升降）。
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

        double rawGroundY = targetEval.groundY();
        if (Double.isNaN(this.smoothedGroundY) || Math.abs(rawGroundY - this.smoothedGroundY) > maxClimb * 1.5D) {
            this.smoothedGroundY = rawGroundY;
        } else {
            // 平滑稳态路线高度，避免行走时受细碎起伏影响剧烈上下颠簸
            double alpha = rawGroundY >= this.smoothedGroundY ? 0.22D : 0.28D;
            this.smoothedGroundY = Mth.lerp(alpha, this.smoothedGroundY, rawGroundY);
        }

        double desiredY = this.smoothedGroundY;
        double heightDiff = desiredY - pos.y;
        double nextY = pos.y;
        boolean onGround;

        if (heightDiff > 0.015D && heightDiff <= maxClimb) {
            double maxLiftPerTick = Mth.clamp(scale * 0.012D + 0.12D, 0.16D, 0.48D);
            nextY = pos.y + Math.min(heightDiff, maxLiftPerTick);
            vy = 0.0D;
            onGround = true;
        } else if (heightDiff < -0.06D) {
            double maxDropPerTick = Mth.clamp(scale * 0.025D + 0.18D, 0.25D, 1.15D);
            vy = Math.max(vy - 0.08D, -maxDropPerTick);
            nextY = pos.y + vy;
            if (nextY <= desiredY) {
                nextY = desiredY;
                vy = 0.0D;
                onGround = true;
            } else {
                onGround = false;
            }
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
     * 扫描巨人四周高处实心台沿/坑沿，规划「双手撑地爬出深坑/海沟」方案：
     * - 仅选择高度位于 [pos.y + minRim, pos.y + scale * 1.65] 且上方净空可站立的实心边缘；
     * - 给出左右手撑地世界坐标（分列在爬升方向两侧 ±4.5 px）与翻上台沿后的安全落脚点。
     */
    @Nullable
    public static MantlePlan findMantleLedge(GiantessDummyEntity entity, float preferredYaw) {
        Level level = entity.level();
        float scale = entity.getGiantessScale();
        Vec3 pos = entity.position();

        double minRimLift = Math.max(2.0D, scale * 0.14D);
        double maxRimLift = Math.max(4.0D, scale * 1.65D);
        double handLateral = Mth.clamp(scale * 0.28D, 0.8D, 14.0D);
        double[] scanRadii = {
                Mth.clamp(scale * 0.24D, 1.8D, 12.0D),
                Mth.clamp(scale * 0.42D, 3.0D, 21.0D),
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

                // 用大向上搜索量寻找比当前位置更高的坑沿表面
                double rimY = sampleHighRimY(level, edgeX, edgeZ, pos.y, scale, maxRimLift);
                double lift = rimY - pos.y;
                if (lift < minRimLift || lift > maxRimLift) {
                    continue;
                }

                // 验证台沿后方一站步处确实是可站立的开放高地（不是更陡的绝壁墙面）
                double standDist = dist + Mth.clamp(scale * 0.22D, 1.5D, 10.0D);
                double standX = pos.x + forward.x * standDist;
                double standZ = pos.z + forward.z * standDist;
                double standY = sampleHighRimY(level, standX, standZ, rimY - 1.0D, scale, getMaxClimb(scale));
                if (Math.abs(standY - rimY) > Math.max(3.0D, scale * 0.24D)) {
                    continue;
                }

                // 为左右手各自贴地找准坑沿支撑面
                double lhX = edgeX + leftDir.x * handLateral;
                double lhZ = edgeZ + leftDir.z * handLateral;
                double rhX = edgeX - leftDir.x * handLateral;
                double rhZ = edgeZ - leftDir.z * handLateral;

                double lhY = sampleHighRimY(level, lhX, lhZ, rimY - 2.0D, scale, maxRimLift);
                double rhY = sampleHighRimY(level, rhX, rhZ, rimY - 2.0D, scale, maxRimLift);
                // 若某侧偏低（斜角坑沿），则收拢到手沿参考高度附近保证双手受力自然
                if (Math.abs(lhY - rimY) > Math.max(2.5D, scale * 0.22D)) {
                    lhY = rimY;
                }
                if (Math.abs(rhY - rimY) > Math.max(2.5D, scale * 0.22D)) {
                    rhY = rimY;
                }

                double score = 100.0D - Math.abs(offsetDeg) * 0.45D - dist * 0.9D - lift * 0.35D;
                if (score > bestScore) {
                    bestScore = score;
                    bestPlan = new MantlePlan(
                            candYaw,
                            new Vec3(lhX, lhY + 0.15D, lhZ),
                            new Vec3(rhX, rhY + 0.15D, rhZ),
                            new Vec3(standX, standY, standZ),
                            Math.max(rimY, standY)
                    );
                }
            }
        }
        return bestPlan;
    }

    /**
     * 专门用于寻找深坑上方可抓握高地台沿的表面高度（向上搜索范围覆盖整个肩臂可达高度）。
     */
    private static double sampleHighRimY(Level level, double x, double z,
                                         double refY, float scale, double maxLift) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int startY = Mth.clamp(Mth.floor(refY + 0.5D), minY, maxY);
        int upperLimit = Math.min(maxY, Mth.floor(refY + maxLift) + 2);
        int requiredAir = scale >= 8.0F ? 4 : 2;

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, startY, bz);
        int y = startY;
        while (y <= upperLimit) {
            pos.set(bx, y, bz);
            if (!isSolidTerrain(level, pos, scale)) {
                // 检查脚下是不是实心台面且上方拥有足够站立净空
                if (y > minY) {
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
            }
            y++;
        }
        return refY;
    }

    /**
     * 真实尺度 5x5 自适应脚印扫描：
     * - 覆盖巨人真实站宽（50x 约 17x17 格），窄于身体宽度的海沟/地裂自动由两侧实心高岸桥接承托，绝不掉入；
     * - 固定 25 次采样，任何体型下 CPU 开销恒定；
     * - 面对真实山壁（>= 25% 采样点不可攀爬）时可靠判定阻挡。
     */
    public static FootprintEval evaluateFootprint(Level level, double cx, double cz,
                                                  double refY, float scale, double maxClimb) {
        double stanceHalfW = Mth.clamp(scale * 0.18D, 0.45D, 8.5D);
        double centerY = sampleSolidGroundY(level, cx, cz, refY, scale);

        double[] heights = new double[25];
        int validCount = 0;
        int blockedCount = 0;
        double maxRimY = refY;
        int overhangCheckH = Mth.clamp(Mth.ceil(scale * 0.65F), 2, 20);

        for (int ix = -2; ix <= 2; ix++) {
            double sx = cx + (ix * 0.5D) * stanceHalfW;
            for (int iz = -2; iz <= 2; iz++) {
                double sz = cz + (iz * 0.5D) * stanceHalfW;
                double colY = sampleSolidGroundY(level, sx, sz, refY, scale);
                if (colY > maxRimY) {
                    maxRimY = colY;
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

        // >= 6/25（24%）采样点遇陡峭绝壁即阻挡；孤立小石块不会卡住巨大身体
        boolean blocked = blockedCount >= 6 || validCount == 0;

        double groundY = centerY;
        if (validCount > 0) {
            Arrays.sort(heights, 0, validCount);
            // 取 78 分位支撑高：跨过窄于身宽的海沟/地裂时，直接稳踩两侧实心河岸而不下陷！
            int idx = Mth.clamp((int) Math.floor((validCount - 1) * 0.78D), 0, validCount - 1);
            groundY = heights[idx];
        }
        return new FootprintEval(blocked, groundY, centerY, maxRimY);
    }

    /**
     * 按真实脚掌面积（5 点脚掌垫）采样单只脚的稳固着地面高度：
     * 50x 巨人单只脚就有 12.5 格宽，踩过 4~6 格宽窄裂隙/海沟时由脚掌边缘稳稳桥接，不再把脚捅进深沟里！
     */
    public static double sampleFootSurfaceY(Level level, double x, double z, double refY, float scale) {
        double padR = Mth.clamp(scale * 0.095D, 0.0D, 4.5D);
        if (padR < 0.45D) {
            return sampleSolidGroundY(level, x, z, refY, scale);
        }
        double maxClimb = getMaxClimb(scale);
        double[] pts = new double[5];
        pts[0] = sampleSolidGroundY(level, x, z, refY, scale);
        pts[1] = sampleSolidGroundY(level, x + padR, z + padR, refY, scale);
        pts[2] = sampleSolidGroundY(level, x + padR, z - padR, refY, scale);
        pts[3] = sampleSolidGroundY(level, x - padR, z + padR, refY, scale);
        pts[4] = sampleSolidGroundY(level, x - padR, z - padR, refY, scale);

        double[] climbable = new double[5];
        int count = 0;
        for (double py : pts) {
            if (py - refY <= maxClimb) {
                climbable[count++] = py;
            }
        }
        if (count == 0) {
            Arrays.sort(pts);
            return pts[0];
        }
        Arrays.sort(climbable, 0, count);
        // 取倒数第二高（约 75 分位），既能可靠桥接脚底窄裂隙，又不会被角落一根单格石柱顶歪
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
     * 从当前参考高度附近出发扫描 (x, z) 处的真实固体地表顶面 Y（防高空浮空岛误判）。
     */
    public static double sampleSolidGroundY(Level level, double x, double z, double refY, float scale) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);

        int maxClimbBlocks = Mth.ceil(getMaxClimb(scale));
        int searchUp = Mth.clamp(maxClimbBlocks + 6, 6, 34);
        int searchDown = Mth.clamp(Mth.ceil(scale * 0.75F), 8, 44);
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

        int lowerLimit = Math.max(minY, baseY - searchDown);
        for (int y = baseY - 1; y >= lowerLimit; y--) {
            pos.set(bx, y, bz);
            if (isSolidTerrain(level, pos, scale)) {
                BlockState state = level.getBlockState(pos);
                VoxelShape shape = state.getCollisionShape(level, pos);
                return y + shape.max(Direction.Axis.Y);
            }
        }
        return refY;
    }

    private static boolean isSolidTerrain(Level level, BlockPos pos, float scale) {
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
