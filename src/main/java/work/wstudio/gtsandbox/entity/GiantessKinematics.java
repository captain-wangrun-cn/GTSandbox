package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 巨大娘双端一致的正向/逆向运动学（FK / 2-Bone Arm & Leg IK）、多段骨骼采样与避障计算器。
 *
 * 坐标系严格对齐 Minecraft 右手系与 GeckoLib 4 骨骼矩阵（R_z * R_y * R_x）：
 * - 模型局部坐标（px）：脚底中心为原点，+X = 模型左侧，+Y = 上方，-Z = 模型正前方
 * - Minecraft 实体 yBodyRot = 0 时面朝 +Z（南）：
 *     forward = (-sin(yaw), 0,  cos(yaw))   对应模型 -Z
 *     left    = ( cos(yaw), 0,  sin(yaw))   对应模型 +X
 *     up      = ( 0,        1,  0       )   对应模型 +Y
 * - GeckoLib 旋转角正方向（右手螺旋）：
 *     rotX > 0：将下垂肢体 (0, -1, 0) 向模型正前方 (-Z) 抬起
 *       - 手肘向前屈：lowerRotX > 0
 *       - 膝盖向后弯：lowerRotX < 0
 *     rotY > 0：在 .geo 局部坐标中将 -Z 转向 -X（模型右侧）；传入 GeckoLib 骨骼时需取反 (-rotY)
 */
public final class GiantessKinematics {

    private GiantessKinematics() {
    }

    /**
     * 上肢 2-Bone IK 解算结果（角度制）。
     */
    public record ArmIKResult(float upperRotXDeg, float upperRotYDeg, float lowerRotXDeg) {
        public static final ArmIKResult ZERO = new ArmIKResult(0.0F, 0.0F, 0.0F);
    }

    /**
     * 下肢 2-Bone Leg IK 解算结果（角度制，膝盖向前凸、小腿向后弯）。
     */
    public record LegIKResult(float upperRotXDeg, float lowerRotXDeg) {
        public static final LegIKResult ZERO = new LegIKResult(0.0F, 0.0F);
    }

    /**
     * 双段肢体正向运动学结果：提供上段起止点与下段起止点，用于沿骨骼多段采样细化碰撞箱。
     */
    public record LimbChainPx(Vec3 pivotPx, Vec3 midJointPx, Vec3 endPosPx) {
        /**
         * 沿骨骼段 (start -> end) 在插值系数 t ∈ [0, 1] 处采样，并返回高度为 boxHeightPx 的碰撞箱底面中心（px）。
         */
        public static Vec3 sampleSegmentBottomPx(Vec3 startPx, Vec3 endPx, double t, double boxHeightPx) {
            Vec3 center = startPx.lerp(endPx, t);
            return new Vec3(center.x, center.y - boxHeightPx * 0.5D, center.z);
        }
    }

