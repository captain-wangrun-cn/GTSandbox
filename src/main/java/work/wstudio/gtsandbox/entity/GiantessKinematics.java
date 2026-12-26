package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 巨大娘双端一致的正向/逆向运动学（FK / 2-Bone IK）与简易避障计算器。
 *
 * 坐标系严格对齐 Minecraft 右手系与 GeckoLib 4 骨骼矩阵（R_z * R_y * R_x）：
 * - 模型局部坐标（px）：脚底中心为原点，+X = 模型左侧，+Y = 上方，-Z = 模型正前方
 * - Minecraft 实体 yBodyRot = 0 时面朝 +Z（南）：
 *     forward = (-sin(yaw), 0,  cos(yaw))   对应模型 -Z
 *     left    = ( cos(yaw), 0,  sin(yaw))   对应模型 +X
 *     up      = ( 0,        1,  0       )   对应模型 +Y
 * - GeckoLib 旋转角正方向（右手螺旋）：
 *     rotX > 0：将下垂肢体 (0, -1, 0) 向模型正前方 (-Z) 抬起 / 手肘向前屈
 *     rotY > 0：将正前方 (-Z) 转向模型右侧 (-X)；rotY < 0 转向模型左侧 (+X)
 */
public final class GiantessKinematics {

    private GiantessKinematics() {
    }

    /**
     * 2-Bone IK 解算结果（角度制，直接对应 GeckoLib CoreGeoBone 的 rotX / rotY）：
     * - upperRotXDeg: 上臂绕 X 轴旋转（正值向前抬起）
     * - upperRotYDeg: 上臂绕 Y 轴水平偏航（正值偏向右/-X，负值偏向左/+X）
     * - lowerRotXDeg: 小臂相对上臂绕 X 轴弯曲（正值向前自然弯肘）
     */
    public record ArmIKResult(float upperRotXDeg, float upperRotYDeg, float lowerRotXDeg) {
        public static final ArmIKResult ZERO = new ArmIKResult(0.0F, 0.0F, 0.0F);
    }

