package work.wstudio.gtsandbox.client.fx;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.world.StompSquashState;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 仅客户端运行的全年龄生物压扁渲染处理器：
 * <ul>
 *   <li>按体积守恒近似对被踩生物施加垂直压扁与水平外扩形变（{@code scaleY = 1 - squash}，{@code scaleXZ = 1 + squash * 0.58}）；</li>
 *   <li>非致死/免伤压扁：命中瞬间快速压扁，保持片刻后带轻微弹性过冲平滑回弹恢复；</li>
 *   <li>致死压扁：保持极薄贴地纸片态，完整配合原版死亡红闪与消散白烟动画；</li>
 *   <li>玩家自身被踩扁（如免伤模式）时同步压低第一人称视角高度与轻度广角压迫感。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientSquashRenderHandler {

    /** 压扁瞬间下压动画持续 tick（约 0.15 秒，干脆利落） */
    private static final float IMPACT_SLAM_TICKS = 3.0F;
    /** 水平最大外扩倍率增益（体积守恒柔和版，避免贴图过度拉伸失真） */
    private static final float HORIZ_SPREAD_GAIN = 0.58F;

    private static final class ClientSquashEntry {
        float targetSquash;
        int remainingTicks;
        int elapsedTicks;
        boolean lethal;
        float currentAmount;
        float prevAmount;

        ClientSquashEntry(float targetSquash, int durationTicks, boolean lethal) {
            this.targetSquash = targetSquash;
            this.remainingTicks = durationTicks;
            this.elapsedTicks = 0;
            this.lethal = lethal;
            // 命中第一帧立刻给出 55% 初始压扁，保证视觉零延迟
            this.currentAmount = targetSquash * 0.55F;
            this.prevAmount = this.currentAmount;
        }
    }

    private static final Map<Integer, ClientSquashEntry> ACTIVE = new ConcurrentHashMap<>();
    private static final Set<Integer> PUSHED_IN_FRAME = ConcurrentHashMap.newKeySet();

    private ClientSquashRenderHandler() {
    }

    /** 接收服务端压扁同步包，创建或刷新对应实体的客户端形变动画状态。 */
    public static void onSquashSync(int entityId, float squashRatio, int durationTicks, boolean lethal) {
        if (durationTicks <= 0 || squashRatio <= 0.01F) {
            ACTIVE.remove(entityId);
            return;
        }
        float clamped = Mth.clamp(squashRatio, 0.25F, 0.94F);
        ACTIVE.compute(entityId, (id, existing) -> {
            if (existing == null) {
                return new ClientSquashEntry(clamped, durationTicks, lethal);
            }
            existing.targetSquash = Math.max(existing.targetSquash, clamped);
            existing.remainingTicks = Math.max(existing.remainingTicks, durationTicks);
            existing.lethal = existing.lethal || lethal;
            existing.currentAmount = Math.max(existing.currentAmount, clamped * 0.72F);
            return existing;
        });
    }

    /** 返回本地玩家当前平滑插值后的压扁强度 [0, 0.94]（供视角与 HUD 参考）。 */
    public static float getLocalPlayerSquash(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return 0.0F;
        }
        return sampleSquashAmount(mc.player.getId(), partialTick);
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ACTIVE.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            ACTIVE.clear();
            PUSHED_IN_FRAME.clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }

        Iterator<Map.Entry<Integer, ClientSquashEntry>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ClientSquashEntry> mapEntry = it.next();
            ClientSquashEntry entry = mapEntry.getValue();
            entry.prevAmount = entry.currentAmount;
            entry.elapsedTicks++;
            entry.remainingTicks--;

            if (entry.remainingTicks <= 0) {
                it.remove();
                continue;
            }

            if (entry.lethal) {
                // 致死态始终牢牢贴地保持极扁纸片形变，直到原版死亡动画结束
                float slamT = Mth.clamp(entry.elapsedTicks / IMPACT_SLAM_TICKS, 0.0F, 1.0F);
                entry.currentAmount = Mth.lerp(slamT, entry.targetSquash * 0.65F, entry.targetSquash);
            } else if (entry.remainingTicks <= StompSquashState.RECOVER_TICKS) {
                // 末尾弹性回弹：带轻微阻尼正弦过冲（“啵”一下弹回原状）
                float progress = 1.0F - (entry.remainingTicks / (float) StompSquashState.RECOVER_TICKS);
                float eased = 1.0F - progress * progress;
                float bounce = Mth.sin(progress * Mth.PI) * 0.08F * (1.0F - progress);
                entry.currentAmount = Math.max(0.0F, entry.targetSquash * (eased - bounce));
            } else {
                // 快速压扁并保持贴地受压
                float slamT = Mth.clamp(entry.elapsedTicks / IMPACT_SLAM_TICKS, 0.0F, 1.0F);
                entry.currentAmount = Mth.lerp(slamT, entry.targetSquash * 0.60F, entry.targetSquash);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onRenderLivingPre(RenderLivingEvent.Pre<?, ?> event) {
        LivingEntity entity = event.getEntity();
        if (entity instanceof GiantessDummyEntity) {
            return;
        }
        int id = entity.getId();
        float squash = sampleSquashAmount(id, event.getPartialTick());
        if (squash <= 0.005F) {
            return;
        }

        // 垂直压扁最低保留 0.06 倍高度（防止矩阵奇异/法线反转），水平按体积守恒外扩
        float scaleY = Mth.clamp(1.0F - squash, 0.06F, 1.0F);
        float scaleXZ = 1.0F + squash * HORIZ_SPREAD_GAIN;

        PoseStack poseStack = event.getPoseStack();
        poseStack.pushPose();
        PUSHED_IN_FRAME.add(id);
        // 脚底锚定在 y=0 处直接缩放，生物自然贴紧地面变扁
        poseStack.scale(scaleXZ, scaleY, scaleXZ);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRenderLivingPost(RenderLivingEvent.Post<?, ?> event) {
        int id = event.getEntity().getId();
        if (PUSHED_IN_FRAME.remove(id)) {
            event.getPoseStack().popPose();
        }
    }

    @SubscribeEvent
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        float squash = getLocalPlayerSquash((float) event.getPartialTick());
        if (squash <= 0.02F) {
            return;
        }
        // 玩家被踩扁时给予轻度 FOV 广角拉伸，强化脚底受压临场感
        double boosted = event.getFOV() * (1.0D + squash * 0.10D);
        event.setFOV(Mth.clamp(boosted, 30.0D, 130.0D));
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
        PUSHED_IN_FRAME.clear();
    }

    private static float sampleSquashAmount(int entityId, float partialTick) {
        ClientSquashEntry entry = ACTIVE.get(entityId);
        if (entry == null || entry.remainingTicks <= 0) {
            return 0.0F;
        }
        return Mth.clamp(Mth.lerp(partialTick, entry.prevAmount, entry.currentAmount), 0.0F, 0.94F);
    }
}
