package work.wstudio.gtsandbox.client.addon;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;
import work.wstudio.gtsandbox.network.AddonNetworkPackets;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户端扩展包权威校验状态（仅物理客户端）。
 * <p>收到服务端清单后，仅激活双方共有的扩展包，并将缺失/版本不符/仅本地差异回报给服务端；
 * 若存在缺失或版本不符，服务端将直接提示并拒绝进入。</p>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientAddonSyncState {

    private static final ClientAddonSyncState INSTANCE = new ClientAddonSyncState();

    public record DiffReport(
            List<AddonManifestEntry> missing,
            List<AddonManifestEntry> versionMismatch,
            List<String> clientOnly
    ) {
        public boolean hasActionableMismatch() {
            return !this.missing.isEmpty() || !this.versionMismatch.isEmpty();
        }
    }

    private List<AddonManifestEntry> lastServerManifest = List.of();
    private DiffReport lastDiff = new DiffReport(List.of(), List.of(), List.of());

    private ClientAddonSyncState() {
    }

    public static ClientAddonSyncState getInstance() {
        return INSTANCE;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        INSTANCE.reset();
    }

    /**
     * 断开服务器连接时恢复本地全激活视图。
     */
    public synchronized void reset() {
        this.lastServerManifest = List.of();
        this.lastDiff = new DiffReport(List.of(), List.of(), List.of());
        GtsandboxAddonRegistry.getInstance().clearServerFilter();
    }

    public synchronized void handleServerManifest(List<AddonManifestEntry> serverManifest) {
        this.lastServerManifest = List.copyOf(serverManifest);

        // 1. 按服务器权威清单过滤当前激活扩展包并刷新渲染缓存
        GtsandboxAddonRegistry registry = GtsandboxAddonRegistry.getInstance();
        registry.applyServerActiveAddons(serverManifest);
        GiantessRenderRegistry.getInstance().reloadNow();

        // 2. 比对本机与服务器的扩展包（以及严格模式下的模型包）差异
        Map<String, GtsandboxAddonRegistry.LocalAddonRecord> localMap = new LinkedHashMap<>();
        for (GtsandboxAddonRegistry.LocalAddonRecord record : registry.getLocalAddons()) {
            localMap.put(record.meta().addonId(), record);
        }
        Map<String, ModelPackRegistry.LoadedPack> localPacks = new LinkedHashMap<>();
        for (ModelPackRegistry.LoadedPack pack : ModelPackRegistry.getInstance().getLoadedPacks()) {
            localPacks.put(GtsandboxAddonRegistry.normalizeId(pack.manifest().packId()), pack);
        }

        List<AddonManifestEntry> missing = new ArrayList<>();
        List<AddonManifestEntry> mismatch = new ArrayList<>();
        List<String> missingIds = new ArrayList<>();
        List<String> mismatchIds = new ArrayList<>();
        List<String> serverAddonIds = new ArrayList<>();

        for (AddonManifestEntry serverEntry : serverManifest) {
            String id = GtsandboxAddonRegistry.normalizeId(serverEntry.addonId());
            if (id.startsWith(GiantessModelCatalog.MODEL_PACK_PREFIX)) {
                String packId = id.substring(GiantessModelCatalog.MODEL_PACK_PREFIX.length());
                ModelPackRegistry.LoadedPack localPack = localPacks.get(packId);
                if (localPack == null) {
                    missing.add(serverEntry);
                    missingIds.add(id);
                } else if (!localPack.manifest().version().equals(serverEntry.version())) {
                    mismatch.add(serverEntry);
                    mismatchIds.add(id);
                }
                continue;
            }
            serverAddonIds.add(id);
            GtsandboxAddonRegistry.LocalAddonRecord local = localMap.get(id);
            if (local == null) {
                missing.add(serverEntry);
                missingIds.add(id);
            } else if (!local.meta().version().equals(serverEntry.version())) {
                mismatch.add(serverEntry);
                mismatchIds.add(id);
            }
        }

        List<String> clientOnly = new ArrayList<>();
        for (String localId : localMap.keySet()) {
            if (!serverAddonIds.contains(localId)) {
                clientOnly.add(localId);
            }
        }

        this.lastDiff = new DiffReport(
                List.copyOf(missing),
                List.copyOf(mismatch),
                List.copyOf(clientOnly)
        );

        // 3. 回报校验结果给服务端（缺失或版本不符由服务端统一提示并拒绝进入）
        ModNetwork.CHANNEL.sendToServer(
                new AddonNetworkPackets.C2SAddonManifestAckPacket(missingIds, mismatchIds, clientOnly)
        );

        // 4. 若仅存在客户端独有扩展包且顺利入服，提示已按服务器权威规则禁用
        if (!this.lastDiff.hasActionableMismatch() && !this.lastDiff.clientOnly().isEmpty()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.sendSystemMessage(Component.translatable(
                        "gtsandbox.command.addon.client_only_disabled",
                        String.valueOf(this.lastDiff.clientOnly().size())
                ));
            }
        }
    }

    public synchronized DiffReport getLastDiff() {
        return this.lastDiff;
    }

    public synchronized List<AddonManifestEntry> getLastServerManifest() {
        return this.lastServerManifest;
    }

    public static Path getModsDirectory() {
        return FMLPaths.MODSDIR.get();
    }
}
