package work.wstudio.gtsandbox.client.horizon;

import net.minecraft.resources.ResourceLocation;
import org.joml.Vector3f;

import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

/**
 * 单个模型的自动烘焙多级 LOD 资产集（仿虚幻引擎 Auto-LOD + Distant Horizons 体素聚类层级）：
 * <ul>
 *   <li><b>LOD1（中远距高保真精简蒙皮网格）</b>：保留原模型真实贴图、UV、法线与剪影主干方块，剔除亚像素微饰与全透明废面；</li>
 *   <li><b>LOD2（远距色块聚类骨骼代理）</b>：逐骨颜色感知空间聚类盒（约 40～80 盒），六面烘焙真实贴图面积加权均色，消除远距 UV 闪烁；</li>
 *   <li><b>LOD3（超远距地平线低面代理）</b>：二次粗粒度聚类盒（约 12～22 盒），在数公里外仍保留真实角色配色与动态剪影。</li>
 * </ul>
 */
public final class GiantessModelLodSet {

    /**
     * LOD1 单个带真实贴图 UV 与法线的驱动骨局部四边形（坐标已归一化至 1.0 scale = 2.0 格高，相对所属驱动骨枢轴）。
     */
    public record LodTexturedQuad(
            byte boneId,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float nx, float ny, float nz
    ) {
    }

    /**
     * LOD2 / LOD3 单个六面真实贴图均色烘焙的驱动骨局部体积盒（相对所属驱动骨枢轴）。
     * 六面颜色顺序：0=+Z(后), 1=-Z(前), 2=+X(右), 3=-X(左), 4=+Y(顶), 5=-Y(底)。
     */
    public record LodColorBox(
            byte boneId,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ,
            float[] faceR,
            float[] faceG,
            float[] faceB
    ) {
        public static final int FACE_POS_Z = 0;
        public static final int FACE_NEG_Z = 1;
        public static final int FACE_POS_X = 2;
        public static final int FACE_NEG_X = 3;
        public static final int FACE_POS_Y = 4;
        public static final int FACE_NEG_Y = 5;
        public static final int FACE_COUNT = 6;
    }

    private final String modelId;
    private final ResourceLocation textureResource;
    private final ModelAlignmentMetrics alignment;
    private final GiantessRigProportions proportions;
    private final Vector3f[] bonePivots;
    private final boolean hasLeftArmLower;
    private final boolean hasRightArmLower;
    private final boolean hasLeftLegLower;
    private final boolean hasRightLegLower;
    private final boolean hasLeftFoot;
    private final boolean hasRightFoot;
    private final LodTexturedQuad[] lod1Quads;
    private final LodColorBox[] lod2Boxes;
    private final LodColorBox[] lod3Boxes;
    private final int sourceCubeCount;
    private final int sourceQuadCount;

    public GiantessModelLodSet(
            String modelId,
            ResourceLocation textureResource,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions,
            Vector3f[] bonePivots,
            boolean hasLeftArmLower,
            boolean hasRightArmLower,
            boolean hasLeftLegLower,
            boolean hasRightLegLower,
            boolean hasLeftFoot,
            boolean hasRightFoot,
            LodTexturedQuad[] lod1Quads,
            LodColorBox[] lod2Boxes,
            LodColorBox[] lod3Boxes,
            int sourceCubeCount,
            int sourceQuadCount
    ) {
        this.modelId = modelId;
        this.textureResource = textureResource;
        this.alignment = alignment;
        this.proportions = proportions;
        this.bonePivots = bonePivots;
        this.hasLeftArmLower = hasLeftArmLower;
        this.hasRightArmLower = hasRightArmLower;
        this.hasLeftLegLower = hasLeftLegLower;
        this.hasRightLegLower = hasRightLegLower;
        this.hasLeftFoot = hasLeftFoot;
        this.hasRightFoot = hasRightFoot;
        this.lod1Quads = lod1Quads;
        this.lod2Boxes = lod2Boxes;
        this.lod3Boxes = lod3Boxes;
        this.sourceCubeCount = sourceCubeCount;
        this.sourceQuadCount = sourceQuadCount;
    }

    public String modelId() {
        return this.modelId;
    }

    public ResourceLocation textureResource() {
        return this.textureResource;
    }

    public ModelAlignmentMetrics alignment() {
        return this.alignment;
    }

    public GiantessRigProportions proportions() {
        return this.proportions;
    }

    public Vector3f[] bonePivots() {
        return this.bonePivots;
    }

    public boolean hasLeftArmLower() {
        return this.hasLeftArmLower;
    }

    public boolean hasRightArmLower() {
        return this.hasRightArmLower;
    }

    public boolean hasLeftLegLower() {
        return this.hasLeftLegLower;
    }

    public boolean hasRightLegLower() {
        return this.hasRightLegLower;
    }

    public boolean hasLeftFoot() {
        return this.hasLeftFoot;
    }

    public boolean hasRightFoot() {
        return this.hasRightFoot;
    }

    public LodTexturedQuad[] lod1Quads() {
        return this.lod1Quads;
    }

    public LodColorBox[] lod2Boxes() {
        return this.lod2Boxes;
    }

    public LodColorBox[] lod3Boxes() {
        return this.lod3Boxes;
    }

    public int sourceCubeCount() {
        return this.sourceCubeCount;
    }

    public int sourceQuadCount() {
        return this.sourceQuadCount;
    }

    public boolean isValid() {
        return this.lod1Quads.length > 0 || this.lod2Boxes.length > 0 || this.lod3Boxes.length > 0;
    }

    public String summary() {
        return String.format(
                "src=%d cubes/%d quads -> LOD1=%d quads, LOD2=%d boxes, LOD3=%d boxes",
                this.sourceCubeCount, this.sourceQuadCount,
                this.lod1Quads.length, this.lod2Boxes.length, this.lod3Boxes.length
        );
    }
}
