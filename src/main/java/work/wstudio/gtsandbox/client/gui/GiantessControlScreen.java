package work.wstudio.gtsandbox.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.client.model.ExternalModelPackLoader;
import work.wstudio.gtsandbox.client.model.ExternalModelRegistry;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.network.GiantessSummary;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 巨大娘实体管理与快捷行为控制面板（手持控制终端右键打开）：
 * - 左侧：展示当前维度所有已放置的巨大娘实体（自适应窗口高度、支持滚轮/方向键/翻页与实时刷新）；
 * - 右侧：采用「左标签 + 右按钮组」紧凑行布局，确保在任何分辨率 / GUI Scale 下都不会重叠溢出。
 */
public class GiantessControlScreen extends Screen {

    private static final int MAX_PANEL_W = 456;
    private static final int MAX_PANEL_H = 312;
    private static final int MIN_PANEL_W = 360;
    private static final int MIN_PANEL_H = 228;
    private static final int LEFT_W = 132;
    private static final int ROW_LABEL_W = 38;                      // 右侧每行内联图标+标签宽度（8px 图标 + “体型”）
    private static final int RIGHT_ROW_COUNT = 8;                   // 体型/模型/步伐/姿态/声音/移动/互动/管理
    private static final int MAX_ITEMS_PER_PAGE = 10;
    private static final int MIN_ITEMS_PER_PAGE = 4;
    private static final long DELETE_CONFIRM_TIMEOUT_MS = 5000L;    // 删除二次确认自动复位时间

    private static final float[] SCALE_PRESETS = {5.0F, 10.0F, 20.0F, 35.0F, 50.0F, 60.0F};
    private static final float[] SOUND_PRESETS = {0.0F, 0.5F, 1.0F, 2.0F, 3.5F};
    private static final String[] SOUND_LABELS = {"静音", "0.5x", "默认", "2.0x", "3.5x"};
    private static final String[] SHORT_POSTURE_NAMES = {"站立", "坐下", "单膝", "趴下", "猫睡"};
    private static final String[] ROW_LABELS = {"体型", "模型", "步伐", "姿态", "声音", "移动", "互动", "管理"};
    private static final String[] ROW_ICONS = {
            UiIcons.SCALE, UiIcons.MODEL, UiIcons.PACE, UiIcons.POSTURE,
            UiIcons.SOUND, UiIcons.MOVE, UiIcons.INTERACT, UiIcons.MANAGE
    };

    private List<GiantessSummary> summaries = new ArrayList<>();
    @Nullable
    private UUID selectedUuid;
    private int quickMode;
    private boolean throwFallDamage;
    private int page = 0;
    private boolean confirmDelete = false;
    private long confirmDeleteExpireMs = 0L;

    // 缓存自适应布局参数，确保 init / render / mouseScrolled 严格同源、永不重叠
    private int panelW;
    private int panelH;
    private int panelLeft;
    private int panelTop;
    private int itemsPerPage = MAX_ITEMS_PER_PAGE;
    private int listRowStep = 22;
    private int listRowH = 19;
    private int rightContentTop;
    private int rightRowStep;
    private int rightBtnH;
    private int bottomBarY;
    private int bottomBarH;

    @Nullable
    private Button deleteButton;
    private int deleteButtonW = 66;
    @Nullable
    private Button quickModeButton;
    @Nullable
    private Button modelSelectorButton;

    public GiantessControlScreen(List<GiantessSummary> summaries, @Nullable UUID selectedUuid,
                                 int quickMode, boolean throwFallDamage) {
        super(Component.literal("巨大娘控制终端"));
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = Math.floorMod(quickMode, GiantessControllerItem.MODE_COUNT);
        this.throwFallDamage = throwFallDamage;
        this.ensureValidSelection();
    }

    public void updateSnapshot(List<GiantessSummary> summaries, @Nullable UUID selectedUuid,
                               int quickMode, boolean throwFallDamage) {
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = Math.floorMod(quickMode, GiantessControllerItem.MODE_COUNT);
        this.throwFallDamage = throwFallDamage;
        this.clearDeleteConfirm();
        this.ensureValidSelection();

        this.computeLayout();
        this.page = Mth.clamp(this.page, 0, this.getMaxPage());
        this.rebuildWidgets();
    }

