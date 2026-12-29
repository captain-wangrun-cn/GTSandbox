package work.wstudio.gtsandbox.client.gui;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.client.GiantessPointSelectController;
import work.wstudio.gtsandbox.client.fx.GiantessCameraShakeHandler;
import work.wstudio.gtsandbox.client.model.ExternalModelPackLoader;
import work.wstudio.gtsandbox.client.model.ExternalModelRegistry;
import work.wstudio.gtsandbox.entity.ColossalTerrainSampler;
import work.wstudio.gtsandbox.entity.FootstepSafetyAvoidance;
import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.network.GiantessSummary;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.StompDamageRules;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 巨大娘控制终端（手持控制终端右键打开）：
 * <ul>
 *     <li>顶部标题栏：标题、实体计数、{@code 主页 / 数值 / 踩踏 / 设置} 页面切换与关闭按钮；</li>
 *     <li>左侧目标栏：扁平可选实体列表（含缩放/状态徽章、距离、滚轮翻页与刷新）；</li>
 *     <li>主页：实时全身 3D 预览（鼠标拖拽 360° 旋转）+ 模型外观切换与热重载 + 移动/踩踏袭击/肢体互动/传送；</li>
 *     <li>数值页：集中收纳体型缩放、脚步声、镜头晃动、踩踏伤害倍率与数值总览；</li>
 *     <li>踩踏页（创造限定，位于设置之前）：总开关、5 类目标独立 Switch 开关与主人认领；</li>
 *     <li>设置页：快捷动作、步伐方式与分类沙盒规则。</li>
 * </ul>
 */
public class GiantessControlScreen extends Screen {

    private static final int MAX_PANEL_W = 468;
    private static final int MAX_PANEL_H = 304;
    private static final int MIN_PANEL_W = 368;
    private static final int MIN_PANEL_H = 232;
    private static final int LEFT_W = 132;
    private static final int TITLE_BAR_H = 22;
    private static final int CARD_PAD_X = 6;
    private static final int FULL_BRIGHT_LIGHT = 15728880;          // 0xF000F0 预览全亮光照
    private static final float BASE_MODEL_HEIGHT_BLOCKS = 2.0F;     // 1.0x 基准身高（32px = 2 格）

    private static final int PAGE_MAIN = 0;
    private static final int PAGE_VALUES = 1;
    private static final int PAGE_STOMP = 2;
    private static final int PAGE_SETTINGS = 3;

    private static final int MAX_ITEMS_PER_PAGE = 10;
    private static final int MIN_ITEMS_PER_PAGE = 4;

    private static final float[] SCALE_PRESETS = {1.5F, 10.0F, 50.0F, 100.0F, 250.0F, 500.0F};
    private static final float[] SOUND_PRESETS = {0.0F, 0.5F, 1.0F, 2.0F, 3.5F, 5.0F};
    private static final float[] SHAKE_PRESETS = {0.0F, 0.5F, 1.0F, 1.5F, 2.0F, 2.5F, 3.0F};
    private static final float[] DAMAGE_PRESETS = {0.0F, 0.5F, 1.0F, 1.5F, 2.0F, 3.0F, 5.0F};
    private static final float[] QUICK_DAMAGE_PRESETS = {0.5F, 1.0F, 2.0F, 5.0F};
    private static final String[] SHORT_POSTURE_NAMES = {"站立", "坐下", "单膝", "趴下", "猫睡"};
    private static final String[] SHORT_AVOID_NAMES = {"谨慎", "友方", "放开"};

    private List<GiantessSummary> summaries = new ArrayList<>();
    @Nullable
    private UUID selectedUuid;
    private int quickMode;
    private boolean throwFallDamage;
    private StompDamageRules.Snapshot stompRules;
    private boolean visionEnabled = true;
    private int avoidanceModeId = FootstepSafetyAvoidance.AvoidanceMode.CAUTIOUS.getId();
    private int destructionLevelId = GiantessDestructionEngine.DestructionLevel.SOFT.getLevel();
    private boolean fullBodyDestruction = true;
    private boolean directedStompFollowGlobal = false;
    private boolean protectBuildings = true;
    private boolean survivalMode = false;
    private int activePage = PAGE_MAIN;
    private int listPage = 0;

    // 3D 全身预览交互状态（默认微侧 18° 展示立体感）
    private float previewYaw = 18.0F;
    private boolean draggingPreview = false;

    // 自适应布局缓存（init / render / 鼠标事件严格同源）
    private int panelW;
    private int panelH;
    private int panelLeft;
    private int panelTop;
    private int rightX;
    private int rightY;
    private int rightW;
    private int rightH;
    private int bottomBarY;
    private int bottomBarH;
    private int itemsPerPage = MAX_ITEMS_PER_PAGE;
    private int listRowStep = 22;
    private int listRowH = 20;

    // 主页：左侧全身预览框 +（创造模式）底部模型外观卡；右侧摘要与 4 张功能卡
    private int previewX;
    private int previewY;
    private int previewW;
    private int previewH;
    private int mainModelY;
    private int mainModelH;
    private int actionX;
    private int actionW;
    private int summaryY;
    private int summaryH;
    private int mainMoveY;
    private int mainMoveH;
    private int mainAttackY;
    private int mainAttackH;
    private int mainInteractY;
    private int mainInteractH;
    private int mainTpY;
    private int mainTpH;

    // 数值页与设置页共享双列宽度，各自保存独立卡片纵坐标
    private int setLeftX;
    private int setRightX;
    private int setColW;
    private int valL0Y;
    private int valL0H;
    private int valL1Y;
    private int valL1H;
    private int valR0Y;
    private int valR0H;
    private int valR1Y;
    private int valR1H;

    private int setL0Y;
    private int setL0H;
    private int setL1Y;
    private int setL1H;
    private int setR0Y;
    private int setR0H;
    private int setR1Y;
    private int setR1H;

    // 踩踏规则页：三张纵向卡片
    private int stompMasterY;
    private int stompMasterH;
    private int stompCatY;
    private int stompCatH;
    private int stompInfoY;
    private int stompInfoH;
    private int stompCatHeaderH;
    private int stompCatRowY0;
    private int stompCatRowH;
    private int stompCatRowStep;
    private int stompSwitchW = 30;
    private int stompSwitchH = 14;
    private int stompClaimBtnW = 64;

    @Nullable
    private TerminalButton quickModeButton;
    @Nullable
    private TerminalButton modelSelectorButton;
    @Nullable
    private TerminalButton soundSelectorButton;
    @Nullable
    private TerminalButton shakeSelectorButton;
    @Nullable
    private TerminalButton damageSelectorButton;

    public GiantessControlScreen(List<GiantessSummary> summaries, @Nullable UUID selectedUuid,
                                 int quickMode, boolean throwFallDamage,
                                 StompDamageRules.Snapshot stompRules,
                                 boolean visionEnabled, int avoidanceModeId,
                                 int destructionLevelId, boolean fullBodyDestruction,
                                 boolean directedStompFollowGlobal, boolean protectBuildings,
                                 boolean survivalMode) {
        super(Component.literal(survivalMode ? "契约控制器" : "巨大娘创造终端"));
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = Math.floorMod(quickMode, GiantessControllerItem.MODE_COUNT);
        if (survivalMode && this.quickMode == GiantessControllerItem.MODE_TP_LOOK) {
            this.quickMode = GiantessControllerItem.MODE_GOTO;
        }
        this.throwFallDamage = throwFallDamage;
        this.stompRules = stompRules;
        this.visionEnabled = visionEnabled;
        this.avoidanceModeId = avoidanceModeId;
        this.destructionLevelId = destructionLevelId;
        this.fullBodyDestruction = fullBodyDestruction;
        this.directedStompFollowGlobal = directedStompFollowGlobal;
        this.protectBuildings = protectBuildings;
        this.survivalMode = survivalMode;
        this.ensureValidSelection();
    }

