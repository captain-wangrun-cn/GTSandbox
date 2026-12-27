package work.wstudio.gtsandbox.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.List;

/**
 * 巨大娘 F3+B 统一判定箱调试渲染器（原版突兀中轴白柱与旧 21 个轴对齐子部件已彻底移除）：
 * - 全身 12 块真·3D 旋转 OBB（按 partialTick 平滑内插，与实体碰撞/站立携带/箭矢受击/准星交互 100% 一致）：
 *   - 青色：头部与左右肩台（高优先级观景/站立承托面）
 *   - 亮绿色：躯干与四肢刚体
 * - 蓝色短视线箭头：直接从真实旋转后的头部 OBB 正面中心引出，准确指示当前视线方向（躺/睡也贴合真实头部）。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessObbDebugRenderer {

    private static final int[][] BOX_EDGES = {
            {0, 1}, {2, 3}, {4, 5}, {6, 7},
            {0, 2}, {1, 3}, {4, 6}, {5, 7},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private GiantessObbDebugRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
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
        VertexConsumer consumer = buffers.getBuffer(RenderType.lines());

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat4 = poseStack.last().pose();
        Matrix3f mat3 = poseStack.last().normal();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
                continue;
            }
            GiantessObbRig rig = giantess.getObbRig();
            if (!rig.isInitialized()) {
                continue;
            }
            List<OrientedBox> currBoxes = rig.getCurrentBoxes();
            List<OrientedBox> prevBoxes = rig.getPreviousBoxes();
            boolean canLerp = prevBoxes.size() == currBoxes.size();

            for (int i = 0; i < currBoxes.size(); i++) {
                OrientedBox curr = currBoxes.get(i);
                OrientedBox prev = canLerp ? prevBoxes.get(i) : curr;

                boolean highlight = curr.region == OrientedBox.BodyRegion.HEAD
                        || curr.region == OrientedBox.BodyRegion.SHOULDER;
                float r = highlight ? 0.10F : 0.22F;
                float g = highlight ? 0.95F : 1.00F;
                float b = highlight ? 1.00F : 0.42F;
                float a = highlight ? 0.96F : 0.90F;

                Vec3[] cCurr = curr.computeWorldCorners();
                Vec3[] cDraw;
                if (canLerp && prev != curr) {
                    Vec3[] cPrev = prev.computeWorldCorners();
                    cDraw = new Vec3[8];
                    for (int k = 0; k < 8; k++) {
                        cDraw[k] = cPrev[k].lerp(cCurr[k], partialTick);
                    }
                } else {
                    cDraw = cCurr;
                }

                for (int[] edge : BOX_EDGES) {
                    drawLine(consumer, mat4, mat3, cDraw[edge[0]], cDraw[edge[1]], r, g, b, a);
                }

                // 在真实旋转后的头部 OBB 正前方画出简短蓝线指示真实视线方向（取代原版半空红框/蓝线）
                if (curr.region == OrientedBox.BodyRegion.HEAD) {
                    Vec3 headCenter = prev.center.lerp(curr.center, partialTick);
                    Vec3 forward = prev.axisZ.scale(-1.0D).lerp(curr.axisZ.scale(-1.0D), partialTick);
                    if (forward.lengthSqr() > 1.0E-6D) {
                        forward = forward.normalize();
                        double sightLen = Math.max(1.5D, giantess.getGiantessScale() * 0.32D);
                        Vec3 eyeOrigin = headCenter.add(forward.scale(curr.hz));
                        Vec3 eyeTip = eyeOrigin.add(forward.scale(sightLen));
                        drawLine(consumer, mat4, mat3, eyeOrigin, eyeTip, 0.18F, 0.52F, 1.00F, 0.95F);
                    }
                }
            }
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.lines());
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
