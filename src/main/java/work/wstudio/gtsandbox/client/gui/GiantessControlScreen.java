package work.wstudio.gtsandbox.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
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
 * 巨大娘实体管理与快捷行为控制终端（手持控制终端右键打开）：
 * <ul>
 *     <li>顶部标题栏：标题、实体计数与关闭按钮；</li>
 *     <li>左侧目标栏：扁平可选实体列表（含缩放/状态徽章、距离、滚轮翻页与刷新）；</li>
 *     <li>右侧分层区：目标摘要卡 + 3 个功能标签页（常用控制 / 外观与声音 / 传送与管理）+ 卡片化分组；</li>
 *     <li>底部快捷条：全局配置手持终端 {@code Shift+右键} 快捷动作。</li>
 * </ul>
 */
public class GiantessControlScreen extends Screen {

    private static final int MAX_PANEL_W = 468;
    private static final int MAX_PANEL_H = 304;
    private static final int MIN_PANEL_W = 368;
    private static final int MIN_PANEL_H = 232;
    private static final int LEFT_W = 136;
    private static final int TITLE_BAR_H = 22;
    private static final int CARD_PAD_X = 6;

    private static final int TAB_CONTROL = 0;
    private static final int TAB_APPEARANCE = 1;
    private static final int TAB_MANAGE = 2;
    private static final int TAB_COUNT = 3;

    private static final int MAX_ITEMS_PER_PAGE = 10;
    private static final int MIN_ITEMS_PER_PAGE = 4;
    private static final long DELETE_CONFIRM_TIMEOUT_MS = 5000L;    // 删除二次确认自动复位时间

    private static final float[] SCALE_PRESETS = {5.0F, 10.0F, 20.0F, 35.0F, 50.0F, 60.0F};
    private static final float[] SOUND_PRESETS = {0.0F, 0.5F, 1.0F, 2.0F, 3.5F};
    private static final String[] SOUND_LABELS = {"静音", "0.5x", "默认", "2.0x", "3.5x"};
    private static final String[] SHORT_POSTURE_NAMES = {"站立", "坐下", "单膝", "趴下", "猫睡"};
    private static final String[] TAB_LABELS = {"常用控制", "外观与声音", "传送与管理"};
    private static final String[] TAB_ICONS = {UiIcons.INTERACT, UiIcons.MODEL, UiIcons.MANAGE};

    private List<GiantessSummary> summaries = new ArrayList<>();
    @Nullable
    private UUID selectedUuid;
    private int quickMode;
    private boolean throwFallDamage;
    private int activeTab = TAB_CONTROL;
    private int page = 0;
    private boolean confirmDelete = false;
    private long confirmDeleteExpireMs = 0L;

    // 自适应布局缓存（init / render / mouseScrolled 严格同源，保证零重叠）
    private int panelW;
    private int panelH;
    private int panelLeft;
    private int panelTop;
    private int rightX;
    private int rightW;
    private int summaryY;
    private int summaryH;
    private int tabY;
    private int tabH;
    private int contentTop;
    private int contentH;
    private int cardGap;
    private int bottomBarY;
    private int bottomBarH;
    private int itemsPerPage = MAX_ITEMS_PER_PAGE;
    private int listRowStep = 22;
    private int listRowH = 20;

    // 当前标签页 3 张卡片的纵向几何缓存（供 render 绘制边框与标题）
    private int card0Y;
    private int card0H;
    private int card1Y;
    private int card1H;
    private int card2Y;
    private int card2H;

    @Nullable
    private TerminalButton deleteButton;
    private int deleteButtonW = 76;
    @Nullable
    private TerminalButton quickModeButton;
    @Nullable
    private TerminalButton modelSelectorButton;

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

        boolean compact = this.panelH < 252;
        this.bottomBarH = compact ? 18 : 20;
        this.bottomBarY = this.panelTop + this.panelH - this.bottomBarH - 6;

        this.rightX = this.panelLeft + LEFT_W + 8;
        this.rightW = this.panelW - LEFT_W - 15;

        // 右侧垂直三段：摘要卡 -> 标签栏 -> 三张分组卡片
        this.summaryY = this.panelTop + TITLE_BAR_H + 6;
        this.summaryH = compact ? 30 : 34;
        this.cardGap = compact ? 4 : 6;

        this.tabY = this.summaryY + this.summaryH + (compact ? 4 : 6);
        this.tabH = compact ? 18 : 20;

        this.contentTop = this.tabY + this.tabH + (compact ? 4 : 6);
        this.contentH = Math.max(96, (this.bottomBarY - 6) - this.contentTop);

        // 按标签页权重精确分配 3 张卡片高度，确保总和严丝合缝
        int usableH = this.contentH - this.cardGap * 2;
        if (this.activeTab == TAB_CONTROL) {
            this.card0H = Math.round(usableH * 0.30F);
            this.card1H = Math.round(usableH * 0.30F);
            this.card2H = usableH - this.card0H - this.card1H;
        } else if (this.activeTab == TAB_APPEARANCE) {
            this.card0H = Math.round(usableH * 0.32F);
            this.card1H = Math.round(usableH * 0.37F);
            this.card2H = usableH - this.card0H - this.card1H;
        } else {
            this.card0H = Math.round(usableH * 0.30F);
            this.card1H = Math.round(usableH * 0.33F);
            this.card2H = usableH - this.card0H - this.card1H;
        }
        this.card0Y = this.contentTop;
        this.card1Y = this.card0Y + this.card0H + this.cardGap;
        this.card2Y = this.card1Y + this.card1H + this.cardGap;

