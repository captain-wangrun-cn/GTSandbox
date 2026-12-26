package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 巨大娘双端一致的正向/逆向运动学（FK / 2-Bone IK）与简易避障计算器：
 *
 * 坐标系对应 giantess_dummy.geo.json（总高 32px = 2 blocks，1px = scale / 16 blocks）：
 * - 模型局部正面朝向 -Z，+X 为左侧，+Y 为向上
 * - 实体 yBodyRot = 0 时面向 +Z（南），因此将模型局部 (lx, ly, lz) 绕 Y 轴旋转 (180° - yBodyRot) 映射到世界坐标
 */
public final class GiantessKinematics {

    private GiantessKinematics() {
    }

    /**
     * 2-Bone IK 解算结果（角度制，与 GeckoLib / Bedrock 骨骼旋转约定对齐）：
     * - upperPitchDeg: 上臂绕 X 轴旋转（负值向前抬起）
     * - upperRollDeg:  上臂绕 Z 轴旋转（正值向外展开/右臂向右、左臂反向）
     * - lowerPitchDeg: 小臂相对上臂绕 X 轴旋转（负值向前弯曲手肘）
     */
    public record ArmIKResult(float upperPitchDeg, float upperRollDeg, float lowerPitchDeg) {
        public static final ArmIKResult ZERO = new ArmIKResult(0.0F, 0.0F, 0.0F);
    }

