package work.wstudio.gtsandbox.client.horizon;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.cache.object.GeoVertex;

import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仿虚幻引擎 Auto-LOD（屏幕误差/重要性自动减面）+ Distant Horizons（颜色感知空间体素聚类）的
 * 巨大娘多级模型自动 LOD 烘焙器（纯客户端）：
 * <ol>
 *   <li>直接解析任意内置模型或外置模型包的 {@link BakedGeoModel} 与真实贴图 {@link NativeImage}；</li>
 *   <li>严格复现 GeckoLib 骨骼层级与方块旋转，保留头发、外套、裙摆、靴子与饰品等真实视觉轮廓，
 *       仅跳过隐藏骨、零缩放骨与全透明废面；</li>
 *   <li>自动生成三档渐进 LOD：
 *       <ul>
 *         <li><b>LOD1</b>：保留真实贴图 UV 与法线的精简骨骼蒙皮网格（至多 960 个高权重主干面片）；</li>
 *         <li><b>LOD2</b>：逐骨颜色感知体素聚类盒（约 45～72 盒），六面烘焙真实贴图均色，杜绝远距贴图闪烁；</li>
 *         <li><b>LOD3</b>：超远距地平线粗粒度代理盒（约 12～20 盒），数公里外仍忠实保留角色剪影与配色。</li>
 *       </ul>
 *   </li>
 * </ol>
 */
public final class GiantessAutoLodBaker {

    /** LOD1 最大保留面片预算（兼顾 100～200 盒内置模型近 100% 还原与 2000+ 盒外置 YSM 精模大幅减面） */
    private static final int LOD1_MAX_QUADS = 960;
    /** LOD1 过滤亚像素微饰的最大边长阈值（归一化格，0.018 格 ≈ 0.29px） */
    private static final float LOD1_MIN_CUBE_MAX_SIDE = 0.018F;
    /** LOD1 过滤亚像素微饰的表面积阈值（平方归一化格） */
    private static final float LOD1_MIN_CUBE_AREA = 0.0012F;
    /** LOD2 空间哈希预聚类触发阈值（单骨盒数超过此值时先 O(N) 体素网格合并，确保 3000 盒精模 3ms 内完成烘焙） */
    private static final int PRECLUSTER_TRIGGER_COUNT = 56;
    /** LOD2 预聚类体素网格边长（归一化格 ≈ 1.15px） */
    private static final float PRECLUSTER_CELL_SIZE = 0.072F;
    /** LOD2 / LOD3 过滤噪点微盒最小表面积 */
    private static final float MIN_CLUSTER_AREA = 0.00045F;

    /** LOD2 逐骨体素盒数量预算（总计上限 72 盒） */
    private static final int[] LOD2_BONE_BUDGET = {
            8,  // 0: PELVIS（腰臀/裙摆）
            18, // 1: TORSO（躯干/外套/胸襟/领口）
            10, // 2: HEAD（脸部/刘海/后发/马尾/发饰）
            4,  // 3: LEFT_ARM_UPPER
            4,  // 4: LEFT_ARM_LOWER
            4,  // 5: RIGHT_ARM_UPPER
            4,  // 6: RIGHT_ARM_LOWER
            4,  // 7: LEFT_LEG_UPPER
            4,  // 8: LEFT_LEG_LOWER
            4,  // 9: RIGHT_LEG_UPPER
            4,  // 10: RIGHT_LEG_LOWER
            2,  // 11: LEFT_FOOT
            2   // 12: RIGHT_FOOT
    };

    /** LOD3 超远距地平线逐骨粗粒度盒数量预算（总计上限 20 盒） */
    private static final int[] LOD3_BONE_BUDGET = {
            2, // 0: PELVIS（裙摆主色块）
            4, // 1: TORSO（外套/上衣主色块）
            3, // 2: HEAD（脸 + 主发冠 + 长发尾/发饰）
            1, // 3: LEFT_ARM_UPPER
            1, // 4: LEFT_ARM_LOWER
            1, // 5: RIGHT_ARM_UPPER
            1, // 6: RIGHT_ARM_LOWER
            1, // 7: LEFT_LEG_UPPER
            1, // 8: LEFT_LEG_LOWER
            1, // 9: RIGHT_LEG_UPPER
            1, // 10: RIGHT_LEG_LOWER
            1, // 11: LEFT_FOOT
            1  // 12: RIGHT_FOOT
    };

    private static final int CUTOUT_ALPHA_THRESHOLD = 28;
    private static final int UV_SAMPLE_GRID = 4;

    private GiantessAutoLodBaker() {
    }

    private record ExtractedQuad(
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float nx, float ny, float nz,
            float area,
            float r, float g, float b
    ) {
    }

    private record ExtractedCube(
            byte boneId,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ,
            float totalArea,
            float importanceScore,
            List<ExtractedQuad> quads
    ) {
        float maxSide() {
            return Math.max(this.maxX - this.minX, Math.max(this.maxY - this.minY, this.maxZ - this.minZ));
        }
    }

    private static final class ColorCluster {
        final byte boneId;
        float minX, minY, minZ;
        float maxX, maxY, maxZ;
        float solidVolume;
        float totalArea;
        final float[] faceR = new float[6];
        final float[] faceG = new float[6];
        final float[] faceB = new float[6];
        final float[] faceArea = new float[6];
        float avgR;
        float avgG;
        float avgB;

        ColorCluster(byte boneId, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
            this.boneId = boneId;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.solidVolume = Math.max(1.0E-7F, boxVolume(minX, minY, minZ, maxX, maxY, maxZ));
        }

        ColorCluster copy() {
            ColorCluster c = new ColorCluster(
                    this.boneId, this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ
            );
            c.solidVolume = this.solidVolume;
            c.totalArea = this.totalArea;
            System.arraycopy(this.faceR, 0, c.faceR, 0, 6);
            System.arraycopy(this.faceG, 0, c.faceG, 0, 6);
            System.arraycopy(this.faceB, 0, c.faceB, 0, 6);
            System.arraycopy(this.faceArea, 0, c.faceArea, 0, 6);
            c.avgR = this.avgR;
            c.avgG = this.avgG;
            c.avgB = this.avgB;
            return c;
        }