        // 左侧列表条目数自适应可用高度
        int listTop = this.panelTop + TITLE_BAR_H + 19;
        this.listRowStep = compact ? 19 : 22;
        this.listRowH = this.listRowStep - 2;
        int listAvailH = (this.bottomBarY - 6) - listTop;
        this.itemsPerPage = Mth.clamp(listAvailH / this.listRowStep, MIN_ITEMS_PER_PAGE, MAX_ITEMS_PER_PAGE);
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

    private void switchTab(int tabIndex) {
        int nextTab = Math.floorMod(tabIndex, TAB_COUNT);
        if (nextTab == this.activeTab) {
            return;
        }
        this.activeTab = nextTab;
        this.clearDeleteConfirm();
        this.computeLayout();
        this.rebuildWidgets();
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

        GiantessSummary selected = this.getSelectedSummary();

        this.buildHeaderWidgets();
        this.buildSidebarWidgets();
        this.buildTabBarWidgets();

        switch (this.activeTab) {
            case TAB_CONTROL -> this.buildControlTab(selected);
            case TAB_APPEARANCE -> this.buildAppearanceTab(selected);
            case TAB_MANAGE -> this.buildManageTab(selected);
            default -> this.buildControlTab(selected);
        }

        this.buildFooterWidgets();
    }

