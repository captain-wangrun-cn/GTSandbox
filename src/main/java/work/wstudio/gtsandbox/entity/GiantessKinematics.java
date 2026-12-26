package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 巨大娘双端一致的正向运动学（Forward Kinematics）计算器：
 * 根据实体位置、身体朝向、步态周期与缩放比例，在服务端和客户端同步计算
 * 各骨骼子部件的世界坐标（单位：方块），保证硬碰撞箱与视觉模型高度贴合。
 *
 * 坐标系对应 giantess_dummy.geo.json（总高 32px = 2 blocks，1px = scale / 16 blocks）：
 * - 模型局部正面朝向 -Z，+X 为左侧，+Y 为向上
 * - 实体 yBodyRot = 0 时面向 +Z（南），因此将模型局部 (lx, ly, lz) 绕 Y 轴旋转 (180° - yBodyRot) 映射到世界坐标
 */
public final class GiantessKinematics {

    private GiantessKinematics() {
    }

    /**
     * 将模型局部像素坐标（单位：px，脚底中心为原点）转换为世界坐标。
     */
    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, double pxX, double pxY, double pxZ) {
        double unit = entity.getGiantessScale() / 16.0D;
        double lx = pxX * unit;
        double ly = pxY * unit;
        double lz = pxZ * unit;

        // Minecraft 实体 yBodyRot=0 朝向 +Z；Bedrock 模型正面朝向 -Z，两者相差 180°
        float yawRad = (180.0F - entity.yBodyRot) * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        // 绕 Y 轴旋转（右手系）：x' = x*cos + z*sin, z' = -x*sin + z*cos
        double wx = entity.getX() + (lx * cos + lz * sin);
        double wy = entity.getY() + ly;
        double wz = entity.getZ() + (-lx * sin + lz * cos);
        return new Vec3(wx, wy, wz);
    }

    /**
     * 绕 X 轴旋转（Pitch，向前摆动为负角，与 Bedrock/GeckoLib 动画约定一致）。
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
     * 计算一条双段肢体（上段+下段）在给定关节角度下的中点/底面中心局部像素坐标。
     *
     * @param pivotPx     父关节枢轴（如胯部/肩膀，px）
     * @param upperLenPx  上段长度（px）
     * @param lowerLenPx  下段长度（px）
     * @param upperPitch  上段俯仰角（deg，负值向前摆）
     * @param lowerPitch  下段相对俯仰角（deg）
     * @return [上段底面中心(px), 下段底面中心(px)]
     */
    public static Vec3[] solveTwoSegmentLimb(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperPitch, float lowerPitch) {
        // 上段末端（膝盖/手肘）
        Vec3 upperVec = rotateX(new Vec3(0.0D, -upperLenPx, 0.0D), upperPitch);
        Vec3 midJoint = pivotPx.add(upperVec);

        // 下段末端（脚底/手掌末端）
        Vec3 lowerVec = rotateX(new Vec3(0.0D, -lowerLenPx, 0.0D), upperPitch + lowerPitch);
        Vec3 endPos = midJoint.add(lowerVec);

        // AABB 以底面中心为锚点：取上段中心偏下半高与下段最低点对齐
        Vec3 upperCenter = pivotPx.add(midJoint).scale(0.5D);
        Vec3 upperBottom = new Vec3(upperCenter.x, Math.min(pivotPx.y, midJoint.y), upperCenter.z);

        Vec3 lowerCenter = midJoint.add(endPos).scale(0.5D);
        Vec3 lowerBottom = new Vec3(lowerCenter.x, Math.min(midJoint.y, endPos.y), lowerCenter.z);

        return new Vec3[]{upperBottom, lowerBottom};
    }
}
