package work.wstudio.gtsandbox.client.gui;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonRigProfile;
import work.wstudio.gtsandbox.entity.GiantessClientPoseSmoother;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.registry.ModEntities;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 角色模型库与 3D 实时预览菜单（从 {@link GiantessControlScreen} 的「模型库」按钮进入）：
 * <ul>
 *   <li>左栏：支持 全部 / 内置 / 外置 筛选、滚轮与可拖动滚动条的角色卡片列表，每张卡片左侧实时渲染 3D 缩略模型；</li>
 *   <li>中栏：纯客户端替身 3D 大展台，仅允许左键 360° 拖拽旋转，底部可切换 6 套实时演示动画；</li>
 *   <li>右栏：角色档案（含名称、作者、协议、来源、ID 与裁剪保护简介）、动画骨架特性，以及「应用此模型」操作；</li>
 *   <li>顶栏：集中收纳「重载模型库」无重启热重载按钮。</li>
 * </ul>
 */
public class GiantessModelGalleryScreen extends Screen {

    private static final int MAX_PANEL_W = 600;
    private static final int MAX_PANEL_H = 342;
    private static final int MIN_PANEL_W = 280;
    private static final int MIN_PANEL_H = 192;
    private static final int TITLE_BAR_H = 22;
    private static final int FULL_BRIGHT_LIGHT = 15728880;
    private static final float BASE_MODEL_HEIGHT_BLOCKS = 2.0F;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_BUILTIN = 1;
    private static final int FILTER_MODEL_PACK = 2;
    private static final int FILTER_ADDON = 3;

    private static final String[] DEMO_NAME_KEYS = {
            "gtsandbox.gui.gallery.demo.idle",
            "gtsandbox.gui.gallery.demo.walk",
            "gtsandbox.gui.gallery.demo.run",
            "gtsandbox.gui.gallery.demo.wave",
            "gtsandbox.gui.gallery.demo.sit",
            "gtsandbox.gui.gallery.demo.sleep"
    };

    private final Screen parentScreen;
    @Nullable
    private final UUID targetUuid;
    private final String targetLabel;
    private String equippedModelId;
    private String selectedModelId;

    private int activeFilter = FILTER_ALL;
    private int listScrollOffset = 0;
    private int visibleRows = 5;
    private List<GiantessModelDescriptor> filteredModels = List.of();

    // 3D 预览交互状态（仅允许左键旋转）
    private float previewYaw = 34.0F;
    private boolean draggingRotate = false;
    private int activeDemoMode = GiantessClientPoseSmoother.DEMO_IDLE;

    // 左侧滚动条拖拽状态
    private boolean draggingScrollbar = false;
    private int scrollbarDragOffsetY = 0;
    private int scrollTrackX;
    private int scrollTrackY;
    private int scrollTrackW;
    private int scrollTrackH;
    private int scrollThumbY;
    private int scrollThumbH;

    // 双击判定与连续动画时钟
    @Nullable
    private String lastClickedModelId = null;
    private long lastClickMs = 0L;
    private long lastFrameNanos = 0L;
    private double showcaseTimeSec = 0.0D;

    // 纯客户端预览替身实体（大展台主替身 + 左侧列表按 modelId 复用的缩略图替身缓存）
    @Nullable
    private GiantessDummyEntity previewDummy = null;
    @Nullable
    private String dummyConfiguredModelId = null;
    private final Map<String, GiantessDummyEntity> thumbnailDummies = new HashMap<>();

    // 布局缓存
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int leftX;
    private int leftY;
    private int leftW;
    private int leftH;
    private int listAreaY;
    private int listAreaH;
    private int listItemH;
    private int listItemGap;
    private int centerX;
    private int centerY;
    private int centerW;
    private int centerH;
    private int stageX;
    private int stageY;
    private int stageW;
    private int stageH;
    private int demoBarY;
    private int demoBarH;
    private int rightX;
    private int rightY;
    private int rightW;
    private int rightH;
    private int infoCardY;
    private int infoCardH;
    private int rigCardY;
    private int rigCardH;
    private int actionBarY;
    private int actionBarH;
    private int reloadBtnX;
    private int reloadBtnW;

    @Nullable
    private String statusBanner = null;
    private long statusBannerExpireMs = 0L;

    public GiantessModelGalleryScreen(
            Screen parentScreen,
            @Nullable UUID targetUuid,
            String targetLabel,
            @Nullable String currentModelId
    ) {
        super(Component.translatable("gtsandbox.gui.gallery.title"));
        this.parentScreen = parentScreen;
        this.targetUuid = targetUuid;
        this.targetLabel = targetLabel != null && !targetLabel.isBlank()
                ? targetLabel
                : I18n.get("gtsandbox.common.no_target_selected");
        this.equippedModelId = GiantessModelCatalog.normalizeModelId(currentModelId);
        this.selectedModelId = this.equippedModelId;
    }

    @Override
    protected void init() {
        this.refreshFilteredModels();
        this.computeLayout();
        this.rebuildWidgets();
    }

