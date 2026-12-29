package work.wstudio.gtsandbox.entity;

import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;

/**
 * 超巨型破云泰坦（scale ∈ (80, 500]，身高 160 ～ 1000 格）通用地形快速采样与统一物理尺度工具类。
 * <p>
 * 仅依赖服务端与通用 Minecraft API（零客户端类引用），解决两大核心痛点：
 * <ol>
 *   <li>通过区块原生 {@link Heightmap.Types#MOTION_BLOCKING_NO_LEAVES} 实现 O(1) 地表采样，
 *       且严格跳过未加载区块（绝不触发同步区块加载卡死 TPS）；</li>
 *   <li>集中定义 1.5x ～ 500x 的统一尺度公式（粗网格步长、OBB 粗筛半径、渲染裁剪盒、
 *       地平线视距、脚步可闻半径、平滑次线性步速与跨阶高度），消除魔数散落。</li>
 * </ol>
 */
public final class ColossalTerrainSampler {

    /** 破云泰坦体型上限（500x ≈ 1000 格高） */
    public static final float MAX_COLOSSAL_SCALE = 500.0F;
    /** 启用 O(1) 高度表快速地形采样的体型阈值 */
    public static final float FAST_SAMPLER_THRESHOLD_SCALE = 80.0F;
    /** 泰坦级（超百倍）判定阈值 */
    public static final float COLOSSAL_THRESHOLD_SCALE = 100.0F;

    /** 常规体型地平线剪影最大渲染距离（格） */
    private static final double BASE_HORIZON_RENDER_DIST = 2400.0D;
    /** 500x 破云泰坦地平线剪影最大渲染距离（格，6 公里） */
    private static final double MAX_HORIZON_RENDER_DIST = 6000.0D;

    /** 50x 基准步行速度（格/tick），用于保证 50x 以上平滑次线性连续过渡 */
    private static final double WALK_SPEED_AT_50X = 0.095D * Math.pow(50.0D, 0.60D);
    /** 步行速度安全上限（格/tick），避免超大体型高速瞬移鬼畜 */
    private static final double MAX_WALK_SPEED = 3.20D;

    /** 9 点稀疏宏观采样偏移方向（中心 + 十字 + 对角） */
    private static final double[][] SPARSE_RING_OFFSETS = {
            { 0.0D,  0.0D},
            { 1.0D,  0.0D}, {-1.0D,  0.0D}, { 0.0D,  1.0D}, { 0.0D, -1.0D},
            { 0.7071D,  0.7071D}, { 0.7071D, -0.7071D},
            {-0.7071D,  0.7071D}, {-0.7071D, -0.7071D}
    };

    /**
     * 超大体型 9 点稀疏宏观落脚面评估结果。
     *
     * @param blocked             是否被陡崖或大面积未加载空域阻挡
     * @param groundY             有效可通行采样点的 78% 分位高程（防止小坑洞拖垮泰坦）
     * @param minY                已加载采样点最低地表高度
     * @param maxY                已加载采样点最高地表高度
     * @param maxSlopeRatio       相对于中心点的最大坡度比 |ΔY| / probeRadius
     * @param unloadedCount       跳过的未加载采样点数量
     * @param hasRealGround       是否至少命中一个已加载有效区块
     * @param recommendedCellSize 当前体型推荐的宏观粗网格 A* 单元边长（格）
     */
    public record MacroFootprint(
            boolean blocked,
            double groundY,
            double minY,
            double maxY,
            double maxSlopeRatio,
            int unloadedCount,
            boolean hasRealGround,
            int recommendedCellSize
    ) {
    }

    private ColossalTerrainSampler() {
    }

    /**
     * 判断体型是否已进入超百倍破云泰坦级（scale > 100x）。
     */
    public static boolean isColossal(float scale) {
        return scale > COLOSSAL_THRESHOLD_SCALE;
    }

    /**
     * 判断当前体型是否应切换至 O(1) Heightmap 快速地形采样路径（scale > 80x）。
     */
    public static boolean shouldUseFastTerrainSampler(float scale) {
        return scale > FAST_SAMPLER_THRESHOLD_SCALE;
    }

