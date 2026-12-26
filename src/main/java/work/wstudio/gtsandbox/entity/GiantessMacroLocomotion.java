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

import java.util.Arrays;

/**
 * 超大体型宏观粗网格寻路 + 统一无卡树沉重地形移动引擎：
 *
 * 1. 非破坏性跨树：体型 >= 5x（10 格高）时自动忽略原木/树叶/竹子/巨型蘑菇等自然植被，
 *    绝不破坏方块，也绝不再被森林里的树干或树冠卡死；
 * 2. 防浮空岛干扰的本地地表扫描：从脚底附近出发向上脱出实心坡面、向下搜寻真地面，
 *    不被高空浮空岛或树冠误判高度；
 * 3. 统一脚印网格地形移动（moveGiantOverTerrain）：全列扫描核心脚印，识别真实绝壁/山体并平滑滑墙，
 *    对可跨坡度做零超调阻尼抬升与真实重力降落，杜绝单帧瞬移弹跳与小石块抖动。
 */
public class GiantessMacroLocomotion {

    private static final float[] FAN_ANGLES_DEG = {
            0.0F, 24.0F, -24.0F, 52.0F, -52.0F, 82.0F, -82.0F, 118.0F, -118.0F
    };

    private float smoothedMoveYaw = 0.0F;
    private boolean yawInitialized = false;
    private int stuckTicks = 0;
    private int avoidSign = 1;
    private double smoothedGroundY = Double.NaN;

    public record FootprintEval(boolean blocked, double groundY, double centerY) {
    }

