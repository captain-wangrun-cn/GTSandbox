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

/**
 * 超大体型宏观粗网格寻路与「零弹跳沉重阻尼」涉水/跨坡运动引擎：
 *
 * 1. 前方 7 方向粗网格扫描真实固体地表，自动绕开绝壁与深海沟；
 * 2. 彻底取消向上的抛射速度冲量 vy，改为基于“双脚真实支撑面高度 + 脚下地表”的零超调阻尼抬升，
 *    无论地形如何起伏都不会猛地弹起来，呈现千吨巨人的厚重惯性感；
 * 3. 水深未淹过腰部时视浅海若平地，绝不被沙滩卡死。
 */
public class GiantessMacroLocomotion {

    private static final float[] FAN_ANGLES_DEG = {0.0F, 28.0F, -28.0F, 58.0F, -58.0F, 90.0F, -90.0F};

    private float smoothedMoveYaw = 0.0F;
    private boolean yawInitialized = false;

    /**
     * 让巨大娘朝指定世界目标点沉稳大步迈进（服务端每 tick 调用）。
     *
     * @param supportGroundY 由 BipedalGaitController 算出的当前双脚综合支撑地表高度
     * @return 是否仍在移动（到达安全停步距返回 false）
     */
    public boolean stepToward(GiantessDummyEntity entity, Vec3 targetPos,
                              double stopDistance, double speedMultiplier, double supportGroundY) {
        Vec3 pos = entity.position();
        double dx = targetPos.x - pos.x;
        double dz = targetPos.z - pos.z;
        double horizDist = Math.hypot(dx, dz);

        if (horizDist <= stopDistance) {
            Vec3 cur = entity.getDeltaMovement();
            entity.setDeltaMovement(cur.x * 0.45D, Math.min(cur.y, 0.0D), cur.z * 0.45D);
            return false;
        }

        float scale = entity.getGiantessScale();
        Level level = entity.level();

        double lookAheadDist = Mth.clamp(scale * 0.34D, 2.0D, 18.0D);
        double maxClimb = Mth.clamp(scale * 0.46D, 2.0D, 24.0D);
        double maxDrop = Mth.clamp(scale * 0.70D, 4.0D, 36.0D);
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);

        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        double curGroundY = sampleSolidGroundY(level, pos.x, pos.z, pos.y, scale);

        float bestYaw = desiredYaw;
        double bestScore = -1.0E9D;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            double midX = pos.x + dir.x * (lookAheadDist * 0.5D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.5D);
            double farX = pos.x + dir.x * lookAheadDist;
            double farZ = pos.z + dir.z * lookAheadDist;

            double midY = sampleSolidGroundY(level, midX, midZ, curGroundY, scale);
            double farY = sampleSolidGroundY(level, farX, farZ, midY, scale);

            double maxNeededClimb = Math.max(midY - curGroundY, farY - curGroundY);
            double dropFar = curGroundY - farY;
            double waterDepth = sampleWaterDepth(level, farX, farZ, farY);

            double score = 100.0D - Math.abs(offsetDeg) * 1.15D;
            if (maxNeededClimb > maxClimb) {
                score -= 500.0D + (maxNeededClimb - maxClimb) * 20.0D;
            } else if (maxNeededClimb > 0.0D) {
                score -= maxNeededClimb * 0.8D;
            }
            if (dropFar > maxDrop) {
                score -= 300.0D + (dropFar - maxDrop) * 10.0D;
            }
            if (waterDepth > maxWadeDepth) {
                score -= 400.0D + (waterDepth - maxWadeDepth) * 12.0D;
            }

