package work.wstudio.gtsandboxadult.addon;

import com.mojang.logging.LogUtils;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.api.GtsandboxAddonMeta;
import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.RegisterActionPacksEvent;
import work.wstudio.gtsandboxadult.GtsandboxAdult;
import work.wstudio.gtsandboxadult.pose.Group1ActionClips;
import work.wstudio.gtsandboxadult.pose.Group2ActionClips;
import work.wstudio.gtsandboxadult.pose.Group3ActionClips;

import java.util.List;

/**
 * GTSandbox 扩展包注册事件监听：负责申报扩展包元信息并注册各组 {@code ext:} 动作片段。
 */
public final class AdultAddonEvents {

    private static final Logger LOGGER = LogUtils.getLogger();

    private AdultAddonEvents() {
    }

    @SubscribeEvent
    public static void onRegisterAddons(GtsandboxAddonEvents.RegisterAddonsEvent event) {
        event.register(new GtsandboxAddonMeta(
                GtsandboxAdult.MOD_ID,
                "GTSandbox 成人动作扩展包",
                GtsandboxAdult.VERSION,
                "Aux & WR",
                "LicenseRef-MITNC-1.1",
                "提供第一至第三组 GTS 成人互动姿态与可选身体细节骨驱动（不侵入主模组）。"
        ));
    }

    @SubscribeEvent
    public static void onRegisterActionPacks(RegisterActionPacksEvent event) {
        List<ActionClip> group1 = Group1ActionClips.createAll();
        for (ActionClip clip : group1) {
            event.register(clip);
        }
        List<ActionClip> group2 = Group2ActionClips.createAll();
        for (ActionClip clip : group2) {
            event.register(clip);
        }
        List<ActionClip> group3 = Group3ActionClips.createAll();
        for (ActionClip clip : group3) {
            event.register(clip);
        }
        int total = group1.size() + group2.size() + group3.size();
        LOGGER.info("[GTSandboxAdult] 已注册扩展动作包: 第一组 {} 个, 第二组 {} 个, 第三组 {} 个 (共 {} 个)",
                group1.size(), group2.size(), group3.size(), total);
    }
}