    /**
     * 判断指定世界 XZ 坐标所在区块是否已在内存中加载（不会触发同步加载）。
     */
    public static boolean isChunkLoadedAt(Level level, double x, double z) {
        if (level == null) {
            return false;
        }
        return isBlockChunkLoaded(level, Mth.floor(x), Mth.floor(z));
    }

    /**
     * 判断指定整数方块 XZ 坐标所在区块是否已在内存中加载（零同步加载）。
     */
    public static boolean isBlockChunkLoaded(Level level, int blockX, int blockZ) {
        if (level == null) {
            return false;
        }
        int chunkX = SectionPos.blockToSectionCoord(blockX);
        int chunkZ = SectionPos.blockToSectionCoord(blockZ);
        return level.getChunkSource().getChunkNow(chunkX, chunkZ) != null;
    }

    /**
     * 基于 MC 原生 {@link Heightmap.Types#MOTION_BLOCKING_NO_LEAVES} 的 O(1) 高度表快速采样器。
     * <p>
     * 边界保证：
     * <ul>
     *   <li>仅读取已加载区块（{@code getChunkNow}），未加载时直接返回 {@code fallbackY}，杜绝同步加载卡顿；</li>
     *   <li>{@code MOTION_BLOCKING_NO_LEAVES} 会包含水面与流体顶面（对 500x 泰坦海面涉水同样适用），
     *       返回值已换算为可站立顶面高度（blockY + 1.0）。</li>
     * </ul>
     */
    public static double sampleFastGroundY(Level level, double x, double z, double fallbackY) {
        if (level == null) {
            return fallbackY;
        }
        int blockX = Mth.floor(x);
        int blockZ = Mth.floor(z);
        int chunkX = SectionPos.blockToSectionCoord(blockX);
        int chunkZ = SectionPos.blockToSectionCoord(blockZ);
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return fallbackY;
        }
        int localX = blockX & 15;
        int localZ = blockZ & 15;
        int topBlockY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ);
        if (topBlockY < level.getMinBuildHeight()) {
            return fallbackY;
        }
        return topBlockY + 1.0D;
    }

    /**
     * 计算与体型匹配的宏观粗网格 A* 单元边长（格）：
     * <ul>
     *   <li>1.5x ～ 60x：沿用既有 2 ～ 12 格细腻粒度；</li>
     *   <li>100x：16 格；</li>
     *   <li>300x：40 格；</li>
     *   <li>500x：64 格（保证单次远程寻路 A* 扩展节点恒定在几十个以内）。</li>
     * </ul>
     */
    public static int computeAdaptiveCellSize(float scale) {
        float clamped = Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE);
        if (clamped <= 60.0F) {
            return Mth.clamp(Math.round(clamped * 0.26F), 2, 12);
        }
        if (clamped <= COLOSSAL_THRESHOLD_SCALE) {
            float t = (clamped - 60.0F) / 40.0F;
            return Math.round(Mth.lerp(t, 12.0F, 16.0F));
        }
        float t = (clamped - COLOSSAL_THRESHOLD_SCALE) / (MAX_COLOSSAL_SCALE - COLOSSAL_THRESHOLD_SCALE);
        return Mth.clamp(Math.round(Mth.lerp(t, 16.0F, 64.0F)), 16, 64);
    }

    /**
     * 无方向版的 9 点稀疏宏观落脚面采样便捷入口。
     */
    public static MacroFootprint sampleMacroFootprint(
            Level level,
            double centerX,
            double centerZ,
            double refY,
            float scale
    ) {
        return sampleMacroFootprint(level, centerX, centerZ, refY, scale, 0.0D, 0.0D);
    }

    /**
     * 面向超大体型（尤其是 150x ～ 500x）的 9 点稀疏宏观坡度与障碍评估：
     * 全程仅执行 9 次 O(1) Heightmap 查询，彻底取代逐格垂直方块遍历。
     */
    public static MacroFootprint sampleMacroFootprint(
            Level level,
            double centerX,
            double centerZ,
            double refY,
            float scale,
            double moveDirX,
            double moveDirZ
    ) {
        int cellSize = computeAdaptiveCellSize(scale);
        if (level == null) {
            return new MacroFootprint(true, refY, refY, refY, 0.0D, SPARSE_RING_OFFSETS.length, false, cellSize);
        }

        double probeRadius = Mth.clamp(scale * 0.16D, 0.8D, 80.0D);
        double maxClimb = getMaxClimbForScale(scale);
        double dirLen = Math.hypot(moveDirX, moveDirZ);
        double normX = dirLen > 1.0E-4D ? moveDirX / dirLen : 0.0D;
        double normZ = dirLen > 1.0E-4D ? moveDirZ / dirLen : 0.0D;

        double[] validHeights = new double[SPARSE_RING_OFFSETS.length];
        int validCount = 0;
        int loadedCount = 0;
        int unloadedCount = 0;
        int forwardBlockedCount = 0;
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;

        // 1. 先采样中心高度作为坡度参考基准
        double centerSample = sampleLoadedColumnOrNaN(level, centerX, centerZ);
        double slopeRefY = Double.isNaN(centerSample) ? refY : centerSample;

        // 2. 稀疏 9 点遍历（仅在已加载区块上做 O(1) 高度读取）
        for (double[] offset : SPARSE_RING_OFFSETS) {
            double offX = offset[0] * probeRadius;
            double offZ = offset[1] * probeRadius;
            double sampleY = (offset[0] == 0.0D && offset[1] == 0.0D)
                    ? centerSample
                    : sampleLoadedColumnOrNaN(level, centerX + offX, centerZ + offZ);

            if (Double.isNaN(sampleY)) {
                unloadedCount++;
                continue;
            }
            loadedCount++;
            if (sampleY < minY) {
                minY = sampleY;
            }
            if (sampleY > maxY) {
                maxY = sampleY;
            }

            if ((sampleY - refY) > maxClimb) {
                double dot = dirLen > 1.0E-4D ? (offX * normX + offZ * normZ) : 1.0D;
                if (dot >= -probeRadius * 0.20D) {
                    forwardBlockedCount++;
                }
            } else {
                validHeights[validCount++] = sampleY;
            }
        }

        boolean hasRealGround = loadedCount > 0;
        if (!hasRealGround) {
            return new MacroFootprint(true, refY, refY, refY, 0.0D, unloadedCount, false, cellSize);
        }

        double groundY;
        if (validCount > 0) {
            Arrays.sort(validHeights, 0, validCount);
            int pickIdx = Mth.clamp((int) Math.floor((validCount - 1) * 0.78D), 0, validCount - 1);
            groundY = validHeights[pickIdx];
        } else {
            groundY = maxY;
        }

        double maxRise = Math.max(Math.abs(maxY - slopeRefY), Math.abs(slopeRefY - minY));
        double maxSlopeRatio = maxRise / Math.max(1.0D, probeRadius);
        boolean blocked = forwardBlockedCount >= 2 || validCount == 0;

        return new MacroFootprint(
                blocked,
                groundY,
                minY,
                maxY,
                maxSlopeRatio,
                unloadedCount,
                true,
                cellSize
        );
    }

    private static double sampleLoadedColumnOrNaN(Level level, double x, double z) {
        int blockX = Mth.floor(x);
        int blockZ = Mth.floor(z);
        int chunkX = SectionPos.blockToSectionCoord(blockX);
        int chunkZ = SectionPos.blockToSectionCoord(blockZ);
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return Double.NaN;
        }
        int topBlockY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockX & 15, blockZ & 15);
        if (topBlockY < level.getMinBuildHeight()) {
            return Double.NaN;
        }
        return topBlockY + 1.0D;
    }

    // ==================== 统一物理、视听与渲染尺度计算器 ====================

    /**
     * 动态计算 OBB 碰撞/射线粗筛外扩半径（格）：
     * 覆盖 500x 泰坦站立、前倾抓取及躺卧时的完整 1000 格身躯与手臂，同时避免扫描无意义的超大空域。
     */
    public static double getObbSearchRadius(float scale) {
        float clamped = Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE);
        return Mth.clamp(clamped * 1.45D + 16.0D, 80.0D, 760.0D);
    }

    /**
     * 返回实体视锥裁剪盒 XZ 半宽（格）：500x 下返回 800 格，完整覆盖张臂与卧姿。
     */
    public static double getCullingRadiusXZ(float scale) {
        return Math.max(4.0D, Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE) * 1.6D);
    }

    /**
     * 返回实体视锥裁剪盒向上高度（格）：500x 下返回 1300 格（覆盖头顶 Y + 1150 以上余量），
     * 确保仰头看云端上的脸庞绝不闪退消失。
     */
    public static double getCullingHeightY(float scale) {
        return Math.max(6.0D, Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE) * 2.6D);
    }

    /**
     * 返回实体最大可跨步高差（格）：
     * 1.5x ～ 52x 保持原设定，超百倍泰坦按体型平滑放宽（500x 可轻松迈过 160 格以内山丘）。
     */
    public static double getMaxClimbForScale(float scale) {
        float clamped = Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE);
        if (clamped <= 52.0F) {
            return Mth.clamp(clamped * 0.46D, 2.0D, 24.0D);
        }
        return Mth.clamp(clamped * 0.36D, 24.0D, 180.0D);
    }

    /**
     * 返回超远距地平线剪影最大渲染距离（格）：
     * <ul>
     *   <li>100x 及以下按真实体型平滑缩放（1.5x≈196 格、10x≈400 格、50x≈1360 格、100x=2400 格），
     *       避免小体型在两公里外缩成一个孤立小点；</li>
     *   <li>100x ～ 500x 平滑扩展至 6000 格（6 公里破云天际线）。</li>
     * </ul>
     */
    public static double getHorizonMaxRenderDist(float scale) {
        if (scale <= COLOSSAL_THRESHOLD_SCALE) {
            return Mth.clamp(scale * 24.0D + 160.0D, 180.0D, BASE_HORIZON_RENDER_DIST);
        }
        float t = Mth.clamp(
                (scale - COLOSSAL_THRESHOLD_SCALE) / (MAX_COLOSSAL_SCALE - COLOSSAL_THRESHOLD_SCALE),
                0.0F,
                1.0F
        );
        return Mth.lerp(t, BASE_HORIZON_RENDER_DIST, MAX_HORIZON_RENDER_DIST);
    }

    /**
     * 返回默认音量倍率（1.0x）下的脚步声有效传播半径（格）：
     * 100x 及以下保持线性（10x=84，50x=324，100x=624），超百倍转为平方根次线性衰减（500x≈1584 格），
     * 兼顾数公里震撼听觉体验与远方玩家防吵保护。
     */
    public static float getFootstepAudibleRange(float scale) {
        float clamped = Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE);
        if (clamped <= COLOSSAL_THRESHOLD_SCALE) {
            return 24.0F + clamped * 6.0F;
        }
        double colossalBonus = Math.sqrt(clamped - COLOSSAL_THRESHOLD_SCALE) * 48.0D;
        return Mth.clamp((float) (624.0D + colossalBonus), 624.0F, 2048.0F);
    }

    /**
     * 返回平滑次线性基准步行速度（格/tick）：
     * <ul>
     *   <li>1.5x ～ 50x：沿用既有 {@code 0.095 * scale^0.60} 曲线；</li>
     *   <li>50x ～ 500x：平滑切换平方根次线性增长（100x≈1.47，200x≈1.83，500x≈2.44 格/tick），
     *       搭配超长步幅呈现厚重慢动作压迫感，避免高速鬼畜瞬移。</li>
     * </ul>
     */
    public static double getMaxSpeedForScale(float scale) {
        float clamped = Mth.clamp(scale, 1.5F, MAX_COLOSSAL_SCALE);
        if (clamped <= 50.0F) {
            return Mth.clamp(0.095D * Math.pow(clamped, 0.60D), 0.11D, WALK_SPEED_AT_50X);
        }
        double colossalSpeed = WALK_SPEED_AT_50X + Math.sqrt(clamped - 50.0D) * 0.068D;
        return Mth.clamp(colossalSpeed, WALK_SPEED_AT_50X, MAX_WALK_SPEED);
    }
}