    /**
     * 规划本 tick 的转向与水平期望速度（实际碰撞与无弹跳高度贴合统一由 travel() 中的 moveGiantOverTerrain 执行）。
     *
     * @return 是否仍在移动（到达安全停步距返回 false）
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

        // 统计真实受阻卡滞帧数，必要时偏置绕行方向防止左右摇摆
        if (entity.horizontalCollision) {
            this.stuckTicks++;
            if (this.stuckTicks % 35 == 0) {
                this.avoidSign = -this.avoidSign;
            }
        } else {
            this.stuckTicks = Math.max(0, this.stuckTicks - 2);
        }

        float scale = entity.getGiantessScale();
        Level level = entity.level();

        double lookAheadDist = Mth.clamp(scale * 0.38D, 2.5D, 20.0D);
        double maxClimb = getMaxClimb(scale);
        double maxDrop = Mth.clamp(scale * 0.72D, 4.0D, 36.0D);
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        double curGroundY = sampleSolidGroundY(level, pos.x, pos.z, pos.y, scale);

        float bestYaw = desiredYaw;
        double bestScore = -1.0E9D;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            double nearX = pos.x + dir.x * (lookAheadDist * 0.32D);
            double nearZ = pos.z + dir.z * (lookAheadDist * 0.32D);
            double midX = pos.x + dir.x * (lookAheadDist * 0.65D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.65D);
            double farX = pos.x + dir.x * lookAheadDist;
            double farZ = pos.z + dir.z * lookAheadDist;

            FootprintEval nearEval = evaluateFootprint(level, nearX, nearZ, curGroundY, scale, maxClimb);
            double midY = sampleSolidGroundY(level, midX, midZ, nearEval.groundY(), scale);
            double farY = sampleSolidGroundY(level, farX, farZ, midY, scale);

            double maxNeededClimb = Math.max(
                    nearEval.groundY() - curGroundY,
                    Math.max(midY - curGroundY, farY - curGroundY));
            double dropFar = curGroundY - farY;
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
            if (dropFar > maxDrop) {
                score -= 300.0D + (dropFar - maxDrop) * 10.0D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 400.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }
            // 受阻时给一侧小幅偏好，快速绕过对称山体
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

        // 仅设置期望水平速度与非正 vy，由 travel() 统一执行零弹跳地形移动
        double curVy = Math.min(entity.getDeltaMovement().y, 0.0D);
        entity.setDeltaMovement(vx, curVy, vz);
        return true;
    }

    /**
     * 统一执行巨人在陆地与浅海上的地形移动（替代原版易被树干/2格坡卡死的刚性碰撞箱 move）：
     * - 自动忽略树干/树叶等植被（不破坏方块、不卡树）；
     * - 遇到真实绝壁（> maxClimb）或山体悬崖则阻挡并自动沿墙面滑动；
     * - 垂直高度严格跟随脚印 70 分位真实地表做零超调阻尼升降，完全杜绝“抬脚弹起”或瞬间弹飞。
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
                // 沿 X 或 Z 单轴尝试滑墙绕过山壁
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

        // 对脚印真实地表做轻微低通滤波，滤掉单格碎石微抖，同时不引入任何与抬脚周期相关的波浪
        double rawGroundY = targetEval.groundY();
        if (Double.isNaN(this.smoothedGroundY) || Math.abs(rawGroundY - this.smoothedGroundY) > maxClimb * 1.5D) {
            this.smoothedGroundY = rawGroundY;
        } else {
            // 若地面上升幅度在可跨范围内，平滑跟随；下落时直接让重力接管
            if (rawGroundY >= this.smoothedGroundY) {
                this.smoothedGroundY = Mth.lerp(0.28D, this.smoothedGroundY, rawGroundY);
            } else {
                this.smoothedGroundY = Mth.lerp(0.35D, this.smoothedGroundY, rawGroundY);
            }
        }

        double desiredY = Math.max(this.smoothedGroundY, targetEval.centerY() - scale * 0.08D);
        double heightDiff = desiredY - pos.y;
        double nextY = pos.y;
        boolean onGround;

        if (heightDiff > 0.015D && heightDiff <= maxClimb) {
            // 沉重、严格限速、绝不超调的阻尼爬坡
            double maxLiftPerTick = Mth.clamp(scale * 0.012D + 0.12D, 0.16D, 0.48D);
            nextY = pos.y + Math.min(heightDiff, maxLiftPerTick);
            vy = 0.0D;
            onGround = true;
        } else if (heightDiff < -0.06D) {
            // 真实重力加速下落并精确贴地，绝不穿地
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
            // 平地稳稳贴合，零垂直抖动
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

        // 未持续输入移动指令时快速平顺减速，同时若撞山则水平速度归零防止原地踏步
        double actualVx = nextX - pos.x;
        double actualVz = nextZ - pos.z;
        entity.setDeltaMovement(actualVx * 0.55D, vy, actualVz * 0.55D);
        entity.calculateEntityAnimation(false);
    }

    /**
     * 全列扫描巨人核心脚印下的真实地表与山体阻挡：
     * - 忽略树干/树叶/水体/草丛；
     * - 检测不可跨越的陡峭山壁（> maxClimb）与实体山体悬檐；
     * - 取脚印内非阻挡列的 70 分位高度，兼顾稳健爬坡与滤除单格小石块凸起。
     */
    public static FootprintEval evaluateFootprint(Level level, double cx, double cz,
                                                  double refY, float scale, double maxClimb) {
        double radius = Mth.clamp(scale * 0.11D, 0.40D, 2.1D);
        int minX = Mth.floor(cx - radius);
        int maxX = Mth.floor(cx + radius);
        int minZ = Mth.floor(cz - radius);
        int maxZ = Mth.floor(cz + radius);

        double centerY = sampleSolidGroundY(level, cx, cz, refY, scale);
        int maxCols = (maxX - minX + 1) * (maxZ - minZ + 1);
        double[] heights = new double[maxCols];
        int validCount = 0;
        int blockedCount = 0;
        int overhangCheckH = Mth.clamp(Mth.ceil(scale * 0.65F), 2, 20);

        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                double colY = sampleSolidGroundY(level, bx + 0.5D, bz + 0.5D, refY, scale);
                boolean colBlocked = (colY - refY) > maxClimb
                        || hasSolidOverhangWall(level, bx, bz, colY, overhangCheckH, scale);
                if (colBlocked) {
                    blockedCount++;
                } else {
                    heights[validCount++] = colY;
                }
            }
        }

        // 巨大体型时允许忽略脚印最外缘 1 个孤立碎块，遇到 2 列及以上的真实岩壁则判定阻挡
        int blockThreshold = maxCols <= 4 ? 1 : 2;
        boolean blocked = blockedCount >= blockThreshold || validCount == 0;

        double groundY = centerY;
        if (validCount > 0) {
            Arrays.sort(heights, 0, validCount);
            int idx = Mth.clamp((int) Math.floor((validCount - 1) * 0.70D), 0, validCount - 1);
            double p70 = heights[idx];
            groundY = Math.abs(centerY - refY) <= maxClimb
                    ? (p70 * 0.65D + centerY * 0.35D)
                    : p70;
        }
        return new FootprintEval(blocked, groundY, centerY);
    }

    /**
     * 检测地表上方是否存在连续 >= 3 格的实心山体悬崖/洞顶（忽略植被），防止巨人钻山洞或穿山壁。
     */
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
     * 从当前参考高度附近出发扫描 (x, z) 处的真实固体地表顶面 Y：
     * - 若当前高度处于实心地形内部，则向上寻找拥有足够通透空间的开放坡顶（彻底免疫高空浮空岛误判！）；
     * - 若当前高度为可通行空间（空气/水/树叶/大体型时的树干），则向下搜索真实固体地面。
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
            // 位于山坡/台阶实心内部：向上寻找开放地表顶面（需上方至少有 2 格可通行净空）
            int upperLimit = Math.min(maxY, baseY + searchUp);
            int requiredAir = scale >= 6.0F ? 3 : 2;
            int y = baseY;
            while (y <= upperLimit) {
                pos.set(bx, y, bz);
                if (!isSolidTerrain(level, pos, scale)) {
                    // 验证此空隙不是悬崖内部 1 格小洞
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
            // 超出可爬极限的绝壁：返回明显高于 refY + maxClimb 的高度以触发阻挡
            return baseY + searchUp + 1.0D;
        }

        // 当前在开放空气/水中：向下寻找第一层真实固体地表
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

    /**
     * 测量某固体地表点上方的水深（格）。
     */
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

    /**
     * 判定某方块对当前体型的巨人是否属于可跨过/无阻挡的自然软植被（不破坏方块）：
     * - 树叶、草花、藤蔓、树苗、积雪、竹子、巨型蘑菇始终不阻挡；
     * - 体型 >= 5x（10 格高以上）时，树木原木与红树根同样不再卡死巨人行走。
     */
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