    // ==================== 1. 顶部标题栏 ====================
    private void buildHeaderWidgets() {
        int closeSize = 14;
        int closeX = this.panelLeft + this.panelW - closeSize - 5;
        int closeY = this.panelTop + (TITLE_BAR_H - closeSize) / 2;
        this.addRenderableWidget(TerminalButton.of(
                closeX, closeY, closeSize, closeSize,
                Component.literal("×"),
                btn -> this.onClose(),
                TerminalButton.Variant.CLOSE,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("关闭面板 "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE)))
        ));
    }

    // ==================== 2. 左侧实体列表栏 ====================
    private void buildSidebarWidgets() {
        int listX = this.panelLeft + 6;
        int listY = this.panelTop + TITLE_BAR_H + 19;
        int listItemW = LEFT_W - 12;
        int startIdx = this.page * this.itemsPerPage;
        int endIdx = Math.min(this.summaries.size(), startIdx + this.itemsPerPage);

        for (int i = startIdx; i < endIdx; i++) {
            GiantessSummary summary = this.summaries.get(i);
            boolean isSelected = summary.uuid().equals(this.selectedUuid);

            Component stateBadge = Component.empty();
            if (summary.grabState() != GiantessDummyEntity.GRAB_IDLE) {
                stateBadge = Component.empty()
                        .append(SilverKeyIcons.text(" "))
                        .append(UiIcons.icon(UiIcons.INTERACT, ChatFormatting.YELLOW));
            } else if (summary.following()) {
                stateBadge = Component.empty()
                        .append(SilverKeyIcons.text(" "))
                        .append(UiIcons.icon(UiIcons.FOLLOW, ChatFormatting.GREEN));
            }

            String suffix = String.format(" §f%.0fx §8%.0fm", summary.scale(), summary.distance());
            int fixedW = this.font.width(stateBadge) + this.font.width(suffix) + 12;
            int maxLabelW = Math.max(20, listItemW - fixedW);
            String clippedLabel = this.font.plainSubstrByWidth(summary.label(), maxLabelW);

            Component rowLabel = Component.empty()
                    .append(SilverKeyIcons.text(clippedLabel, isSelected ? ChatFormatting.WHITE : ChatFormatting.GRAY))
                    .append(stateBadge)
                    .append(Component.literal(suffix));

            int rowY = listY + (i - startIdx) * this.listRowStep;
            this.addRenderableWidget(TerminalButton.listItem(
                    listX, rowY, listItemW, this.listRowH,
                    rowLabel,
                    btn -> this.selectGiantess(summary),
                    isSelected,
                    Tooltip.create(Component.literal(String.format(
                            "%s\n体型：%.1fx（约 %d 格）\n状态：%s\n距离：%.1f 格",
                            summary.label(), summary.scale(), Math.round(summary.scale() * 2.0F),
                            summary.getStatusText(), summary.distance())))
            ));
        }

        // 左栏底部：翻页与刷新
        int totalPages = this.getMaxPage() + 1;
        TerminalButton prevBtn = TerminalButton.of(
                listX, this.bottomBarY, 20, this.bottomBarH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT),
                btn -> this.changePage(-1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("上一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll())))
        );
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
        this.addRenderableWidget(TerminalButton.of(
                listX + 22, this.bottomBarY, listItemW - 44, this.bottomBarH,
                refreshLabel,
                btn -> this.requestRefresh(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.letterKeyCap('R').withStyle(ChatFormatting.YELLOW))
                        .append(SilverKeyIcons.text(" 重新拉取当前维度巨人列表")))
        ));

        TerminalButton nextBtn = TerminalButton.of(
                listX + listItemW - 20, this.bottomBarY, 20, this.bottomBarH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.changePage(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("下一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll())))
        );
        nextBtn.active = (this.page + 1) < totalPages;
        this.addRenderableWidget(nextBtn);
    }

    // ==================== 3. 标签页切换栏 ====================
    private void buildTabBarWidgets() {
        int gap = 3;
        int tabW = (this.rightW - gap * (TAB_COUNT - 1)) / TAB_COUNT;
        for (int i = 0; i < TAB_COUNT; i++) {
            int tabIdx = i;
            boolean isActive = (i == this.activeTab);
            int x = this.rightX + i * (tabW + gap);
            int w = (i == TAB_COUNT - 1) ? (this.rightX + this.rightW - x) : tabW;

            Component tabLabel = UiIcons.buttonLabel(
                    this.font, w,
                    TAB_ICONS[i], isActive ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                    TAB_LABELS[i], isActive ? ChatFormatting.WHITE : ChatFormatting.GRAY);
            this.addRenderableWidget(TerminalButton.of(
                    x, this.tabY, w, this.tabH,
                    tabLabel,
                    btn -> this.switchTab(tabIdx),
                    isActive ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                    Tooltip.create(Component.empty()
                            .append(SilverKeyIcons.text(TAB_LABELS[i] + " "))
                            .append(SilverKeyIcons.letterKeyCap((char) ('1' + i)).withStyle(ChatFormatting.YELLOW)))
            ));
        }
    }

    // ==================== 标签页 0：常用控制 ====================
    private void buildControlTab(@Nullable GiantessSummary selected) {
        boolean isGrabbing = selected != null && selected.grabState() != GiantessDummyEntity.GRAB_IDLE;
        boolean isFollowing = selected != null && selected.following();
        int innerX = this.rightX + CARD_PAD_X;
        int innerW = this.rightW - CARD_PAD_X * 2;

        // 卡片 0：移动指令
        int c0BtnH = Math.min(22, Math.max(16, this.card0H - 22));
        int c0BtnY = cardContentY(this.card0Y, this.card0H, c0BtnH);
        int gap = 4;
        int w4 = (innerW - gap * 3) / 4;
        this.addActionButton(innerX, c0BtnY, w4, c0BtnH,
                UiIcons.MOVE, ChatFormatting.AQUA, "走到准星", ChatFormatting.WHITE,
                TerminalButton.Variant.ACCENT_AQUA,
                "让目标大步走到当前准星位置（关闭面板）", selected, ModNetwork.ACTION_GOTO_LOOK, true, true);
        this.addActionButton(innerX + (w4 + gap), c0BtnY, w4, c0BtnH,
                UiIcons.RUSH, ChatFormatting.GOLD, "奔袭(A)", ChatFormatting.GOLD,
                TerminalButton.Variant.ACCENT_GOLD,
                "使用压迫感 A 类大步全力奔向准星位置，抵达后自动恢复", selected, ModNetwork.ACTION_RUSH_LOOK, true, true);
        this.addActionButton(innerX + (w4 + gap) * 2, c0BtnY, w4, c0BtnH,
                UiIcons.FOLLOW, isFollowing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isFollowing ? "跟随中" : "开跟随", isFollowing ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                isFollowing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.NORMAL,
                "切换宏观跟随模式", selected, ModNetwork.ACTION_TOGGLE_FOLLOW, false, true);
        this.addActionButton(innerX + (w4 + gap) * 3, c0BtnY, innerW - (w4 + gap) * 3, c0BtnH,
                UiIcons.STOP, ChatFormatting.RED, "停止", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "立即取消当前行走/跟随/奔袭指令", selected, ModNetwork.ACTION_STOP, false, true);

        // 卡片 1：肢体互动
        int c1BtnH = Math.min(22, Math.max(16, this.card1H - 22));
        int c1BtnY = cardContentY(this.card1Y, this.card1H, c1BtnH);
        int w5 = (innerW - gap * 4) / 5;
        this.addActionButton(innerX, c1BtnY, w5, c1BtnH,
                UiIcons.INTERACT, ChatFormatting.WHITE, "抓取", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "触发右臂 IK 伸手抓取你", selected, ModNetwork.ACTION_GRAB, true, true);
        this.addActionButton(innerX + (w5 + gap), c1BtnY, w5, c1BtnH,
                UiIcons.SHOULDER, ChatFormatting.LIGHT_PURPLE, "放肩", ChatFormatting.LIGHT_PURPLE,
                TerminalButton.Variant.ACCENT_PURPLE,
                "温柔放到肩膀上（放上后仍可自由行走）", selected, ModNetwork.ACTION_PLACE_SHOULDER, true, true);
        this.addActionButton(innerX + (w5 + gap) * 2, c1BtnY, w5, c1BtnH,
                UiIcons.RELEASE, isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "放下", isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                isGrabbing ? "温柔把当前抓握目标放回地面" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_RELEASE, true, isGrabbing);
        this.addActionButton(innerX + (w5 + gap) * 3, c1BtnY, w5, c1BtnH,
                UiIcons.THROW, isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                "抛出", isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION,
                isGrabbing ? "立即将当前抓握目标抛出去" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_THROW, true, isGrabbing);
        this.addActionButton(innerX + (w5 + gap) * 4, c1BtnY, innerW - (w5 + gap) * 4, c1BtnH,
                UiIcons.CLIMB, ChatFormatting.AQUA, "攀爬", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "尝试向面前高处台沿执行双手撑地攀爬", selected, ModNetwork.ACTION_CLIMB, true, true);

        // 卡片 2：步伐与姿态（双行紧凑分段选择器）
        boolean hasSelection = selected != null;
        int labelW = 26;
        int segX = innerX + labelW;
        int segW = innerW - labelW;
        int headerSpace = this.card2H < 52 ? 12 : 16;
        int rowGap = this.card2H < 52 ? 2 : 4;
        int rowH = Math.max(13, Math.min(19, (this.card2H - headerSpace - rowGap - 5) / 2));
        int paceY = this.card2Y + headerSpace;
        int postureY = paceY + rowH + rowGap;

        int paceGap = 3;
        int paceBtnW = (segW - paceGap * (GiantessDummyEntity.PACE_COUNT - 1)) / GiantessDummyEntity.PACE_COUNT;
        int currentPace = selected != null ? selected.paceMode() : GiantessDummyEntity.PACE_AUTO;
        for (int i = 0; i < GiantessDummyEntity.PACE_COUNT; i++) {
            int paceIdx = i;
            boolean active = hasSelection && paceIdx == currentPace;
            int bx = segX + i * (paceBtnW + paceGap);
            int bw = (i == GiantessDummyEntity.PACE_COUNT - 1) ? (segX + segW - bx) : paceBtnW;
            TerminalButton btn = TerminalButton.of(
                    bx, paceY, bw, rowH,
                    SilverKeyIcons.text(GiantessDummyEntity.getPaceModeDisplayName(paceIdx),
                            active ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_PACE, paceIdx, true, false),
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                    Tooltip.create(Component.literal("日常自动 B 类直立跑；压迫感 A 类大步奔袭需指令触发"))
            );
            btn.active = hasSelection;
            this.addRenderableWidget(btn);
        }

        int posGap = 3;
        int posBtnW = (segW - posGap * (GiantessDummyEntity.POSTURE_COUNT - 1)) / GiantessDummyEntity.POSTURE_COUNT;
        int currentPosture = selected != null ? selected.posture() : GiantessDummyEntity.POSTURE_STANDING;
        for (int i = 0; i < GiantessDummyEntity.POSTURE_COUNT; i++) {
            int postureIdx = i;
            boolean active = hasSelection && postureIdx == currentPosture;
            int bx = segX + i * (posBtnW + posGap);
            int bw = (i == GiantessDummyEntity.POSTURE_COUNT - 1) ? (segX + segW - bx) : posBtnW;
            TerminalButton btn = TerminalButton.of(
                    bx, postureY, bw, rowH,
                    SilverKeyIcons.text(SHORT_POSTURE_NAMES[i],
                            active ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_POSTURE, postureIdx, true, false),
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            );
            btn.active = hasSelection;
            this.addRenderableWidget(btn);
        }
    }

    // ==================== 标签页 1：外观与声音 ====================
    private void buildAppearanceTab(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int innerX = this.rightX + CARD_PAD_X;
        int innerW = this.rightW - CARD_PAD_X * 2;

        // 卡片 0：体型缩放（6 预设 + 微调 -/+）
        int c0BtnH = Math.min(21, Math.max(16, this.card0H - 22));
        int c0BtnY = cardContentY(this.card0Y, this.card0H, c0BtnH);
        int adjustPairW = 46;
        int presetAreaW = innerW - adjustPairW - 5;
        int presetGap = 3;
        int presetW = (presetAreaW - presetGap * (SCALE_PRESETS.length - 1)) / SCALE_PRESETS.length;
        for (int i = 0; i < SCALE_PRESETS.length; i++) {
            float presetScale = SCALE_PRESETS[i];
            boolean isCurrent = hasSelection && Math.abs(selected.scale() - presetScale) < 0.5F;
            int bx = innerX + i * (presetW + presetGap);
            int bw = (i == SCALE_PRESETS.length - 1) ? (innerX + presetAreaW - bx) : presetW;
            TerminalButton presetBtn = TerminalButton.of(
                    bx, c0BtnY, bw, c0BtnH,
                    SilverKeyIcons.text(Math.round(presetScale) + "x",
                            isCurrent ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_SCALE, presetScale, true, false),
                    isCurrent ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            );
            presetBtn.active = hasSelection;
            this.addRenderableWidget(presetBtn);
        }
        int adjustX = innerX + presetAreaW + 5;
        int adjustW = (adjustPairW - 2) / 2;
        TerminalButton minusBtn = TerminalButton.of(
                adjustX, c0BtnY, adjustW, c0BtnH,
                Component.literal("-"),
                btn -> this.adjustScale(selected, -1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("缩小体型：点击 -2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -10 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -0.5")))
        );
        minusBtn.active = hasSelection;
        this.addRenderableWidget(minusBtn);

        TerminalButton plusBtn = TerminalButton.of(
                adjustX + adjustW + 2, c0BtnY, adjustPairW - adjustW - 2, c0BtnH,
                Component.literal("+"),
                btn -> this.adjustScale(selected, 1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("放大体型：点击 +2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +10 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +0.5")))
        );
        plusBtn.active = hasSelection;
        this.addRenderableWidget(plusBtn);

        // 卡片 1：模型外观切换与热重载
        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        String currentModelId = selected != null
                ? GiantessModelCatalog.normalizeModelId(selected.modelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
        int currentModelIdx = findModelIndex(allModels, currentModelId);
        GiantessModelDescriptor currentDesc = GiantessModelCatalog.findDescriptor(currentModelId);

        int c1BtnH = Math.min(22, Math.max(16, this.card1H - 32));
        int c1BtnY = this.card1Y + (this.card1H < 52 ? 13 : 18);
        int navBtnW = 20;
        int reloadBtnW = 46;
        int gap = 3;
        int centerBtnW = Math.max(60, innerW - navBtnW * 2 - reloadBtnW - gap * 3);

        TerminalButton prevModelBtn = TerminalButton.of(
                innerX, c1BtnY, navBtnW, c1BtnH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT),
                btn -> this.cycleSelectedModel(selected, -1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("切换到上一个内置/外置模型"))
        );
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

        TerminalButton selectorBtn = TerminalButton.of(
                innerX + navBtnW + gap, c1BtnY, centerBtnW, c1BtnH,
                centerLabel,
                btn -> this.cycleSelectedModel(selected, 1),
                isExternalModel ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(buildModelTooltip(currentModelId, currentDesc, allModels.size()))
        );
        selectorBtn.active = hasSelection && !allModels.isEmpty();
        this.modelSelectorButton = selectorBtn;
        this.addRenderableWidget(selectorBtn);

        TerminalButton nextModelBtn = TerminalButton.of(
                innerX + navBtnW + gap + centerBtnW + gap, c1BtnY, navBtnW, c1BtnH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.cycleSelectedModel(selected, 1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("切换到下一个内置/外置模型"))
        );
        nextModelBtn.active = hasSelection && allModels.size() > 1;
        this.addRenderableWidget(nextModelBtn);

        Component reloadLabel = UiIcons.buttonLabel(this.font, reloadBtnW,
                UiIcons.REFRESH, ChatFormatting.YELLOW, "重载", ChatFormatting.YELLOW);
        this.addRenderableWidget(TerminalButton.of(
                innerX + navBtnW * 2 + centerBtnW + gap * 3, c1BtnY, reloadBtnW, c1BtnH,
                reloadLabel,
                btn -> this.reloadExternalModelPacks(),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.literal(
                        "无重启热重载 data/gtsandbox/models/ 外置模型包\n当前已加载外置模型："
                                + GiantessModelCatalog.getExternalModelCount() + " 个"))
        ));

        // 卡片 2：脚步声音倍率
        int c2BtnH = Math.min(20, Math.max(15, this.card2H - 28));
        int c2BtnY = this.card2Y + (this.card2H < 48 ? 13 : 17);
        int sndGap = 3;
        int sndBtnW = (innerW - sndGap * (SOUND_PRESETS.length - 1)) / SOUND_PRESETS.length;
        for (int i = 0; i < SOUND_PRESETS.length; i++) {
            float multiplier = SOUND_PRESETS[i];
            boolean isCurrent = hasSelection && Math.abs(selected.soundScale() - multiplier) < 0.05F;
            int bx = innerX + i * (sndBtnW + sndGap);
            int bw = (i == SOUND_PRESETS.length - 1) ? (innerX + innerW - bx) : sndBtnW;
            TerminalButton soundBtn = TerminalButton.of(
                    bx, c2BtnY, bw, c2BtnH,
                    SilverKeyIcons.text(SOUND_LABELS[i],
                            isCurrent ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_SET_SOUND, multiplier, true, false),
                    isCurrent ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            );
            soundBtn.active = hasSelection;
            this.addRenderableWidget(soundBtn);
        }
    }

    // ==================== 标签页 2：传送与管理 ====================
    private void buildManageTab(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int innerX = this.rightX + CARD_PAD_X;
        int innerW = this.rightW - CARD_PAD_X * 2;

        // 卡片 0：位置传送（2 个宽大清晰按钮，文案直白明确）
        int c0BtnH = Math.min(22, Math.max(16, this.card0H - 22));
        int c0BtnY = cardContentY(this.card0Y, this.card0H, c0BtnH);
        int tpGap = 6;
        int tpW = (innerW - tpGap) / 2;
        this.addActionButton(innerX, c0BtnY, tpW, c0BtnH,
                UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE, "传送到GTS", ChatFormatting.WHITE,
                TerminalButton.Variant.ACCENT_PURPLE,
                "把你传送到选中巨娘身旁的观察位置", selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);
        this.addActionButton(innerX + tpW + tpGap, c0BtnY, innerW - tpW - tpGap, c0BtnH,
                UiIcons.TP_HERE, ChatFormatting.AQUA, "GTS传送到面前", ChatFormatting.WHITE,
                TerminalButton.Variant.ACCENT_AQUA,
                "将选中巨娘安全传送到你视线前方", selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);

        // 卡片 1：规则开关（左侧说明文字 + 右侧开关按钮）
        int toggleW = Math.min(92, Math.max(66, innerW / 3));
        int c1BtnH = Math.min(20, Math.max(16, this.card1H - 20));
        int c1BtnY = cardContentY(this.card1Y, this.card1H, c1BtnH);
        ChatFormatting fallColor = this.throwFallDamage ? ChatFormatting.RED : ChatFormatting.GREEN;
        Component fallLabel = UiIcons.buttonLabel(this.font, toggleW,
                UiIcons.FALL_DMG, fallColor, this.throwFallDamage ? "已开启" : "已关闭", fallColor);
        this.addRenderableWidget(TerminalButton.of(
                innerX + innerW - toggleW, c1BtnY, toggleW, c1BtnH,
                fallLabel,
                btn -> this.toggleThrowFallDamage(),
                this.throwFallDamage ? TerminalButton.Variant.DANGER : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(Component.literal(this.throwFallDamage
                        ? "投掷摔落伤害：已开启\n靠近预计落点平面范围时，按玩家当前高度结算原版摔落伤害"
                        : "投掷摔落伤害：已关闭\n被巨大娘抛飞落地不受摔落伤害"))
        ));

        // 卡片 2：危险操作（独立红框隔离，防止误触）
        int delW = Math.min(92, Math.max(70, innerW / 3));
        this.deleteButtonW = delW;
        int c2BtnH = Math.min(20, Math.max(16, this.card2H - 20));
        int c2BtnY = cardContentY(this.card2Y, this.card2H, c2BtnH);
        TerminalButton delBtn = TerminalButton.of(
                innerX + innerW - delW, c2BtnY, delW, c2BtnH,
                this.getDeleteButtonLabel(delW),
                btn -> {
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
                },
                this.confirmDelete ? TerminalButton.Variant.DANGER_CONFIRM : TerminalButton.Variant.DANGER,
                Tooltip.create(Component.literal("需连续点击两次确认删除（5 秒内未确认自动取消）"))
        );
        delBtn.active = hasSelection;
        this.deleteButton = delBtn;
        this.addRenderableWidget(delBtn);
    }

    // ==================== 4. 底部快捷动作配置栏 ====================
    private void buildFooterWidgets() {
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
        TerminalButton modeBtn = TerminalButton.of(
                this.rightX, this.bottomBarY, this.rightW, this.bottomBarH,
                modeLabel,
                btn -> this.cycleQuickMode(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(modeTooltip)
        );
        this.quickModeButton = modeBtn;
        this.addRenderableWidget(modeBtn);
    }

    private static int cardContentY(int cardY, int cardH, int btnH) {
        int headerH = cardH < 44 ? 12 : 16;
        int remainH = Math.max(0, cardH - headerH - btnH);
        return cardY + headerH + Math.max(1, (remainH - 2) / 2);
    }

    private Component getDeleteButtonLabel(int buttonWidth) {
        if (!this.confirmDelete) {
            return UiIcons.buttonLabel(this.font, buttonWidth,
                    UiIcons.DELETE, ChatFormatting.RED, "删除实体", ChatFormatting.RED);
        }
        long remainSec = Math.max(1L, (this.confirmDeleteExpireMs - System.currentTimeMillis() + 999L) / 1000L);
        return UiIcons.buttonLabel(this.font, buttonWidth,
                UiIcons.CONFIRM, ChatFormatting.WHITE, "确认(" + remainSec + "s)", ChatFormatting.WHITE);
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
                                 String label, ChatFormatting textColor,
                                 TerminalButton.Variant variant, String tooltipText,
                                 @Nullable GiantessSummary selected, int actionId,
                                 boolean closeAfter, boolean enabled) {
        Component buttonText = UiIcons.buttonLabel(this.font, w, iconGlyph, iconColor, label, textColor);
        TerminalButton button = TerminalButton.of(
                x, y, w, h,
                buttonText,
                btn -> this.sendAction(selected, actionId, 0.0F, !closeAfter, closeAfter),
                variant,
                Tooltip.create(Component.literal(tooltipText))
        );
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
                if (this.deleteButton != null) {
                    this.deleteButton.setVariant(TerminalButton.Variant.DANGER);
                }
            }
            if (this.deleteButton != null) {
                this.deleteButton.setMessage(this.getDeleteButtonLabel(this.deleteButtonW));
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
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
                this.deleteButton.setVariant(TerminalButton.Variant.DANGER);
                this.deleteButton.setMessage(this.getDeleteButtonLabel(this.deleteButtonW));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_1) {
            this.switchTab(TAB_CONTROL);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_2) {
            this.switchTab(TAB_APPEARANCE);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_3) {
            this.switchTab(TAB_MANAGE);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            this.switchTab(this.activeTab + (hasShiftDown() ? -1 : 1));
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

        // 1. 外框阴影感底板与结构分隔线
        graphics.fill(left, top, left + this.panelW, top + this.panelH, 0xEA121621);
        graphics.renderOutline(left, top, this.panelW, this.panelH, 0xFF3E4B68);
        // 顶部标题栏底色与底部分隔线
        graphics.fill(left + 1, top + 1, left + this.panelW - 1, top + TITLE_BAR_H, 0xFF192030);
        graphics.fill(left + 1, top + TITLE_BAR_H, left + this.panelW - 1, top + TITLE_BAR_H + 1, 0xFF33405C);
        // 左侧栏背景与垂直分隔线
        graphics.fill(left + 1, top + TITLE_BAR_H + 1, left + LEFT_W, top + this.panelH - 1, 0x55181F2F);
        graphics.fill(left + LEFT_W, top + TITLE_BAR_H + 1, left + LEFT_W + 1, top + this.panelH - 1, 0x9034415E);

        // 2. 顶部标题（状态圆点 + 名称 + 数量徽章）
        graphics.fill(left + 8, top + 8, left + 10, top + 14, 0xFF55C2FF);
        graphics.drawString(this.font, "§f巨大娘控制终端", left + 15, top + 7, 0xFFFFFF);
        String countPill = String.format(" %d ", this.summaries.size());
        int pillX = left + 15 + this.font.width("巨大娘控制终端") + 5;
        int pillW = this.font.width(countPill);
        graphics.fill(pillX, top + 6, pillX + pillW, top + 16, 0xFF26334D);
        graphics.renderOutline(pillX, top + 6, pillW, 10, 0xFF3E5278);
        graphics.drawString(this.font, countPill, pillX, top + 7, 0xFF8CD6FF);

        // 3. 左侧栏小标题与空态提示
        graphics.drawString(this.font, "§7目标列表", left + 8, top + TITLE_BAR_H + 7, 0xAAAAAA);
        if (this.summaries.isEmpty()) {
            graphics.drawString(this.font, "§7当前维度暂无巨人", left + 10, top + TITLE_BAR_H + 34, 0x999999);
            graphics.drawString(this.font, "§8请先用刷怪蛋放置", left + 10, top + TITLE_BAR_H + 47, 0x777777);
        }

        // 4. 右侧顶部：目标摘要卡片
        GiantessSummary selected = this.getSelectedSummary();
        this.renderSummaryCard(graphics, selected);

        // 5. 标签栏下方连接线
        graphics.fill(this.rightX, this.tabY + this.tabH - 1,
                this.rightX + this.rightW, this.tabY + this.tabH, 0xFF384866);

        // 6. 当前标签页的三张分组卡片
        switch (this.activeTab) {
            case TAB_CONTROL -> this.renderControlTabCards(graphics);
            case TAB_APPEARANCE -> this.renderAppearanceTabCards(graphics, selected);
            case TAB_MANAGE -> this.renderManageTabCards(graphics);
            default -> this.renderControlTabCards(graphics);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderSummaryCard(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int x = this.rightX;
        int y = this.summaryY;
        int w = this.rightW;
        int h = this.summaryH;

        graphics.fill(x, y, x + w, y + h, 0x851B2335);
        graphics.renderOutline(x, y, w, h, selected != null ? 0xFF3B4D70 : 0x60323E58);
        if (selected != null) {
            graphics.fill(x, y + 1, x + 2, y + h - 1, 0xFF45E6A8);
            int line1Y = y + (h < 32 ? 5 : 6);
            int line2Y = y + (h < 32 ? 17 : 19);

            // 状态徽章右对齐
            String statusText = " " + selected.getStatusText() + " ";
            int badgeW = this.font.width(statusText);
            int badgeX = x + w - badgeW - 6;
            boolean grabbing = selected.grabState() != GiantessDummyEntity.GRAB_IDLE;
            int badgeBg = grabbing ? 0xFF453618 : (selected.following() ? 0xFF1A3D34 : 0xFF253047);
            int badgeBorder = grabbing ? 0xFFC29638 : (selected.following() ? 0xFF38C98E : 0xFF44567A);
            int badgeColor = grabbing ? 0xFFFFD866 : (selected.following() ? 0xFF6BF2BC : 0xFFC8D4ED);
            graphics.fill(badgeX, line1Y - 1, badgeX + badgeW, line1Y + 9, badgeBg);
            graphics.renderOutline(badgeX, line1Y - 1, badgeW, 10, badgeBorder);
            graphics.drawString(this.font, statusText, badgeX, line1Y, badgeColor);

            // 名称 + 体型信息
            String scaleTag = String.format("  §d%.1fx(%d格)", selected.scale(), Math.round(selected.scale() * 2.0F));
            int maxNameW = Math.max(24, (badgeX - x - 14) - this.font.width(scaleTag));
            String clippedName = this.font.plainSubstrByWidth(selected.label(), maxNameW);
            graphics.drawString(this.font, "§f" + clippedName + scaleTag, x + 7, line1Y, 0xFFFFFF);

            // 第二行元数据
            String meta = String.format("§8(%.0f, %.0f, %.0f)  ·  距 %.0fm  ·  %s  ·  %s",
                    selected.x(), selected.y(), selected.z(), selected.distance(),
                    GiantessDummyEntity.getPaceModeDisplayName(selected.paceMode()),
                    GiantessDummyEntity.getModelPresetDisplayName(selected.modelPreset()));
            graphics.drawString(this.font, this.font.plainSubstrByWidth(meta, w - 14), x + 7, line2Y, 0xAAB4CC);
        } else {
            graphics.drawString(this.font, "§7未选中任何目标（请先在左侧选择或用刷怪蛋放置）",
                    x + 8, y + (h - 8) / 2, 0x999999);
        }
    }

    private void renderControlTabCards(GuiGraphics graphics) {
        this.renderCard(graphics, this.card0Y, this.card0H,
                UiIcons.MOVE, ChatFormatting.AQUA, "移动指令", "准星寻路 / 奔袭 / 跟随", false);
        this.renderCard(graphics, this.card1Y, this.card1H,
                UiIcons.INTERACT, ChatFormatting.LIGHT_PURPLE, "肢体互动", "抓取 / 放肩 / 抛出 / 攀爬", false);
        this.renderCard(graphics, this.card2Y, this.card2H,
                UiIcons.POSTURE, ChatFormatting.GREEN, "步伐与姿态", null, false);

        int innerX = this.rightX + CARD_PAD_X;
        int headerSpace = this.card2H < 52 ? 12 : 16;
        int rowGap = this.card2H < 52 ? 2 : 4;
        int rowH = Math.max(13, Math.min(19, (this.card2H - headerSpace - rowGap - 5) / 2));
        int paceY = this.card2Y + headerSpace + (rowH - 8) / 2;
        int postureY = this.card2Y + headerSpace + rowH + rowGap + (rowH - 8) / 2;
        graphics.drawString(this.font, "§7步伐", innerX, paceY, 0xAAAAAA);
        graphics.drawString(this.font, "§7姿态", innerX, postureY, 0xAAAAAA);
    }

    private void renderAppearanceTabCards(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        String scaleRight = selected != null
                ? String.format("§d%.1fx · 约 %d 格", selected.scale(), Math.round(selected.scale() * 2.0F))
                : "§8未选中";
        this.renderCard(graphics, this.card0Y, this.card0H,
                UiIcons.SCALE, ChatFormatting.AQUA, "体型缩放", scaleRight, false);

        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        String currentModelId = selected != null
                ? GiantessModelCatalog.normalizeModelId(selected.modelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
        GiantessModelDescriptor currentDesc = GiantessModelCatalog.findDescriptor(currentModelId);
        int extCount = GiantessModelCatalog.getExternalModelCount();
        String modelRight = String.format("§7内置 %d · 外置 %d",
                Math.max(0, allModels.size() - extCount),
                extCount);
        this.renderCard(graphics, this.card1Y, this.card1H,
                UiIcons.MODEL, ChatFormatting.GREEN, "模型外观", modelRight, false);

        // 在模型卡片底部展示作者/来源/骨架对齐摘要
        int metaY = this.card1Y + this.card1H - 11;
        if (this.card1H >= 50) {
            String descMeta = currentDesc != null
                    ? String.format("§8作者：%s  ·  %s  ·  %s",
                            currentDesc.author(),
                            currentDesc.external() ? "外置模型包" : "内置精模",
                            currentDesc.rigSummary())
                    : "§c当前客户端未安装该模型包（已回退内置精模）";
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(descMeta, this.rightW - CARD_PAD_X * 2),
                    this.rightX + CARD_PAD_X, metaY, 0x99A4BC);
        }

        boolean muted = selected != null && selected.soundScale() < 0.05F;
        String soundRight = selected != null
                ? (muted ? "§7已静音" : String.format("§a%.1fx 倍率", selected.soundScale()))
                : "§8未选中";
        this.renderCard(graphics, this.card2Y, this.card2H,
                muted ? UiIcons.SOUND_MUTE : UiIcons.SOUND,
                muted ? ChatFormatting.GRAY : ChatFormatting.YELLOW,
                "脚步声音", soundRight, false);

        // 迷你音量进度条
        if (selected != null && this.card2H >= 46) {
            int barX = this.rightX + CARD_PAD_X;
            int barW = this.rightW - CARD_PAD_X * 2;
            int barY = this.card2Y + this.card2H - 7;
            float ratio = Mth.clamp(selected.soundScale() / 3.5F, 0.0F, 1.0F);
            graphics.fill(barX, barY, barX + barW, barY + 3, 0xFF1A2233);
            int filledW = Math.round(barW * ratio);
            if (filledW > 0) {
                graphics.fill(barX, barY, barX + filledW, barY + 3, muted ? 0xFF5A657C : 0xFF45E6A8);
            }
        }
    }

    private void renderManageTabCards(GuiGraphics graphics) {
        this.renderCard(graphics, this.card0Y, this.card0H,
                UiIcons.TP_HERE, ChatFormatting.AQUA, "位置传送", "安全落点校验", false);
        this.renderCard(graphics, this.card1Y, this.card1H,
                UiIcons.FALL_DMG, this.throwFallDamage ? ChatFormatting.RED : ChatFormatting.GREEN,
                "物理与规则", null, false);
        this.renderCard(graphics, this.card2Y, this.card2H,
                UiIcons.DELETE, ChatFormatting.RED, "危险操作", "已隔离防误触", true);

        int innerX = this.rightX + CARD_PAD_X;
        int descMaxW = Math.max(40, this.rightW - CARD_PAD_X * 2 - 98);

        int ruleY = this.card1Y + Math.max(16, (this.card1H + 6) / 2);
        String ruleText = this.throwFallDamage
                ? "§f投掷摔落伤害：§c开启（按实际高度结算）"
                : "§f投掷摔落伤害：§a关闭（落地免疫伤害）";
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth(ruleText, descMaxW),
                innerX, ruleY - 4, 0xE6EBF5);

        int delY = this.card2Y + Math.max(16, (this.card2H + 6) / 2);
        String delDesc = this.confirmDelete
                ? "§c再次点击确认删除，或按 Esc 取消"
                : "§7从世界移除当前选中实体（需二次确认）";
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth(delDesc, descMaxW),
                innerX, delY - 4, 0xB8C0D4);
    }

    private void renderCard(GuiGraphics graphics, int y, int h,
                            String iconGlyph, ChatFormatting iconColor,
                            String title, @Nullable String rightHint, boolean danger) {
        int x = this.rightX;
        int w = this.rightW;
        int bg = danger ? 0x6529161D : 0x65192133;
        int border = danger ? 0x908C3946 : 0x70344363;
        graphics.fill(x, y, x + w, y + h, bg);
        graphics.renderOutline(x, y, w, h, border);

        int titleY = y + (h < 44 ? 3 : 5);
        Component titleComp = UiIcons.label(iconGlyph, iconColor, title,
                danger ? ChatFormatting.RED : ChatFormatting.WHITE);
        graphics.drawString(this.font, titleComp, x + CARD_PAD_X, titleY, 0xFFFFFF);

        if (rightHint != null && h >= 40) {
            int hintW = this.font.width(rightHint);
            graphics.drawString(this.font, rightHint, x + w - CARD_PAD_X - hintW, titleY, 0x8F9BB5);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
