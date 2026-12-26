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
 * 超大体型宏观粗网格寻路与涉水/跨坡运动引擎（Macro Locomotion）：
 *
 * 彻底取代原版为 1x2 小生物设计的逐格寻路与浅水卡死机制：
 * 1. 按体型 scale 等比采样前方扇形 5 个候选方向的真实固体地表高度（穿透水面、忽略树叶/草丛）；
 * 2. 只要高度差 <= maxClimbHeight (scale * 0.45) 且水深 <= waistDepth (scale * 0.85)，判定可大步通行；
 * 3. 遇到真正过不去的百米悬崖或极深大洋时，自动偏向评分最高的可通行侧向绕行；
 * 4. 驱动大体型按 Froude 视觉舒适速度平滑大步推进，并在涉水或面对高坡时直接平滑抬升跨过，
 *    不再因为脚踩 1 格浅水导致原版 onGround=false 而卡死在 2 格高的沙滩前。
 */
public class GiantessMacroLocomotion {

    private static final float[] FAN_ANGLES_DEG = {0.0F, 28.0F, -28.0F, 58.0F, -58.0F, 90.0F, -90.0F};

    private float smoothedMoveYaw = 0.0F;
    private boolean yawInitialized = false;

    /**
     * 让巨大娘朝指定世界目标点大步迈进（服务端每 tick 调用）。
     *
     * @return 是否仍在向目标移动（抵达安全距离内返回 false）
     */
    public boolean stepToward(GiantessDummyEntity entity, Vec3 targetPos, double stopDistance, double speedMultiplier) {
        Vec3 pos = entity.position();
        double dx = targetPos.x - pos.x;
        double dz = targetPos.z - pos.z;
        double horizDist = Math.hypot(dx, dz);

        if (horizDist <= stopDistance) {
            // 平滑减速停稳
            Vec3 cur = entity.getDeltaMovement();
            entity.setDeltaMovement(cur.x * 0.5D, cur.y, cur.z * 0.5D);
            return false;
        }

        float scale = entity.getGiantessScale();
        Level level = entity.level();

        // 1. 体型自适应物理参数
        double lookAheadDist = Mth.clamp(scale * 0.34D, 2.0D, 18.0D);       // 探测前瞻距：50x 探测前方 17 格
        double maxClimb = Mth.clamp(scale * 0.46D, 2.0D, 24.0D);            // 最大一步跨坡高：50x 可跨 23 格山坡
        double maxDrop = Mth.clamp(scale * 0.70D, 4.0D, 36.0D);             // 最大敢迈下的落差
        double maxWadeDepth = Mth.clamp(scale * 0.85D, 1.5D, 45.0D);        // 腰部涉水深度上限

        // 2. 在前方扇形方向上做粗网格地形评分，选出最佳可行进方向（自动绕开百米绝壁与深渊）
        float desiredYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        double curGroundY = sampleSolidGroundY(level, pos.x, pos.z, pos.y, scale);

        float bestYaw = desiredYaw;
        double bestTargetGroundY = curGroundY;
        double bestScore = -1.0E9D;

        for (float offsetDeg : FAN_ANGLES_DEG) {
            float candYaw = desiredYaw + offsetDeg;
            Vec3 dir = Vec3.directionFromRotation(0.0F, candYaw);

            // 沿候选方向检查中点和远点两处采样，避免一脚踩进深坑或撞上绝壁
            double midX = pos.x + dir.x * (lookAheadDist * 0.5D);
            double midZ = pos.z + dir.z * (lookAheadDist * 0.5D);
            double farX = pos.x + dir.x * lookAheadDist;
            double farZ = pos.z + dir.z * lookAheadDist;

            double midY = sampleSolidGroundY(level, midX, midZ, curGroundY, scale);
            double farY = sampleSolidGroundY(level, farX, farZ, midY, scale);

            double climbMid = midY - curGroundY;
            double climbFar = farY - curGroundY;
            double maxNeededClimb = Math.max(climbMid, climbFar);
            double dropFar = curGroundY - farY;

            // 计算采样点水深（仅超过腰部才算障碍，浅海海湾直接无视！）
            double waterDepth = sampleWaterDepth(level, farX, farZ, farY);

            double score = 100.0D - Math.abs(offsetDeg) * 1.15D;
            if (maxNeededClimb > maxClimb) {
                score -= 500.0D + (maxNeededClimb - maxClimb) * 20.0D;
            } else if (maxNeededClimb > 0.0D) {
                // 略微偏好平缓路线，但可爬坡完全放行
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
                bestTargetGroundY = Math.max(midY, Math.min(farY, curGroundY + maxClimb));
            }
        }

        // 3. 平滑转向（大体型转身沉稳不抽搐）
        if (!this.yawInitialized) {
            this.smoothedMoveYaw = entity.yBodyRot;
            this.yawInitialized = true;
        }
        float turnRate = Mth.clamp(0.18F - scale * 0.0012F, 0.08F, 0.18F);
        this.smoothedMoveYaw = Mth.rotLerp(turnRate, this.smoothedMoveYaw, bestYaw);
        entity.yBodyRot = this.smoothedMoveYaw;
        entity.setYRot(this.smoothedMoveYaw);

        // 4. 按巨人体型等比计算推进速度（10x ≈ 0.42 格/tick，50x ≈ 1.15 格/tick，大步流星跨海越岭）
        double baseBlocksPerTick = 0.105D * Math.pow(scale, 0.62D) * speedMultiplier;
        baseBlocksPerTick = Mth.clamp(baseBlocksPerTick, 0.12D, 1.45D);

        // 接近停步距离时温和减速
        double slowZone = Math.max(3.0D, scale * 0.35D);
        if (horizDist - stopDistance < slowZone) {
            double factor = Mth.clamp((horizDist - stopDistance) / slowZone, 0.25D, 1.0D);
            baseBlocksPerTick *= factor;
        }

        Vec3 moveDir = Vec3.directionFromRotation(0.0F, this.smoothedMoveYaw);
        double vx = moveDir.x * baseBlocksPerTick;
        double vz = moveDir.z * baseBlocksPerTick;

        // 5. 智能跨坡与涉水垂直抬升（彻底消除“踩浅水导致原版 stepUp 失效、对着 2 格沙滩狂蹭”的问题！）
        double nextX = pos.x + vx;
        double nextZ = pos.z + vz;
        double frontFootY = sampleSolidGroundY(level,
                pos.x + moveDir.x * Math.max(1.2D, scale * 0.14D),
                pos.z + moveDir.z * Math.max(1.2D, scale * 0.14D),
                pos.y, scale);
        double underCenterY = sampleSolidGroundY(level, nextX, nextZ, pos.y, scale);
        double desiredSurfaceY = Math.max(underCenterY, Math.min(frontFootY, bestTargetGroundY));

        double vy = entity.getDeltaMovement().y;
        double heightToClimb = desiredSurfaceY - pos.y;

        if (heightToClimb > 0.05D && heightToClimb <= maxClimb) {
            // 平滑抬升跨上沙滩/山坡（哪怕脚底泡在浅海里也照样稳稳抬上去！）
            double climbSpeed = Mth.clamp(heightToClimb * 0.38D + 0.18D, 0.20D, Math.max(0.85D, scale * 0.045D));
            vy = climbSpeed;
            // 若主实体被低矮沙滩方块水平卡住，轻微辅助推进越过门槛
            if (entity.horizontalCollision && heightToClimb <= maxClimb) {
                entity.setPos(pos.x, pos.y + Math.min(heightToClimb, Math.max(1.0D, scale * 0.12D)), pos.z);
            }
        } else if (heightToClimb < -0.25D && entity.onGround()) {
            // 下坡贴地微重力
            vy = Math.min(vy, -0.15D);
        }

        entity.setDeltaMovement(vx, vy, vz);
        entity.hurtMarked = true;

        // 6. 顺手拨开/踩碎脚部极脆弱植被（树叶、草、花、灌木），避免被树冠卡住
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

    /**
     * 对巨型躯体来说可直接穿透忽略的非承重方块（空气、水、树叶、花草、雪片等）。
     */
    public static boolean isPassableForGiant(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return true;
        }
        return state.is(BlockTags.LEAVES)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.REPLACEABLE)
                || state.is(Blocks.SNOW);
    }

    /**
     * 轻度清理主实体下盘碰到的树叶/杂草（不破坏泥土、石头、原木与任何玩家建筑）。
     */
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