    private void computeLayout() {
        int maxAllowedW = Math.max(MIN_PANEL_W, this.width - 12);
        int maxAllowedH = Math.max(MIN_PANEL_H, this.height - 10);
        this.panelW = Math.min(MAX_PANEL_W, maxAllowedW);
        this.panelH = Math.min(MAX_PANEL_H, maxAllowedH);
        this.panelLeft = (this.width - this.panelW) / 2;
        this.panelTop = (this.height - this.panelH) / 2;

        // 底部固定行（左栏翻页刷新 + 右栏 Shift+右键快捷模式）
        this.bottomBarH = this.panelH < 244 ? 17 : 19;
        this.bottomBarY = this.panelTop + this.panelH - this.bottomBarH - 6;

        // 右栏 8 行严格平分 [rightContentTop, bottomBarY - 6] 区间，数学上保证零重叠
        int headerH = this.panelH < 244 ? 26 : 30;
        this.rightContentTop = this.panelTop + headerH;
        int availableRightH = this.bottomBarY - 6 - this.rightContentTop;
        this.rightRowStep = Math.max(18, Math.min(28, availableRightH / RIGHT_ROW_COUNT));
        this.rightBtnH = Math.max(16, Math.min(20, this.rightRowStep - 3));

        // 居中微调 8 行整体垂直分布
        int usedH = (RIGHT_ROW_COUNT - 1) * this.rightRowStep + this.rightBtnH;
        if (availableRightH > usedH) {
            this.rightContentTop += (availableRightH - usedH) / 2;
        }

        // 左栏列表条目数自适应可用高度
        this.listRowStep = this.panelH < 260 ? 20 : 22;
        this.listRowH = this.listRowStep - 2;
        int listAvailableH = this.bottomBarY - 6 - (this.panelTop + 26);
        this.itemsPerPage = Mth.clamp(listAvailableH / this.listRowStep, MIN_ITEMS_PER_PAGE, MAX_ITEMS_PER_PAGE);
    }

    private int getRowY(int rowIndex) {
        return this.rightContentTop + rowIndex * this.rightRowStep;
    }

    private int getMaxPage() {
        if (this.summaries.isEmpty()) {
            return 0;
        }
        return (this.summaries.size() - 1) / Math.max(1, this.itemsPerPage);
    }

    private void ensureValidSelection() {
        if (this.selectedUuid != null) {
            for (GiantessSummary summary : this.summaries) {
                if (summary.uuid().equals(this.selectedUuid)) {
                    return;
                }
            }
        }
        this.selectedUuid = this.summaries.isEmpty() ? null : this.summaries.get(0).uuid();
    }

    private void clearDeleteConfirm() {
        this.confirmDelete = false;
        this.confirmDeleteExpireMs = 0L;
    }

    @Override
    protected void init() {
        super.init();
        this.computeLayout();
        this.ensureValidSelection();
        this.page = Mth.clamp(this.page, 0, this.getMaxPage());

        this.deleteButton = null;
        this.quickModeButton = null;
        this.modelSelectorButton = null;

        int left = this.panelLeft;
        int top = this.panelTop;

        // ==================== 左侧：已放置的巨人实体列表 ====================
        int listX = left + 7;
        int listY = top + 26;
        int listItemW = LEFT_W - 14;
        int startIdx = this.page * this.itemsPerPage;
        int endIdx = Math.min(this.summaries.size(), startIdx + this.itemsPerPage);

        for (int i = startIdx; i < endIdx; i++) {
            GiantessSummary summary = this.summaries.get(i);
            boolean isSelected = summary.uuid().equals(this.selectedUuid);
            Component prefixComp = isSelected
                    ? Component.empty().append(UiIcons.icon(UiIcons.SELECT, ChatFormatting.GREEN)).append(SilverKeyIcons.text(" "))
                    : Component.empty();
            Component stateBadge = Component.empty();
            if (summary.grabState() != GiantessDummyEntity.GRAB_IDLE) {
                stateBadge = Component.empty().append(SilverKeyIcons.text(" "))
                        .append(UiIcons.icon(UiIcons.INTERACT, ChatFormatting.YELLOW));
            } else if (summary.following()) {
                stateBadge = Component.empty().append(SilverKeyIcons.text(" "))
                        .append(UiIcons.icon(UiIcons.FOLLOW, ChatFormatting.GREEN));
            }
            String suffix = String.format(" §f[%.0fx] §7%.0fm", summary.scale(), summary.distance());
            int fixedW = this.font.width(prefixComp) + this.font.width(suffix) + this.font.width(stateBadge);
            int maxLabelW = Math.max(20, listItemW - fixedW - 8);
            String clippedLabel = this.font.plainSubstrByWidth(summary.label(), maxLabelW);
            Component rowLabel = Component.empty()
                    .append(prefixComp)
                    .append(SilverKeyIcons.text(clippedLabel, isSelected ? ChatFormatting.WHITE : ChatFormatting.GRAY))
                    .append(stateBadge)
                    .append(Component.literal(suffix));
            int rowY = listY + (i - startIdx) * this.listRowStep;

            Button rowBtn = Button.builder(rowLabel,
                    btn -> this.selectGiantess(summary))
                    .bounds(listX, rowY, listItemW, this.listRowH)
                    .tooltip(Tooltip.create(Component.literal(String.format(
                            "%s\n体型：%.1fx（约 %d 格）\n状态：%s\n距离：%.1f 格",
                            summary.label(), summary.scale(), Math.round(summary.scale() * 2.0F),
                            summary.getStatusText(), summary.distance()))))
                    .build();
            this.addRenderableWidget(rowBtn);
        }

        // 左侧底部：翻页与刷新（使用 Silver 按键图标）
        int totalPages = this.getMaxPage() + 1;
        Button prevBtn = Button.builder(SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT), btn -> this.changePage(-1))
                .bounds(listX, this.bottomBarY, 20, this.bottomBarH)
                .tooltip(Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("上一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll()))))
                .build();
        prevBtn.active = this.page > 0;
        this.addRenderableWidget(prevBtn);

        Component refreshLabel = totalPages > 1
                ? Component.empty()
                        .append(UiIcons.icon(UiIcons.REFRESH, ChatFormatting.AQUA))
                        .append(SilverKeyIcons.text(String.format(" %d/%d", this.page + 1, totalPages), ChatFormatting.WHITE))
                : Component.empty()
                        .append(UiIcons.icon(UiIcons.REFRESH, ChatFormatting.AQUA))
                        .append(SilverKeyIcons.text(" 刷新 ", ChatFormatting.WHITE))
                        .append(SilverKeyIcons.letterKeyCap('R').withStyle(ChatFormatting.YELLOW));
        this.addRenderableWidget(Button.builder(refreshLabel, btn -> this.requestRefresh())
                .bounds(listX + 22, this.bottomBarY, listItemW - 44, this.bottomBarH)
                .tooltip(Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.letterKeyCap('R').withStyle(ChatFormatting.YELLOW))
                        .append(SilverKeyIcons.text(" 重新拉取当前维度巨人列表"))))
                .build());

