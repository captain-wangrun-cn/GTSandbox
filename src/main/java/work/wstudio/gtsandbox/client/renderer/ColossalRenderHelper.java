package work.wstudio.gtsandbox.client.renderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

import java.lang.ref.WeakReference;

/**
 * 客户端超巨型破云泰坦渲染辅助器（仅客户端加载）：
 * <ol>
 *   <li>低成本缓存当前客户端已加载巨大娘的最大体型（最多每游戏 tick 或 50ms 刷新一次）；</li>
 *   <li>平滑计算防切头动态远裁面距离 {@link #computeDesiredDepthFar(float)}，上限锁死 5200 格以兼顾 24-bit 深度缓冲精度；</li>
 *   <li>为头顶高于世界建筑上限（Y=320）的破云泰坦提供高空自然日光/月光保底光照，避免云端脸庞黑成一团。</li>
 * </ol>
 */
@OnlyIn(Dist.CLIENT)
public final class ColossalRenderHelper {

    /** 触发动态远裁面扩展的巨大娘体型阈值 */
    public static final float DEPTH_FAR_SCALE_THRESHOLD = 60.0F;
    /** 远裁面硬上限（格），防止拉到十万级造成严重 24-bit 近景 Z-fighting */
    public static final float MAX_DEPTH_FAR = 5200.0F;
    /** 每单位体型所需的最小远裁面余量系数 */
    private static final float DEPTH_FAR_SCALE_FACTOR = 7.5F;
    /** 额外安全远裁面缓冲（格） */
    private static final float DEPTH_FAR_MARGIN = 256.0F;
    /** 24-bit 深度缓冲安全 far/near 比值上限（near=0.05 时约对应 far=5200~6000） */
    private static final double SAFE_FAR_NEAR_RATIO_24BIT = 120000.0D;

    /** 缓存 TTL（50ms），避免单帧内多次调用 getDepthFar 重复遍历实体表 */
    private static final long CACHE_TTL_NS = 50_000_000L;
    /** 远裁面扩张平滑速率（1/s，扩张快防闪切） */
    private static final double EXPAND_RATE_PER_SEC = 12.0D;
    /** 远裁面回落平滑速率（1/s，回落稳防突变） */
    private static final double SHRINK_RATE_PER_SEC = 3.5D;
    /** 建筑上限安全内缩（格），提前覆盖接近云层的泰坦上半身 */
    private static final double SKY_LIGHT_HEIGHT_MARGIN = 16.0D;
    /** 完整露天光照等级（MC 光照图会自动按昼夜曲线把 15 映射为正午阳光或深夜月光） */
    private static final int FULL_OPEN_SKY_LIGHT = 15;
    /** 无天空光维度（下界/末地）高空全黑时的柔和兜底方块光 */
    private static final int FALLBACK_NO_SKY_BLOCK_LIGHT = 6;

    private static WeakReference<ClientLevel> cachedLevelRef = new WeakReference<>(null);
    private static long lastSampledGameTime = Long.MIN_VALUE;
    private static long lastSampleNs = 0L;
    private static float cachedMaxLoadedScale = 0.0F;

    private static float smoothedDepthFar = 0.0F;
    private static long lastSmoothNs = 0L;

    private ColossalRenderHelper() {
    }

