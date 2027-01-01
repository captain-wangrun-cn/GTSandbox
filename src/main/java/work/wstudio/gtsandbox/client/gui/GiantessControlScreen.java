package work.wstudio.gtsandbox.client.gui;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.Config;
import work.wstudio.gtsandbox.client.GiantessPointSelectController;
import work.wstudio.gtsandbox.client.fx.GiantessCameraShakeHandler;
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
 *     <li>主页：实时全身 3D 预览（鼠标拖拽 360° 旋转）+ 模型外观切换与热重载 + 摘要与主人绑定（创造模式）+ 移动/踩踏袭击/肢体互动/传送；</li>
 *     <li>数值页：集中收纳体型缩放、脚步声、镜头晃动、踩踏伤害倍率与数值总览；</li>
 *     <li>踩踏页（创造限定，位于设置之前）：总开关与 5 类目标独立 Switch 开关；</li>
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
    private static final String[] SHORT_POSTURE_KEYS = {
            "gtsandbox.gui.control.posture_short.standing",
            "gtsandbox.gui.control.posture_short.sitting",
            "gtsandbox.gui.control.posture_short.kneeling",
            "gtsandbox.gui.control.posture_short.lying",
            "gtsandbox.gui.control.posture_short.sleep"
    };
    private static final String[] SHORT_AVOID_KEYS = {
            "gtsandbox.gui.control.avoid_short.cautious",
            "gtsandbox.gui.control.avoid_short.ally",
            "gtsandbox.gui.control.avoid_short.unconscious"
    };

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
    private boolean showStoryDeleteWarning = false;
    @Nullable
    private UUID pendingDeleteConfirmUuid = null;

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

    // 踩踏规则页：两张纵向卡片（总开关 + 5 类目标开关）
    private int stompMasterY;
    private int stompMasterH;
    private int stompCatY;
    private int stompCatH;
    private int stompCatHeaderH;
    private int stompCatRowY0;
    private int stompCatRowH;
    private int stompCatRowStep;
    private int stompSwitchW = 30;
    private int stompSwitchH = 14;

    @Nullable
    private TerminalButton quickModeButton;
    private TerminalButton poseStudioButton;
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
        super(Component.translatable(survivalMode
                ? "gtsandbox.gui.control.title.survival"
                : "gtsandbox.gui.control.title.creative"));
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
            this.mainModelH = compact ? 36 : 40;
            this.previewH = Math.max(96, this.rightH - this.mainModelH - (compact ? 5 : 7));
            this.mainModelY = this.previewY + this.previewH + (compact ? 5 : 7);
        }

        this.actionX = this.previewX + this.previewW + previewGap;
        this.actionW = this.rightW - this.previewW - previewGap;

        this.summaryY = this.rightY;
        // 创造模式摘要卡第二行右侧内置主人绑定按钮，略微增高以留出舒适点击高度
        this.summaryH = this.survivalMode ? (compact ? 28 : 32) : (compact ? 31 : 34);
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

        // 踩踏规则页两张纵向卡片（主人绑定按钮已迁移至主页摘要卡）
        int stompGap = compact ? 5 : 6;
        this.stompMasterH = compact ? 38 : 44;
        this.stompCatH = Math.max(106, this.rightH - this.stompMasterH - stompGap);
        this.stompMasterY = this.rightY;
        this.stompCatY = this.stompMasterY + this.stompMasterH + stompGap;
        this.stompCatHeaderH = compact ? 14 : 16;
        int catBottomPad = compact ? 4 : 6;
        int catRowGap = compact ? 3 : 6;
        int catInnerH = this.stompCatH - this.stompCatHeaderH - catBottomPad;
        this.stompCatRowH = Math.max(14, Math.min(26, (catInnerH - catRowGap * 4) / 5));
        this.stompCatRowStep = this.stompCatRowH + catRowGap;
        int totalRowsH = this.stompCatRowH * 5 + catRowGap * 4;
        this.stompCatRowY0 = this.stompCatY + this.stompCatHeaderH + Math.max(0, (catInnerH - totalRowsH) / 2);
        this.stompSwitchW = compact ? 26 : 30;
        this.stompSwitchH = Math.min(this.stompCatRowH - 2, compact ? 12 : 14);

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
        this.poseStudioButton = null;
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
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.close"))
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_ESC, ChatFormatting.WHITE)))
        ));

        int navH = 15;
        int navY = this.panelTop + (TITLE_BAR_H - navH) / 2;
        String tabMain = I18n.get("gtsandbox.gui.control.tab.main");
        String tabValues = I18n.get("gtsandbox.gui.control.tab.values");
        String tabStomp = I18n.get("gtsandbox.gui.control.tab.stomp");
        String tabSettings = I18n.get("gtsandbox.gui.control.tab.settings");
        int maxTabTextW = Math.max(
                Math.max(this.font.width(tabMain), this.font.width(tabValues)),
                Math.max(this.survivalMode ? 0 : this.font.width(tabStomp), this.font.width(tabSettings))
        );
        int baseNavW = this.panelW < 410 ? 39 : 42;
        int navW = Mth.clamp(Math.max(baseNavW, maxTabTextW + 10), baseNavW, 64);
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
                        tabMain, onMain ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_MAIN),
                onMain ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable(this.survivalMode
                                ? "gtsandbox.gui.control.tab.main.tip_survival"
                                : "gtsandbox.gui.control.tab.main.tip_creative"))
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.letterKeyCap('1').withStyle(ChatFormatting.YELLOW)))
        ));

        boolean onValues = this.activePage == PAGE_VALUES;
        this.addRenderableWidget(TerminalButton.of(
                valuesX, navY, navW, navH,
                UiIcons.buttonLabel(this.font, navW, UiIcons.SCALE,
                        onValues ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                        tabValues, onValues ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_VALUES),
                onValues ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable(this.survivalMode
                                ? "gtsandbox.gui.control.tab.values.tip_survival"
                                : "gtsandbox.gui.control.tab.values.tip_creative"))
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.letterKeyCap('2').withStyle(ChatFormatting.YELLOW)))
        ));

        if (!this.survivalMode) {
            boolean onStomp = this.activePage == PAGE_STOMP;
            this.addRenderableWidget(TerminalButton.of(
                    stompX, navY, navW, navH,
                    UiIcons.buttonLabel(this.font, navW, UiIcons.PACE,
                            onStomp ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                            tabStomp, onStomp ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                    btn -> this.switchPage(PAGE_STOMP),
                    onStomp ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                    Tooltip.create(Component.empty()
                            .append(SilverKeyIcons.translatable("gtsandbox.gui.control.tab.stomp.tip"))
                            .append(SilverKeyIcons.text(" "))
                            .append(SilverKeyIcons.letterKeyCap('3').withStyle(ChatFormatting.YELLOW)))
            ));
        }

        boolean onSettings = this.activePage == PAGE_SETTINGS;
        char settingsShortcut = this.survivalMode ? '3' : '4';
        this.addRenderableWidget(TerminalButton.of(
                settingsX, navY, navW, navH,
                UiIcons.buttonLabel(this.font, navW, UiIcons.MANAGE,
                        onSettings ? ChatFormatting.AQUA : ChatFormatting.GRAY,
                        tabSettings, onSettings ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                btn -> this.switchPage(PAGE_SETTINGS),
                onSettings ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable(this.survivalMode
                                ? "gtsandbox.gui.control.tab.settings.tip_survival"
                                : "gtsandbox.gui.control.tab.settings.tip_creative"))
                        .append(SilverKeyIcons.text(" "))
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
                stateBadge = SilverKeyIcons.text(
                        " " + I18n.get("gtsandbox.gui.control.badge_unloaded"), ChatFormatting.GOLD);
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
                    Tooltip.create(Component.literal(I18n.get(
                            "gtsandbox.gui.control.list.tooltip",
                            summary.label(),
                            String.format(java.util.Locale.ROOT, "%.1f", summary.scale()),
                            String.valueOf(Math.round(summary.scale() * 2.0F)),
                            I18n.get(summary.getStatusTranslationKey()),
                            String.format(java.util.Locale.ROOT, "%.1f", summary.distance()))))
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
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.prev_page"))
                        .append(SilverKeyIcons.text(" "))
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
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.refresh", ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.letterKeyCap('R').withStyle(ChatFormatting.YELLOW));
        this.addRenderableWidget(TerminalButton.of(
                listX + 22, this.bottomBarY, listItemW - 44, this.bottomBarH,
                refreshLabel,
                btn -> this.requestRefresh(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.letterKeyCap('R').withStyle(ChatFormatting.YELLOW))
                        .append(SilverKeyIcons.text(" "))
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.refresh.tip")))
        ));

        TerminalButton nextBtn = TerminalButton.of(
                listX + listItemW - 20, this.bottomBarY, 20, this.bottomBarH,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.changeListPage(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.next_page"))
                        .append(SilverKeyIcons.text(" "))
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

        // 摘要卡右上角之下（创造模式）：主人绑定按钮（与渲染共用宽度计算，避免重叠）
        if (!this.survivalMode) {
            int claimBtnH = this.summaryH < 33 ? 13 : 14;
            int claimBtnW = this.computeSummaryClaimBtnWidth(selected);
            int claimBtnX = this.actionX + this.actionW - claimBtnW - 5;
            int claimBtnY = this.summaryY + this.summaryH - claimBtnH - (this.summaryH < 33 ? 3 : 4);
            boolean canClaim = selected != null && !selected.ownedByMe();
            boolean ownedByMe = selected != null && selected.ownedByMe();
            TerminalButton claimBtn = TerminalButton.of(
                    claimBtnX, claimBtnY, claimBtnW, claimBtnH,
                    SilverKeyIcons.translatable(getOwnerClaimButtonKey(selected),
                            ownedByMe ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    btn -> this.sendAction(selected, ModNetwork.ACTION_CLAIM_OWNER, 0.0F, true, false),
                    ownedByMe
                            ? TerminalButton.Variant.OPTION_ACTIVE
                            : TerminalButton.Variant.ACCENT_AQUA,
                    Tooltip.create(SilverKeyIcons.text(getOwnerStatusText(selected)))
            );
            claimBtn.active = canClaim;
            this.addRenderableWidget(claimBtn);
        }

        // 卡片 0：移动指令（走到 / 奔袭 改为点击关闭面板后选点执行）
        int moveHeader = this.mainMoveH < 34 ? 12 : 14;
        int moveRowH = Math.max(14, Math.min(19, this.mainMoveH - moveHeader - 4));
        int moveRowY = this.mainMoveY + moveHeader + Math.max(0, (this.mainMoveH - moveHeader - moveRowH - 3) / 2);

        TerminalButton gotoBtn = TerminalButton.of(
                innerX, moveRowY, w4, moveRowH,
                UiIcons.buttonLabel(this.font, w4, UiIcons.MOVE, ChatFormatting.AQUA,
                        I18n.get("gtsandbox.gui.control.btn.goto"), ChatFormatting.WHITE),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.GOTO),
                TerminalButton.Variant.ACCENT_AQUA,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.btn.goto.tip"))
        );
        gotoBtn.active = hasSelection;
        this.addRenderableWidget(gotoBtn);

        TerminalButton rushBtn = TerminalButton.of(
                innerX + (w4 + gap), moveRowY, w4, moveRowH,
                UiIcons.buttonLabel(this.font, w4, UiIcons.RUSH, ChatFormatting.GOLD,
                        I18n.get("gtsandbox.gui.control.btn.rush"), ChatFormatting.GOLD),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.RUSH),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.btn.rush.tip"))
        );
        rushBtn.active = hasSelection;
        this.addRenderableWidget(rushBtn);

        this.addActionButton(innerX + (w4 + gap) * 2, moveRowY, w4, moveRowH,
                UiIcons.FOLLOW, isFollowing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                I18n.get(isFollowing
                        ? "gtsandbox.gui.control.btn.following"
                        : "gtsandbox.gui.control.btn.follow"),
                isFollowing ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                isFollowing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.NORMAL,
                I18n.get("gtsandbox.gui.control.btn.follow.tip"),
                selected, ModNetwork.ACTION_TOGGLE_FOLLOW, false, true);
        this.addActionButton(innerX + (w4 + gap) * 3, moveRowY, innerW - (w4 + gap) * 3, moveRowH,
                UiIcons.STOP, ChatFormatting.RED,
                I18n.get("gtsandbox.gui.control.btn.stop"), ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                I18n.get("gtsandbox.gui.control.btn.stop.tip"),
                selected, ModNetwork.ACTION_STOP, false, true);

        // 卡片 1：踩踏与袭击（三个踩踏/袭击动作独立区域，点击关闭面板后选点确认）
        int atkHeader = this.mainAttackH < 34 ? 12 : 14;
        int atkRowH = Math.max(14, Math.min(19, this.mainAttackH - atkHeader - 4));
        int atkRowY = this.mainAttackY + atkHeader + Math.max(0, (this.mainAttackH - atkHeader - atkRowH - 3) / 2);

        TerminalButton stompBtn = TerminalButton.of(
                innerX, atkRowY, w3, atkRowH,
                UiIcons.buttonLabel(this.font, w3, UiIcons.PACE, ChatFormatting.RED,
                        I18n.get("gtsandbox.gui.control.btn.stomp"), ChatFormatting.RED),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.STOMP),
                TerminalButton.Variant.DANGER,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.btn.stomp.tip"))
        );
        stompBtn.active = hasSelection;
        this.addRenderableWidget(stompBtn);

        TerminalButton crushBtn = TerminalButton.of(
                innerX + w3 + gap, atkRowY, w3, atkRowH,
                UiIcons.buttonLabel(this.font, w3, UiIcons.RUSH, ChatFormatting.GOLD,
                        I18n.get("gtsandbox.gui.control.btn.crush"), ChatFormatting.GOLD),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.CRUSH),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.btn.crush.tip"))
        );
        crushBtn.active = hasSelection;
        this.addRenderableWidget(crushBtn);

        TerminalButton palmSlamBtn = TerminalButton.of(
                innerX + (w3 + gap) * 2, atkRowY, innerW - (w3 + gap) * 2, atkRowH,
                UiIcons.buttonLabel(this.font, innerW - (w3 + gap) * 2,
                        UiIcons.INTERACT, ChatFormatting.LIGHT_PURPLE,
                        I18n.get("gtsandbox.gui.control.btn.palm"), ChatFormatting.LIGHT_PURPLE),
                btn -> this.startPointSelection(selected, GiantessPointSelectController.SelectMode.PALM_SLAM),
                TerminalButton.Variant.ACCENT_PURPLE,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.btn.palm.tip"))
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
                UiIcons.INTERACT, ChatFormatting.WHITE,
                I18n.get("gtsandbox.gui.control.btn.grab"), ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                I18n.get("gtsandbox.gui.control.btn.grab.tip"),
                selected, ModNetwork.ACTION_GRAB, true, true);
        this.addActionButton(innerX + w3 + gap, intRow0Y, w3, intRowH,
                UiIcons.SHOULDER, ChatFormatting.LIGHT_PURPLE,
                I18n.get("gtsandbox.gui.control.btn.shoulder"), ChatFormatting.LIGHT_PURPLE,
                TerminalButton.Variant.ACCENT_PURPLE,
                I18n.get("gtsandbox.gui.control.btn.shoulder.tip"),
                selected, ModNetwork.ACTION_PLACE_SHOULDER, true, true);
        this.addActionButton(innerX + (w3 + gap) * 2, intRow0Y, innerW - (w3 + gap) * 2, intRowH,
                UiIcons.CLIMB, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.btn.climb"), ChatFormatting.WHITE,
                TerminalButton.Variant.NORMAL,
                I18n.get("gtsandbox.gui.control.btn.climb.tip"),
                selected, ModNetwork.ACTION_CLIMB, true, true);

        this.addActionButton(innerX, intRow1Y, w2, intRowH,
                UiIcons.RELEASE, isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                I18n.get("gtsandbox.gui.control.btn.release"),
                isGrabbing ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                I18n.get(isGrabbing
                        ? "gtsandbox.gui.control.btn.release.tip_active"
                        : "gtsandbox.gui.control.btn.not_grabbing"),
                selected, ModNetwork.ACTION_RELEASE, true, isGrabbing);
        this.addActionButton(innerX + w2 + gap, intRow1Y, innerW - w2 - gap, intRowH,
                UiIcons.THROW, isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                I18n.get("gtsandbox.gui.control.btn.throw"),
                isGrabbing ? ChatFormatting.YELLOW : ChatFormatting.GRAY,
                isGrabbing ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION,
                I18n.get(isGrabbing
                        ? "gtsandbox.gui.control.btn.throw.tip_active"
                        : "gtsandbox.gui.control.btn.not_grabbing"),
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
                    SilverKeyIcons.translatable(SHORT_POSTURE_KEYS[i],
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
            boolean storyProtected = selected != null && selected.storyDeleteProtected();
            boolean confirmingDelete = selected != null && !storyProtected
                    && selected.uuid().equals(this.pendingDeleteConfirmUuid);
            Component deleteLabel = Component.literal(I18n.get(confirmingDelete
                            ? "gtsandbox.gui.control.btn.delete_confirm"
                            : "gtsandbox.gui.control.btn.delete"))
                    .withStyle(storyProtected || confirmingDelete ? ChatFormatting.RED : ChatFormatting.WHITE);
            String deleteTipKey = storyProtected
                    ? "gtsandbox.gui.control.delete.story_hint"
                    : (confirmingDelete
                            ? "gtsandbox.gui.control.btn.delete_confirm.tip"
                            : "gtsandbox.gui.control.btn.delete.tip");
            Button.OnPress onDeletePress = btn -> {
                if (selected == null) {
                    return;
                }
                if (selected.storyDeleteProtected()) {
                    this.pendingDeleteConfirmUuid = null;
                    this.showStoryDeleteWarning = true;
                    return;
                }
                if (!selected.uuid().equals(this.pendingDeleteConfirmUuid)) {
                    this.pendingDeleteConfirmUuid = selected.uuid();
                    this.rebuildWidgets();
                    return;
                }
                this.pendingDeleteConfirmUuid = null;
                this.sendAction(selected, ModNetwork.ACTION_DELETE, 0.0F, true, false);
            };

            if (this.mainTpH >= 52) {
                int tpRowH = Math.max(15, Math.min(19, (this.mainTpH - tpHeader - gap - 4) / 2));
                int tpBodyH = tpRowH * 2 + gap;
                int tpRow0Y = this.mainTpY + tpHeader + Math.max(0, (this.mainTpH - tpHeader - tpBodyH - 3) / 2);
                int tpRow1Y = tpRow0Y + tpRowH + gap;
                int delW = Math.max(46, Math.min(64, innerW / 3));
                int tpHereW = innerW - delW - gap;

                this.addActionButton(innerX, tpRow0Y, innerW, tpRowH,
                        UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE,
                        I18n.get("gtsandbox.gui.control.btn.tp_to_her"), ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_PURPLE,
                        I18n.get("gtsandbox.gui.control.btn.tp_to_her.tip"),
                        selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);
                this.addActionButton(innerX, tpRow1Y, tpHereW, tpRowH,
                        UiIcons.TP_HERE, ChatFormatting.AQUA,
                        I18n.get("gtsandbox.gui.control.btn.tp_her_here"), ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_AQUA,
                        I18n.get("gtsandbox.gui.control.btn.tp_her_here.tip"),
                        selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);
                TerminalButton delBtn = this.addRenderableWidget(new TerminalButton(
                        innerX + tpHereW + gap, tpRow1Y, delW, tpRowH,
                        deleteLabel,
                        onDeletePress,
                        TerminalButton.Variant.DANGER,
                        storyProtected || confirmingDelete,
                        Tooltip.create(Component.translatable(deleteTipKey))
                ));
                delBtn.active = hasSelection;
            } else {
                int tpRowH = Math.max(14, Math.min(19, this.mainTpH - tpHeader - 4));
                int tpRowY = this.mainTpY + tpHeader + Math.max(0, (this.mainTpH - tpHeader - tpRowH - 3) / 2);
                int delW = Math.max(42, Math.min(54, innerW / 4));
                int pairW = (innerW - delW - gap * 2) / 2;
                this.addActionButton(innerX, tpRowY, pairW, tpRowH,
                        UiIcons.TP_THERE, ChatFormatting.LIGHT_PURPLE,
                        I18n.get("gtsandbox.gui.control.btn.tp_to_her"), ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_PURPLE,
                        I18n.get("gtsandbox.gui.control.btn.tp_to_her.tip"),
                        selected, ModNetwork.ACTION_TP_PLAYER_TO_HER, true, true);
                this.addActionButton(innerX + pairW + gap, tpRowY, pairW, tpRowH,
                        UiIcons.TP_HERE, ChatFormatting.AQUA,
                        I18n.get("gtsandbox.gui.control.btn.tp_her_here_short"), ChatFormatting.WHITE,
                        TerminalButton.Variant.ACCENT_AQUA,
                        I18n.get("gtsandbox.gui.control.btn.tp_her_here.tip"),
                        selected, ModNetwork.ACTION_TP_TO_PLAYER, true, true);
                TerminalButton delBtn = this.addRenderableWidget(new TerminalButton(
                        innerX + pairW * 2 + gap * 2, tpRowY, innerW - pairW * 2 - gap * 2, tpRowH,
                        deleteLabel,
                        onDeletePress,
                        TerminalButton.Variant.DANGER,
                        storyProtected || confirmingDelete,
                        Tooltip.create(Component.translatable(deleteTipKey))
                ));
                delBtn.active = hasSelection;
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
     * 主页左侧 3D 预览正下方的「模型外观」卡片（仅创造终端开放）：
     * 点击主按钮打开独立角色模型库菜单，支持 3D 实时预览、动作演示与详细档案查看。
     */
    private void buildMainModelCard(@Nullable GiantessSummary selected) {
        if (this.mainModelH <= 0) {
            return;
        }
        List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
        String currentModelId = selected != null
                ? GiantessModelCatalog.normalizeModelId(selected.modelPreset())
                : GiantessModelCatalog.DEFAULT_MODEL_ID;
        GiantessModelDescriptor currentDesc = GiantessModelCatalog.findDescriptor(currentModelId);

        int padX = 4;
        int mInnerX = this.previewX + padX;
        int mInnerW = this.previewW - padX * 2;
        int mHeader = this.mainModelH < 38 ? 14 : 15;
        int mRowH = Math.max(16, Math.min(20, this.mainModelH - mHeader - 4));
        int mRow0Y = this.mainModelY + mHeader;

        boolean isExternalModel = currentDesc != null
                && currentDesc.source() != GiantessModelDescriptor.ModelSource.BUILTIN;
        String displayName = selected != null
                ? GiantessModelCatalog.getDisplayNameComponent(currentModelId).getString()
                : I18n.get("gtsandbox.gui.control.model.open_menu");
        String buttonText = selected != null
                ? (mInnerW >= 96
                        ? I18n.get("gtsandbox.gui.control.model.button", displayName)
                        : displayName)
                : I18n.get("gtsandbox.gui.control.model.open_menu");
        Component menuLabel = this.buildModelMenuButtonLabel(
                mInnerW, isExternalModel, buttonText);

        TerminalButton openGalleryBtn = TerminalButton.of(
                mInnerX, mRow0Y, mInnerW, mRowH,
                menuLabel,
                btn -> this.openModelGallery(selected),
                isExternalModel ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(buildModelTooltip(currentModelId, currentDesc, allModels.size()))
        );
        openGalleryBtn.active = !allModels.isEmpty();
        this.addRenderableWidget(openGalleryBtn);

        // 在模型库按钮正下方（或预览框底部悬浮条）提供 Pose Studio 摆拍编辑器快捷入口
        int poseBtnY = this.previewY + this.previewH - 20;
        TerminalButton openPoseStudioBtn = TerminalButton.of(
                mInnerX, poseBtnY, mInnerW, 17,
                SilverKeyIcons.translatable("gtsandbox.gui.pose_studio.title", ChatFormatting.AQUA),
                btn -> {
                    if (selected != null && this.minecraft != null) {
                        this.minecraft.setScreen(new GiantessPoseStudioScreen(selected.uuid(), this));
                    }
                },
                TerminalButton.Variant.ACCENT_AQUA,
                Tooltip.create(Component.translatable("gtsandbox.gui.pose_studio.tip"))
        );
        openPoseStudioBtn.active = (selected != null && selected.loaded());
        this.poseStudioButton = openPoseStudioBtn;
        this.addRenderableWidget(openPoseStudioBtn);
    }

    private Component buildModelMenuButtonLabel(int buttonWidth, boolean isExternalModel, String text) {
        ChatFormatting color = isExternalModel ? ChatFormatting.AQUA : ChatFormatting.GREEN;
        Component icon = UiIcons.icon(isExternalModel ? UiIcons.EXTERNAL : UiIcons.MODEL, color);
        String tail = " ›";
        int iconW = this.font.width(icon) + this.font.width(" ");
        int tailW = this.font.width(tail);
        if (buttonWidth >= 72) {
            int maxTextW = Math.max(18, buttonWidth - iconW - tailW - 8);
            String clipped = this.font.width(text) <= maxTextW
                    ? text
                    : this.font.plainSubstrByWidth(text, Math.max(8, maxTextW - this.font.width("…"))) + "…";
            return Component.empty()
                    .append(icon)
                    .append(SilverKeyIcons.text(" "))
                    .append(SilverKeyIcons.text(clipped, color))
                    .append(SilverKeyIcons.text(tail, ChatFormatting.GRAY));
        }
        String clipped = this.font.plainSubstrByWidth(text, Math.max(14, buttonWidth - 6));
        return SilverKeyIcons.text(clipped, color);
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
                SilverKeyIcons.translatable("gtsandbox.gui.control.scale.shrink"),
                btn -> this.adjustScale(selected, -1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.scale.shrink.tip1"))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.scale.shrink.tip2"))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_CTRL, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.text(" -0.5")))
        );
        minusBtn.active = hasSelection;
        this.addRenderableWidget(minusBtn);

        TerminalButton plusBtn = TerminalButton.of(
                lInnerX + halfW + gap, sRow2Y, lInnerW - halfW - gap, sRowH,
                SilverKeyIcons.translatable("gtsandbox.gui.control.scale.grow"),
                btn -> this.adjustScale(selected, 1.0F),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.empty()
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.scale.grow.tip1"))
                        .append(SilverKeyIcons.icon(SilverKeyIcons.KEY_SHIFT, ChatFormatting.WHITE))
                        .append(SilverKeyIcons.translatable("gtsandbox.gui.control.scale.grow.tip2"))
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
        String dmgFull = dmgMult <= 0.001F
                ? I18n.get("gtsandbox.gui.control.damage.off")
                : I18n.get("gtsandbox.gui.control.damage.value", dmgVal);
        String dmgShort = dmgMult <= 0.001F
                ? I18n.get("gtsandbox.gui.control.damage.off_short")
                : I18n.get("gtsandbox.gui.control.damage.value_short", dmgVal);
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
                SilverKeyIcons.translatable(this.visionEnabled
                        ? "gtsandbox.gui.control.rule.vision_on"
                        : "gtsandbox.gui.control.rule.vision_off", visColor),
                btn -> this.toggleVisionSystem(),
                this.visionEnabled ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.translatable(this.visionEnabled
                        ? "gtsandbox.gui.control.rule.vision_on.tip"
                        : "gtsandbox.gui.control.rule.vision_off.tip"))
        ));

        ChatFormatting fallColor = this.throwFallDamage ? ChatFormatting.RED : ChatFormatting.GREEN;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r0Row1Y, rInnerW, r0RowH,
                UiIcons.buttonLabel(this.font, rInnerW,
                        UiIcons.FALL_DMG, fallColor,
                        I18n.get(this.throwFallDamage
                                ? "gtsandbox.gui.control.rule.fall_dmg_on"
                                : "gtsandbox.gui.control.rule.fall_dmg_off"),
                        fallColor),
                btn -> this.toggleThrowFallDamage(),
                this.throwFallDamage ? TerminalButton.Variant.DANGER : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(Component.translatable(this.throwFallDamage
                        ? "gtsandbox.gui.control.rule.fall_dmg_on.tip"
                        : "gtsandbox.gui.control.rule.fall_dmg_off.tip"))
        ));

        FootstepSafetyAvoidance.AvoidanceMode avoidMode =
                FootstepSafetyAvoidance.AvoidanceMode.byId(this.avoidanceModeId);
        ChatFormatting avoidColor = switch (avoidMode) {
            case CAUTIOUS -> ChatFormatting.GREEN;
            case ALLY_ONLY -> ChatFormatting.AQUA;
            case UNCONSCIOUS -> ChatFormatting.GOLD;
        };
        String avoidName = I18n.get(avoidMode.getTranslationKey());
        String avoidShortName = I18n.get(SHORT_AVOID_KEYS[avoidMode.getId()]);
        String avoidFull = I18n.get("gtsandbox.gui.control.rule.avoid", avoidName);
        String avoidShort = I18n.get("gtsandbox.gui.control.rule.avoid", avoidShortName);
        String avoidLabel = this.font.width(avoidFull) <= rInnerW - 8 ? avoidFull : avoidShort;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r0Row2Y, rInnerW, r0RowH,
                SilverKeyIcons.text(avoidLabel, avoidColor),
                btn -> this.cycleAvoidanceMode(),
                avoidMode == FootstepSafetyAvoidance.AvoidanceMode.UNCONSCIOUS
                        ? TerminalButton.Variant.ACCENT_GOLD
                        : TerminalButton.Variant.OPTION_ACTIVE,
                Tooltip.create(Component.translatable(
                        "gtsandbox.gui.control.rule.avoid.tip",
                        avoidName,
                        I18n.get(avoidMode.getDescriptionKey())))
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
        String destrName = I18n.get(destrLevel.getTranslationKey());
        String destrFull = I18n.get("gtsandbox.gui.control.rule.destruction",
                destrName, String.valueOf(destrLevel.getLevel()));
        String destrShort = I18n.get("gtsandbox.gui.control.rule.destruction_short",
                destrName, String.valueOf(destrLevel.getLevel()));
        String destrText = this.font.width(destrFull) <= rInnerW - 8 ? destrFull : destrShort;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row0Y, rInnerW, r1RowH,
                SilverKeyIcons.text(destrText, destrColor),
                btn -> this.cycleDestructionLevel(),
                destrVariant,
                Tooltip.create(Component.translatable(
                        "gtsandbox.gui.control.rule.destruction.tip",
                        destrName,
                        I18n.get(destrLevel.getDescriptionKey())))
        ));

        ChatFormatting protColor = this.protectBuildings ? ChatFormatting.GREEN : ChatFormatting.RED;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row1Y, rInnerW, r1RowH,
                SilverKeyIcons.translatable(this.protectBuildings
                        ? "gtsandbox.gui.control.rule.protect_on"
                        : "gtsandbox.gui.control.rule.protect_off", protColor),
                btn -> this.toggleProtectBuildings(),
                this.protectBuildings ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.DANGER,
                Tooltip.create(Component.translatable(this.protectBuildings
                        ? "gtsandbox.gui.control.rule.protect_on.tip"
                        : "gtsandbox.gui.control.rule.protect_off.tip"))
        ));

        boolean bodyActive = this.fullBodyDestruction && destrLevel != GiantessDestructionEngine.DestructionLevel.OFF;
        ChatFormatting bodyColor = bodyActive ? ChatFormatting.GOLD : ChatFormatting.GRAY;
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row2Y, rInnerW, r1RowH,
                SilverKeyIcons.translatable(this.fullBodyDestruction
                        ? "gtsandbox.gui.control.rule.body_on"
                        : "gtsandbox.gui.control.rule.body_off", bodyColor),
                btn -> this.toggleFullBodyDestruction(),
                bodyActive ? TerminalButton.Variant.ACCENT_GOLD : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.translatable(this.fullBodyDestruction
                        ? "gtsandbox.gui.control.rule.body_on.tip"
                        : "gtsandbox.gui.control.rule.body_off.tip"))
        ));

        ChatFormatting dirColor = this.directedStompFollowGlobal ? ChatFormatting.AQUA : ChatFormatting.RED;
        String dirKey = this.directedStompFollowGlobal
                ? "gtsandbox.gui.control.rule.directed_global"
                : "gtsandbox.gui.control.rule.directed_force";
        this.addRenderableWidget(TerminalButton.of(
                rInnerX, r1Row3Y, rInnerW, r1RowH,
                SilverKeyIcons.translatable(dirKey, dirColor),
                btn -> this.toggleDirectedStompFollowGlobal(),
                this.directedStompFollowGlobal ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.DANGER,
                Tooltip.create(Component.translatable(dirKey + ".tip"))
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
                Tooltip.create(Component.translatable("gtsandbox.gui.control.quick.prev"))
        ));

        String modeName = I18n.get(GiantessControllerItem.getQuickModeTranslationKey(this.quickMode));
        String clippedQuick = this.font.plainSubstrByWidth(modeName, Math.max(24, centerW - 8));
        TerminalButton modeBtn = TerminalButton.of(
                x + navW + navGap, y, centerW, h,
                SilverKeyIcons.text(clippedQuick, ChatFormatting.WHITE),
                btn -> this.cycleQuickMode(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.quick.current", modeName))
        );
        this.quickModeButton = modeBtn;
        this.addRenderableWidget(modeBtn);

        this.addRenderableWidget(TerminalButton.of(
                x + navW + navGap + centerW + navGap, y,
                w - navW - navGap - centerW - navGap, h,
                SilverKeyIcons.icon(SilverKeyIcons.ARROW_RIGHT),
                btn -> this.cycleQuickMode(1),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.translatable("gtsandbox.gui.control.quick.next"))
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
                    SilverKeyIcons.translatable(GiantessDummyEntity.getPaceModeTranslationKey(paceIdx),
                            active ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    b -> this.sendAction(selected, ModNetwork.ACTION_SET_PACE, paceIdx, true, false),
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                    Tooltip.create(Component.translatable("gtsandbox.gui.control.pace.tip"))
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
        String soundFull = soundOff
                ? I18n.get("gtsandbox.gui.control.sound.off")
                : I18n.get("gtsandbox.gui.control.sound.value", soundVal);
        String soundShort = soundOff
                ? I18n.get("gtsandbox.gui.control.sound.off_short")
                : I18n.get("gtsandbox.gui.control.sound.value_short", soundVal);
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
        String shakeFull = shakeOff
                ? I18n.get("gtsandbox.gui.control.shake.off")
                : I18n.get("gtsandbox.gui.control.shake.value", shakeVal);
        String shakeShort = shakeOff
                ? I18n.get("gtsandbox.gui.control.shake.off_short")
                : I18n.get("gtsandbox.gui.control.shake.value_short", shakeVal);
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
                Component.translatable("gtsandbox.gui.control.stomp.master"),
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
                    Component.translatable(category.getTranslationKey()),
                    () -> this.toggleStompCategory(category)
            ));
        }
    }

    private int computeSummaryClaimBtnWidth(@Nullable GiantessSummary selected) {
        String text = I18n.get(getOwnerClaimButtonKey(selected));
        int maxW = Math.max(40, Math.min(72, this.actionW / 2 - 4));
        return Mth.clamp(this.font.width(text) + 10, 40, maxW);
    }

    private static String getOwnerClaimButtonKey(@Nullable GiantessSummary selected) {
        if (selected == null) {
            return "gtsandbox.gui.control.owner.no_target";
        }
        return selected.ownedByMe()
                ? "gtsandbox.gui.control.owner.already"
                : "gtsandbox.gui.control.owner.claim";
    }

    private static String getOwnerStatusText(@Nullable GiantessSummary selected) {
        if (selected == null) {
            return I18n.get("gtsandbox.gui.control.badge.unselected");
        }
        if (selected.ownedByMe()) {
            return I18n.get("gtsandbox.gui.control.owner.you");
        }
        return selected.hasOwner()
                ? I18n.get("gtsandbox.gui.control.owner.other")
                : I18n.get("gtsandbox.gui.control.owner.none");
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

    private static Component buildModelTooltip(
            String modelId,
            @Nullable GiantessModelDescriptor desc,
            int totalModels
    ) {
        Component clickHint = Component.empty()
                .append(SilverKeyIcons.mouseLeft())
                .append(SilverKeyIcons.text(" "))
                .append(SilverKeyIcons.translatable(
                        "gtsandbox.gui.control.model.tooltip_open",
                        ChatFormatting.AQUA,
                        String.valueOf(totalModels)));
        if (desc == null) {
            return Component.translatable("gtsandbox.gui.control.model.tooltip_missing", modelId)
                    .append(clickHint);
        }
        String name = GiantessModelCatalog.getDisplayNameComponent(desc.modelId()).getString();
        String descKey = GiantessModelCatalog.getDescriptionTranslationKey(desc.modelId());
        String descText = descKey != null ? I18n.get(descKey) : desc.description();
        String rigKey = GiantessModelCatalog.getRigSummaryTranslationKey(desc.modelId());
        String rigText = rigKey != null ? I18n.get(rigKey) : desc.rigSummary();
        String sourceText = I18n.get(switch (desc.source()) {
            case MODEL_PACK -> "gtsandbox.gui.gallery.source.model_pack";
            case ADDON -> "gtsandbox.gui.gallery.source.external";
            case BUILTIN -> "gtsandbox.gui.gallery.source.builtin";
        });
        return Component.translatable(
                "gtsandbox.gui.control.model.tooltip_detail",
                name,
                sourceText,
                desc.author(),
                desc.modelId(),
                rigText,
                descText
        ).append(clickHint);
    }

    private void openModelGallery(@Nullable GiantessSummary selected) {
        if (this.minecraft == null) {
            return;
        }
        UUID uuid = selected != null ? selected.uuid() : null;
        String label = selected != null
                ? selected.label()
                : I18n.get("gtsandbox.gui.control.model.preview_only");
        String currentId = selected != null ? selected.modelPreset() : GiantessModelCatalog.DEFAULT_MODEL_ID;
        this.minecraft.setScreen(new GiantessModelGalleryScreen(this, uuid, label, currentId));
    }

    /**
     * 当玩家在 {@link GiantessModelGalleryScreen} 中应用新模型时，主动向服务端拉取最新摘要以同步终端显示。
     */
    void onExternalModelSelectionApplied(UUID targetUuid, String appliedModelId) {
        this.selectedUuid = targetUuid;
        this.requestRefresh();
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
        if (this.poseStudioButton != null && this.poseStudioButton.isMouseOver(mouseX, mouseY)) {
            return false;
        }
        return this.activePage == PAGE_MAIN
                && mouseX >= this.previewX && mouseX <= this.previewX + this.previewW
                && mouseY >= this.previewY && mouseY <= this.previewY + this.previewH;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.showStoryDeleteWarning) {
            this.showStoryDeleteWarning = false;
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.isInsidePreview(mouseX, mouseY)) {
            this.draggingPreview = true;
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (this.quickModeButton != null && this.quickModeButton.isMouseOver(mouseX, mouseY)) {
                this.cycleQuickMode(-1);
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
        if (this.showStoryDeleteWarning) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_SPACE) {
                this.showStoryDeleteWarning = false;
                return true;
            }
            return true;
        }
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
        String titleText = I18n.get(this.survivalMode
                ? "gtsandbox.gui.control.title.survival"
                : "gtsandbox.gui.control.title.creative");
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
                I18n.get(this.survivalMode
                        ? "gtsandbox.gui.control.list.partners"
                        : "gtsandbox.gui.control.list.targets"),
                left + 8, top + TITLE_BAR_H + 7, 0xAAAAAA);
        if (this.summaries.isEmpty()) {
            graphics.drawString(this.font,
                    I18n.get(this.survivalMode
                            ? "gtsandbox.gui.control.list.empty_survival"
                            : "gtsandbox.gui.control.list.empty_creative"),
                    left + 10, top + TITLE_BAR_H + 34, 0x999999);
            graphics.drawString(this.font,
                    I18n.get(this.survivalMode
                            ? "gtsandbox.gui.control.list.empty_survival_hint"
                            : "gtsandbox.gui.control.list.empty_creative_hint"),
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

        if (this.showStoryDeleteWarning) {
            this.renderStoryDeleteWarningOverlay(graphics);
        }
    }

    /**
     * 渲染剧情主角删除拦截的猩红魔女警示弹窗（高对比度居中覆盖层）。
     */
    private void renderStoryDeleteWarningOverlay(GuiGraphics graphics) {
        graphics.pose().pushPose();
        graphics.pose().translate(0.0F, 0.0F, 400.0F);
        graphics.fill(0, 0, this.width, this.height, 0xC4080204);

        int boxW = Math.min(280, this.width - 24);
        int boxH = 104;
        int bx = (this.width - boxW) / 2;
        int by = (this.height - boxH) / 2;

        graphics.fill(bx, by, bx + boxW, by + boxH, 0xFA24070B);
        graphics.renderOutline(bx, by, boxW, boxH, 0xFFFF2E44);
        graphics.renderOutline(bx + 2, by + 2, boxW - 4, boxH - 4, 0x66FF2E44);
        graphics.fill(bx + 1, by + 1, bx + boxW - 1, by + 4, 0xFFFF2E44);

        String title = I18n.get("gtsandbox.gui.control.delete.story_title");
        graphics.drawCenteredString(this.font, "§c§l" + title, bx + boxW / 2, by + 18, 0xFFFF4B5C);

        String body = I18n.get("gtsandbox.gui.control.delete.story_body");
        var lines = this.font.split(Component.literal(body), boxW - 26);
        int lineY = by + 40;
        for (var line : lines) {
            graphics.drawCenteredString(this.font, line, bx + boxW / 2, lineY, 0xFFE8C6CA);
            lineY += 11;
        }

        String dismiss = I18n.get("gtsandbox.gui.control.delete.story_dismiss");
        graphics.drawCenteredString(this.font, dismiss, bx + boxW / 2, by + boxH - 18, 0xFFB88890);
        graphics.pose().popPose();
    }

    private void renderMainPage(GuiGraphics graphics, @Nullable GiantessSummary selected, float partialTick) {
        // 左侧上方：GTS 全身 3D 实时预览卡；下方（创造模式）：模型外观切换卡
        this.renderPreviewCard(graphics, selected, partialTick);
        if (!this.survivalMode && this.mainModelH > 0) {
            List<GiantessModelDescriptor> allModels = GiantessModelCatalog.getAllModels();
            int extCount = GiantessModelCatalog.getExternalModelCount();
            String modelRight = String.format("§7%d+%d", Math.max(0, allModels.size() - extCount), extCount);
            this.renderCard(graphics, this.previewX, this.mainModelY, this.previewW, this.mainModelH,
                    UiIcons.MODEL, ChatFormatting.GREEN,
                    I18n.get("gtsandbox.gui.control.card.model"), modelRight, false);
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
            int line1Y;
            int line2Y;
            if (this.survivalMode) {
                line1Y = y + (h < 36 ? 5 : 7);
                line2Y = y + (h < 36 ? 18 : 22);
            } else {
                int claimBtnH = h < 33 ? 13 : 14;
                int claimBtnY = y + h - claimBtnH - (h < 33 ? 3 : 4);
                line1Y = y + (h < 33 ? 4 : 5);
                line2Y = claimBtnY + (claimBtnH - 8) / 2;
            }

            String statusText = " " + I18n.get(selected.getStatusTranslationKey()) + " ";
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

            String meta = I18n.get(
                    "gtsandbox.gui.control.summary.meta",
                    String.format(java.util.Locale.ROOT, "%.1f", selected.scale()),
                    String.valueOf(Math.round(selected.scale() * 2.0F)),
                    String.format(java.util.Locale.ROOT, "%.0f", selected.distance()));
            int maxMetaW = this.survivalMode
                    ? (w - 12)
                    : Math.max(20, w - this.computeSummaryClaimBtnWidth(selected) - 16);
            graphics.drawString(this.font, this.font.plainSubstrByWidth(meta, maxMetaW), x + 7, line2Y, 0xAAB4CC);
        } else {
            int maxNoTargetW = this.survivalMode
                    ? (w - 14)
                    : Math.max(20, w - this.computeSummaryClaimBtnWidth(null) - 17);
            graphics.drawString(this.font,
                    "§7" + this.font.plainSubstrByWidth(
                            I18n.get("gtsandbox.common.no_target_selected"), maxNoTargetW),
                    x + 8, y + (h - 8) / 2, 0x999999);
        }

        // 右侧四张高频操作卡
        this.renderCard(graphics, this.actionX, this.mainMoveY, this.actionW, this.mainMoveH,
                UiIcons.MOVE, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.card.move"), null, false);
        this.renderCard(graphics, this.actionX, this.mainAttackY, this.actionW, this.mainAttackH,
                UiIcons.PACE, ChatFormatting.RED,
                I18n.get("gtsandbox.gui.control.card.attack"), null, false);
        this.renderCard(graphics, this.actionX, this.mainInteractY, this.actionW, this.mainInteractH,
                UiIcons.INTERACT, ChatFormatting.LIGHT_PURPLE,
                I18n.get("gtsandbox.gui.control.card.interact"), null, false);
        if (this.survivalMode) {
            this.renderCard(graphics, this.actionX, this.mainTpY, this.actionW, this.mainTpH,
                    UiIcons.MANAGE, ChatFormatting.LIGHT_PURPLE,
                    I18n.get("gtsandbox.gui.control.card.contract"),
                    I18n.get("gtsandbox.gui.control.badge.survival_only"), false);
            int infoX = this.actionX + CARD_PAD_X;
            int infoW = this.actionW - CARD_PAD_X * 2;
            int lineY = this.mainTpY + (this.mainTpH < 48 ? 14 : 18);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.contract.line1"), infoW),
                    infoX, lineY, 0xAAB4CC);
            if (this.mainTpH >= 44) {
                graphics.drawString(this.font,
                        this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.contract.line2"), infoW),
                        infoX, lineY + 11, 0x7A8499);
            }
        } else {
            this.renderCard(graphics, this.actionX, this.mainTpY, this.actionW, this.mainTpH,
                    UiIcons.TP_HERE, ChatFormatting.AQUA,
                    I18n.get("gtsandbox.gui.control.card.tp"), null, false);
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
        graphics.drawString(this.font, I18n.get("gtsandbox.gui.control.preview.title"),
                px + 6, py + 5, 0xA8B5D1);

        GiantessDummyEntity liveEntity = selected != null ? this.findClientGiantess(selected.uuid()) : null;
        if (liveEntity != null) {
            this.renderGiantessFullBody(graphics, liveEntity, px, py + 15, pw, ph - 36, partialTick);
        } else if (selected != null) {
            String tip1 = I18n.get(selected.loaded()
                    ? "gtsandbox.gui.control.preview.out_of_range"
                    : "gtsandbox.gui.control.preview.unloaded");
            String tip2 = I18n.get(selected.loaded()
                    ? "gtsandbox.gui.control.preview.out_of_range_hint"
                    : (this.survivalMode
                            ? "gtsandbox.gui.control.preview.unloaded_survival_hint"
                            : "gtsandbox.gui.control.preview.unloaded_creative_hint"));
            graphics.drawCenteredString(this.font, tip1, px + pw / 2, py + ph / 2 - 8,
                    selected.loaded() ? 0x99A4BC : 0xFFC14D);
            graphics.drawCenteredString(this.font,
                    this.font.plainSubstrByWidth(tip2, pw - 8),
                    px + pw / 2, py + ph / 2 + 5, 0x778096);
        } else {
            graphics.drawCenteredString(this.font,
                    I18n.get("gtsandbox.gui.control.preview.no_target"),
                    px + pw / 2, py + ph / 2 - 4, 0x778096);
        }

        // 底部提示：创造模式底部已放置 Pose Studio 按钮，不再重叠绘制“拖拽旋转”；生存模式展示“模型名 · 拖拽旋转”
        if (selected != null) {
            if (this.survivalMode || this.mainModelH <= 0) {
                String modelName = GiantessModelCatalog.getDisplayNameComponent(selected.modelPreset()).getString();
                String suffix = " · " + I18n.get("gtsandbox.gui.control.preview.drag_short");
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
                UiIcons.SOUND, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.card.sound_camera"),
                I18n.get("gtsandbox.gui.control.badge.entity_local"), false);

        // 右卡：伙伴数值（只读总览，左右对齐避免文字截断）
        this.renderCard(graphics, this.setRightX, this.valR0Y, this.setColW, this.valR0H,
                UiIcons.SCALE, ChatFormatting.LIGHT_PURPLE,
                I18n.get("gtsandbox.gui.control.card.partner_stats"),
                I18n.get("gtsandbox.gui.control.badge.readonly"), false);
        int infoY = this.valR0Y + 22;
        int step = this.valR0H >= 190 ? 18 : 15;
        if (selected != null) {
            float audibleRange = selected.soundScale() <= 0.001F
                    ? 0.0F
                    : ColossalTerrainSampler.getFootstepAudibleRange(selected.scale()) * selected.soundScale();
            String hearingText = audibleRange <= 0.5F
                    ? I18n.get("gtsandbox.gui.control.stat.muted")
                    : I18n.get("gtsandbox.gui.control.stat.blocks_approx",
                            String.format(java.util.Locale.ROOT, "%.0f", audibleRange));
            String modelName = GiantessModelCatalog.getDisplayNameComponent(selected.modelPreset()).getString();

            this.renderStatRow(graphics, rTextX, infoY, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.scale"),
                    I18n.get("gtsandbox.gui.control.stat.scale_value",
                            String.format(java.util.Locale.ROOT, "%.1f", selected.scale()),
                            String.valueOf(Math.round(selected.scale() * 2.0F))));
            this.renderStatRow(graphics, rTextX, infoY + step, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.hearing"), "§a" + hearingText);
            this.renderStatRow(graphics, rTextX, infoY + step * 2, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.camera_shake"),
                    "§b" + formatMultiplier(Config.getCameraShakeIntensity()));
            this.renderStatRow(graphics, rTextX, infoY + step * 3, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.model"), "§f" + modelName);
        } else {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.partner.none_selected"), rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.list.empty_survival_hint"), rTextW),
                    rTextX, infoY + step, 0x7A8499);
        }
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.partner.creative_only_note"), rTextW),
                rTextX, this.valR0Y + this.valR0H - 14, 0x7A8499);
    }

    private void renderCreativeValuesPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int lTextX = this.setLeftX + CARD_PAD_X;
        int lTextW = this.setColW - CARD_PAD_X * 2;
        int rTextX = this.setRightX + CARD_PAD_X;
        int rTextW = this.setColW - CARD_PAD_X * 2;

        // 左列上卡：体型缩放
        String scaleRight = selected != null
                ? I18n.get("gtsandbox.gui.control.stat.scale_compact",
                        String.format(java.util.Locale.ROOT, "%.1f", selected.scale()),
                        String.valueOf(Math.round(selected.scale() * 2.0F)))
                : I18n.get("gtsandbox.gui.control.badge.unselected");
        this.renderCard(graphics, this.setLeftX, this.valL0Y, this.setColW, this.valL0H,
                UiIcons.SCALE, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.card.scale"), scaleRight, false);
        if (this.valL0H >= 112) {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.scale.hint"), lTextW),
                    lTextX, this.valL0Y + this.valL0H - 12, 0x8490A8);
        }

        // 左列下卡：踩踏伤害倍率
        String dmgHint = I18n.get(this.stompRules.enabled()
                ? "gtsandbox.gui.control.badge.active"
                : "gtsandbox.gui.control.badge.master_off");
        this.renderCard(graphics, this.setLeftX, this.valL1Y, this.setColW, this.valL1H,
                UiIcons.PACE, ChatFormatting.GOLD,
                I18n.get("gtsandbox.gui.control.card.stomp_damage"), dmgHint, false);
        if (this.valL1H >= 88) {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.stomp_damage.hint"), lTextW),
                    lTextX, this.valL1Y + this.valL1H - 12, 0x8490A8);
        }

        // 右列上卡：声音与震感（移除下方文字提示）
        this.renderCard(graphics, this.setRightX, this.valR0Y, this.setColW, this.valR0H,
                UiIcons.SOUND, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.card.sound_shake"),
                I18n.get("gtsandbox.gui.control.badge.entity_local"), false);

        // 右列下卡：数值总览（去除“实时”二字，逐项分行展示，彻底避免文字截断）
        this.renderCard(graphics, this.setRightX, this.valR1Y, this.setColW, this.valR1H,
                UiIcons.MANAGE, ChatFormatting.YELLOW,
                I18n.get("gtsandbox.gui.control.card.stats_overview"), null, false);
        int headerH = this.valR1H < 120 ? 16 : 20;
        if (selected != null) {
            float audibleRange = selected.soundScale() <= 0.001F
                    ? 0.0F
                    : ColossalTerrainSampler.getFootstepAudibleRange(selected.scale()) * selected.soundScale();
            String hearingText = audibleRange <= 0.5F
                    ? I18n.get("gtsandbox.gui.control.stat.muted")
                    : I18n.get("gtsandbox.gui.control.stat.blocks",
                            String.format(java.util.Locale.ROOT, "%.0f", audibleRange));
            String stompState = this.stompRules.enabled()
                    ? ("§c" + formatMultiplier(this.stompRules.damageMultiplier()))
                    : I18n.get("gtsandbox.gui.control.stat.disabled");

            int rowCount = 6;
            int availBodyH = Math.max(60, this.valR1H - headerH - 6);
            int step = Math.max(11, Math.min(22, availBodyH / rowCount));
            int infoY = this.valR1Y + headerH + Math.max(0, (availBodyH - step * rowCount) / 2);

            this.renderStatRow(graphics, rTextX, infoY, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.height"),
                    I18n.get("gtsandbox.gui.control.stat.scale_value",
                            String.format(java.util.Locale.ROOT, "%.1f", selected.scale()),
                            String.valueOf(Math.round(selected.scale() * 2.0F))));
            this.renderStatRow(graphics, rTextX, infoY + step, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.hearing"), "§a" + hearingText);
            this.renderStatRow(graphics, rTextX, infoY + step * 2, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.shake"),
                    "§b" + formatMultiplier(Config.getCameraShakeIntensity()));
            this.renderStatRow(graphics, rTextX, infoY + step * 3, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.stomp_dmg"), stompState);
            this.renderStatRow(graphics, rTextX, infoY + step * 4, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.budget"),
                    I18n.get("gtsandbox.gui.control.stat.blocks_per_tick",
                            String.valueOf(GiantessDestructionEngine.maxBlocksPerTick)));
            this.renderStatRow(graphics, rTextX, infoY + step * 5, rTextW,
                    I18n.get("gtsandbox.gui.control.stat.distance"),
                    "§f" + I18n.get("gtsandbox.gui.control.stat.blocks",
                            String.format(java.util.Locale.ROOT, "%.1f", selected.distance())));
        } else {
            int infoY = this.valR1Y + headerH + 4;
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.stats.none_selected"), rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.stats.none_hint"), rTextW),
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
                UiIcons.MANAGE, ChatFormatting.YELLOW,
                I18n.get("gtsandbox.gui.control.card.quick_action"), null, false);
        this.renderCard(graphics, this.setLeftX, this.setL1Y, this.setColW, this.setL1H,
                UiIcons.PACE, ChatFormatting.GREEN,
                I18n.get("gtsandbox.gui.control.card.pace"), null, false);

        // 右列整高卡片：契约信息与快捷键说明
        this.renderCard(graphics, this.setRightX, this.setR0Y, this.setColW, this.setR0H,
                UiIcons.MODEL, ChatFormatting.LIGHT_PURPLE,
                I18n.get("gtsandbox.gui.control.card.contract_info"),
                I18n.get("gtsandbox.gui.control.badge.survival_only"), false);
        int infoY = this.setR0Y + 22;
        int lineStep = this.setR0H >= 190 ? 16 : 14;
        if (selected != null) {
            String sizeText = I18n.get("gtsandbox.gui.control.contract.size",
                    String.format(java.util.Locale.ROOT, "%.1f", selected.scale()),
                    String.valueOf(Math.round(selected.scale() * 2.0F)));
            String modelName = GiantessModelCatalog.getDisplayNameComponent(selected.modelPreset()).getString();
            graphics.drawString(this.font, this.font.plainSubstrByWidth(sizeText, rTextW),
                    rTextX, infoY, 0xC8D4ED);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(
                            I18n.get("gtsandbox.gui.control.contract.model", modelName), rTextW),
                    rTextX, infoY + lineStep, 0xC8D4ED);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.contract.status"), rTextW),
                    rTextX, infoY + lineStep * 2, 0xC8D4ED);
        } else {
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.partner.none_selected"), rTextW),
                    rTextX, infoY, 0x99A4BC);
            graphics.drawString(this.font,
                    this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.list.empty_survival_hint"), rTextW),
                    rTextX, infoY + lineStep, 0x7A8499);
        }
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.contract.hotkeys"), rTextW),
                rTextX, this.setR0Y + this.setR0H - 26, 0x8490A8);
        graphics.drawString(this.font,
                this.font.plainSubstrByWidth(I18n.get("gtsandbox.gui.control.contract.creative_only"), rTextW),
                rTextX, this.setR0Y + this.setR0H - 13, 0x7A8499);
    }

    private void renderCreativeSettingsPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        // 左列：快捷动作（无文字 Shift/左右键提示） + 步伐方式（仅保留 4 种走路方式）
        this.renderCard(graphics, this.setLeftX, this.setL0Y, this.setColW, this.setL0H,
                UiIcons.MANAGE, ChatFormatting.YELLOW,
                I18n.get("gtsandbox.gui.control.card.quick_action"), null, false);
        this.renderCard(graphics, this.setLeftX, this.setL1Y, this.setColW, this.setL1H,
                UiIcons.PACE, ChatFormatting.GREEN,
                I18n.get("gtsandbox.gui.control.card.pace"), null, false);

        // 右列：按类型拆分的沙盒规则（去除底部小字提示，已移除危险操作）
        this.renderCard(graphics, this.setRightX, this.setR0Y, this.setColW, this.setR0H,
                UiIcons.POSTURE, ChatFormatting.AQUA,
                I18n.get("gtsandbox.gui.control.card.behavior_rules"), null, false);
        this.renderCard(graphics, this.setRightX, this.setR1Y, this.setColW, this.setR1H,
                UiIcons.MANAGE, ChatFormatting.GOLD,
                I18n.get("gtsandbox.gui.control.card.destruction_rules"), null, false);
    }

    private void renderStompPage(GuiGraphics graphics, @Nullable GiantessSummary selected) {
        int textX = this.rightX + CARD_PAD_X;
        int availSwitchTextW = Math.max(40, this.rightW - CARD_PAD_X * 2 - this.stompSwitchW - 8);

        // 1. 总开关卡片（右侧为 Switch 开关，开绿关淡）
        boolean masterOn = this.stompRules.enabled();
        this.renderCard(graphics, this.rightX, this.stompMasterY, this.rightW, this.stompMasterH,
                UiIcons.PACE, masterOn ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                I18n.get("gtsandbox.gui.control.stomp.master"), null, false);
        String masterHint = I18n.get(masterOn
                ? "gtsandbox.gui.control.stomp.master_on_hint"
                : "gtsandbox.gui.control.stomp.master_off_hint");
        int masterTextY = this.stompMasterY + this.stompMasterH - (this.stompMasterH < 42 ? 12 : 14);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(masterHint, availSwitchTextW),
                textX, masterTextY, 0xAAB4CC);

        // 2. 分类开关卡片
        this.renderCard(graphics, this.rightX, this.stompCatY, this.rightW, this.stompCatH,
                UiIcons.MANAGE, ChatFormatting.YELLOW,
                I18n.get("gtsandbox.gui.control.stomp.categories"),
                I18n.get("gtsandbox.gui.control.stomp.categories_hint"), false);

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
        String[] rowHintKeys = {
                "gtsandbox.gui.control.stomp.hint.owner",
                "gtsandbox.gui.control.stomp.hint.friendly",
                "gtsandbox.gui.control.stomp.hint.neutral",
                "gtsandbox.gui.control.stomp.hint.hostile",
                "gtsandbox.gui.control.stomp.hint.players"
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
                    I18n.get(category.getTranslationKey()), ChatFormatting.WHITE);
            graphics.drawString(this.font, labelComp, textX, rowMidY, 0xFFFFFF);

            int nameEndW = this.font.width(labelComp) + 6;
            if (availSwitchTextW - nameEndW >= 54) {
                String clippedHint = this.font.plainSubstrByWidth(
                        I18n.get(rowHintKeys[i]), availSwitchTextW - nameEndW);
                graphics.drawString(this.font, "§8" + clippedHint, textX + nameEndW, rowMidY, 0x8F9BB5);
            }
        }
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
