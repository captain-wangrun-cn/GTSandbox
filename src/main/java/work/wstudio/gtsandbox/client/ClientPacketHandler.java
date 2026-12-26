package work.wstudio.gtsandbox.client;

import net.minecraft.client.Minecraft;
import work.wstudio.gtsandbox.client.gui.GiantessControlScreen;
import work.wstudio.gtsandbox.network.ModNetwork;

/**
 * 仅客户端执行的网络包处理器，确保服务端永不加载任何 net.minecraft.client.* 类。
 */
public final class ClientPacketHandler {

    private ClientPacketHandler() {
    }

    public static void handleGiantessList(ModNetwork.S2CGiantessListPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof GiantessControlScreen existing) {
            existing.updateSnapshot(msg.summaries(), msg.selectedUuid(), msg.quickMode());
        } else if (msg.openGui()) {
            mc.setScreen(new GiantessControlScreen(msg.summaries(), msg.selectedUuid(), msg.quickMode()));
        }
    }
}
