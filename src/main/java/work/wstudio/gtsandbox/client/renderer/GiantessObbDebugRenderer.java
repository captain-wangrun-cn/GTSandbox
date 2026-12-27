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

/**
 * 在玩家按下 F3+B 开启碰撞箱调试模式时，绘制巨大娘全身 12 块真·3D 旋转 OBB 线框：
 * - 青色：头顶与左右肩台（高优先级观景/站立承托面）
 * - 亮绿色：躯干与可旋转四肢刚体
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
            for (OrientedBox obb : rig.getCurrentBoxes()) {
                boolean highlight = obb.region == OrientedBox.BodyRegion.HEAD
                        || obb.region == OrientedBox.BodyRegion.SHOULDER;
                float r = highlight ? 0.15F : 0.25F;
                float g = highlight ? 0.95F : 1.00F;
                float b = highlight ? 1.00F : 0.35F;

                Vec3[] c = obb.computeWorldCorners();
                for (int[] edge : BOX_EDGES) {
                    Vec3 a = c[edge[0]];
                    Vec3 d = c[edge[1]];
                    float nx = (float) (d.x - a.x);
                    float ny = (float) (d.y - a.y);
                    float nz = (float) (d.z - a.z);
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
                    consumer.vertex(mat4, (float) a.x, (float) a.y, (float) a.z)
                            .color(r, g, b, 0.92F)
                            .normal(mat3, nx, ny, nz)
                            .endVertex();
                    consumer.vertex(mat4, (float) d.x, (float) d.y, (float) d.z)
                            .color(r, g, b, 0.92F)
                            .normal(mat3, nx, ny, nz)
                            .endVertex();
                }
            }
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.lines());
    }
}
