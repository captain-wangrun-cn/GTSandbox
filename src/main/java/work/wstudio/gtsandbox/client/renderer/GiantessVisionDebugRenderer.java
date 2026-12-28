package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * 巨娘真实视觉视锥 F3+B 调试线框渲染器：
 * <ul>
 *   <li>淡青色：外圈余光梯台（PERIPHERAL）；</li>
 *   <li>明黄色：中央专注视锥（FOCAL）；</li>
 *   <li>青白色：近裁面锚框与双眼原点十字；</li>
 *   <li>亮橙红/红色：双眼到当前关注目标（或脚下风险目标）的真实视线；</li>
 *   <li>闭眼或蜷缩睡眠时自动淡化线框并隐藏强注视线。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessVisionDebugRenderer {

    /** 调试视锥渲染开关（默认随 F3+B 联动开启，也可由指令实时开关） */
    public static volatile boolean debugVisible = true;

    /**
     * 可选外部关注目标提供器（供主代理后续将服务端权威 LookAt 目标或同步数据直连到此渲染器）。
     */
    @Nullable
    public static volatile Function<GiantessDummyEntity, @Nullable Vec3> focusTargetProvider = null;

    /** 客户端视线预览的地形射线命中容差平方 */
    private static final double LOS_TOLERANCE_SQ = 0.35D;

    /** 客户端视线预览最多执行遮挡检测的候选数 */
    private static final int MAX_CLIENT_LOS_CHECKS = 6;

    private record PreviewSightTarget(Vec3 worldPos, boolean underfootDanger) {
    }

    private record ClientSightCandidate(Vec3 samplePos, int score, boolean underfootDanger) {
    }

    private GiantessVisionDebugRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        if (!debugVisible || !GiantessVisionSystem.enabled) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !mc.getEntityRenderDispatcher().shouldRenderHitBoxes()) {
            return;
        }

        float partialTick = event.getPartialTick();
        Vec3 cam = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = null;
        Matrix4f mat4 = null;
        Matrix3f mat3 = null;

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            if (consumer == null) {
                poseStack.pushPose();
                poseStack.translate(-cam.x, -cam.y, -cam.z);
                mat4 = poseStack.last().pose();
                mat3 = poseStack.last().normal();
                consumer = buffers.getBuffer(RenderType.lines());
            }

            GiantessVisionSystem.FrustumGeometry frustum =
                    GiantessVisionSystem.computeFrustumGeometry(giantess, partialTick);
            boolean eyesClosed = giantess.areEyesClosed()
                    || giantess.getPosture() == GiantessDummyEntity.POSTURE_CURL_SLEEP;

            renderGiantessFrustum(mc.level, giantess, frustum, eyesClosed, consumer, mat4, mat3);
        }

        if (consumer != null) {
            poseStack.popPose();
            buffers.endBatch(RenderType.lines());
        }
    }

    private static void renderGiantessFrustum(Level level,
                                              GiantessDummyEntity giantess,
                                              GiantessVisionSystem.FrustumGeometry frustum,
                                              boolean eyesClosed,
                                              VertexConsumer consumer,
                                              Matrix4f mat4,
                                              Matrix3f mat3) {
        float alphaMul = eyesClosed ? 0.28F : 1.0F;
        Vec3 eye = frustum.eyePos();
        Vec3[] near = frustum.nearCorners();
        Vec3[] farP = frustum.farPeripheralCorners();
        Vec3[] nearF = frustum.nearFocalCorners();
        Vec3[] farF = frustum.farFocalCorners();

        // 1. 外圈余光梯台（淡青色）
        float pr = 0.22F;
        float pg = 0.92F;
        float pb = 0.96F;
        float pa = 0.56F * alphaMul;
        drawQuadLoop(consumer, mat4, mat3, farP, pr, pg, pb, pa);
        for (int i = 0; i < 4; i++) {
            drawLine(consumer, mat4, mat3, near[i], farP[i], pr, pg, pb, pa);
            drawLine(consumer, mat4, mat3, eye, near[i], 0.48F, 0.98F, 1.00F, 0.72F * alphaMul);
        }

        // 2. 近裁面框（高亮青白色，直观展示视锥起点与双眼锚点）
        drawQuadLoop(consumer, mat4, mat3, near, 0.74F, 1.00F, 1.00F, 0.92F * alphaMul);
        drawCrossMarker(consumer, mat4, mat3, eye, Math.max(0.18D, giantess.getGiantessScale() * 0.028D),
                0.85F, 1.00F, 1.00F, 0.95F * alphaMul);

        // 3. 中央专注视锥（明黄色）
        float fr = 1.00F;
        float fg = 0.92F;
        float fb = 0.18F;
        float fa = 0.86F * alphaMul;
        drawQuadLoop(consumer, mat4, mat3, nearF, fr, fg, fb, fa);
        drawQuadLoop(consumer, mat4, mat3, farF, fr, fg, fb, fa);
        for (int i = 0; i < 4; i++) {
            drawLine(consumer, mat4, mat3, nearF[i], farF[i], fr, fg, fb, fa);
        }

        if (eyesClosed) {
            return;
        }

        // 4. 双眼到关注目标的视线（优先外部注入目标，否则执行轻量化客户端视锥预览）
        PreviewSightTarget target = resolveSightTarget(level, giantess, frustum);
        if (target != null) {
            boolean danger = target.underfootDanger();
            float lr = 1.00F;
            float lg = danger ? 0.22F : 0.48F;
            float lb = danger ? 0.28F : 0.22F;
            float la = 0.96F;
            drawLine(consumer, mat4, mat3, eye, target.worldPos(), lr, lg, lb, la);
            double markerRadius = Math.max(0.32D, eye.distanceTo(target.worldPos()) * 0.015D);
            drawCrossMarker(consumer, mat4, mat3, target.worldPos(), markerRadius, lr, lg, lb, la);
        } else {
            double axisLen = Math.min(frustum.farDist() * 0.45D, Math.max(8.0D, giantess.getGiantessScale() * 1.4D));
            Vec3 axisEnd = eye.add(frustum.forward().scale(axisLen));
            drawLine(consumer, mat4, mat3, eye, axisEnd, 0.56F, 0.80F, 1.00F, 0.60F);
        }
    }

    @Nullable
    private static PreviewSightTarget resolveSightTarget(Level level,
                                                         GiantessDummyEntity giantess,
                                                         GiantessVisionSystem.FrustumGeometry frustum) {
        Function<GiantessDummyEntity, @Nullable Vec3> provider = focusTargetProvider;
        if (provider != null) {
            Vec3 provided = provider.apply(giantess);
            if (provided != null) {
                return new PreviewSightTarget(provided, isUnderfootPoint(giantess, provided));
            }
        }

        if (!(level instanceof ClientLevel clientLevel)) {
            return null;
        }

        Entity grabbed = giantess.getGrabbedEntity();
        List<ClientSightCandidate> candidates = new ArrayList<>();

        for (Entity candidate : clientLevel.entitiesForRendering()) {
            if (!(candidate instanceof LivingEntity living)
                    || living == giantess
                    || living == grabbed
                    || !living.isAlive()
                    || living.isSpectator()
                    || living.isInvisible()) {
                continue;
            }
            Vec3 samplePos = living instanceof Player
                    ? living.getEyePosition()
                    : living.position().add(0.0D, living.getBbHeight() * 0.5D, 0.0D);
            GiantessVisionSystem.VisionZone zone = frustum.classifyPoint(samplePos);
            if (zone == GiantessVisionSystem.VisionZone.NONE) {
                continue;
            }
            boolean underfoot = isUnderfootPoint(giantess, living.position());
            int score = (living instanceof Player ? 500 : 100)
                    + (underfoot ? 400 : 0)
                    + (zone == GiantessVisionSystem.VisionZone.FOCAL ? 120 : 0)
                    - (int) Math.min(200.0D, frustum.eyePos().distanceTo(samplePos));
            candidates.add(new ClientSightCandidate(samplePos, score, underfoot));
        }

        candidates.sort(Comparator.comparingInt(ClientSightCandidate::score).reversed());
        int losBudget = Math.min(MAX_CLIENT_LOS_CHECKS, candidates.size());
        for (int i = 0; i < losBudget; i++) {
            ClientSightCandidate cand = candidates.get(i);
            if (isClientLineClear(level, giantess, frustum.eyePos(), cand.samplePos())) {
                return new PreviewSightTarget(cand.samplePos(), cand.underfootDanger());
            }
        }
        return null;
    }

    private static boolean isUnderfootPoint(GiantessDummyEntity giantess, Vec3 pos) {
        float scale = giantess.getGiantessScale();
        double radius = Math.max(2.6D, scale * 0.58D);
        double dx = pos.x - giantess.getX();
        double dz = pos.z - giantess.getZ();
        return dx * dx + dz * dz <= radius * radius
                && pos.y >= giantess.getY() - 2.0D
                && pos.y <= giantess.getY() + Math.max(3.5D, scale * 0.45D);
    }

    private static boolean isClientLineClear(Level level, GiantessDummyEntity giantess, Vec3 eyePos, Vec3 targetPos) {
        BlockHitResult hit = level.clip(new ClipContext(
                eyePos, targetPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, giantess));
        if (hit.getType() == HitResult.Type.MISS) {
            return true;
        }
        return hit.getLocation().distanceToSqr(targetPos) <= LOS_TOLERANCE_SQ;
    }

    private static void drawQuadLoop(VertexConsumer consumer, Matrix4f mat4, Matrix3f mat3,
                                     Vec3[] corners, float r, float g, float b, float a) {
        drawLine(consumer, mat4, mat3, corners[0], corners[1], r, g, b, a);
        drawLine(consumer, mat4, mat3, corners[1], corners[2], r, g, b, a);
        drawLine(consumer, mat4, mat3, corners[2], corners[3], r, g, b, a);
        drawLine(consumer, mat4, mat3, corners[3], corners[0], r, g, b, a);
    }

    private static void drawCrossMarker(VertexConsumer consumer, Matrix4f mat4, Matrix3f mat3,
                                        Vec3 center, double radius, float r, float g, float b, float a) {
        drawLine(consumer, mat4, mat3,
                center.add(-radius, 0.0D, 0.0D), center.add(radius, 0.0D, 0.0D), r, g, b, a);
        drawLine(consumer, mat4, mat3,
                center.add(0.0D, -radius, 0.0D), center.add(0.0D, radius, 0.0D), r, g, b, a);
        drawLine(consumer, mat4, mat3,
                center.add(0.0D, 0.0D, -radius), center.add(0.0D, 0.0D, radius), r, g, b, a);
    }

    private static void drawLine(VertexConsumer consumer, Matrix4f mat4, Matrix3f mat3,
                                 Vec3 p0, Vec3 p1, float r, float g, float b, float a) {
        float nx = (float) (p1.x - p0.x);
        float ny = (float) (p1.y - p0.y);
        float nz = (float) (p1.z - p0.z);
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0E-5F) {
            nx /= len;
            ny /= len;
            nz /= len;
        } else {
            nx = 0.0F;
            ny = 1.0F;
            nz = 0.0F;
        }
        consumer.vertex(mat4, (float) p0.x, (float) p0.y, (float) p0.z)
                .color(r, g, b, a)
                .normal(mat3, nx, ny, nz)
                .endVertex();
        consumer.vertex(mat4, (float) p1.x, (float) p1.y, (float) p1.z)
                .color(r, g, b, a)
                .normal(mat3, nx, ny, nz)
                .endVertex();
    }
}
