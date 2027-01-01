package work.wstudio.gtsandboxshalin;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

import work.wstudio.gtsandboxshalin.addon.ShalinAddonEvents;

/**
 * GTSandbox 沙林（Shalin）独立角色逻辑扩展包入口。
 * <p>严格遵循「模型包管资产、扩展包管逻辑」双轨架构：
 * <ul>
 *   <li>角色几何模型、贴图与静态台词保留在纯数据模型包 {@code shalin_pack}（{@code data/gtsandbox/models/shalin_pack/}）；</li>
 *   <li>本附属 Mod 仅通过主模组公开扩展 API（{@code work.wstudio.gtsandbox.api.*}）挂载沙林专属动作片段、
 *       甜食投喂互动、蹲起打招呼、脚下惊吓反应与视野重逢/寻找行为；</li>
 *   <li>卸载本 JAR 后主模组与纯数据模型包均可完全无损运行。</li>
 * </ul>
 * </p>
 */
@Mod(GtsandboxShalin.MOD_ID)
public final class GtsandboxShalin {

    public static final String MOD_ID = "gtsandbox_shalin";
    public static final String VERSION = "1.0.0";

    private static final Logger LOGGER = LogUtils.getLogger();

    public GtsandboxShalin() {
        MinecraftForge.EVENT_BUS.register(ShalinAddonEvents.class);
        LOGGER.info("[GTSandboxShalin] 沙林角色逻辑扩展包已挂载，等待主模组派发注册事件");
    }
}
