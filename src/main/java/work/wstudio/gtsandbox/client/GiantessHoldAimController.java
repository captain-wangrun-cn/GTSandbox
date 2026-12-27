package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessMacroLocomotion;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.network.ModNetwork;

/**
 * 玩家被巨娘捧在掌心时的【双击右键 -> 滚轮切换放到/丢向 -> 视角选点 + 长按右键确认】交互控制器：
 * - 被握在掌心（{@code GRAB_HOLDING}）时：
 *   1. 双击右键（600ms 内按两次右键）：进入目标选择模式；
 *   2. 鼠标滚轮：实时在【温柔放到目标位置】与【蓄力丢向目标位置】之间切换；
 *   3. 视角瞄准世界中任意地面/屋顶/方向，3D 世界同步渲染青绿落点光环（放到）或金橙预测弹道弧线（丢向）；
 *   4. 长按右键 0.75 秒（15 ticks）充满确认进度条，巨娘立刻走过去把你温柔放下，或拉臂蓄力将你精准抛过去！
 *   5. 按左键可随时取消瞄准模式（仍留在掌心），按 Shift 可直接挣脱。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessHoldAimController {

    private static final long DOUBLE_CLICK_WINDOW_MS = 620L;
    private static final int CONFIRM_HOLD_TICKS = 15;
    private static final double MAX_AIM_DISTANCE = 180.0D;

    private static boolean aimMode = false;
    private static boolean throwMode = false; // false = 温柔放到, true = 蓄力丢向
    private static long lastRightClickMs = 0L;
    private static int confirmHoldTicks = 0;
    private static int hudRefreshCooldown = 0;
    @Nullable
    private static Vec3 currentAimTarget = null;

    private GiantessHoldAimController() {
    }

    public static boolean isInAimMode() {
        return aimMode;
    }

    @Nullable
    private static GiantessDummyEntity findHoldingGiantess(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return null;
        }
        Player player = mc.player;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof GiantessDummyEntity g && g.isAlive()
                    && g.getGrabState() == GiantessDummyEntity.GRAB_HOLDING
                    && g.getGrabbedEntity() == player) {
                return g;
            }
        }
        return null;
    }

    private static void resetState() {
        aimMode = false;
        confirmHoldTicks = 0;
        currentAimTarget = null;
        hudRefreshCooldown = 0;
    }

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) {
            return;
        }
        GiantessDummyEntity holder = findHoldingGiantess(mc);
        if (holder == null) {
            return;
        }
        // 手持控制终端时不拦截终端功能
        if (mc.player.getMainHandItem().getItem() instanceof GiantessControllerItem) {
            return;
        }

        if (event.isUseItem()) {
            event.setCanceled(true);
            event.setSwingHand(false);

            if (!aimMode) {
                long now = System.currentTimeMillis();
                if (now - lastRightClickMs <= DOUBLE_CLICK_WINDOW_MS) {
                    aimMode = true;
                    throwMode = false;
                    confirmHoldTicks = 0;
                    lastRightClickMs = 0L;
                    mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.75F, 1.25F);
                    showModeBanner(mc.player, holder);
                } else {
                    lastRightClickMs = now;
                    mc.player.displayClientMessage(
                            Component.literal("§e[掌心交互] 再按一次右键进入【放到 / 丢向】选点模式（按 Shift 挣脱）"), true);
                }
            }
            return;
        }

        if (event.isAttack() && aimMode) {
            event.setCanceled(true);
            event.setSwingHand(false);
            resetState();
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.6F, 0.75F);
            mc.player.displayClientMessage(Component.literal("§7[掌心交互] 已退出选点模式"), true);
        }
    }

    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (!aimMode) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            return;
        }
        GiantessDummyEntity holder = findHoldingGiantess(mc);
        if (holder == null) {
            resetState();
            return;
        }
        if (Math.abs(event.getScrollDelta()) > 1.0E-4D) {
            event.setCanceled(true);
            throwMode = !throwMode;
            confirmHoldTicks = 0;
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.7F, throwMode ? 1.35F : 0.95F);
            showModeBanner(mc.player, holder);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        GiantessDummyEntity holder = findHoldingGiantess(mc);
        if (holder == null || mc.screen != null) {
            if (aimMode) {
                resetState();
            }
            return;
        }
        if (!aimMode) {
            return;
        }

        // 实时用玩家视角射线计算目标点（放到模式自动贴地，丢向模式可指地也可指空中抛物方向）
        currentAimTarget = sampleAimTarget(mc.level, mc.player, holder, throwMode);

        if (mc.options.keyUse.isDown() && currentAimTarget != null) {
            confirmHoldTicks++;
            float progress = Mth.clamp((float) confirmHoldTicks / CONFIRM_HOLD_TICKS, 0.0F, 1.0F);
            showChargeBar(mc.player, progress);

            if (confirmHoldTicks >= CONFIRM_HOLD_TICKS) {
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGrabAimConfirmPacket(
                        holder.getId(),
                        throwMode,
                        currentAimTarget.x,
                        currentAimTarget.y,
                        currentAimTarget.z
                ));
                mc.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.75F, throwMode ? 1.15F : 0.95F);
                resetState();
            }
        } else {
            if (confirmHoldTicks > 0) {
                confirmHoldTicks = Math.max(0, confirmHoldTicks - 2);
                if (confirmHoldTicks == 0) {
                    showModeBanner(mc.player, holder);
                }
            } else {
                if (hudRefreshCooldown <= 0) {
                    showModeBanner(mc.player, holder);
                    hudRefreshCooldown = 10;
                } else {
                    hudRefreshCooldown--;
                }
            }
        }
    }

    private static Vec3 sampleAimTarget(Level level, Player player, GiantessDummyEntity holder, boolean isThrow) {
        Vec3 eye = player.getEyePosition(1.0F);
        Vec3 look = player.getLookAngle();
        double maxRange = isThrow ? Math.min(130.0D, 45.0D + holder.getGiantessScale() * 2.2D) : MAX_AIM_DISTANCE;
        Vec3 end = eye.add(look.scale(maxRange));

        BlockHitResult hit = level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.BLOCK) {
            Vec3 loc = hit.getLocation();
            if (!isThrow) {
                // 温柔放到：略微贴上方块顶面，避免卡入侧墙
                return new Vec3(loc.x, loc.y + 0.05D, loc.z);
            }
            return loc;
        }
        // 未命中方块（例如瞄向远方天空/海面）
        double fallbackDist = isThrow
                ? Mth.clamp(28.0D + holder.getGiantessScale() * 1.4D, 28.0D, 95.0D)
                : Mth.clamp(24.0D + holder.getGiantessScale() * 1.2D, 24.0D, 80.0D);
        Vec3 airPt = eye.add(look.scale(fallbackDist));
        if (!isThrow) {
            double groundY = GiantessMacroLocomotion.sampleFootSurfaceY(
                    level, airPt.x, airPt.z, holder.getY(), holder.getGiantessScale());
            return new Vec3(airPt.x, groundY, airPt.z);
        }
        return airPt;
    }

    private static void showModeBanner(Player player, GiantessDummyEntity holder) {
        String distText = "";
        if (currentAimTarget != null) {
            double d = currentAimTarget.distanceTo(holder.position());
            distText = String.format(" §7(约 %.0f 格)", d);
        }
        String modeLabel = throwMode
                ? "§6▶ 蓄力丢向这里 §8/ 温柔放到"
                : "§a▶ 温柔放到这里 §8/ 蓄力丢向";
        player.displayClientMessage(Component.literal(
                modeLabel + distText + " §f| 滚轮切换 · 长按右键确认 · 左键取消"), true);
    }

    private static void showChargeBar(Player player, float progress) {
        int filled = Math.round(progress * 10.0F);
        StringBuilder bar = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            bar.append(i < filled ? "█" : "░");
        }
        String prefix = throwMode ? "§6[确认蓄力丢向] " : "§a[确认走去放到] ";
        player.displayClientMessage(Component.literal(
                prefix + bar + String.format(" %d%%", Math.round(progress * 100.0F))), true);
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES || !aimMode || currentAimTarget == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        GiantessDummyEntity holder = findHoldingGiantess(mc);
        if (holder == null || mc.player == null) {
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

        float chargeT = Mth.clamp((float) confirmHoldTicks / CONFIRM_HOLD_TICKS, 0.0F, 1.0F);
        float pulse = 0.85F + 0.15F * Mth.sin((mc.player.tickCount + event.getPartialTick()) * 0.25F);
        Vec3 target = currentAimTarget;

        if (!throwMode) {
            // ==================== 温柔放到预览：双层青绿落点光环 + 光柱 ====================
            float r = Mth.lerp(chargeT, 0.18F, 0.45F);
            float g = 1.00F;
            float b = Mth.lerp(chargeT, 0.72F, 0.35F);

            double outerRadius = Mth.lerp(chargeT, 1.65D, 0.95D) * pulse;
            drawHorizontalRing(consumer, mat4, mat3, target.x, target.y + 0.08D, target.z, outerRadius, 28, r, g, b, 0.95F);
            drawHorizontalRing(consumer, mat4, mat3, target.x, target.y + 0.12D, target.z, 0.55D, 16, 0.85F, 1.00F, 0.95F, 0.90F);
            // 垂直指引光柱 + 地面十字准星
            double pillarH = 2.6D + chargeT * 2.4D;
            drawLine(consumer, mat4, mat3, target.add(0, 0.08, 0), target.add(0, pillarH, 0), r, g, b, 0.90F);
            drawLine(consumer, mat4, mat3, target.add(-0.7, 0.1, 0), target.add(0.7, 0.1, 0), r, g, b, 0.85F);
            drawLine(consumer, mat4, mat3, target.add(0, 0.1, -0.7), target.add(0, 0.1, 0.7), r, g, b, 0.85F);
        } else {
            // ==================== 蓄力丢向预览：100% 同源物理弹道抛物线 + 橙金着陆环 ====================
            float r = 1.00F;
            float g = Mth.lerp(chargeT, 0.68F, 0.38F);
            float b = Mth.lerp(chargeT, 0.15F, 0.08F);

            Vec3 launchStart = holder.getRightGrabAnchorWorld().add(0.0D, 0.25D, 0.0D);
            Vec3 vel = GiantessDummyEntity.computeBallisticThrowVelocity(launchStart, target, holder.getGiantessScale());

            Vec3 simPos = launchStart;
            Vec3 simVel = vel;
            Vec3 landingPos = target;
            for (int step = 0; step < 65; step++) {
                Vec3 nextPos = simPos.add(simVel);
                // 严格匹配 Minecraft LivingEntity/Player 真实空中阻力（水平 0.91，垂直 (vy - 0.08) * 0.98）
                simVel = new Vec3(simVel.x * 0.91D, (simVel.y - 0.08D) * 0.98D, simVel.z * 0.91D);

                // 每隔一截画高亮点段，蓄力时拉满连贯实线！
                if (chargeT > 0.05F || step % 2 == 0) {
                    float fade = Mth.clamp(1.0F - step / 75.0F, 0.35F, 1.0F);
                    drawLine(consumer, mat4, mat3, simPos, nextPos, r, g, b, 0.95F * fade);
                }

                // 碰到方块即作为精确落点停止
                BlockPos bp = BlockPos.containing(nextPos);
                if (step >= 3 && mc.level != null && !mc.level.getBlockState(bp).getCollisionShape(mc.level, bp).isEmpty()) {
                    landingPos = nextPos;
                    break;
                }
                simPos = nextPos;
                landingPos = nextPos;
            }

            double ringR = Mth.lerp(chargeT, 2.0D, 1.15D) * pulse;
            drawHorizontalRing(consumer, mat4, mat3, landingPos.x, landingPos.y + 0.10D, landingPos.z, ringR, 28, r, g, b, 0.95F);
            drawHorizontalRing(consumer, mat4, mat3, landingPos.x, landingPos.y + 0.14D, landingPos.z, 0.60D, 16, 1.0F, 0.95F, 0.70F, 0.90F);
            drawLine(consumer, mat4, mat3, landingPos.add(0, 0.10, 0), landingPos.add(0, 2.2 + chargeT * 2.0, 0), r, g, b, 0.85F);
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private static void drawHorizontalRing(VertexConsumer consumer, Matrix4f mat4, Matrix3f mat3,
                                           double cx, double cy, double cz, double radius, int segments,
                                           float r, float g, float b, float a) {
        Vec3 prev = new Vec3(cx + radius, cy, cz);
        for (int i = 1; i <= segments; i++) {
            double ang = (Mth.TWO_PI * i) / segments;
            Vec3 cur = new Vec3(cx + Math.cos(ang) * radius, cy, cz + Math.sin(ang) * radius);
            drawLine(consumer, mat4, mat3, prev, cur, r, g, b, a);
            prev = cur;
        }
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