    /**
     * 模型局部像素坐标 (pxX, pxY, pxZ) -> 世界坐标。
     */
    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, double pxX, double pxY, double pxZ) {
        double unit = entity.getGiantessScale() / 16.0D;
        double lx = pxX * unit;
        double ly = pxY * unit;
        double lz = pxZ * unit;

        float yawRad = entity.yBodyRot * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        double wx = entity.getX() + (lx * cos + lz * sin);
        double wy = entity.getY() + ly;
        double wz = entity.getZ() + (lx * sin - lz * cos);
        return new Vec3(wx, wy, wz);
    }

    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, Vec3 px) {
        return modelPxToWorld(entity, px.x, px.y, px.z);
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
     * 标准右手系绕 +X 旋转（正角将 (0,-1,0) 转到 -Z 正前方）。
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
     * 标准右手系绕 +Y 旋转。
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
     * 上肢双骨骼逆向运动学（2-Bone Arm IK）：手肘自然向前屈（lowerRotX > 0）。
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

        double horizDist = Math.hypot(diff.x, diff.z);
        float upperRotYDeg = 0.0F;
        if (horizDist > 1.0E-3D) {
            upperRotYDeg = (float) Math.toDegrees(Math.atan2(-diff.x, -diff.z));
            upperRotYDeg = Mth.clamp(upperRotYDeg, -100.0F, 100.0F);
        }

        double forwardProj = -diff.x * Mth.sin(upperRotYDeg * Mth.DEG_TO_RAD)
                - diff.z * Mth.cos(upperRotYDeg * Mth.DEG_TO_RAD);
        double down = -diff.y;
        float baseAngleDeg = (float) Math.toDegrees(Math.atan2(forwardProj, down));

        double cosAlpha = Mth.clamp((upperLen * upperLen + dist * dist - lowerLen * lowerLen)
                / (2.0D * upperLen * dist), -1.0D, 1.0D);
        float alphaDeg = (float) Math.toDegrees(Math.acos(cosAlpha));

        double cosBeta = Mth.clamp((upperLen * upperLen + lowerLen * lowerLen - dist * dist)
                / (2.0D * upperLen * lowerLen), -1.0D, 1.0D);
        float elbowBendDeg = 180.0F - (float) Math.toDegrees(Math.acos(cosBeta));

        float upperRotXDeg = Mth.clamp(baseAngleDeg - alphaDeg, -75.0F, 170.0F);
        float lowerRotXDeg = Mth.clamp(elbowBendDeg, 4.0F, 145.0F);

        return new ArmIKResult(upperRotXDeg, upperRotYDeg, lowerRotXDeg);
    }

    /**
     * 下肢双骨骼逆向运动学（2-Bone Leg IK，在 Y-Z 矢状面解算）：
     * 大腿向前抬 (+alpha)，膝盖向前凸，小腿向后自然屈膝 (-elbow/kneeBend)，严格零误差落脚。
     */
    public static LegIKResult solveLeg2BoneIK(Vec3 hipPx, Vec3 footTargetPx, double upperLen, double lowerLen) {
        Vec3 diff = footTargetPx.subtract(hipPx);
        double forward = -diff.z;
        double down = -diff.y;
        double rawDist = Math.hypot(forward, down);
        if (rawDist < 1.0E-4D) {
            return LegIKResult.ZERO;
        }

        double minReach = Math.abs(upperLen - lowerLen) + 1.4D;
        double maxReach = upperLen + lowerLen - 0.03D;
        double dist = Mth.clamp(rawDist, minReach, maxReach);

        float baseAngleDeg = (float) Math.toDegrees(Math.atan2(forward, down));

        double cosAlpha = Mth.clamp((upperLen * upperLen + dist * dist - lowerLen * lowerLen)
                / (2.0D * upperLen * dist), -1.0D, 1.0D);
        float alphaDeg = (float) Math.toDegrees(Math.acos(cosAlpha));

        double cosBeta = Mth.clamp((upperLen * upperLen + lowerLen * lowerLen - dist * dist)
                / (2.0D * upperLen * lowerLen), -1.0D, 1.0D);
        float kneeBendDeg = 180.0F - (float) Math.toDegrees(Math.acos(cosBeta));

        // 放宽大腿高抬 (+135°) 与深屈膝 (-145°)，让跨越高坡时的屈膝动作更舒展有张力
        float upperRotXDeg = Mth.clamp(baseAngleDeg + alphaDeg, -75.0F, 135.0F);
        float lowerRotXDeg = Mth.clamp(-kneeBendDeg, -145.0F, 0.0F);

        return new LegIKResult(upperRotXDeg, lowerRotXDeg);
    }

    /**
     * 上肢简易避障（抬升距离随体型 scale 自动缩放）。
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

        double stepLift = Math.max(1.5D, entity.getGiantessScale() * 0.15D);
        for (int i = 1; i <= 3; i++) {
            Vec3 lifted = desiredTargetWorld.add(0.0D, stepLift * i, 0.0D);
            BlockHitResult retry = level.clip(new ClipContext(
                    shoulderWorld, lifted,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
            if (retry.getType() == HitResult.Type.MISS) {
                return desiredTargetWorld.lerp(lifted, 0.65D);
            }
        }
        return desiredTargetWorld.add(0.0D, stepLift, 0.0D);
    }

    /**
     * 双段肢体正向运动学，返回完整骨骼链路 (pivot -> midJoint -> endPos)，供多段细化碰撞箱采样使用。
     */
    public static LimbChainPx solveLimbChain(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperRotXDeg, float upperRotYDeg, float lowerRotXDeg) {
        Vec3 upperVec = rotateY(rotateX(new Vec3(0.0D, -upperLenPx, 0.0D), upperRotXDeg), upperRotYDeg);
        Vec3 midJoint = pivotPx.add(upperVec);

        Vec3 lowerVec = rotateY(rotateX(new Vec3(0.0D, -lowerLenPx, 0.0D), upperRotXDeg + lowerRotXDeg), upperRotYDeg);
        Vec3 endPos = midJoint.add(lowerVec);

        return new LimbChainPx(pivotPx, midJoint, endPos);
    }
}
