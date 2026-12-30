package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 巨大娘双端一致的正向/逆向运动学（FK / 3D 2-Bone Arm & Leg IK）、多段骨骼采样与避障计算器。
 *
 * 坐标系严格对齐 Minecraft 右手系与 GeckoLib 4 骨骼矩阵（R_z * R_y * R_x）：
 * - 模型局部坐标（px）：脚底中心为原点，+X = 模型左侧，+Y = 上方，-Z = 模型正前方
 * - GeckoLib 旋转角约定（直接匹配 CoreGeoBone.setRotX/Y/Z）：
 *     rotX > 0：将下垂肢体 (0, -1, 0) 向模型正前方 (-Z) 抬起
 *       - 手肘向前屈：lowerRotX > 0
 *       - 膝盖向后弯：lowerRotX < 0
 *     rotZ > 0：将下垂肢体向模型右侧 (-X) 外展；rotZ < 0 向模型左侧 (+X) 外展
 *     rotY > 0：在 .geo 局部坐标中将 -Z 转向 -X；传入 GeckoLib 骨骼时取反 (-rotY)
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
     * 3D 下肢 2-Bone Leg IK 解算结果（支持双腿横向岔开外展 rotZ + 髋部内外旋 rotY + 前后高抬腿深屈膝 rotX）。
     */
    public record LegIKResult(float upperRotXDeg, float upperRotYDeg, float upperRotZDeg, float lowerRotXDeg) {
        public static final LegIKResult ZERO = new LegIKResult(0.0F, 0.0F, 0.0F, 0.0F);
    }

    /**
     * 踝关节水平贴地补偿结果（相对小腿子骨骼的局部 X/Z 旋转角，角度制）。
     */
    public record FootAnkleResult(float rotXDeg, float rotZDeg) {
        public static final FootAnkleResult ZERO = new FootAnkleResult(0.0F, 0.0F);
    }

    /**
     * 双段肢体正向运动学结果：提供上段起止点与下段起止点，用于沿骨骼多段采样细化碰撞箱。
     */
    public record LimbChainPx(Vec3 pivotPx, Vec3 midJointPx, Vec3 endPosPx) {
        public static Vec3 sampleSegmentBottomPx(Vec3 startPx, Vec3 endPx, double t, double boxHeightPx) {
            Vec3 center = startPx.lerp(endPx, t);
            return new Vec3(center.x, center.y - boxHeightPx * 0.5D, center.z);
        }
    }

    /**
     * 按指定朝向角 yawDeg 将模型局部像素坐标转换为世界坐标（用于转髋迈步预瞄新朝向落脚点）。
     */
    public static Vec3 modelPxToWorldAtYaw(GiantessDummyEntity entity, float yawDeg,
                                           double pxX, double pxY, double pxZ) {
        double unit = entity.getGiantessScale() / 16.0D;
        double lx = pxX * unit;
        double ly = pxY * unit;
        double lz = pxZ * unit;

        float yawRad = yawDeg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(yawRad);
        double sin = Mth.sin(yawRad);

        double wx = entity.getX() + (lx * cos + lz * sin);
        double wy = entity.getY() + ly;
        double wz = entity.getZ() + (lx * sin - lz * cos);
        return new Vec3(wx, wy, wz);
    }

    /**
     * 模型局部像素坐标 (pxX, pxY, pxZ) -> 世界坐标。
     */
    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, double pxX, double pxY, double pxZ) {
        return modelPxToWorldAtYaw(entity, entity.yBodyRot, pxX, pxY, pxZ);
    }

    public static Vec3 modelPxToWorld(GiantessDummyEntity entity, Vec3 px) {
        return modelPxToWorld(entity, px.x, px.y, px.z);
    }

    /**
     * 世界坐标 -> 模型局部像素坐标 (pxX, pxY, pxZ)。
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
     * 匹配 GeckoLib bone.setRotZ(deg * DEG_TO_RAD) 的 .geo 局部空间 Z 轴旋转：
     * 因 GeckoLib 加载模型时将 X 取反，正角将下垂向量 (0, -L, 0) 转向 -X（模型右侧），负角转向 +X（模型左侧）。
     */
    public static Vec3 rotateZGeo(Vec3 v, float deg) {
        float rad = deg * Mth.DEG_TO_RAD;
        double cos = Mth.cos(rad);
        double sin = Mth.sin(rad);
        return new Vec3(
                v.x * cos + v.y * sin,
                -v.x * sin + v.y * cos,
                v.z
        );
    }

    /**
     * 上肢 2-Bone Arm IK（手肘向前屈 lowerRotX > 0，带完整人体工学肩关节限位与躯干防穿模护栏）：
     * - 自动识别左臂（shoulderPx.x >= 0）与右臂（shoulderPx.x < 0）；
     * - 目标位于身体后方或胸腔内部时，自动将其约束至肩外侧/胸前自然可达弧面，绝不向后骨折扭曲或穿透胸腔；
     * - 严格限定肩关节外展偏航（<= 68°）、跨胸内收偏航（<= 42°）、后伸角（>= -48°）与前举角（<= 158°）。
     */
    public static ArmIKResult solveArm2BoneIK(Vec3 shoulderPx, Vec3 targetPx, double upperLen, double lowerLen) {
        return solveArm2BoneIK(shoulderPx, targetPx, upperLen, lowerLen, shoulderPx.x >= 0.0D);
    }

    public static ArmIKResult solveArm2BoneIK(Vec3 shoulderPx, Vec3 targetPx,
                                              double upperLen, double lowerLen, boolean isLeftArm) {
        // 1. 躯干防穿模护栏：绝不允许目标点穿越胸腹核心区或从背侧硬折向另一侧
        double sideSign = isLeftArm ? 1.0D : -1.0D; // 左臂在 +X，右臂在 -X
        double tx = targetPx.x;
        double ty = targetPx.y;
        double tz = targetPx.z;

        // 若目标落在躯干胸腔圆柱内部（随肩部实际高度动态缩放，兼容深蹲低俯抓取），推到胸前或本侧肩外侧
        double chestTopY = shoulderPx.y + 2.0D;
        double chestBottomY = Math.max(1.5D, shoulderPx.y - 11.5D);
        if (Math.abs(tx) < 4.4D && tz > -2.6D && tz < 2.8D && ty > chestBottomY && ty < chestTopY) {
            if (tz <= 0.5D) {
                tz = -2.8D;
            } else {
                tx = sideSign * 5.2D;
            }
        }
        // 若目标在身体后方（tz > 1.2），禁止手臂向脊柱/异侧折回穿胸（保持在本侧肩外侧自然微后伸）
        if (tz > 1.2D) {
            double minSideX = sideSign * 4.2D;
            if ((isLeftArm && tx < minSideX) || (!isLeftArm && tx > minSideX)) {
                tx = minSideX;
            }
            // 限制极限后伸深度，避免反向脱臼
            tz = Math.min(tz, 6.2D);
        }

        Vec3 safeTarget = new Vec3(tx, ty, tz);
        Vec3 diff = safeTarget.subtract(shoulderPx);
        double rawDist = diff.length();
        if (rawDist < 1.0E-4D) {
            return ArmIKResult.ZERO;
        }

        double minReach = Math.abs(upperLen - lowerLen) + 0.6D;
        double maxReach = upperLen + lowerLen - 0.05D;
        double dist = Mth.clamp(rawDist, minReach, maxReach);

        // 2. 肩关节解剖学水平偏航限位（rotY > 0 向右侧 -X 转，rotY < 0 向左侧 +X 转）
        // 在胸前抓物时适当放宽跨胸内收偏航至 50°，确保大体型俯身也能轻松触及正中地面目标
        double horizDist = Math.hypot(diff.x, diff.z);
        float upperRotYDeg = 0.0F;
        if (horizDist > 1.0E-3D) {
            float rawRotY = (float) Math.toDegrees(Math.atan2(-diff.x, -diff.z));
            // 若目标在正后方（|rawRotY| > 115°），将其投影回肩关节外侧自然旋转区而非反手扭转 180°
            if (Math.abs(rawRotY) > 115.0F) {
                rawRotY = isLeftArm ? -32.0F : 32.0F;
            }
            float maxCrossInward = (tz < -2.4D) ? 64.0F : 42.0F;
            upperRotYDeg = isLeftArm
                    ? Mth.clamp(rawRotY, -68.0F, maxCrossInward)
                    : Mth.clamp(rawRotY, -maxCrossInward, 68.0F);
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

        // 3. 肩关节解剖学俯仰限位：后伸不超过 -48°（跨胸内收时严禁后伸穿胸），前举放宽至 +162° 以贴合大角度俯身伸手
        boolean crossingInward = isLeftArm ? (upperRotYDeg > 14.0F) : (upperRotYDeg < -14.0F);
        float minPitchDeg = crossingInward ? -8.0F : -48.0F;
        float upperRotXDeg = Mth.clamp(baseAngleDeg - alphaDeg, minPitchDeg, 162.0F);
        float lowerRotXDeg = Mth.clamp(elbowBendDeg, 2.0F, 142.0F);

        return new ArmIKResult(upperRotXDeg, upperRotYDeg, lowerRotXDeg);
    }

    /**
     * 3D 下肢 2-Bone Leg IK（严格匹配 GeckoLib R_z * R_y * R_x 骨骼层级）：
     * - 支持指定髋部内外旋角 hipYawDeg（转髋迈步时脚先转到新朝向，踩实后再带转身体；攀岩时膝盖微外展避开岩壁）；
     * - 根据脚底目标相对旋转后腿平面的横向偏移计算自然外展角 upperRotZDeg；
     * - 再将目标逆转回腿部矢状面解算大腿前抬 (+alpha) 与膝盖深屈 (-kneeBend)。
     *
     * @param isLeftLeg true 表示左腿（+X 侧，向外岔开为负 rotZ），false 表示右腿（-X 侧，向外岔开为正 rotZ）
     * @param hipYawDeg 髋部水平转角（+ 向右转，- 向左转，传入 GeckoLib 骨骼时取反）
     */
    public static LegIKResult solveLeg2BoneIK(Vec3 hipPx, Vec3 footTargetPx,
                                              double upperLen, double lowerLen,
                                              boolean isLeftLeg, float hipYawDeg) {
        Vec3 diff = footTargetPx.subtract(hipPx);
        double rawDist = diff.length();
        if (rawDist < 1.0E-4D) {
            return LegIKResult.ZERO;
        }

        float upperRotYDeg = Mth.clamp(hipYawDeg, -54.0F, 54.0F);

        // 1. 先逆旋髋部转角估算纯侧向偏移，避免转髋前迈时被误判为大幅侧劈叉
        Vec3 yawAligned = rotateY(diff, -upperRotYDeg);
        float rawRotZ = (float) Math.toDegrees(Math.atan2(-yawAligned.x, Math.max(2.0D, -yawAligned.y)));
        float upperRotZDeg = isLeftLeg
                ? Mth.clamp(rawRotZ, -34.0F, 8.0F)
                : Mth.clamp(rawRotZ, -8.0F, 34.0F);

        // 2. 精确按 R_y(-rotY) * R_z(-rotZ) 逆旋回该腿自己的矢状面（膝盖始终沿脚尖朝向自然弯曲！）
        Vec3 planeDiff = rotateY(rotateZGeo(diff, -upperRotZDeg), -upperRotYDeg);
        double forward = -planeDiff.z;
        // 解剖学安全护栏：脚部绝不允许被地形拉扯到高于胯部（防止深坑卡滞时双腿向上畸形折叠进胸腔）
        // 下限适度放宽至 1.8px，支撑大体型深屈膝俯身抓人时不提前截断锁死
        double down = Math.max(1.8D, -planeDiff.y);
        double planeDist = Math.hypot(forward, down);
        if (planeDist < 1.0E-4D) {
            return new LegIKResult(0.0F, upperRotYDeg, upperRotZDeg, 0.0F);
        }

        double minReach = Math.max(Math.abs(upperLen - lowerLen) + 0.9D, 2.35D);
        double maxReach = upperLen + lowerLen - 0.03D;
        double dist = Mth.clamp(planeDist, minReach, maxReach);

        float baseAngleDeg = (float) Math.toDegrees(Math.atan2(forward, down));

        double cosAlpha = Mth.clamp((upperLen * upperLen + dist * dist - lowerLen * lowerLen)
                / (2.0D * upperLen * dist), -1.0D, 1.0D);
        float alphaDeg = (float) Math.toDegrees(Math.acos(cosAlpha));

        double cosBeta = Mth.clamp((upperLen * upperLen + lowerLen * lowerLen - dist * dist)
                / (2.0D * upperLen * lowerLen), -1.0D, 1.0D);
        float kneeBendDeg = 180.0F - (float) Math.toDegrees(Math.acos(cosBeta));

        float upperRotXDeg = Mth.clamp(baseAngleDeg + alphaDeg, -75.0F, 138.0F);
        float lowerRotXDeg = Mth.clamp(-kneeBendDeg, -152.0F, 0.0F);

        return new LegIKResult(upperRotXDeg, upperRotYDeg, upperRotZDeg, lowerRotXDeg);
    }

    public static LegIKResult solveLeg2BoneIK(Vec3 hipPx, Vec3 footTargetPx,
                                              double upperLen, double lowerLen, boolean isLeftLeg) {
        return solveLeg2BoneIK(hipPx, footTargetPx, upperLen, lowerLen, isLeftLeg, 0.0F);
    }

    /**
     * 精确计算踝关节水平贴地补偿（严格对齐 GeckoLib R_z * R_y * R_x 骨骼层级）：
     * <ul>
     *   <li>{@code groundWeight = 1.0}：将模型地面法线 {@code (0, 1, 0)} 精确逆旋回小腿局部空间，
     *       求解脚掌局部 {@code (rotX, rotZ)} 使脚底板 100% 平行紧贴水平地面（含任意屈膝、外展与髋部偏航）；</li>
     *   <li>{@code groundWeight = 0.0}：释放踝关节回 {@code swingPitchDeg}（迈步抬脚微垂、悬崖荡脚、趴姿/猫睡放松）。</li>
     * </ul>
     */
    public static FootAnkleResult computeAnkleCompensation(
            float legUpXDeg, float legUpYDeg, float legUpZDeg, float legLowXDeg,
            float groundWeight, float swingPitchDeg
    ) {
        float w = Mth.clamp(groundWeight, 0.0F, 1.0F);
        float compPitch = 0.0F;
        float compRoll = 0.0F;
        if (w > 1.0E-3F) {
            float shinPitch = legUpXDeg + legLowXDeg;
            Vec3 up1 = rotateZGeo(new Vec3(0.0D, 1.0D, 0.0D), -legUpZDeg);
            Vec3 up2 = rotateY(up1, -legUpYDeg);
            Vec3 upInShin = rotateX(up2, -shinPitch);
            compPitch = (float) Math.toDegrees(Math.asin(Mth.clamp(upInShin.z, -1.0D, 1.0D)));
            compRoll = (float) Math.toDegrees(Math.atan2(upInShin.x, upInShin.y));
        }
        float targetX = Mth.clamp(compPitch * w + swingPitchDeg * (1.0F - w), -42.0F, 45.0F);
        float targetZ = Mth.clamp(compRoll * w, -22.0F, 22.0F);
        return new FootAnkleResult(targetX, targetZ);
    }

    /**
     * 上肢路径避障（严格保护地面贴近目标）：
     * <ul>
     *   <li>仅在中途确实隔着实心墙面/山岩时施加有上限的平滑越障抬升；</li>
     *   <li>若射线命中点本身贴近目标终点（如擦到玩家脚下草地/台阶），严禁对终点施加随 {@code scale} 放大的抬升偏移，
     *       确保 50x~500x 大体型抓取地面玩家时手掌精确落向 {@code desiredTargetWorld}。</li>
     * </ul>
     */
    public static Vec3 computeObstacleAwareTarget(Level level, GiantessDummyEntity entity,
                                                  Vec3 shoulderWorld, Vec3 desiredTargetWorld) {
        double totalDist = shoulderWorld.distanceTo(desiredTargetWorld);
        if (totalDist < 0.8D) {
            return desiredTargetWorld;
        }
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

        Vec3 hitPos = hit.getLocation();
        double distHitToTarget = hitPos.distanceTo(desiredTargetWorld);
        double scale = entity.getGiantessScale();
        // 命中点紧邻目标点（只是擦到了地面方块、草坡或玩家立足台阶边缘）：直接收敛到真实目标，绝不抬高悬空！
        double groundContactTolerance = Math.max(1.8D, scale * 0.09D);
        if (distHitToTarget <= groundContactTolerance) {
            return desiredTargetWorld;
        }

        // 若当前右手掌心已经逼近目标，末端必须精准贴合目标，停止越障抬升
        Vec3 currentHand = entity.getRightGrabAnchorWorld();
        double convergeDist = Math.max(2.6D, scale * 0.16D);
        double handConvergeFactor = 1.0D;
        if (currentHand.lengthSqr() > 0.01D) {
            double handToTarget = currentHand.distanceTo(desiredTargetWorld);
            if (handToTarget <= convergeDist) {
                return desiredTargetWorld;
            }
            handConvergeFactor = Mth.clamp((handToTarget - convergeDist) / convergeDist, 0.0D, 1.0D);
        }

        // 中途确实存在实心墙体：沿水平方向试探合理的小幅度抬升，并严格封顶防止 100x~500x 手悬高空！
        double stepLift = Mth.clamp(scale * 0.06D, 1.0D, 4.5D);
        double maxTotalLift = Math.min(stepLift * 2.5D, totalDist * 0.25D);
        for (int i = 1; i <= 3; i++) {
            double lift = Math.min(stepLift * i, maxTotalLift);
            Vec3 lifted = desiredTargetWorld.add(0.0D, lift, 0.0D);
            BlockHitResult retry = level.clip(new ClipContext(
                    shoulderWorld, lifted,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
            if (retry.getType() == HitResult.Type.MISS) {
                double ratio = Mth.clamp((distHitToTarget - groundContactTolerance) / Math.max(2.0D, totalDist * 0.55D), 0.0D, 0.65D);
                return desiredTargetWorld.lerp(lifted, ratio * handConvergeFactor);
            }
        }
        return desiredTargetWorld;
    }

    /**
     * 完整双段肢体正向运动学（严格对齐 GeckoLib R_z * R_y * R_x 骨骼层级）：
     * - 上臂使用 upperRotX / upperRotY / 0
     * - 下肢使用 upperRotX / 0 / upperRotZ
     */
    public static LimbChainPx solveLimbChain(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperRotXDeg, float upperRotYDeg, float upperRotZDeg,
                                             float lowerRotXDeg) {
        return solveLimbChain(pivotPx, new Vec3(0.0D, -upperLenPx, 0.0D), lowerLenPx,
                upperRotXDeg, upperRotYDeg, upperRotZDeg, lowerRotXDeg);
    }

    /**
     * 支持真实下段关节（肘/膝）相对上段关节（肩/髋）3D 偏移的双段肢体正向运动学：
     * 消除外置模型膝/肘枢轴前后或左右错位（如坐姿屈膝 130° 时产生的 1~2px 整段小腿/鞋掌偏移）。
     */
    public static LimbChainPx solveLimbChain(Vec3 pivotPx, Vec3 lowerOffsetFromUpperPx, double lowerLenPx,
                                             float upperRotXDeg, float upperRotYDeg, float upperRotZDeg,
                                             float lowerRotXDeg) {
        Vec3 upperVec = rotateZGeo(rotateY(rotateX(lowerOffsetFromUpperPx, upperRotXDeg), upperRotYDeg), upperRotZDeg);
        Vec3 midJoint = pivotPx.add(upperVec);

        Vec3 lowerVec = rotateZGeo(rotateY(rotateX(new Vec3(0.0D, -lowerLenPx, 0.0D), upperRotXDeg + lowerRotXDeg), upperRotYDeg), upperRotZDeg);
        Vec3 endPos = midJoint.add(lowerVec);

        return new LimbChainPx(pivotPx, midJoint, endPos);
    }

    /**
     * 绕骨盆枢轴 (0, pelvisPivotY, 0) 做躯干 3D 俯仰+侧倾旋转（严格匹配 GeckoLib R_z(roll) * R_x(pitch)）：
     * - torsoPitchDeg < 0：躯干前倾（上坡/奔跑/撑地）；> 0：后仰（下坡制动）
     * - torsoRollDeg  > 0：躯干向模型左侧 (+X) 倾斜；< 0：向右侧 (-X) 倾斜
     */
    public static Vec3 rotateAroundPelvis(Vec3 ptPx, double pelvisPivotY,
                                          float torsoPitchDeg, float torsoRollDeg) {
        if (Math.abs(torsoPitchDeg) < 1.0E-3F && Math.abs(torsoRollDeg) < 1.0E-3F) {
            return ptPx;
        }
        Vec3 rel = new Vec3(ptPx.x, ptPx.y - pelvisPivotY, ptPx.z);
        Vec3 rotated = rotateZGeo(rotateX(rel, torsoPitchDeg), torsoRollDeg);
        return new Vec3(rotated.x, rotated.y + pelvisPivotY, rotated.z);
    }

    /**
     * rotateAroundPelvis 的精确逆变换（R_x(-pitch) * R_z(-roll)），用于把世界目标点转入躯干局部空间做零误差双手 IK。
     */
    public static Vec3 inverseRotateAroundPelvis(Vec3 ptPx, double pelvisPivotY,
                                                 float torsoPitchDeg, float torsoRollDeg) {
        if (Math.abs(torsoPitchDeg) < 1.0E-3F && Math.abs(torsoRollDeg) < 1.0E-3F) {
            return ptPx;
        }
        Vec3 rel = new Vec3(ptPx.x, ptPx.y - pelvisPivotY, ptPx.z);
        Vec3 unrotated = rotateX(rotateZGeo(rel, -torsoRollDeg), -torsoPitchDeg);
        return new Vec3(unrotated.x, unrotated.y + pelvisPivotY, unrotated.z);
    }

    public static Vec3 rotateAroundPelvisX(Vec3 ptPx, double pelvisPivotY, float torsoRotXDeg) {
        return rotateAroundPelvis(ptPx, pelvisPivotY, torsoRotXDeg, 0.0F);
    }

    /**
     * 无外展重载（用于上肢）。
     */
    public static LimbChainPx solveLimbChain(Vec3 pivotPx, double upperLenPx, double lowerLenPx,
                                             float upperRotXDeg, float upperRotYDeg, float lowerRotXDeg) {
        return solveLimbChain(pivotPx, upperLenPx, lowerLenPx, upperRotXDeg, upperRotYDeg, 0.0F, lowerRotXDeg);
    }
}