        Button nextBtn = Button.builder(SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT), btn -> this.changePage(1))
                .bounds(listX + listItemW - 20, this.bottomBarY, 20, this.bottomBarH)
                .tooltip(Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("下一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll()))))
                .build();
        nextBtn.active = (this.page + 1) < totalPages;
        this.addRenderableWidget(nextBtn);

        // ==================== 右侧：左标签 + 右按钮组（严格 8 行对齐） ====================
        int rightPanelX = left + LEFT_W + 8;
        int rightPanelW = this.panelW - LEFT_W - 15;
        int btnAreaX = rightPanelX + ROW_LABEL_W;
        int btnAreaW = rightPanelW - ROW_LABEL_W;

        GiantessSummary selected = this.getSelectedSummary();
        boolean hasSelection = selected != null;
        boolean isGrabbing = selected != null && selected.grabState() != GiantessDummyEntity.GRAB_IDLE;

        // 第 0 行：体型调整（6 个预设 + 微调 -/+）
        int row0Y = this.getRowY(0);
        int adjustPairW = 42;
        int presetAreaW = btnAreaW - adjustPairW - 4;
        int presetGap = 2;
        int presetW = (presetAreaW - presetGap * (SCALE_PRESETS.length - 1)) / SCALE_PRESETS.length;
        for (int i = 0; i < SCALE_PRESETS.length; i++) {
            float presetScale = SCALE_PRESETS[i];
            boolean isCurrent = hasSelection && Math.abs(selected.scale() - presetScale) < 0.5F;
            String label = (isCurrent ? "§a" : "§f") + Math.round(presetScale) + "x";
            Button presetBtn = Button.builder(Component.literal(label),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_SCALE, presetScale, true, false))
                    .bounds(btnAreaX + i * (presetW + presetGap), row0Y, presetW, this.rightBtnH)
                    .build();
            presetBtn.active = hasSelection;
            this.addRenderableWidget(presetBtn);
        }
        int adjustX = btnAreaX + presetAreaW + 4;
        int adjustW = (adjustPairW - 2) / 2;
        Button minusBtn = Button.builder(Component.literal("-"), btn -> this.adjustScale(selected, -1.0F))
                .bounds(adjustX, row0Y, adjustW, this.rightBtnH)
                .tooltip(Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("缩小体型：点击 -2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -10 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -0.5"))))
                .build();
        minusBtn.active = hasSelection;
        this.addRenderableWidget(minusBtn);

        Button plusBtn = Button.builder(Component.literal("+"), btn -> this.adjustScale(selected, 1.0F))
                .bounds(adjustX + adjustW + 2, row0Y, adjustW, this.rightBtnH)
                .tooltip(Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("放大体型：点击 +2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +10 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +0.5"))))
                .build();
        plusBtn.active = hasSelection;
        this.addRenderableWidget(plusBtn);

        // 第 1 行：模型外观切换（无缝支持内置模型 + data/gtsandbox/models/ 外置热加载模型包）
        int row1Y = this.getRowY(1);
        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        String currentModelId = selected != null
                ? GiantessModelCatalog.normalizeModelId(selected.modelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
        int currentModelIdx = findModelIndex(allModels, currentModelId);
        GiantessModelDescriptor currentDesc = GiantessModelCatalog.findDescriptor(currentModelId);

        int navBtnW = 18;
        int reloadBtnW = 38;
        int gap = 2;
        int centerBtnW = Math.max(60, btnAreaW - navBtnW * 2 - reloadBtnW - gap * 3);

        Button prevModelBtn = Button.builder(SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT),
                btn -> this.cycleSelectedModel(selected, -1))
                .bounds(btnAreaX, row1Y, navBtnW, this.rightBtnH)
                .tooltip(Tooltip.create(Component.literal("切换到上一个内置/外置模型")))
                .build();
        prevModelBtn.active = hasSelection && allModels.size() > 1;
        this.addRenderableWidget(prevModelBtn);

        boolean isExternalModel = currentDesc != null && currentDesc.external();
        Component modelIcon = UiIcons.icon(
                isExternalModel ? UiIcons.EXTERNAL : UiIcons.MODEL,
                isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN);
        String idxBadge = currentModelIdx >= 0
                ? String.format(" §7(%d/%d)", currentModelIdx + 1, allModels.size())
                : " §c(未安装)";
        String displayName = GiantessModelCatalog.getDisplayName(currentModelId);
        int maxModelLabelW = Math.max(20, centerBtnW - this.font.width(modelIcon) - this.font.width(idxBadge) - 14);
        String clippedModelName = this.font.plainSubstrByWidth(displayName, maxModelLabelW);
        Component centerLabel = Component.empty()
                .append(modelIcon)
                .append(SilverKeyIcons.text(" "))
                .append(SilverKeyIcons.text(clippedModelName, isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN))
                .append(Component.literal(idxBadge));

        Component modelTooltip = buildModelTooltip(currentModelId, currentDesc, allModels.size());
        Button selectorBtn = Button.builder(centerLabel,
                btn -> this.cycleSelectedModel(selected, 1))
                .bounds(btnAreaX + navBtnW + gap, row1Y, centerBtnW, this.rightBtnH)
                .tooltip(Tooltip.create(modelTooltip))
                .build();
        selectorBtn.active = hasSelection && !allModels.isEmpty();
        this.modelSelectorButton = selectorBtn;
        this.addRenderableWidget(selectorBtn);

        Button nextModelBtn = Button.builder(SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.cycleSelectedModel(selected, 1))
                .bounds(btnAreaX + navBtnW + gap + centerBtnW + gap, row1Y, navBtnW, this.rightBtnH)
                .tooltip(Tooltip.create(Component.literal("切换到下一个内置/外置模型")))
                .build();
        nextModelBtn.active = hasSelection && allModels.size() > 1;
        this.addRenderableWidget(nextModelBtn);

        Component reloadLabel = UiIcons.buttonLabel(this.font, reloadBtnW,
                UiIcons.REFRESH, ChatFormatting.YELLOW, "重载", ChatFormatting.YELLOW);
        Button reloadModelsBtn = Button.builder(reloadLabel,
                btn -> this.reloadExternalModelPacks())
                .bounds(btnAreaX + navBtnW * 2 + centerBtnW + gap * 3, row1Y, reloadBtnW, this.rightBtnH)
                .tooltip(Tooltip.create(Component.literal(
                        "无重启热重载 data/gtsandbox/models/ 外置模型包\n当前已加载外置模型："
                                + GiantessModelCatalog.getExternalModelCount() + " 个")))
                .build();
        this.addRenderableWidget(reloadModelsBtn);

        // 第 2 行：步伐模式切换
        int row2Y = this.getRowY(2);
        int paceGap = 2;
        int paceBtnW = (btnAreaW - paceGap * (GiantessDummyEntity.PACE_COUNT - 1)) / GiantessDummyEntity.PACE_COUNT;
        int currentPace = selected != null ? selected.paceMode() : GiantessDummyEntity.PACE_AUTO;
        for (int i = 0; i < GiantessDummyEntity.PACE_COUNT; i++) {
            int paceIdx = i;
            boolean activePace = hasSelection && paceIdx == currentPace;
            String label = (activePace ? "§a▶" : "§f") + GiantessDummyEntity.getPaceModeDisplayName(paceIdx);
            Button paceBtn = Button.builder(Component.literal(label),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_PACE, paceIdx, true, false))
                    .bounds(btnAreaX + i * (paceBtnW + paceGap), row2Y, paceBtnW, this.rightBtnH)
                    .tooltip(Tooltip.create(Component.literal("日常自动 B 类直立跑；压迫感 A 类大步奔袭需指令触发")))
                    .build();
            paceBtn.active = hasSelection;
            this.addRenderableWidget(paceBtn);
        }

        // 第 3 行：生活姿态切换
        int row3Y = this.getRowY(3);
        int posGap = 2;
        int posBtnW = (btnAreaW - posGap * (GiantessDummyEntity.POSTURE_COUNT - 1)) / GiantessDummyEntity.POSTURE_COUNT;
        int currentPosture = selected != null ? selected.posture() : GiantessDummyEntity.POSTURE_STANDING;
        for (int i = 0; i < GiantessDummyEntity.POSTURE_COUNT; i++) {
            int postureIdx = i;
            boolean activePosture = hasSelection && postureIdx == currentPosture;
            String label = (activePosture ? "§a▶" : "§f") + SHORT_POSTURE_NAMES[i];
            Button postureBtn = Button.builder(Component.literal(label),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_POSTURE, postureIdx, true, false))
                    .bounds(btnAreaX + i * (posBtnW + posGap), row3Y, posBtnW, this.rightBtnH)
                    .build();
            postureBtn.active = hasSelection;
            this.addRenderableWidget(postureBtn);
        }

        // 第 4 行：脚步声传播倍率
        int row4Y = this.getRowY(4);
        int sndGap = 2;
        int sndBtnW = (btnAreaW - sndGap * (SOUND_PRESETS.length - 1)) / SOUND_PRESETS.length;
        for (int i = 0; i < SOUND_PRESETS.length; i++) {
            float multiplier = SOUND_PRESETS[i];
            boolean isCurrent = hasSelection && Math.abs(selected.soundScale() - multiplier) < 0.05F;
            String label = (isCurrent ? "§a▶" : "§f") + SOUND_LABELS[i];
            Button soundBtn = Button.builder(Component.literal(label),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_SOUND, multiplier, true, false))
                    .bounds(btnAreaX + i * (sndBtnW + sndGap), row4Y, sndBtnW, this.rightBtnH)
                    .build();
            soundBtn.active = hasSelection;
            this.addRenderableWidget(soundBtn);
        }

        // 第 5 行：移动指令（自绘图标 + 窄窗口防裁切保护）
        int row5Y = this.getRowY(5);
        int w4 = (btnAreaW - 6) / 4;
        this.addActionButton(btnAreaX, row5Y, w4, this.rightBtnH,
                UiIcons.MOVE, ChatFormatting.AQUA, "走到准星", ChatFormatting.WHITE,
                "让目标大步走到当前准星位置（关闭面板）", selected, ModNetwork.ACTION_GOTO_LOOK, true, true);
        this.addActionButton(btnAreaX + w4 + 2, row5Y, w4, this.rightBtnH,
                UiIcons.RUSH, ChatFormatting.GOLD, "奔袭(A)", ChatFormatting.GOLD,
                "使用压迫感 A 类大步全力奔向准星位置，抵达后自动恢复", selected, ModNetwork.ACTION_RUSH_LOOK, true, true);
        boolean isFollowing = selected != null && selected.following();
        this.addActionButton(btnAreaX + (w4 + 2) * 2, row5Y, w4, this.rightBtnH,
                UiIcons.FOLLOW, isFollowing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isFollowing ? "关跟随" : "开跟随", isFollowing ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                "切换宏观跟随模式", selected, ModNetwork.ACTION_TOGGLE_FOLLOW, false, true);
        this.addActionButton(btnAreaX + (w4 + 2) * 3, row5Y, w4, this.rightBtnH,
                UiIcons.STOP, ChatFormatting.RED, "停止", ChatFormatting.WHITE,
                "立即取消当前行走/跟随/奔袭指令", selected, ModNetwork.ACTION_STOP, false, true);

        // 第 6 行：互动指令（自绘图标 + 窄窗口防裁切保护）
        int row6Y = this.getRowY(6);
        int w5 = (btnAreaW - 8) / 5;
        this.addActionButton(btnAreaX, row6Y, w5, this.rightBtnH,
                UiIcons.INTERACT, ChatFormatting.WHITE, "抓取", ChatFormatting.WHITE,
                "触发右臂 IK 伸手抓取你", selected, ModNetwork.ACTION_GRAB, true, true);
        this.addActionButton(btnAreaX + w5 + 2, row6Y, w5, this.rightBtnH,
                UiIcons.SHOULDER, ChatFormatting.LIGHT_PURPLE, "放肩", ChatFormatting.LIGHT_PURPLE,
                "温柔放到肩膀上（放上后仍可自由行走）", selected, ModNetwork.ACTION_PLACE_SHOULDER, true, true);
        this.addActionButton(btnAreaX + (w5 + 2) * 2, row6Y, w5, this.rightBtnH,
                UiIcons.RELEASE, isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "放下", isGrabbing ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                isGrabbing ? "温柔把当前抓握目标放回地面" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_RELEASE, true, isGrabbing);
        this.addActionButton(btnAreaX + (w5 + 2) * 3, row6Y, w5, this.rightBtnH,
                UiIcons.THROW, isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                "抛出", isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.WHITE,
                isGrabbing ? "立即将当前抓握目标抛出去" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_THROW, true, isGrabbing);
        this.addActionButton(btnAreaX + (w5 + 2) * 4, row6Y, w5, this.rightBtnH,
                UiIcons.CLIMB, ChatFormatting.AQUA, "攀爬", ChatFormatting.WHITE,
                "尝试向面前高处台沿执行双手撑地攀爬", selected, ModNetwork.ACTION_CLIMB, true, true);

        // 第 7 行：实体管理（传送、投掷摔落伤害开关与二次确认删除）
        int row7Y = this.getRowY(7);
        int w4Mgmt = (btnAreaW - 6) / 4;
        this.deleteButtonW = w4Mgmt;
        this.addActionButton(btnAreaX, row7Y, w4Mgmt, this.rightBtnH,
                UiIcons.TP_HERE, ChatFormatting.AQUA, "传到前方", ChatFormatting.WHITE,
                "安全传送目标到你视线前方", selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);
        this.addActionButton(btnAreaX + w4Mgmt + 2, row7Y, w4Mgmt, this.rightBtnH,
                UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE, "传到身边", ChatFormatting.WHITE,
                "将你传送至目标前方观察位", selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);

        ChatFormatting fallColor = this.throwFallDamage ? ChatFormatting.RED : ChatFormatting.GREEN;
        Component fallLabel = UiIcons.buttonLabel(this.font, w4Mgmt,
                UiIcons.FALL_DMG, fallColor, this.throwFallDamage ? "摔伤:开" : "摔伤:关", fallColor);
        Button fallToggleBtn = Button.builder(fallLabel, btn -> this.toggleThrowFallDamage())
                .bounds(btnAreaX + (w4Mgmt + 2) * 2, row7Y, w4Mgmt, this.rightBtnH)
                .tooltip(Tooltip.create(Component.literal(this.throwFallDamage
                        ? "投掷摔落伤害：已开启\n靠近预计落点平面范围时，按玩家当前高度结算原版摔落伤害"
                        : "投掷摔落伤害：已关闭\n被巨大娘抛飞落地不受摔落伤害")))
                .build();
        this.addRenderableWidget(fallToggleBtn);

        Button delBtn = Button.builder(this.getDeleteButtonLabel(w4Mgmt), btn -> {
            if (selected == null) {
                return;
            }
            if (!this.confirmDelete || System.currentTimeMillis() > this.confirmDeleteExpireMs) {
                this.confirmDelete = true;
                this.confirmDeleteExpireMs = System.currentTimeMillis() + DELETE_CONFIRM_TIMEOUT_MS;
                this.rebuildWidgets();
            } else {
                this.clearDeleteConfirm();
                this.sendAction(selected, ModNetwork.ACTION_DELETE, 0.0F, true, false);
            }
        }).bounds(btnAreaX + (w4Mgmt + 2) * 3, row7Y, w4Mgmt, this.rightBtnH)
                .tooltip(Tooltip.create(Component.literal("需连续点击两次确认删除（5 秒内未确认自动取消）")))
                .build();
        delBtn.active = hasSelection;
        this.deleteButton = delBtn;
        this.addRenderableWidget(delBtn);

        // 右侧底部：配置手持控制终端 Shift+右键 快捷动作（左键下一个 / 右键上一个）
        Component shiftRightCombo = SilverKeyIcons.combo(
                SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.YELLOW),
                SilverKeyIcons.mouseRight());
        Component modeLabel = Component.empty()
                .append(shiftRightCombo)
                .append(SilverKeyIcons.text(" 快捷：", ChatFormatting.YELLOW))
                .append(SilverKeyIcons.text(GiantessControllerItem.getQuickModeName(this.quickMode), ChatFormatting.WHITE))
                .append(SilverKeyIcons.text(" "))
                .append(SilverKeyIcons.pair(SilverKeyIcons.mouseLeft(), SilverKeyIcons.mouseRight()));
        Component modeTooltip = Component.empty()
                .append(SilverKeyIcons.mouseRight())
                .append(SilverKeyIcons.text(" 打开本面板；"))
                .append(shiftRightCombo)
                .append(SilverKeyIcons.text(" 执行该快捷动作\n"))
                .append(SilverKeyIcons.mouseLeft())
                .append(SilverKeyIcons.text(" 下一个 · ", ChatFormatting.GRAY))
                .append(SilverKeyIcons.mouseRight())
                .append(SilverKeyIcons.text(" 上一个", ChatFormatting.GRAY));
        Button modeBtn = Button.builder(modeLabel, btn -> this.cycleQuickMode(1))
                .bounds(rightPanelX, this.bottomBarY, rightPanelW, this.bottomBarH)
                .tooltip(Tooltip.create(modeTooltip))
                .build();
        this.quickModeButton = modeBtn;
        this.addRenderableWidget(modeBtn);
    }

    private Component getDeleteButtonLabel(int buttonWidth) {
        if (!this.confirmDelete) {
            return UiIcons.buttonLabel(this.font, buttonWidth,
                    UiIcons.DELETE, ChatFormatting.RED, "删除实体", ChatFormatting.RED);
        }
        long remainSec = Math.max(1L, (this.confirmDeleteExpireMs - System.currentTimeMillis() + 999L) / 1000L);
        return UiIcons.buttonLabel(this.font, buttonWidth,
                UiIcons.CONFIRM, ChatFormatting.DARK_RED, "确认(" + remainSec + "s)", ChatFormatting.DARK_RED);
    }

    private void adjustScale(@Nullable GiantessSummary selected, float direction) {
        if (selected == null) {
            return;
        }
        float step = hasShiftDown() ? 10.0F : (hasControlDown() ? 0.5F : 2.0F);
        float nextScale = Mth.clamp(
                selected.scale() + direction * step,
                GiantessDummyEntity.MIN_SCALE,
                GiantessDummyEntity.MAX_SCALE
        );
        this.sendAction(selected, ModNetwork.ACTION_SET_SCALE, nextScale, true, false);
    }

    private void selectGiantess(GiantessSummary summary) {
        this.selectedUuid = summary.uuid();
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                summary.uuid(), ModNetwork.ACTION_SELECT_BIND, 0.0F, false));
        this.rebuildWidgets();
    }

    private void cycleSelection(int delta) {
        if (this.summaries.isEmpty()) {
            return;
        }
        int curIndex = 0;
        if (this.selectedUuid != null) {
            for (int i = 0; i < this.summaries.size(); i++) {
                if (this.summaries.get(i).uuid().equals(this.selectedUuid)) {
                    curIndex = i;
                    break;
                }
            }
        }
        int nextIndex = Math.floorMod(curIndex + delta, this.summaries.size());
        this.page = nextIndex / Math.max(1, this.itemsPerPage);
        this.selectGiantess(this.summaries.get(nextIndex));
    }

    private void changePage(int delta) {
        int nextPage = Mth.clamp(this.page + delta, 0, this.getMaxPage());
        if (nextPage != this.page) {
            this.page = nextPage;
            this.clearDeleteConfirm();
            this.rebuildWidgets();
        }
    }

    private void cycleQuickMode(int delta) {
        int nextMode = Math.floorMod(this.quickMode + delta, GiantessControllerItem.MODE_COUNT);
        this.quickMode = nextMode;
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_QUICK_MODE, nextMode, true));
        this.rebuildWidgets();
    }

    private void toggleThrowFallDamage() {
        this.throwFallDamage = !this.throwFallDamage;
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_THROW_FALL_DAMAGE, 0.0F, true));
        this.rebuildWidgets();
    }

    private static int findModelIndex(List<GiantessModelDescriptor> allModels, String modelId) {
        for (int i = 0; i < allModels.size(); i++) {
            if (allModels.get(i).modelId().equals(modelId)) {
                return i;
            }
        }
        return -1;
    }

    private static Component buildModelTooltip(
            String modelId,
            @Nullable GiantessModelDescriptor desc,
            int totalModels
    ) {
        Component clickHint = Component.empty()
                .append(SilverKeyIcons.mouseLeft())
                .append(SilverKeyIcons.text(" 下一个 · ", ChatFormatting.GRAY))
                .append(SilverKeyIcons.mouseRight())
                .append(SilverKeyIcons.text(String.format(" 上一个（共 %d 个可用）", totalModels), ChatFormatting.GRAY));
        if (desc == null) {
            return Component.literal(String.format(
                    "模型 ID：%s\n§c当前客户端未安装该外置模型包（渲染已自动回退内置精模）\n", modelId))
                    .append(clickHint);
        }
        return Component.literal(String.format(
                "%s  [%s]\n作者：%s\nID：%s\n骨架对齐：%s\n%s\n",
                desc.displayName(),
                desc.external() ? "外置模型包" : "内置模型",
                desc.author(),
                desc.modelId(),
                desc.rigSummary(),
                desc.description()
        )).append(clickHint);
    }

    private void cycleSelectedModel(@Nullable GiantessSummary selected, int delta) {
        if (selected == null) {
            return;
        }
        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        if (allModels.isEmpty()) {
            return;
        }
        String currentId = GiantessModelCatalog.normalizeModelId(selected.modelPreset());
        int idx = findModelIndex(allModels, currentId);
        int nextIdx = idx < 0 ? 0 : Math.floorMod(idx + delta, allModels.size());
        String nextModelId = allModels.get(nextIdx).modelId();
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessSetModelPacket(
                selected.uuid(), nextModelId, GiantessModelCatalog.getRigProportions(nextModelId), true));
    }

    private void reloadExternalModelPacks() {
        ExternalModelPackLoader.LoadReport report = ExternalModelRegistry.getInstance().reloadNow();
        if (this.minecraft != null && this.minecraft.player != null) {
            String msg = String.format("§a[模型包热重载] 已扫描 %d 个包，成功加载 %d 个外置模型",
                    report.scannedPackCount(), report.entries().size());
            if (report.skippedEncryptedCount() > 0) {
                msg += String.format(" §7(跳过 %d 个加密 .ysm)", report.skippedEncryptedCount());
            }
            this.minecraft.player.displayClientMessage(Component.literal(msg), true);
        }
        this.rebuildWidgets();
    }

    private void requestRefresh() {
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SRequestGiantessListPacket(false));
    }

    private void addActionButton(int x, int y, int w, int h,
                                 String iconGlyph, ChatFormatting iconColor,
                                 String label, ChatFormatting textColor, String tooltipText,
                                 @Nullable GiantessSummary selected, int actionId,
                                 boolean closeAfter, boolean enabled) {
        Component buttonText = UiIcons.buttonLabel(this.font, w, iconGlyph, iconColor, label, textColor);
        Button button = Button.builder(buttonText,
                btn -> this.sendAction(selected, actionId, 0.0F, !closeAfter, closeAfter))
                .bounds(x, y, w, h)
                .tooltip(Tooltip.create(Component.literal(tooltipText)))
                .build();
        button.active = (selected != null) && enabled;
        this.addRenderableWidget(button);
    }

    private void sendAction(@Nullable GiantessSummary selected, int actionId, float floatValue,
                            boolean refreshGui, boolean closeAfter) {
        if (selected == null) {
            return;
        }
        this.clearDeleteConfirm();
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                selected.uuid(), actionId, floatValue, refreshGui));
        if (closeAfter && this.minecraft != null) {
            this.minecraft.setScreen(null);
        }
    }

    @Nullable
    private GiantessSummary getSelectedSummary() {
        if (this.selectedUuid != null) {
            for (GiantessSummary summary : this.summaries) {
                if (summary.uuid().equals(this.selectedUuid)) {
                    return summary;
                }
            }
        }
        return this.summaries.isEmpty() ? null : this.summaries.get(0);
    }

    @Override
    public void tick() {
        super.tick();
        if (this.confirmDelete) {
            if (System.currentTimeMillis() > this.confirmDeleteExpireMs) {
                this.clearDeleteConfirm();
            }
            if (this.deleteButton != null) {
                this.deleteButton.setMessage(this.getDeleteButtonLabel(this.deleteButtonW));
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 右键点击底部「Shift+右键快捷」或「模型」按钮时反向切换上一个
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (this.quickModeButton != null && this.quickModeButton.isMouseOver(mouseX, mouseY)) {
                this.cycleQuickMode(-1);
                return true;
            }
            if (this.modelSelectorButton != null && this.modelSelectorButton.isMouseOver(mouseX, mouseY)) {
                this.cycleSelectedModel(this.getSelectedSummary(), -1);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (mouseX >= this.panelLeft && mouseX <= this.panelLeft + LEFT_W
                && mouseY >= this.panelTop && mouseY <= this.panelTop + this.panelH
                && this.getMaxPage() > 0 && Math.abs(delta) > 0.0D) {
            this.changePage(delta > 0.0D ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && this.confirmDelete) {
            this.clearDeleteConfirm();
            if (this.deleteButton != null) {
                this.deleteButton.setMessage(this.getDeleteButtonLabel(this.deleteButtonW));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            this.requestRefresh();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_LEFT) {
            this.changePage(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_DOWN || keyCode == GLFW.GLFW_KEY_RIGHT) {
            this.changePage(1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP) {
            this.cycleSelection(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN) {
            this.cycleSelection(1);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);

        int left = this.panelLeft;
        int top = this.panelTop;
        int rightPanelX = left + LEFT_W + 8;
        int rightPanelW = this.panelW - LEFT_W - 15;

        // 外框与双栏底板
        graphics.fill(left, top, left + this.panelW, top + this.panelH, 0xDC141824);
        graphics.renderOutline(left, top, this.panelW, this.panelH, 0xFF4F5D7A);
        graphics.fill(left + 4, top + 4, left + LEFT_W - 2, top + this.panelH - 4, 0x30222A3D);
        graphics.fill(left + LEFT_W + 2, top + 6, left + LEFT_W + 3, top + this.panelH - 6, 0x805C6B8A);

        // 左侧标题与空态提示
        graphics.drawString(this.font, String.format("§b已放置巨人 (%d)", this.summaries.size()),
                left + 8, top + 10, 0xFFFFFF);
        if (this.summaries.isEmpty()) {
            graphics.drawString(this.font, "§7当前维度暂无巨人", left + 12, top + 42, 0xAAAAAA);
            graphics.drawString(this.font, "§8请先用刷怪蛋放置", left + 12, top + 55, 0x888888);
        }

        // 右侧顶部摘要信息（安全截断防止溢出）
        GiantessSummary selected = this.getSelectedSummary();
        if (selected != null) {
            String header = String.format("§f%s  §d%.1fx(%d格)  §a[%s]",
                    selected.label(), selected.scale(), Math.round(selected.scale() * 2.0F), selected.getStatusText());
            String coords = String.format("§7(%.0f,%.0f,%.0f) 距%.0fm 步伐:%s 模型:%s",
                    selected.x(), selected.y(), selected.z(), selected.distance(),
                    GiantessDummyEntity.getPaceModeDisplayName(selected.paceMode()),
                    GiantessDummyEntity.getModelPresetDisplayName(selected.modelPreset()));
            graphics.drawString(this.font, this.font.plainSubstrByWidth(header, rightPanelW),
                    rightPanelX, top + 6, 0xFFFFFF);
            graphics.drawString(this.font, this.font.plainSubstrByWidth(coords, rightPanelW),
                    rightPanelX, top + 16, 0xCCCCCC);
        } else {
            graphics.drawString(this.font, "§7未选中任何巨人（底部可切快捷动作）",
                    rightPanelX, top + 10, 0xAAAAAA);
        }

        // 右侧 8 行内联图标+标签（垂直居中对齐各行按钮；声音行静音时切换静音图标）
        int textOffsetY = (this.rightBtnH - 8) / 2;
        boolean muted = selected != null && selected.soundScale() < 0.05F;
        for (int i = 0; i < ROW_LABELS.length; i++) {
            int rowY = this.getRowY(i);
            if (i == 5 || i == 7) {
                // 在「移动」与「管理」上方画极淡分隔线增强视觉分组
                graphics.fill(rightPanelX, rowY - 2, rightPanelX + rightPanelW, rowY - 1, 0x40687BA0);
            }
            String iconGlyph = (i == 4 && muted) ? UiIcons.SOUND_MUTE : ROW_ICONS[i];
            ChatFormatting iconColor = (i == 4 && muted) ? ChatFormatting.GRAY : ChatFormatting.YELLOW;
            Component rowHeader = UiIcons.label(iconGlyph, iconColor, ROW_LABELS[i], ChatFormatting.YELLOW);
            graphics.drawString(this.font, rowHeader, rightPanelX, rowY + textOffsetY, 0xFFFFFF);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
