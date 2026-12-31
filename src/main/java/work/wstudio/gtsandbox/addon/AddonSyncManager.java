package work.wstudio.gtsandbox.addon;

import com.mojang.logging.LogUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.network.AddonNetworkPackets;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.List;

/**
 * 服务端扩展包权威校验管理器（双端安全）：
 * 玩家登录后下发服务器扩展包清单，若客户端缺失或版本不一致则直接提示并拒绝进入服务器。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class AddonSyncManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    private AddonSyncManager() {
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        sendManifestTo(player);
    }

    /**
     * 向指定玩家发送服务端权威扩展包清单。
     */
    public static void sendManifestTo(ServerPlayer player) {
        List<AddonManifestEntry> snapshot = GtsandboxAddonRegistry.getInstance().buildManifestSnapshot();
        ModNetwork.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new AddonNetworkPackets.S2CAddonManifestPacket(snapshot)
        );
    }

    /**
     * 处理客户端扩展包校验回报：存在缺失或版本不符时直接提示并拒绝进入服务器。
     */
    public static void handleClientAck(
            ServerPlayer player,
            List<String> missingIds,
            List<String> versionMismatchIds,
            List<String> clientOnlyIds
    ) {
        if (missingIds.isEmpty() && versionMismatchIds.isEmpty() && clientOnlyIds.isEmpty()) {
            return;
        }
        LOGGER.info("[GTSandbox][AddonCheck] 玩家 {} 扩展包校验差异: 缺失={}, 版本不符={}, 仅客户端={}",
                player.getScoreboardName(), missingIds, versionMismatchIds, clientOnlyIds);

        if (!missingIds.isEmpty() || !versionMismatchIds.isEmpty()) {
            String missingText = missingIds.isEmpty() ? "无" : String.join(", ", missingIds);
            String mismatchText = versionMismatchIds.isEmpty() ? "无" : String.join(", ", versionMismatchIds);
            player.connection.disconnect(Component.translatable(
                    "gtsandbox.addon.kick_mismatch",
                    missingText,
                    mismatchText
            ));
        }
    }
}
