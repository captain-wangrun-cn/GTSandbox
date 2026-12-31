package work.wstudio.gtsandbox.client.addon;

import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.addon.AddonFileLocator;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.network.AddonNetworkPackets;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户端扩展包同步状态与分块文件接收器（仅物理客户端）。
 * <p>严格遵循「服务器权威」：收到服务端清单后，仅激活双方共有的扩展包；
 * 缺失或版本不符的扩展包可通过 {@code /gtaddons sync} 分块下载并校验 SHA-256 后写入 {@code mods/}。</p>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientAddonSyncState {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ClientAddonSyncState INSTANCE = new ClientAddonSyncState();

    public record DiffReport(
            List<AddonManifestEntry> missing,
            List<AddonManifestEntry> versionMismatch,
            List<String> clientOnly,
            boolean serverAllowsDownload
    ) {
        public boolean hasActionableMismatch() {
            return !this.missing.isEmpty() || !this.versionMismatch.isEmpty();
        }

        public List<String> getSyncTargetIds() {
            List<String> ids = new ArrayList<>(this.missing.size() + this.versionMismatch.size());
            for (AddonManifestEntry entry : this.missing) {
                ids.add(entry.addonId());
            }
            for (AddonManifestEntry entry : this.versionMismatch) {
                ids.add(entry.addonId());
            }
            return ids;
        }
    }

    private static final class IncomingDownload {
        final AddonManifestEntry entry;
        final Path tempFile;
        final OutputStream out;
        final int totalChunks;
        long receivedBytes = 0L;
        int receivedChunks = 0;

        IncomingDownload(AddonManifestEntry entry, Path tempFile, OutputStream out, int totalChunks) {
            this.entry = entry;
            this.tempFile = tempFile;
            this.out = out;
            this.totalChunks = totalChunks;
        }

        void closeQuietly() {
            try {
                this.out.close();
            } catch (IOException ex) {
                LOGGER.debug("[GTSandbox][AddonSync] 关闭临时文件流忽略异常: {}", this.tempFile, ex);
            }
        }
    }

    private List<AddonManifestEntry> lastServerManifest = List.of();
    private boolean serverAllowsDownload = false;
    private DiffReport lastDiff = new DiffReport(List.of(), List.of(), List.of(), false);
    private final Map<String, IncomingDownload> activeDownloads = new LinkedHashMap<>();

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
     * 断开服务器连接时恢复本地全激活视图并清理未完成下载流。
     */
    public synchronized void reset() {
        for (IncomingDownload dl : this.activeDownloads.values()) {
            dl.closeQuietly();
            deleteQuietly(dl.tempFile);
        }
        this.activeDownloads.clear();
        this.lastServerManifest = List.of();
        this.serverAllowsDownload = false;
        this.lastDiff = new DiffReport(List.of(), List.of(), List.of(), false);
        GtsandboxAddonRegistry.getInstance().clearServerFilter();
    }

    public synchronized void handleServerManifest(
            List<AddonManifestEntry> serverManifest,
            boolean allowDownload
    ) {
        this.lastServerManifest = List.copyOf(serverManifest);
        this.serverAllowsDownload = allowDownload;

        // 1. 立即按服务器权威清单过滤当前激活扩展包并刷新目录
        GtsandboxAddonRegistry registry = GtsandboxAddonRegistry.getInstance();
        registry.applyServerActiveAddons(serverManifest);
        GiantessRenderRegistry.getInstance().reloadNow();

        // 2. 比对本机与服务器的扩展包差异
        Map<String, GtsandboxAddonRegistry.LocalAddonRecord> localMap = new LinkedHashMap<>();
        for (GtsandboxAddonRegistry.LocalAddonRecord record : registry.getLocalAddons()) {
            localMap.put(record.meta().addonId(), record);
        }

        List<AddonManifestEntry> missing = new ArrayList<>();
        List<AddonManifestEntry> mismatch = new ArrayList<>();
        List<String> missingIds = new ArrayList<>();
        List<String> mismatchIds = new ArrayList<>();
        List<String> serverIds = new ArrayList<>();

        for (AddonManifestEntry serverEntry : serverManifest) {
            String id = GtsandboxAddonRegistry.normalizeId(serverEntry.addonId());
            serverIds.add(id);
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
            if (!serverIds.contains(localId)) {
                clientOnly.add(localId);
            }
        }

        this.lastDiff = new DiffReport(
                List.copyOf(missing),
                List.copyOf(mismatch),
                List.copyOf(clientOnly),
                allowDownload
        );

        // 3. 回报校验摘要给服务端
        ModNetwork.CHANNEL.sendToServer(
                new AddonNetworkPackets.C2SAddonManifestAckPacket(missingIds, mismatchIds, clientOnly)
        );

        // 4. 在客户端聊天栏给予简洁清晰的差异与一键同步提示
        notifyDiffSummary(this.lastDiff);
    }

    public synchronized DiffReport getLastDiff() {
        return this.lastDiff;
    }

    public synchronized List<AddonManifestEntry> getLastServerManifest() {
        return this.lastServerManifest;
    }

    public synchronized boolean isServerAllowsDownload() {
        return this.serverAllowsDownload;
    }

    public synchronized void handleDownloadStart(AddonManifestEntry entry, int totalChunks) {
        String id = GtsandboxAddonRegistry.normalizeId(entry.addonId());
        IncomingDownload prev = this.activeDownloads.remove(id);
        if (prev != null) {
            prev.closeQuietly();
            deleteQuietly(prev.tempFile);
        }

        String safeFile = AddonFileLocator.sanitizeJarFileName(entry.jarFileName(), id);
        Path modsDir = getModsDirectory();
        Path tempFile = modsDir.resolve(safeFile + ".gtsync.part");
        try {
            Files.createDirectories(modsDir);
            OutputStream out = Files.newOutputStream(tempFile);
            this.activeDownloads.put(id, new IncomingDownload(entry, tempFile, out, Math.max(1, totalChunks)));
            sendClientChat(Component.translatable(
                    "gtsandbox.command.addon.sync_start",
                    entry.displayName(),
                    entry.version()
            ));
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][AddonSync] 创建临时下载文件失败: {}", tempFile, ex);
            sendClientChat(Component.translatable("gtsandbox.command.addon.sync_failed", id, ex.getMessage()));
        }
    }

    public synchronized void handleDownloadChunk(String addonId, int chunkIndex, byte[] data) {
        IncomingDownload dl = this.activeDownloads.get(GtsandboxAddonRegistry.normalizeId(addonId));
        if (dl == null || data == null || data.length == 0) {
            return;
        }
        try {
            dl.out.write(data);
            dl.receivedBytes += data.length;
            dl.receivedChunks++;
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][AddonSync] 写入下载分块失败: {} #{}", addonId, chunkIndex, ex);
            this.activeDownloads.remove(GtsandboxAddonRegistry.normalizeId(addonId));
            dl.closeQuietly();
            deleteQuietly(dl.tempFile);
            sendClientChat(Component.translatable("gtsandbox.command.addon.sync_failed", addonId, ex.getMessage()));
        }
    }

    public synchronized void handleDownloadFinish(String addonId, boolean success, String errorMessage) {
        String id = GtsandboxAddonRegistry.normalizeId(addonId);
        IncomingDownload dl = this.activeDownloads.remove(id);
        if (dl == null) {
            if (!success) {
                sendClientChat(Component.translatable("gtsandbox.command.addon.sync_failed", id, errorMessage));
            }
            return;
        }
        dl.closeQuietly();

        if (!success) {
            deleteQuietly(dl.tempFile);
            sendClientChat(Component.translatable("gtsandbox.command.addon.sync_failed", id, errorMessage));
            return;
        }

        // 1. 严格校验字节数与 SHA-256 哈希
        if (dl.receivedBytes != dl.entry.fileSizeBytes()) {
            deleteQuietly(dl.tempFile);
            sendClientChat(Component.translatable("gtsandbox.command.addon.sync_hash_mismatch", id));
            return;
        }
        try {
            String actualHash = AddonFileLocator.computeSha256(dl.tempFile);
            if (!actualHash.equalsIgnoreCase(dl.entry.sha256())) {
                deleteQuietly(dl.tempFile);
                sendClientChat(Component.translatable("gtsandbox.command.addon.sync_hash_mismatch", id));
                return;
            }
        } catch (IOException ex) {
            deleteQuietly(dl.tempFile);
            sendClientChat(Component.translatable("gtsandbox.command.addon.sync_failed", id, ex.getMessage()));
            return;
        }

        // 2. 落盘至 mods/ 目录；若旧文件在 Windows 上被 JVM 锁定则写入暂存目录并明确提示玩家
        String safeFile = AddonFileLocator.sanitizeJarFileName(dl.entry.jarFileName(), id);
        Path targetPath = getModsDirectory().resolve(safeFile);
        try {
            Files.move(dl.tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            sendClientChat(Component.translatable(
                    "gtsandbox.command.addon.sync_done",
                    dl.entry.displayName(),
                    safeFile
            ));
        } catch (IOException moveEx) {
            Path fallbackDir = FMLPaths.GAMEDIR.get().resolve("gtsandbox_addon_updates");
            Path fallbackPath = fallbackDir.resolve(safeFile);
            try {
                Files.createDirectories(fallbackDir);
                Files.move(dl.tempFile, fallbackPath, StandardCopyOption.REPLACE_EXISTING);
                sendClientChat(Component.translatable(
                        "gtsandbox.command.addon.sync_done_staged",
                        dl.entry.displayName(),
                        fallbackPath.toAbsolutePath().toString()
                ));
            } catch (IOException fallbackEx) {
                deleteQuietly(dl.tempFile);
                sendClientChat(Component.translatable(
                        "gtsandbox.command.addon.sync_failed", id, fallbackEx.getMessage()));
            }
        }
    }

    public static Path getModsDirectory() {
        return FMLPaths.MODSDIR.get();
    }

    private static void notifyDiffSummary(DiffReport report) {
        if (!report.hasActionableMismatch() && report.clientOnly().isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        if (report.hasActionableMismatch()) {
            MutableComponent msg = Component.translatable(
                    "gtsandbox.command.addon.diff_summary",
                    String.valueOf(report.missing().size()),
                    String.valueOf(report.versionMismatch().size())
            );
            if (report.serverAllowsDownload()) {
                MutableComponent syncBtn = Component.translatable("gtsandbox.command.addon.sync_btn")
                        .withStyle(style -> style
                                .withColor(ChatFormatting.GREEN)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/gtaddons sync"))
                                .withHoverEvent(new HoverEvent(
                                        HoverEvent.Action.SHOW_TEXT,
                                        Component.translatable("gtsandbox.command.addon.sync_btn_hover"))));
                msg.append(Component.literal(" ")).append(syncBtn);
            }
            mc.player.sendSystemMessage(msg);
        }
        if (!report.clientOnly().isEmpty()) {
            mc.player.sendSystemMessage(Component.translatable(
                    "gtsandbox.command.addon.client_only_disabled",
                    String.valueOf(report.clientOnly().size())
            ));
        }
    }

    private static void sendClientChat(@Nullable Component message) {
        if (message == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(message);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            LOGGER.debug("[GTSandbox][AddonSync] 清理临时文件失败: {}", path, ex);
        }
    }
}