    private void computeLayout() {
        // 面板尺寸严格受当前视口宽高约束，避免高 GUI 缩放或小窗口下顶栏/底边裁出屏幕
        this.panelW = Math.min(MAX_PANEL_W, Math.max(MIN_PANEL_W, this.width - 12));
        this.panelH = Math.min(MAX_PANEL_H, Math.max(MIN_PANEL_H, this.height - 10));
        this.panelX = Math.max(2, (this.width - this.panelW) / 2);
        this.panelY = Math.max(2, (this.height - this.panelH) / 2);
        if (this.panelX + this.panelW > this.width - 2) {
            this.panelW = Math.max(240, this.width - this.panelX - 2);
        }
        if (this.panelY + this.panelH > this.height - 2) {
            this.panelH = Math.max(180, this.height - this.panelY - 2);
        }

        int closeSize = 18;
        int closeX = this.panelX + this.panelW - closeSize - 3;
        this.reloadBtnW = this.panelW >= 460 ? 80 : 58;
        this.reloadBtnX = closeX - this.reloadBtnW - 4;

        int pad = 6;
        int colGap = 6;
        int bodyY = this.panelY + TITLE_BAR_H + 5;
        int bodyH = Math.max(120, this.panelH - TITLE_BAR_H - 11);

        // 严格保证 leftW + centerW + rightW == availW，杜绝窄屏下右栏溢出主窗口右边框
        int availW = Math.max(200, this.panelW - pad * 2 - colGap * 2);
        this.leftW = Mth.clamp(Math.round(availW * 0.30F), 96, 172);
        this.rightW = Mth.clamp(Math.round(availW * 0.36F), 116, 196);
        int minCenterW = Math.min(116, Math.max(88, Math.round(availW * 0.28F)));
        this.centerW = availW - this.leftW - this.rightW;
        if (this.centerW < minCenterW) {
            int deficit = minCenterW - this.centerW;
            int reduceLeft = deficit / 2;
            int reduceRight = deficit - reduceLeft;
            this.leftW = Math.max(84, this.leftW - reduceLeft);
            this.rightW = Math.max(100, this.rightW - reduceRight);
            this.centerW = Math.max(60, availW - this.leftW - this.rightW);
        }

        this.leftX = this.panelX + pad;
        this.leftY = bodyY;
        this.leftH = bodyH;

        this.centerX = this.leftX + this.leftW + colGap;
        this.centerY = bodyY;
        this.centerH = bodyH;

        this.rightX = this.centerX + this.centerW + colGap;
        this.rightY = bodyY;
        this.rightH = bodyH;

        // 左栏：筛选标签 + 带 3D 缩略预览的角色卡片列表
        this.listAreaY = this.leftY + 22;
        this.listAreaH = Math.max(64, this.leftH - 22);
        this.listItemH = this.listAreaH >= 220 ? 44 : 40;
        this.listItemGap = 3;
        this.visibleRows = Math.max(2, (this.listAreaH - 2) / (this.listItemH + this.listItemGap));
        this.clampScroll();

        // 中栏：上方纯净大展台 + 底部 6 态演示动画条
        this.demoBarH = this.centerW >= 204 ? 20 : 38;
        this.demoBarY = this.centerY + this.centerH - this.demoBarH;
        this.stageX = this.centerX;
        this.stageY = this.centerY;
        this.stageW = this.centerW;
        this.stageH = Math.max(80, this.centerH - this.demoBarH - 5);

        // 右栏：严格按可用高度切分角色档案卡、动画骨架卡与底部应用/返回按钮，防止小窗重叠
        this.actionBarH = this.rightH < 190 ? 38 : 42;
        this.actionBarY = this.rightY + this.rightH - this.actionBarH;
        int rightCardsH = Math.max(60, this.rightH - this.actionBarH - 5);
        int cardGap = 5;
        this.infoCardY = this.rightY;
        this.infoCardH = Math.round((rightCardsH - cardGap) * 0.57F);
        this.rigCardY = this.infoCardY + this.infoCardH + cardGap;
        this.rigCardH = Math.max(24, rightCardsH - this.infoCardH - cardGap);

        this.updateScrollbarMetrics();
    }

    private void updateScrollbarMetrics() {
        this.scrollTrackW = 4;
        this.scrollTrackX = this.leftX + this.leftW - this.scrollTrackW - 1;
        this.scrollTrackY = this.listAreaY;
        this.scrollTrackH = Math.max(20, this.listAreaH - 4);

        int total = this.filteredModels.size();
        if (total <= this.visibleRows) {
            this.scrollThumbH = this.scrollTrackH;
            this.scrollThumbY = this.scrollTrackY;
            return;
        }
        this.scrollThumbH = Math.max(16, Math.round(this.scrollTrackH * (this.visibleRows / (float) total)));
        int maxOffset = Math.max(1, total - this.visibleRows);
        int travel = Math.max(1, this.scrollTrackH - this.scrollThumbH);
        this.scrollThumbY = this.scrollTrackY + Math.round(travel * (this.listScrollOffset / (float) maxOffset));
    }

    private void refreshFilteredModels() {
        List<GiantessModelDescriptor> all = GiantessModelCatalog.getAllModels();
        List<GiantessModelDescriptor> list = new ArrayList<>(all.size());
        for (GiantessModelDescriptor desc : all) {
            GiantessModelDescriptor.ModelSource source = desc.source();
            if (this.activeFilter == FILTER_BUILTIN && source != GiantessModelDescriptor.ModelSource.BUILTIN) {
                continue;
            }
            if (this.activeFilter == FILTER_MODEL_PACK && source != GiantessModelDescriptor.ModelSource.MODEL_PACK) {
                continue;
            }
            if (this.activeFilter == FILTER_ADDON && source != GiantessModelDescriptor.ModelSource.ADDON) {
                continue;
            }
            list.add(desc);
        }
        this.filteredModels = list;

        boolean found = false;
        for (GiantessModelDescriptor desc : list) {
            if (desc.modelId().equals(this.selectedModelId)) {
                found = true;
                break;
            }
        }
        if (!found && !list.isEmpty()) {
            this.selectedModelId = list.get(0).modelId();
        }
        this.clampScroll();
        this.updateScrollbarMetrics();
    }

    private void clampScroll() {
        int maxScroll = Math.max(0, this.filteredModels.size() - this.visibleRows);
        this.listScrollOffset = Mth.clamp(this.listScrollOffset, 0, maxScroll);
    }