    /**
     * 获取当前客户端视野可渲染范围内已加载巨大娘的最大体型（无则 0.0F）。
     */
    public static float getCachedMaxLoadedScale() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            resetCache();
            return 0.0F;
        }

        long nowNs = System.nanoTime();
        long gameTime = level.getGameTime();
        ClientLevel prevLevel = cachedLevelRef.get();
        if (prevLevel == level
                && gameTime == lastSampledGameTime
                && (nowNs - lastSampleNs) >= 0L
                && (nowNs - lastSampleNs) < CACHE_TTL_NS) {
            return cachedMaxLoadedScale;
        }

        Entity cameraEntity = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        float maxScale = 0.0F;

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            float scale = giantess.getGiantessScale();
            if (scale <= DEPTH_FAR_SCALE_THRESHOLD || scale <= maxScale) {
                continue;
            }
            if (cameraEntity != null) {
                double distSq = giantess.distanceToSqr(cameraEntity);
                if (!giantess.shouldRenderAtSqrDistance(distSq)) {
                    continue;
                }
            }
            maxScale = scale;
        }

        cachedLevelRef = new WeakReference<>(level);
        lastSampledGameTime = gameTime;
        lastSampleNs = nowNs;
        cachedMaxLoadedScale = maxScale;
        return maxScale;
    }

    /**
     * 计算防切头的平滑动态远裁面距离（供 {@code GameRendererColossalMixin} 调用）：
     * <ul>
     *   <li>若客户端存在 {@code scale > 60.0F} 的已加载巨大娘，目标远裁面平滑拉大至
     *       {@code min(5200, max(vanillaDepthFar, maxScale * 7.5 + 256))}；</li>
     *   <li>绝不返回小于原版 {@code vanillaDepthFar} 的数值，避免误裁原版渲染距离。</li>
     * </ul>
     */
    public static float computeDesiredDepthFar(float vanillaDepthFar) {
        if (!Float.isFinite(vanillaDepthFar) || vanillaDepthFar <= 0.0F) {
            return vanillaDepthFar;
        }

        float maxScale = getCachedMaxLoadedScale();
        float targetDepthFar = vanillaDepthFar;
        if (maxScale > DEPTH_FAR_SCALE_THRESHOLD) {
            float colossalDepthFar = maxScale * DEPTH_FAR_SCALE_FACTOR + DEPTH_FAR_MARGIN;
            targetDepthFar = Math.min(MAX_DEPTH_FAR, Math.max(vanillaDepthFar, colossalDepthFar));
        }

        long nowNs = System.nanoTime();
        if (smoothedDepthFar <= 0.0F || !Float.isFinite(smoothedDepthFar) || lastSmoothNs == 0L) {
            smoothedDepthFar = targetDepthFar;
            lastSmoothNs = nowNs;
            return targetDepthFar;
        }

        // 若当前尚未扩展且无需扩展，直接零误差返回原版值
        if (targetDepthFar == vanillaDepthFar && smoothedDepthFar <= vanillaDepthFar + 0.5F) {
            smoothedDepthFar = vanillaDepthFar;
            lastSmoothNs = nowNs;
            return vanillaDepthFar;
        }

        double dtSec = Mth.clamp((nowNs - lastSmoothNs) * 1.0E-9D, 0.0D, 0.1D);
        lastSmoothNs = nowNs;

        if (smoothedDepthFar < vanillaDepthFar) {
            smoothedDepthFar = vanillaDepthFar;
        }

        double rate = targetDepthFar > smoothedDepthFar ? EXPAND_RATE_PER_SEC : SHRINK_RATE_PER_SEC;
        float alpha = dtSec > 0.0D ? (float) (1.0D - Math.exp(-dtSec * rate)) : 0.0F;
        smoothedDepthFar = Mth.lerp(alpha, smoothedDepthFar, targetDepthFar);
        if (Math.abs(targetDepthFar - smoothedDepthFar) <= 1.0F) {
            smoothedDepthFar = targetDepthFar;
        }

        return Math.max(vanillaDepthFar, Math.min(MAX_DEPTH_FAR, smoothedDepthFar));
    }

    /**
     * 评估给定近/远裁面组合在 24-bit 深度缓冲下是否仍保持可接受的近景精度（避免严重 Z-fighting）。
     */
    public static boolean isDepthRangeSafe24Bit(float nearPlane, float farPlane) {
        if (nearPlane <= 0.0F || farPlane <= nearPlane) {
            return false;
        }
        return ((double) farPlane / (double) nearPlane) <= SAFE_FAR_NEAR_RATIO_24BIT;
    }

    /**
     * 为破云泰坦计算高空安全光照值（防止头顶超出 Y=320 建筑上限后采样异常变黑）：
     * <ul>
     *   <li>在拥有天空光的维度中，高于建筑上限的区域无任何遮挡方块，保底赋予天空光 15
     *       （Minecraft 光照图仍会严格按昼夜更替渲染日光、黄昏与月光）；</li>
     *   <li>在无天空光维度（下界/末地）仅当采样结果完全为 0 时补充柔和方块光兜底。</li>
     * </ul>
     */
    public static int computeColossalPackedLight(GiantessDummyEntity entity, int sampledPackedLight) {
        if (entity == null) {
            return sampledPackedLight;
        }
        float scale = entity.getGiantessScale();
        double headY = entity.getY() + scale * 2.0D;
        return computeColossalPackedLight(entity.level(), headY, scale, sampledPackedLight);
    }

    /**
     * {@link #computeColossalPackedLight(GiantessDummyEntity, int)} 的通用参数重载，
     * 供渲染器或其他视觉组件按世界高度复用。
     */
    public static int computeColossalPackedLight(
            Level level,
            double headY,
            float scale,
            int sampledPackedLight
    ) {
        if (level == null || scale <= DEPTH_FAR_SCALE_THRESHOLD) {
            return sampledPackedLight;
        }
        double thresholdY = level.getMaxBuildHeight() - SKY_LIGHT_HEIGHT_MARGIN;
        if (headY < thresholdY) {
            return sampledPackedLight;
        }

        int blockLight = LightTexture.block(sampledPackedLight);
        int skyLight = LightTexture.sky(sampledPackedLight);

        if (level.dimensionType().hasSkyLight()) {
            if (skyLight < FULL_OPEN_SKY_LIGHT) {
                return LightTexture.pack(blockLight, FULL_OPEN_SKY_LIGHT);
            }
            return sampledPackedLight;
        }

        if (sampledPackedLight == 0) {
            return LightTexture.pack(FALLBACK_NO_SKY_BLOCK_LIGHT, skyLight);
        }
        return sampledPackedLight;
    }

    /**
     * 清空维度缓存与远裁面平滑状态（切维度或退出世界时自动触发）。
     */
    public static void resetCache() {
        cachedLevelRef = new WeakReference<>(null);
        lastSampledGameTime = Long.MIN_VALUE;
        lastSampleNs = 0L;
        cachedMaxLoadedScale = 0.0F;
        smoothedDepthFar = 0.0F;
        lastSmoothNs = 0L;
    }
}
