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
import work.wstudio.gtsandbox.api.model.AddonModelDefinition;
import work.wstudio.gtsandbox.client.addon.ClientAddonSyncState;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.modelpack.DefaultModelPackExtractor;
import work.wstudio.gtsandbox.modelpack.ModelPackManifest;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;

import java.nio.file.Path;
import java.util.List;

/**
 * 客户端扩展包管理与校验指令（仅在物理客户端注册，单机与联机均可用）：
 * <ul>
 *   <li>{@code /gtsaddons list} — 分别列出扩展包（{@code mods/}）与纯数据模型包（{@code data/gtsandbox/models/}）</li>
 *   <li>{@code /gtsaddons check} — 查看本机与服务器扩展包校验状态（仅联机生效）</li>
 *   <li>{@code /gtsaddons reload} — 重新烘焙内置精模、纯数据模型包与扩展包模型资源</li>
 *   <li>{@code /gtsaddons inspect <modelId>} — 查看模型骨骼映射与 32px OBB 对齐详情</li>
 *   <li>{@code /gtsaddons mods} — 输出扩展包 {@code mods/} 目录路径</li>
 *   <li>{@code /gtsaddons packs} — 输出模型包 {@code data/gtsandbox/models/} 目录路径</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientModelCommands {

    private ClientModelCommands() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gtsaddons")
                .then(Commands.literal("list").executes(ctx -> executeList(ctx.getSource())))
                .then(Commands.literal("check").executes(ctx -> executeCheck(ctx.getSource())))
                .then(Commands.literal("reload").executes(ctx -> executeReload(ctx.getSource())))
                .then(Commands.literal("mods").executes(ctx -> executeModsFolder(ctx.getSource())))
                .then(Commands.literal("packs").executes(ctx -> executePacksFolder(ctx.getSource())))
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
        int packCount = GiantessModelCatalog.getModelPackModelCount();
        int addonCount = GiantessModelCatalog.getAddonModelCount();
        int builtinCount = 1 + GiantessModelCatalog.getOfficialBuiltinPackModelCount();
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.addon.reloaded_split",
                String.valueOf(builtinCount),
                String.valueOf(packCount),
                String.valueOf(addonCount),
                String.valueOf(total)
        ), false);
        return 1;
    }

    private static int executeList(CommandSourceStack source) {
        GtsandboxAddonRegistry registry = GtsandboxAddonRegistry.getInstance();
        List<GtsandboxAddonRegistry.LocalAddonRecord> addons = registry.getLocalAddons();
        List<ModelPackRegistry.LoadedPack> packs = ModelPackRegistry.getInstance().getLoadedPacks();
        if (addons.isEmpty() && packs.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("gtsandbox.command.addon.list_empty"), false);
            return 1;
        }

        // 1. 列出代码扩展包（mods/ 下 Forge 附属 .jar）
        if (!addons.isEmpty()) {
            int activeCount = 0;
            for (GtsandboxAddonRegistry.LocalAddonRecord record : addons) {
                if (registry.isAddonActive(record.meta().addonId())) {
                    activeCount++;
                }
            }
            int finalActiveCount = activeCount;
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.addon.list_header",
                    String.valueOf(addons.size()),
                    String.valueOf(finalActiveCount)
            ), false);

            for (GtsandboxAddonRegistry.LocalAddonRecord record : addons) {
                String addonId = record.meta().addonId();
                boolean active = registry.isAddonActive(addonId);
                Component statusTag = Component.translatable(active
                        ? "gtsandbox.command.addon.tag_active"
                        : "gtsandbox.command.addon.tag_disabled");
                List<AddonModelDefinition> addonModels = registry.getModelsForAddon(addonId);
                MutableComponent addonLine = Component.literal("  ")
                        .append(statusTag)
                        .append(Component.literal(" §f" + record.meta().displayName()))
                        .append(Component.literal(" §7(" + addonId + " v" + record.meta().version() + ")"));
                if (!record.meta().description().isBlank()) {
                    addonLine.withStyle(style -> style.withHoverEvent(new HoverEvent(
                            HoverEvent.Action.SHOW_TEXT,
                            Component.literal(record.meta().description()))));
                }
                source.sendSuccess(() -> addonLine, false);

                if (active && !addonModels.isEmpty()) {
                    for (AddonModelDefinition modelDef : addonModels) {
                        sendModelEntryLine(source, modelDef.displayName(), modelDef.modelId(), modelDef.rigSummary());
                    }
                }
            }
        }

        // 2. 列出纯数据模型包（data/gtsandbox/models/ 下零代码 .zip 或目录）
        if (!packs.isEmpty()) {
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.modelpack.list_header",
                    String.valueOf(packs.size())
            ), false);
            for (ModelPackRegistry.LoadedPack pack : packs) {
                ModelPackManifest manifest = pack.manifest();
                boolean isBuiltinPack = DefaultModelPackExtractor.isBuiltinPackId(manifest.packId());
                MutableComponent packLine = Component.literal("  ")
                        .append(Component.translatable(isBuiltinPack
                                ? "gtsandbox.gui.gallery.tag_builtin"
                                : "gtsandbox.command.addon.tag_active"))
                        .append(Component.literal(" §f" + manifest.displayName()))
                        .append(Component.literal(" §7(" + manifest.packId() + " v" + manifest.version() + ")"));
                if (!manifest.description().isBlank()) {
                    packLine.withStyle(style -> style.withHoverEvent(new HoverEvent(
                            HoverEvent.Action.SHOW_TEXT,
                            Component.literal(manifest.description()))));
                }
                source.sendSuccess(() -> packLine, false);
                for (ModelPackManifest.ModelEntry modelEntry : manifest.models()) {
                    sendModelEntryLine(source, modelEntry.displayName(), modelEntry.modelId(), modelEntry.rigSummary());
                }
            }
        }
        return 1;
    }

    private static void sendModelEntryLine(
            CommandSourceStack source,
            String displayNameText,
            String modelId,
            String rigSummary
    ) {
        Component modelName = Component.literal(displayNameText);
        MutableComponent modelLine = Component.literal("    §8└ §7")
                .append(modelName)
                .append(Component.literal(" §8(" + modelId + ") "));

        MutableComponent applyBtn = Component.translatable("gtsandbox.command.model.apply_btn")
                .withStyle(style -> style
                        .withColor(ChatFormatting.GREEN)
                        .withClickEvent(new ClickEvent(
                                ClickEvent.Action.RUN_COMMAND,
                                "/gtsandbox model set " + modelId))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable(
                                        "gtsandbox.command.model.apply_hover",
                                        modelName,
                                        Component.literal(rigSummary)))));

        MutableComponent inspectBtn = Component.literal(" ")
                .append(Component.translatable("gtsandbox.command.model.inspect_btn"))
                .withStyle(style -> style
                        .withColor(ChatFormatting.YELLOW)
                        .withClickEvent(new ClickEvent(
                                ClickEvent.Action.RUN_COMMAND,
                                "/gtsaddons inspect " + modelId))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("gtsandbox.command.model.inspect_hover"))));

        source.sendSuccess(() -> modelLine.append(applyBtn).append(inspectBtn), false);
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
                String localVer = resolveLocalVersion(registry, entry.addonId());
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
        Component sourceComp = switch (desc.source()) {
            case MODEL_PACK -> Component.translatable("gtsandbox.gui.gallery.source.model_pack");
            case ADDON -> Component.translatable("gtsandbox.gui.gallery.source.external");
            case BUILTIN -> Component.translatable("gtsandbox.model.source_builtin");
        };

        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.inspect_header", displayName, desc.modelId()), false);
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.inspect_source", sourceComp, desc.author()), false);
        for (String diag : profile.getDiagnosticLines()) {
            source.sendSuccess(() -> Component.literal("§7" + diag), false);
        }
        return 1;
    }

    private static String resolveLocalVersion(GtsandboxAddonRegistry registry, String entryId) {
        if (entryId != null && entryId.startsWith(GiantessModelCatalog.MODEL_PACK_PREFIX)) {
            String packId = entryId.substring(GiantessModelCatalog.MODEL_PACK_PREFIX.length());
            for (ModelPackRegistry.LoadedPack pack : ModelPackRegistry.getInstance().getLoadedPacks()) {
                if (pack.manifest().packId().equals(packId)) {
                    return pack.manifest().version();
                }
            }
            return "?";
        }
        GtsandboxAddonRegistry.LocalAddonRecord local = registry.getLocalAddon(entryId);
        return local != null ? local.meta().version() : "?";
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

    private static int executePacksFolder(CommandSourceStack source) {
        Path dir = ModelPackRegistry.getModelPacksDirectory().toAbsolutePath();
        MutableComponent msg = Component.translatable("gtsandbox.command.modelpack.folder", dir.toString())
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, dir.toString()))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("gtsandbox.command.modelpack.folder_hover"))));
        source.sendSuccess(() -> msg, false);
        return 1;
    }
}