            if (score > bestScore) {
                bestScore = score;
                bestYaw = candYaw;
            }
        }

        // 平滑沉稳转向
        if (!this.yawInitialized) {
            this.smoothedMoveYaw = entity.yBodyRot;
            this.yawInitialized = true;
        }
        float turnRate = Mth.clamp(0.16F - scale * 0.0012F, 0.07F, 0.16F);
        this.smoothedMoveYaw = Mth.rotLerp(turnRate, this.smoothedMoveYaw, bestYaw);
        entity.yBodyRot = this.smoothedMoveYaw;
        entity.setYRot(this.smoothedMoveYaw);

        // 巨人体型等比速度（略微克制以强化千吨沉稳感，同时保持大跨步推进）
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

        // ==================== 零弹跳沉重阻尼质心抬升 ====================
        // 综合当前中心点、短前瞻脚沿与双脚实际着陆高度，防止被孤立尖石瞬间顶飞
        double nextX = pos.x + vx;
        double nextZ = pos.z + vz;
        double underNextY = sampleSolidGroundY(level, nextX, nextZ, pos.y, scale);
        double frontEdgeY = sampleSolidGroundY(level,
                pos.x + moveDir.x * Math.max(1.0D, scale * 0.10D),
                pos.z + moveDir.z * Math.max(1.0D, scale * 0.10D),
                pos.y, scale);

        // 以双脚支撑高度为主，仅当前方确实碰到坡面阻挡（horizontalCollision）时才参考前沿高度平滑抬过
        double desiredBodyY = entity.horizontalCollision
                ? Math.max(supportGroundY, Math.min(frontEdgeY, pos.y + maxClimb))
                : (supportGroundY * 0.65D + underNextY * 0.35D);

        double heightDiff = desiredBodyY - pos.y;
        double vy = Math.min(entity.getDeltaMovement().y, 0.0D); // 严禁任何向上抛射惯性！

        if (heightDiff > 0.02D && heightDiff <= maxClimb) {
            // 沉重、严格限速、绝不超调的逐帧平滑抬升（物理上 100% 不可能弹起来）
            double maxLiftPerTick = Mth.clamp(scale * 0.012D + 0.08D, 0.12D, 0.48D);
            double lift = Math.min(heightDiff, maxLiftPerTick);
            entity.setPos(pos.x, pos.y + lift, pos.z);
            vy = 0.0D;
        } else if (heightDiff < -0.15D) {
            // 下坡沉稳压实重力，不飘空
            double maxDropPerTick = Mth.clamp(scale * 0.025D + 0.15D, 0.25D, 0.90D);
            vy = Math.max(vy - 0.08D, -maxDropPerTick);
        }

        entity.setDeltaMovement(vx, vy, vz);
        entity.hurtMarked = true;

        if (entity.tickCount % 4 == 0 && scale >= 6.0F) {
            clearFragileFoliage(level, entity, scale);
        }
        return true;
    }

    /**
     * 扫描指定水平坐标 (x, z) 处的真实固体地表顶面 Y（穿透空气、水体、树叶和草丛）。
     */
    public static double sampleSolidGroundY(Level level, double x, double z, double refY, float scale) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);

        int searchUp = Mth.clamp(Mth.ceil(scale * 0.55F), 4, 32);
        int searchDown = Mth.clamp(Mth.ceil(scale * 0.70F), 6, 40);
        int startY = Math.min(level.getMaxBuildHeight() - 1, Mth.floor(refY) + searchUp);
        int minY = Math.max(level.getMinBuildHeight(), Mth.floor(refY) - searchDown);

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = startY; y >= minY; y--) {
            pos.set(bx, y, bz);
            BlockState state = level.getBlockState(pos);
            if (isPassableForGiant(state)) {
                continue;
            }
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (!shape.isEmpty()) {
                return y + shape.max(Direction.Axis.Y);
            }
        }
        return refY;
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

    public static boolean isPassableForGiant(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return true;
        }
        return state.is(BlockTags.LEAVES)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.REPLACEABLE)
                || state.is(Blocks.SNOW);
    }

    private static void clearFragileFoliage(Level level, GiantessDummyEntity entity, float scale) {
        int radius = Mth.clamp(Mth.floor(scale * 0.16F), 1, 5);
        int height = Mth.clamp(Mth.floor(scale * 0.45F), 2, 12);
        BlockPos center = entity.blockPosition();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int broken = 0;

        for (int dy = 0; dy <= height && broken < 24; dy++) {
            for (int dx = -radius; dx <= radius && broken < 24; dx++) {
                for (int dz = -radius; dz <= radius && broken < 24; dz++) {
                    pos.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    BlockState state = level.getBlockState(pos);
                    if (state.is(BlockTags.LEAVES)) {
                        level.destroyBlock(pos, false, entity);
                        broken++;
                    }
                }
            }
        }
    }
}
