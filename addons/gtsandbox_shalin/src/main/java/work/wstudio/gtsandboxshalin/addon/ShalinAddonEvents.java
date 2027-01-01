package work.wstudio.gtsandboxshalin.addon;

import com.mojang.logging.LogUtils;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.api.GtsandboxAddonMeta;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.RegisterActionPacksEvent;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandboxshalin.GtsandboxShalin;
import work.wstudio.gtsandboxshalin.behavior.ShalinReactionController;
import work.wstudio.gtsandboxshalin.pose.ShalinActionClips;

import java.util.List;

/**
 * 沙林角色扩展包事件总线监听器：
 * <ul>
 *   <li>启动阶段注册扩展包元信息与沙林专属 {@code ext:gtsandbox_shalin/*} 动作片段；</li>
 *   <li>运行期监听主模组派发的通用生命周期与交互事件，仅在沙林模型且本扩展包处于激活态时执行专属反应逻辑。</li>
 * </ul>
 */
public final class ShalinAddonEvents {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ShalinAddonEvents() {
    }

    @SubscribeEvent
    public static void onRegisterAddons(GtsandboxAddonEvents.RegisterAddonsEvent event) {
        event.register(new GtsandboxAddonMeta(
                GtsandboxShalin.MOD_ID,
                "GTSandbox 沙林角色逻辑扩展包",
                GtsandboxShalin.VERSION,
                "WR & Aux",
                "LicenseRef-MITNC-1.1",
                "为纯数据模型包 shalin_pack 提供专属自主性格反应、甜食投喂互动、蹲起打招呼、脚下急停与 5 套专属反应动作（不侵入主模组）。"
        ));
    }

    @SubscribeEvent
    public static void onRegisterActionPacks(RegisterActionPacksEvent event) {
        List<ActionClip> clips = ShalinActionClips.createAll();
        for (ActionClip clip : clips) {
            event.register(clip);
        }
        LOGGER.info("[GTSandboxShalin] 已注册沙林专属反应动作片段: {} 个", clips.size());
    }

    @SubscribeEvent
    public static void onGiantessServerTick(GtsandboxAddonEvents.GiantessServerTickEvent event) {
        if (!GtsandboxAddonRegistry.getInstance().isAddonActive(GtsandboxShalin.MOD_ID)) {
            return;
        }
        ShalinReactionController.handleServerTick(event);
    }

    @SubscribeEvent
    public static void onGiantessInteract(GtsandboxAddonEvents.GiantessInteractEvent event) {
        if (!GtsandboxAddonRegistry.getInstance().isAddonActive(GtsandboxShalin.MOD_ID)) {
            return;
        }
        ShalinReactionController.handleInteract(event);
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof GiantessDummyEntity giantess) {
            ShalinReactionController.forget(giantess.getUUID());
        }
    }
}