    @Override
    protected void rebuildWidgets() {
        this.clearWidgets();

        // 1. 顶部标题栏右侧：重载模型库 + 关闭返回
        int closeSize = 18;
        int closeX = this.panelX + this.panelW - closeSize - 3;
        int btnY = this.panelY + 2;
        this.addRenderableWidget(TerminalButton.of(
                closeX, btnY, closeSize, closeSize,
                Component.literal("✕"),
                btn -> this.returnToParent(),
                TerminalButton.Variant.CLOSE
        ));

        this.addRenderableWidget(TerminalButton.of(
                this.reloadBtnX, btnY, this.reloadBtnW, closeSize,
                UiIcons.buttonLabel(this.font, this.reloadBtnW, UiIcons.REFRESH, ChatFormatting.YELLOW,
                        I18n.get(this.reloadBtnW >= 74
                                ? "gtsandbox.gui.gallery.reload"
                                : "gtsandbox.gui.gallery.reload_short"),
                        ChatFormatting.YELLOW),
                btn -> this.reloadModelPacks(),
                TerminalButton.Variant.ACCENT_GOLD
        ));

        // 2. 左栏：分类筛选标签（全部 / 内置 / 模型包 / 扩展包）
        int tabGap = 2;
        int tabCount = 4;
        int tabW = (this.leftW - tabGap * (tabCount - 1)) / tabCount;
        String[] filterLabels = {
                I18n.get("gtsandbox.gui.gallery.filter.all"),
                I18n.get("gtsandbox.gui.gallery.filter.builtin"),
                I18n.get("gtsandbox.gui.gallery.filter.model_pack"),
                I18n.get("gtsandbox.gui.gallery.filter.addon")
        };
        for (int i = 0; i < tabCount; i++) {
            int fMode = i;
            int tx = this.leftX + i * (tabW + tabGap);
            int tw = (i == tabCount - 1) ? (this.leftW - (tabW + tabGap) * (tabCount - 1)) : tabW;
            boolean active = this.activeFilter == fMode;
            this.addRenderableWidget(TerminalButton.of(
                    tx, this.leftY, tw, 18,
                    Component.literal(filterLabels[i]),
                    btn -> {
                        if (this.activeFilter != fMode) {
                            this.activeFilter = fMode;
                            this.listScrollOffset = 0;
                            this.refreshFilteredModels();
                            this.rebuildWidgets();
                        }
                    },
                    active ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION
            ));
        }

        // 3. 中栏底部：6 态实时演示动画切换条
        int demoGap = 2;
        if (this.demoBarH <= 22) {
            int btnW = (this.centerW - demoGap * (DEMO_NAME_KEYS.length - 1)) / DEMO_NAME_KEYS.length;
            for (int i = 0; i < DEMO_NAME_KEYS.length; i++) {
                int bx = this.centerX + i * (btnW + demoGap);
                int bw = (i == DEMO_NAME_KEYS.length - 1)
                        ? (this.centerW - (btnW + demoGap) * (DEMO_NAME_KEYS.length - 1))
                        : btnW;
                this.addDemoButton(bx, this.demoBarY, bw, this.demoBarH, i);
            }
        } else {
            int cols = 3;
            int btnW = (this.centerW - demoGap * (cols - 1)) / cols;
            int rowH = (this.demoBarH - demoGap) / 2;
            for (int i = 0; i < DEMO_NAME_KEYS.length; i++) {
                int col = i % cols;
                int row = i / cols;
                int bx = this.centerX + col * (btnW + demoGap);
                int by = this.demoBarY + row * (rowH + demoGap);
                int bw = (col == cols - 1) ? (this.centerW - (btnW + demoGap) * (cols - 1)) : btnW;
                this.addDemoButton(bx, by, bw, rowH, i);
            }
        }

        // 4. 右栏底部：应用此模型 + 返回控制终端
        boolean canApply = this.targetUuid != null && this.selectedModelId != null && !this.selectedModelId.isBlank();
        boolean alreadyEquipped = canApply && this.selectedModelId.equals(this.equippedModelId);
        int btnGap = 3;
        int applyH = this.actionBarH <= 38 ? 19 : 21;
        int backH = Math.max(15, this.actionBarH - applyH - btnGap);

        String applyText = !canApply ? I18n.get("gtsandbox.gui.gallery.no_target")
                : (alreadyEquipped
                        ? I18n.get("gtsandbox.gui.gallery.equipped")
                        : I18n.get("gtsandbox.gui.gallery.apply"));
        TerminalButton applyBtn = TerminalButton.of(
                this.rightX, this.actionBarY, this.rightW, applyH,
                UiIcons.buttonLabel(this.font, this.rightW,
                        alreadyEquipped ? UiIcons.CONFIRM : UiIcons.MODEL,
                        alreadyEquipped ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                        applyText,
                        alreadyEquipped ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                btn -> this.applySelectedModel(),
                alreadyEquipped ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.ACCENT_AQUA
        );
        applyBtn.active = canApply;
        this.addRenderableWidget(applyBtn);

        this.addRenderableWidget(TerminalButton.of(
                this.rightX, this.actionBarY + applyH + btnGap, this.rightW, backH,
                Component.translatable("gtsandbox.gui.gallery.back"),
                btn -> this.returnToParent(),
                TerminalButton.Variant.NORMAL
        ));
    }

    private void addDemoButton(int x, int y, int w, int h, int demoMode) {
        boolean active = this.activeDemoMode == demoMode;
        this.addRenderableWidget(TerminalButton.of(
                x, y, w, h,
                Component.translatable(DEMO_NAME_KEYS[demoMode]),
                btn -> {
                    this.activeDemoMode = demoMode;
                    this.syncPreviewDummyState();
                    this.rebuildWidgets();
                },
                active ? TerminalButton.Variant.ACCENT_PURPLE : TerminalButton.Variant.OPTION
        ));
    }

    private void onSelectModelCard(String modelId) {
        long now = System.currentTimeMillis();
        boolean isDoubleClick = modelId.equals(this.lastClickedModelId) && (now - this.lastClickMs <= 360L);
        this.lastClickedModelId = modelId;
        this.lastClickMs = now;

        this.selectedModelId = modelId;
        this.syncPreviewDummyState();
        if (isDoubleClick && this.targetUuid != null) {
            this.applySelectedModel();
        } else {
            this.rebuildWidgets();
        }
    }

    private void applySelectedModel() {
        if (this.targetUuid == null || this.selectedModelId == null || this.selectedModelId.isBlank()) {
            return;
        }
        String normalized = GiantessModelCatalog.normalizeModelId(this.selectedModelId);
        GiantessRigProportions props = GiantessModelCatalog.getRigProportions(normalized);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessSetModelPacket(
                this.targetUuid, normalized, props, true));
        this.equippedModelId = normalized;
        if (this.parentScreen instanceof GiantessControlScreen controlScreen) {
            controlScreen.onExternalModelSelectionApplied(this.targetUuid, normalized);
        }
        this.showStatusBanner(I18n.get(
                "gtsandbox.gui.gallery.status.applied", getLocalizedModelName(normalized)));
        this.rebuildWidgets();
    }

    private void reloadModelPacks() {
        GiantessRenderRegistry.getInstance().reloadNow();
        this.dummyConfiguredModelId = null;
        this.thumbnailDummies.clear();
        this.refreshFilteredModels();
        this.syncPreviewDummyState();
        int extCount = GiantessModelCatalog.getExternalModelCount();
        int builtinCount = Math.max(0, GiantessModelCatalog.getAllModels().size() - extCount);
        this.showStatusBanner(I18n.get(
                "gtsandbox.gui.gallery.status.reloaded",
                String.valueOf(builtinCount),
                String.valueOf(extCount)));
        this.rebuildWidgets();
    }

    private void showStatusBanner(String text) {
        this.statusBanner = text;
        this.statusBannerExpireMs = System.currentTimeMillis() + 2600L;
    }

