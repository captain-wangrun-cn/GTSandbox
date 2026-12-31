package work.wstudio.gtsandbox.client.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.AddonManifestEntry;
import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.addon.ClientAddonSyncState;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.network.AddonNetworkPackets;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.nio.file.Path;
import java.util.List;

/**
 * 客户端扩展包管理、校验与自动同步指令（仅在物理客户端注册，单机与联机均可用）：
 * <ul>
 *   <li>{@code /gtaddons list} — 列出当前世界已激活的全部内置与扩展包模型</li>
 *   <li>{@code /gtaddons check} — 查看本机与服务器扩展包差异（仅联机生效）</li>
 *   <li>{@code /gtaddons sync} — 向服务器发起缺失/版本不符扩展包的自动下载同步</li>
 *   <li>{@code /gtaddons reload} — 重新烘焙内置精模与扩展包模型资源</li>
 *   <li>{@code /gtaddons inspect <modelId>} — 查看模型骨骼映射与 32px OBB 对齐详情</li>
 *   <li>{@code /gtaddons mods} — 输出扩展包 {@code mods/} 目录路径</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientModelCommands {

    private ClientModelCommands() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gtaddons")
                .then(Commands.literal("list").executes(ctx -> executeList(ctx.getSource())))
                .then(Commands.literal("check").executes(ctx -> executeCheck(ctx.getSource())))
                .then(Commands.literal("sync").executes(ctx -> executeSync(ctx.getSource())))
                .then(Commands.literal("reload").executes(ctx -> executeReload(ctx.getSource())))
                .then(Commands.literal("mods").executes(ctx -> executeModsFolder(ctx.getSource())))
                .then(Commands.literal("inspect")
                        .then(Commands.argument("modelId", StringArgumentType.greedyString())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        GiantessModelCatalog.getAllModelIds(), builder))
                                .executes(ctx -> executeInspect(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "modelId")
                                ))))
        );
    }

    private static int executeReload(CommandSourceStack source) {
        GiantessRenderRegistry.getInstance().reloadNow();
        int total = GiantessModelCatalog.getAllModels().size();
        int ext = GiantessModelCatalog.getExternalModelCount();
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.addon.reloaded",
                String.valueOf(Math.max(0, total - ext)),
                String.valueOf(ext),
                String.valueOf(total)
        ), false);
        return 1;
    }

    private static int executeList(CommandSourceStack source) {
        List<GiantessModelDescriptor> all = GiantessModelCatalog.getAllModels();
        int extCount = GiantessModelCatalog.getExternalModelCount();
        int builtinCount = Math.max(0, all.size() - extCount);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.list_header",
                String.valueOf(all.size()),
                String.valueOf(builtinCount),
                String.valueOf(extCount)
        ), false);

        for (GiantessModelDescriptor desc : all) {
            Component tag = Component.translatable(desc.external()
                    ? "gtsandbox.command.model.tag_external"
                    : "gtsandbox.command.model.tag_builtin");
            Component displayName = GiantessModelCatalog.getDisplayNameComponent(desc.modelId());
            String rigKey = GiantessModelCatalog.getRigSummaryTranslationKey(desc.modelId());
            Component rigSummary = rigKey != null
                    ? Component.translatable(rigKey)
                    : Component.literal(desc.rigSummary());
            MutableComponent line = Component.literal("  ")
                    .append(tag)
                    .append(Component.literal(" §f"))
                    .append(displayName)
                    .append(Component.literal(" §7(" + desc.modelId() + ") "));

            MutableComponent applyBtn = Component.translatable("gtsandbox.command.model.apply_btn")
                    .withStyle(style -> style
                            .withColor(ChatFormatting.GREEN)
                            .withClickEvent(new ClickEvent(
                                    ClickEvent.Action.RUN_COMMAND,
                                    "/gtsandbox model set " + desc.modelId()))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.translatable(
                                            "gtsandbox.command.model.apply_hover",
                                            displayName, rigSummary))));

            MutableComponent inspectBtn = Component.literal(" ")
                    .append(Component.translatable("gtsandbox.command.model.inspect_btn"))
                    .withStyle(style -> style
                            .withColor(ChatFormatting.YELLOW)
                            .withClickEvent(new ClickEvent(
                                    ClickEvent.Action.RUN_COMMAND,
                                    "/gtaddons inspect " + desc.modelId()))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.translatable("gtsandbox.command.model.inspect_hover"))));

            source.sendSuccess(() -> line.append(applyBtn).append(inspectBtn), false);
        }
        return 1;
    }

    private static int executeCheck(CommandSourceStack source) {
        GtsandboxAddonRegistry registry = GtsandboxAddonRegistry.getInstance();
        if (!registry.isServerFiltered()) {
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.addon.check_local",
                    String.valueOf(registry.getLocalAddons().size())
            ), false);
            return 1;
        }
        ClientAddonSyncState.DiffReport diff = ClientAddonSyncState.getInstance().getLastDiff();
        if (!diff.hasActionableMismatch() && diff.clientOnly().isEmpty()) {
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.addon.check_ok",
                    String.valueOf(ClientAddonSyncState.getInstance().getLastServerManifest().size())
            ), false);
            return 1;
        }
        if (!diff.missing().isEmpty()) {
            source.sendSuccess(() -> Component.translatable("gtsandbox.command.addon.check_missing_header"), false);
            for (AddonManifestEntry entry : diff.missing()) {
                source.sendSuccess(() -> Component.literal(
                        "§c  - " + entry.displayName() + " §7(" + entry.addonId() + " v" + entry.version() + ")"
                ), false);
            }
        }
        if (!diff.versionMismatch().isEmpty()) {
            source.sendSuccess(() -> Component.translatable("gtsandbox.command.addon.check_mismatch_header"), false);
            for (AddonManifestEntry entry : diff.versionMismatch()) {
                GtsandboxAddonRegistry.LocalAddonRecord local = registry.getLocalAddon(entry.addonId());
                String localVer = local != null ? local.meta().version() : "?";
                source.sendSuccess(() -> Component.literal(
                        "§e  - " + entry.displayName() + " §7(本地 v" + localVer
                                + " -> 服务器 v" + entry.version() + ")"
                ), false);
            }
        }
        if (!diff.clientOnly().isEmpty()) {
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.addon.client_only_disabled",
                    String.valueOf(diff.clientOnly().size())
            ), false);
        }
        if (diff.hasActionableMismatch() && diff.serverAllowsDownload()) {
            MutableComponent btn = Component.translatable("gtsandbox.command.addon.sync_btn")
                    .withStyle(style -> style
                            .withColor(ChatFormatting.GREEN)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/gtaddons sync"))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.translatable("gtsandbox.command.addon.sync_btn_hover"))));
            source.sendSuccess(() -> btn, false);
        }
        return 1;
    }

    private static int executeSync(CommandSourceStack source) {
        GtsandboxAddonRegistry registry = GtsandboxAddonRegistry.getInstance();
        if (!registry.isServerFiltered()) {
            source.sendFailure(Component.translatable("gtsandbox.command.addon.sync_not_remote"));
            return 0;
        }
        ClientAddonSyncState.DiffReport diff = ClientAddonSyncState.getInstance().getLastDiff();
        if (!diff.hasActionableMismatch()) {
            source.sendSuccess(() -> Component.translatable("gtsandbox.command.addon.sync_up_to_date"), false);
            return 1;
        }
        if (!diff.serverAllowsDownload()) {
            source.sendFailure(Component.translatable("gtsandbox.command.addon.download_disabled"));
            return 0;
        }
        List<String> targets = diff.getSyncTargetIds();
        ModNetwork.CHANNEL.sendToServer(new AddonNetworkPackets.C2SRequestAddonSyncPacket(targets));
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.addon.sync_requested",
                String.valueOf(targets.size())
        ), false);
        return 1;
    }

    private static int executeInspect(CommandSourceStack source, String rawId) {
        String id = GiantessModelCatalog.normalizeModelId(rawId);
        GiantessModelDescriptor desc = GiantessModelCatalog.findDescriptor(id);
        if (desc == null) {
            source.sendFailure(Component.translatable("gtsandbox.command.model.not_found", id));
            return 0;
        }

        GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(id);
        SkeletonRigProfile profile = provider != null ? provider.getRigProfile(id) : SkeletonRigProfile.NATIVE_PROFILE;
        Component displayName = GiantessModelCatalog.getDisplayNameComponent(desc.modelId());
        Component sourceComp = desc.external()
                ? Component.translatable("gtsandbox.gui.gallery.source.external")
                : Component.translatable("gtsandbox.model.source_builtin");

        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.inspect_header", displayName, desc.modelId()), false);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.inspect_source", sourceComp, desc.author()), false);
        for (String diag : profile.getDiagnosticLines()) {
            source.sendSuccess(() -> Component.literal("§7" + diag), false);
        }
        return 1;
    }

    private static int executeModsFolder(CommandSourceStack source) {
        Path dir = ClientAddonSyncState.getModsDirectory().toAbsolutePath();
        MutableComponent msg = Component.translatable("gtsandbox.command.addon.mods_folder", dir.toString())
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, dir.toString()))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("gtsandbox.command.addon.mods_folder_hover"))));
        source.sendSuccess(() -> msg, false);
        return 1;
    }
}