    public void updateSnapshot(List<GiantessSummary> summaries, @Nullable UUID selectedUuid,
                               int quickMode, boolean throwFallDamage,
                               StompDamageRules.Snapshot stompRules,
                               boolean visionEnabled, int avoidanceModeId,
                               int destructionLevelId, boolean fullBodyDestruction,
                               boolean directedStompFollowGlobal, boolean protectBuildings,
                               boolean survivalMode) {
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = Math.floorMod(quickMode, GiantessControllerItem.MODE_COUNT);
        if (survivalMode && this.quickMode == GiantessControllerItem.MODE_TP_LOOK) {
            this.quickMode = GiantessControllerItem.MODE_GOTO;
        }
        this.throwFallDamage = throwFallDamage;
        this.stompRules = stompRules;
        this.visionEnabled = visionEnabled;
        this.avoidanceModeId = avoidanceModeId;
        this.destructionLevelId = destructionLevelId;
        this.fullBodyDestruction = fullBodyDestruction;
        this.directedStompFollowGlobal = directedStompFollowGlobal;
        this.protectBuildings = protectBuildings;
        this.survivalMode = survivalMode;
        if (this.survivalMode && this.activePage == PAGE_STOMP) {
            this.activePage = PAGE_MAIN;
        }
        this.ensureValidSelection();

        this.computeLayout();
        this.listPage = Mth.clamp(this.listPage, 0, this.getMaxPage());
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

        this.rightX = this.panelLeft + LEFT_W + 7;
        this.rightY = this.panelTop + TITLE_BAR_H + 6;
        this.rightW = this.panelW - LEFT_W - 13;
        this.rightH = Math.max(150, (this.panelTop + this.panelH - 6) - this.rightY);

        // 主页布局：左侧全身 3D 预览 +（创造模式）正下方模型外观卡；右侧摘要 + 4 张功能卡
        int previewGap = compact ? 6 : 8;
        int mainGap = compact ? 3 : 4;
        this.previewX = this.rightX;
        this.previewY = this.rightY;
        this.previewW = this.rightW < 260 ? 92 : 124;
        if (this.survivalMode) {
            this.mainModelH = 0;
            this.previewH = this.rightH;
            this.mainModelY = this.previewY + this.previewH;
        } else {
            this.mainModelH = compact ? 52 : 58;
            this.previewH = Math.max(92, this.rightH - this.mainModelH - (compact ? 5 : 7));
            this.mainModelY = this.previewY + this.previewH + (compact ? 5 : 7);
        }

        this.actionX = this.previewX + this.previewW + previewGap;
        this.actionW = this.rightW - this.previewW - previewGap;

        this.summaryY = this.rightY;
        this.summaryH = compact ? 28 : 32;
        int mainAvailH = this.rightH - this.summaryH - mainGap * 4;
        this.mainMoveH = compact ? 30 : 37;
        this.mainAttackH = compact ? 30 : 37;
        int remainH = Math.max(88, mainAvailH - this.mainMoveH - this.mainAttackH);
        this.mainInteractH = Math.round(remainH * (compact ? 0.64F : 0.58F));
        this.mainTpH = Math.max(30, remainH - this.mainInteractH);
        this.mainMoveY = this.summaryY + this.summaryH + mainGap;
        this.mainAttackY = this.mainMoveY + this.mainMoveH + mainGap;
        this.mainInteractY = this.mainAttackY + this.mainAttackH + mainGap;
        this.mainTpY = this.mainInteractY + this.mainInteractH + mainGap;

        // 双列公共宽度（供数值页与设置页复用）
        int colGap = compact ? 5 : 6;
        this.setColW = (this.rightW - colGap) / 2;
        this.setLeftX = this.rightX;
        this.setRightX = this.rightX + this.setColW + colGap;

        // 数值页双列布局
        int avail2 = this.rightH - colGap;
        if (this.survivalMode) {
            this.valL0Y = this.rightY;
            this.valL0H = this.rightH;                         // 声音与镜头（左侧舒展单卡）
            this.valL1Y = this.valL0Y + this.valL0H;
            this.valL1H = 0;

            this.valR0Y = this.rightY;
            this.valR0H = this.rightH;                         // 伙伴数值总览（只读）
            this.valR1Y = this.valR0Y + this.valR0H;
            this.valR1H = 0;
        } else {
            this.valL0H = Math.round(avail2 * 0.56F);          // 体型缩放（6 预设 + 缩/放微调）
            this.valL1H = avail2 - this.valL0H;                // 踩踏伤害倍率（步进条 + 快捷预设）
            this.valL0Y = this.rightY;
            this.valL1Y = this.valL0Y + this.valL0H + colGap;

            this.valR0H = Math.round(avail2 * 0.36F);          // 声音与震感（紧凑双行步进条，无底部杂项文字）
            this.valR1H = avail2 - this.valR0H;                // 数值总览（充足高度，逐项完整显示）
            this.valR0Y = this.rightY;
            this.valR1Y = this.valR0Y + this.valR0H + colGap;
        }

        // 设置页双列布局（左侧快捷动作 + 步伐方式；右侧分类沙盒规则或生存契约说明，无危险操作）
        this.setL0H = Math.round(avail2 * 0.28F);              // 快捷动作（左右切换按钮）
        this.setL1H = avail2 - this.setL0H;                    // 步伐方式（4 项走路方式）
        this.setL0Y = this.rightY;
        this.setL1Y = this.setL0Y + this.setL0H + colGap;

        if (this.survivalMode) {
            this.setR0Y = this.rightY;
            this.setR0H = this.rightH;                         // 契约说明（整高卡）
            this.setR1Y = this.setR0Y + this.setR0H;
            this.setR1H = 0;
        } else {
            this.setR0H = Math.round(avail2 * 0.43F);          // 行为与交互规则（3 项全宽）
            this.setR1H = avail2 - this.setR0H;                // 地形破坏规则（4 项全宽）
            this.setR0Y = this.rightY;
            this.setR1Y = this.setR0Y + this.setR0H + colGap;
        }

        // 踩踏规则页三张纵向卡片
        int stompGap = compact ? 5 : 6;
        this.stompMasterH = compact ? 38 : 44;
        this.stompInfoH = compact ? 36 : 42;
        this.stompCatH = Math.max(96, this.rightH - this.stompMasterH - this.stompInfoH - stompGap * 2);
        this.stompMasterY = this.rightY;
        this.stompCatY = this.stompMasterY + this.stompMasterH + stompGap;
        this.stompInfoY = this.stompCatY + this.stompCatH + stompGap;
        this.stompCatHeaderH = compact ? 14 : 16;
        int catBottomPad = compact ? 4 : 6;
        int catRowGap = compact ? 2 : 4;
        int catInnerH = this.stompCatH - this.stompCatHeaderH - catBottomPad;
        this.stompCatRowH = Math.max(14, Math.min(22, (catInnerH - catRowGap * 4) / 5));
        this.stompCatRowStep = this.stompCatRowH + catRowGap;
        int totalRowsH = this.stompCatRowH * 5 + catRowGap * 4;
        this.stompCatRowY0 = this.stompCatY + this.stompCatHeaderH + Math.max(0, (catInnerH - totalRowsH) / 2);
        this.stompSwitchW = compact ? 26 : 30;
        this.stompSwitchH = Math.min(this.stompCatRowH - 2, compact ? 12 : 14);
        this.stompClaimBtnW = this.rightW < 250 ? 58 : 68;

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

    private void switchPage(int nextPage) {
        if (this.survivalMode && nextPage == PAGE_STOMP) {
            return;
        }
        if (nextPage == this.activePage) {
            return;
        }
        this.activePage = nextPage;
        this.draggingPreview = false;
        this.computeLayout();
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        super.init();
        this.computeLayout();
        this.ensureValidSelection();
        this.listPage = Mth.clamp(this.listPage, 0, this.getMaxPage());

        this.quickModeButton = null;
        this.modelSelectorButton = null;
        this.soundSelectorButton = null;
        this.shakeSelectorButton = null;
        this.damageSelectorButton = null;

        GiantessSummary selected = this.getSelectedSummary();

        this.buildHeaderWidgets();
        this.buildSidebarWidgets();

        if (this.activePage == PAGE_MAIN) {
            this.buildMainPage(selected);
        } else if (this.activePage == PAGE_VALUES) {
            this.buildValuesPage(selected);
        } else if (this.activePage == PAGE_STOMP) {
            this.buildStompPage(selected);
        } else {
            this.buildSettingsPage(selected);
        }
    }

    // ==================== 1. 顶部标题栏（主页 / 数值 / 踩踏 / 设置） ====================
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

        int navH = 15;
        int navY = this.panelTop + (TITLE_BAR_H - navH) / 2;
        int navW = this.panelW < 410 ? 39 : 42;
        int navGap = this.panelW < 410 ? 2 : 3;

        // 从右向左排布：设置 <- [踩踏] <- 数值 <- 主页（确保“踩踏”位于“设置”之前）
        int settingsX = closeX - navW - 5;
        int stompX = this.survivalMode ? settingsX : (settingsX - navW - navGap);
        int valuesX = stompX - navW - navGap;
        int mainX = valuesX - navW - navGap;

        boolean onMain = this.activePage == PAGE_MAIN;
        this.addRenderableWidget(TerminalButton.of(
                mainX, navY, navW, navH,
                UiIcons.buttonLabel(this.font, navW, UiIcons.POSTURE,
                        onMain ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                        "主页", onMain ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_MAIN),
                onMain ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text(this.survivalMode
                                ? "主页 · 全身预览与常用指令 "
                                : "主页 · 全身预览、模型外观与常用指令 "))
                        .append(SilverKeyIcons.letterKeyCap('1').withStyle(ChatFormatting.YELLOW)))
        ));

        boolean onValues = this.activePage == PAGE_VALUES;
        this.addRenderableWidget(TerminalButton.of(
                valuesX, navY, navW, navH,
                UiIcons.buttonLabel(this.font, navW, UiIcons.SCALE,
                        onValues ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                        "数值", onValues ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_VALUES),
                onValues ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text(this.survivalMode
                                ? "数值 · 脚步声、镜头晃动与伙伴参数 "
                                : "数值 · 体型缩放、声音、镜头震感与伤害倍率 "))
                        .append(SilverKeyIcons.letterKeyCap('2').withStyle(ChatFormatting.YELLOW)))
        ));

        if (!this.survivalMode) {
            boolean onStomp = this.activePage == PAGE_STOMP;
            this.addRenderableWidget(TerminalButton.of(
                    stompX, navY, navW, navH,
                    UiIcons.buttonLabel(this.font, navW, UiIcons.PACE,
                            onStomp ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                            "踩踏", onStomp ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                    btn -> this.switchPage(PAGE_STOMP),
                    onStomp ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                    Tooltip.create(Component.empty()
                            .append(SilverKeyIcons.text("踩踏 · 区分目标分类的伤害开关 "))
                            .append(SilverKeyIcons.letterKeyCap('3').withStyle(ChatFormatting.YELLOW)))
            ));
        }

        boolean onSettings = this.activePage == PAGE_SETTINGS;
        char settingsShortcut = this.survivalMode ? '3' : '4';
        this.addRenderableWidget(TerminalButton.of(
                settingsX, navY, navW, navH,
                UiIcons.buttonLabel(this.font, navW, UiIcons.MANAGE,
                        onSettings ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                        "设置", onSettings ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_SETTINGS),
                onSettings ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text(this.survivalMode
                                ? "设置 · 快捷动作与步伐方式 "
                                : "设置 · 快捷动作、步伐方式与沙盒规则 "))
                        .append(SilverKeyIcons.letterKeyCap(settingsShortcut).withStyle(ChatFormatting.YELLOW)))
        ));
    }

    // ==================== 2. 左侧目标列表栏 ====================
    private void buildSidebarWidgets() {
        int listX = this.panelLeft + 6;
        int listY = this.panelTop + TITLE_BAR_H + 19;
        int listItemW = LEFT_W - 12;
        int startIdx = this.listPage * this.itemsPerPage;
        int endIdx = Math.min(this.summaries.size(), startIdx + this.itemsPerPage);

        for (int i = startIdx; i < endIdx; i++) {
            GiantessSummary summary = this.summaries.get(i);
            boolean isSelected = summary.uuid().equals(this.selectedUuid);

            Component stateBadge = Component.empty();
            if (!summary.loaded()) {
                stateBadge = SilverKeyIcons.text(" 离", ChatFormatting.GOLD);
            } else if (summary.grabState() != GiantessDummyEntity.GRAB_IDLE) {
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
            int maxLabelW = Math.max(18, listItemW - fixedW);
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
                btn -> this.changeListPage(-1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("上一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll())))
        );
        prevBtn.active = this.listPage > 0;
        this.addRenderableWidget(prevBtn);

        Component refreshLabel = totalPages > 1
                ? Component.empty()
                        .append(UiIcons.icon(UiIcons.REFRESH, ChatFormatting.AQUA))
                        .append(SilverKeyIcons.text(String.format(" %d/%d", this.listPage + 1, totalPages), ChatFormatting.WHITE))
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
                btn -> this.changeListPage(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("下一页 "))
                        .append(SilverKeyIcons.pair(
                                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT, ChatFormatting.WHITE),
                                SilverKeyIcons.mouseScroll())))
        );
        nextBtn.active = (this.listPage + 1) < totalPages;
        this.addRenderableWidget(nextBtn);
    }

    // ==================== 3. 主页（全身 3D 预览 + 移动 / 踩踏袭击 / 肢体互动 / 传送） ====================
    private void buildMainPage(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        boolean isGrabbing = selected != null && selected.grabState() != GiantessDummyEntity.GRAB_IDLE;
        boolean isFollowing = selected != null && selected.following();

        int innerX = this.actionX + CARD_PAD_X;
        int innerW = this.actionW - CARD_PAD_X * 2;
        int gap = 3;
        int w2 = (innerW - gap) / 2;
        int w3 = (innerW - gap * 2) / 3;
        int w4 = (innerW - gap * 3) / 4;

        // 卡片 0：移动指令（走到 / 奔袭 改为点击关闭面板后选点执行）
        int moveHeader = this.mainMoveH < 34 ? 12 : 14;
        int moveRowH = Math.max(14, Math.min(19, this.mainMoveH - moveHeader - 4));
        int moveRowY = this.mainMoveY + moveHeader + Math.max(0, (this.mainMoveH - moveHeader - moveRowH - 3) / 2);

        TerminalButton gotoBtn = TerminalButton.of(
                innerX, moveRowY, w4, moveRowH,
                UiIcons.buttonLabel(this.font, w4, UiIcons.MOVE, ChatFormatting.AQUA, "走到", ChatFormatting.WHITE),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.GOTO),
                TerminalButton.Variant.ACCENT_AQUA,
                Tooltip.create(Component.literal("点击后关闭面板，视角选择地点并左键确认前往"))
        );
        gotoBtn.active = hasSelection;
        this.addRenderableWidget(gotoBtn);

        TerminalButton rushBtn = TerminalButton.of(
                innerX + (w4 + gap), moveRowY, w4, moveRowH,
                UiIcons.buttonLabel(this.font, w4, UiIcons.RUSH, ChatFormatting.GOLD, "奔袭", ChatFormatting.GOLD),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.RUSH),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.literal("点击后关闭面板，视角选择地点并左键确认全力奔袭"))
        );
        rushBtn.active = hasSelection;
        this.addRenderableWidget(rushBtn);

        this.addActionButton(innerX + (w4 + gap) * 2, moveRowY, w4, moveRowH,
                UiIcons.FOLLOW, isFollowing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isFollowing ? "跟随中" : "跟随", isFollowing ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                isFollowing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.NORMAL,
                "切换宏观跟随模式", selected, ModNetwork.ACTION_TOGGLE_FOLLOW, false, true);
        this.addActionButton(innerX + (w4 + gap) * 3, moveRowY, innerW - (w4 + gap) * 3, moveRowH,
                UiIcons.STOP, ChatFormatting.RED, "停止", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "立即取消当前行走/跟随/奔袭/破坏指令", selected, ModNetwork.ACTION_STOP, false, true);

        // 卡片 1：踩踏与袭击（三个踩踏/袭击动作独立区域，点击关闭面板后选点确认）
        int atkHeader = this.mainAttackH < 34 ? 12 : 14;
        int atkRowH = Math.max(14, Math.min(19, this.mainAttackH - atkHeader - 4));
        int atkRowY = this.mainAttackY + atkHeader + Math.max(0, (this.mainAttackH - atkHeader - atkRowH - 3) / 2);

        TerminalButton stompBtn = TerminalButton.of(
                innerX, atkRowY, w3, atkRowH,
                UiIcons.buttonLabel(this.font, w3, UiIcons.PACE, ChatFormatting.RED, "重踏", ChatFormatting.RED),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.STOMP),
                TerminalButton.Variant.DANGER,
                Tooltip.create(Component.literal("点击后关闭面板，选择地点或生物并左键确认重踏"))
        );
        stompBtn.active = hasSelection;
        this.addRenderableWidget(stompBtn);

        TerminalButton crushBtn = TerminalButton.of(
                innerX + w3 + gap, atkRowY, w3, atkRowH,
                UiIcons.buttonLabel(this.font, w3, UiIcons.RUSH, ChatFormatting.GOLD, "连踩", ChatFormatting.GOLD),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.CRUSH),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.literal("点击后关闭面板，选择地点或生物并左键确认连续踩扁"))
        );
        crushBtn.active = hasSelection;
        this.addRenderableWidget(crushBtn);

        TerminalButton palmSlamBtn = TerminalButton.of(
                innerX + (w3 + gap) * 2, atkRowY, innerW - (w3 + gap) * 2, atkRowH,
                UiIcons.buttonLabel(this.font, innerW - (w3 + gap) * 2,
                        UiIcons.INTERACT, ChatFormatting.LIGHT_PURPLE, "掌拍", ChatFormatting.LIGHT_PURPLE),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.PALM_SLAM),
                TerminalButton.Variant.ACCENT_PURPLE,
                Tooltip.create(Component.literal("点击后关闭面板，选择地点或生物并左键确认俯身掌拍"))
        );
        palmSlamBtn.active = hasSelection;
        this.addRenderableWidget(palmSlamBtn);

        // 卡片 2：肢体互动（第 1 行抓取/放肩/攀爬；第 2 行放下/抛出；第 3 行 5 种姿态）
        int intHeader = this.mainInteractH < 72 ? 12 : 14;
        int intGap = this.mainInteractH < 72 ? 2 : 3;
        int intRowH = Math.max(14, Math.min(20, (this.mainInteractH - intHeader - intGap * 2 - 5) / 3));
        int intBodyH = intRowH * 3 + intGap * 2;
        int intRow0Y = this.mainInteractY + intHeader + Math.max(0, (this.mainInteractH - intHeader - intBodyH - 3) / 2);
        int intRow1Y = intRow0Y + intRowH + intGap;
        int intRow2Y = intRow1Y + intRowH + intGap;

        this.addActionButton(innerX, intRow0Y, w3, intRowH,
                UiIcons.INTERACT, ChatFormatting.WHITE, "抓取", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "触发右臂 IK 伸手抓取你", selected, ModNetwork.ACTION_GRAB, true, true);
        this.addActionButton(innerX + w3 + gap, intRow0Y, w3, intRowH,
                UiIcons.SHOULDER, ChatFormatting.LIGHT_PURPLE, "放肩", ChatFormatting.LIGHT_PURPLE,
                TerminalButton.Variant.ACCENT_PURPLE,
                "温柔放到肩膀上（放上后仍可自由行走）", selected, ModNetwork.ACTION_PLACE_SHOULDER, true, true);
        this.addActionButton(innerX + (w3 + gap) * 2, intRow0Y, innerW - (w3 + gap) * 2, intRowH,
                UiIcons.CLIMB, ChatFormatting.AQUA, "攀爬", ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                "尝试向面前高处台沿执行双手撑地攀爬", selected, ModNetwork.ACTION_CLIMB, true, true);

        this.addActionButton(innerX, intRow1Y, w2, intRowH,
                UiIcons.RELEASE, isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "放下", isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                isGrabbing ? "温柔把当前抓握目标放回地面" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_RELEASE, true, isGrabbing);
        this.addActionButton(innerX + w2 + gap, intRow1Y, innerW - w2 - gap, intRowH,
                UiIcons.THROW, isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                "抛出", isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION,
                isGrabbing ? "立即将当前抓握目标抛出去" : "当前未处于抓取/捧持状态",
                selected, ModNetwork.ACTION_THROW, true, isGrabbing);

        int currentPosture = selected != null ? selected.posture() : GiantessDummyEntity.POSTURE_STANDING;
        int posGap = 2;
        int posW = (innerW - posGap * (GiantessDummyEntity.POSTURE_COUNT - 1)) / GiantessDummyEntity.POSTURE_COUNT;
        for (int i = 0; i < GiantessDummyEntity.POSTURE_COUNT; i++) {
            int postureIdx = i;
            boolean active = hasSelection && postureIdx == currentPosture;
            int bx = innerX + i * (posW + posGap);
            int bw = (i == GiantessDummyEntity.POSTURE_COUNT - 1) ? (innerX + innerW - bx) : posW;
            TerminalButton posBtn = TerminalButton.of(
                    bx, intRow2Y, bw, intRowH,
                    SilverKeyIcons.text(SHORT_POSTURE_NAMES[i],
                            active ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_POSTURE, postureIdx, true, false),
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            );
            posBtn.active = hasSelection;
            this.addRenderableWidget(posBtn);
        }

        // 卡片 3：创造模式为快捷传送，生存模式改为只读契约说明卡
        if (!this.survivalMode) {
            int tpHeader = this.mainTpH < 48 ? 12 : 14;
            if (this.mainTpH >= 52) {
                int tpRowH = Math.max(15, Math.min(19, (this.mainTpH - tpHeader - gap - 4) / 2));
                int tpBodyH = tpRowH * 2 + gap;
                int tpRow0Y = this.mainTpY + tpHeader + Math.max(0, (this.mainTpH - tpHeader - tpBodyH - 3) / 2);
                int tpRow1Y = tpRow0Y + tpRowH + gap;

                this.addActionButton(innerX, tpRow0Y, innerW, tpRowH,
                        UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE, "传送到GTS", ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_PURPLE,
                        "把你传送到选中巨娘身旁的观察位置", selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);
                this.addActionButton(innerX, tpRow1Y, innerW, tpRowH,
                        UiIcons.TP_HERE, ChatFormatting.AQUA, "GTS传送到面前", ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_AQUA,
                        "将选中巨娘安全传送到你视线前方", selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);
            } else {
                int tpRowH = Math.max(14, Math.min(19, this.mainTpH - tpHeader - 4));
                int tpRowY = this.mainTpY + tpHeader + Math.max(0, (this.mainTpH - tpHeader - tpRowH - 3) / 2);
                this.addActionButton(innerX, tpRowY, w2, tpRowH,
                        UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE, "传送到GTS", ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_PURPLE,
                        "把你传送到选中巨娘身旁的观察位置", selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);
                this.addActionButton(innerX + w2 + gap, tpRowY, innerW - w2 - gap, tpRowH,
                        UiIcons.TP_HERE, ChatFormatting.AQUA, "传到面前", ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_AQUA,
                        "将选中巨娘安全传送到你视线前方", selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);
            }

            // 左侧 3D 全身预览正下方：模型外观切换与热重载（所见即所得）
            this.buildMainModelCard(selected);
        }
    }

    private void startPointSelection(@Nullable GiantessSummary selected,
                                     GiantessPointSelectController.SelectMode mode) {
        if (selected == null) {
            return;
        }
        GiantessPointSelectController.startSelection(selected.uuid(), mode);
        if (this.minecraft != null) {
            this.minecraft.setScreen(null);
        }
    }

    /**
     * 主页左侧 3D 预览正下方的「模型外观」卡片（仅创造终端开放）。
     */
    private void buildMainModelCard(@Nullable GiantessSummary selected) {
        if (this.mainModelH <= 0) {
            return;
        }
        boolean hasSelection = selected != null;
        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        String currentModelId = selected != null
                ? GiantessModelCatalog.normalizeModelId(selected.modelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
        int currentModelIdx = findModelIndex(allModels, currentModelId);
        GiantessModelDescriptor currentDesc = GiantessModelCatalog.findDescriptor(currentModelId);

        int padX = 4;
        int gap = 2;
        int mInnerX = this.previewX + padX;
        int mInnerW = this.previewW - padX * 2;
        int mHeader = this.mainModelH < 56 ? 14 : 15;
        int mRowH = Math.max(15, Math.min(18, (this.mainModelH - mHeader - gap - 4) / 2));
        int mRow0Y = this.mainModelY + mHeader;
        int mRow1Y = mRow0Y + mRowH + gap;

        int navW = this.previewW < 106 ? 13 : 15;
        int centerW = Math.max(32, mInnerW - navW * 2 - gap * 2);

        TerminalButton prevModelBtn = TerminalButton.of(
                mInnerX, mRow0Y, navW, mRowH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT),
                btn -> this.cycleSelectedModel(selected, -1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("切换到上一个内置/外置模型"))
        );
        prevModelBtn.active = hasSelection && allModels.size() > 1;
        this.addRenderableWidget(prevModelBtn);

        boolean isExternalModel = currentDesc != null && currentDesc.external();
        String displayName = GiantessModelCatalog.getDisplayName(currentModelId);
        Component centerLabel;
        if (centerW >= 62) {
            Component modelIcon = UiIcons.icon(
                    isExternalModel ? UiIcons.EXTERNAL : UiIcons.MODEL,
                    isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN);
            int maxNameW = Math.max(14, centerW - this.font.width(modelIcon) - 10);
            String clipped = this.font.plainSubstrByWidth(displayName, maxNameW);
            centerLabel = Component.empty()
                    .append(modelIcon)
                    .append(SilverKeyIcons.text(" "))
                    .append(SilverKeyIcons.text(clipped, isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN));
        } else {
            String clipped = this.font.plainSubstrByWidth(displayName, Math.max(14, centerW - 6));
            centerLabel = SilverKeyIcons.text(clipped, isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN);
        }
        TerminalButton selectorBtn = TerminalButton.of(
                mInnerX + navW + gap, mRow0Y, centerW, mRowH,
                centerLabel,
                btn -> this.cycleSelectedModel(selected, 1),
                isExternalModel ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(buildModelTooltip(currentModelId, currentDesc, allModels.size()))
        );
        selectorBtn.active = hasSelection && !allModels.isEmpty();
        this.modelSelectorButton = selectorBtn;
        this.addRenderableWidget(selectorBtn);

        TerminalButton nextModelBtn = TerminalButton.of(
                mInnerX + navW + gap + centerW + gap, mRow0Y,
                mInnerW - navW - gap - centerW - gap, mRowH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.cycleSelectedModel(selected, 1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("切换到下一个内置/外置模型"))
        );
        nextModelBtn.active = hasSelection && allModels.size() > 1;
        this.addRenderableWidget(nextModelBtn);

        String reloadText = mInnerW >= 92 ? "重载外置模型包" : "重载模型包";
        this.addRenderableWidget(TerminalButton.of(
                mInnerX, mRow1Y, mInnerW, mRowH,
                UiIcons.buttonLabel(this.font, mInnerW, UiIcons.REFRESH, ChatFormatting.YELLOW,
                        reloadText, ChatFormatting.YELLOW),
                btn -> this.reloadExternalModelPacks(),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.literal(
                        "无重启热重载 data/gtsandbox/models/ 外置模型包\n当前模型序号："
                                + (currentModelIdx >= 0 ? (currentModelIdx + 1) + "/" + allModels.size() : "未安装")
                                + " · 外置模型数：" + GiantessModelCatalog.getExternalModelCount()))
        ));
    }

    // ==================== 4. 数值页（集中收纳体型、声音、震感与踩踏伤害倍率） ====================
    private void buildValuesPage(@Nullable GiantessSummary selected) {
        if (this.survivalMode) {
            this.buildSurvivalValuesPage(selected);
        } else {
            this.buildCreativeValuesPage(selected);
        }
    }

    private void buildSurvivalValuesPage(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int lInnerX = this.setLeftX + CARD_PAD_X;
        int lInnerW = this.setColW - CARD_PAD_X * 2;
        int header = this.valL0H < 180 ? 18 : 22;
        int rowGap = 10;
        int rowH = 20;
        int soundY = this.valL0Y + header;
        int shakeY = soundY + rowH + rowGap;
        this.buildSoundAndShakeRows(lInnerX, lInnerW, soundY, shakeY, rowH, selected, hasSelection);
    }

    private void buildCreativeValuesPage(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int gap = 3;
        int lInnerX = this.setLeftX + CARD_PAD_X;
        int lInnerW = this.setColW - CARD_PAD_X * 2;
        int rInnerX = this.setRightX + CARD_PAD_X;
        int rInnerW = this.setColW - CARD_PAD_X * 2;
        int halfW = (lInnerW - gap) / 2;

        // --- 左列卡片 0：体型缩放（3x2 预设 + 缩/放微调） ---
        int sHeader = this.valL0H < 96 ? 14 : 18;
        int sBottomPad = this.valL0H >= 112 ? 15 : 5;
        int sRowGap = this.valL0H >= 112 ? 4 : 3;
        int sRowH = Math.max(15, Math.min(21, (this.valL0H - sHeader - sRowGap * 2 - sBottomPad) / 3));
        int sRow0Y = this.valL0Y + sHeader;
        int sRow1Y = sRow0Y + sRowH + sRowGap;
        int sRow2Y = sRow1Y + sRowH + sRowGap;

        int pW = (lInnerW - gap * 2) / 3;
        for (int i = 0; i < SCALE_PRESETS.length; i++) {
            float presetScale = SCALE_PRESETS[i];
            boolean isCurrent = hasSelection && Math.abs(selected.scale() - presetScale) < 0.25F;
            int col = i % 3;
            int row = i / 3;
            int bx = lInnerX + col * (pW + gap);
            int bw = (col == 2) ? (lInnerX + lInnerW - bx) : pW;
            int by = row == 0 ? sRow0Y : sRow1Y;
            String scaleLabel = (Math.abs(presetScale - Math.round(presetScale)) < 0.01F)
                    ? (Math.round(presetScale) + "x")
                    : formatMultiplier(presetScale);
            TerminalButton btn = TerminalButton.of(
                    bx, by, bw, sRowH,
                    SilverKeyIcons.text(scaleLabel,
                            isCurrent ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_SCALE, presetScale, true, false),
                    isCurrent ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            );
            btn.active = hasSelection;
            this.addRenderableWidget(btn);
        }

        TerminalButton minusBtn = TerminalButton.of(
                lInnerX, sRow2Y, halfW, sRowH,
                SilverKeyIcons.text("- 缩小"),
                btn -> this.adjustScale(selected, -1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("缩小体型：点击 -2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -10（≥100x 时 -50） / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -0.5")))
        );
        minusBtn.active = hasSelection;
        this.addRenderableWidget(minusBtn);

        TerminalButton plusBtn = TerminalButton.of(
                lInnerX + halfW + gap, sRow2Y, lInnerW - halfW - gap, sRowH,
                SilverKeyIcons.text("+ 放大"),
                btn -> this.adjustScale(selected, 1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.text("放大体型（上限 500x）：点击 +2 / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +10（≥100x 时 +50） / "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" +0.5")))
        );
        plusBtn.active = hasSelection;
        this.addRenderableWidget(plusBtn);

        // --- 左列卡片 1：踩踏伤害倍率（步进条 + 4 档常用预设） ---
        int dHeader = this.valL1H < 76 ? 14 : 18;
        int dBottomPad = this.valL1H >= 88 ? 14 : 5;
        int dGap = this.valL1H >= 88 ? 5 : 3;
        int dRowH = Math.max(15, Math.min(20, (this.valL1H - dHeader - dGap - dBottomPad) / 2));
        int dRow0Y = this.valL1Y + dHeader;
        int dRow1Y = dRow0Y + dRowH + dGap;

        float dmgMult = this.stompRules.damageMultiplier();
        boolean dmgOff = dmgMult <= 0.001F || !this.stompRules.enabled();
        String dmgVal = formatMultiplier(dmgMult);
        String dmgFull = dmgMult <= 0.001F ? "踩踏伤害：关" : "踩踏伤害 " + dmgVal;
        String dmgShort = dmgMult <= 0.001F ? "伤害：关" : "伤害 " + dmgVal;
        ChatFormatting dmgColor = dmgOff ? ChatFormatting.GRAY
                : (dmgMult >= 1.5F ? ChatFormatting.RED : ChatFormatting.GOLD);
        this.damageSelectorButton = this.addNumericStepperRow(
                lInnerX, dRow0Y, lInnerW, dRowH,
                dmgFull, dmgShort,
                dmgColor,
                dmgOff ? TerminalButton.Variant.OPTION : TerminalButton.Variant.DANGER,
                dmgMult > StompDamageRules.MIN_DAMAGE_MULTIPLIER + 0.001F,
                dmgMult < StompDamageRules.MAX_DAMAGE_MULTIPLIER - 0.001F,
                true,
                () -> this.adjustStompDamage(-1.0F),
                () -> this.cycleStompDamage(1),
                () -> this.adjustStompDamage(1.0F)
        );
        float dmgRatio = dmgMult / StompDamageRules.MAX_DAMAGE_MULTIPLIER;
        int dmgBarColor = dmgOff ? 0x805C667D : (dmgMult >= 1.5F ? 0xFFE05263 : 0xFFE5A938);
        this.damageSelectorButton.setProgressBar(dmgRatio, dmgBarColor);

        int qW = (lInnerW - gap * (QUICK_DAMAGE_PRESETS.length - 1)) / QUICK_DAMAGE_PRESETS.length;
        for (int i = 0; i < QUICK_DAMAGE_PRESETS.length; i++) {
            float presetDmg = QUICK_DAMAGE_PRESETS[i];
            boolean isCurrent = Math.abs(dmgMult - presetDmg) < 0.05F;
            int bx = lInnerX + i * (qW + gap);
            int bw = (i == QUICK_DAMAGE_PRESETS.length - 1) ? (lInnerX + lInnerW - bx) : qW;
            this.addRenderableWidget(TerminalButton.of(
                    bx, dRow1Y, bw, dRowH,
                    SilverKeyIcons.text(formatMultiplier(presetDmg),
                            isCurrent ? ChatFormatting.GOLD : ChatFormatting.WHITE),
                    btn -> this.setStompDamagePreset(presetDmg),
                    isCurrent ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION
            ));
        }

        // --- 右列卡片 0：声音与震感（脚步声 + 镜头晃动，已移除底部冗余文字） ---
        int r0Header = this.valR0H < 78 ? 14 : 17;
        int r0Gap = this.valR0H >= 90 ? 6 : 4;
        int r0RowH = Math.max(16, Math.min(20, (this.valR0H - r0Header - r0Gap - 8) / 2));
        int r0BodyH = r0RowH * 2 + r0Gap;
        int soundY = this.valR0Y + r0Header + Math.max(0, (this.valR0H - r0Header - r0BodyH - 4) / 2);
        int shakeY = soundY + r0RowH + r0Gap;
        this.buildSoundAndShakeRows(rInnerX, rInnerW, soundY, shakeY, r0RowH, selected, hasSelection);
    }

    // ==================== 5. 设置页（快捷动作、步伐方式与分类沙盒规则） ====================
    private void buildSettingsPage(@Nullable GiantessSummary selected) {
        if (this.survivalMode) {
            this.buildSurvivalSettingsPage(selected);
        } else {
            this.buildCreativeSettingsPage(selected);
        }
    }

    private void buildSurvivalSettingsPage(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int lInnerX = this.setLeftX + CARD_PAD_X;
        int lInnerW = this.setColW - CARD_PAD_X * 2;

        // 左列卡片 0：快捷动作（左右切换按钮）
        int qHeader = this.setL0H < 56 ? 14 : 17;
        int qRowH = Math.max(18, Math.min(22, this.setL0H - qHeader - 8));
        int qRowY = this.setL0Y + qHeader + Math.max(0, (this.setL0H - qHeader - qRowH - 4) / 2);
        this.addQuickModeButton(lInnerX, qRowY, lInnerW, qRowH);

        // 左列卡片 1：步伐方式（仅保留包括自动在内的 4 种走路方式）
        this.buildPaceWidgets(lInnerX, this.setL1Y, lInnerW, this.setL1H, selected, hasSelection);
    }

    private void buildCreativeSettingsPage(@Nullable GiantessSummary selected) {
        boolean hasSelection = selected != null;
        int lInnerX = this.setLeftX + CARD_PAD_X;
        int lInnerW = this.setColW - CARD_PAD_X * 2;
        int rInnerX = this.setRightX + CARD_PAD_X;
        int rInnerW = this.setColW - CARD_PAD_X * 2;

        // --- 左列卡片 0：快捷动作（左右上一个/下一个切换按钮） ---
        int qHeader = this.setL0H < 56 ? 14 : 17;
        int qRowH = Math.max(18, Math.min(22, this.setL0H - qHeader - 8));
        int qRowY = this.setL0Y + qHeader + Math.max(0, (this.setL0H - qHeader - qRowH - 4) / 2);
        this.addQuickModeButton(lInnerX, qRowY, lInnerW, qRowH);

        // --- 左列卡片 1：步伐方式（仅保留 4 种走路方式） ---
        this.buildPaceWidgets(lInnerX, this.setL1Y, lInnerW, this.setL1H, selected, hasSelection);

        // --- 右列卡片 0：行为规则（3 行全宽，确保文字完整显示） ---
        int r0Header = this.setR0H < 92 ? 14 : 17;
        int r0Gap = this.setR0H < 92 ? 3 : 5;
        int r0RowH = Math.max(16, Math.min(22, (this.setR0H - r0Header - r0Gap * 2 - 8) / 3));
        int r0BodyH = r0RowH * 3 + r0Gap * 2;
        int r0Row0Y = this.setR0Y + r0Header + Math.max(0, (this.setR0H - r0Header - r0BodyH - 4) / 2);
        int r0Row1Y = r0Row0Y + r0RowH + r0Gap;
        int r0Row2Y = r0Row1Y + r0RowH + r0Gap;

        ChatFormatting visColor = this.visionEnabled ? ChatFormatting.AQUA : ChatFormatting.GRAY;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r0Row0Y, rInnerW, r0RowH,
                SilverKeyIcons.text(this.visionEnabled ? "真视觉：开" : "真视觉：关", visColor),
                btn -> this.toggleVisionSystem(),
                this.visionEnabled ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal(this.visionEnabled
                        ? "真实头骨视锥视觉：开启\n必须转头看见目标，支持地形遮挡与短期记忆（F3+B 可见视锥线框）"
                        : "真实头骨视锥视觉：关闭\n回退原版全图雷达注视模式"))
        ));

        ChatFormatting fallColor = this.throwFallDamage ? ChatFormatting.RED : ChatFormatting.GREEN;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r0Row1Y, rInnerW, r0RowH,
                UiIcons.buttonLabel(this.font, rInnerW,
                        UiIcons.FALL_DMG, fallColor,
                        this.throwFallDamage ? "投掷摔伤：开" : "投掷摔伤：关", fallColor),
                btn -> this.toggleThrowFallDamage(),
                this.throwFallDamage ? TerminalButton.Variant.DANGER : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(Component.literal(this.throwFallDamage
                        ? "投掷摔落伤害：开\n靠近预计落点平面范围时，按玩家当前高度结算原版摔落伤害"
                        : "投掷摔落伤害：关\n被巨大娘抛飞落地不受摔落伤害"))
        ));

        FootstepSafetyAvoidance.AvoidanceMode avoidMode =
                FootstepSafetyAvoidance.AvoidanceMode.byId(this.avoidanceModeId);
        ChatFormatting avoidColor = switch (avoidMode) {
            case CAUTIOUS -> ChatFormatting.GREEN;
            case ALLY_ONLY -> ChatFormatting.AQUA;
            case UNCONSCIOUS -> ChatFormatting.GOLD;
        };
        String avoidFull = "落脚避让：" + avoidMode.getDisplayName();
        String avoidShort = "落脚避让：" + SHORT_AVOID_NAMES[avoidMode.getId()];
        String avoidLabel = this.font.width(avoidFull) <= rInnerW - 8 ? avoidFull : avoidShort;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r0Row2Y, rInnerW, r0RowH,
                SilverKeyIcons.text(avoidLabel, avoidColor),
                btn -> this.cycleAvoidanceMode(),
                avoidMode == FootstepSafetyAvoidance.AvoidanceMode.UNCONSCIOUS
                        ? TerminalButton.Variant.ACCENT_GOLD
                        : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(Component.literal(
                        "落脚点实体避让：" + avoidMode.getDisplayName()
                                + "\n" + avoidMode.getDescription()
                                + "\n点击循环切换（谨慎 / 仅避友方 / 无意识放开）"))
        ));

        // --- 右列卡片 1：破坏规则（4 行全宽，确保每项文字完整无截断） ---
        int r1Header = this.setR1H < 118 ? 14 : 17;
        int r1Gap = this.setR1H < 118 ? 3 : 5;
        int r1RowH = Math.max(16, Math.min(22, (this.setR1H - r1Header - r1Gap * 3 - 8) / 4));
        int r1BodyH = r1RowH * 4 + r1Gap * 3;
        int r1Row0Y = this.setR1Y + r1Header + Math.max(0, (this.setR1H - r1Header - r1BodyH - 4) / 2);
        int r1Row1Y = r1Row0Y + r1RowH + r1Gap;
        int r1Row2Y = r1Row1Y + r1RowH + r1Gap;
        int r1Row3Y = r1Row2Y + r1RowH + r1Gap;

        GiantessDestructionEngine.DestructionLevel destrLevel =
                GiantessDestructionEngine.DestructionLevel.byLevel(this.destructionLevelId);
        ChatFormatting destrColor = switch (destrLevel) {
            case OFF -> ChatFormatting.GRAY;
            case SOFT -> ChatFormatting.GREEN;
            case FOOTPRINT -> ChatFormatting.YELLOW;
            case COLLAPSE -> ChatFormatting.GOLD;
            case CATACLYSM -> ChatFormatting.RED;
        };
        TerminalButton.Variant destrVariant = destrLevel.isAtLeast(GiantessDestructionEngine.DestructionLevel.COLLAPSE)
                ? TerminalButton.Variant.DANGER
                : (destrLevel == GiantessDestructionEngine.DestructionLevel.OFF
                        ? TerminalButton.Variant.OPTION
                        : TerminalButton.Variant.ACCENT_GOLD);
        String destrFull = "破坏等级：" + destrLevel.getDisplayName() + " (" + destrLevel.getLevel() + "/4)";
        String destrShort = "破坏：" + destrLevel.getDisplayName() + " " + destrLevel.getLevel() + "/4";
        String destrText = this.font.width(destrFull) <= rInnerW - 8 ? destrFull : destrShort;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row0Y, rInnerW, r1RowH,
                SilverKeyIcons.text(destrText, destrColor),
                btn -> this.cycleDestructionLevel(),
                destrVariant,
                Tooltip.create(Component.literal(
                        "分帧地形破坏：" + destrLevel.getDisplayName()
                                + "\n" + destrLevel.getDescription()
                                + "\n点击循环切换 5 档（关闭/植被/真实脚印/崩塌/天崩地裂）"))
        ));

        ChatFormatting protColor = this.protectBuildings ? ChatFormatting.GREEN : ChatFormatting.RED;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row1Y, rInnerW, r1RowH,
                SilverKeyIcons.text(this.protectBuildings ? "建筑保护：开" : "建筑保护：关", protColor),
                btn -> this.toggleProtectBuildings(),
                this.protectBuildings ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.DANGER,
                Tooltip.create(Component.literal(this.protectBuildings
                        ? "人工建筑保护：开启\n即使开启崩塌或天崩地裂，也绝不误拆村庄与玩家建筑"
                        : "人工建筑保护：关闭\n崩塌/天崩地裂模式下将允许拆毁沿途建筑！"))
        ));

        boolean bodyActive = this.fullBodyDestruction && destrLevel != GiantessDestructionEngine.DestructionLevel.OFF;
        ChatFormatting bodyColor = bodyActive ? ChatFormatting.GOLD : ChatFormatting.GRAY;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row2Y, rInnerW, r1RowH,
                SilverKeyIcons.text(this.fullBodyDestruction ? "全身破坏：开" : "全身破坏：关", bodyColor),
                btn -> this.toggleFullBodyDestruction(),
                bodyActive ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal(this.fullBodyDestruction
                        ? "全身破坏扩展：开启\n启用全身 3D OBB 扫掠（穿林拨叶/挥臂折树/撞坡撞墙）、\n姿态落座压痕、攀爬抓岩碎石与高空重坠砸坑"
                        : "全身破坏扩展：关闭\n仅保留行走/奔跑脚印破坏，身体其他部位不触发破坏"))
        ));

        ChatFormatting dirColor = this.directedStompFollowGlobal ? ChatFormatting.AQUA : ChatFormatting.RED;
        String dirLabel = this.directedStompFollowGlobal
                ? "定点破坏：沿用全局"
                : "定点破坏：强力拆迁";
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row3Y, rInnerW, r1RowH,
                SilverKeyIcons.text(dirLabel, dirColor),
                btn -> this.toggleDirectedStompFollowGlobal(),
                this.directedStompFollowGlobal ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.DANGER,
                Tooltip.create(Component.literal(this.directedStompFollowGlobal
                        ? "定点破坏（重踏/连踩/掌拍）：沿用全局设置\n严格遵循上方的「破坏等级」与「建筑保护」开关"
                        : "定点破坏（重踏/连踩/掌拍）：强力拆迁（默认）\n明确下令指哪踩哪/连踩/掌拍时无视日常建筑保护与低档位，\n直接砸碎目标建筑与地形（基岩等系统方块仍绝对受保护）"))
        ));
    }

    private void addQuickModeButton(int x, int y, int w, int h) {
        int navW = 16;
        int navGap = 2;
        int centerW = Math.max(40, w - navW * 2 - navGap * 2);

        this.addRenderableWidget(TerminalButton.of(
                x, y, navW, h,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_LEFT),
                btn -> this.cycleQuickMode(-1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("上一个快捷动作"))
        ));

        String modeName = GiantessControllerItem.getQuickModeName(this.quickMode);
        String clippedQuick = this.font.plainSubstrByWidth(modeName, Math.max(24, centerW - 8));
        TerminalButton modeBtn = TerminalButton.of(
                x + navW + navGap, y, centerW, h,
                SilverKeyIcons.text(clippedQuick, ChatFormatting.WHITE),
                btn -> this.cycleQuickMode(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("当前快捷动作：" + modeName))
        );
        this.quickModeButton = modeBtn;
        this.addRenderableWidget(modeBtn);

        this.addRenderableWidget(TerminalButton.of(
                x + navW + navGap + centerW + navGap, y,
                w - navW - navGap - centerW - navGap, h,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.cycleQuickMode(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("下一个快捷动作"))
        ));
    }

    private void buildPaceWidgets(int x, int cardY, int w, int cardH,
                                  @Nullable GiantessSummary selected, boolean hasSelection) {
        int header = cardH < 130 ? 14 : 17;
        int rowGap = cardH >= 150 ? 6 : 4;
        int rowH = Math.max(16, Math.min(24, (cardH - header - rowGap * 3 - 10) / GiantessDummyEntity.PACE_COUNT));
        int bodyH = rowH * GiantessDummyEntity.PACE_COUNT + rowGap * (GiantessDummyEntity.PACE_COUNT - 1);
        int startY = cardY + header + Math.max(0, (cardH - header - bodyH - 4) / 2);

        int currentPace = selected != null ? selected.paceMode() : GiantessDummyEntity.PACE_AUTO;
        for (int i = 0; i < GiantessDummyEntity.PACE_COUNT; i++) {
            int paceIdx = i;
            boolean active = hasSelection && paceIdx == currentPace;
            int by = startY + i * (rowH + rowGap);
            TerminalButton btn = TerminalButton.of(
                    x, by, w, rowH,
                    SilverKeyIcons.text(GiantessDummyEntity.getPaceModeDisplayName(paceIdx),
                            active ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_PACE, paceIdx, true, false),
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                    Tooltip.create(Component.literal("日常自动 B 类直立跑；压迫感 A 类大步奔袭需指令触发"))
            );
            btn.active = hasSelection;
            this.addRenderableWidget(btn);
        }
    }

    private void buildSoundAndShakeRows(int x, int w, int soundY, int shakeY, int rowH,
                                        @Nullable GiantessSummary selected, boolean hasSelection) {
        float soundMult = hasSelection ? selected.soundScale() : 0.0F;
        boolean soundOff = soundMult <= 0.001F;
        String soundVal = formatMultiplier(soundMult);
        String soundFull = soundOff ? "脚步声：静音" : "脚步声 " + soundVal;
        String soundShort = soundOff ? "声音：关" : "声音 " + soundVal;
        this.soundSelectorButton = this.addNumericStepperRow(
                x, soundY, w, rowH,
                soundFull, soundShort,
                hasSelection ? (soundOff ? ChatFormatting.GRAY : ChatFormatting.GREEN) : ChatFormatting.DARK_GRAY,
                hasSelection && !soundOff ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                hasSelection && soundMult > GiantessDummyEntity.MIN_FOOTSTEP_SOUND_SCALE + 0.001F,
                hasSelection && soundMult < GiantessDummyEntity.MAX_FOOTSTEP_SOUND_SCALE - 0.001F,
                hasSelection,
                () -> this.adjustFootstepSound(selected, -1.0F),
                () -> this.cycleFootstepSound(selected, 1),
                () -> this.adjustFootstepSound(selected, 1.0F)
        );
        if (hasSelection) {
            float soundRatio = soundMult / GiantessDummyEntity.MAX_FOOTSTEP_SOUND_SCALE;
            this.soundSelectorButton.setProgressBar(soundRatio, soundOff ? 0x805C667D : 0xFF38D996);
        }

        float shakeMult = Config.getCameraShakeIntensity();
        boolean shakeOff = shakeMult <= 0.001F;
        String shakeVal = formatMultiplier(shakeMult);
        String shakeFull = shakeOff ? "镜头晃动：关" : "镜头晃动 " + shakeVal;
        String shakeShort = shakeOff ? "晃动：关" : "晃动 " + shakeVal;
        ChatFormatting shakeColor = shakeOff ? ChatFormatting.GRAY
                : (shakeMult >= 2.25F ? ChatFormatting.GOLD : ChatFormatting.GREEN);
        this.shakeSelectorButton = this.addNumericStepperRow(
                x, shakeY, w, rowH,
                shakeFull, shakeShort,
                shakeColor,
                shakeOff ? TerminalButton.Variant.OPTION : TerminalButton.Variant.OPTION_ACTIVE,
                shakeMult > GiantessCameraShakeHandler.MIN_MULTIPLIER + 0.001F,
                shakeMult < GiantessCameraShakeHandler.MAX_MULTIPLIER - 0.001F,
                true,
                () -> this.adjustCameraShake(-1.0F),
                () -> this.cycleCameraShake(1),
                () -> this.adjustCameraShake(1.0F)
        );
        float shakeRatio = shakeMult / GiantessCameraShakeHandler.MAX_MULTIPLIER;
        int shakeBarColor = shakeOff ? 0x805C667D : (shakeMult >= 2.25F ? 0xFFE5A938 : 0xFF55C2FF);
        this.shakeSelectorButton.setProgressBar(shakeRatio, shakeBarColor);
    }

    private void adjustScale(@Nullable GiantessSummary selected, float direction) {
        if (selected == null) {
            return;
        }
        float shiftStep = selected.scale() >= 100.0F ? 50.0F : 10.0F;
        float step = hasShiftDown() ? shiftStep : (hasControlDown() ? 0.5F : 2.0F);
        float nextScale = Mth.clamp(
                selected.scale() + direction * step,
                GiantessDummyEntity.MIN_SCALE,
                GiantessDummyEntity.MAX_SCALE
        );
        this.sendAction(selected, ModNetwork.ACTION_SET_SCALE, nextScale, true, false);
    }

    private void selectGiantess(GiantessSummary summary) {
        this.selectedUuid = summary.uuid();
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
        this.listPage = nextIndex / Math.max(1, this.itemsPerPage);
        this.selectGiantess(this.summaries.get(nextIndex));
    }

    private void changeListPage(int delta) {
        int nextPage = Mth.clamp(this.listPage + delta, 0, this.getMaxPage());
        if (nextPage != this.listPage) {
            this.listPage = nextPage;
            this.rebuildWidgets();
        }
    }

    private void cycleQuickMode(int delta) {
        int nextMode = GiantessControllerItem.cycleAllowedQuickMode(this.quickMode, delta, this.survivalMode);
        this.quickMode = nextMode;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_QUICK_MODE, nextMode, true));
        this.rebuildWidgets();
    }

    // ==================== 5. 踩踏伤害页（总开关 + 5 类目标独立 Switch 开关） ====================
    private void buildStompPage(@Nullable GiantessSummary selected) {
        int switchX = this.rightX + this.rightW - CARD_PAD_X - this.stompSwitchW;

        // 顶部卡片：踩踏伤害总开关（Switch 样式）
        boolean masterOn = this.stompRules.enabled();
        int masterSwitchY = this.stompMasterY + (this.stompMasterH - this.stompSwitchH) / 2;
        this.addRenderableWidget(new TerminalSwitch(
                switchX, masterSwitchY, this.stompSwitchW, this.stompSwitchH,
                masterOn,
                Component.literal("踩踏伤害总开关"),
                this::toggleStompMaster
        ));

        // 中部卡片：5 类目标独立伤害开关（Switch 样式）
        StompDamageRules.Category[] categories = StompDamageRules.Category.VALUES;
        for (int i = 0; i < categories.length; i++) {
            StompDamageRules.Category category = categories[i];
            boolean on = this.stompRules.isCategoryEnabled(category);
            int rowY = this.stompCatRowY0 + i * this.stompCatRowStep;
            int rowSwitchY = rowY + (this.stompCatRowH - this.stompSwitchH) / 2;
            this.addRenderableWidget(new TerminalSwitch(
                    switchX, rowSwitchY, this.stompSwitchW, this.stompSwitchH,
                    on,
                    Component.literal(category.getDisplayName()),
                    () -> this.toggleStompCategory(category)
            ));
        }

        // 底部卡片：认领主人按钮
        int claimBtnW = this.stompClaimBtnW;
        int claimBtnX = this.rightX + this.rightW - CARD_PAD_X - claimBtnW;
        int infoBtnH = Math.max(16, Math.min(20, this.stompInfoH - 16));
        int infoBtnY = this.stompInfoY + (this.stompInfoH - infoBtnH) / 2 + 4;
        boolean canClaim = selected != null && !selected.ownedByMe();
        String claimLabel = selected == null ? "无目标" : (selected.ownedByMe() ? "已是主人" : "认领主人");
        TerminalButton claimBtn = TerminalButton.of(
                claimBtnX, infoBtnY, claimBtnW, infoBtnH,
                SilverKeyIcons.text(claimLabel,
                        selected != null && selected.ownedByMe() ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                btn -> this.sendAction(selected, ModNetwork.ACTION_CLAIM_OWNER, 0.0F, true, false),
                selected != null && selected.ownedByMe()
                        ? TerminalButton.Variant.OPTION_ACTIVE
                        : TerminalButton.Variant.ACCENT_AQUA
        );
        claimBtn.active = canClaim;
        this.addRenderableWidget(claimBtn);
    }

    private void toggleStompMaster() {
        this.stompRules = this.stompRules.withEnabled(!this.stompRules.enabled());
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_STOMP_DAMAGE, 0.0F, true));
        this.rebuildWidgets();
    }

    private void toggleStompCategory(StompDamageRules.Category category) {
        boolean next = !this.stompRules.isCategoryEnabled(category);
        this.stompRules = this.stompRules.withCategory(category, next);
        int actionId = switch (category) {
            case OWNER -> ModNetwork.ACTION_TOGGLE_STOMP_OWNER;
            case FRIENDLY -> ModNetwork.ACTION_TOGGLE_STOMP_FRIENDLY;
            case NEUTRAL -> ModNetwork.ACTION_TOGGLE_STOMP_NEUTRAL;
            case HOSTILE -> ModNetwork.ACTION_TOGGLE_STOMP_HOSTILE;
            case OTHER_PLAYER -> ModNetwork.ACTION_TOGGLE_STOMP_OTHER_PLAYERS;
        };
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, actionId, 0.0F, true));
        this.rebuildWidgets();
    }

    private void toggleThrowFallDamage() {
        this.throwFallDamage = !this.throwFallDamage;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_THROW_FALL_DAMAGE, 0.0F, true));
        this.rebuildWidgets();
    }

    private void toggleVisionSystem() {
        this.visionEnabled = !this.visionEnabled;
        GiantessVisionSystem.enabled = this.visionEnabled;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_VISION, 0.0F, true));
        this.rebuildWidgets();
    }

    private void cycleAvoidanceMode() {
        int nextId = (this.avoidanceModeId + 1) % FootstepSafetyAvoidance.AvoidanceMode.VALUES.length;
        this.avoidanceModeId = nextId;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_AVOIDANCE_MODE, nextId, true));
        this.rebuildWidgets();
    }

    private void cycleDestructionLevel() {
        int nextId = (this.destructionLevelId + 1) % GiantessDestructionEngine.DestructionLevel.VALUES.length;
        this.destructionLevelId = nextId;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_DESTRUCTION_LEVEL, nextId, true));
        this.rebuildWidgets();
    }

    private void toggleProtectBuildings() {
        this.protectBuildings = !this.protectBuildings;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_PROTECT_BUILDINGS, 0.0F, true));
        this.rebuildWidgets();
    }

    private void toggleFullBodyDestruction() {
        this.fullBodyDestruction = !this.fullBodyDestruction;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_FULL_BODY_DESTRUCTION, 0.0F, true));
        this.rebuildWidgets();
    }

    private void toggleDirectedStompFollowGlobal() {
        this.directedStompFollowGlobal = !this.directedStompFollowGlobal;
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_TOGGLE_DIRECTED_FOLLOW_GLOBAL, 0.0F, true));
        this.rebuildWidgets();
    }

    private TerminalButton addNumericStepperRow(
            int x, int y, int w, int h,
            String fullText, String shortText,
            ChatFormatting textColor, TerminalButton.Variant centerVariant,
            boolean minusEnabled, boolean plusEnabled, boolean centerEnabled,
            Runnable onMinus, Runnable onCycle, Runnable onPlus
    ) {
        int navW = 16;
        int navGap = 2;
        int centerW = Math.max(40, w - navW * 2 - navGap * 2);

        TerminalButton minusBtn = TerminalButton.of(
                x, y, navW, h,
                SilverKeyIcons.text("-"),
                btn -> onMinus.run(),
                TerminalButton.Variant.NORMAL
        );
        minusBtn.active = minusEnabled;
        this.addRenderableWidget(minusBtn);

        String labelText = this.font.width(fullText) <= centerW - 8 ? fullText : shortText;
        TerminalButton centerBtn = TerminalButton.of(
                x + navW + navGap, y, centerW, h,
                SilverKeyIcons.text(labelText, textColor),
                btn -> onCycle.run(),
                centerVariant
        );
        centerBtn.active = centerEnabled;
        this.addRenderableWidget(centerBtn);

        TerminalButton plusBtn = TerminalButton.of(
                x + navW + navGap + centerW + navGap, y,
                w - navW - navGap - centerW - navGap, h,
                SilverKeyIcons.text("+"),
                btn -> onPlus.run(),
                TerminalButton.Variant.NORMAL
        );
        plusBtn.active = plusEnabled;
        this.addRenderableWidget(plusBtn);
        return centerBtn;
    }

    private void adjustFootstepSound(@Nullable GiantessSummary selected, float direction) {
        if (selected == null) {
            return;
        }
        float step = hasShiftDown() ? 1.0F : (hasControlDown() ? 0.1F : 0.25F);
        float next = Mth.clamp(
                selected.soundScale() + direction * step,
                GiantessDummyEntity.MIN_FOOTSTEP_SOUND_SCALE,
                GiantessDummyEntity.MAX_FOOTSTEP_SOUND_SCALE
        );
        this.sendAction(selected, ModNetwork.ACTION_SET_SOUND, next, true, false);
    }

    private void cycleFootstepSound(@Nullable GiantessSummary selected, int delta) {
        if (selected == null) {
            return;
        }
        float next = cyclePresetValue(SOUND_PRESETS, selected.soundScale(), delta);
        this.sendAction(selected, ModNetwork.ACTION_SET_SOUND, next, true, false);
    }

    private void adjustStompDamage(float direction) {
        float step = hasShiftDown() ? 1.0F : (hasControlDown() ? 0.1F : 0.25F);
        float next = Mth.clamp(
                this.stompRules.damageMultiplier() + direction * step,
                StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                StompDamageRules.MAX_DAMAGE_MULTIPLIER
        );
        next = Math.round(next * 100.0F) / 100.0F;
        this.stompRules = this.stompRules.withDamageMultiplier(next);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_STOMP_DAMAGE_MULTIPLIER, next, true));
        this.rebuildWidgets();
    }

    private void cycleStompDamage(int delta) {
        float next = cyclePresetValue(DAMAGE_PRESETS, this.stompRules.damageMultiplier(), delta);
        this.setStompDamagePreset(next);
    }

    private void setStompDamagePreset(float value) {
        float clamped = Mth.clamp(
                value,
                StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                StompDamageRules.MAX_DAMAGE_MULTIPLIER
        );
        float rounded = Math.round(clamped * 100.0F) / 100.0F;
        this.stompRules = this.stompRules.withDamageMultiplier(rounded);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                this.selectedUuid, ModNetwork.ACTION_SET_STOMP_DAMAGE_MULTIPLIER, rounded, true));
        this.rebuildWidgets();
    }

    private static float cyclePresetValue(float[] presets, float current, int delta) {
        if (delta >= 0) {
            for (float preset : presets) {
                if (preset > current + 0.01F) {
                    return preset;
                }
            }
            return presets[0];
        }
        for (int i = presets.length - 1; i >= 0; i--) {
            if (presets[i] < current - 0.01F) {
                return presets[i];
            }
        }
        return presets[presets.length - 1];
    }

    private void adjustCameraShake(float direction) {
        float step = hasShiftDown() ? 0.5F : (hasControlDown() ? 0.1F : 0.25F);
        float next = Mth.clamp(
                Config.getCameraShakeIntensity() + direction * step,
                GiantessCameraShakeHandler.MIN_MULTIPLIER,
                GiantessCameraShakeHandler.MAX_MULTIPLIER
        );
        Config.setCameraShakeIntensity(next);
        this.rebuildWidgets();
    }

    private void cycleCameraShake(int delta) {
        float next = cyclePresetValue(SHAKE_PRESETS, Config.getCameraShakeIntensity(), delta);
        Config.setCameraShakeIntensity(next);
        this.rebuildWidgets();
    }

    private static String formatMultiplier(float multiplier) {
        int hundredths = Math.round(multiplier * 100.0F);
        if (hundredths % 100 == 0) {
            return String.format(Locale.ROOT, "%d.0x", hundredths / 100);
        }
        if (hundredths % 10 == 0) {
            return String.format(Locale.ROOT, "%.1fx", hundredths / 100.0F);
        }
        return String.format(Locale.ROOT, "%.2fx", hundredths / 100.0F);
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

    @Nullable
    private GiantessDummyEntity findClientGiantess(@Nullable UUID uuid) {
        if (uuid == null || this.minecraft == null || this.minecraft.level == null) {
            return null;
        }
        for (Entity entity : this.minecraft.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess && uuid.equals(giantess.getUUID())) {
                return giantess;
            }
        }
        return null;
    }

    private boolean isInsidePreview(double mouseX, double mouseY) {
        return this.activePage == PAGE_MAIN
                && mouseX >= this.previewX && mouseX <= this.previewX + this.previewW
                && mouseY >= this.previewY && mouseY <= this.previewY + this.previewH;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.isInsidePreview(mouseX, mouseY)) {
            this.draggingPreview = true;
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (this.quickModeButton != null && this.quickModeButton.isMouseOver(mouseX, mouseY)) {
                this.cycleQuickMode(-1);
                return true;
            }
            if (this.modelSelectorButton != null && this.modelSelectorButton.isMouseOver(mouseX, mouseY)) {
                this.cycleSelectedModel(this.getSelectedSummary(), -1);
                return true;
            }
            if (this.soundSelectorButton != null && this.soundSelectorButton.isMouseOver(mouseX, mouseY)) {
                this.cycleFootstepSound(this.getSelectedSummary(), -1);
                return true;
            }
            if (this.shakeSelectorButton != null && this.shakeSelectorButton.isMouseOver(mouseX, mouseY)) {
                this.cycleCameraShake(-1);
                return true;
            }
            if (this.damageSelectorButton != null && this.damageSelectorButton.isMouseOver(mouseX, mouseY)) {
                this.cycleStompDamage(-1);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.draggingPreview && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            this.previewYaw = Mth.wrapDegrees(this.previewYaw + (float) dragX * 1.4F);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.draggingPreview) {
            this.draggingPreview = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (mouseX >= this.panelLeft && mouseX <= this.panelLeft + LEFT_W
                && mouseY >= this.panelTop && mouseY <= this.panelTop + this.panelH
                && this.getMaxPage() > 0 && Math.abs(delta) > 0.0D) {
            this.changeListPage(delta > 0.0D ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_1) {
            this.switchPage(PAGE_MAIN);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_2) {
            this.switchPage(PAGE_VALUES);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_3) {
            this.switchPage(this.survivalMode ? PAGE_SETTINGS : PAGE_STOMP);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_4 && !this.survivalMode) {
            this.switchPage(PAGE_SETTINGS);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            int nextPage;
            if (this.survivalMode) {
                nextPage = switch (this.activePage) {
                    case PAGE_MAIN -> PAGE_VALUES;
                    case PAGE_VALUES -> PAGE_SETTINGS;
                    default -> PAGE_MAIN;
                };
            } else {
                nextPage = (this.activePage + 1) % 4;
            }
            this.switchPage(nextPage);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            this.requestRefresh();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_LEFT) {
            this.changeListPage(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_DOWN || keyCode == GLFW.GLFW_KEY_RIGHT) {
            this.changeListPage(1);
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

        // 1. 外框底板与标题栏分隔
        graphics.fill(left, top, left + this.panelW, top + this.panelH, 0xEA121621);
        graphics.renderOutline(left, top, this.panelW, this.panelH, 0xFF3E4B68);
        graphics.fill(left + 1, top + 1, left + this.panelW - 1, top + TITLE_BAR_H, 0xFF192030);
        graphics.fill(left + 1, top + TITLE_BAR_H, left + this.panelW - 1, top + TITLE_BAR_H + 1, 0xFF33405C);
        graphics.fill(left + 1, top + TITLE_BAR_H + 1, left + LEFT_W, top + this.panelH - 1, 0x55181F2F);
        graphics.fill(left + LEFT_W, top + TITLE_BAR_H + 1, left + LEFT_W + 1, top + this.panelH - 1, 0x9034415E);

        // 2. 顶部标题与数量徽章
        String titleText = this.survivalMode ? "契约控制器" : "巨大娘创造终端";
        graphics.fill(left + 8, top + 8, left + 10, top + 14,
                this.survivalMode ? 0xFFC084FC : 0xFF55C2FF);
        graphics.drawString(this.font, "§f" + titleText, left + 15, top + 7, 0xFFFFFF);
        String countPill = String.format(" %d ", this.summaries.size());
        int pillX = left + 15 + this.font.width(titleText) + 5;
        int pillW = this.font.width(countPill);
        graphics.fill(pillX, top + 6, pillX + pillW, top + 16, 0xFF26334D);
        graphics.renderOutline(pillX, top + 6, pillW, 10,
                this.survivalMode ? 0xFF7E5AA8 : 0xFF3E5278);
        graphics.drawString(this.font, countPill, pillX, top + 7,
                this.survivalMode ? 0xFFD8B4FE : 0xFF8CD6FF);

        // 3. 左侧栏小标题与空态提示
        graphics.drawString(this.font,
                this.survivalMode ? "§7已认领伙伴" : "§7目标列表",
                left + 8, top + TITLE_BAR_H + 7, 0xAAAAAA);
        if (this.summaries.isEmpty()) {
            graphics.drawString(this.font,
                    this.survivalMode ? "§7尚未认领任何伙伴" : "§7当前维度暂无巨人",
                    left + 10, top + TITLE_BAR_H + 34, 0x999999);
            graphics.drawString(this.font,
                    this.survivalMode ? "§8右键无主巨大娘建立契约" : "§8请先用刷怪蛋放置",
                    left + 10, top + TITLE_BAR_H + 47, 0x777777);
        }

        GiantessSummary selected = this.getSelectedSummary();
        if (this.activePage == PAGE_MAIN) {
            this.renderMainPage(graphics, selected, partialTick);
        } else if (this.activePage == PAGE_VALUES) {
            this.renderValuesPage(graphics, selected);
        } else if (this.activePage == PAGE_STOMP) {
            this.renderStompPage(graphics, selected);
        } else {
            this.renderSettingsPage(graphics, selected);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderMainPage(GuiGraphics graphics, @Nullable GiantessSummary selected, float partialTick) {
        // 左侧上方：GTS 全身 3D 实时预览卡；下方（创造模式）：模型外观切换卡
        this.renderPreviewCard(graphics, selected, partialTick);
        if (!this.survivalMode && this.mainModelH > 0) {
            List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
            int extCount = GiantessModelCatalog.getExternalModelCount();
            String modelRight = String.format("§7%d+%d", Math.max(0, allModels.size() - extCount), extCount);
            this.renderCard(graphics, this.previewX, this.mainModelY, this.previewW, this.mainModelH,
                    UiIcons.MODEL, ChatFormatting.GREEN, "模型外观", modelRight, false);
        }

        // 右侧顶部：简洁目标摘要卡
        int x = this.actionX;
        int y = this.summaryY;
        int w = this.actionW;
        int h = this.summaryH;
        graphics.fill(x, y, x + w, y + h, 0x851B2335);
        graphics.renderOutline(x, y, w, h, selected != null ? 0xFF3B4D70 : 0x60323E58);
        if (selected != null) {
            graphics.fill(x, y + 1, x + 2, y + h - 1, 0xFF45E6A8);
            int line1Y = y + (h < 36 ? 5 : 7);
            int line2Y = y + (h < 36 ? 18 : 22);

            String statusText = " " + selected.getStatusText() + " ";
            int badgeW = this.font.width(statusText);
            int badgeX = x + w - badgeW - 5;
            boolean grabbing = selected.grabState() != GiantessDummyEntity.GRAB_IDLE;
            boolean attacking = selected.directedAttackMode() != GiantessDirectedAttackController.MODE_NONE;
            int badgeBg = !selected.loaded() ? 0xFF3E2E18
                    : (attacking ? 0xFF4A1E26
                    : (grabbing ? 0xFF453618 : (selected.following() ? 0xFF1A3D34 : 0xFF253047)));
            int badgeBorder = !selected.loaded() ? 0xFFC28E30
                    : (attacking ? 0xFFE04B5A
                    : (grabbing ? 0xFFC29638 : (selected.following() ? 0xFF38C98E : 0xFF44567A)));
            int badgeColor = !selected.loaded() ? 0xFFFFC14D
                    : (attacking ? 0xFFFF8896
                    : (grabbing ? 0xFFFFD866 : (selected.following() ? 0xFF6BF2BC : 0xFFC8D4ED)));
            graphics.fill(badgeX, line1Y - 1, badgeX + badgeW, line1Y + 9, badgeBg);
            graphics.renderOutline(badgeX, line1Y - 1, badgeW, 10, badgeBorder);
            graphics.drawString(this.font, statusText, badgeX, line1Y, badgeColor);

            int maxNameW = Math.max(20, badgeX - x - 12);
            String clippedName = this.font.plainSubstrByWidth(selected.label(), maxNameW);
            graphics.drawString(this.font, "§f" + clippedName, x + 7, line1Y, 0xFFFFFF);

            String meta = String.format("§d%.1fx(%d格) §8· 距%.0fm",
                    selected.scale(), Math.round(selected.scale() * 2.0F), selected.distance());
            graphics.drawString(this.font, this.font.plainSubstrByWidth(meta, w - 12), x + 7, line2Y, 0xAAB4CC);
        } else {
            graphics.drawString(this.font, "§7未选中目标", x + 8, y + (h - 8) / 2, 0x999999);
        }

        // 右侧四张高频操作卡
        this.renderCard(graphics, this.actionX, this.mainMoveY, this.actionW, this.mainMoveH,
                UiIcons.MOVE, ChatFormatting.AQUA, "移动指令", null, false);
        this.renderCard(graphics, this.actionX, this.mainAttackY, this.actionW, this.mainAttackH,
                UiIcons.PACE, ChatFormatting.RED, "踩踏与袭击", null, false);
        this.renderCard(graphics, this.actionX, this.mainInteractY, this.actionW, this.mainInteractH,
                UiIcons.INTERACT, ChatFormatting.LIGHT_PURPLE, "肢体互动", null, false);
        if (this.survivalMode) {
            this.renderCard(graphics, this.actionX, this.mainTpY, this.actionW, this.mainTpH,
                    UiIcons.MANAGE, ChatFormatting.LIGHT_PURPLE, "契约模式", "§d生存限定", false);
            int infoX = this.actionX + CARD_PAD_X;
            int infoW = this.actionW - CARD_PAD_X * 2;
            int lineY = this.mainTpY + (this.mainTpH < 48 ? 14 : 18);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7仅控制已认领伙伴（日常陪伴）", infoW),
                    infoX, lineY, 0xAAB4CC);
            if (this.mainTpH >= 44) {
                graphics.drawString(this.font,
                        this.font.plainSubstrByWidth("§8传送/缩放/规则请用创造终端", infoW),
                        infoX, lineY + 11, 0x7A8499);
            }
        } else {
            this.renderCard(graphics, this.actionX, this.mainTpY, this.actionW, this.mainTpH,
                    UiIcons.TP_HERE, ChatFormatting.AQUA, "快捷传送", null, false);
        }
    }

    private void renderPreviewCard(GuiGraphics graphics, @Nullable GiantessSummary selected, float partialTick) {
        int px = this.previewX;
        int py = this.previewY;
        int pw = this.previewW;
        int ph = this.previewH;

        // 展台深色渐变底板与边框
        graphics.fillGradient(px, py, px + pw, py + ph, 0xB8182236, 0xD8101624);
        graphics.renderOutline(px, py, pw, ph, selected != null ? 0xFF3E5278 : 0x60323E58);

        // 底部柔和圆台光晕
        int footAreaY = py + ph - 24;
        graphics.fill(px + 12, footAreaY - 2, px + pw - 12, footAreaY, 0x3555C2FF);
        graphics.fill(px + 20, footAreaY, px + pw - 20, footAreaY + 2, 0x2055C2FF);

        // 顶部小标题
        graphics.drawString(this.font, "§7全身预览", px + 6, py + 5, 0xA8B5D1);

        GiantessDummyEntity liveEntity = selected != null ? this.findClientGiantess(selected.uuid()) : null;
        if (liveEntity != null) {
            this.renderGiantessFullBody(graphics, liveEntity, px, py + 15, pw, ph - 36, partialTick);
        } else if (selected != null) {
            String tip1 = selected.loaded() ? "§7超出渲染范围" : "§e区块未加载";
            String tip2 = selected.loaded()
                    ? "§8靠近或传送后预览"
                    : (this.survivalMode ? "§8靠近后恢复实时互动" : "§8可直接传送或召唤过来");
            graphics.drawCenteredString(this.font, tip1, px + pw / 2, py + ph / 2 - 8,
                    selected.loaded() ? 0x99A4BC : 0xFFC14D);
            graphics.drawCenteredString(this.font,
                    this.font.plainSubstrByWidth(tip2, pw - 8),
                    px + pw / 2, py + ph / 2 + 5, 0x778096);
        } else {
            graphics.drawCenteredString(this.font, "§8暂无目标", px + pw / 2, py + ph / 2 - 4, 0x778096);
        }

        // 底部提示：创造模式正下方已有模型外观卡，预览底部仅保留简洁“拖拽旋转”；生存模式展示“模型名 · 拖拽旋转”
        if (selected != null) {
            if (!this.survivalMode && this.mainModelH > 0) {
                graphics.drawCenteredString(this.font, "§8拖拽旋转视角", px + pw / 2, py + ph - 12, 0x8F9BB5);
            } else {
                String modelName = GiantessDummyEntity.getModelPresetDisplayName(selected.modelPreset());
                String suffix = " · 拖拽旋转";
                int maxNameW = Math.max(16, pw - 8 - this.font.width(suffix));
                String displayName = this.font.width(modelName) <= maxNameW
                        ? modelName
                        : this.font.plainSubstrByWidth(modelName, Math.max(8, maxNameW - this.font.width("…"))) + "…";
                graphics.drawCenteredString(this.font,
                        "§8" + displayName + suffix,
                        px + pw / 2, py + ph - 12, 0x8F9BB5);
            }
        }
    }

    /**
     * 在裁剪框内等比渲染完整全身 3D 模型（自动抵消实体体型倍率，保证 1.5x~500x 均完整入镜）。
     */
    private void renderGiantessFullBody(GuiGraphics graphics, GiantessDummyEntity entity,
                                        int boxX, int boxY, int boxW, int boxH, float partialTick) {
        Minecraft mc = this.minecraft;
        if (mc == null || boxW <= 12 || boxH <= 16) {
            return;
        }

        float entityScale = Math.max(0.5F, entity.getGiantessScale());
        float targetHeightPx = Math.min(boxH * 0.88F, boxW * 1.95F);
        float renderScale = targetHeightPx / (BASE_MODEL_HEIGHT_BLOCKS * entityScale);
        float centerX = boxX + boxW * 0.5F;
        float footY = boxY + (boxH + targetHeightPx) * 0.5F;

        // 备份实体朝向，避免拖拽预览影响真实世界姿态
        float oldBodyRot = entity.yBodyRot;
        float oldBodyRotO = entity.yBodyRotO;
        float oldYRot = entity.getYRot();
        float oldYRotO = entity.yRotO;
        float oldXRot = entity.getXRot();
        float oldXRotO = entity.xRotO;
        float oldHeadRot = entity.yHeadRot;
        float oldHeadRotO = entity.yHeadRotO;

        graphics.flush();
        graphics.enableScissor(boxX + 1, boxY, boxX + boxW - 1, boxY + boxH + 4);
        Lighting.setupForEntityInInventory();

        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        dispatcher.setRenderShadow(false);

        var poseStack = graphics.pose();
        poseStack.pushPose();
        poseStack.translate(centerX, footY, 120.0D);
        poseStack.mulPoseMatrix(new Matrix4f().scaling(renderScale, renderScale, -renderScale));
        poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        poseStack.mulPose(Axis.YP.rotationDegrees(this.previewYaw));

        float bodyYaw = 180.0F;
        entity.yBodyRot = bodyYaw;
        entity.yBodyRotO = bodyYaw;
        entity.setYRot(bodyYaw);
        entity.yRotO = bodyYaw;
        entity.setXRot(0.0F);
        entity.xRotO = 0.0F;
        entity.yHeadRot = bodyYaw;
        entity.yHeadRotO = bodyYaw;

        try {
            MultiBufferSource.BufferSource buffers = graphics.bufferSource();
            RenderSystem.runAsFancy(() -> dispatcher.render(
                    entity, 0.0D, 0.0D, 0.0D, 0.0F, partialTick,
                    poseStack, buffers, FULL_BRIGHT_LIGHT));
            buffers.endBatch();
        } finally {
            entity.yBodyRot = oldBodyRot;
            entity.yBodyRotO = oldBodyRotO;
            entity.setYRot(oldYRot);
            entity.yRotO = oldYRotO;
            entity.setXRot(oldXRot);
            entity.xRotO = oldXRotO;
            entity.yHeadRot = oldHeadRot;
            entity.yHeadRotO = oldHeadRotO;
            poseStack.popPose();
            dispatcher.setRenderShadow(true);
            Lighting.setupFor3DItems();
            graphics.disableScissor();
        }
    }

    private void renderValuesPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        if (this.survivalMode) {
            this.renderSurvivalValuesPage(graphics, selected);
        } else {
            this.renderCreativeValuesPage(graphics, selected);
        }
    }

    private void renderSurvivalValuesPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int rTextX = this.setRightX + CARD_PAD_X;
        int rTextW = this.setColW - CARD_PAD_X * 2;

        // 左卡：声音与镜头（移除声音下方冗余文字提示）
        this.renderCard(graphics, this.setLeftX, this.valL0Y, this.setColW, this.valL0H,
                UiIcons.SOUND, ChatFormatting.AQUA, "声音与镜头", "§7实体/本地", false);

        // 右卡：伙伴数值（只读总览，左右对齐避免文字截断）
        this.renderCard(graphics, this.setRightX, this.valR0Y, this.setColW, this.valR0H,
                UiIcons.SCALE, ChatFormatting.LIGHT_PURPLE, "伙伴数值", "§d只读", false);
        int infoY = this.valR0Y + 22;
        int step = this.valR0H >= 190 ? 18 : 15;
        if (selected != null) {
            float audibleRange = selected.soundScale() <= 0.001F
                    ? 0.0F
                    : ColossalTerrainSampler.getFootstepAudibleRange(selected.scale()) * selected.soundScale();
            String hearingText = audibleRange <= 0.5F ? "静音" : String.format("约 %.0f 格", audibleRange);
            String modelName = GiantessDummyEntity.getModelPresetDisplayName(selected.modelPreset());

            this.renderStatRow(graphics, rTextX, infoY, rTextW, "当前体型",
                    String.format("§d%.1fx §8(%d格)", selected.scale(), Math.round(selected.scale() * 2.0F)));
            this.renderStatRow(graphics, rTextX, infoY + step, rTextW, "脚步听距", "§a" + hearingText);
            this.renderStatRow(graphics, rTextX, infoY + step * 2, rTextW, "镜头晃动",
                    "§b" + formatMultiplier(Config.getCameraShakeIntensity()));
            this.renderStatRow(graphics, rTextX, infoY + step * 3, rTextW, "当前外观", "§f" + modelName);
        } else {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7尚未选中已认领伙伴", rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§8右键无主巨大娘建立契约", rTextW),
                    rTextX, infoY + step, 0x7A8499);
        }
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth("§8体型缩放与伤害倍率仅限创造终端", rTextW),
                rTextX, this.valR0Y + this.valR0H - 14, 0x7A8499);
    }

    private void renderCreativeValuesPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int lTextX = this.setLeftX + CARD_PAD_X;
        int lTextW = this.setColW - CARD_PAD_X * 2;
        int rTextX = this.setRightX + CARD_PAD_X;
        int rTextW = this.setColW - CARD_PAD_X * 2;

        // 左列上卡：体型缩放
        String scaleRight = selected != null
                ? String.format("§d%.1fx·%d格", selected.scale(), Math.round(selected.scale() * 2.0F))
                : "§8未选中";
        this.renderCard(graphics, this.setLeftX, this.valL0Y, this.setColW, this.valL0H,
                UiIcons.SCALE, ChatFormatting.AQUA, "体型缩放", scaleRight, false);
        if (this.valL0H >= 112) {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§8Shift ±10/50 · Ctrl ±0.5 · 上限 500x", lTextW),
                    lTextX, this.valL0Y + this.valL0H - 12, 0x8490A8);
        }

        // 左列下卡：踩踏伤害倍率
        String dmgHint = this.stompRules.enabled() ? "§6生效中" : "§7总开关关";
        this.renderCard(graphics, this.setLeftX, this.valL1Y, this.setColW, this.valL1H,
                UiIcons.PACE, ChatFormatting.GOLD, "踩踏伤害倍率", dmgHint, false);
        if (this.valL1H >= 88) {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§8分类开关请在顶部「踩踏」页配置", lTextW),
                    lTextX, this.valL1Y + this.valL1H - 12, 0x8490A8);
        }

        // 右列上卡：声音与震感（移除下方文字提示）
        this.renderCard(graphics, this.setRightX, this.valR0Y, this.setColW, this.valR0H,
                UiIcons.SOUND, ChatFormatting.AQUA, "声音与震感", "§7实体/本地", false);

        // 右列下卡：数值总览（去除“实时”二字，逐项分行展示，彻底避免文字截断）
        this.renderCard(graphics, this.setRightX, this.valR1Y, this.setColW, this.valR1H,
                UiIcons.MANAGE, ChatFormatting.YELLOW, "数值总览", null, false);
        int headerH = this.valR1H < 120 ? 16 : 20;
        if (selected != null) {
            float audibleRange = selected.soundScale() <= 0.001F
                    ? 0.0F
                    : ColossalTerrainSampler.getFootstepAudibleRange(selected.scale()) * selected.soundScale();
            String hearingText = audibleRange <= 0.5F ? "静音" : String.format("%.0f 格", audibleRange);
            String stompState = this.stompRules.enabled()
                    ? ("§c" + formatMultiplier(this.stompRules.damageMultiplier()))
                    : "§7已关闭";

            int rowCount = 6;
            int availBodyH = Math.max(60, this.valR1H - headerH - 6);
            int step = Math.max(11, Math.min(22, availBodyH / rowCount));
            int infoY = this.valR1Y + headerH + Math.max(0, (availBodyH - step * rowCount) / 2);

            this.renderStatRow(graphics, rTextX, infoY, rTextW, "身高体量",
                    String.format("§d%.1fx §8(%d格)", selected.scale(), Math.round(selected.scale() * 2.0F)));
            this.renderStatRow(graphics, rTextX, infoY + step, rTextW, "脚步听距", "§a" + hearingText);
            this.renderStatRow(graphics, rTextX, infoY + step * 2, rTextW, "镜头震感",
                    "§b" + formatMultiplier(Config.getCameraShakeIntensity()));
            this.renderStatRow(graphics, rTextX, infoY + step * 3, rTextW, "踩踏伤害", stompState);
            this.renderStatRow(graphics, rTextX, infoY + step * 4, rTextW, "破坏预算",
                    "§f" + GiantessDestructionEngine.maxBlocksPerTick + " 格/t");
            this.renderStatRow(graphics, rTextX, infoY + step * 5, rTextW, "当前距离",
                    String.format("§f%.1f 格", selected.distance()));
        } else {
            int infoY = this.valR1Y + headerH + 4;
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7左侧未选中任何目标", rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§8选中目标后可查看与调整数值", rTextW),
                    rTextX, infoY + 14, 0x7A8499);
        }
    }

    private void renderStatRow(GuiGraphics graphics, int x, int y, int width, String label, String value) {
        graphics.drawString(this.font, "§7" + label, x, y, 0xA8B4CC);
        int labelW = this.font.width(label) + 6;
        int maxValW = Math.max(20, width - labelW);
        String clippedVal = this.font.plainSubstrByWidth(value, maxValW);
        int valW = this.font.width(clippedVal);
        graphics.drawString(this.font, clippedVal, x + width - valW, y, 0xFFFFFF);
    }

    private void renderSettingsPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        if (this.survivalMode) {
            this.renderSurvivalSettingsPage(graphics, selected);
        } else {
            this.renderCreativeSettingsPage(graphics, selected);
        }
    }

    private void renderSurvivalSettingsPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int rTextX = this.setRightX + CARD_PAD_X;
        int rTextW = this.setColW - CARD_PAD_X * 2;

        // 左列卡片（无 Shift/左右键提示，步伐方式仅含 4 种走路方式）
        this.renderCard(graphics, this.setLeftX, this.setL0Y, this.setColW, this.setL0H,
                UiIcons.MANAGE, ChatFormatting.YELLOW, "快捷动作", null, false);
        this.renderCard(graphics, this.setLeftX, this.setL1Y, this.setColW, this.setL1H,
                UiIcons.PACE, ChatFormatting.GREEN, "步伐方式", null, false);

        // 右列整高卡片：契约信息与快捷键说明
        this.renderCard(graphics, this.setRightX, this.setR0Y, this.setColW, this.setR0H,
                UiIcons.MODEL, ChatFormatting.LIGHT_PURPLE, "契约说明", "§d生存限定", false);
        int infoY = this.setR0Y + 22;
        int lineStep = this.setR0H >= 190 ? 16 : 14;
        if (selected != null) {
            String sizeText = String.format("§7当前体型：§d%.1fx §8(%d 格)",
                    selected.scale(), Math.round(selected.scale() * 2.0F));
            String modelName = GiantessDummyEntity.getModelPresetDisplayName(selected.modelPreset());
            graphics.drawString(this.font, this.font.plainSubstrByWidth(sizeText, rTextW),
                    rTextX, infoY, 0xC8D4ED);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7当前外观：§f" + modelName, rTextW),
                    rTextX, infoY + lineStep, 0xC8D4ED);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7契约状态：§a已认领伙伴", rTextW),
                    rTextX, infoY + lineStep * 2, 0xC8D4ED);
        } else {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§7尚未选中已认领伙伴", rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth("§8右键无主巨大娘即可建立契约", rTextW),
                    rTextX, infoY + lineStep, 0x7A8499);
        }
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth("§8快捷键：1主页 2数值 3设置 Tab切换", rTextW),
                rTextX, this.setR0Y + this.setR0H - 26, 0x8490A8);
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth("§8缩放/改模/传送/规则仅限创造终端", rTextW),
                rTextX, this.setR0Y + this.setR0H - 13, 0x7A8499);
    }

    private void renderCreativeSettingsPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        // 左列：快捷动作（无文字 Shift/左右键提示） + 步伐方式（仅保留 4 种走路方式）
        this.renderCard(graphics, this.setLeftX, this.setL0Y, this.setColW, this.setL0H,
                UiIcons.MANAGE, ChatFormatting.YELLOW, "快捷动作", null, false);
        this.renderCard(graphics, this.setLeftX, this.setL1Y, this.setColW, this.setL1H,
                UiIcons.PACE, ChatFormatting.GREEN, "步伐方式", null, false);

        // 右列：按类型拆分的沙盒规则（去除底部小字提示，已移除危险操作）
        this.renderCard(graphics, this.setRightX, this.setR0Y, this.setColW, this.setR0H,
                UiIcons.POSTURE, ChatFormatting.AQUA, "行为规则", null, false);
        this.renderCard(graphics, this.setRightX, this.setR1Y, this.setColW, this.setR1H,
                UiIcons.MANAGE, ChatFormatting.GOLD, "破坏规则", null, false);
    }

    private void renderStompPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int textX = this.rightX + CARD_PAD_X;
        int availSwitchTextW = Math.max(40, this.rightW - CARD_PAD_X * 2 - this.stompSwitchW - 8);
        int availClaimTextW = Math.max(40, this.rightW - CARD_PAD_X * 2 - this.stompClaimBtnW - 8);

        // 1. 总开关卡片（右侧为 Switch 开关，开绿关淡）
        boolean masterOn = this.stompRules.enabled();
        this.renderCard(graphics, this.rightX, this.stompMasterY, this.rightW, this.stompMasterH,
                UiIcons.PACE, masterOn ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "踩踏伤害总开关", null, false);
        String masterHint = masterOn
                ? "§7脚底落地伤害随体型与步态缩放（水中减伤）"
                : "§7总开关已关，所有目标均免受踩踏伤害";
        int masterTextY = this.stompMasterY + this.stompMasterH - (this.stompMasterH < 42 ? 12 : 14);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(masterHint, availSwitchTextW),
                textX, masterTextY, 0xAAB4CC);

        // 2. 分类开关卡片
        this.renderCard(graphics, this.rightX, this.stompCatY, this.rightW, this.stompCatH,
                UiIcons.MANAGE, ChatFormatting.YELLOW,
                "目标分类开关", "§75 类独立控制", false);

        StompDamageRules.Category[] categories = StompDamageRules.Category.VALUES;
        String[] rowIcons = {
                UiIcons.POSTURE,
                UiIcons.FOLLOW,
                UiIcons.INTERACT,
                UiIcons.RUSH,
                UiIcons.MOVE
        };
        ChatFormatting[] rowColors = {
                ChatFormatting.AQUA,
                ChatFormatting.GREEN,
                ChatFormatting.YELLOW,
                ChatFormatting.RED,
                ChatFormatting.LIGHT_PURPLE
        };
        String[] rowHints = {
                "放置/认领该实体者",
                "村民/动物/宠物/悦灵",
                "狼/铁傀儡/末影人等",
                "僵尸/骷髅/苦力怕等",
                "除主人外其他玩家"
        };

        for (int i = 0; i < categories.length; i++) {
            StompDamageRules.Category category = categories[i];
            int rowY = this.stompCatRowY0 + i * this.stompCatRowStep;
            int rowMidY = rowY + (this.stompCatRowH - 8) / 2;

            // 淡淡的交替底带，提升 5 行开关的视觉对齐感
            int stripBg = (i % 2 == 0) ? 0x35222C42 : 0x1F182032;
            graphics.fill(textX - 2, rowY - 1, this.rightX + this.rightW - CARD_PAD_X + 2,
                    rowY + this.stompCatRowH + 1, stripBg);

            Component labelComp = UiIcons.label(rowIcons[i], rowColors[i],
                    category.getDisplayName(), ChatFormatting.WHITE);
            graphics.drawString(this.font, labelComp, textX, rowMidY, 0xFFFFFF);

            int nameEndW = this.font.width(labelComp) + 6;
            if (availSwitchTextW - nameEndW >= 54) {
                String clippedHint = this.font.plainSubstrByWidth(rowHints[i], availSwitchTextW - nameEndW);
                graphics.drawString(this.font, "§8" + clippedHint, textX + nameEndW, rowMidY, 0x8F9BB5);
            }
        }

        // 3. 主人与说明卡片
        String ownerBadge = selected == null
                ? "§8未选中"
                : (selected.ownedByMe() ? "§a主人：你" : (selected.hasOwner() ? "§e已绑定他人" : "§7暂无主人"));
        this.renderCard(graphics, this.rightX, this.stompInfoY, this.rightW, this.stompInfoH,
                UiIcons.POSTURE, ChatFormatting.AQUA,
                "主人绑定与说明", null, false);
        int infoTextY = this.stompInfoY + this.stompInfoH - (this.stompInfoH < 40 ? 12 : 14);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(ownerBadge, availClaimTextW),
                textX, infoTextY, 0x99A4BC);
    }

    private void renderCard(GuiGraphics graphics, int x, int y, int w, int h,
                            String iconGlyph, ChatFormatting iconColor,
                            String title, @Nullable String rightHint, boolean danger) {
        int bg = danger ? 0x6529161D : 0x65192133;
        int border = danger ? 0x908C3946 : 0x70344363;
        graphics.fill(x, y, x + w, y + h, bg);
        graphics.renderOutline(x, y, w, h, border);

        int titleY = y + (h < 46 ? 3 : 5);
        Component titleComp = UiIcons.label(iconGlyph, iconColor, title,
                danger ? ChatFormatting.RED : ChatFormatting.WHITE);
        graphics.drawString(this.font, titleComp, x + CARD_PAD_X, titleY, 0xFFFFFF);

        if (rightHint != null && w >= 100 && h >= 40) {
            int hintW = this.font.width(rightHint);
            if (hintW + this.font.width(titleComp) + 18 <= w) {
                graphics.drawString(this.font, rightHint, x + w - CARD_PAD_X - hintW, titleY, 0x8F9BB5);
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
