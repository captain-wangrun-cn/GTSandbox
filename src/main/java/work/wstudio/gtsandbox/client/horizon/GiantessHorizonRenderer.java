package work.wstudio.gtsandbox.client.horizon;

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
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.ColossalTerrainSampler;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 超远距地平线巨像空气透视剪影渲染器（150～2400+ 格超视距渲染）：
 * - 在 AFTER_ENTITIES 阶段渲染，实体与不透明地形（山脉/森林/建筑）均已写入深度缓冲；
 * - 远平面等角球面投影：当 dist > maxSafeDepth 时沿视线等比例缩放到远平面安全球面内，
 *   保持 100% 数学一致的屏幕张角与地平线方位，绝不被 OpenGL 远裁面切掉；
 * - 开启深度测试但关闭深度写入（depthMask=false），近景群山/树冠自然遮挡巨像下肢，巨像在山脊背后巍然耸立；
 * - 严格防重影（Anti-Double-Render）：若真实 GiantessDummyEntity 已加载并处于渲染范围内，立即跳过剪影代理。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessHorizonRenderer {

    /**
     * 可由指令或设置面板动态开关的超远距地平线剪影总开关。
     */
    public static volatile boolean enabled = true;

    private static final double MIN_RENDER_DIST = 64.0D;
    private static final double MIN_RENDER_DIST_SQ = MIN_RENDER_DIST * MIN_RENDER_DIST;
    private static final double HAZE_DECAY_DISTANCE = 520.0D;

    // 3D 方向面微明暗系数（保留立体体积感，同时随距离空气透视自然淡化为剪影）
    private static final float SHADE_TOP = 1.06F;
    private static final float SHADE_BOTTOM = 0.76F;
    private static final float SHADE_FRONT = 0.97F;
    private static final float SHADE_BACK = 0.88F;
    private static final float SHADE_LEFT = 0.92F;
    private static final float SHADE_RIGHT = 0.84F;

    private GiantessHorizonRenderer() {
    }

    private record RenderCandidate(
            ClientHorizonStore.TrackedHorizonGiant giant,
            Vec3 dirFromCam,
            double dist,
            double distSq,
            float scale,
            float bodyYawDeg,
            float legSwingRad,
            float armSwingRad,
            float torsoPitchDeg
    ) {
    }

    private record BoxPart(
            Matrix4f matrix,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float r, float g, float b, float a,
            float camDistSq
    ) {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (!enabled || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }

        ClientHorizonStore.ensureDimension(level.dimension());
        if (ClientHorizonStore.isEmpty()) {
            return;
        }

        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();
        Vector3f camLook = camera.getLookVector();
        LevelRenderer levelRenderer = event.getLevelRenderer();

        double effectiveRdBlocks = mc.options.getEffectiveRenderDistance() * 16.0D;
        double realRenderCutoff = Math.min(effectiveRdBlocks * 0.88D, 480.0D);
        double realRenderCutoffSq = realRenderCutoff * realRenderCutoff;

        // 收集当前客户端已加载的真实 GiantessDummyEntity，用于零误差防重影检测
        Map<UUID, GiantessDummyEntity> loadedRealGiants = new HashMap<>(8);
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity real && real.isAlive()) {
                loadedRealGiants.put(real.getUUID(), real);
            }
        }

        long nowNs = System.nanoTime();
        List<RenderCandidate> candidates = new ArrayList<>();

        for (ClientHorizonStore.TrackedHorizonGiant tracked : ClientHorizonStore.getTrackedGiants()) {
            Vec3 targetPos = tracked.getInterpolatedPos(nowNs);
            Vec3 dir = targetPos.subtract(camPos);
            double distSq = dir.lengthSqr();
            float scale = Math.max(0.5F, tracked.getInterpolatedScale(nowNs));
            double maxRenderDist = ColossalTerrainSampler.getHorizonMaxRenderDist(scale);
            if (distSq < MIN_RENDER_DIST_SQ || distSq > maxRenderDist * maxRenderDist) {
                continue;
            }

            double dist = Math.sqrt(distSq);

            // 1. Anti-Double-Render 严格防重影检查：真实实体正在渲染范围内时彻底跳过地平线代理
            GiantessDummyEntity realEntity = loadedRealGiants.get(tracked.getUuid());
            if (realEntity != null) {
                double realDistSq = realEntity.position().distanceToSqr(camPos);
                if (dist < realRenderCutoff || realDistSq < realRenderCutoffSq) {
                    continue;
                }
                BlockPos realBlockPos = realEntity.blockPosition();
                if (realEntity.shouldRenderAtSqrDistance(realDistSq)
                        && (level.isOutsideBuildHeight(realBlockPos.getY())
                        || levelRenderer.isChunkCompiled(realBlockPos))) {
                    continue;
                }
            }

            // 2. 保守视锥背面剔除（留足 2.5 * scale 余量，确保高 FOV 边缘巨像永不被误裁）
            double centerX = dir.x;
            double centerY = dir.y + scale;
            double centerZ = dir.z;
            double forwardDot = centerX * camLook.x + centerY * camLook.y + centerZ * camLook.z;
            if (forwardDot < -(scale * 2.5D)) {
                continue;
            }

            candidates.add(new RenderCandidate(
                    tracked,
                    dir,
                    dist,
                    distSq,
                    scale,
                    tracked.getInterpolatedYawDeg(nowNs),
                    tracked.getInterpolatedLegSwingRad(nowNs),
                    tracked.getInterpolatedArmSwingRad(nowNs),
                    tracked.getInterpolatedTorsoPitchDeg(nowNs)
            ));
        }

        if (candidates.isEmpty()) {
            return;
        }

        // 从最远到最近排序（Painter's Algorithm），保证多名远景巨像叠影层次完全正确
        candidates.sort(Comparator.comparingDouble(RenderCandidate::distSq).reversed());

        // 提取当前世界雾/天空颜色与昼夜光照亮度
        float[] shaderFog = RenderSystem.getShaderFogColor();
        float fogR = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[0], 0.0F, 1.0F) : 0.72F;
        float fogG = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[1], 0.0F, 1.0F) : 0.80F;
        float fogB = shaderFog != null && shaderFog.length >= 3 ? Mth.clamp(shaderFog[2], 0.0F, 1.0F) : 0.92F;

        float fogLuminance = 0.299F * fogR + 0.587F * fogG + 0.114F * fogB;
        float skyDarken = level.getSkyDarken(event.getPartialTick());
        float ambientLight = Mth.clamp(Math.max(skyDarken, fogLuminance * 1.15F), 0.22F, 1.0F);

        double renderDistBlocks = Math.max(32.0D, mc.gameRenderer.getRenderDistance());
        double depthFarBlocks = Math.max(renderDistBlocks * 2.0D, mc.gameRenderer.getDepthFar());
        // 放置在已加载地形外沿（含对角线区块角 sqrt(2)）之后，同时严格留在 GL 远裁面之内
        double horizonSphereRadius = Math.max(48.0D, renderDistBlocks * 1.48D);

        PoseStack poseStack = event.getPoseStack();
        List<BoxPart> partsScratch = new ArrayList<>(12);
        Vector3f centerTmp = new Vector3f();

        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

        try {
            Tesselator tesselator = Tesselator.getInstance();
            BufferBuilder buffer = tesselator.getBuilder();
            buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);

            for (RenderCandidate candidate : candidates) {
                partsScratch.clear();

                double dist = candidate.dist();
                float scale = candidate.scale();

                // 3. 远平面球面等角投影数学：保证任何视距下既不被远裁面切掉，又位于近景群山之后
                double farPlaneLimit = depthFarBlocks * 0.82D * (dist / (dist + scale * 2.25D));
                double maxSafeDepth = Math.max(32.0D, Math.min(horizonSphereRadius, farPlaneLimit));

                final double projFactor;
                final double relX;
                final double relY;
                final double relZ;
                if (dist > maxSafeDepth) {
                    projFactor = maxSafeDepth / dist;
                    relX = candidate.dirFromCam().x * projFactor;
                    relY = candidate.dirFromCam().y * projFactor;
                    relZ = candidate.dirFromCam().z * projFactor;
                } else {
                    projFactor = 1.0D;
                    relX = candidate.dirFromCam().x;
                    relY = candidate.dirFromCam().y;
                    relZ = candidate.dirFromCam().z;
                }

                float drawScale = (float) (scale * projFactor);

                // 4. 指数级大气空气透视雾化与超远距柔和消融（随 100x~500x 最大地平线视距动态延展）
                double maxRenderDist = ColossalTerrainSampler.getHorizonMaxRenderDist(scale);
                double fadeStart = maxRenderDist * 0.75D;
                double hazeDecay = scale > 100.0F ? HAZE_DECAY_DISTANCE * (1.0D + (scale - 100.0F) / 400.0D) : HAZE_DECAY_DISTANCE;
                float haze = Mth.clamp((float) (1.0D - Math.exp(-dist / hazeDecay)), 0.18F, 0.84F);
                float alpha = 1.0F;
                if (dist > fadeStart) {
                    float fadeT = (float) Mth.clamp(
                            (dist - fadeStart) / Math.max(1.0D, maxRenderDist - fadeStart),
                            0.0D, 1.0D);
                    alpha = Mth.lerp(fadeT, 1.0F, 0.28F);
                }

                GiantessModelDescriptor.HorizonPalette palette =
                        GiantessModelCatalog.getHorizonPalette(candidate.giant().getModelPreset());

                poseStack.pushPose();
                try {
                    poseStack.translate(relX, relY, relZ);
                    // 本地坐标系约定：+X = 模型左侧，+Y = 上方，+Z = 模型正前方；绕 +Y 旋转 -bodyYawDeg 精确对齐 Minecraft 朝向
                    poseStack.mulPose(Axis.YP.rotationDegrees(-candidate.bodyYawDeg()));
                    poseStack.scale(drawScale, drawScale, drawScale);

                    buildArticulatedSilhouetteParts(
                            poseStack,
                            partsScratch,
                            centerTmp,
                            palette,
                            candidate.legSwingRad(),
                            candidate.armSwingRad(),
                            candidate.torsoPitchDeg(),
                            ambientLight,
                            alpha
                    );
                } finally {
                    poseStack.popPose();
                }

                // 单个巨像内部肢体也按相机空间距离由远到近排序，确保 depthMask=false 下四肢与裙摆/长发遮挡零穿帮
                partsScratch.sort(Comparator.comparingDouble(BoxPart::camDistSq).reversed());
                for (BoxPart part : partsScratch) {
                    emitShadedBox(buffer, part, haze, fogR, fogG, fogB);
                }
            }

            BufferBuilder.RenderedBuffer rendered = buffer.endOrDiscardIfEmpty();
            if (rendered != null) {
                BufferUploader.drawWithShader(rendered);
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * 构建关节可动的 9～10 盒人形远景剪影（本地尺度 1.0 = 2.0 格高，严格对齐 GeckoLib 骨骼比例与旋转方向）。
     */
    private static void buildArticulatedSilhouetteParts(
            PoseStack poseStack,
            List<BoxPart> outParts,
            Vector3f tmp,
            GiantessModelDescriptor.HorizonPalette palette,
            float legSwingRad,
            float armSwingRad,
            float torsoPitchDeg,
            float ambientLight,
            float alpha
    ) {
        boolean isAnime = palette.animeSilhouette();
        float legR = palette.legR(), legG = palette.legG(), legB = palette.legB();
        float skirtR = palette.skirtR(), skirtG = palette.skirtG(), skirtB = palette.skirtB();
        float torsoR = palette.torsoR(), torsoG = palette.torsoG(), torsoB = palette.torsoB();
        float armR = palette.armR(), armG = palette.armG(), armB = palette.armB();
        float headR = palette.headR(), headG = palette.headG(), headB = palette.headB();
        float hairR = palette.hairR(), hairG = palette.hairG(), hairB = palette.hairB();

        // 限制极端摆角，防止远景剪影出现夸张失真
        float clampedLeg = Mth.clamp(legSwingRad, -1.15F, 1.15F);
        float clampedArm = Mth.clamp(armSwingRad, -1.25F, 1.25F);
        float clampedTorsoPitch = Mth.clamp(torsoPitchDeg, -45.0F, 35.0F);

        // 1. 左腿（+X 侧，绕骨盆 y=0.75 摆动；clampedLeg > 0 时左腿前迈 -> 绕 +X 旋 -clampedLeg）
        poseStack.pushPose();
        poseStack.translate(0.125F, 0.75F, 0.0F);
        poseStack.mulPose(Axis.XP.rotation(-clampedLeg));
        if (isAnime) {
            addBox(poseStack, outParts, tmp, -0.095F, -0.75F, -0.105F, 0.095F, 0.0F, 0.105F,
                    legR, legG, legB, ambientLight, alpha);
        } else {
            addBox(poseStack, outParts, tmp, -0.115F, -0.75F, -0.115F, 0.115F, 0.0F, 0.115F,
                    legR, legG, legB, ambientLight, alpha);
        }
        poseStack.popPose();

        // 2. 右腿（-X 侧，clampedLeg > 0 时右腿后摆 -> 绕 +X 旋 +clampedLeg）
        poseStack.pushPose();
        poseStack.translate(-0.125F, 0.75F, 0.0F);
        poseStack.mulPose(Axis.XP.rotation(clampedLeg));
        if (isAnime) {
            addBox(poseStack, outParts, tmp, -0.095F, -0.75F, -0.105F, 0.095F, 0.0F, 0.105F,
                    legR, legG, legB, ambientLight, alpha);
        } else {
            addBox(poseStack, outParts, tmp, -0.115F, -0.75F, -0.115F, 0.115F, 0.0F, 0.115F,
                    legR, legG, legB, ambientLight, alpha);
        }
        poseStack.popPose();

        // 3. 骨盆 / 百褶裙外扩剪影（anime 拥有极具辨识度的深炭灰 A 字裙摆）
        poseStack.pushPose();
        poseStack.translate(0.0F, 0.75F, 0.0F);
        if (isAnime) {
            addBox(poseStack, outParts, tmp, -0.265F, -0.24F, -0.175F, 0.265F, 0.05F, 0.175F,
                    skirtR, skirtG, skirtB, ambientLight, alpha);
        } else {
            addBox(poseStack, outParts, tmp, -0.24F, -0.08F, -0.125F, 0.24F, 0.06F, 0.125F,
                    skirtR, skirtG, skirtB, ambientLight, alpha);
        }
        poseStack.popPose();

        // ==================== 上半身层级（以骨盆 y=0.75 为枢轴随 torsoPitchDeg 俯仰） ====================
        poseStack.pushPose();
        poseStack.translate(0.0F, 0.75F, 0.0F);
        // torsoPitchDeg < 0 表示前倾；在 +Z 为前的局部坐标系中绕 +X 旋 -torsoPitchDeg 向前倾
        poseStack.mulPose(Axis.XP.rotationDegrees(-clampedTorsoPitch));

        // 4. 躯干
        if (isAnime) {
            addBox(poseStack, outParts, tmp, -0.215F, 0.02F, -0.115F, 0.215F, 0.75F, 0.115F,
                    torsoR, torsoG, torsoB, ambientLight, alpha);
        } else {
            addBox(poseStack, outParts, tmp, -0.25F, 0.0F, -0.125F, 0.25F, 0.75F, 0.125F,
                    torsoR, torsoG, torsoB, ambientLight, alpha);
        }

        // 5. 左臂（+X 侧肩枢轴）
        poseStack.pushPose();
        poseStack.translate(isAnime ? 0.30F : 0.34F, 0.69F, 0.0F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(4.5F));
        poseStack.mulPose(Axis.XP.rotation(-clampedArm));
        addBox(poseStack, outParts, tmp, -0.085F, -0.68F, -0.095F, 0.085F, 0.05F, 0.095F,
                armR, armG, armB, ambientLight, alpha);
        poseStack.popPose();

        // 6. 右臂（-X 侧肩枢轴）
        poseStack.pushPose();
        poseStack.translate(isAnime ? -0.30F : -0.34F, 0.69F, 0.0F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(-4.5F));
        poseStack.mulPose(Axis.XP.rotation(clampedArm));
        addBox(poseStack, outParts, tmp, -0.085F, -0.68F, -0.095F, 0.085F, 0.05F, 0.095F,
                armR, armG, armB, ambientLight, alpha);
        poseStack.popPose();

        // 7. 头部主体
        if (isAnime) {
            addBox(poseStack, outParts, tmp, -0.22F, 0.76F, -0.22F, 0.22F, 1.23F, 0.22F,
                    headR, headG, headB, ambientLight, alpha);

            // 8. 动漫发冠与后脑长发轮廓（随内置/外置模型发色自适应，正面保留柔和肤色轮廓）
            addBox(poseStack, outParts, tmp, -0.26F, 0.68F, -0.275F, 0.26F, 1.28F, 0.155F,
                    hairR, hairG, hairB, ambientLight, alpha);

            // 9. 内层长发尾（远距辨识轮廓）
            addBox(poseStack, outParts, tmp, -0.225F, 0.53F, -0.255F, 0.225F, 0.71F, -0.075F,
                    hairR * 0.85F, hairG * 0.92F, Math.min(1.0F, hairB * 1.02F), ambientLight, alpha);

            // 10. 侧马尾轮廓（随发色联动）
            poseStack.pushPose();
            poseStack.translate(0.26F, 1.18F, -0.04F);
            poseStack.mulPose(Axis.ZP.rotationDegrees(18.0F));
            poseStack.mulPose(Axis.XP.rotationDegrees(12.0F));
            addBox(poseStack, outParts, tmp, -0.06F, -0.46F, -0.10F, 0.11F, 0.08F, 0.09F,
                    hairR, hairG, hairB, ambientLight, alpha);
            poseStack.popPose();
        } else {
            addBox(poseStack, outParts, tmp, -0.25F, 0.75F, -0.25F, 0.25F, 1.25F, 0.25F,
                    headR, headG, headB, ambientLight, alpha);

            // 8. 白模肩部横向强化条
            addBox(poseStack, outParts, tmp, -0.27F, 0.62F, -0.14F, 0.27F, 0.76F, 0.14F,
                    0.44F, 0.62F, 0.72F, ambientLight, alpha);

            // 9. 正面青灰目镜带（远距清晰辨识面向方向）
            addBox(poseStack, outParts, tmp, -0.255F, 0.96F, 0.21F, 0.255F, 1.08F, 0.265F,
                    0.45F, 0.78F, 0.88F, ambientLight, alpha);
        }

        poseStack.popPose();
    }

    private static void addBox(
            PoseStack poseStack,
            List<BoxPart> outParts,
            Vector3f tmp,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float baseR, float baseG, float baseB,
            float ambientLight,
            float alpha
    ) {
        Matrix4f mat = new Matrix4f(poseStack.last().pose());
        float cx = 0.5F * (x0 + x1);
        float cy = 0.5F * (y0 + y1);
        float cz = 0.5F * (z0 + z1);
        mat.transformPosition(cx, cy, cz, tmp);
        float camDistSq = tmp.x * tmp.x + tmp.y * tmp.y + tmp.z * tmp.z;

        outParts.add(new BoxPart(
                mat,
                x0, y0, z0, x1, y1, z1,
                baseR * ambientLight,
                baseG * ambientLight,
                baseB * ambientLight,
                alpha,
                camDistSq
        ));
    }

    /**
     * 以严格朝外逆时针（CCW）绕序绘制 6 个面，并在每面微调立体明暗后再与当前雾色按指数空气透视混合。
     */
    private static void emitShadedBox(
            BufferBuilder buf,
            BoxPart p,
            float haze,
            float fogR, float fogG, float fogB
    ) {
        Matrix4f m = p.matrix();
        float x0 = p.x0(), y0 = p.y0(), z0 = p.z0();
        float x1 = p.x1(), y1 = p.y1(), z1 = p.z1();
        float r = p.r(), g = p.g(), b = p.b(), a = p.a();

        // +Z Front (CCW from outside)
        emitQuad(buf, m,
                x0, y0, z1,
                x1, y0, z1,
                x1, y1, z1,
                x0, y1, z1,
                r, g, b, a, SHADE_FRONT, haze, fogR, fogG, fogB);

        // -Z Back (CCW from outside)
        emitQuad(buf, m,
                x1, y0, z0,
                x0, y0, z0,
                x0, y1, z0,
                x1, y1, z0,
                r, g, b, a, SHADE_BACK, haze, fogR, fogG, fogB);

        // +X Left (CCW from outside)
        emitQuad(buf, m,
                x1, y0, z1,
                x1, y0, z0,
                x1, y1, z0,
                x1, y1, z1,
                r, g, b, a, SHADE_LEFT, haze, fogR, fogG, fogB);

        // -X Right (CCW from outside)
        emitQuad(buf, m,
                x0, y0, z0,
                x0, y0, z1,
                x0, y1, z1,
                x0, y1, z0,
                r, g, b, a, SHADE_RIGHT, haze, fogR, fogG, fogB);

        // +Y Top (CCW from outside)
        emitQuad(buf, m,
                x0, y1, z1,
                x1, y1, z1,
                x1, y1, z0,
                x0, y1, z0,
                r, g, b, a, SHADE_TOP, haze, fogR, fogG, fogB);

        // -Y Bottom (CCW from outside)
        emitQuad(buf, m,
                x0, y0, z0,
                x1, y0, z0,
                x1, y0, z1,
                x0, y0, z1,
                r, g, b, a, SHADE_BOTTOM, haze, fogR, fogG, fogB);
    }

    private static void emitQuad(
            BufferBuilder buf,
            Matrix4f mat,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz,
            float baseR, float baseG, float baseB, float alpha,
            float faceShade,
            float haze,
            float fogR, float fogG, float fogB
    ) {
        float sr = Mth.clamp(baseR * faceShade, 0.0F, 1.0F);
        float sg = Mth.clamp(baseG * faceShade, 0.0F, 1.0F);
        float sb = Mth.clamp(baseB * faceShade, 0.0F, 1.0F);

        float fr = Mth.lerp(haze, sr, fogR);
        float fg = Mth.lerp(haze, sg, fogG);
        float fb = Mth.lerp(haze, sb, fogB);

        buf.vertex(mat, ax, ay, az).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, bx, by, bz).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, cx, cy, cz).color(fr, fg, fb, alpha).endVertex();
        buf.vertex(mat, dx, dy, dz).color(fr, fg, fb, alpha).endVertex();
    }
}