    private void returnToParent() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parentScreen);
        }
    }

    // ==================== 纯客户端 3D 预览实体管理 ====================

    @Nullable
    private GiantessDummyEntity ensurePreviewDummy() {
        Minecraft mc = this.minecraft;
        if (mc == null || mc.level == null) {
            return null;
        }
        if (this.previewDummy == null || this.previewDummy.level() != mc.level) {
            GiantessDummyEntity dummy = new GiantessDummyEntity(ModEntities.GIANTESS_DUMMY.get(), mc.level);
            dummy.setClientPreviewDummy(true);
            dummy.setGiantessScale(GiantessDummyEntity.MIN_SCALE);
            dummy.setNoAi(true);
            this.previewDummy = dummy;
            this.dummyConfiguredModelId = null;
        }
        this.syncPreviewDummyState();
        return this.previewDummy;
    }

    @Nullable
    private GiantessDummyEntity ensureThumbnailDummy(String modelId) {
        Minecraft mc = this.minecraft;
        if (mc == null || mc.level == null) {
            return null;
        }
        String normalized = GiantessModelCatalog.normalizeModelId(modelId);
        GiantessDummyEntity cached = this.thumbnailDummies.get(normalized);
        if (cached != null && cached.level() == mc.level) {
            return cached;
        }
        GiantessDummyEntity dummy = new GiantessDummyEntity(ModEntities.GIANTESS_DUMMY.get(), mc.level);
        dummy.setClientPreviewDummy(true);
        dummy.setGiantessScale(GiantessDummyEntity.MIN_SCALE);
        dummy.setNoAi(true);
        dummy.setModelPreset(normalized);
        dummy.setRigProportions(GiantessModelCatalog.getRigProportions(normalized));
        dummy.setPosture(GiantessDummyEntity.POSTURE_STANDING);
        dummy.getClientPoseSmoother().applyShowcasePose(
                0.0D, GiantessClientPoseSmoother.DEMO_IDLE, 0.05F, dummy.getRigProportions());
        this.thumbnailDummies.put(normalized, dummy);
        return dummy;
    }

    private void syncPreviewDummyState() {
        if (this.previewDummy == null) {
            return;
        }
        String normalized = GiantessModelCatalog.normalizeModelId(this.selectedModelId);
        if (!normalized.equals(this.dummyConfiguredModelId)) {
            this.previewDummy.setModelPreset(normalized);
            this.previewDummy.setRigProportions(GiantessModelCatalog.getRigProportions(normalized));
            // 切换角色时清空上一个模型的次级发丝/裙摆弹簧残余，避免切模首帧甩动
            this.previewDummy.getClientPoseSmoother().snapToEntity(this.previewDummy);
            this.dummyConfiguredModelId = normalized;
        }
        int desiredPosture = switch (this.activeDemoMode) {
            case GiantessClientPoseSmoother.DEMO_SLEEP -> GiantessDummyEntity.POSTURE_CURL_SLEEP;
            case GiantessClientPoseSmoother.DEMO_SIT -> GiantessDummyEntity.POSTURE_SITTING;
            default -> GiantessDummyEntity.POSTURE_STANDING;
        };
        if (this.previewDummy.getPosture() != desiredPosture) {
            this.previewDummy.setPosture(desiredPosture);
        }
    }

    // ==================== 绘制 ====================

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        long nowNanos = System.nanoTime();
        float dtSec = this.lastFrameNanos == 0L
                ? 0.016F
                : Mth.clamp((nowNanos - this.lastFrameNanos) / 1.0E9F, 0.001F, 0.05F);
        this.lastFrameNanos = nowNanos;
        this.showcaseTimeSec += dtSec;

        this.renderBackground(graphics);

        // 主窗口底板与边框
        graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + this.panelH, 0xF0111622);
        graphics.renderOutline(this.panelX, this.panelY, this.panelW, this.panelH, 0xFF3A4968);

        // 顶部标题栏
        graphics.fill(this.panelX + 1, this.panelY + 1, this.panelX + this.panelW - 1, this.panelY + TITLE_BAR_H, 0xFF171E2E);
        graphics.fill(this.panelX + 1, this.panelY + TITLE_BAR_H, this.panelX + this.panelW - 1, this.panelY + TITLE_BAR_H + 1, 0xFF2B3752);

        int totalModels = GiantessModelCatalog.getAllModels().size();
        int extCount = GiantessModelCatalog.getExternalModelCount();
        int builtinCount = Math.max(0, totalModels - extCount);
        Component title = Component.empty()
                .append(UiIcons.icon(UiIcons.MODEL, ChatFormatting.AQUA))
                .append(SilverKeyIcons.text(" "))
                .append(SilverKeyIcons.translatable("gtsandbox.gui.gallery.title", ChatFormatting.WHITE))
                .append(SilverKeyIcons.text(" · " + this.targetLabel, ChatFormatting.GRAY))
                .append(SilverKeyIcons.text("  " + I18n.get(
                        "gtsandbox.gui.gallery.count_badge",
                        String.valueOf(builtinCount),
                        String.valueOf(extCount)), ChatFormatting.DARK_AQUA));
        // 裁剪标题绘制区域，避免窄窗口下长目标名或计数徽章压住「重载」按钮
        int titleClipRight = Math.max(this.panelX + 12, this.reloadBtnX - 4);
        graphics.enableScissor(this.panelX + 1, this.panelY + 1, titleClipRight, this.panelY + TITLE_BAR_H);
        try {
            graphics.drawString(this.font, title, this.panelX + 8, this.panelY + 7, 0xFFFFFF);
        } finally {
            graphics.disableScissor();
        }

        // 左栏：带 3D 缩略预览的角色卡片列表与可拖动滚动条（无悬浮 Tooltip）
        this.renderLeftModelPreviewCards(graphics, mouseX, mouseY);

        // 中栏：纯净 3D 全身大展台
        GiantessModelDescriptor selectedDesc = GiantessModelCatalog.findDescriptor(this.selectedModelId);
        this.renderShowcaseStage(graphics, selectedDesc, dtSec);

        // 右栏：角色档案与动画骨架特性卡
        this.renderInfoCards(graphics, selectedDesc);

        super.render(graphics, mouseX, mouseY, partialTick);

        // 底部短暂操作提示横幅
        if (this.statusBanner != null && System.currentTimeMillis() < this.statusBannerExpireMs) {
            int bw = this.font.width(this.statusBanner) + 14;
            int bx = this.stageX + (this.stageW - bw) / 2;
            int by = this.stageY + this.stageH - 20;
            graphics.fill(bx, by, bx + bw, by + 14, 0xDD142030);
            graphics.renderOutline(bx, by, bw, 14, 0xFF45E6A8);
            graphics.drawCenteredString(this.font, this.statusBanner, bx + bw / 2, by + 3, 0xFFFFFF);
        }
    }

    private void renderLeftModelPreviewCards(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.fill(this.leftX - 1, this.listAreaY - 2, this.leftX + this.leftW + 1,
                this.leftY + this.leftH, 0x80131927);
        graphics.renderOutline(this.leftX - 1, this.listAreaY - 2, this.leftW + 2,
                this.leftH - 20, 0xFF28344D);

        if (this.filteredModels.isEmpty()) {
            boolean isExternalFilter = this.activeFilter == FILTER_MODEL_PACK || this.activeFilter == FILTER_ADDON;
            String emptyTip = I18n.get(isExternalFilter
                    ? "gtsandbox.gui.gallery.empty_external"
                    : "gtsandbox.gui.gallery.empty_all");
            graphics.drawCenteredString(this.font, emptyTip,
                    this.leftX + this.leftW / 2, this.listAreaY + 26, 0x7A8499);
            if (isExternalFilter) {
                graphics.drawCenteredString(this.font,
                        I18n.get("gtsandbox.gui.gallery.empty_external_hint"),
                        this.leftX + this.leftW / 2, this.listAreaY + 40, 0x5E687D);
            }
            return;
        }

        int total = this.filteredModels.size();
        boolean hasScrollbar = total > this.visibleRows;
        int cardW = hasScrollbar ? (this.leftW - this.scrollTrackW - 4) : (this.leftW - 2);
        int cardX = this.leftX + 1;
        int rowStep = this.listItemH + this.listItemGap;
        int endIdx = Math.min(total, this.listScrollOffset + this.visibleRows);

        for (int i = this.listScrollOffset; i < endIdx; i++) {
            GiantessModelDescriptor desc = this.filteredModels.get(i);
            int row = i - this.listScrollOffset;
            int cardY = this.listAreaY + row * rowStep;
            int cardH = this.listItemH;
            boolean hovered = !this.draggingScrollbar
                    && mouseX >= cardX && mouseX <= cardX + cardW
                    && mouseY >= cardY && mouseY <= cardY + cardH;
            boolean selected = desc.modelId().equals(this.selectedModelId);
            boolean equipped = desc.modelId().equals(this.equippedModelId);

            // 1. 卡片底板与边框
            int bg = selected
                    ? (hovered ? 0xFF233D40 : 0xFF1B3036)
                    : (hovered ? 0xCC243048 : 0x99182032);
            int border = selected
                    ? 0xFF45E6A8
                    : (hovered ? 0xFF5570A0 : 0xFF2B3854);
            graphics.fill(cardX, cardY, cardX + cardW, cardY + cardH, bg);
            graphics.renderOutline(cardX, cardY, cardW, cardH, border);
            if (selected) {
                graphics.fill(cardX, cardY + 1, cardX + 2, cardY + cardH - 1, 0xFF45E6A8);
            }

            // 2. 卡片左侧迷你 3D 展台（实时渲染每个角色自己的模型预览）
            int thumbX = cardX + 4;
            int thumbY = cardY + 3;
            int thumbH = cardH - 6;
            int thumbW = Math.min(36, Math.max(28, thumbH - 2));
            graphics.fillGradient(thumbX, thumbY, thumbX + thumbW, thumbY + thumbH, 0xC0121B2E, 0xE00C1220);
            graphics.renderOutline(thumbX, thumbY, thumbW, thumbH, selected ? 0x8045E6A8 : 0x60384A6E);

            GiantessDummyEntity thumbDummy = this.ensureThumbnailDummy(desc.modelId());
            if (thumbDummy != null) {
                thumbDummy.tickCount = 0;
                this.renderEntityInBox(
                        graphics, thumbDummy,
                        thumbX + 1, thumbY + 1, thumbW - 2, thumbH - 2,
                        0.0F, 18.0F, 0.80F, 70.0D
                );
            }

            // 3. 卡片右侧文字信息
            int textX = thumbX + thumbW + 5;
            int textW = Math.max(20, cardX + cardW - textX - 4);
            String badge = equipped ? " ✓" : "";
            int badgeW = this.font.width(badge);
            int nameMaxW = Math.max(16, textW - badgeW);
            String name = getLocalizedModelName(desc.modelId());
            if (this.font.width(name) > nameMaxW) {
                name = this.font.plainSubstrByWidth(name, Math.max(8, nameMaxW - this.font.width("…"))) + "…";
            }
            Component nameLine = Component.empty()
                    .append(SilverKeyIcons.text(name, equipped ? ChatFormatting.GREEN : ChatFormatting.WHITE))
                    .append(SilverKeyIcons.text(badge, ChatFormatting.GREEN));
            graphics.drawString(this.font, nameLine, textX, cardY + 5, 0xFFFFFF);

            String tagLine = I18n.get(switch (desc.source()) {
                case MODEL_PACK -> "gtsandbox.gui.gallery.tag_model_pack";
                case ADDON -> "gtsandbox.gui.gallery.tag_external";
                case BUILTIN -> "gtsandbox.gui.gallery.tag_builtin";
            }) + " §8· " + desc.author();
            graphics.drawString(this.font, this.font.plainSubstrByWidth(tagLine, textW),
                    textX, cardY + 17, 0x99A6C0);

            if (cardH >= 40) {
                GiantessRigProportions props = desc.rigProportions();
                String subLine = props != null && props.hasBakedObbs()
                        ? String.format("§8%.0fpx · %d OBB", desc.alignment().measuredHeightPx(), props.bakedObbs().size())
                        : I18n.get("gtsandbox.gui.gallery.native_rig_short");
                graphics.drawString(this.font, this.font.plainSubstrByWidth(subLine, textW),
                        textX, cardY + 29, 0x7A869E);
            }
        }

        // 右侧可拖动滚动条
        if (hasScrollbar) {
            this.updateScrollbarMetrics();
            boolean hoverTrack = this.isInsideScrollbar(mouseX, mouseY);
            graphics.fill(this.scrollTrackX, this.scrollTrackY,
                    this.scrollTrackX + this.scrollTrackW, this.scrollTrackY + this.scrollTrackH,
                    0x55232E45);
            int thumbColor = this.draggingScrollbar
                    ? 0xFF7BE8FF
                    : (hoverTrack ? 0xEE66D4FF : 0xCC4BAEE0);
            graphics.fill(this.scrollTrackX, this.scrollThumbY,
                    this.scrollTrackX + this.scrollTrackW, this.scrollThumbY + this.scrollThumbH,
                    thumbColor);
        }
    }

    private void renderShowcaseStage(GuiGraphics graphics, @Nullable GiantessModelDescriptor desc, float dtSec) {
        int x = this.stageX;
        int y = this.stageY;
        int w = this.stageW;
        int h = this.stageH;

        // 展台深色渐变与边框
        graphics.fillGradient(x, y, x + w, y + h, 0xCC162036, 0xE60D1320);
        graphics.renderOutline(x, y, w, h, 0xFF3E547C);

        // 科技感底部圆台光环与地平线参考线
        int floorY = y + h - 18;
        graphics.fill(x + 12, floorY, x + w - 12, floorY + 1, 0x2655C2FF);
        graphics.fill(x + 22, floorY - 2, x + w - 22, floorY, 0x4555C2FF);
        graphics.fill(x + 36, floorY + 1, x + w - 36, floorY + 3, 0x2845E6A8);

        // 左上角仅展示干净的角色名称
        String name = desc != null
                ? getLocalizedModelName(desc.modelId())
                : getLocalizedModelName(this.selectedModelId);
        graphics.drawString(this.font, "§f" + this.font.plainSubstrByWidth(name, Math.max(40, w - 14)),
                x + 7, y + 6, 0xFFFFFF);

        // 渲染纯客户端替身全身 3D 预览（严格除以实体缩放倍率，仅支持左键旋转）
        GiantessDummyEntity dummy = this.ensurePreviewDummy();
        if (dummy != null) {
            double animTick = this.showcaseTimeSec * 20.0D;
            dummy.tickCount = (int) animTick;
            float animPt = (float) (animTick - dummy.tickCount);
            dummy.getClientPoseSmoother().applyShowcasePose(
                    this.showcaseTimeSec, this.activeDemoMode, dtSec, dummy.getRigProportions());
            this.renderEntityInBox(
                    graphics, dummy,
                    x + 2, y + 18, w - 4, h - 24,
                    animPt, this.previewYaw, 0.80F, 150.0D
            );
        }
    }

    /**
     * 在任意裁剪矩形内等比居中渲染巨大娘 3D 模型（严格抵消实体自身 {@code getGiantessScale()} 倍率）。
     */
    private void renderEntityInBox(
            GuiGraphics graphics,
            GiantessDummyEntity entity,
            int boxX,
            int boxY,
            int boxW,
            int boxH,
            float partialTick,
            float yawDeg,
            float heightFillRatio,
            double depthZ
    ) {
        Minecraft mc = this.minecraft;
        if (mc == null || boxW <= 12 || boxH <= 14) {
            return;
        }

        float entityScale = Math.max(0.5F, entity.getGiantessScale());
        // 侧卧时根骨仍在髋下，头和手臂已移向一侧；跟随实际侧倾取景，切换中不跳镜头。
        float roll = entity.getClientPoseSmoother().get(GiantessClientPoseSmoother.CH_TORSO_ROLL);
        float curl = Mth.clamp((roll - 8.0F) / 52.0F, 0.0F, 1.0F);
        float targetHeightPx = Math.min(boxH * heightFillRatio, boxW * Mth.lerp(curl, 1.50F, 1.05F));
        float renderScale = targetHeightPx / (BASE_MODEL_HEIGHT_BLOCKS * entityScale);
        float yaw = yawDeg * Mth.DEG_TO_RAD;
        float centerX = boxX + boxW * 0.5F - targetHeightPx * curl * (0.15F * Mth.cos(yaw) + 0.13F * Mth.sin(yaw));
        float footY = boxY + boxH * 0.5F + targetHeightPx * (0.50F - 0.22F * curl);

        graphics.flush();
        graphics.enableScissor(boxX, boxY, boxX + boxW, boxY + boxH);
        Lighting.setupForEntityInInventory();

        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        dispatcher.setRenderShadow(false);

        var poseStack = graphics.pose();
        poseStack.pushPose();
        poseStack.translate(centerX, footY, depthZ);
        poseStack.mulPoseMatrix(new Matrix4f().scaling(renderScale, renderScale, -renderScale));
        poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        poseStack.mulPose(Axis.YP.rotationDegrees(yawDeg));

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
            poseStack.popPose();
            dispatcher.setRenderShadow(true);
            Lighting.setupFor3DItems();
            graphics.disableScissor();
        }
    }

    private void renderInfoCards(GuiGraphics graphics, @Nullable GiantessModelDescriptor desc) {
        int x = this.rightX;
        int w = this.rightW;
        int tx = x + 6;
        int tw = w - 12;

        // 卡片 1：角色档案（支持长字段自动换行，完整展示协议与简介，严格裁剪防越界）
        this.renderCardShell(graphics, x, this.infoCardY, w, this.infoCardH,
                UiIcons.MODEL, ChatFormatting.AQUA, I18n.get("gtsandbox.gui.gallery.card.profile"));
        int infoBottom = this.infoCardY + this.infoCardH - 3;
        graphics.enableScissor(x + 1, this.infoCardY + 15, x + w - 1, infoBottom);
        try {
            int cy = this.infoCardY + 17;
            if (desc != null) {
                String localizedName = getLocalizedModelName(desc.modelId());
                String localizedDesc = getLocalizedModelDescription(desc);
                cy = this.drawKeyValueWrapped(graphics, tx, cy, tw, infoBottom,
                        I18n.get("gtsandbox.gui.gallery.field.name"), localizedName, 0xFFFFFF);
                cy = this.drawKeyValueWrapped(graphics, tx, cy, tw, infoBottom,
                        I18n.get("gtsandbox.gui.gallery.field.author"), desc.author(), 0xB8C4DD);
                String lic = (desc.license() != null && !desc.license().isBlank())
                        ? desc.license()
                        : I18n.get("gtsandbox.gui.gallery.license_unspecified");
                cy = this.drawKeyValueWrapped(graphics, tx, cy, tw, infoBottom,
                        I18n.get("gtsandbox.gui.gallery.field.license"), lic, 0xFFE070);
                int sourceColor = switch (desc.source()) {
                    case MODEL_PACK -> 0xFFB855;
                    case ADDON -> 0x55D8FF;
                    case BUILTIN -> 0x55F0A8;
                };
                cy = this.drawKeyValueWrapped(graphics, tx, cy, tw, infoBottom,
                        I18n.get("gtsandbox.gui.gallery.field.source"),
                        I18n.get(switch (desc.source()) {
                            case MODEL_PACK -> "gtsandbox.gui.gallery.source.model_pack";
                            case ADDON -> "gtsandbox.gui.gallery.source.external";
                            case BUILTIN -> "gtsandbox.gui.gallery.source.builtin";
                        }),
                        sourceColor);
                cy = this.drawKeyValueWrapped(graphics, tx, cy, tw, infoBottom, "ID", desc.modelId(), 0x8A96B0);
                cy += 2;

                int availDescH = infoBottom - cy;
                int maxLines = availDescH / 10;
                if (maxLines > 0 && localizedDesc != null && !localizedDesc.isBlank()) {
                    List<FormattedCharSequence> wrapped = this.font.split(Component.literal(localizedDesc), tw);
                    for (int i = 0; i < Math.min(maxLines, wrapped.size()); i++) {
                        graphics.drawString(this.font, wrapped.get(i), tx, cy + i * 10, 0xA8B5D1);
                    }
                }
            } else {
                graphics.drawString(this.font, I18n.get("gtsandbox.gui.gallery.missing_descriptor"),
                        tx, cy, 0x999999);
            }
        } finally {
            graphics.disableScissor();
        }

        // 卡片 2：动画与骨架特性（同样严格裁剪防越界）
        this.renderCardShell(graphics, x, this.rigCardY, w, this.rigCardH,
                UiIcons.POSTURE, ChatFormatting.LIGHT_PURPLE, I18n.get("gtsandbox.gui.gallery.card.rig"));
        int rigBottom = this.rigCardY + this.rigCardH - 3;
        graphics.enableScissor(x + 1, this.rigCardY + 15, x + w - 1, rigBottom);
        try {
            int ry = this.rigCardY + 17;
            if (desc != null) {
                String modelId = desc.modelId();
                GiantessRenderProvider provider = GiantessRenderRegistry.getInstance().resolveProvider(modelId);
                SkeletonRigProfile rig = provider != null ? provider.getRigProfile(modelId) : SkeletonRigProfile.NATIVE_PROFILE;
                ModelAlignmentMetrics align = rig.getAlignment();
                GiantessRigProportions props = rig.getProportions();

                this.drawKeyValue(graphics, tx, ry, tw,
                        I18n.get("gtsandbox.gui.gallery.field.animation"),
                        this.resolveAnimationFeatureText(modelId));
                ry += 10;

                String heightText = String.format(Locale.ROOT, "§f%.1fpx §7→ %.2fx",
                        align.measuredHeightPx(), align.visualScale());
                this.drawKeyValue(graphics, tx, ry, tw,
                        I18n.get("gtsandbox.gui.gallery.field.scale"), heightText);
                ry += 10;

                String obbText = props.hasBakedObbs()
                        ? I18n.get("gtsandbox.gui.gallery.obb.baked", String.valueOf(props.bakedObbs().size()))
                        : I18n.get("gtsandbox.gui.gallery.obb.native");
                this.drawKeyValue(graphics, tx, ry, tw,
                        I18n.get("gtsandbox.gui.gallery.field.collision"), obbText);
                ry += 12;

                List<String> tags = this.collectFeatureTags(desc, rig);
                int tagX = tx;
                int tagY = ry;
                for (String tag : tags) {
                    int pillW = this.font.width(tag) + 6;
                    if (tagX + pillW > tx + tw && tagX > tx) {
                        tagX = tx;
                        tagY += 12;
                    }
                    if (tagY + 10 > rigBottom) {
                        break;
                    }
                    graphics.fill(tagX, tagY, tagX + pillW, tagY + 10, 0xFF1E2B42);
                    graphics.renderOutline(tagX, tagY, pillW, 10, 0xFF39527A);
                    graphics.drawString(this.font, tag, tagX + 3, tagY + 1, 0xC8DCF8);
                    tagX += pillW + 3;
                }
            }
        } finally {
            graphics.disableScissor();
        }
    }

    private String resolveAnimationFeatureText(String modelId) {
        if (GiantessModelCatalog.MODEL_SHALIN.equals(modelId)
                || GiantessModelCatalog.MODEL_SHALIN_BASE.equals(modelId)
                || "pack:shalin/shalin_nsfw".equals(modelId)) {
            return I18n.get("gtsandbox.gui.gallery.anim.shalin");
        }
        if (GiantessModelCatalog.MODEL_ANIME.equals(modelId)) {
            return I18n.get("gtsandbox.gui.gallery.anim.anime");
        }
        if (GiantessModelCatalog.MODEL_DUMMY.equals(modelId)) {
            return I18n.get("gtsandbox.gui.gallery.anim.dummy");
        }
        if (GiantessRenderRegistry.getInstance().isAddonSpecWithAnimation(modelId)) {
            return I18n.get("gtsandbox.gui.gallery.anim.ext_with_anim");
        }
        return I18n.get("gtsandbox.gui.gallery.anim.ext_ik");
    }

    private List<String> collectFeatureTags(GiantessModelDescriptor desc, SkeletonRigProfile rig) {
        List<String> tags = new ArrayList<>();
        boolean fullIk = rig.hasLeftArmLower() && rig.hasRightArmLower()
                && rig.hasLeftLegLower() && rig.hasRightLegLower();
        tags.add(I18n.get(fullIk ? "gtsandbox.gui.gallery.tag.two_bone_ik" : "gtsandbox.gui.gallery.tag.single_ik"));
        if (rig.isLeftFootParentedToLegLower() || rig.isRightFootParentedToLegLower()) {
            tags.add(I18n.get("gtsandbox.gui.gallery.tag.ankle_ground"));
        }
        if (rig.getBoneName(GiantessBoneSlot.SKIRT_BACK) != null
                || rig.getBoneName(GiantessBoneSlot.SKIRT_FRONT) != null) {
            tags.add(I18n.get("gtsandbox.gui.gallery.tag.skirt_physics"));
        }
        if (rig.getBoneName(GiantessBoneSlot.HAIR_BACK) != null
                || rig.getBoneName(GiantessBoneSlot.HAIR_PONYTAIL) != null
                || rig.getBoneName(GiantessBoneSlot.HAIR_BANGS) != null) {
            tags.add(I18n.get("gtsandbox.gui.gallery.tag.hair_physics"));
        }
        if (desc.softClothStyle()) {
            tags.add(I18n.get("gtsandbox.gui.gallery.tag.cloth_sound"));
        }
        return tags;
    }

    private static String getLocalizedModelName(@Nullable String modelId) {
        return GiantessModelCatalog.getDisplayNameComponent(modelId).getString();
    }

    private static String getLocalizedModelDescription(GiantessModelDescriptor desc) {
        String key = GiantessModelCatalog.getDescriptionTranslationKey(desc.modelId());
        if (key != null) {
            return I18n.get(key);
        }
        return desc.description() != null ? desc.description() : "";
    }

    private void renderCardShell(
            GuiGraphics graphics, int x, int y, int w, int h,
            String iconGlyph, ChatFormatting accent, String title
    ) {
        graphics.fill(x, y, x + w, y + h, 0x90161D2E);
        graphics.renderOutline(x, y, w, h, 0xFF2D3B59);
        graphics.fill(x + 1, y + 1, x + w - 1, y + 14, 0x801C253B);
        Component header = Component.empty()
                .append(UiIcons.icon(iconGlyph, accent))
                .append(SilverKeyIcons.text(" " + title, ChatFormatting.WHITE));
        graphics.drawString(this.font, header, x + 5, y + 3, 0xFFFFFF);
    }

    private int drawKeyValueWrapped(
            GuiGraphics graphics, int x, int y, int maxW, int bottomLimit,
            String key, String value, int valueColor
    ) {
        if (y + 9 > bottomLimit) {
            return y;
        }
        String kText = key + "：";
        int kw = this.font.width(kText);
        graphics.drawString(this.font, kText, x, y, 0x8A96B0);
        String safeVal = value != null ? value : "";
        int remainW = maxW - kw;
        if (this.font.width(safeVal) <= remainW) {
            graphics.drawString(this.font, safeVal, x + kw, y, valueColor);
            return y + 10;
        }
        // 值过长时自动换到下一行（轻缩进 4px），确保长协议名与长 ID 完整可读绝不截断
        int curY = y + 10;
        List<FormattedCharSequence> wrapped = this.font.split(Component.literal(safeVal), Math.max(24, maxW - 4));
        for (FormattedCharSequence line : wrapped) {
            if (curY + 9 > bottomLimit) {
                break;
            }
            graphics.drawString(this.font, line, x + 4, curY, valueColor);
            curY += 10;
        }
        return curY;
    }

    private void drawKeyValue(GuiGraphics graphics, int x, int y, int maxW, String key, String value) {
        String kText = "§7" + key + "：";
        int kw = this.font.width(kText);
        graphics.drawString(this.font, kText, x, y, 0x8A96B0);
        String clipped = this.font.plainSubstrByWidth(value, Math.max(16, maxW - kw));
        graphics.drawString(this.font, clipped, x + kw, y, 0xFFFFFF);
    }

    // ==================== 鼠标与键盘交互 ====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            // 1. 优先响应可拖动滚动条（点滑块拖动 / 点轨道跳转）
            if (this.filteredModels.size() > this.visibleRows && this.isInsideScrollbar(mouseX, mouseY)) {
                this.updateScrollbarMetrics();
                if (mouseY >= this.scrollThumbY && mouseY <= this.scrollThumbY + this.scrollThumbH) {
                    this.scrollbarDragOffsetY = (int) mouseY - this.scrollThumbY;
                } else {
                    this.scrollbarDragOffsetY = this.scrollThumbH / 2;
                    this.updateScrollFromThumbTop((int) mouseY - this.scrollbarDragOffsetY);
                }
                this.draggingScrollbar = true;
                return true;
            }
            // 2. 左栏带 3D 预览的模型卡片点击检测
            if (this.handleLeftCardClick(mouseX, mouseY)) {
                return true;
            }
            // 3. 中栏展台左键拖拽旋转（仅允许旋转）
            if (this.isInsideStage(mouseX, mouseY)) {
                this.draggingRotate = true;
                return true;
            }
        }
        return false;
    }

    private boolean handleLeftCardClick(double mouseX, double mouseY) {
        if (this.filteredModels.isEmpty()) {
            return false;
        }
        int total = this.filteredModels.size();
        boolean hasScrollbar = total > this.visibleRows;
        int cardW = hasScrollbar ? (this.leftW - this.scrollTrackW - 4) : (this.leftW - 2);
        int cardX = this.leftX + 1;
        int rowStep = this.listItemH + this.listItemGap;
        int endIdx = Math.min(total, this.listScrollOffset + this.visibleRows);
        for (int i = this.listScrollOffset; i < endIdx; i++) {
            int row = i - this.listScrollOffset;
            int cardY = this.listAreaY + row * rowStep;
            if (mouseX >= cardX && mouseX <= cardX + cardW
                    && mouseY >= cardY && mouseY <= cardY + this.listItemH) {
                this.onSelectModelCard(this.filteredModels.get(i).modelId());
                return true;
            }
        }
        return false;
    }

    private void updateScrollFromThumbTop(int thumbTopY) {
        int maxOffset = Math.max(0, this.filteredModels.size() - this.visibleRows);
        if (maxOffset <= 0) {
            this.listScrollOffset = 0;
            this.updateScrollbarMetrics();
            return;
        }
        int travel = Math.max(1, this.scrollTrackH - this.scrollThumbH);
        float ratio = Mth.clamp((thumbTopY - this.scrollTrackY) / (float) travel, 0.0F, 1.0F);
        this.listScrollOffset = Mth.clamp(Math.round(ratio * maxOffset), 0, maxOffset);
        this.updateScrollbarMetrics();
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.draggingScrollbar) {
            this.updateScrollFromThumbTop((int) mouseY - this.scrollbarDragOffsetY);
            return true;
        }
        if (this.draggingRotate) {
            this.previewYaw = (this.previewYaw + (float) dragX * 1.4F) % 360.0F;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        this.draggingScrollbar = false;
        this.draggingRotate = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        // 仅左栏列表支持滚轮滚动（大展台仅允许拖拽旋转）
        if (mouseX >= this.leftX && mouseX <= this.leftX + this.leftW
                && mouseY >= this.listAreaY && mouseY <= this.leftY + this.leftH) {
            int maxScroll = Math.max(0, this.filteredModels.size() - this.visibleRows);
            if (maxScroll > 0) {
                int step = delta > 0 ? -1 : 1;
                int next = Mth.clamp(this.listScrollOffset + step, 0, maxScroll);
                if (next != this.listScrollOffset) {
                    this.listScrollOffset = next;
                    this.updateScrollbarMetrics();
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            this.returnToParent();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private boolean isInsideScrollbar(double mouseX, double mouseY) {
        return mouseX >= this.scrollTrackX - 2 && mouseX <= this.scrollTrackX + this.scrollTrackW + 2
                && mouseY >= this.scrollTrackY && mouseY <= this.scrollTrackY + this.scrollTrackH;
    }

    private boolean isInsideStage(double mouseX, double mouseY) {
        return mouseX >= this.stageX && mouseX <= this.stageX + this.stageW
                && mouseY >= this.stageY && mouseY <= this.stageY + this.stageH;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
