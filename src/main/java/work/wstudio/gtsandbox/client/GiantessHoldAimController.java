package work.wstudio.gtsandbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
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
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.client.gui.SilverKeyIcons;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessMacroLocomotion;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.ArrayList;
import java.util.List;

/**
 * 玩家被巨娘捧在掌心时的【双击右键 -> 滚轮切换放到/丢向 -> 视角选点 + 长按左键确认】交互控制器：
 * - 被握在掌心（{@code GRAB_HOLDING}）时：
 *   1. 双击右键（620ms 内按两次右键）：进入目标选择模式；
 *   2. 鼠标滚轮：实时在【温柔放到目标位置】与【蓄力丢向目标位置】之间切换；
 *   3. 视角瞄准世界中任意地面/屋顶/方向，两种模式统一渲染加粗落点光环/光柱（仅颜色区分），丢向模式额外展示预览抛物线；
 *   4. 长按左键 0.75 秒（15 ticks）充满确认进度条，巨娘立刻走过去把你温柔放下，或拉臂蓄力将你精准抛过去！
 *   5. 按 Esc 取消瞄准模式（拦截暂停菜单，仍留在掌心），按 Shift 可直接挣脱。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessHoldAimController {

    private static final long DOUBLE_CLICK_WINDOW_MS = 620L;
    private static final int CONFIRM_HOLD_TICKS = 15;
    private static final double MAX_AIM_DISTANCE = 180.0D;

    private static boolean aimMode = false;
    private static boolean throwMode = false; // false = 温柔放到, true = 蓄力丢向
    private static boolean requireLeftRelease = false; // 防止进入选点时左键已按下导致误确认
    private static long lastRightClickMs = 0L;
    private static int confirmHoldTicks = 0;
    @Nullable
    private static Vec3 currentAimTarget = null;

    private GiantessHoldAimController() {
    }

    public static boolean isInAimMode() {
        return aimMode;
    }

    @Nullable
    private static GiantessDummyEntity findGrabbingGiantess(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return null;
        }
        Player player = mc.player;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess && giantess.isAlive()
                    && giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && giantess.getGrabbedEntity() == player) {
                return giantess;
            }
        }
        return null;
    }

    @Nullable
    private static GiantessDummyEntity findHoldingGiantess(Minecraft mc) {
        GiantessDummyEntity grabbing = findGrabbingGiantess(mc);
        if (grabbing != null && grabbing.getGrabState() == GiantessDummyEntity.GRAB_HOLDING) {
            return grabbing;
        }
        return null;
    }

    private static void resetState() {
        aimMode = false;
        requireLeftRelease = false;
        confirmHoldTicks = 0;
        currentAimTarget = null;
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
        // 手持（主手或副手）控制终端时不拦截终端功能
        if (mc.player.getMainHandItem().getItem() instanceof GiantessControllerItem
                || mc.player.getOffhandItem().getItem() instanceof GiantessControllerItem) {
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
                    requireLeftRelease = mc.options.keyAttack.isDown();
                    confirmHoldTicks = 0;
                    lastRightClickMs = 0L;
                    mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.75F, 1.25F);
                } else {
                    lastRightClickMs = now;
                }
            }
            return;
        }

        if (event.isAttack() && aimMode) {
            // 选点模式下屏蔽原版挥手/攻击/破坏方块，由长按左键接管蓄力确认
            event.setCanceled(true);
            event.setSwingHand(false);
        }
    }

    /**
     * 选点模式下按 Esc 时优先取消选点，不弹出暂停菜单。
     */
    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!aimMode || !(event.getScreen() instanceof PauseScreen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        event.setCanceled(true);
        resetState();
        if (mc.player != null) {
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.6F, 0.75F);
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

        boolean attackDown = mc.options.keyAttack.isDown();
        if (!attackDown) {
            requireLeftRelease = false;
        }

        if (attackDown && !requireLeftRelease && currentAimTarget != null) {
            confirmHoldTicks++;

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
        } else if (confirmHoldTicks > 0) {
            confirmHoldTicks = Math.max(0, confirmHoldTicks - 2);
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

    /**
     * 进入落点选择模式时隐藏屏幕正中央的原版十字准星，避免遮挡 3D 落点光环与抛物线预览。
     */
    @SubscribeEvent
    public static void onRenderCrosshair(RenderGuiOverlayEvent.Pre event) {
        if (event.getOverlay() != VanillaGuiOverlay.CROSSHAIR.type() || !aimMode) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.screen == null && findHoldingGiantess(mc) != null) {
            event.setCanceled(true);
        }
    }

    private record KeyHintRow(Component key, Component desc) {
    }

    /**
     * 被抓起来期间始终在屏幕右侧居中偏下展示清晰的半透明按键提示面板（不遮挡准星与快捷栏）。
     */
    @SubscribeEvent
    public static void onRenderKeyHintOverlay(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        GiantessDummyEntity grabber = findGrabbingGiantess(mc);
        if (grabber == null) {
            return;
        }

        int grabState = grabber.getGrabState();
        Font font = mc.font;
        List<KeyHintRow> rows = new ArrayList<>();
        String title;
        int accentColor;
        boolean showProgress = false;
        float progress = 0.0F;

        Component attackKey = SilverKeyIcons.keyCapForMapping(mc.options.keyAttack);
        Component useKey = SilverKeyIcons.keyCapForMapping(mc.options.keyUse);
        Component shiftKey = SilverKeyIcons.keyCapForMapping(mc.options.keyShift);

        if (grabState == GiantessDummyEntity.GRAB_HOLDING) {
            boolean holdingController = mc.player.getMainHandItem().getItem() instanceof GiantessControllerItem
                    || mc.player.getOffhandItem().getItem() instanceof GiantessControllerItem;
            if (aimMode) {
                title = throwMode ? "§6● 落点选择 · 蓄力丢向" : "§a● 落点选择 · 温柔放到";
                accentColor = throwMode ? 0xFFFFAA33 : 0xFF45E6A8;
                if (currentAimTarget != null) {
                    double dist = currentAimTarget.distanceTo(grabber.position());
                    rows.add(new KeyHintRow(
                            SilverKeyIcons.text("距离", ChatFormatting.AQUA),
                            SilverKeyIcons.text(String.format("约 %.0f 格", dist), ChatFormatting.WHITE)));
                }
                rows.add(new KeyHintRow(
                        SilverKeyIcons.mouseScroll(),
                        SilverKeyIcons.text("切换 放到 / 丢向", ChatFormatting.WHITE)));
                rows.add(new KeyHintRow(
                        SilverKeyIcons.holdKey(attackKey),
                        SilverKeyIcons.text(requireLeftRelease ? "先松开再长按确认" : "确认执行", ChatFormatting.WHITE)));
                rows.add(new KeyHintRow(
                        SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE),
                        SilverKeyIcons.text("取消选点", ChatFormatting.WHITE)));
                rows.add(new KeyHintRow(
                        shiftKey,
                        SilverKeyIcons.text("挣脱手掌", ChatFormatting.WHITE)));
                showProgress = confirmHoldTicks > 0;
                progress = Mth.clamp((float) confirmHoldTicks / CONFIRM_HOLD_TICKS, 0.0F, 1.0F);
            } else {
                title = "§e● 掌心互动";
                accentColor = 0xFFFFD866;
                rows.add(new KeyHintRow(
                        SilverKeyIcons.doubleTap(useKey),
                        SilverKeyIcons.text("进入 放到/丢向 选点", ChatFormatting.WHITE)));
                rows.add(new KeyHintRow(
                        shiftKey,
                        SilverKeyIcons.text("挣脱手掌", ChatFormatting.WHITE)));
                if (holdingController) {
                    rows.add(new KeyHintRow(
                            Component.empty().append(SilverKeyIcons.text("终端 ", ChatFormatting.AQUA)).append(useKey),
                            SilverKeyIcons.text("打开控制面板", ChatFormatting.WHITE)));
                    rows.add(new KeyHintRow(
                            Component.empty().append(SilverKeyIcons.text("终端 ", ChatFormatting.AQUA))
                                    .append(SilverKeyIcons.combo(shiftKey, useKey)),
                            SilverKeyIcons.text("执行快捷动作", ChatFormatting.WHITE)));
                }
            }
        } else {
            accentColor = 0xFF7FA6E8;
            title = switch (grabState) {
                case GiantessDummyEntity.GRAB_REACHING -> "§e● 正在伸手抓取...";
                case GiantessDummyEntity.GRAB_WALK_AND_PLACE -> "§a● 正在捧你前往落点...";
                case GiantessDummyEntity.GRAB_PLACING -> "§a● 正在温柔放下...";
                case GiantessDummyEntity.GRAB_PLACING_SHOULDER -> "§d● 正在放到肩膀上...";
                case GiantessDummyEntity.GRAB_WINDUP_THROW -> "§6● 正在蓄力抛出...";
                default -> "§b● 互动中";
            };
            if (grabState == GiantessDummyEntity.GRAB_WALK_AND_PLACE
                    || grabState == GiantessDummyEntity.GRAB_PLACING
                    || grabState == GiantessDummyEntity.GRAB_PLACING_SHOULDER) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.text("提示", ChatFormatting.AQUA),
                        SilverKeyIcons.text("请稍候动作完成", ChatFormatting.WHITE)));
            } else if (grabState == GiantessDummyEntity.GRAB_WINDUP_THROW) {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.text("提示", ChatFormatting.AQUA),
                        SilverKeyIcons.text("即将抛射起飞！", ChatFormatting.WHITE)));
            } else {
                rows.add(new KeyHintRow(
                        SilverKeyIcons.doubleTap(useKey),
                        SilverKeyIcons.text("抓稳后可进入选点", ChatFormatting.WHITE)));
            }
        }

        // 计算面板自适应宽高（右对齐、位于快捷栏上方偏下，避免遮挡中央视野）
        int keyColW = 0;
        int descColW = 0;
        for (KeyHintRow row : rows) {
            keyColW = Math.max(keyColW, font.width(row.key()));
            descColW = Math.max(descColW, font.width(row.desc()));
        }
        int contentW = Math.max(font.width(title), keyColW + 10 + descColW);
        int padX = 7;
        int padY = 6;
        int lineH = 14; // Silver 鼠标图标高 14px，留足行高防止上下贴边或重叠
        int boxW = contentW + padX * 2;
        int boxH = padY * 2 + 13 + rows.size() * lineH + (showProgress ? 8 : 0);

        int screenW = event.getWindow().getGuiScaledWidth();
        int screenH = event.getWindow().getGuiScaledHeight();
        int boxX = screenW - boxW - 10;
        int boxY = Math.max(10, screenH - boxH - 36);

        GuiGraphics graphics = event.getGuiGraphics();
        // 半透明深色卡片 + 左侧彩色强调条
        graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xB8141824);
        graphics.renderOutline(boxX, boxY, boxW, boxH, 0x904F5D7A);
        graphics.fill(boxX, boxY, boxX + 2, boxY + boxH, accentColor);

        int textX = boxX + padX;
        int textY = boxY + padY;
        graphics.drawString(font, title, textX, textY, 0xFFFFFF);
        textY += 13;

        for (KeyHintRow row : rows) {
            graphics.drawString(font, row.key(), textX, textY, 0xFFFFFF);
            graphics.drawString(font, row.desc(), textX + keyColW + 10, textY, 0xE6E6E6);
            textY += lineH;
        }

        if (showProgress) {
            int barX = textX;
            int barY = textY + 1;
            int barW = boxW - padX * 2;
            int barH = 5;
            graphics.fill(barX, barY, barX + barW, barY + barH, 0xAA262E40);
            int filledW = Math.round(barW * progress);
            if (filledW > 0) {
                graphics.fill(barX, barY, barX + filledW, barY + barH, accentColor);
            }
        }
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
        VertexConsumer consumer = buffers.getBuffer(RenderType.debugQuads());

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat4 = poseStack.last().pose();

        float chargeT = Mth.clamp((float) confirmHoldTicks / CONFIRM_HOLD_TICKS, 0.0F, 1.0F);
        float pulse = 0.88F + 0.12F * Mth.sin((mc.player.tickCount + event.getPartialTick()) * 0.25F);
        Vec3 target = currentAimTarget;

        // 1. 两种模式仅颜色不同（温柔放到：青绿；蓄力丢向：橙金）
        float r;
        float g;
        float b;
        float hiR;
        float hiG;
        float hiB;
        if (!throwMode) {
            r = Mth.lerp(chargeT, 0.18F, 0.45F);
            g = 1.00F;
            b = Mth.lerp(chargeT, 0.72F, 0.35F);
            hiR = 0.82F;
            hiG = 1.00F;
            hiB = 0.94F;
        } else {
            r = 1.00F;
            g = Mth.lerp(chargeT, 0.68F, 0.38F);
            b = Mth.lerp(chargeT, 0.15F, 0.08F);
            hiR = 1.00F;
            hiG = 0.94F;
            hiB = 0.68F;
        }

        // 2. 投掷模式额外渲染加粗的物理弹道预测抛物线（起点抬至玩家头顶上方，避免遮挡第一人称视野），并精确求解真实落点
        Vec3 markerPos = target;
        if (throwMode) {
            Vec3 playerPos = mc.player.getPosition(event.getPartialTick());
            Vec3 launchStart = playerPos.add(0.0D, mc.player.getBbHeight() + 0.65D, 0.0D);
            Vec3 vel = GiantessDummyEntity.computeBallisticThrowVelocity(launchStart, target, holder.getGiantessScale());

            Vec3 simPos = launchStart;
            Vec3 simVel = vel;
            // 最多模拟 200 ticks，避免远距离或高空抛射在空中提前截断导致落点环悬空
            for (int step = 0; step < 200; step++) {
                Vec3 nextPos = simPos.add(simVel);
                // 严格匹配 Minecraft LivingEntity/Player 真实空中阻力（水平 0.91，垂直 (vy - 0.08) * 0.98）
                simVel = new Vec3(simVel.x * 0.91D, (simVel.y - 0.08D) * 0.98D, simVel.z * 0.91D);

                Vec3 segEnd = nextPos;
                boolean hitBlock = false;
                if (step >= 3 && mc.level != null) {
                    BlockHitResult arcHit = mc.level.clip(new ClipContext(
                            simPos, nextPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
                    if (arcHit.getType() == HitResult.Type.BLOCK) {
                        segEnd = arcHit.getLocation();
                        // 若命中垂直侧壁，稍微沿法线外偏避免落点光环嵌入墙体
                        if (arcHit.getDirection().getAxis().isHorizontal()) {
                            markerPos = segEnd.add(Vec3.atLowerCornerOf(arcHit.getDirection().getNormal()).scale(0.12D));
                        } else {
                            markerPos = segEnd;
                        }
                        hitBlock = true;
                    }
                }

                // 距离自适应粗细，保证远端抛物线依然清晰连贯
                double segDist = cam.distanceTo(simPos.add(segEnd).scale(0.5D));
                double segDistScale = Mth.clamp(segDist / 22.0D, 1.0D, 3.2D);
                double arcHalfWidth = Mth.lerp(chargeT, 0.11D, 0.16D) * segDistScale;

                // 平时虚段、蓄力时连成粗实线
                if (chargeT > 0.05F || step % 2 == 0 || hitBlock) {
                    float fade = Mth.clamp(1.0F - step / 220.0F, 0.48F, 1.0F);
                    drawThickRibbonSegment(consumer, mat4, cam, simPos, segEnd,
                            arcHalfWidth, r, g, b, 0.92F * fade);
                }

                if (hitBlock) {
                    break;
                }
                simPos = nextPos;
                markerPos = nextPos;
            }
        }

        // 3. 两种模式共用同一套加粗落点特效（随相机距离轻微放大与抬升，根治远处变小与 Z-Fighting）
        double camDist = cam.distanceTo(markerPos);
        double radiusScale = Mth.clamp(camDist / 28.0D, 1.0D, 2.4D);
        double thickScale = Mth.clamp(camDist / 20.0D, 1.0D, 3.4D);
        double yLift = 0.08D + Math.min(0.45D, camDist * 0.004D);

        double outerRadius = Mth.lerp(chargeT, 1.85D, 1.05D) * pulse * radiusScale;
        double outerThickness = Mth.lerp(chargeT, 0.22D, 0.28D) * thickScale;
        double ringY = markerPos.y + yLift;

        drawThickHorizontalRing(consumer, mat4, markerPos.x, ringY, markerPos.z,
                outerRadius, outerThickness, 36, r, g, b, 0.90F);
        // 外环加一圈低矮立边，低视角远距离同样醒目
        drawRingWall(consumer, mat4, markerPos.x, ringY, ringY + 0.18D * thickScale, markerPos.z,
                outerRadius + outerThickness * 0.5D, 36, r, g, b, 0.65F);

        drawThickHorizontalRing(consumer, mat4, markerPos.x, ringY + 0.04D, markerPos.z,
                0.58D * radiusScale, 0.14D * thickScale, 24, hiR, hiG, hiB, 0.94F);

        // 加粗十字准星
        drawCrosshairBars(consumer, mat4, markerPos.x, ringY + 0.03D, markerPos.z,
                0.88D * radiusScale, 0.075D * thickScale, hiR, hiG, hiB, 0.88F);

        // 双面交叉垂直指引光柱（底部实、顶部渐隐）
        double pillarH = (2.8D + chargeT * 2.4D) * Math.max(1.0D, radiusScale * 1.15D);
        double pillarHalfW = Mth.lerp(chargeT, 0.10D, 0.16D) * thickScale;
        drawVerticalPillar(consumer, mat4, markerPos.x, ringY, ringY + pillarH,
                markerPos.z, pillarHalfW, r, g, b, 0.84F);

        poseStack.popPose();
        buffers.endBatch(RenderType.debugQuads());
    }

    private static void drawThickHorizontalRing(VertexConsumer consumer, Matrix4f mat4,
                                                double cx, double cy, double cz,
                                                double radius, double thickness, int segments,
                                                float r, float g, float b, float a) {
        double innerR = Math.max(0.05D, radius - thickness * 0.5D);
        double outerR = radius + thickness * 0.5D;
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            float cos0 = (float) Math.cos(ang0);
            float sin0 = (float) Math.sin(ang0);
            float cos1 = (float) Math.cos(ang1);
            float sin1 = (float) Math.sin(ang1);

            consumer.vertex(mat4, (float) (cx + cos0 * innerR), (float) cy, (float) (cz + sin0 * innerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos0 * outerR), (float) cy, (float) (cz + sin0 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * outerR), (float) cy, (float) (cz + sin1 * outerR))
                    .color(r, g, b, a).endVertex();
            consumer.vertex(mat4, (float) (cx + cos1 * innerR), (float) cy, (float) (cz + sin1 * innerR))
                    .color(r, g, b, a).endVertex();
        }
    }

    private static void drawRingWall(VertexConsumer consumer, Matrix4f mat4,
                                     double cx, double yBottom, double yTop, double cz,
                                     double radius, int segments, float r, float g, float b, float a) {
        for (int i = 0; i < segments; i++) {
            double ang0 = (Mth.TWO_PI * i) / segments;
            double ang1 = (Mth.TWO_PI * (i + 1)) / segments;
            float x0 = (float) (cx + Math.cos(ang0) * radius);
            float z0 = (float) (cz + Math.sin(ang0) * radius);
            float x1 = (float) (cx + Math.cos(ang1) * radius);
            float z1 = (float) (cz + Math.sin(ang1) * radius);

            consumer.vertex(mat4, x0, (float) yBottom, z0).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, x1, (float) yBottom, z1).color(r, g, b, a).endVertex();
            consumer.vertex(mat4, x1, (float) yTop, z1).color(r, g, b, 0.0F).endVertex();
            consumer.vertex(mat4, x0, (float) yTop, z0).color(r, g, b, 0.0F).endVertex();
        }
    }

    private static void drawCrosshairBars(VertexConsumer consumer, Matrix4f mat4,
                                          double cx, double cy, double cz,
                                          double halfLen, double halfW, float r, float g, float b, float a) {
        float y = (float) cy;
        // X 轴粗横条
        consumer.vertex(mat4, (float) (cx - halfLen), y, (float) (cz - halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfLen), y, (float) (cz - halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfLen), y, (float) (cz + halfW)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx - halfLen), y, (float) (cz + halfW)).color(r, g, b, a).endVertex();
        // Z 轴粗竖条
        consumer.vertex(mat4, (float) (cx - halfW), y, (float) (cz - halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfW), y, (float) (cz - halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx + halfW), y, (float) (cz + halfLen)).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) (cx - halfW), y, (float) (cz + halfLen)).color(r, g, b, a).endVertex();
    }

    private static void drawVerticalPillar(VertexConsumer consumer, Matrix4f mat4,
                                           double cx, double yBottom, double yTop, double cz,
                                           double halfW, float r, float g, float b, float a) {
        float x = (float) cx;
        float z = (float) cz;
        float hw = (float) halfW;
        float yb = (float) yBottom;
        float yt = (float) yTop;

        // 沿 X 展开的面
        consumer.vertex(mat4, x - hw, yb, z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x + hw, yb, z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x + hw, yt, z).color(r, g, b, 0.0F).endVertex();
        consumer.vertex(mat4, x - hw, yt, z).color(r, g, b, 0.0F).endVertex();
        // 沿 Z 展开的面
        consumer.vertex(mat4, x, yb, z - hw).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x, yb, z + hw).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, x, yt, z + hw).color(r, g, b, 0.0F).endVertex();
        consumer.vertex(mat4, x, yt, z - hw).color(r, g, b, 0.0F).endVertex();
    }

    private static void drawThickRibbonSegment(VertexConsumer consumer, Matrix4f mat4, Vec3 cam,
                                               Vec3 p0, Vec3 p1, double halfWidth,
                                               float r, float g, float b, float a) {
        Vec3 dir = p1.subtract(p0);
        if (dir.lengthSqr() < 1.0E-6D) {
            return;
        }
        Vec3 mid = p0.add(p1).scale(0.5D);
        Vec3 toCam = cam.subtract(mid);
        Vec3 side = dir.cross(toCam);
        if (side.lengthSqr() < 1.0E-6D) {
            side = dir.cross(new Vec3(0.0D, 1.0D, 0.0D));
            if (side.lengthSqr() < 1.0E-6D) {
                side = new Vec3(1.0D, 0.0D, 0.0D);
            }
        }
        side = side.normalize().scale(halfWidth);

        Vec3 v0 = p0.subtract(side);
        Vec3 v1 = p0.add(side);
        Vec3 v2 = p1.add(side);
        Vec3 v3 = p1.subtract(side);

        consumer.vertex(mat4, (float) v0.x, (float) v0.y, (float) v0.z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) v1.x, (float) v1.y, (float) v1.z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) v2.x, (float) v2.y, (float) v2.z).color(r, g, b, a).endVertex();
        consumer.vertex(mat4, (float) v3.x, (float) v3.y, (float) v3.z).color(r, g, b, a).endVertex();
    }
}
