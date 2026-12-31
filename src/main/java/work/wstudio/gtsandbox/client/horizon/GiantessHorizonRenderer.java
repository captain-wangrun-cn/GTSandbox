package work.wstudio.gtsandbox.client.horizon;

import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.ColossalTerrainSampler;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 仿虚幻引擎 Screen-Size Auto-LOD + Distant Horizons 超远距多级渲染管线：
 * <ul>
 *   <li><b>自动多级模型烘焙</b>：不再使用硬编码 9 盒通用粉块剪影，而是直接从任意内置/外置模型的真实
 *       {@code BakedGeoModel} 与真实贴图自动生成 LOD1（带真实贴图精简蒙皮网格）、LOD2（颜色感知体素聚类）与 LOD3（超远距粗粒度代理）；</li>
 *   <li><b>UE 屏幕占比驱动 + 滞回防抖</b>：依据投影矩阵 {@code m11} 计算精确垂直屏幕占比（自动兼容 FOV 变化与望远镜缩放），
 *       在 LOD0 ↔ LOD1 ↔ LOD2 ↔ LOD3 之间设置滞回带，杜绝边界反复闪烁；</li>
 *   <li><b>Distant Horizons 无缝雾化与跨区块交接</b>：在原版区块边缘雾吞没真实实体前即平滑交接给 LOD1，
 *       采用连续空气透视雾曲线 + 真深度缓冲自遮挡 + 远平面球面深度分层 + 两遍 Depth-Equal 渐隐，
 *       彻底消灭中远距突然消失、突变成粉块简模与半透明穿帮问题。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessHorizonRenderer {

    /** 可由指令或设置面板动态开关的超远距 LOD 渲染总开关 */
    public static volatile boolean enabled = true;

    // ==================== UE Screen-Size LOD 切换阈值（含滞回区间防边界抖动） ====================
    private static final int LOD_0_FULL = 0;
    private static final int LOD_1_TEXTURED = 1;
    private static final int LOD_2_VOXEL_CLUSTER = 2;
    private static final int LOD_3_HORIZON_PROXY = 3;

    private static final double LOD0_TO_LOD1_ENTER_SCREEN = 0.135D;
    private static final double LOD0_TO_LOD1_EXIT_SCREEN = 0.160D;
    private static final double LOD1_TO_LOD2_ENTER_SCREEN = 0.052D;
    private static final double LOD1_TO_LOD2_EXIT_SCREEN = 0.064D;
    private static final double LOD2_TO_LOD3_ENTER_SCREEN = 0.024D;
    private static final double LOD2_TO_LOD3_EXIT_SCREEN = 0.031D;

    /** 最小可见屏幕占比（约 1080p 下 11px，更小前渐隐防远方孤立像素点） */
    private static final double MIN_VISIBLE_SCREEN_FRAC = 0.010D;
    private static final double SCREEN_FADE_START_FRAC = 0.020D;

    /** 近距硬保护阈值：任何视距设置下，近身互动距离内始终保持全精度 LOD0 */
    private static final double MIN_LOD_TAKEOVER_DIST = 44.0D;
    private static final double MIN_LOD_EXIT_DIST = 38.0D;

    /** 当单实体不透明度低于该值时，启用两遍 Depth-Equal 渐隐防止肢体间 X 光重影 */
    private static final float SOLID_ALPHA_THRESHOLD = 0.985F;

    /** 方向光微明暗（匹配原版主光方向，使 LOD2/LOD3 与 LOD1 明暗自然衔接） */
    private static final Vector3f SUN_DIR = new Vector3f(0.28F, 0.88F, 0.38F).normalize();

    /** 上一帧投影矩阵 m11 = cot(fovY / 2)，用于精确计算 UE 屏幕占比（兼容望远镜/FOV 变化） */
    private static volatile float lastCotHalfFov = 1.428F;

    /** 每 UUID 的粘性 LOD 档位（实现滞回切换防闪烁） */
    private static final Map<UUID, Integer> STICKY_LOD_BY_UUID = new ConcurrentHashMap<>();
    /** 本帧已由 GiantessDummyRenderer 完整以 LOD0 绘制的实体集合 */
    private static final Set<UUID> RENDERED_LOD0_THIS_FRAME = new HashSet<>();
    /** 本帧由 GiantessDummyRenderer 交接给 LOD 管线的已加载实体及其安全光照 */
    private static final Map<UUID, DelegatedLiveEntity> DELEGATED_LIVE_THIS_FRAME = new HashMap<>();

    private record DelegatedLiveEntity(GiantessDummyEntity entity, int packedLight) {
    }

    private record RenderCandidate(
            UUID uuid,
            GiantessModelLodSet lodSet,
            int lodTier,
            Vec3 dirFromCam,
            double dist,
            double distSq,
            float scale,
            float bodyYawDeg,
            GiantessLodPose pose,
            int packedLight,
            float haze,
            float alpha,
            boolean projected,
            double projDepth
    ) {
    }

    private GiantessHorizonRenderer() {
    }

    /**
     * 供 {@code GiantessDummyRenderer} 在渲染已加载真实实体前查询：
     * 是否应跳过原版易被区块雾吞没的 LOD0，平滑交接给本管线的 LOD1/LOD2/LOD3 渲染器。
     */
    public static boolean shouldTakeOverLoadedEntity(GiantessDummyEntity entity, float partialTick) {
        if (!enabled || entity == null || entity.isClientPreviewDummy() || !entity.isAlive()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return false;
        }

        // 确认该模型能成功解析自动 LOD（若极端异常失败，继续交由原版 LOD0 兜底）
        if (GiantessLodCache.getOrBake(entity.getModelPreset()) == null) {
            return false;
        }

        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        Vec3 entityPos = entity.getPosition(partialTick);
        double dist = camPos.distanceTo(entityPos);
        float scale = Math.max(0.5F, entity.getGiantessScale());

        double minEnterDist = Math.max(MIN_LOD_TAKEOVER_DIST, scale * 1.65D);
        double minExitDist = Math.max(MIN_LOD_EXIT_DIST, scale * 1.40D);
        int prevTier = STICKY_LOD_BY_UUID.getOrDefault(entity.getUUID(), LOD_0_FULL);

        if (dist < (prevTier == LOD_0_FULL ? minEnterDist : minExitDist)) {
            STICKY_LOD_BY_UUID.put(entity.getUUID(), LOD_0_FULL);
            return false;
        }

        double screenFrac = computeScreenHeightFraction(scale, dist, lastCotHalfFov);
        double renderDistBlocks = Math.max(32.0D, mc.gameRenderer.getRenderDistance());
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();
        // 仅针对正常地形区块边缘雾做提前交接；水下/岩浆/失明等近身特殊雾（fogEnd 很小）保持原版行为
        boolean isTerrainEdgeFog = Float.isFinite(fogEnd)
                && fogEnd >= Math.max(48.0F, (float) (renderDistBlocks * 0.55D))
                && fogEnd < (float) ColossalTerrainSampler.getHorizonMaxRenderDist(scale);

        double fogSafeEnter = isTerrainEdgeFog
                ? Math.max(minEnterDist, Math.min(fogStart * 0.86D, renderDistBlocks * 0.72D))
                : Double.POSITIVE_INFINITY;
        double fogSafeExit = fogSafeEnter * 0.90D;

        boolean takeOver;
        if (prevTier == LOD_0_FULL) {
            takeOver = screenFrac < LOD0_TO_LOD1_ENTER_SCREEN || dist >= fogSafeEnter;
        } else {
            takeOver = !(screenFrac > LOD0_TO_LOD1_EXIT_SCREEN && dist <= fogSafeExit);
        }

        if (!takeOver) {
            STICKY_LOD_BY_UUID.put(entity.getUUID(), LOD_0_FULL);
        } else if (prevTier == LOD_0_FULL) {
            STICKY_LOD_BY_UUID.put(entity.getUUID(), LOD_1_TEXTURED);
        }
        return takeOver;
    }

    /** 标记本帧已由 LOD0 正常渲染该实体，防止任何重影。 */
    public static void markRenderedAsLod0(UUID uuid) {
        RENDERED_LOD0_THIS_FRAME.add(uuid);
        DELEGATED_LIVE_THIS_FRAME.remove(uuid);
    }

    /** 标记本帧由 LOD 管线接管渲染该已加载实体（直接使用其实时 13 骨姿态与光照）。 */
    public static void markDelegatedToLod(GiantessDummyEntity entity, int packedLight) {
        RENDERED_LOD0_THIS_FRAME.remove(entity.getUUID());
        DELEGATED_LIVE_THIS_FRAME.put(entity.getUUID(), new DelegatedLiveEntity(entity, packedLight));
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        STICKY_LOD_BY_UUID.clear();
        RENDERED_LOD0_THIS_FRAME.clear();
        DELEGATED_LIVE_THIS_FRAME.clear();
        GiantessLodCache.invalidateAll();
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }

        // 无论是否需要绘制，每帧先更新精确 cot(fovY/2) 供下一帧 LOD0->LOD1 判定使用
        float m11 = Math.abs(event.getProjectionMatrix().m11());
        if (Float.isFinite(m11) && m11 > 0.1F) {
            lastCotHalfFov = m11;
        }

        try {
            if (!enabled) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) {
                return;
            }

            ClientHorizonStore.ensureDimension(level.dimension());
            if (ClientHorizonStore.isEmpty() && DELEGATED_LIVE_THIS_FRAME.isEmpty()) {
                return;
            }

            renderAllLodCandidates(event, mc, level);
        } finally {
            RENDERED_LOD0_THIS_FRAME.clear();
            DELEGATED_LIVE_THIS_FRAME.clear();
        }
    }

    private static void renderAllLodCandidates(
            RenderLevelStageEvent event,
            Minecraft mc,
            ClientLevel level
    ) {
        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();
        Vector3f camLook = camera.getLookVector();
        float partialTick = event.getPartialTick();
        long nowNs = System.nanoTime();
        float cotHalfFov = lastCotHalfFov;

        double renderDistBlocks = Math.max(32.0D, mc.gameRenderer.getRenderDistance());
        double depthFarBlocks = Math.max(renderDistBlocks * 2.0D, mc.gameRenderer.getDepthFar());
        // 放置在已加载地形对角线外沿之后，同时严格留在 OpenGL 远裁面安全范围内
        double horizonSphereRadius = Math.max(56.0D, renderDistBlocks * 1.52D);

        // 收集当前客户端已加载的真实 GiantessDummyEntity，严格防重影
        Map<UUID, GiantessDummyEntity> loadedRealGiants = new HashMap<>(8);
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity real && real.isAlive()) {
                loadedRealGiants.put(real.getUUID(), real);
            }
        }

        int fallbackSkyLight = level.dimensionType().hasSkyLight()
                ? LightTexture.pack(0, 15)
                : LightTexture.pack(10, 0);

        List<RenderCandidate> candidates = new ArrayList<>();
        Set<UUID> seenUuids = new HashSet<>();

        // 1. 优先处理本帧已由 GiantessDummyRenderer 主动交接给 LOD 的实时已加载实体（100% 精确实时姿态）
        for (Map.Entry<UUID, DelegatedLiveEntity> entry : DELEGATED_LIVE_THIS_FRAME.entrySet()) {
            UUID uuid = entry.getKey();
            DelegatedLiveEntity delegated = entry.getValue();
            GiantessDummyEntity real = delegated.entity();
            if (!real.isAlive()) {
                continue;
            }
            seenUuids.add(uuid);

            Vec3 pos = real.getPosition(partialTick);
            float yaw = Mth.rotLerp(partialTick, real.yBodyRotO, real.yBodyRot);
            float scale = Math.max(0.5F, real.getGiantessScale());
            GiantessLodPose livePose = GiantessLodPose.fromLiveEntity(real, partialTick);

            addCandidateIfVisible(
                    candidates, level, uuid, real.getModelPreset(),
                    pos, yaw, scale, livePose, delegated.packedLight(),
                    camPos, camLook, cotHalfFov, renderDistBlocks, depthFarBlocks, horizonSphereRadius
            );
        }

        // 2. 处理服务端 5Hz 地平线仓库中的全部超远距 / 区块已卸载巨像
        for (ClientHorizonStore.TrackedHorizonGiant tracked : ClientHorizonStore.getTrackedGiants()) {
            UUID uuid = tracked.getUuid();
            if (seenUuids.contains(uuid) || RENDERED_LOD0_THIS_FRAME.contains(uuid)) {
                continue;
            }

            // Anti-Double-Render：若真实实体已加载且在 LOD0 正常渲染范围内（未交接给 LOD），直接跳过
            GiantessDummyEntity realEntity = loadedRealGiants.get(uuid);
            if (realEntity != null) {
                double realDistSq = realEntity.position().distanceToSqr(camPos);
                if (realEntity.shouldRenderAtSqrDistance(realDistSq)
                        && !shouldTakeOverLoadedEntity(realEntity, partialTick)) {
                    continue;
                }
            }

            GiantessModelLodSet lodSet = GiantessLodCache.getOrBake(tracked.getModelPreset());
            if (lodSet == null) {
                continue;
            }

            Vec3 targetPos = tracked.getInterpolatedPos(nowNs);
            float yaw = tracked.getInterpolatedYawDeg(nowNs);
            float scale = Math.max(0.5F, tracked.getInterpolatedScale(nowNs));
            GiantessLodPose snapPose = GiantessLodPose.fromHorizonSnapshot(
                    tracked.getInterpolatedLegSwingRad(nowNs),
                    tracked.getInterpolatedArmSwingRad(nowNs),
                    tracked.getInterpolatedTorsoPitchDeg(nowNs),
                    tracked.getPostureId(),
                    lodSet.proportions()
            );
            int packedLight = fallbackSkyLight;

            // 若刚刚从已加载实体卸载（320ms 窗口内），平滑混合最后实时姿态与位置，彻底消除跨区块卸载瞬跳！
            ClientHorizonStore.LiveHandover handover = ClientHorizonStore.getRecentLiveHandover(uuid, nowNs);
            if (handover != null && handover.pos().distanceToSqr(targetPos) < 256.0D) {
                long ageNs = nowNs - handover.timestampNs();
                if (ageNs < ClientHorizonStore.LIVE_HANDOVER_BLEND_NS) {
                    float rawT = Mth.clamp(
                            (float) (ageNs / (double) ClientHorizonStore.LIVE_HANDOVER_BLEND_NS),
                            0.0F, 1.0F
                    );
                    float smoothT = rawT * rawT * (3.0F - 2.0F * rawT);
                    targetPos = handover.pos().lerp(targetPos, smoothT);
                    yaw = Mth.wrapDegrees(handover.bodyYawDeg()
                            + Mth.wrapDegrees(yaw - handover.bodyYawDeg()) * smoothT);
                    scale = Mth.lerp(smoothT, handover.scale(), scale);
                    snapPose = GiantessLodPose.lerp(handover.pose(), snapPose, smoothT);
                    packedLight = handover.packedLight();
                }
            }

            addCandidateIfVisible(
                    candidates, level, uuid, tracked.getModelPreset(),
                    targetPos, yaw, scale, snapPose, packedLight,
                    camPos, camLook, cotHalfFov, renderDistBlocks, depthFarBlocks, horizonSphereRadius
            );
        }

        if (candidates.isEmpty()) {
            return;
        }

        // 从最远到最近排序（Painter's Algorithm + 远平面球面径向深度槽，确保多名巨像叠影层次 100% 正确）
        candidates.sort(Comparator.comparingDouble(RenderCandidate::distSq).reversed());
        assignProjectedDepthSlots(candidates);

        // 提取当前世界雾色与昼夜环境亮度，供 LOD2/LOD3 与 LOD1 保持统一光影与空气透视
        float[] shaderFog = RenderSystem.getShaderFogColor();
        float fogR = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[0], 0.0F, 1.0F) : 0.72F;
        float fogG = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[1], 0.0F, 1.0F) : 0.80F;
        float fogB = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[2], 0.0F, 1.0F) : 0.92F;
        float fogLuminance = 0.299F * fogR + 0.587F * fogG + 0.114F * fogB;
        float skyDarken = level.getSkyDarken(partialTick);
        float ambientLight = Mth.clamp(Math.max(skyDarken, fogLuminance * 1.12F), 0.22F, 1.0F);

        PoseStack poseStack = event.getPoseStack();
        // 将世界主光与天顶方向预先变换到当前视图空间，使 LOD2/LOD3 方向明暗随镜头转动保持完全恒定
        Matrix3f viewNormalMat = poseStack.last().normal();
        Vector3f viewSunDir = new Vector3f(SUN_DIR).mul(viewNormalMat);
        if (viewSunDir.lengthSquared() > 1.0E-6F) {
            viewSunDir.normalize();
        }
        Vector3f viewUpDir = new Vector3f(0.0F, 1.0F, 0.0F).mul(viewNormalMat);
        if (viewUpDir.lengthSquared() > 1.0E-6F) {
            viewUpDir.normalize();
        }

        Matrix4f[] boneMatrices = createBoneMatrixScratch();
        Matrix4f[] worldBoneMatrices = createBoneMatrixScratch();
        Matrix3f[] worldNormalMatrices = createNormalMatrixScratch();

        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        FogShape savedFogShape = RenderSystem.getShaderFogShape();

        try {
            for (RenderCandidate candidate : candidates) {
                if (candidate.lodTier() == LOD_1_TEXTURED && candidate.lodSet().lod1Quads().length > 0) {
                    renderLod1Textured(
                            poseStack, candidate,
                            boneMatrices, worldBoneMatrices, worldNormalMatrices
                    );
                } else {
                    GiantessModelLodSet.LodColorBox[] boxes = candidate.lodTier() <= LOD_2_VOXEL_CLUSTER
                            ? candidate.lodSet().lod2Boxes()
                            : candidate.lodSet().lod3Boxes();
                    if (boxes.length == 0) {
                        boxes = candidate.lodSet().lod2Boxes();
                    }
                    if (boxes.length > 0) {
                        renderLodBoxProxy(
                                poseStack, candidate, boxes,
                                boneMatrices, worldBoneMatrices, worldNormalMatrices,
                                viewSunDir, viewUpDir,
                                ambientLight, fogR, fogG, fogB
                        );
                    }
                }
            }
        } finally {
            RenderSystem.setShaderFogStart(savedFogStart);
            RenderSystem.setShaderFogEnd(savedFogEnd);
            RenderSystem.setShaderFogShape(savedFogShape);
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
            RenderSystem.enableCull();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    private static void addCandidateIfVisible(
            List<RenderCandidate> out,
            ClientLevel level,
            UUID uuid,
            String modelPreset,
            Vec3 targetPos,
            float bodyYawDeg,
            float scale,
            GiantessLodPose pose,
            int packedLight,
            Vec3 camPos,
            Vector3f camLook,
            float cotHalfFov,
            double renderDistBlocks,
            double depthFarBlocks,
            double horizonSphereRadius
    ) {
        Vec3 dir = targetPos.subtract(camPos);
        double distSq = dir.lengthSqr();
        // 严格匹配客户端区块加载距离：超出渲染距离或所在区块未加载时不渲染 LOD
        double maxRenderDist = Math.min(ColossalTerrainSampler.getHorizonMaxRenderDist(scale), renderDistBlocks);
        if (distSq < 16.0D || distSq > maxRenderDist * maxRenderDist) {
            return;
        }
        int chunkX = SectionPos.blockToSectionCoord(Mth.floor(targetPos.x));
        int chunkZ = SectionPos.blockToSectionCoord(Mth.floor(targetPos.z));
        if (!level.hasChunk(chunkX, chunkZ)) {
            return;
        }
        double dist = Math.sqrt(distSq);

        // UE 投影屏幕高度占比（自动适配体型、距离、FOV 与望远镜缩放）
        double screenFrac = computeScreenHeightFraction(scale, dist, cotHalfFov);
        if (screenFrac < MIN_VISIBLE_SCREEN_FRAC) {
            return;
        }

        // 保守视锥背面剔除（留足 2.5 * scale 余量，高 FOV 边缘不误裁）
        double forwardDot = dir.x * camLook.x + (dir.y + scale) * camLook.y + dir.z * camLook.z;
        if (forwardDot < -(scale * 2.5D)) {
            return;
        }

        GiantessModelLodSet lodSet = GiantessLodCache.getOrBake(modelPreset);
        if (lodSet == null) {
            return;
        }

        // 计算滞回 LOD 档位（LOD1 / LOD2 / LOD3）
        int lodTier = resolveStickyRemoteLodTier(uuid, screenFrac);

        // 远平面球面等角投影判定
        double farPlaneLimit = depthFarBlocks * 0.84D * (dist / (dist + scale * 2.25D));
        double maxSafeDepth = Math.max(36.0D, Math.min(horizonSphereRadius, farPlaneLimit));
        boolean projected = dist > maxSafeDepth;
        double projDepth = projected ? maxSafeDepth : dist;

        // Distant Horizons 风格连续空气透视雾曲线：
        // 在区块边缘距离内平缓融入天空雾色，并在接近区块渲染边界前柔和淡出至不可见
        double fogRangeStart = Math.max(32.0D, maxRenderDist * 0.60D);
        double fogT = Mth.clamp(
                (dist - fogRangeStart) / Math.max(16.0D, maxRenderDist - fogRangeStart),
                0.0D, 1.0D
        );
        float haze = Mth.clamp((float) (Math.pow(fogT, 0.85D) * 0.62D), 0.0F, 0.62F);

        // 区块渲染边界前 22% 与极小屏幕占比处柔和渐隐至 0
        double fadeStart = maxRenderDist * 0.78D;
        float distAlpha = 1.0F;
        if (dist > fadeStart) {
            float fadeT = (float) Mth.clamp(
                    (dist - fadeStart) / Math.max(1.0D, maxRenderDist - fadeStart),
                    0.0D, 1.0D
            );
            distAlpha = 1.0F - fadeT;
        }
        float screenAlpha = (float) Mth.clamp(
                (screenFrac - MIN_VISIBLE_SCREEN_FRAC) / (SCREEN_FADE_START_FRAC - MIN_VISIBLE_SCREEN_FRAC),
                0.0D, 1.0D
        );
        float alpha = distAlpha * screenAlpha;
        if (alpha <= 0.02F) {
            return;
        }

        out.add(new RenderCandidate(
                uuid, lodSet, lodTier,
                dir, dist, distSq, scale, bodyYawDeg,
                pose, packedLight, haze, alpha,
                projected, projDepth
        ));
    }

    private static int resolveStickyRemoteLodTier(UUID uuid, double screenFrac) {
        int prev = STICKY_LOD_BY_UUID.getOrDefault(uuid, LOD_1_TEXTURED);
        if (prev == LOD_0_FULL) {
            prev = LOD_1_TEXTURED;
        }
        int next = switch (prev) {
            case LOD_1_TEXTURED -> {
                if (screenFrac < LOD2_TO_LOD3_ENTER_SCREEN) {
                    yield LOD_3_HORIZON_PROXY;
                }
                if (screenFrac < LOD1_TO_LOD2_ENTER_SCREEN) {
                    yield LOD_2_VOXEL_CLUSTER;
                }
                yield LOD_1_TEXTURED;
            }
            case LOD_2_VOXEL_CLUSTER -> {
                if (screenFrac > LOD1_TO_LOD2_EXIT_SCREEN) {
                    yield LOD_1_TEXTURED;
                }
                if (screenFrac < LOD2_TO_LOD3_ENTER_SCREEN) {
                    yield LOD_3_HORIZON_PROXY;
                }
                yield LOD_2_VOXEL_CLUSTER;
            }
            default -> {
                if (screenFrac > LOD1_TO_LOD2_EXIT_SCREEN) {
                    yield LOD_1_TEXTURED;
                }
                if (screenFrac > LOD2_TO_LOD3_EXIT_SCREEN) {
                    yield LOD_2_VOXEL_CLUSTER;
                }
                yield LOD_3_HORIZON_PROXY;
            }
        };
        STICKY_LOD_BY_UUID.put(uuid, next);
        return next;
    }

    /**
     * 为多个同时被投影至远平面安全球面上的超远巨像分配微小径向深度槽，
     * 使深度缓冲写入开启时近处巨像依然 100% 精确遮挡远处巨像且零 Z-fighting。
     */
    private static void assignProjectedDepthSlots(List<RenderCandidate> sortedFarToNear) {
        int projectedCount = 0;
        for (RenderCandidate c : sortedFarToNear) {
            if (c.projected()) {
                projectedCount++;
            }
        }
        if (projectedCount <= 1) {
            return;
        }
        int idx = 0;
        for (int i = 0; i < sortedFarToNear.size(); i++) {
            RenderCandidate c = sortedFarToNear.get(i);
            if (!c.projected()) {
                continue;
            }
            // 最远 idx=0 -> 1.00 * projDepth，最近 idx=N-1 -> 0.96 * projDepth
            double radialFactor = 1.0D - 0.04D * (idx / (double) (projectedCount - 1));
            sortedFarToNear.set(i, new RenderCandidate(
                    c.uuid(), c.lodSet(), c.lodTier(),
                    c.dirFromCam(), c.dist(), c.distSq(), c.scale(), c.bodyYawDeg(),
                    c.pose(), c.packedLight(), c.haze(), c.alpha(),
                    true, c.projDepth() * radialFactor
            ));
            idx++;
        }
    }

    // ==================== LOD1：真实贴图 + 精简骨骼蒙皮网格渲染 ====================

    private static void renderLod1Textured(
            PoseStack poseStack,
            RenderCandidate candidate,
            Matrix4f[] boneMatrices,
            Matrix4f[] worldBoneMatrices,
            Matrix3f[] worldNormalMatrices
    ) {
        GiantessModelLodSet lodSet = candidate.lodSet();
        prepareWorldBoneTransforms(poseStack, candidate, boneMatrices, worldBoneMatrices, worldNormalMatrices);

        boolean solid = candidate.alpha() >= SOLID_ALPHA_THRESHOLD;
        float drawDist = (float) Math.max(1.0D, candidate.projDepth());

        if (solid) {
            RenderType renderType = RenderType.entityCutoutNoCull(lodSet.textureResource());
            renderType.setupRenderState();
            try {
                applyExtendedLinearFog(drawDist, candidate.haze());
                RenderSystem.enableDepthTest();
                RenderSystem.depthMask(true);
                RenderSystem.depthFunc(GL11.GL_LEQUAL);
                emitAndDrawLod1Buffer(
                        lodSet.lod1Quads(),
                        worldBoneMatrices,
                        worldNormalMatrices,
                        candidate.packedLight(),
                        1.0F
                );
            } finally {
                renderType.clearRenderState();
            }
            return;
        }

        // 半透明淡出（极限视距边缘）：两遍 Depth-Equal 渲染（先 Cutout 写最前深度，再 Translucent 仅着色最前表层），彻底杜绝 X 光穿帮
        RenderType depthType = RenderType.entityCutoutNoCull(lodSet.textureResource());
        depthType.setupRenderState();
        try {
            applyExtendedLinearFog(drawDist, 0.0F);
            RenderSystem.enableDepthTest();
            RenderSystem.colorMask(false, false, false, false);
            RenderSystem.depthMask(true);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            emitAndDrawLod1Buffer(
                    lodSet.lod1Quads(),
                    worldBoneMatrices,
                    worldNormalMatrices,
                    candidate.packedLight(),
                    1.0F
            );
        } finally {
            RenderSystem.colorMask(true, true, true, true);
            depthType.clearRenderState();
        }

        RenderType colorType = RenderType.entityTranslucent(lodSet.textureResource());
        colorType.setupRenderState();
        try {
            applyExtendedLinearFog(drawDist, candidate.haze());
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.depthFunc(GL11.GL_EQUAL);
            emitAndDrawLod1Buffer(
                    lodSet.lod1Quads(),
                    worldBoneMatrices,
                    worldNormalMatrices,
                    candidate.packedLight(),
                    candidate.alpha()
            );
        } finally {
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            colorType.clearRenderState();
        }
    }

    private static void emitAndDrawLod1Buffer(
            GiantessModelLodSet.LodTexturedQuad[] quads,
            Matrix4f[] worldBoneMatrices,
            Matrix3f[] worldNormalMatrices,
            int packedLight,
            float alpha
    ) {
        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = tesselator.getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);

        Vector3f nrmTmp = new Vector3f();
        for (GiantessModelLodSet.LodTexturedQuad q : quads) {
            int boneIdx = q.boneId();
            Matrix4f mat = worldBoneMatrices[boneIdx];
            Matrix3f nMat = worldNormalMatrices[boneIdx];

            nrmTmp.set(q.nx(), q.ny(), q.nz()).mul(nMat);
            if (nrmTmp.lengthSquared() > 1.0E-6F) {
                nrmTmp.normalize();
            } else {
                nrmTmp.set(0.0F, 1.0F, 0.0F);
            }
            float wnx = nrmTmp.x;
            float wny = nrmTmp.y;
            float wnz = nrmTmp.z;

            buffer.vertex(mat, q.x0(), q.y0(), q.z0())
                    .color(1.0F, 1.0F, 1.0F, alpha)
                    .uv(q.u0(), q.v0())
                    .overlayCoords(OverlayTexture.NO_OVERLAY)
                    .uv2(packedLight)
                    .normal(wnx, wny, wnz)
                    .endVertex();
            buffer.vertex(mat, q.x1(), q.y1(), q.z1())
                    .color(1.0F, 1.0F, 1.0F, alpha)
                    .uv(q.u1(), q.v1())
                    .overlayCoords(OverlayTexture.NO_OVERLAY)
                    .uv2(packedLight)
                    .normal(wnx, wny, wnz)
                    .endVertex();
            buffer.vertex(mat, q.x2(), q.y2(), q.z2())
                    .color(1.0F, 1.0F, 1.0F, alpha)
                    .uv(q.u2(), q.v2())
                    .overlayCoords(OverlayTexture.NO_OVERLAY)
                    .uv2(packedLight)
                    .normal(wnx, wny, wnz)
                    .endVertex();
            buffer.vertex(mat, q.x3(), q.y3(), q.z3())
                    .color(1.0F, 1.0F, 1.0F, alpha)
                    .uv(q.u3(), q.v3())
                    .overlayCoords(OverlayTexture.NO_OVERLAY)
                    .uv2(packedLight)
                    .normal(wnx, wny, wnz)
                    .endVertex();
        }

        BufferBuilder.RenderedBuffer rendered = buffer.endOrDiscardIfEmpty();
        if (rendered != null) {
            BufferUploader.drawWithShader(rendered);
        }
    }

    /**
     * 将 Distant Horizons 风格的目标空气透视雾度 {@code haze ∈ [0, 1]} 精确映射为
     * Minecraft 实体着色器的 {@code FogStart / FogEnd}，既屏蔽原版近距区块雾墙，又实现逐像素天空雾融合。
     */
    private static void applyExtendedLinearFog(float drawDist, float haze) {
        RenderSystem.setShaderFogShape(FogShape.SPHERE);
        if (haze <= 0.002F) {
            RenderSystem.setShaderFogStart(1.0E7F);
            RenderSystem.setShaderFogEnd(2.0E7F);
            return;
        }
        float clampedHaze = Mth.clamp(haze, 0.0F, 0.98F);
        float span = 10000.0F;
        RenderSystem.setShaderFogStart(drawDist - clampedHaze * span);
        RenderSystem.setShaderFogEnd(drawDist + (1.0F - clampedHaze) * span);
    }

    // ==================== LOD2 / LOD3：体素聚类色块代理渲染 ====================

    private static void renderLodBoxProxy(
            PoseStack poseStack,
            RenderCandidate candidate,
            GiantessModelLodSet.LodColorBox[] boxes,
            Matrix4f[] boneMatrices,
            Matrix4f[] worldBoneMatrices,
            Matrix3f[] worldNormalMatrices,
            Vector3f viewSunDir,
            Vector3f viewUpDir,
            float ambientLight,
            float fogR, float fogG, float fogB
    ) {
        prepareWorldBoneTransforms(poseStack, candidate, boneMatrices, worldBoneMatrices, worldNormalMatrices);

        boolean solid = candidate.alpha() >= SOLID_ALPHA_THRESHOLD;
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();

        if (solid) {
            RenderSystem.disableBlend();
            RenderSystem.depthMask(true);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            emitAndDrawLodBoxes(
                    boxes, worldBoneMatrices, worldNormalMatrices,
                    viewSunDir, viewUpDir,
                    ambientLight, candidate.haze(), 1.0F,
                    fogR, fogG, fogB
            );
            return;
        }

        // 两遍 Depth-Equal 渐隐：无肢体叠加穿帮
        RenderSystem.disableBlend();
        RenderSystem.colorMask(false, false, false, false);
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        try {
            emitAndDrawLodBoxes(
                    boxes, worldBoneMatrices, worldNormalMatrices,
                    viewSunDir, viewUpDir,
                    ambientLight, candidate.haze(), 1.0F,
                    fogR, fogG, fogB
            );
        } finally {
            RenderSystem.colorMask(true, true, true, true);
        }

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.depthMask(false);
        RenderSystem.depthFunc(GL11.GL_EQUAL);
        try {
            emitAndDrawLodBoxes(
                    boxes, worldBoneMatrices, worldNormalMatrices,
                    viewSunDir, viewUpDir,
                    ambientLight, candidate.haze(), candidate.alpha(),
                    fogR, fogG, fogB
            );
        } finally {
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
        }
    }

    private static void emitAndDrawLodBoxes(
            GiantessModelLodSet.LodColorBox[] boxes,
            Matrix4f[] worldBoneMatrices,
            Matrix3f[] worldNormalMatrices,
            Vector3f viewSunDir,
            Vector3f viewUpDir,
            float ambientLight,
            float haze,
            float alpha,
            float fogR, float fogG, float fogB
    ) {
        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buf = tesselator.getBuilder();
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);

        Vector3f nTmp = new Vector3f();
        for (GiantessModelLodSet.LodColorBox b : boxes) {
            int boneIdx = b.boneId();
            Matrix4f m = worldBoneMatrices[boneIdx];
            Matrix3f nm = worldNormalMatrices[boneIdx];

            float x0 = b.minX(), y0 = b.minY(), z0 = b.minZ();
            float x1 = b.maxX(), y1 = b.maxY(), z1 = b.maxZ();
            float[] r = b.faceR();
            float[] g = b.faceG();
            float[] bl = b.faceB();

            // 0: +Z (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, 0.0F, 0.0F, 1.0F,
                    x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1,
                    r[0], g[0], bl[0], ambientLight, alpha, haze, fogR, fogG, fogB);

            // 1: -Z (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, 0.0F, 0.0F, -1.0F,
                    x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0,
                    r[1], g[1], bl[1], ambientLight, alpha, haze, fogR, fogG, fogB);

            // 2: +X (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, 1.0F, 0.0F, 0.0F,
                    x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1,
                    r[2], g[2], bl[2], ambientLight, alpha, haze, fogR, fogG, fogB);

            // 3: -X (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, -1.0F, 0.0F, 0.0F,
                    x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0,
                    r[3], g[3], bl[3], ambientLight, alpha, haze, fogR, fogG, fogB);

            // 4: +Y (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, 0.0F, 1.0F, 0.0F,
                    x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0,
                    r[4], g[4], bl[4], ambientLight, alpha, haze, fogR, fogG, fogB);

            // 5: -Y (CCW from outside)
            emitColoredFace(buf, m, nm, nTmp, viewSunDir, viewUpDir, 0.0F, -1.0F, 0.0F,
                    x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1,
                    r[5], g[5], bl[5], ambientLight, alpha, haze, fogR, fogG, fogB);
        }

        BufferBuilder.RenderedBuffer rendered = buf.endOrDiscardIfEmpty();
        if (rendered != null) {
            BufferUploader.drawWithShader(rendered);
        }
    }

    private static void emitColoredFace(
            BufferBuilder buf,
            Matrix4f mat,
            Matrix3f normalMat,
            Vector3f nTmp,
            Vector3f viewSunDir,
            Vector3f viewUpDir,
            float lnx, float lny, float lnz,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz,
            float baseR, float baseG, float baseB,
            float ambientLight,
            float alpha,
            float haze,
            float fogR, float fogG, float fogB
    ) {
        nTmp.set(lnx, lny, lnz).mul(normalMat);
        if (nTmp.lengthSquared() > 1.0E-6F) {
            nTmp.normalize();
        }
        float sunDot = nTmp.dot(viewSunDir);
        float upDot = nTmp.dot(viewUpDir);
        float faceShade = Mth.clamp(0.84F + 0.18F * sunDot + 0.06F * upDot, 0.68F, 1.06F);

        float sr = Mth.clamp(baseR * ambientLight * faceShade, 0.0F, 1.0F);
        float sg = Mth.clamp(baseG * ambientLight * faceShade, 0.0F, 1.0F);
        float sb = Mth.clamp(baseB * ambientLight * faceShade, 0.0F, 1.0F);

        float fr = Mth.lerp(haze, sr, fogR);
        float fg = Mth.lerp(haze, sg, fogG);
        float fb = Mth.lerp(haze, sb, fogB);

        buf.vertex(mat, ax, ay, az).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, bx, by, bz).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, cx, cy, cz).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, dx, dy, dz).color(fr, fg, fb, alpha).endVertex();
    }

    // ==================== 共享 13 骨世界空间变换准备 ====================

    private static void prepareWorldBoneTransforms(
            PoseStack poseStack,
            RenderCandidate candidate,
            Matrix4f[] boneMatrices,
            Matrix4f[] worldBoneMatrices,
            Matrix3f[] worldNormalMatrices
    ) {
        GiantessModelLodSet lodSet = candidate.lodSet();
        ModelAlignmentMetrics align = lodSet.alignment();

        double projFactor = candidate.projected()
                ? (candidate.projDepth() / Math.max(1.0D, candidate.dist()))
                : 1.0D;
        double relX = candidate.dirFromCam().x * projFactor;
        double relY = candidate.dirFromCam().y * projFactor;
        double relZ = candidate.dirFromCam().z * projFactor;
        float drawScale = (float) (candidate.scale() * projFactor);

        candidate.pose().buildBoneMatrices(boneMatrices, lodSet);

        poseStack.pushPose();
        try {
            poseStack.translate(relX, relY, relZ);
            // 与 GeckoLib GeoEntityRenderer.applyRotations + GiantessDummyRenderer.preRender 100% 同构
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F - candidate.bodyYawDeg()));
            poseStack.scale(drawScale, drawScale, drawScale);
            if (align.yOffsetBlocks() != 0.0F) {
                poseStack.translate(0.0D, align.yOffsetBlocks(), 0.0D);
            }
            if (align.forwardFlip180()) {
                poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            }

            Matrix4f rootPose = poseStack.last().pose();
            for (int i = 0; i < BakedBoneObb.BONE_COUNT; i++) {
                worldBoneMatrices[i].set(rootPose).mul(boneMatrices[i]);
                worldBoneMatrices[i].normal(worldNormalMatrices[i]);
            }
        } finally {
            poseStack.popPose();
        }
    }

    private static double computeScreenHeightFraction(float scale, double dist, float cotHalfFov) {
        // 身高 = 2.0 * scale，视锥全高 = 2.0 * dist / cotHalfFov -> 占比 = (scale * cotHalfFov) / dist
        return (scale * cotHalfFov) / Math.max(1.0D, dist);
    }

    private static Matrix4f[] createBoneMatrixScratch() {
        Matrix4f[] arr = new Matrix4f[BakedBoneObb.BONE_COUNT];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = new Matrix4f();
        }
        return arr;
    }

    private static Matrix3f[] createNormalMatrixScratch() {
        Matrix3f[] arr = new Matrix3f[BakedBoneObb.BONE_COUNT];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = new Matrix3f();
        }
        return arr;
    }
}
