package work.wstudio.gtsandbox.client.model;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.cache.object.GeoVertex;

import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 仿虚幻引擎 Physics Asset（Multi-Primitive / V-HACD 合并思路）的逐骨原模型简易碰撞烘焙器：
 * <ol>
 *   <li>直接遍历 {@link BakedGeoModel} 中每根核心驱动骨骼及其静态附属子骨（如鞋子、裙摆、宽袖口、胸饰等）的原始 {@code GeoCube}；</li>
 *   <li>将每个 {@code GeoCube} 精确转换为所属驱动骨骼零旋转归正局部空间下的 3D 有向盒（保留斜向裙摆/帽檐/鞋尖的真实倾角）；</li>
 *   <li>自动过滤纸片级 2D 贴片与微小纽扣/发饰，避免生成空气墙；</li>
 *   <li>在每根骨骼内部执行自底向上的低空体积浪费贪心聚类合并，将几十上百个原模型方块精简为 16~34 块像素级贴合简易 OBB。</li>
 * </ol>
 */
public final class BoneCollisionBaker {

    // 合并前仅过滤纯纸片级 2D 贴片（避免把高精体素模型的手套、鞋底、高跟、外衣切片在聚类前误删）
    private static final float PRE_MERGE_MIN_THICKNESS_PX = 0.14F;
    private static final float PRE_MERGE_MIN_VOLUME_PX3 = 0.10F;
    // 聚类合并完成后再过滤依然孤立的微小饰品/纽扣
    private static final float POST_MERGE_MIN_VOLUME_PX3 = 0.95F;
    private static final float AXIS_SNAP_COS = 0.9994F;      // 仅 ~2° 内吸附为规范正交轴，严格保留裙摆/衣袖真实倾角！
    private static final float STRICT_ALIGN_COS = 0.985F;    // Pass 1：~10° 内同朝向切片允许合并（兼容圆角倒角切片）
    private static final float RELAXED_ALIGN_COS = 0.920F;   // Pass 2：~23° 内相切曲面切片允许顺弧合并（如胸/臀渐变斜片）
    private static final float SUB_BONE_ALIGN_COS = 0.880F;  // 子骨曲面预聚类：~28° 内沿同子骨切线顺弧合并
    private static final float STRICT_MAX_GAP_PX = 0.55F;
    private static final float STRICT_MAX_WASTE = 0.18F;
    private static final float RELAXED_MAX_GAP_PX = 1.05F;
    private static final float RELAXED_MAX_WASTE = 0.28F;
    private static final float BUDGET_MAX_GAP_PX = 1.55F;
    private static final float BUDGET_MAX_WASTE = 0.36F;     // 硬上限：绝不生成鼓出空气砖，超预算时宁紧勿胖

    /** 每根核心驱动骨骼的局部 OBB 数量预算（总和 103 <= 128，将靴子/鞋尖拆为独立脚踝驱动骨后仍保留精细分块名额） */
    private static final int[] PER_BONE_BUDGET = {
            14, // 0: PELVIS（腰臀曲面与多片倾斜裙摆）
            40, // 1: TORSO（躯干/左右对称曲面胸部/外侧弧/领口/多层外衣/外套衣摆）
            1,  // 2: HEAD（头颅与主发块合并为单一实心无缝头顶平台，杜绝发片夹缝卡人！）
            4,  // 3: LEFT_ARM_UPPER（上臂 + 宽袖口/肩饰）
            5,  // 4: LEFT_ARM_LOWER（前臂 + 宽袖口 + 精细手套/手掌）
            4,  // 5: RIGHT_ARM_UPPER
            5,  // 6: RIGHT_ARM_LOWER
            4,  // 7: LEFT_LEG_UPPER
            4,  // 8: LEFT_LEG_LOWER（纯小腿 + 长靴筒）
            4,  // 9: RIGHT_LEG_UPPER
            4,  // 10: RIGHT_LEG_LOWER（纯小腿 + 长靴筒）
            5,  // 11: LEFT_FOOT（独立踝关节驱动的靴身/鞋底/高跟/鞋尖）
            5   // 12: RIGHT_FOOT（独立踝关节驱动的靴身/鞋底/高跟/鞋尖）
    };

    private BoneCollisionBaker() {
    }