    /**
     * 模型局部像素坐标 (pxX, pxY, pxZ) -> 世界坐标。
     * worldOffset = lx * left + ly * up + (-lz) * forward
     */
    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, double pxX, double pxY, double pxZ) {
        double unit = entity.getGiantessScale() / 16.0D;
        double lx = pxX * unit;
        double ly = pxY * unit;
        double lz = pxZ * unit;

        float yawRad = entity.yBodyRot * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        // forward = (-sin, 0, cos), left = (cos, 0, sin)
        double wx = entity.getX() + (lx * cos + lz * sin);
        double wy = entity.getY() + ly;
        double wz = entity.getZ() + (lx * sin - lz * cos);
        return new Vec3(wx, wy, wz);
    }

    /**
     * 世界坐标 -> 模型局部像素坐标 (pxX, pxY, pxZ)（modelPxToWorld 的精确逆变换）。
     */
    public static Vec3 worldToModelPx(GiantessDummyEntity entity, Vec3 worldPos) {
        double unit = entity.getGiantessScale() / 16.0D;
        double dx = worldPos.x - entity.getX();
        double dy = worldPos.y - entity.getY();
        double dz = worldPos.z - entity.getZ();

        float yawRad = entity.yBodyRot * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        double lx = dx * cos + dz * sin;
        double lz = dx * sin - dz * cos;
        return new Vec3(lx / unit, dy / unit, lz / unit);
    }

    /**
     * 标准右手系绕 +X 旋转（与 GeckoLib Axis.XP.rotation 一致：正角将 (0,-1,0) 转到 -Z 正前方）。
     */
    public static Vec3 rotateX(Vec3 v, float deg) {
        float rad = deg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        return new Vec3(
                v.x,
                v.y * cos - v.z * sin,
                v.y * sin + v.z * cos
        );
    }

    /**
     * 标准右手系绕 +Y 旋转（与 GeckoLib Axis.YP.rotation 一致）。
     */
    public static Vec3 rotateY(Vec3 v, float deg) {
        float rad = deg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        return new Vec3(
                v.x * cos + v.z * sin,
                v.y,
                -v.x * sin + v.z * cos
        );
    }

    /**
     * 双骨骼逆向运动学（2-Bone IK）解析解算器（严格零误差匹配 GeckoLib R_y * R_x 骨骼层级）。
     *
     * @param shoulderPx 肩关节局部像素坐标（右臂 (-5.5, 23, 0)）
     * @param targetPx   手掌目标局部像素坐标
     * @param upperLen   上臂长度（px，5.0）
     * @param lowerLen   小臂长度（px，6.0）
     */
    public static ArmIKResult solveArm2BoneIK(Vec3 shoulderPx, Vec3 targetPx, double upperLen, double lowerLen) {
        Vec3 diff = targetPx.subtract(shoulderPx);
        double rawDist = diff.length();
        if (rawDist < 1.0E-4D) {
            return ArmIKResult.ZERO;
        }

        double minReach = Math.abs(upperLen - lowerLen) + 0.6D;
        double maxReach = upperLen + lowerLen - 0.05D;
        double dist = Mth.clamp(rawDist, minReach, maxReach);

        // 1. 水平偏航角 rotY：将手臂平面 (-Z 方向) 对准目标水平向量 (diff.x, diff.z)
        // R_y(rotY) 作用在 (0, 0, -r) 上得到 (-r*sin(rotY), 0, -r*cos(rotY))
        // 因此 sin(rotY) ~ -diff.x, cos(rotY) ~ -diff.z
        double horizDist = Math.hypot(diff.x, diff.z);
        float upperRotYDeg = 0.0F;
        if (horizDist > 1.0E-3D) {
            upperRotYDeg = (float) Math.toDegrees(Math.atan2(-diff.x, -diff.z));
            // 限制手臂水平偏航范围，避免扭到背后穿模
            upperRotYDeg = Mth.clamp(upperRotYDeg, -100.0F, 100.0F);
        }

        // 2. 在手臂运动垂直平面内计算相对下垂轴 (0, -1) 的前抬角 (0°=正下方, 90°=正前方, 180°=正上方)
        // 若目标被限制在后方，用投影分量处理
        double forwardProj = -diff.x * Mth.sin(upperRotYDeg * Mth.DEG_TO_RAD)
                - diff.z * Mth.cos(upperRotYDeg * Mth.DEG_TO_RAD);
        double down = -diff.y;
        float baseAngleDeg = (float) Math.toDegrees(Math.atan2(forwardProj, down));

        // 3. 余弦定理计算肩部补偿角 alpha 与手肘弯曲角 elbowBend
        double cosAlpha = Mth.clamp((upperLen * upperLen + dist * dist - lowerLen * lowerLen)
                / (2.0D * upperLen * dist), -1.0D, 1.0D);
        float alphaDeg = (float) Math.toDegrees(Math.acos(cosAlpha));

        double cosBeta = Mth.clamp((upperLen * upperLen + lowerLen * lowerLen - dist * dist)
                / (2.0D * upperLen * lowerLen), -1.0D, 1.0D);
        float elbowBendDeg = 180.0F - (float) Math.toDegrees(Math.acos(cosBeta));

        // 上臂略低 (-alpha)，小臂向前上方自然屈肘 (+elbowBend)，肘关节始终朝下后方不反折
        float upperRotXDeg = Mth.clamp(baseAngleDeg - alphaDeg, -75.0F, 170.0F);
        float lowerRotXDeg = Mth.clamp(elbowBendDeg, 4.0F, 145.0F);

        return new ArmIKResult(upperRotXDeg, upperRotYDeg, lowerRotXDeg);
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

        for (double lift = 1.5D; lift <= 4.5D; lift += 1.5D) {
            Vec3 lifted = desiredTargetWorld.add(0.0D, lift, 0.0D);
            BlockHitResult retry = level.clip(new ClipContext(
                    shoulderWorld, lifted,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
            if (retry.getType() == HitResult.Type.MISS) {
                return desiredTargetWorld.lerp(lifted, 0.65D);
            }
        }
        return desiredTargetWorld.add(0.0D, 1.5D, 0.0D);
    }

    /**
     * 双段肢体正向运动学（严格对齐 GeckoLib R_y(upperRotY) * R_x(upperRotX) 层级）：
     *
     * @return [0]=上段底面中心(px), [1]=下段底面中心(px), [2]=末端掌心/脚底点(px)
     */
    public static Vec3[] solveTwoSegmentLimb(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperRotXDeg, float upperRotYDeg, float lowerRotXDeg) {
        Vec3 upperVec = rotateY(rotateX(new Vec3(0.0D, -upperLenPx, 0.0D), upperRotXDeg), upperRotYDeg);
        Vec3 midJoint = pivotPx.add(upperVec);

        Vec3 lowerVec = rotateY(rotateX(new Vec3(0.0D, -lowerLenPx, 0.0D), upperRotXDeg + lowerRotXDeg), upperRotYDeg);
        Vec3 endPos = midJoint.add(lowerVec);

        Vec3 upperCenter = pivotPx.add(midJoint).scale(0.5D);
        Vec3 upperBottom = new Vec3(upperCenter.x, Math.min(pivotPx.y, midJoint.y), upperCenter.z);

        Vec3 lowerCenter = midJoint.add(endPos).scale(0.5D);
        Vec3 lowerBottom = new Vec3(lowerCenter.x, Math.min(midJoint.y, endPos.y), lowerCenter.z);

        return new Vec3[]{upperBottom, lowerBottom, endPos};
    }

    /**
     * 无偏航简化重载（用于下肢，rotX > 0 向前迈腿，rotX < 0 向后屈膝）。
     */
    public static Vec3[] solveTwoSegmentLimb(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperRotXDeg, float lowerRotXDeg) {
        return solveTwoSegmentLimb(pivotPx, upperLenPx, lowerLenPx, upperRotXDeg, 0.0F, lowerRotXDeg);
    }
}