        void addFaceSample(int faceIdx, float r, float g, float b, float area) {
            float w = Math.max(1.0E-6F, area);
            this.faceR[faceIdx] += r * w;
            this.faceG[faceIdx] += g * w;
            this.faceB[faceIdx] += b * w;
            this.faceArea[faceIdx] += w;
            this.totalArea += w;
        }

        void recomputeAvgColor() {
            float rSum = 0.0F;
            float gSum = 0.0F;
            float bSum = 0.0F;
            float aSum = 0.0F;
            for (int f = 0; f < 6; f++) {
                rSum += this.faceR[f];
                gSum += this.faceG[f];
                bSum += this.faceB[f];
                aSum += this.faceArea[f];
            }
            if (aSum > 1.0E-7F) {
                this.avgR = rSum / aSum;
                this.avgG = gSum / aSum;
                this.avgB = bSum / aSum;
            } else {
                this.avgR = 0.78F;
                this.avgG = 0.80F;
                this.avgB = 0.85F;
            }
        }

        void absorb(ColorCluster other) {
            this.minX = Math.min(this.minX, other.minX);
            this.minY = Math.min(this.minY, other.minY);
            this.minZ = Math.min(this.minZ, other.minZ);
            this.maxX = Math.max(this.maxX, other.maxX);
            this.maxY = Math.max(this.maxY, other.maxY);
            this.maxZ = Math.max(this.maxZ, other.maxZ);
            this.solidVolume += other.solidVolume;
            this.totalArea += other.totalArea;
            for (int f = 0; f < 6; f++) {
                this.faceR[f] += other.faceR[f];
                this.faceG[f] += other.faceG[f];
                this.faceB[f] += other.faceB[f];
                this.faceArea[f] += other.faceArea[f];
            }
            this.recomputeAvgColor();
        }

        GiantessModelLodSet.LodColorBox toLodColorBox() {
            float[] outR = new float[6];
            float[] outG = new float[6];
            float[] outB = new float[6];
            for (int f = 0; f < 6; f++) {
                if (this.faceArea[f] > 1.0E-7F) {
                    outR[f] = Mth.clamp(this.faceR[f] / this.faceArea[f], 0.0F, 1.0F);
                    outG[f] = Mth.clamp(this.faceG[f] / this.faceArea[f], 0.0F, 1.0F);
                    outB[f] = Mth.clamp(this.faceB[f] / this.faceArea[f], 0.0F, 1.0F);
                } else {
                    outR[f] = Mth.clamp(this.avgR, 0.0F, 1.0F);
                    outG[f] = Mth.clamp(this.avgG, 0.0F, 1.0F);
                    outB[f] = Mth.clamp(this.avgB, 0.0F, 1.0F);
                }
            }
            // 为零厚度纸片（如裙片/长发片）赋予极薄防退化厚度（0.008 格 ≈ 0.13px），确保各视角下可见不穿缝
            float pad = 0.004F;
            float x0 = this.minX;
            float x1 = this.maxX;
            float y0 = this.minY;
            float y1 = this.maxY;
            float z0 = this.minZ;
            float z1 = this.maxZ;
            if (x1 - x0 < 0.008F) {
                x0 -= pad;
                x1 += pad;
            }
            if (y1 - y0 < 0.008F) {
                y0 -= pad;
                y1 += pad;
            }
            if (z1 - z0 < 0.008F) {
                z0 -= pad;
                z1 += pad;
            }
            return new GiantessModelLodSet.LodColorBox(this.boneId, x0, y0, z0, x1, y1, z1, outR, outG, outB);
        }
    }