    /**
     * 从外置模型原几何体自动烘焙逐骨局部简易 OBB 集合。
     */
    public static List<BakedBoneObb> bake(
            BakedGeoModel model,
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            ModelAlignmentMetrics align,
            GiantessRigProportions props
    ) {
        Map<GeoBone, Byte> boneToDriver = new HashMap<>();
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.PELVIS), BakedBoneObb.BONE_PELVIS);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.TORSO), BakedBoneObb.BONE_TORSO);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.HEAD), BakedBoneObb.BONE_HEAD);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.LEFT_ARM_UPPER), BakedBoneObb.BONE_LEFT_ARM_UPPER);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.LEFT_ARM_LOWER), BakedBoneObb.BONE_LEFT_ARM_LOWER);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.RIGHT_ARM_UPPER), BakedBoneObb.BONE_RIGHT_ARM_UPPER);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.RIGHT_ARM_LOWER), BakedBoneObb.BONE_RIGHT_ARM_LOWER);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.LEFT_LEG_UPPER), BakedBoneObb.BONE_LEFT_LEG_UPPER);
        GeoBone leftLegLower = resolved.get(GiantessBoneSlot.LEFT_LEG_LOWER);
        GeoBone rightLegLower = resolved.get(GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone leftFoot = resolved.get(GiantessBoneSlot.LEFT_FOOT);
        GeoBone rightFoot = resolved.get(GiantessBoneSlot.RIGHT_FOOT);
        registerDriver(boneToDriver, leftLegLower, BakedBoneObb.BONE_LEFT_LEG_LOWER);
        registerDriver(boneToDriver, resolved.get(GiantessBoneSlot.RIGHT_LEG_UPPER), BakedBoneObb.BONE_RIGHT_LEG_UPPER);
        registerDriver(boneToDriver, rightLegLower, BakedBoneObb.BONE_RIGHT_LEG_LOWER);
        // 仅当独立脚掌子骨确实挂载于对应小腿骨之下时拆为独立驱动骨，与 GiantessDummyModel 踝关节补偿 100% 同构
        if (leftLegLower != null && leftFoot != null && isDescendantOf(leftFoot, leftLegLower)) {
            registerDriver(boneToDriver, leftFoot, BakedBoneObb.BONE_LEFT_FOOT);
        }
        if (rightLegLower != null && rightFoot != null && isDescendantOf(rightFoot, rightLegLower)) {
            registerDriver(boneToDriver, rightFoot, BakedBoneObb.BONE_RIGHT_FOOT);
        }

        // 与 GiantessObbRig 运行时各驱动骨原点 100% 一致的基准坐标（32px 归一化空间）
        Vector3f[] driverOriginsGt = buildDriverOriginsGt(props);

        float visualScale = align.visualScale();
        float totalYOffsetPx = align.yOffsetBlocks() * 16.0F;
        float zSign = align.forwardFlip180() ? -1.0F : 1.0F;
        float xSign = -zSign; // GeckoLib 加载时 X 取反，故默认 -X 为左侧(+X_gt)；翻转 180° 时同步反转

        List<List<LocalObb>> buckets = new ArrayList<>(BakedBoneObb.BONE_COUNT);
        for (int i = 0; i < BakedBoneObb.BONE_COUNT; i++) {
            buckets.add(new ArrayList<>());
        }

        Matrix4f identity = new Matrix4f();
        for (GeoBone top : model.topLevelBones()) {
            collectCubesRecursive(
                    top, identity, (byte) -1,
                    boneToDriver, driverOriginsGt,
                    visualScale, totalYOffsetPx, xSign, zSign,
                    buckets
            );
        }

        List<BakedBoneObb> result = new ArrayList<>(32);
        for (byte boneId = 0; boneId < BakedBoneObb.BONE_COUNT; boneId++) {
            List<LocalObb> raw = buckets.get(boneId);
            if (raw.isEmpty()) {
                continue;
            }
            List<LocalObb> clustered = (boneId == BakedBoneObb.BONE_HEAD)
                    ? mergeIntoSingleHeadBox(raw)
                    : clusterAndSimplify(raw, PER_BONE_BUDGET[boneId]);
            byte regionId = resolveRegionForBone(boneId);
            for (LocalObb obb : clustered) {
                if (result.size() >= BakedBoneObb.MAX_BAKED_OBBS) {
                    break;
                }
                result.add(obb.toBaked(boneId, regionId));
            }
        }
        return List.copyOf(result);
    }

    private static void registerDriver(Map<GeoBone, Byte> map, @Nullable GeoBone bone, byte boneId) {
        if (bone != null) {
            map.put(bone, boneId);
        }
    }

    private static Vector3f[] buildDriverOriginsGt(GiantessRigProportions p) {
        Vector3f[] o = new Vector3f[BakedBoneObb.BONE_COUNT];
        o[BakedBoneObb.BONE_PELVIS] = new Vector3f(0.0F, p.torsoPivotY(), 0.0F);
        o[BakedBoneObb.BONE_TORSO] = new Vector3f(0.0F, p.torsoPivotY(), 0.0F);
        o[BakedBoneObb.BONE_HEAD] = new Vector3f(0.0F, p.neckY(), p.neckZ());
        o[BakedBoneObb.BONE_LEFT_ARM_UPPER] = new Vector3f(p.shoulderX(), p.shoulderY(), p.shoulderZ());
        o[BakedBoneObb.BONE_LEFT_ARM_LOWER] = new Vector3f(
                p.shoulderX() + p.armElbowOutX(),
                p.shoulderY() - p.armUpperLen(),
                p.shoulderZ() + p.armElbowOffsetZ());
        o[BakedBoneObb.BONE_RIGHT_ARM_UPPER] = new Vector3f(-p.shoulderX(), p.shoulderY(), p.shoulderZ());
        o[BakedBoneObb.BONE_RIGHT_ARM_LOWER] = new Vector3f(
                -p.shoulderX() - p.armElbowOutX(),
                p.shoulderY() - p.armUpperLen(),
                p.shoulderZ() + p.armElbowOffsetZ());
        o[BakedBoneObb.BONE_LEFT_LEG_UPPER] = new Vector3f(p.hipX(), p.hipY(), p.hipZ());
        o[BakedBoneObb.BONE_LEFT_LEG_LOWER] = new Vector3f(
                p.hipX() + p.legKneeOutX(),
                p.hipY() - p.legUpperLen(),
                p.hipZ() + p.legKneeOffsetZ());
        o[BakedBoneObb.BONE_RIGHT_LEG_UPPER] = new Vector3f(-p.hipX(), p.hipY(), p.hipZ());
        o[BakedBoneObb.BONE_RIGHT_LEG_LOWER] = new Vector3f(
                -p.hipX() - p.legKneeOutX(),
                p.hipY() - p.legUpperLen(),
                p.hipZ() + p.legKneeOffsetZ());
        o[BakedBoneObb.BONE_LEFT_FOOT] = new Vector3f(
                p.hipX() + p.legKneeOutX() + p.ankleOffsetOutX(),
                p.hipY() - p.legUpperLen() + p.ankleOffsetY(),
                p.hipZ() + p.legKneeOffsetZ() + p.ankleOffsetZ());
        o[BakedBoneObb.BONE_RIGHT_FOOT] = new Vector3f(
                -p.hipX() - p.legKneeOutX() - p.ankleOffsetOutX(),
                p.hipY() - p.legUpperLen() + p.ankleOffsetY(),
                p.hipZ() + p.legKneeOffsetZ() + p.ankleOffsetZ());
        return o;
    }

    private static boolean isDescendantOf(GeoBone node, GeoBone ancestor) {
        GeoBone cur = node.getParent();
        while (cur != null) {
            if (cur == ancestor) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static byte resolveRegionForBone(byte boneId) {
        OrientedBox.BodyRegion region = switch (boneId) {
            case BakedBoneObb.BONE_HEAD -> OrientedBox.BodyRegion.HEAD;
            case BakedBoneObb.BONE_LEFT_ARM_UPPER, BakedBoneObb.BONE_LEFT_ARM_LOWER,
                    BakedBoneObb.BONE_RIGHT_ARM_UPPER, BakedBoneObb.BONE_RIGHT_ARM_LOWER -> OrientedBox.BodyRegion.ARM;
            case BakedBoneObb.BONE_LEFT_LEG_UPPER, BakedBoneObb.BONE_RIGHT_LEG_UPPER -> OrientedBox.BodyRegion.LEG;
            case BakedBoneObb.BONE_LEFT_LEG_LOWER, BakedBoneObb.BONE_RIGHT_LEG_LOWER,
                    BakedBoneObb.BONE_LEFT_FOOT, BakedBoneObb.BONE_RIGHT_FOOT -> OrientedBox.BodyRegion.FOOT;
            default -> OrientedBox.BodyRegion.TORSO;
        };
        return (byte) region.ordinal();
    }

    private static boolean isIkLimbBone(byte boneId) {
        return boneId >= BakedBoneObb.BONE_LEFT_ARM_UPPER && boneId <= BakedBoneObb.BONE_RIGHT_LEG_LOWER;
    }

    private static void collectCubesRecursive(
            GeoBone bone,
            Matrix4f parentMatrix,
            byte inheritedDriver,
            Map<GeoBone, Byte> boneToDriver,
            Vector3f[] driverOriginsGt,
            float visualScale,
            float totalYOffsetPx,
            float xSign,
            float zSign,
            List<List<LocalObb>> buckets
    ) {
        if (bone.isHidden() || Boolean.TRUE.equals(bone.shouldNeverRender())) {
            return;
        }
        Byte ownDriver = boneToDriver.get(bone);
        byte activeDriver = ownDriver != null ? ownDriver : inheritedDriver;

        // 非核心驱动骨若是纯视觉飘带/武器/翅膀/尾巴/定位器，则跳过整棵子树（保留裙摆、帽子、鞋子、袖口等实体轮廓！）
        if (ownDriver == null && isIgnoredCollisionSubtree(bone.getName())) {
            return;
        }

        // 与 GeckoLib RenderUtils.prepMatrixForBone 100% 同构：
        // 8 根 IK 四肢核心骨跳过 Blockbench 静态 A-Pose 旋转，静态附属子骨保留真实位移、旋转与非均匀缩放！
        Matrix4f local = new Matrix4f(parentMatrix);
        float px = bone.getPivotX() / 16.0F;
        float py = bone.getPivotY() / 16.0F;
        float pz = bone.getPivotZ() / 16.0F;
        if (bone.getPosX() != 0.0F || bone.getPosY() != 0.0F || bone.getPosZ() != 0.0F) {
            local.translate(bone.getPosX() / 16.0F, bone.getPosY() / 16.0F, bone.getPosZ() / 16.0F);
        }
        boolean applyBoneRot = (ownDriver == null || !isIkLimbBone(ownDriver))
                && (bone.getRotZ() != 0.0F || bone.getRotY() != 0.0F || bone.getRotX() != 0.0F);
        boolean applyBoneScale = bone.getScaleX() != 1.0F || bone.getScaleY() != 1.0F || bone.getScaleZ() != 1.0F;
        if (applyBoneRot || applyBoneScale) {
            local.translate(px, py, pz);
            if (applyBoneRot) {
                if (bone.getRotZ() != 0.0F) {
                    local.rotateZ(bone.getRotZ());
                }
                if (bone.getRotY() != 0.0F) {
                    local.rotateY(bone.getRotY());
                }
                if (bone.getRotX() != 0.0F) {
                    local.rotateX(bone.getRotX());
                }
            }
            if (applyBoneScale) {
                local.scale(bone.getScaleX(), bone.getScaleY(), bone.getScaleZ());
            }
            local.translate(-px, -py, -pz);
        }

        if (activeDriver >= 0 && !bone.getCubes().isEmpty()) {
            Vector3f originGt = driverOriginsGt[activeDriver];
            List<LocalObb> boneBoxes = new ArrayList<>(bone.getCubes().size());
            for (GeoCube cube : bone.getCubes()) {
                LocalObb obb = extractLocalObb(cube, local, originGt, visualScale, totalYOffsetPx, xSign, zSign);
                if (obb != null) {
                    boneBoxes.add(obb);
                }
            }
            // 对由大量小体积曲面斜片构成的非驱动子骨（如对称胸部、臀部弧面、靴底鞋帮、衣摆），
            // 先沿子骨自身局部坐标系做一次紧密预聚类，防止单个小切片在全局过滤时被误删或被主干挤出预算！
            if (ownDriver == null && activeDriver != BakedBoneObb.BONE_HEAD && boneBoxes.size() >= 4) {
                preClusterCurvedSubBone(boneBoxes, local, xSign, zSign);
            }
            buckets.get(activeDriver).addAll(boneBoxes);
        }

        for (GeoBone child : bone.getChildBones()) {
            collectCubesRecursive(
                    child, local, activeDriver,
                    boneToDriver, driverOriginsGt,
                    visualScale, totalYOffsetPx, xSign, zSign,
                    buckets
            );
        }
    }

    /**
     * 将单个 {@code GeoCube} 精确转换为所属驱动骨零旋转局部空间下的有向盒（保留斜向方块的真实 3D 旋转）。
     */
    @Nullable
    private static LocalObb extractLocalObb(
            GeoCube cube,
            Matrix4f boneMatrix,
            Vector3f driverOriginGt,
            float visualScale,
            float totalYOffsetPx,
            float xSign,
            float zSign
    ) {
        // 关键：GeckoLib 不会把 cube.rotation() 预烘焙进 GeoVertex.position()，
        // 必须在渲染同源顺序（translateToPivot -> rotateZ -> rotateY -> rotateX -> translateAwayFromPivot）下施加方块自身旋转！
        Matrix4f cubeMatrix = applyCubeRotation(boneMatrix, cube);

        List<Vector3f> verts = new ArrayList<>(24);
        Vector3f bestEdgeA = null;
        Vector3f bestEdgeB = null;
        float bestAreaSq = 0.0F;

        Vector3f tmp = new Vector3f();
        for (GeoQuad quad : cube.quads()) {
            if (quad == null || quad.vertices().length < 4) {
                continue;
            }
            Vector3f[] qv = new Vector3f[4];
            for (int i = 0; i < 4; i++) {
                GeoVertex v = quad.vertices()[i];
                cubeMatrix.transformPosition(v.position().x(), v.position().y(), v.position().z(), tmp);
                float gx = tmp.x * 16.0F * visualScale * xSign - driverOriginGt.x;
                float gy = (tmp.y * 16.0F * visualScale + totalYOffsetPx) - driverOriginGt.y;
                float gz = tmp.z * 16.0F * visualScale * zSign - driverOriginGt.z;
                qv[i] = new Vector3f(gx, gy, gz);
                verts.add(qv[i]);
            }
            Vector3f e1 = new Vector3f(qv[1]).sub(qv[0]);
            Vector3f e2 = new Vector3f(qv[3]).sub(qv[0]);
            Vector3f cross = new Vector3f(e1).cross(e2);
            float areaSq = cross.lengthSquared();
            if (areaSq > bestAreaSq) {
                bestAreaSq = areaSq;
                bestEdgeA = e1;
                bestEdgeB = e2;
            }
        }

        if (verts.isEmpty() || bestEdgeA == null || bestEdgeB == null || bestAreaSq < 1.0E-5F) {
            return null;
        }

        // 构造右手标准正交局部基 (axX, axY, axZ)
        Vector3f axX = new Vector3f(bestEdgeA).normalize();
        float dotAB = bestEdgeB.dot(axX);
        Vector3f axY = new Vector3f(bestEdgeB).fma(-dotAB, axX);
        if (axY.lengthSquared() < 1.0E-6F) {
            return null;
        }
        axY.normalize();
        Vector3f axZ = new Vector3f(axX).cross(axY).normalize();

        // 若三轴与驱动骨主轴偏差 < 2°，直接规范对齐到 (1,0,0)/(0,1,0)/(0,0,1)，便于相邻同向方块零浪费合并
        boolean axisAligned = isNearlyCanonical(axX) && isNearlyCanonical(axY) && isNearlyCanonical(axZ);
        if (axisAligned) {
            axX.set(1.0F, 0.0F, 0.0F);
            axY.set(0.0F, 1.0F, 0.0F);
            axZ.set(0.0F, 0.0F, 1.0F);
        }

        LocalObb obb = fitObbOnBasis(verts, axX, axY, axZ, axisAligned);
        if (obb == null) {
            return null;
        }
        // 合并前仅过滤纯纸片级 2D 贴片，保留高精体素模型的鞋底/高跟/手套/外衣切片参与聚类
        float minSide = Math.min(obb.hx, Math.min(obb.hy, obb.hz)) * 2.0F;
        if (minSide < PRE_MERGE_MIN_THICKNESS_PX || obb.volume() < PRE_MERGE_MIN_VOLUME_PX3) {
            return null;
        }
        return obb;
    }

    /**
     * 严格对齐 GeckoLib {@code RenderUtils.translateToPivotPoint + rotateMatrixAroundCube + translateAwayFromPivotPoint}。
     */
    static Matrix4f applyCubeRotation(Matrix4f boneMatrix, GeoCube cube) {
        Vec3 rot = cube.rotation();
        if (rot == null || (rot.x == 0.0D && rot.y == 0.0D && rot.z == 0.0D)) {
            return boneMatrix;
        }
        Vec3 pivot = cube.pivot();
        float cpx = pivot != null ? (float) (pivot.x / 16.0D) : 0.0F;
        float cpy = pivot != null ? (float) (pivot.y / 16.0D) : 0.0F;
        float cpz = pivot != null ? (float) (pivot.z / 16.0D) : 0.0F;
        Matrix4f m = new Matrix4f(boneMatrix);
        m.translate(cpx, cpy, cpz);
        if (rot.z != 0.0D) {
            m.rotateZ((float) rot.z);
        }
        if (rot.y != 0.0D) {
            m.rotateY((float) rot.y);
        }
        if (rot.x != 0.0D) {
            m.rotateX((float) rot.x);
        }
        m.translate(-cpx, -cpy, -cpz);
        return m;
    }

    @Nullable
    private static LocalObb fitObbOnBasis(
            List<Vector3f> points,
            Vector3f axX,
            Vector3f axY,
            Vector3f axZ,
            boolean axisAligned
    ) {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (Vector3f p : points) {
            float px = p.dot(axX);
            float py = p.dot(axY);
            float pz = p.dot(axZ);
            if (px < minX) {
                minX = px;
            }
            if (px > maxX) {
                maxX = px;
            }
            if (py < minY) {
                minY = py;
            }
            if (py > maxY) {
                maxY = py;
            }
            if (pz < minZ) {
                minZ = pz;
            }
            if (pz > maxZ) {
                maxZ = pz;
            }
        }
        float hx = (maxX - minX) * 0.5F;
        float hy = (maxY - minY) * 0.5F;
        float hz = (maxZ - minZ) * 0.5F;
        if (!Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)) {
            return null;
        }
        float midX = (minX + maxX) * 0.5F;
        float midY = (minY + maxY) * 0.5F;
        float midZ = (minZ + maxZ) * 0.5F;
        Vector3f center = new Vector3f()
                .fma(midX, axX)
                .fma(midY, axY)
                .fma(midZ, axZ);
        return new LocalObb(center, hx, hy, hz, new Vector3f(axX), new Vector3f(axY), new Vector3f(axZ), axisAligned);
    }

    /**
     * 将头部主颅骨与外层主发块合并为单一实心无夹缝 OBB：
     * 玩家站在巨娘头顶时不再从刘海/发顶与内颅之间的微缝掉进头颅内部！
     */
    private static List<LocalObb> mergeIntoSingleHeadBox(List<LocalObb> input) {
        if (input.size() <= 1) {
            return input;
        }
        // 先找出头部体积最大的核心颅骨块作为参考基准，忽略远端飘出的细碎发饰
        LocalObb mainHead = input.get(0);
        for (LocalObb b : input) {
            if (b.volume() > mainHead.volume()) {
                mainHead = b;
            }
        }
        Vector3f axX = new Vector3f(1.0F, 0.0F, 0.0F);
        Vector3f axY = new Vector3f(0.0F, 1.0F, 0.0F);
        Vector3f axZ = new Vector3f(0.0F, 0.0F, 1.0F);
        float[] refBounds = projectBounds(mainHead, axX, axY, axZ);
        float minX = refBounds[0], maxX = refBounds[1];
        float minY = refBounds[2], maxY = refBounds[3];
        float minZ = refBounds[4], maxZ = refBounds[5];

        // 仅吸收紧贴核心颅骨 1.8px 以内的主发块/帽体，不把过长垂发拉宽成空气箱
        for (LocalObb b : input) {
            if (b == mainHead) {
                continue;
            }
            float[] bb = projectBounds(b, axX, axY, axZ);
            boolean nearCore = bb[0] >= refBounds[0] - 1.8F && bb[1] <= refBounds[1] + 1.8F
                    && bb[2] >= refBounds[2] - 1.2F && bb[3] <= refBounds[3] + 2.2F
                    && bb[4] >= refBounds[4] - 1.8F && bb[5] <= refBounds[5] + 1.8F;
            if (nearCore) {
                minX = Math.min(minX, bb[0]);
                maxX = Math.max(maxX, bb[1]);
                minY = Math.min(minY, bb[2]);
                maxY = Math.max(maxY, bb[3]);
                minZ = Math.min(minZ, bb[4]);
                maxZ = Math.max(maxZ, bb[5]);
            }
        }
        Vector3f center = new Vector3f((minX + maxX) * 0.5F, (minY + maxY) * 0.5F, (minZ + maxZ) * 0.5F);
        LocalObb unified = new LocalObb(
                center,
                (maxX - minX) * 0.5F,
                (maxY - minY) * 0.5F,
                (maxZ - minZ) * 0.5F,
                axX, axY, axZ, true,
                8.0F * ((maxX - minX) * 0.5F) * ((maxY - minY) * 0.5F) * ((maxZ - minZ) * 0.5F)
        );
        return List.of(unified);
    }

    /**
     * 仿 UE Auto Convex / Multi-Box 贪心聚类：
     * <ol>
     *   <li>Pass 1：严格低浪费同向合并，把高精模型的密集圆角切片无缝聚成完整手掌/靴底/外衣块；</li>
     *   <li>Pass 2：适度放宽容差继续收敛相邻同向轮廓；</li>
     *   <li>过滤合并后仍孤立存在的微小装饰（体积 &lt; 1.0 px³），保证至少保留 1 块主体；</li>
     *   <li>Pass 3：若仍超单骨预算，按最小新增空体积定向合并相邻块，避免粗暴截断丢掉手掌或靴底。</li>
     * </ol>
     */
    /**
     * 对高精曲面子骨（如 {@code BreastCheekLeft/Right}、{@code BreastWrapLeft/Right}、{@code Glute*}、{@code Foot}）
     * 在子骨自身朝向坐标系下执行紧凑顺弧预聚类，将零散微切片聚为贴合表面且零空气鼓包的对称薄斜盒。
     */
    private static void preClusterCurvedSubBone(
            List<LocalObb> boneBoxes,
            Matrix4f boneMatrix,
            float xSign,
            float zSign
    ) {
        int smallCount = 0;
        for (LocalObb box : boneBoxes) {
            if (box.volume() < 2.2F) {
                smallCount++;
            }
        }
        if (smallCount < boneBoxes.size() * 0.6F) {
            return;
        }
        Vector3f[] boneBasis = extractBoneBasisGt(boneMatrix, xSign, zSign);
        mergeLoop(boneBoxes, 0.45F, 0.25F, SUB_BONE_ALIGN_COS, 1, false, boneBasis);
        if (boneBoxes.size() > 3) {
            mergeLoop(boneBoxes, 0.65F, 0.42F, 0.0F, 3, true, boneBasis);
        }
    }

    @Nullable
    private static Vector3f[] extractBoneBasisGt(Matrix4f boneMatrix, float xSign, float zSign) {
        Vector3f dx = boneMatrix.transformDirection(new Vector3f(1.0F, 0.0F, 0.0F));
        dx.set(dx.x * xSign, dx.y, dx.z * zSign);
        if (dx.lengthSquared() < 1.0E-6F) {
            return null;
        }
        dx.normalize();

        Vector3f dy = boneMatrix.transformDirection(new Vector3f(0.0F, 1.0F, 0.0F));
        dy.set(dy.x * xSign, dy.y, dy.z * zSign);
        dy.fma(-dy.dot(dx), dx);
        if (dy.lengthSquared() < 1.0E-6F) {
            return null;
        }
        dy.normalize();
        Vector3f dz = new Vector3f(dx).cross(dy);
        if (dz.lengthSquared() < 1.0E-6F) {
            return null;
        }
        dz.normalize();
        return new Vector3f[]{dx, dy, dz};
    }

    private static List<LocalObb> clusterAndSimplify(List<LocalObb> input, int budget) {
        List<LocalObb> boxes = new ArrayList<>(input);

        // Pass 1：严格低浪费合并（不跨越空气、不拉胖异形轮廓）
        mergeLoop(boxes, STRICT_MAX_GAP_PX, STRICT_MAX_WASTE, STRICT_ALIGN_COS, 1, false, null);

        // Pass 2：适度放宽容差继续收敛相邻切片
        if (boxes.size() > budget) {
            mergeLoop(boxes, RELAXED_MAX_GAP_PX, RELAXED_MAX_WASTE, RELAXED_ALIGN_COS, budget, false, null);
        }

        // 合并后过滤真正孤立的微小饰品/纽扣（若全小则保底留最大块）
        if (boxes.size() > 1) {
            List<LocalObb> filtered = new ArrayList<>(boxes.size());
            LocalObb largest = boxes.get(0);
            for (LocalObb box : boxes) {
                if (box.volume() > largest.volume()) {
                    largest = box;
                }
                if (box.volume() >= POST_MERGE_MIN_VOLUME_PX3) {
                    filtered.add(box);
                }
            }
            if (filtered.isEmpty()) {
                filtered.add(largest);
            }
            boxes = filtered;
        }

        // Pass 3：超出预算时仅在严格低空气浪费（<= 36%）前提下收敛相邻轮廓，并用最优参考基杜绝歪斜空气砖
        if (boxes.size() > budget) {
            mergeLoop(boxes, BUDGET_MAX_GAP_PX, BUDGET_MAX_WASTE, 0.0F, budget, true, null);
        }

        // 兜底：若仍超出预算，按体积降序保留主轮廓盒
        if (boxes.size() > budget) {
            boxes.sort(Comparator.comparingDouble(LocalObb::volume).reversed());
            return new ArrayList<>(boxes.subList(0, budget));
        }
        return boxes;
    }

    private static void mergeLoop(
            List<LocalObb> boxes,
            float maxGapPx,
            float maxWasteRatio,
            float minAlignCos,
            int minCount,
            boolean ignoreOrientation,
            @Nullable Vector3f[] extraBasis
    ) {
        while (boxes.size() > minCount) {
            int bestI = -1;
            int bestJ = -1;
            LocalObb bestMerged = null;
            float bestScore = Float.POSITIVE_INFINITY;

            for (int i = 0; i < boxes.size(); i++) {
                LocalObb a = boxes.get(i);
                for (int j = i + 1; j < boxes.size(); j++) {
                    LocalObb b = boxes.get(j);
                    if (!ignoreOrientation && !areOrientationsCompatible(a, b, minAlignCos)) {
                        continue;
                    }
                    MergeCandidate cand = evaluateMerge(a, b, maxGapPx, maxWasteRatio, extraBasis);
                    if (cand != null && cand.score < bestScore) {
                        bestScore = cand.score;
                        bestI = i;
                        bestJ = j;
                        bestMerged = cand.merged;
                    }
                }
            }

            if (bestMerged == null) {
                break;
            }
            boxes.set(bestI, bestMerged);
            boxes.remove(bestJ);
        }
    }

    private record MergeCandidate(LocalObb merged, float score) {
    }

    @Nullable
    private static MergeCandidate evaluateMerge(
            LocalObb a,
            LocalObb b,
            float maxGapPx,
            float maxWasteRatio,
            @Nullable Vector3f[] extraBasis
    ) {
        // 同时评估「主参考块局部基」「次块局部基」「正交规范基」与可选「子骨局部基」，取包围盒最紧凑者，
        // 彻底避免不同倾角的曲面斜片强行沿单一斜轴合并时鼓出巨大的歪斜空气尖角！
        LocalObb ref = a.volume() >= b.volume() ? a : b;
        LocalObb other = (ref == a) ? b : a;

        MergeCandidate best = evaluateMergeOnBasis(
                a, b, ref.axX, ref.axY, ref.axZ, ref.axisAligned, maxGapPx, maxWasteRatio);

        if (!other.axisAligned) {
            MergeCandidate alt = evaluateMergeOnBasis(
                    a, b, other.axX, other.axY, other.axZ, false, maxGapPx, maxWasteRatio);
            if (alt != null && (best == null || alt.merged.volume() < best.merged.volume() * 0.98F)) {
                best = alt;
            }
        }
        if (!ref.axisAligned) {
            Vector3f cx = new Vector3f(1.0F, 0.0F, 0.0F);
            Vector3f cy = new Vector3f(0.0F, 1.0F, 0.0F);
            Vector3f cz = new Vector3f(0.0F, 0.0F, 1.0F);
            MergeCandidate ortho = evaluateMergeOnBasis(a, b, cx, cy, cz, true, maxGapPx, maxWasteRatio);
            if (ortho != null && (best == null || ortho.merged.volume() < best.merged.volume() * 0.96F)) {
                best = ortho;
            }
        }
        if (extraBasis != null && extraBasis.length == 3) {
            MergeCandidate sub = evaluateMergeOnBasis(
                    a, b, extraBasis[0], extraBasis[1], extraBasis[2], false, maxGapPx, maxWasteRatio);
            if (sub != null && (best == null || sub.merged.volume() < best.merged.volume() * 0.96F)) {
                best = sub;
            }
        }
        return best;
    }

    @Nullable
    private static MergeCandidate evaluateMergeOnBasis(
            LocalObb a,
            LocalObb b,
            Vector3f axX,
            Vector3f axY,
            Vector3f axZ,
            boolean axisAligned,
            float maxGapPx,
            float maxWasteRatio
    ) {
        float[] aBounds = projectBounds(a, axX, axY, axZ);
        float[] bBounds = projectBounds(b, axX, axY, axZ);

        float gapX = Math.max(0.0F, Math.max(aBounds[0] - bBounds[1], bBounds[0] - aBounds[1]));
        float gapY = Math.max(0.0F, Math.max(aBounds[2] - bBounds[3], bBounds[2] - aBounds[3]));
        float gapZ = Math.max(0.0F, Math.max(aBounds[4] - bBounds[5], bBounds[4] - aBounds[5]));
        if (gapX > maxGapPx || gapY > maxGapPx || gapZ > maxGapPx) {
            return null;
        }

        float minX = Math.min(aBounds[0], bBounds[0]);
        float maxX = Math.max(aBounds[1], bBounds[1]);
        float minY = Math.min(aBounds[2], bBounds[2]);
        float maxY = Math.max(aBounds[3], bBounds[3]);
        float minZ = Math.min(aBounds[4], bBounds[4]);
        float maxZ = Math.max(aBounds[5], bBounds[5]);

        float mHx = (maxX - minX) * 0.5F;
        float mHy = (maxY - minY) * 0.5F;
        float mHz = (maxZ - minZ) * 0.5F;
        float mergedVol = 8.0F * mHx * mHy * mHz;
        if (mergedVol <= 1.0E-4F) {
            return null;
        }

        float ovX = Math.max(0.0F, Math.min(aBounds[1], bBounds[1]) - Math.max(aBounds[0], bBounds[0]));
        float ovY = Math.max(0.0F, Math.min(aBounds[3], bBounds[3]) - Math.max(aBounds[2], bBounds[2]));
        float ovZ = Math.max(0.0F, Math.min(aBounds[5], bBounds[5]) - Math.max(aBounds[4], bBounds[4]));
        float overlapVol = ovX * ovY * ovZ;

        // 关键：使用累计真实原始方块实体体积 solidVolume 计算空体积浪费率，彻底杜绝多次合并级联虚胖成巨型空气砖！
        float combinedSolidVol = Math.min(mergedVol, Math.max(1.0E-4F, a.solidVolume + b.solidVolume - overlapVol));
        float wasteRatio = Math.max(0.0F, (mergedVol - combinedSolidVol) / mergedVol);
        if (wasteRatio > maxWasteRatio) {
            return null;
        }

        Vector3f center = new Vector3f()
                .fma((minX + maxX) * 0.5F, axX)
                .fma((minY + maxY) * 0.5F, axY)
                .fma((minZ + maxZ) * 0.5F, axZ);
        LocalObb merged = new LocalObb(
                center, mHx, mHy, mHz,
                new Vector3f(axX), new Vector3f(axY), new Vector3f(axZ),
                axisAligned,
                combinedSolidVol
        );
        float gapPenalty = (gapX + gapY + gapZ) * 0.18F;
        return new MergeCandidate(merged, wasteRatio + gapPenalty);
    }

    private static float[] projectBounds(LocalObb box, Vector3f axX, Vector3f axY, Vector3f axZ) {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        Vector3f corner = new Vector3f();
        for (int mask = 0; mask < 8; mask++) {
            float sx = (mask & 1) == 0 ? -box.hx : box.hx;
            float sy = (mask & 2) == 0 ? -box.hy : box.hy;
            float sz = (mask & 4) == 0 ? -box.hz : box.hz;
            corner.set(box.center).fma(sx, box.axX).fma(sy, box.axY).fma(sz, box.axZ);
            float px = corner.dot(axX);
            float py = corner.dot(axY);
            float pz = corner.dot(axZ);
            if (px < minX) {
                minX = px;
            }
            if (px > maxX) {
                maxX = px;
            }
            if (py < minY) {
                minY = py;
            }
            if (py > maxY) {
                maxY = py;
            }
            if (pz < minZ) {
                minZ = pz;
            }
            if (pz > maxZ) {
                maxZ = pz;
            }
        }
        return new float[]{minX, maxX, minY, maxY, minZ, maxZ};
    }

    private static boolean areOrientationsCompatible(LocalObb a, LocalObb b, float minAlignCos) {
        if (a.axisAligned && b.axisAligned) {
            return true;
        }
        // 允许带微倾角（如 ±3°~±10° 圆角切片）的非正交块合并入正交主干，统一以大体积块为基轴
        return maxAbsDotWithBasis(a.axX, b) >= minAlignCos
                && maxAbsDotWithBasis(a.axY, b) >= minAlignCos
                && maxAbsDotWithBasis(a.axZ, b) >= minAlignCos;
    }

    private static float maxAbsDotWithBasis(Vector3f v, LocalObb b) {
        return Math.max(Math.abs(v.dot(b.axX)),
                Math.max(Math.abs(v.dot(b.axY)), Math.abs(v.dot(b.axZ))));
    }

    private static boolean isNearlyCanonical(Vector3f v) {
        float m = Math.max(Math.abs(v.x), Math.max(Math.abs(v.y), Math.abs(v.z)));
        return m >= AXIS_SNAP_COS;
    }

    /**
     * 过滤不属于角色主体/衣物轮廓的浮动装饰与挂载辅助骨（保留裙摆、帽子、鞋靴、宽袖等真实外形）。
     */
    private static boolean isIgnoredCollisionSubtree(String boneName) {
        String c = cleanName(boneName);
        return c.contains("locator")
                || c.contains("camera")
                || c.contains("view")
                || c.contains("background")
                || c.contains("effect")
                || c.contains("halo")
                || c.contains("wing")
                || c.contains("tail")
                || c.contains("cape")
                || c.contains("cloak")
                || c.contains("elytra")
                || c.contains("weapon")
                || c.contains("sword")
                || c.contains("stick")
                || c.contains("gun")
                || c.contains("parrot")
                || c.contains("nametag")
                || c.contains("ahoge")
                || c.contains("ponytail")
                || c.contains("ribbon")
                || c.contains("eyelash")
                || c.contains("eyebrow");
    }

    private static String cleanName(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static final class LocalObb {
        final Vector3f center;
        final float hx;
        final float hy;
        final float hz;
        final Vector3f axX;
        final Vector3f axY;
        final Vector3f axZ;
        final boolean axisAligned;
        /** 组成该聚类盒的所有原始 GeoCube 真实实体体积之和（防止多轮合并把空气当实体引发级联膨胀） */
        final float solidVolume;

        LocalObb(Vector3f center, float hx, float hy, float hz,
                 Vector3f axX, Vector3f axY, Vector3f axZ, boolean axisAligned) {
            this(center, hx, hy, hz, axX, axY, axZ, axisAligned, 8.0F * hx * hy * hz);
        }

        LocalObb(Vector3f center, float hx, float hy, float hz,
                 Vector3f axX, Vector3f axY, Vector3f axZ, boolean axisAligned, float solidVolume) {
            this.center = center;
            this.hx = hx;
            this.hy = hy;
            this.hz = hz;
            this.axX = axX;
            this.axY = axY;
            this.axZ = axZ;
            this.axisAligned = axisAligned;
            this.solidVolume = solidVolume;
        }

        float volume() {
            return 8.0F * this.hx * this.hy * this.hz;
        }

        BakedBoneObb toBaked(byte boneId, byte regionId) {
            float qx = 0.0F;
            float qy = 0.0F;
            float qz = 0.0F;
            float qw = 1.0F;
            if (!this.axisAligned) {
                Matrix3f rotMat = new Matrix3f(
                        this.axX.x, this.axX.y, this.axX.z,
                        this.axY.x, this.axY.y, this.axY.z,
                        this.axZ.x, this.axZ.y, this.axZ.z
                );
                Quaternionf q = new Quaternionf().setFromNormalized(rotMat).normalize();
                qx = q.x;
                qy = q.y;
                qz = q.z;
                qw = q.w;
            }
            return new BakedBoneObb(
                    boneId, regionId,
                    this.center.x, this.center.y, this.center.z,
                    this.hx, this.hy, this.hz,
                    qx, qy, qz, qw
            ).clamped();
        }
    }
}
