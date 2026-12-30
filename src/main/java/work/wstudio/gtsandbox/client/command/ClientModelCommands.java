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
import work.wstudio.gtsandbox.client.model.ExternalModelEntry;
import work.wstudio.gtsandbox.client.model.ExternalModelPackLoader;
import work.wstudio.gtsandbox.client.model.ExternalModelRegistry;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.nio.file.Path;
import java.util.List;

/**
 * 客户端外置模型包热加载与骨架诊断指令（仅在物理客户端注册，单机与联机均可用）：
 * <ul>
 *   <li>{@code /gtmodels reload} — 无重启热重载 {@code data/gtsandbox/models/} 内全部外置模型包</li>
 *   <li>{@code /gtmodels list} — 列出所有可用内置与外置模型（附一键套用聊天按钮）</li>
 *   <li>{@code /gtmodels inspect <modelId>} — 打印该模型的 14 骨自动映射与 32px OBB 对齐诊断报告</li>
 *   <li>{@code /gtmodels folder} — 输出外置模型包目录绝对路径</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientModelCommands {

    private ClientModelCommands() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gtmodels")
                .then(Commands.literal("reload").executes(ctx -> executeReload(ctx.getSource())))
                .then(Commands.literal("list").executes(ctx -> executeList(ctx.getSource())))
                .then(Commands.literal("folder").executes(ctx -> executeFolder(ctx.getSource())))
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
        ExternalModelPackLoader.LoadReport report = ExternalModelRegistry.getInstance().reloadNow();
        source.sendSuccess(() -> Component.translatable(
                "gtsandbox.command.model.reloaded",
                String.valueOf(report.scannedPackCount()),
                String.valueOf(report.entries().size()),
                String.valueOf(GiantessModelCatalog.getAllModels().size())
        ), false);

        if (report.skippedEncryptedCount() > 0) {
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.model.skipped_encrypted",
                    String.valueOf(report.skippedEncryptedCount())
            ), false);
        }

        int shownWarnings = Math.min(report.warnings().size(), 5);
        for (int i = 0; i < shownWarnings; i++) {
            String warn = report.warnings().get(i);
            source.sendSuccess(() -> Component.literal("§7  - " + warn), false);
        }
        if (report.warnings().size() > shownWarnings) {
            int more = report.warnings().size() - shownWarnings;
            source.sendSuccess(() -> Component.translatable(
                    "gtsandbox.command.model.more_warnings", String.valueOf(more)), false);
        }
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
                                    "/gtmodels inspect " + desc.modelId()))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.translatable("gtsandbox.command.model.inspect_hover"))));

            source.sendSuccess(() -> line.append(applyBtn).append(inspectBtn), false);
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

        ExternalModelEntry extEntry = ExternalModelRegistry.getInstance().getEntry(id);
        SkeletonRigProfile profile = extEntry != null ? extEntry.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;
        Component displayName = GiantessModelCatalog.getDisplayNameComponent(desc.modelId());
        Component sourceComp = extEntry != null
                ? Component.literal(extEntry.sourceSummary())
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

    private static int executeFolder(CommandSourceStack source) {
        Path dir = ExternalModelPackLoader.ensureModelsDirectoryInitialized().toAbsolutePath();
        MutableComponent msg = Component.translatable("gtsandbox.command.model.folder", dir.toString())
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, dir.toString()))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("gtsandbox.command.model.folder_hover"))));
        source.sendSuccess(() -> msg, false);
        return 1;
    }
}