    /**
     * 为指定模型自动烘焙 LOD1（带真实贴图精简网格）、LOD2（体素色块聚类）与 LOD3（超远距剪影代理）。
     */
    public static GiantessModelLodSet bake(
            String modelId,
            BakedGeoModel model,
            ResourceLocation textureResource,
            @Nullable NativeImage textureImage,
            SkeletonRigProfile rigProfile
    ) {
        ModelAlignmentMetrics align = rigProfile.getAlignment();
        GiantessRigProportions props = rigProfile.getProportions();
        float visualScale = align.visualScale() > 0.05F ? align.visualScale() : 1.0F;

        // 1. 解析 13 根核心驱动骨并构建 GeoBone -> driverId 映射
        Map<String, GeoBone> boneByName = new HashMap<>();
        for (GeoBone top : model.topLevelBones()) {
            indexBonesRecursive(top, boneByName);
        }

        Map<GeoBone, Byte> boneToDriver = new HashMap<>();
        GeoBone pelvisBone = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.PELVIS);
        GeoBone torsoBone = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.TORSO);
        GeoBone headBone = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.HEAD);
        GeoBone lArmUp = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.LEFT_ARM_UPPER);
        GeoBone lArmLow = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.LEFT_ARM_LOWER);
        GeoBone rArmUp = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.RIGHT_ARM_UPPER);
        GeoBone rArmLow = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.RIGHT_ARM_LOWER);
        GeoBone lLegUp = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.LEFT_LEG_UPPER);
        GeoBone lLegLow = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.LEFT_LEG_LOWER);
        GeoBone rLegUp = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.RIGHT_LEG_UPPER);
        GeoBone rLegLow = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone lFoot = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.LEFT_FOOT);
        GeoBone rFoot = findMappedBone(boneByName, rigProfile, GiantessBoneSlot.RIGHT_FOOT);

        registerDriver(boneToDriver, pelvisBone, BakedBoneObb.BONE_PELVIS);
        registerDriver(boneToDriver, torsoBone, BakedBoneObb.BONE_TORSO);
        registerDriver(boneToDriver, headBone, BakedBoneObb.BONE_HEAD);
        registerDriver(boneToDriver, lArmUp, BakedBoneObb.BONE_LEFT_ARM_UPPER);
        registerDriver(boneToDriver, lArmLow, BakedBoneObb.BONE_LEFT_ARM_LOWER);
        registerDriver(boneToDriver, rArmUp, BakedBoneObb.BONE_RIGHT_ARM_UPPER);
        registerDriver(boneToDriver, rArmLow, BakedBoneObb.BONE_RIGHT_ARM_LOWER);
        registerDriver(boneToDriver, lLegUp, BakedBoneObb.BONE_LEFT_LEG_UPPER);
        registerDriver(boneToDriver, lLegLow, BakedBoneObb.BONE_LEFT_LEG_LOWER);
        registerDriver(boneToDriver, rLegUp, BakedBoneObb.BONE_RIGHT_LEG_UPPER);
        registerDriver(boneToDriver, rLegLow, BakedBoneObb.BONE_RIGHT_LEG_LOWER);

        boolean hasLeftFoot = lLegLow != null && lFoot != null && isDescendantOf(lFoot, lLegLow);
        boolean hasRightFoot = rLegLow != null && rFoot != null && isDescendantOf(rFoot, rLegLow);
        if (hasLeftFoot) {
            registerDriver(boneToDriver, lFoot, BakedBoneObb.BONE_LEFT_FOOT);
        }
        if (hasRightFoot) {
            registerDriver(boneToDriver, rFoot, BakedBoneObb.BONE_RIGHT_FOOT);
        }

        // 2. 第一遍遍历：提取每根驱动骨在归一化 GeckoLib 空间中的精确枢轴点（缺失骨使用 RigProportions 兜底）
        Vector3f[] bonePivots = buildFallbackPivots(props, align);
        boolean[] pivotFound = new boolean[BakedBoneObb.BONE_COUNT];
        Matrix4f identity = new Matrix4f();
        for (GeoBone top : model.topLevelBones()) {
            collectPivotsRecursive(top, identity, boneToDriver, visualScale, bonePivots, pivotFound);
        }
        // 若无独立 PELVIS 骨，使用 TORSO 枢轴作为骨盆基准，确保下蹲/坐姿无错位
        if (!pivotFound[BakedBoneObb.BONE_PELVIS] && pivotFound[BakedBoneObb.BONE_TORSO]) {
            bonePivots[BakedBoneObb.BONE_PELVIS].set(bonePivots[BakedBoneObb.BONE_TORSO]);
        }

        // 3. 第二遍遍历：在各自驱动骨局部空间中提取全部可见方块、精确 UV 与真实贴图面色
        List<List<ExtractedCube>> cubesByBone = new ArrayList<>(BakedBoneObb.BONE_COUNT);
        for (int i = 0; i < BakedBoneObb.BONE_COUNT; i++) {
            cubesByBone.add(new ArrayList<>());
        }
        int[] sourceStats = new int[2]; // [0]=sourceCubeCount, [1]=sourceQuadCount
        for (GeoBone top : model.topLevelBones()) {
            extractCubesRecursive(
                    top, identity, (byte) -1,
                    boneToDriver, bonePivots, visualScale,
                    textureImage, cubesByBone, sourceStats
            );
        }

        // 4. 自动生成 LOD1（UE 重要性减面：保留真实贴图与主干轮廓）
        GiantessModelLodSet.LodTexturedQuad[] lod1Quads = buildLod1Quads(cubesByBone);

        // 5. 自动生成 LOD2（Distant Horizons 颜色感知空间体素聚类）与 LOD3（超远距粗粒度剪影）
        List<GiantessModelLodSet.LodColorBox> lod2Out = new ArrayList<>(64);
        List<GiantessModelLodSet.LodColorBox> lod3Out = new ArrayList<>(20);
        for (byte boneId = 0; boneId < BakedBoneObb.BONE_COUNT; boneId++) {
            List<ExtractedCube> rawCubes = cubesByBone.get(boneId);
            if (rawCubes.isEmpty()) {
                continue;
            }
            List<ColorCluster> initialClusters = buildInitialClusters(rawCubes);
            if (initialClusters.isEmpty()) {
                continue;
            }

            List<ColorCluster> lod2Clusters = simplifyClusters(
                    initialClusters,
                    LOD2_BONE_BUDGET[boneId],
                    true
            );
            for (ColorCluster c : lod2Clusters) {
                lod2Out.add(c.toLodColorBox());
            }

            List<ColorCluster> lod3Seed = new ArrayList<>(lod2Clusters.size());
            for (ColorCluster c : lod2Clusters) {
                lod3Seed.add(c.copy());
            }
            List<ColorCluster> lod3Clusters = simplifyClusters(
                    lod3Seed,
                    LOD3_BONE_BUDGET[boneId],
                    false
            );
            for (ColorCluster c : lod3Clusters) {
                lod3Out.add(c.toLodColorBox());
            }
        }

        return new GiantessModelLodSet(
                modelId,
                textureResource,
                align,
                props,
                bonePivots,
                lArmLow != null,
                rArmLow != null,
                lLegLow != null,
                rLegLow != null,
                hasLeftFoot,
                hasRightFoot,
                lod1Quads,
                lod2Out.toArray(GiantessModelLodSet.LodColorBox[]::new),
                lod3Out.toArray(GiantessModelLodSet.LodColorBox[]::new),
                sourceStats[0],
                sourceStats[1]
        );
    }

    // ==================== 骨骼索引与枢轴提取 ====================

    private static void indexBonesRecursive(GeoBone bone, Map<String, GeoBone> out) {
        if (bone.getName() != null) {
            out.putIfAbsent(bone.getName(), bone);
        }
        for (GeoBone child : bone.getChildBones()) {
            indexBonesRecursive(child, out);
        }
    }

    @Nullable
    private static GeoBone findMappedBone(
            Map<String, GeoBone> boneByName,
            SkeletonRigProfile rig,
            GiantessBoneSlot slot
    ) {
        String name = rig.getBoneName(slot);
        return name != null ? boneByName.get(name) : null;
    }

    private static void registerDriver(Map<GeoBone, Byte> map, @Nullable GeoBone bone, byte driverId) {
        if (bone != null) {
            map.put(bone, driverId);
        }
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

    private static boolean isIkLimbBone(byte boneId) {
        return boneId >= BakedBoneObb.BONE_LEFT_ARM_UPPER && boneId <= BakedBoneObb.BONE_RIGHT_LEG_LOWER;
    }

    private static Vector3f[] buildFallbackPivots(GiantessRigProportions p, ModelAlignmentMetrics align) {
        float yOff = align.yOffsetBlocks();
        float xFlip = align.forwardFlip180() ? 1.0F : -1.0F;
        float zFlip = align.forwardFlip180() ? -1.0F : 1.0F;

        Vector3f[] o = new Vector3f[BakedBoneObb.BONE_COUNT];
        o[BakedBoneObb.BONE_PELVIS] = pt(0.0F, p.torsoPivotY(), 0.0F, xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_TORSO] = pt(0.0F, p.torsoPivotY(), 0.0F, xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_HEAD] = pt(0.0F, p.neckY(), p.neckZ(), xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_LEFT_ARM_UPPER] = pt(p.shoulderX(), p.shoulderY(), p.shoulderZ(), xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_LEFT_ARM_LOWER] = pt(
                p.shoulderX() + p.armElbowOutX(),
                p.shoulderY() - p.armUpperLen(),
                p.shoulderZ() + p.armElbowOffsetZ(),
                xFlip, zFlip, yOff
        );
        o[BakedBoneObb.BONE_RIGHT_ARM_UPPER] = pt(-p.shoulderX(), p.shoulderY(), p.shoulderZ(), xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_RIGHT_ARM_LOWER] = pt(
                -p.shoulderX() - p.armElbowOutX(),
                p.shoulderY() - p.armUpperLen(),
                p.shoulderZ() + p.armElbowOffsetZ(),
                xFlip, zFlip, yOff
        );
        o[BakedBoneObb.BONE_LEFT_LEG_UPPER] = pt(p.hipX(), p.hipY(), p.hipZ(), xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_LEFT_LEG_LOWER] = pt(
                p.hipX() + p.legKneeOutX(),
                p.hipY() - p.legUpperLen(),
                p.hipZ() + p.legKneeOffsetZ(),
                xFlip, zFlip, yOff
        );
        o[BakedBoneObb.BONE_RIGHT_LEG_UPPER] = pt(-p.hipX(), p.hipY(), p.hipZ(), xFlip, zFlip, yOff);
        o[BakedBoneObb.BONE_RIGHT_LEG_LOWER] = pt(
                -p.hipX() - p.legKneeOutX(),
                p.hipY() - p.legUpperLen(),
                p.hipZ() + p.legKneeOffsetZ(),
                xFlip, zFlip, yOff
        );
        o[BakedBoneObb.BONE_LEFT_FOOT] = pt(
                p.hipX() + p.legKneeOutX() + p.ankleOffsetOutX(),
                p.hipY() - p.legUpperLen() + p.ankleOffsetY(),
                p.hipZ() + p.legKneeOffsetZ() + p.ankleOffsetZ(),
                xFlip, zFlip, yOff
        );
        o[BakedBoneObb.BONE_RIGHT_FOOT] = pt(
                -p.hipX() - p.legKneeOutX() - p.ankleOffsetOutX(),
                p.hipY() - p.legUpperLen() + p.ankleOffsetY(),
                p.hipZ() + p.legKneeOffsetZ() + p.ankleOffsetZ(),
                xFlip, zFlip, yOff
        );
        return o;
    }

    private static Vector3f pt(float gx, float gy, float gz, float xFlip, float zFlip, float yOffBlocks) {
        return new Vector3f(
                (gx / 16.0F) * xFlip,
                (gy / 16.0F) - yOffBlocks,
                (gz / 16.0F) * zFlip
        );
    }

    private static void collectPivotsRecursive(
            GeoBone bone,
            Matrix4f parentMatrix,
            Map<GeoBone, Byte> boneToDriver,
            float visualScale,
            Vector3f[] outPivots,
            boolean[] outFound
    ) {
        if (isBoneVisuallySkipped(bone)) {
            return;
        }
        Byte ownDriver = boneToDriver.get(bone);
        Matrix4f preRot = new Matrix4f(parentMatrix);
        if (bone.getPosX() != 0.0F || bone.getPosY() != 0.0F || bone.getPosZ() != 0.0F) {
            // 与 GeckoLib RenderUtils.translateMatrixToBone 保持完全一致：posX 取反
            preRot.translate(-bone.getPosX() / 16.0F, bone.getPosY() / 16.0F, bone.getPosZ() / 16.0F);
        }
        float px = bone.getPivotX() / 16.0F;
        float py = bone.getPivotY() / 16.0F;
        float pz = bone.getPivotZ() / 16.0F;
        if (ownDriver != null) {
            Vector3f pivotNorm = new Vector3f(px, py, pz);
            preRot.transformPosition(pivotNorm);
            pivotNorm.mul(visualScale);
            outPivots[ownDriver] = pivotNorm;
            outFound[ownDriver] = true;
        }

        Matrix4f local = applyBoneLocalTransform(preRot, bone, ownDriver, px, py, pz);
        for (GeoBone child : bone.getChildBones()) {
            collectPivotsRecursive(child, local, boneToDriver, visualScale, outPivots, outFound);
        }
    }

    private static boolean isBoneVisuallySkipped(GeoBone bone) {
        if (bone.isHidden() || Boolean.TRUE.equals(bone.shouldNeverRender())) {
            return true;
        }
        float sx = Math.abs(bone.getScaleX());
        float sy = Math.abs(bone.getScaleY());
        float sz = Math.abs(bone.getScaleZ());
        return (sx * sy * sz) < 1.0E-5F;
    }

    private static Matrix4f applyBoneLocalTransform(
            Matrix4f preRot,
            GeoBone bone,
            @Nullable Byte ownDriver,
            float px, float py, float pz
    ) {
        Matrix4f local = new Matrix4f(preRot);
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
        return local;
    }

    // ==================== 几何与真实贴图颜色提取 ====================

    private static void extractCubesRecursive(
            GeoBone bone,
            Matrix4f parentMatrix,
            byte inheritedDriver,
            Map<GeoBone, Byte> boneToDriver,
            Vector3f[] bonePivots,
            float visualScale,
            @Nullable NativeImage textureImage,
            List<List<ExtractedCube>> cubesByBone,
            int[] sourceStats
    ) {
        if (isBoneVisuallySkipped(bone)) {
            return;
        }
        Byte ownDriver = boneToDriver.get(bone);
        byte activeDriver = ownDriver != null ? ownDriver : inheritedDriver;

        Matrix4f preRot = new Matrix4f(parentMatrix);
        if (bone.getPosX() != 0.0F || bone.getPosY() != 0.0F || bone.getPosZ() != 0.0F) {
            // 与 GeckoLib RenderUtils.translateMatrixToBone 保持完全一致：posX 取反
            preRot.translate(-bone.getPosX() / 16.0F, bone.getPosY() / 16.0F, bone.getPosZ() / 16.0F);
        }
        float px = bone.getPivotX() / 16.0F;
        float py = bone.getPivotY() / 16.0F;
        float pz = bone.getPivotZ() / 16.0F;
        Matrix4f local = applyBoneLocalTransform(preRot, bone, ownDriver, px, py, pz);

        if (!bone.getCubes().isEmpty()) {
            for (GeoCube cube : bone.getCubes()) {
                sourceStats[0]++;
                ExtractedCube extracted = extractSingleCube(
                        cube, local, activeDriver, bonePivots, visualScale, textureImage, sourceStats
                );
                if (extracted != null) {
                    cubesByBone.get(extracted.boneId()).add(extracted);
                }
            }
        }

        for (GeoBone child : bone.getChildBones()) {
            extractCubesRecursive(
                    child, local, activeDriver,
                    boneToDriver, bonePivots, visualScale,
                    textureImage, cubesByBone, sourceStats
            );
        }
    }

    @Nullable
    private static ExtractedCube extractSingleCube(
            GeoCube cube,
            Matrix4f boneMatrix,
            byte assignedDriver,
            Vector3f[] bonePivots,
            float visualScale,
            @Nullable NativeImage textureImage,
            int[] sourceStats
    ) {
        Matrix4f cubeMatrix = applyCubeRotation(boneMatrix, cube);
        Matrix3f normalMatrix = cubeMatrix.normal(new Matrix3f());

        // 先将全部顶点变换到归一化模型空间，用于对未映射顶层装饰骨按高度归属到最合理驱动骨
        GeoQuad[] rawQuads = cube.quads();
        if (rawQuads == null || rawQuads.length == 0) {
            return null;
        }

        byte driver = assignedDriver;
        if (driver < 0) {
            driver = guessDriverByHeight(rawQuads, cubeMatrix, visualScale, bonePivots);
        }
        Vector3f pivot = bonePivots[driver];

        List<ExtractedQuad> visibleQuads = new ArrayList<>(rawQuads.length);
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        float totalArea = 0.0F;

        Vector3f v0 = new Vector3f();
        Vector3f v1 = new Vector3f();
        Vector3f v2 = new Vector3f();
        Vector3f v3 = new Vector3f();
        Vector3f e1 = new Vector3f();
        Vector3f e2 = new Vector3f();
        Vector3f cross = new Vector3f();
        Vector3f nrm = new Vector3f();
        float[] sampledRgba = new float[4];

        for (GeoQuad quad : rawQuads) {
            if (quad == null || quad.vertices() == null || quad.vertices().length < 4) {
                continue;
            }
            sourceStats[1]++;
            GeoVertex[] qv = quad.vertices();
            transformVertex(cubeMatrix, qv[0], visualScale, pivot, v0);
            transformVertex(cubeMatrix, qv[1], visualScale, pivot, v1);
            transformVertex(cubeMatrix, qv[2], visualScale, pivot, v2);
            transformVertex(cubeMatrix, qv[3], visualScale, pivot, v3);

            // 计算四边形真实表面积（两个三角形面积之和）
            e1.set(v1).sub(v0);
            e2.set(v2).sub(v0);
            cross.set(e1).cross(e2);
            float tri1 = 0.5F * cross.length();
            e1.set(v2).sub(v0);
            e2.set(v3).sub(v0);
            cross.set(e1).cross(e2);
            float tri2 = 0.5F * cross.length();
            float area = tri1 + tri2;
            if (!Float.isFinite(area) || area < 1.0E-7F) {
                continue;
            }

            // 采样真实贴图 UV 区域：剔除 100% 全透明废面，并烘焙精准面色供 LOD2/LOD3 使用
            sampleQuadColor(textureImage, qv, sampledRgba);
            if (sampledRgba[3] <= 0.001F) {
                continue;
            }

            Vector3f rawNormal = quad.normal();
            if (rawNormal != null && rawNormal.lengthSquared() > 1.0E-6F) {
                nrm.set(rawNormal).mul(normalMatrix);
                if (nrm.lengthSquared() > 1.0E-6F) {
                    nrm.normalize();
                } else {
                    nrm.set(0.0F, 1.0F, 0.0F);
                }
            } else {
                e1.set(v1).sub(v0);
                e2.set(v3).sub(v0);
                nrm.set(e1).cross(e2);
                if (nrm.lengthSquared() > 1.0E-6F) {
                    nrm.normalize();
                } else {
                    nrm.set(0.0F, 1.0F, 0.0F);
                }
            }

            minX = Math.min(minX, Math.min(Math.min(v0.x, v1.x), Math.min(v2.x, v3.x)));
            minY = Math.min(minY, Math.min(Math.min(v0.y, v1.y), Math.min(v2.y, v3.y)));
            minZ = Math.min(minZ, Math.min(Math.min(v0.z, v1.z), Math.min(v2.z, v3.z)));
            maxX = Math.max(maxX, Math.max(Math.max(v0.x, v1.x), Math.max(v2.x, v3.x)));
            maxY = Math.max(maxY, Math.max(Math.max(v0.y, v1.y), Math.max(v2.y, v3.y)));
            maxZ = Math.max(maxZ, Math.max(Math.max(v0.z, v1.z), Math.max(v2.z, v3.z)));

            totalArea += area;
            visibleQuads.add(new ExtractedQuad(
                    v0.x, v0.y, v0.z, qv[0].texU(), qv[0].texV(),
                    v1.x, v1.y, v1.z, qv[1].texU(), qv[1].texV(),
                    v2.x, v2.y, v2.z, qv[2].texU(), qv[2].texV(),
                    v3.x, v3.y, v3.z, qv[3].texU(), qv[3].texV(),
                    nrm.x, nrm.y, nrm.z,
                    area,
                    sampledRgba[0], sampledRgba[1], sampledRgba[2]
            ));
        }

        if (visibleQuads.isEmpty()) {
            return null;
        }

        // UE 风格视觉重要性评分：面积越大 + 离驱动骨中心越靠外（决定外轮廓剪影），保留优先级越高
        float cx = 0.5F * (minX + maxX);
        float cy = 0.5F * (minY + maxY);
        float cz = 0.5F * (minZ + maxZ);
        float radialBonus = 1.0F + 0.35F * Mth.clamp(Mth.sqrt(cx * cx + cy * cy + cz * cz), 0.0F, 1.5F);
        float importance = totalArea * radialBonus;

        return new ExtractedCube(
                driver,
                minX, minY, minZ, maxX, maxY, maxZ,
                totalArea,
                importance,
                visibleQuads
        );
    }

    private static byte guessDriverByHeight(
            GeoQuad[] quads,
            Matrix4f cubeMatrix,
            float visualScale,
            Vector3f[] bonePivots
    ) {
        Vector3f tmp = new Vector3f();
        float ySum = 0.0F;
        int count = 0;
        for (GeoQuad q : quads) {
            if (q == null || q.vertices() == null) {
                continue;
            }
            for (GeoVertex v : q.vertices()) {
                cubeMatrix.transformPosition(v.position().x(), v.position().y(), v.position().z(), tmp);
                ySum += tmp.y * visualScale;
                count++;
            }
        }
        float avgY = count > 0 ? (ySum / count) : bonePivots[BakedBoneObb.BONE_TORSO].y;
        if (avgY >= bonePivots[BakedBoneObb.BONE_HEAD].y * 0.94F) {
            return BakedBoneObb.BONE_HEAD;
        }
        if (avgY >= bonePivots[BakedBoneObb.BONE_TORSO].y * 0.92F) {
            return BakedBoneObb.BONE_TORSO;
        }
        return BakedBoneObb.BONE_PELVIS;
    }

    private static void transformVertex(
            Matrix4f cubeMatrix,
            GeoVertex vertex,
            float visualScale,
            Vector3f pivot,
            Vector3f out
    ) {
        Vector3f p = vertex.position();
        cubeMatrix.transformPosition(p.x(), p.y(), p.z(), out);
        out.mul(visualScale).sub(pivot);
    }

    private static Matrix4f applyCubeRotation(Matrix4f boneMatrix, GeoCube cube) {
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

    /**
     * 在真实贴图 {@link NativeImage} 中按面片 UV 区域均匀网格采样，输出 {@code [r, g, b, opaqueRatio]}。
     */
    private static void sampleQuadColor(@Nullable NativeImage image, GeoVertex[] qv, float[] outRgba) {
        if (image == null) {
            outRgba[0] = 0.85F;
            outRgba[1] = 0.86F;
            outRgba[2] = 0.90F;
            outRgba[3] = 1.0F;
            return;
        }

        int texW = image.getWidth();
        int texH = image.getHeight();
        if (texW <= 0 || texH <= 0) {
            outRgba[0] = 0.85F;
            outRgba[1] = 0.86F;
            outRgba[2] = 0.90F;
            outRgba[3] = 1.0F;
            return;
        }

        float minU = Math.min(Math.min(qv[0].texU(), qv[1].texU()), Math.min(qv[2].texU(), qv[3].texU()));
        float maxU = Math.max(Math.max(qv[0].texU(), qv[1].texU()), Math.max(qv[2].texU(), qv[3].texU()));
        float minV = Math.min(Math.min(qv[0].texV(), qv[1].texV()), Math.min(qv[2].texV(), qv[3].texV()));
        float maxV = Math.max(Math.max(qv[0].texV(), qv[1].texV()), Math.max(qv[2].texV(), qv[3].texV()));

        float rSum = 0.0F;
        float gSum = 0.0F;
        float bSum = 0.0F;
        float alphaWeightSum = 0.0F;
        int opaqueSamples = 0;
        int totalSamples = UV_SAMPLE_GRID * UV_SAMPLE_GRID;

        for (int gy = 0; gy < UV_SAMPLE_GRID; gy++) {
            float ty = (gy + 0.5F) / UV_SAMPLE_GRID;
            float v = Mth.lerp(ty, minV, maxV);
            int py = Mth.clamp((int) Math.floor(wrapUv(v) * texH), 0, texH - 1);
            for (int gx = 0; gx < UV_SAMPLE_GRID; gx++) {
                float tx = (gx + 0.5F) / UV_SAMPLE_GRID;
                float u = Mth.lerp(tx, minU, maxU);
                int px = Mth.clamp((int) Math.floor(wrapUv(u) * texW), 0, texW - 1);

                int abgr = image.getPixelRGBA(px, py);
                int a = (abgr >>> 24) & 0xFF;
                if (a < CUTOUT_ALPHA_THRESHOLD) {
                    continue;
                }
                opaqueSamples++;
                float w = a / 255.0F;
                rSum += (abgr & 0xFF) * (w / 255.0F);
                gSum += ((abgr >>> 8) & 0xFF) * (w / 255.0F);
                bSum += ((abgr >>> 16) & 0xFF) * (w / 255.0F);
                alphaWeightSum += w;
            }
        }

        if (opaqueSamples == 0 || alphaWeightSum <= 1.0E-5F) {
            outRgba[0] = 0.0F;
            outRgba[1] = 0.0F;
            outRgba[2] = 0.0F;
            outRgba[3] = 0.0F;
            return;
        }

        outRgba[0] = Mth.clamp(rSum / alphaWeightSum, 0.0F, 1.0F);
        outRgba[1] = Mth.clamp(gSum / alphaWeightSum, 0.0F, 1.0F);
        outRgba[2] = Mth.clamp(bSum / alphaWeightSum, 0.0F, 1.0F);
        outRgba[3] = opaqueSamples / (float) totalSamples;
    }

    private static float wrapUv(float coord) {
        if (!Float.isFinite(coord)) {
            return 0.0F;
        }
        if (coord >= 0.0F && coord <= 1.0F) {
            return coord;
        }
        float frac = coord - (float) Math.floor(coord);
        return Mth.clamp(frac, 0.0F, 0.99999F);
    }

    // ==================== LOD1 自动减面（UE Screen-Error / Importance） ====================

    private static GiantessModelLodSet.LodTexturedQuad[] buildLod1Quads(List<List<ExtractedCube>> cubesByBone) {
        List<ExtractedCube> candidates = new ArrayList<>();
        int totalCandidateQuads = 0;

        for (int boneId = 0; boneId < BakedBoneObb.BONE_COUNT; boneId++) {
            List<ExtractedCube> list = cubesByBone.get(boneId);
            for (ExtractedCube cube : list) {
                // 剔除中远距必然小于半个像素的微饰方块（纽扣/睫毛/微小钉扣），保留主干与全部衣发剪影
                if (cube.maxSide() < LOD1_MIN_CUBE_MAX_SIDE && cube.totalArea() < LOD1_MIN_CUBE_AREA) {
                    continue;
                }
                candidates.add(cube);
                totalCandidateQuads += cube.quads().size();
            }
        }

        // 若整体已在预算内，直接全量保留（保证内置精模 100% 原汁原味）
        List<ExtractedCube> selected;
        if (totalCandidateQuads <= LOD1_MAX_QUADS) {
            selected = candidates;
        } else {
            // 超高面数外置模型：按视觉重要性降序贪心填充预算，同时确保每根有方块的骨骼至少保留主干
            candidates.sort(Comparator.comparingDouble(ExtractedCube::importanceScore).reversed());
            selected = new ArrayList<>(candidates.size());
            boolean[] boneCovered = new boolean[BakedBoneObb.BONE_COUNT];
            int usedQuads = 0;

            // 第一轮：每根非空骨骼保底保留最重要的 2 个方块，避免四肢被大面积裙摆/头发挤光预算
            int[] boneKept = new int[BakedBoneObb.BONE_COUNT];
            List<ExtractedCube> overflow = new ArrayList<>(candidates.size());
            for (ExtractedCube cube : candidates) {
                int b = cube.boneId();
                if (boneKept[b] < 2) {
                    selected.add(cube);
                    boneKept[b]++;
                    boneCovered[b] = true;
                    usedQuads += cube.quads().size();
                } else {
                    overflow.add(cube);
                }
            }

            // 第二轮：按全局重要性填满剩余 LOD1 面片预算
            for (ExtractedCube cube : overflow) {
                int qCount = cube.quads().size();
                if (usedQuads + qCount > LOD1_MAX_QUADS && boneCovered[cube.boneId()]) {
                    continue;
                }
                selected.add(cube);
                usedQuads += qCount;
                if (usedQuads >= LOD1_MAX_QUADS) {
                    break;
                }
            }
        }

        // 按 boneId 排序以提升渲染时矩阵访问局部性
        selected.sort(Comparator.comparingInt(ExtractedCube::boneId));

        List<GiantessModelLodSet.LodTexturedQuad> out = new ArrayList<>(Math.min(totalCandidateQuads, LOD1_MAX_QUADS));
        for (ExtractedCube cube : selected) {
            byte b = cube.boneId();
            for (ExtractedQuad q : cube.quads()) {
                out.add(new GiantessModelLodSet.LodTexturedQuad(
                        b,
                        q.x0(), q.y0(), q.z0(), q.u0(), q.v0(),
                        q.x1(), q.y1(), q.z1(), q.u1(), q.v1(),
                        q.x2(), q.y2(), q.z2(), q.u2(), q.v2(),
                        q.x3(), q.y3(), q.z3(), q.u3(), q.v3(),
                        q.nx(), q.ny(), q.nz()
                ));
            }
        }
        return out.toArray(GiantessModelLodSet.LodTexturedQuad[]::new);
    }

    // ==================== LOD2 / LOD3 颜色感知体素聚类（Distant Horizons 思路） ====================

    private static List<ColorCluster> buildInitialClusters(List<ExtractedCube> rawCubes) {
        List<ColorCluster> clusters = new ArrayList<>(rawCubes.size());
        for (ExtractedCube cube : rawCubes) {
            if (cube.totalArea() < MIN_CLUSTER_AREA) {
                continue;
            }
            ColorCluster cluster = new ColorCluster(
                    cube.boneId(),
                    cube.minX(), cube.minY(), cube.minZ(),
                    cube.maxX(), cube.maxY(), cube.maxZ()
            );
            for (ExtractedQuad q : cube.quads()) {
                int faceIdx = dominantFaceIndex(q.nx(), q.ny(), q.nz());
                cluster.addFaceSample(faceIdx, q.r(), q.g(), q.b(), q.area());
            }
            cluster.recomputeAvgColor();
            clusters.add(cluster);
        }
        if (clusters.isEmpty() && !rawCubes.isEmpty()) {
            // 极端微型骨兜底：保留最大一块
            ExtractedCube best = rawCubes.stream()
                    .max(Comparator.comparingDouble(ExtractedCube::totalArea))
                    .orElse(rawCubes.get(0));
            ColorCluster cluster = new ColorCluster(
                    best.boneId(),
                    best.minX(), best.minY(), best.minZ(),
                    best.maxX(), best.maxY(), best.maxZ()
            );
            for (ExtractedQuad q : best.quads()) {
                cluster.addFaceSample(dominantFaceIndex(q.nx(), q.ny(), q.nz()), q.r(), q.g(), q.b(), q.area());
            }
            cluster.recomputeAvgColor();
            clusters.add(cluster);
        }
        return clusters;
    }

    private static List<ColorCluster> simplifyClusters(
            List<ColorCluster> input,
            int targetBudget,
            boolean allowSpatialPrecluster
    ) {
        List<ColorCluster> list = new ArrayList<>(input);

        // Pass 0（仅超大面数骨骼）：Distant Horizons 风格 O(N) 3D 空间+颜色体素网格预合并
        if (allowSpatialPrecluster && list.size() > PRECLUSTER_TRIGGER_COUNT) {
            list = preclusterSpatialColorGrid(list, PRECLUSTER_CELL_SIZE);
        }
        if (list.size() > PRECLUSTER_TRIGGER_COUNT) {
            list = preclusterSpatialColorGrid(list, PRECLUSTER_CELL_SIZE * 1.85F);
        }

        // Pass 1：严格同色贴邻合并（高保真、零混色）
        greedyMerge(list, targetBudget, 0.045F, 0.22F, 0.22F);

        // Pass 2：温和邻近色合并（允许光影微差相邻区块合并，保持衣/发/肤边界清晰）
        greedyMerge(list, targetBudget, 0.11F, 0.38F, 0.36F);

        // Pass 3：预算硬收敛（若仍超出目标盒数，按综合空间+色差最小代价继续收敛至精确预算）
        if (list.size() > targetBudget) {
            greedyMergeUnbounded(list, targetBudget);
        }

        return list;
    }

    private static List<ColorCluster> preclusterSpatialColorGrid(List<ColorCluster> list, float cellSize) {
        Map<Long, ColorCluster> buckets = new LinkedHashMap<>(list.size());
        float invCell = 1.0F / cellSize;
        for (ColorCluster c : list) {
            float cx = 0.5F * (c.minX + c.maxX);
            float cy = 0.5F * (c.minY + c.maxY);
            float cz = 0.5F * (c.minZ + c.maxZ);
            int ix = Mth.clamp(Mth.floor(cx * invCell) + 512, 0, 1023);
            int iy = Mth.clamp(Mth.floor(cy * invCell) + 512, 0, 1023);
            int iz = Mth.clamp(Mth.floor(cz * invCell) + 512, 0, 1023);
            int cr = Mth.clamp((int) (c.avgR * 4.0F), 0, 3);
            int cg = Mth.clamp((int) (c.avgG * 4.0F), 0, 3);
            int cb = Mth.clamp((int) (c.avgB * 4.0F), 0, 3);
            long key = ((long) ix << 40) | ((long) iy << 30) | ((long) iz << 20)
                    | ((long) cr << 4) | ((long) cg << 2) | (long) cb;

            ColorCluster existing = buckets.get(key);
            if (existing == null) {
                buckets.put(key, c);
            } else {
                existing.absorb(c);
            }
        }
        return new ArrayList<>(buckets.values());
    }

    private static void greedyMerge(
            List<ColorCluster> list,
            int targetBudget,
            float maxGap,
            float maxColorDist,
            float maxWaste
    ) {
        while (list.size() > targetBudget) {
            int bestI = -1;
            int bestJ = -1;
            float bestCost = Float.POSITIVE_INFINITY;

            int n = list.size();
            for (int i = 0; i < n; i++) {
                ColorCluster a = list.get(i);
                for (int j = i + 1; j < n; j++) {
                    ColorCluster b = list.get(j);
                    float gap = aabbGap(a, b);
                    if (gap > maxGap) {
                        continue;
                    }
                    float colorDist = colorDistance(a, b);
                    if (colorDist > maxColorDist) {
                        continue;
                    }
                    float waste = mergedVolumeWaste(a, b);
                    if (waste > maxWaste) {
                        continue;
                    }
                    float cost = gap * 6.0F + colorDist * 3.8F + waste * 2.2F;
                    if (cost < bestCost) {
                        bestCost = cost;
                        bestI = i;
                        bestJ = j;
                    }
                }
            }

            if (bestI < 0) {
                break;
            }
            list.get(bestI).absorb(list.get(bestJ));
            list.remove(bestJ);
        }
    }

    private static void greedyMergeUnbounded(List<ColorCluster> list, int targetBudget) {
        while (list.size() > targetBudget && list.size() >= 2) {
            int bestI = 0;
            int bestJ = 1;
            float bestCost = Float.POSITIVE_INFINITY;

            int n = list.size();
            for (int i = 0; i < n; i++) {
                ColorCluster a = list.get(i);
                for (int j = i + 1; j < n; j++) {
                    ColorCluster b = list.get(j);
                    float gap = aabbGap(a, b);
                    float colorDist = colorDistance(a, b);
                    float waste = mergedVolumeWaste(a, b);
                    // 强惩罚把差异显著的异色大块（如红衣与白发）合并在一起，优先合并空间邻近且同色的块
                    float sizeWeight = Math.min(a.totalArea, b.totalArea);
                    float cost = (gap * 7.5F + colorDist * 4.5F + waste * 2.0F) * (0.4F + sizeWeight * 4.0F);
                    if (cost < bestCost) {
                        bestCost = cost;
                        bestI = i;
                        bestJ = j;
                    }
                }
            }
            list.get(bestI).absorb(list.get(bestJ));
            list.remove(bestJ);
        }
    }

    private static float aabbGap(ColorCluster a, ColorCluster b) {
        float dx = Math.max(0.0F, Math.max(a.minX - b.maxX, b.minX - a.maxX));
        float dy = Math.max(0.0F, Math.max(a.minY - b.maxY, b.minY - a.maxY));
        float dz = Math.max(0.0F, Math.max(a.minZ - b.maxZ, b.minZ - a.maxZ));
        return Mth.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static float colorDistance(ColorCluster a, ColorCluster b) {
        float dr = a.avgR - b.avgR;
        float dg = a.avgG - b.avgG;
        float db = a.avgB - b.avgB;
        return Mth.sqrt(dr * dr + dg * dg + db * db);
    }

    private static float mergedVolumeWaste(ColorCluster a, ColorCluster b) {
        float mVol = boxVolume(
                Math.min(a.minX, b.minX), Math.min(a.minY, b.minY), Math.min(a.minZ, b.minZ),
                Math.max(a.maxX, b.maxX), Math.max(a.maxY, b.maxY), Math.max(a.maxZ, b.maxZ)
        );
        if (mVol <= 1.0E-7F) {
            return 0.0F;
        }
        float solid = Math.min(mVol, a.solidVolume + b.solidVolume);
        return Mth.clamp((mVol - solid) / mVol, 0.0F, 1.0F);
    }

    private static float boxVolume(float x0, float y0, float z0, float x1, float y1, float z1) {
        float dx = Math.max(0.008F, x1 - x0);
        float dy = Math.max(0.008F, y1 - y0);
        float dz = Math.max(0.008F, z1 - z0);
        return dx * dy * dz;
    }

    private static int dominantFaceIndex(float nx, float ny, float nz) {
        float ax = Math.abs(nx);
        float ay = Math.abs(ny);
        float az = Math.abs(nz);
        if (az >= ax && az >= ay) {
            return nz >= 0.0F ? GiantessModelLodSet.LodColorBox.FACE_POS_Z : GiantessModelLodSet.LodColorBox.FACE_NEG_Z;
        }
        if (ax >= ay) {
            return nx >= 0.0F ? GiantessModelLodSet.LodColorBox.FACE_POS_X : GiantessModelLodSet.LodColorBox.FACE_NEG_X;
        }
        return ny >= 0.0F ? GiantessModelLodSet.LodColorBox.FACE_POS_Y : GiantessModelLodSet.LodColorBox.FACE_NEG_Y;
    }
}
