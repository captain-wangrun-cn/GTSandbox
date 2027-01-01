package work.wstudio.gtsandboxadult;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

import work.wstudio.gtsandboxadult.addon.AdultAddonEvents;

/**
 * GTSandbox 独立成人动作附属 Mod 入口。
 * <p>仅依赖 GTSandbox 公开扩展 API，通过事件总线注册扩展包元信息与 {@code ext:} 动作包，
 * 不侵入主模组核心逻辑；卸除本 JAR 后主模组可无损运行。</p>
 */
@Mod(GtsandboxAdult.MOD_ID)
public final class GtsandboxAdult {

    public static final String MOD_ID = "gtsandbox_adult";
    public static final String VERSION = "1.0.0";

    private static final Logger LOGGER = LogUtils.getLogger();

    public GtsandboxAdult() {
        MinecraftForge.EVENT_BUS.register(AdultAddonEvents.class);
        LOGGER.info("[GTSandboxAdult] 成人动作扩展包已挂载，等待主模组派发注册事件");
    }
}
