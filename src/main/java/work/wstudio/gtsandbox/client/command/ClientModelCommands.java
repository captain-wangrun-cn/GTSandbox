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
        source.sendSuccess(() -> Component.literal(String.format(
                "§a[GTSandbox][模型包] 热重载完成：扫描 %d 个包，成功加载 %d 个外置模型（可用总计 %d 个）",
                report.scannedPackCount(),
                report.entries().size(),
                GiantessModelCatalog.getAllModels().size()
        )), false);

        if (report.skippedEncryptedCount() > 0) {
            source.sendSuccess(() -> Component.literal(String.format(
                    "§e[GTSandbox][模型包] 已合规跳过 %d 个加密 .ysm 文件（请使用未加密 Bedrock/车万女仆/开源模型包）",
                    report.skippedEncryptedCount()
            )), false);
        }

        int shownWarnings = Math.min(report.warnings().size(), 5);
        for (int i = 0; i < shownWarnings; i++) {
            String warn = report.warnings().get(i);
            source.sendSuccess(() -> Component.literal("§7  - " + warn), false);
        }
        if (report.warnings().size() > shownWarnings) {
            int more = report.warnings().size() - shownWarnings;
            source.sendSuccess(() -> Component.literal("§7  ...其余 " + more + " 条告警详见游戏日志"), false);
        }
        return 1;
    }

    private static int executeList(CommandSourceStack source) {
        List<GiantessModelDescriptor> all = GiantessModelCatalog.getAllModels();
        source.sendSuccess(() -> Component.literal(String.format(
                "§b[GTSandbox][模型列表] 当前共 %d 个可用模型（内置 2 + 外置 %d）：",
                all.size(), GiantessModelCatalog.getExternalModelCount()
        )), false);

        for (GiantessModelDescriptor desc : all) {
            String tag = desc.external() ? "§b[外置] " : "§a[内置] ";
            MutableComponent line = Component.literal("  " + tag + "§f" + desc.displayName()
                    + " §7(" + desc.modelId() + ") ");

            MutableComponent applyBtn = Component.literal("[套用]")
                    .withStyle(style -> style
                            .withColor(ChatFormatting.GREEN)
                            .withClickEvent(new ClickEvent(
                                    ClickEvent.Action.RUN_COMMAND,
                                    "/gtsandbox model set " + desc.modelId()))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.literal("点击将附近最近的巨大娘切换为：" + desc.displayName()
                                            + "\n" + desc.rigSummary()))));

            MutableComponent inspectBtn = Component.literal(" [诊断]")
                    .withStyle(style -> style
                            .withColor(ChatFormatting.YELLOW)
                            .withClickEvent(new ClickEvent(
                                    ClickEvent.Action.RUN_COMMAND,
                                    "/gtmodels inspect " + desc.modelId()))
                            .withHoverEvent(new HoverEvent(
                                    HoverEvent.Action.SHOW_TEXT,
                                    Component.literal("查看骨骼映射与 32px OBB 对齐详情"))));

            source.sendSuccess(() -> line.append(applyBtn).append(inspectBtn), false);
        }
        return 1;
    }

    private static int executeInspect(CommandSourceStack source, String rawId) {
        String id = GiantessModelCatalog.normalizeModelId(rawId);
        GiantessModelDescriptor desc = GiantessModelCatalog.findDescriptor(id);
        if (desc == null) {
            source.sendFailure(Component.literal("未找到模型 ID：" + id + "（请先用 /gtmodels list 查看可用列表）"));
            return 0;
        }

        ExternalModelEntry extEntry = ExternalModelRegistry.getInstance().getEntry(id);
        SkeletonRigProfile profile = extEntry != null ? extEntry.rigProfile() : SkeletonRigProfile.NATIVE_PROFILE;

        source.sendSuccess(() -> Component.literal("§d====== 模型对齐诊断：" + desc.displayName()
                + " §7(" + desc.modelId() + ") §d======"), false);
        source.sendSuccess(() -> Component.literal("§f来源：" + (extEntry != null ? extEntry.sourceSummary() : "内置资源")
                + " §7| 作者：" + desc.author()), false);
        for (String diag : profile.getDiagnosticLines()) {
            source.sendSuccess(() -> Component.literal("§7" + diag), false);
        }
        return 1;
    }

    private static int executeFolder(CommandSourceStack source) {
        Path dir = ExternalModelPackLoader.ensureModelsDirectoryInitialized().toAbsolutePath();
        MutableComponent msg = Component.literal("§b[GTSandbox][模型包] 目录位置：§f" + dir)
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, dir.toString()))
                        .withHoverEvent(new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.literal("点击复制外置模型目录路径，放入模型包后运行 /gtmodels reload 即可生效"))));
        source.sendSuccess(() -> msg, false);
        return 1;
    }
}