    /**
     * 将模型局部像素坐标（单位：px，脚底中心为原点）转换为世界坐标。
     */
    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, double pxX, double pxY, double pxZ) {
        double unit = entity.getGiantessScale() / 16.0D;
        double lx = pxX * unit;
        double ly = pxY * unit;
        double lz = pxZ * unit;

        float yawRad = (180.0F - entity.yBodyRot) * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        double wx = entity.getX() + (lx * cos + lz * sin);
        double wy = entity.getY() + ly;
        double wz = entity.getZ() + (-lx * sin + lz * cos);
        return new Vec3(wx, wy, wz);
    }

    /**
     * 将世界坐标逆变换回模型局部像素坐标（单位：px，脚底中心为原点）。
     */
    public static Vec3 worldToModelPx(GiantessDummyEntity entity, Vec3 worldPos) {
        double unit = entity.getGiantessScale() / 16.0D;
        double dx = worldPos.x - entity.getX();
        double dy = worldPos.y - entity.getY();
        double dz = worldPos.z - entity.getZ();

        // 逆旋转：绕 Y 轴旋转 -(180° - yBodyRot)
        float yawRad = (180.0F - entity.yBodyRot) * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        double lx = dx * cos - dz * sin;
        double lz = dx * sin + dz * cos;
        return new Vec3(lx / unit, dy / unit, lz / unit);
    }

    /**
     * 绕 X 轴旋转（Pitch，负值向前抬起）。
     */
    public static Vec3 rotateX(Vec3 offset, float deg) {
        float rad = deg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        double ny = offset.y * cos - offset.z * sin;
        double nz = offset.y * sin + offset.z * cos;
        return new Vec3(offset.x, ny, nz);
    }

    /**
     * 绕 Z 轴旋转（Roll，用于手臂横向外展/内收）。
     */
    public static Vec3 rotateZ(Vec3 offset, float deg) {
        float rad = deg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        double nx = offset.x * cos - offset.y * sin;
        double ny = offset.x * sin + offset.y * cos;
        return new Vec3(nx, ny, offset.z);
    }

    /**
     * 双骨骼逆向运动学（2-Bone IK）解析解算器（在模型局部像素坐标系下计算）。
     *
     * @param shoulderPx 肩关节局部像素坐标（右臂约 (-5.5, 23, 0)）
     * @param targetPx   手掌目标局部像素坐标
     * @param upperLen   上臂长度（px，当前为 5.0）
     * @param lowerLen   小臂长度（px，当前为 6.0）
     */
    public static ArmIKResult solveArm2BoneIK(Vec3 shoulderPx, Vec3 targetPx, double upperLen, double lowerLen) {
        Vec3 diff = targetPx.subtract(shoulderPx);
        double rawDist = diff.length();
        if (rawDist < 1.0E-4D) {
            return ArmIKResult.ZERO;
        }

        double minReach = Math.abs(upperLen - lowerLen) + 0.5D;
        double maxReach = upperLen + lowerLen - 0.08D;
        double dist = Mth.clamp(rawDist, minReach, maxReach);

        // 1. 计算横向侧展角（Roll，绕 Z 轴），将目标转入该手臂的垂直运动平面
        // 自然下垂方向为 (0, -1, 0)；横向偏离为 diff.x，纵向深度平面投影为 sqrt(diff.y^2 + diff.z^2)
        double yzDist = Math.hypot(diff.y, diff.z);
        float rollDeg = (float) Math.toDegrees(Math.atan2(diff.x, Math.max(0.5D, yzDist)));
        rollDeg = Mth.clamp(rollDeg, -75.0F, 75.0F);

        // 2. 在手臂运动平面内计算目标相对自然下垂 (0, -1) 的前抬角（负值朝 -Z 正前方抬起）
        // 当目标在正前方 (-Z, y=0) 时，atan2(-diff.z, -diff.y) = +90°，对应 Pitch = -90°
        double forward = -diff.z;
        double down = -diff.y;
        float basePitchDeg = -(float) Math.toDegrees(Math.atan2(forward, down));

        // 3. 余弦定理计算肩部补偿角 alpha 与手肘弯曲角 beta
        double cosAlpha = Mth.clamp((upperLen * upperLen + dist * dist - lowerLen * lowerLen)
                / (2.0D * upperLen * dist), -1.0D, 1.0D);
        float alphaDeg = (float) Math.toDegrees(Math.acos(cosAlpha));

        double cosBeta = Mth.clamp((upperLen * upperLen + lowerLen * lowerLen - dist * dist)
                / (2.0D * upperLen * lowerLen), -1.0D, 1.0D);
        float elbowBendDeg = 180.0F - (float) Math.toDegrees(Math.acos(cosBeta));

        // 手肘自然向前屈（负值），肩部略微往后下方补偿 (+alphaDeg)，避免反关节折断
        float upperPitchDeg = Mth.clamp(basePitchDeg + alphaDeg, -175.0F, 90.0F);
        float lowerPitchDeg = Mth.clamp(-elbowBendDeg, -145.0F, -4.0F);

        return new ArmIKResult(upperPitchDeg, rollDeg, lowerPitchDeg);
    }

    /**
     * 上肢简易避障：沿肩部到目标点做方块碰撞射线检测，
     * 若前方有地形方块阻挡，则自动向上抬升目标点尝试绕过障碍。
     */
    public static Vec3 computeObstacleAwareTarget(Level level, GiantessDummyEntity entity,
                                                  Vec3 shoulderWorld, Vec3 desiredTargetWorld) {
        ClipContext ctx = new ClipContext(
                shoulderWorld,
                desiredTargetWorld,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                entity
        );
        BlockHitResult hit = level.clip(ctx);
        if (hit.getType() == HitResult.Type.MISS) {
            return desiredTargetWorld;
        }

        // 路径被固体方块挡住：尝试逐步抬高目标点（+1.5 ~ +4.5 格）绕过矮墙/地形坡
        for (double lift = 1.5D; lift <= 4.5D; lift += 1.5D) {
            Vec3 lifted = desiredTargetWorld.add(0.0D, lift, 0.0D);
            BlockHitResult retry = level.clip(new ClipContext(
                    shoulderWorld, lifted,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
            if (retry.getType() == HitResult.Type.MISS) {
                // 在原目标和抬高点之间平滑过渡，避免手离目标太远
                return desiredTargetWorld.lerp(lifted, 0.65D);
            }
        }
        return desiredTargetWorld.add(0.0D, 1.5D, 0.0D);
    }

    /**
     * 计算一条双段肢体（上段+下段）在给定俯仰与侧展角下的子部件底面中心及末端锚点（局部像素坐标）。
     *
     * @return [0]=上段底面中心(px), [1]=下段底面中心(px), [2]=末端掌心/脚底点(px)
     */
    public static Vec3[] solveTwoSegmentLimb(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperPitch, float upperRoll, float lowerPitch) {
        // 先应用 Pitch 再应用 Roll，与 Bedrock 骨骼旋转顺序近似一致
        Vec3 upperVec = rotateZ(rotateX(new Vec3(0.0D, -upperLenPx, 0.0D), upperPitch), upperRoll);
        Vec3 midJoint = pivotPx.add(upperVec);

        Vec3 lowerVec = rotateZ(rotateX(new Vec3(0.0D, -lowerLenPx, 0.0D), upperPitch + lowerPitch), upperRoll);
        Vec3 endPos = midJoint.add(lowerVec);

        Vec3 upperCenter = pivotPx.add(midJoint).scale(0.5D);
        Vec3 upperBottom = new Vec3(upperCenter.x, Math.min(pivotPx.y, midJoint.y), upperCenter.z);

        Vec3 lowerCenter = midJoint.add(endPos).scale(0.5D);
        Vec3 lowerBottom = new Vec3(lowerCenter.x, Math.min(midJoint.y, endPos.y), lowerCenter.z);

        return new Vec3[]{upperBottom, lowerBottom, endPos};
    }

    /**
     * 无 Roll 简化重载（用于下肢）。
     */
    public static Vec3[] solveTwoSegmentLimb(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperPitch, float lowerPitch) {
        return solveTwoSegmentLimb(pivotPx, upperLenPx, lowerLenPx, upperPitch, 0.0F, lowerPitch);
    }
}
